# CODEX MASTER RAJ VIRTUAL — Virtual Container (No Root)

Flutter UI + BlackBox virtual engine. Non-rooted Android phone par apps ko ek virtual container me clone karke chalane ke liye. Isme GameGuardian aur game (jaise BGMI) dono add karke container ke andar run kar sakte ho.

> **Note:** Ye app khud memory editor nahi hai. Ye ek virtual space (container) hai jisme tum GameGuardian jaisi apps install/add karke game ke saath container ke andar chala sakte ho.

## Features

- **Phone Apps tab** — phone me installed user apps ki list, search ke saath
- **Container tab** — virtual container me add kiye apps, Open / Remove
- **Add to container** — ek tap me app clone (APK copy) container me
- **Import APK / APKS** — file picker se `.apk` ya split `.apks` bundle import karke container me install
- **Split APK support** — ABI/locale/density splits ka selection, split-aware classloader, base + split native libs copy
- **GMS support** — container ke liye GMS install button/status
- **Permissions panel** — All Files Access + Display over other apps (overlay) ke liye Grant buttons
- **Flutter UI** — CODEX MASTER RAJ VIRTUAL theme (logo header, poster background, app icons/version/size, quick-add for BGMI/PUBG/Free Fire/GameGuardian/X/Facebook)
- **BlackBox engine** (Bcore) — no-root app virtualization, arm64-v8a + armeabi-v7a
- **Android 16/17 hardening** — 16 KB ELF alignment, Chromium linker reservation hook, path normalization, libc file-open redirect hooks, server keep-alive bound service, WhiteBox crash fixes
- **Launch diagnostics** — launch failure par detailed error dialog + process-shared launch trace; header ke bug icon se trace + logcat snapshot `Downloads/logs/` me export

## Build (GitHub Actions)

Push karne par ya manually **Actions → Build GameSpace APK → Run workflow** se APK ban jata hai.

- APK artifact: `GameSpace-release-apk` → `app-release.apk`

Local build:

```bash
flutter pub get
flutter build apk --release
```

Requirements: Flutter (stable), JDK 21, Android SDK (platform 36, build-tools 36.0.0, NDK 29.0.13846066).

## Use kaise karein

1. Phone me **GameGuardian** aur **game** normally install karo.
2. **CODEX MASTER RAJ VIRTUAL** kholo, permission banner me **All Files Access** aur **Display over other apps** grant karo.
3. **Phone Apps** tab se GameGuardian aur game dono ko **Add** karo. Agar game/GG split APK ya `.apks` bundle me hai to **Container** tab me **Import APK / APKS** button use karo.
4. **Container** tab me pehle **GameGuardian** open karo, phir game open karo.
5. GG ka floating menu game ke upar overlay permission ke saath dikhega.
6. Agar game ko Google Play services chahiye to **Container** tab me **Install GMS** button dabao.

## Important notes / limitations

- Non-root virtual container hai. Kuch games (anti-cheat / native protection wale) virtual space me chalne se mana kar sakte hain — ye engine/game par depend karta hai.
- GameGuardian ka kaam karna bhi uske version aur virtual-space support par depend karta hai; is app me GG bundled nahi hai.
- Split APK / `.apks` import supported hai, lekin har app bundle variant (custom splits, asset packs, obb) guaranteed nahi hai.
- Host app `targetSdk 28` par hai kyunki BlackBox engine legacy storage/package visibility behaviour par kaam karta hai; `compileSdk 36` + Android 16/17 runtime hardening included hai. Runtime testing Android 16/17 physical device par zaroori hai.
- Release APK debug keystore se signed hai; production distribution ke liye apna release keystore use karo.
- Ye project sirf personal/educational use ke liye hai; game ke terms of service follow karna tumhari zimmedari hai.

## Credits / License

- Virtual engine modules (`Bcore/`, `black-reflection/`, `compiler/`) vendored from **BlackBox / NewBlackbox** (`https://github.com/ALEX5402/NewBlackbox`, originally `FBlackBox/BlackBox`), licensed under **Apache License 2.0**.
- Flutter UI, Gradle integration aur GitHub Actions workflow is repo ke liye naye hain.
- Full license text `LICENSE` me hai.
