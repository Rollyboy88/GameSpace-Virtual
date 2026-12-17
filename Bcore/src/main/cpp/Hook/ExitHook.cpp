#include "ExitHook.h"

#include "Dobby/dobby.h"
#include "Log.h"
#include "xdl.h"

#include <android/log.h>
#include <cerrno>
#include <csignal>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <unistd.h>
#include <unwind.h>

// Traces who terminates the guest process (game update restart or anti-cheat).
// Logs to logcat with the ExitHook tag and a small backtrace.

using ExitFunction = void (*)(int);
using KillFunction = int (*)(pid_t, int);
using TgkillFunction = int (*)(int, int, int);
using AbortFunction = void (*)();
using SyscallFunction = long (*)(long, ...);

static ExitFunction orig_exit = nullptr;
static ExitFunction orig_exit_impl = nullptr;
static KillFunction orig_kill = nullptr;
static TgkillFunction orig_tgkill = nullptr;
static AbortFunction orig_abort = nullptr;
static SyscallFunction orig_syscall = nullptr;

#if defined(__aarch64__)
static constexpr long NR_EXIT = 93;
static constexpr long NR_EXIT_GROUP = 94;
static constexpr long NR_KILL = 129;
static constexpr long NR_TGKILL = 130;
static constexpr long NR_TKILL = 131;
#else
static constexpr long NR_EXIT = 1;
static constexpr long NR_EXIT_GROUP = 248;
static constexpr long NR_KILL = 37;
static constexpr long NR_TGKILL = 270;
static constexpr long NR_TKILL = 268;
#endif

struct BacktraceState {
    void *frames[24];
    int count;
};

static _Unwind_Reason_Code unwindCallback(struct _Unwind_Context *context, void *arg) {
    BacktraceState *state = static_cast<BacktraceState *>(arg);
    uintptr_t pc = _Unwind_GetIP(context);
    if (pc != 0 && state->count < 24) {
        state->frames[state->count++] = reinterpret_cast<void *>(pc);
    }
    return _URC_NO_REASON;
}

static void logBacktrace(const char *reason) {
    BacktraceState state{};
    _Unwind_Backtrace(unwindCallback, &state);
    __android_log_print(ANDROID_LOG_ERROR, "ExitHook", "%s pid=%d tid=%d frames=%d",
                        reason, getpid(), gettid(), state.count);
    for (int i = 0; i < state.count; i++) {
        Dl_info info{};
        if (dladdr(state.frames[i], &info) != 0 && info.dli_fname != nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, "ExitHook", "  #%02d %s + 0x%lx", i,
                                info.dli_fname,
                                static_cast<unsigned long>(
                                        reinterpret_cast<uintptr_t>(state.frames[i]) -
                                        reinterpret_cast<uintptr_t>(info.dli_fbase)));
        } else {
            __android_log_print(ANDROID_LOG_ERROR, "ExitHook", "  #%02d %p", i, state.frames[i]);
        }
    }
}

static void new_exit(int status) {
    logBacktrace("exit() called");
    if (orig_exit != nullptr) {
        orig_exit(status);
    }
    _exit(status);
}

static void new_exit_impl(int status) {
    logBacktrace("_exit() called");
    if (orig_exit_impl != nullptr) {
        orig_exit_impl(status);
    }
}

static int new_kill(pid_t pid, int sig) {
    if (pid == getpid() || pid == 0 || pid == -getpid()) {
        char reason[96];
        snprintf(reason, sizeof(reason), "kill(pid=%d, sig=%d) on self", pid, sig);
        logBacktrace(reason);
    }
    return orig_kill != nullptr ? orig_kill(pid, sig) : -1;
}

static int new_tgkill(int tgid, int tid, int sig) {
    if (tgid == getpid()) {
        char reason[96];
        snprintf(reason, sizeof(reason), "tgkill(tgid=%d, tid=%d, sig=%d)", tgid, tid, sig);
        logBacktrace(reason);
    }
    return orig_tgkill != nullptr ? orig_tgkill(tgid, tid, sig) : -1;
}

