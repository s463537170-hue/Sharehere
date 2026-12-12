# AIRLINK — Universal Android Wireless Sharing

Complete native Android (Kotlin + Jetpack Compose) project featuring:
- **BLE + Local Wi-Fi (NSD) Discovery** across Samsung, Xiaomi, Google Pixel, OnePlus, OPPO, vivo, realme, Motorola, and generic Android devices.
- **Wi-Fi Direct (`WifiP2pManager`)** & **Offline QR Pairing** (CameraX + ZXing).
- **Grab & Send** touch-and-hold drag-and-drop file bundle onto any floating radar device card.
- **End-to-End Encrypted Local Transfers** (ECDH P-256 key exchange + HKDF-SHA256 + AES-256-GCM chunks).
- **Explicit Receiver Consent** modal with key fingerprint verification.
- **Pause, Resume & Auto-Recovery** with 64 KB chunked streaming and multi-device broadcasting.

## Build an installable `.apk` with GitHub

GitHub Actions builds a debug APK on every push to `main`, pull request, or manual run.

To download it, open the repository's **Actions** tab, select **Build Android APK**, then open a successful run and download the `sharehere-debug-apk` artifact. Extract the artifact and install `app-debug.apk` on an Android device. This is a debug build and is not signed for Play Store publishing.

To build locally, open the repository in Android Studio and run the `:app:assembleDebug` Gradle task. The APK is created at `app/build/outputs/apk/debug/app-debug.apk`.
