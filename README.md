# AIRLINK — Universal Android Wireless Sharing

Complete native Android (Kotlin + Jetpack Compose) project featuring:
- **BLE + Local Wi-Fi (NSD) Discovery** across Samsung, Xiaomi, Google Pixel, OnePlus, OPPO, vivo, realme, Motorola, and generic Android devices.
- **Wi-Fi Direct (`WifiP2pManager`)** & **Offline QR Pairing** (CameraX + ZXing).
- **Grab & Send** touch-and-hold drag-and-drop file bundle onto any floating radar device card.
- **End-to-End Encrypted Local Transfers** (ECDH P-256 key exchange + HKDF-SHA256 + AES-256-GCM chunks).
- **Explicit Receiver Consent** modal with key fingerprint verification.
- **Pause, Resume & Auto-Recovery** with 64 KB chunked streaming and multi-device broadcasting.

## How to Build the Installable `.apk` (No Programming Experience Needed)

1. **Install Android Studio** (free from `https://developer.android.com/studio`) on Windows, Mac, or Linux.
2. **Unzip** `AIRLINK-Android-Project.zip` to a folder on your computer.
3. Open **Android Studio** → click **Open** → select the unzipped `AIRLINK` folder.
4. Wait 1–3 minutes for Android Studio to automatically download Gradle and Android dependencies (progress bar at the bottom right).
5. In the top menu bar, click:
   **Build → Generate App Bundles or APKs → Build APK(s)**
6. When the notification **"APK(s) generated successfully"** appears in the bottom right, click **locate** — your installable `app-debug.apk` is inside `app/build/outputs/apk/debug/`.
7. Copy `app-debug.apk` to your Android phone(s) and tap it to install (enable *Install unknown apps* if prompted).
