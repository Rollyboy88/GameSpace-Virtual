# GameSpace — Virtual Container (No Root)

Flutter UI + BlackBox virtual engine. Non-rooted Android phone par apps ko ek virtual container me clone karke chalane ke liye. Isme GameGuardian aur game (jaise BGMI) dono add karke container ke andar run kar sakte ho.

> **Note:** Ye app khud memory editor nahi hai. Ye ek virtual space (container) hai jisme tum GameGuardian jaisi apps install/add karke game ke saath container ke andar chala sakte ho.

## Features

- **Phone Apps tab** — phone me installed user apps ki list, search ke saath
- **Container tab** — virtual container me add kiye apps, Open / Remove
- **Add to container** — ek tap me app clone (APK copy) container me
- **Permissions panel** — All Files Access + Display over other apps (overlay) ke liye Grant buttons
- **Flutter UI** — dark Material 3 UI
- **BlackBox engine** (Bcore) — no-root app virtualization, arm64-v8a + armeabi-v7a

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
2. GameSpace kholo, permission banner me **All Files Access** aur **Display over other apps** grant karo.
3. **Phone Apps** tab se GameGuardian aur game dono ko **Add** karo.
4. **Container** tab me pehle **GameGuardian** open karo, phir game open karo.
5. GG ka floating menu game ke upar overlay permission ke saath dikhega.

## Important notes / limitations

- Non-root virtual container hai. Kuch games (anti-cheat / native protection wale) virtual space me chalne se mana kar sakte hain — ye engine/game par depend karta hai.
- GameGuardian ka kaam karna bhi uske version aur virtual-space support par depend karta hai; is app me GG bundled nahi hai.
- Sirf APK base file clone hoti hai (split APK / app bundle wale apps ke liye alag handling chahiye).
- `targetSdk 28` rakha gaya hai kyunki BlackBox engine legacy storage/package visibility behaviour par kaam karta hai.
- Ye project sirf personal/educational use ke liye hai; game ke terms of service follow karna tumhari zimmedari hai.

## Credits / License

- Virtual engine modules (`Bcore/`, `black-reflection/`, `compiler/`) vendored from **BlackBox / NewBlackbox** (`https://github.com/ALEX5402/NewBlackbox`, originally `FBlackBox/BlackBox`), licensed under **Apache License 2.0**.
- Flutter UI, Gradle integration aur GitHub Actions workflow is repo ke liye naye hain.
- Full license text `LICENSE` me hai.