static void new_abort() {
    logBacktrace("abort() called");
    if (orig_abort != nullptr) {
        orig_abort();
    }
}

// Catches libraries that terminate via the libc syscall() wrapper instead of
// exit()/kill(). Direct svc instructions still bypass this, but many do not.
static long new_syscall(long number, ...) {
    va_list ap;
    va_start(ap, number);
    long a1 = va_arg(ap, long);
    long a2 = va_arg(ap, long);
    long a3 = va_arg(ap, long);
    long a4 = va_arg(ap, long);
    long a5 = va_arg(ap, long);
    long a6 = va_arg(ap, long);
    va_end(ap);

    const pid_t self = getpid();
    bool interesting = false;
    char reason[128];
    reason[0] = '\0';
    if (number == NR_EXIT_GROUP) {
        interesting = true;
        snprintf(reason, sizeof(reason), "syscall exit_group(%ld)", a1);
    } else if (number == NR_EXIT) {
        interesting = true;
        snprintf(reason, sizeof(reason), "syscall exit(%ld)", a1);
    } else if (number == NR_KILL && (a1 == self || a1 == 0 || a1 == -static_cast<long>(self))) {
        interesting = true;
        snprintf(reason, sizeof(reason), "syscall kill(pid=%ld, sig=%ld)", a1, a2);
    } else if (number == NR_TGKILL && a1 == self) {
        interesting = true;
        snprintf(reason, sizeof(reason), "syscall tgkill(tgid=%ld, tid=%ld, sig=%ld)", a1, a2, a3);
    } else if (number == NR_TKILL && a1 == gettid()) {
        interesting = true;
        snprintf(reason, sizeof(reason), "syscall tkill(tid=%ld, sig=%ld)", a1, a2);
    }
    if (interesting) {
        logBacktrace(reason);
    }
    if (orig_syscall != nullptr) {
        return orig_syscall(number, a1, a2, a3, a4, a5, a6);
    }
    errno = ENOSYS;
    return -1;
}

template<typename Function>
static bool installHook(void *target, void *replacement, Function *original,
                        const char *symbolName) {
    if (target == nullptr) {
        ALOGD("ExitHook: libc %s symbol was not found", symbolName);
        return false;
    }
    void *trampoline = nullptr;
    const int result = DobbyHook(target, replacement, &trampoline);
    if (result != 0 || trampoline == nullptr) {
        *original = reinterpret_cast<Function>(target);
        ALOGE("ExitHook: Could not hook libc %s (result=%d)", symbolName, result);
        return false;
    }
    *original = reinterpret_cast<Function>(trampoline);
    ALOGD("ExitHook: Hooked libc %s", symbolName);
    return true;
}

void ExitHook::init() {
    void *handle = xdl_open("libc.so", XDL_DEFAULT);
    if (handle == nullptr) {
        ALOGE("ExitHook: Failed to open libc.so");
        return;
    }
    installHook(xdl_sym(handle, "exit", nullptr), reinterpret_cast<void *>(new_exit),
                &orig_exit, "exit");
    installHook(xdl_sym(handle, "_exit", nullptr), reinterpret_cast<void *>(new_exit_impl),
                &orig_exit_impl, "_exit");
    installHook(xdl_sym(handle, "kill", nullptr), reinterpret_cast<void *>(new_kill),
                &orig_kill, "kill");
    installHook(xdl_sym(handle, "tgkill", nullptr), reinterpret_cast<void *>(new_tgkill),
                &orig_tgkill, "tgkill");
    installHook(xdl_sym(handle, "abort", nullptr), reinterpret_cast<void *>(new_abort),
                &orig_abort, "abort");
    installHook(xdl_sym(handle, "syscall", nullptr), reinterpret_cast<void *>(new_syscall),
                &orig_syscall, "syscall");
    xdl_close(handle);
}
