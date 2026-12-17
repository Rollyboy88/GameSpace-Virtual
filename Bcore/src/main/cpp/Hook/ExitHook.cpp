#include "ExitHook.h"

#include "Dobby/dobby.h"
#include "Log.h"
#include "xdl.h"

#include <android/log.h>
#include <cerrno>
#include <csignal>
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

static ExitFunction orig_exit = nullptr;
static ExitFunction orig_exit_impl = nullptr;
static KillFunction orig_kill = nullptr;
static TgkillFunction orig_tgkill = nullptr;
static AbortFunction orig_abort = nullptr;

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
    xdl_close(handle);
}
