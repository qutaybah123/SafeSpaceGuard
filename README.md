# SafeSpace Guard 🛡️

> **The ultimate tamper-proof parental control app protecting children online.**

---

## 🚀 Elevator Pitch
SafeSpace Guard is a powerful parental control app designed to protect children from inappropriate online content and accidental exposure to adult websites. Unlike traditional apps that can be easily uninstalled, disabled in system settings, or bypassed using alternative VPNs, SafeSpace Guard features an unbreakable defense system: a parent PIN locks down app uninstallation, system settings, and recents menus. Operating entirely on-device, it enforces strict SafeSearch across Google, Bing, and YouTube at the network layer while keeping all family data 100% private.

---

## ✨ Key Features
- **Tamper-Proof Protection:** PIN-protected Accessibility Guard blocks unauthorized access to system settings, accessibility services, app info, clear data/cache, the Recents "active in background" menu, and uninstallation. The Parent PIN opens a 30-second window; then the blocks turn back on automatically.
- **Universal SafeSearch & YouTube Restricted Mode:** Automatically intercepts DNS requests for Google, Bing, and YouTube, forcing strict SafeSearch and turning **YouTube Restricted Mode on automatically** at the network layer across all browsers (Chrome, Phoenix, Firefox, etc.). No setting has to be changed inside the browser or YouTube.
- **Zero-Cloud Local VPN:** All DNS filtering and content checks run locally on the device using Android's `VpnService`. Screenshots, page content and browsing history are never stored or sent anywhere. Website-name lookups are forwarded to a family-safe DNS resolver (Cloudflare for Families).
- **Anti-Bypass Security:** Blocks public DNS resolvers and DoH (DNS-over-HTTPS) to prevent users from bypassing restrictions.
- **Screen-Reading Adult Content Detection:** While a browser is open (and in chat, gallery and video apps), SafeSpace Guard checks what is actually on the screen with the on-device **NudeNet** AI model. If exposed adult content is detected, the user is sent to the home screen and the site's domain is added to an **auto-learning blocklist**, so it shows "This site can't be reached" from then on, even if it was never in `blocklist.txt`.
- **Survives Restarts:** Protection starts again by itself after a reboot, and works with Android's **Always-on VPN** and **Block connections without VPN**, so there is no unprotected internet while the VPN starts.
- **Lightweight & Battery Efficient:** Minimalist design with zero background tracking or cloud latency. Screen scanning runs only while the screen is on and a watched app is in front.

---

## 🛠️ Tech Stack
- **Language:** Kotlin
- **Platform:** Android (API 24+). Screen-based adult content detection needs Android 11+ (API 30).
- **Core APIs:** `AccessibilityService` (including `takeScreenshot`), `VpnService`, `BroadcastReceiver` (restart after reboot), `SharedPreferences`, PBKDF2 Hashing.
- **On-device AI:** [NudeNet](https://github.com/notAI-tech/nudenet) (320n model) running with ONNX Runtime for Android.

---

## 📥 Installation Guide (For Judges & Testers)

**Requirements:** an Android phone with Android 7.0 or newer (Android 11 or newer is needed for the screen-based adult content detection), a computer with a USB cable, and about 100 MB of free space on the phone.

> **Install with ADB only.** SafeSpace Guard uses a local VPN and an Accessibility service, so many phones refuse to install it by tapping the APK file. Installing with **ADB** from a computer works every time and skips those blocks.

### 1. Prepare the phone
1. Open **Settings, About phone, Software information** and tap **Build number** 7 times to turn on Developer options.
2. Open **Settings, Developer options** and turn on **USB debugging**.

### 2. Prepare the computer
Install ADB (Android Debug Bridge):
- **Linux:** `sudo apt install adb`
- **Windows or macOS:** download **SDK Platform-Tools** from the Android developer website, unzip it, and open a terminal in that folder.

### 3. Get the APK
Use either way:
- **Download it:** open the **Releases** page of this repository (right side of the repository page) and download **`app-debug.apk`** to your computer, or use the [direct download link](https://github.com/qutaybah123/SafeSpaceGuard/releases/download/v1.0/app-debug.apk).
- **Or build it from source:**
```bash
./gradlew assembleDebug
```
The APK is created at `app/build/outputs/apk/debug/app-debug.apk`.

### 4. Connect and install
1. Connect the phone with the USB cable. Choose **File transfer** mode, and tap **Allow** on the "Allow USB debugging?" message.
2. Check that the phone is found. It should be listed as `device`:
```bash
adb devices
```
3. Install the app (use the real path or file name of your APK):
```bash
adb install -r app-debug.apk
```
When it finishes it prints `Success`. Open **SafeSpace Guard** on the phone and continue with **Setup & Test** below.

### Troubleshooting the install
- **Device shows `unauthorized`:** unplug the cable, plug it in again, and tap **Allow** on the phone.
- **`INSTALL_FAILED_USER_RESTRICTED` or "Install canceled":** on Samsung phones turn off **Auto Blocker** (Settings, Security and privacy, Auto Blocker). On Xiaomi or Redmi phones turn on **Install via USB** in Developer options.
- **`adb: command not found`:** ADB is not installed, or you are not in the platform-tools folder. See step 2.
- **`INSTALL_FAILED_UPDATE_INCOMPATIBLE`:** an older copy is installed with a different signature. Remove it with `adb uninstall com.safespace.guard` and install again.

### Setup & Test (after installing)
1. Open **SafeSpace Guard** on your device.
2. Choose and set a **Parent PIN**.
3. **To enable Accessibility protection:** Press and **hold the protection toggle button for 5 seconds**, enter your Parent PIN when prompted, and within 30 seconds find **SafeSpace Guard** in Accessibility Services and turn it **ON**.
4. Go back to the app and turn protection **ON** (accept the VPN permission prompt).
5. **To set up Always-on VPN:** Tap **Set up Always-on VPN**, enter your Parent PIN, and within 30 seconds tap the ⚙️ gear next to **SafeSpace Guard** and turn on both **Always-on VPN** and **Block connections without VPN**.
6. **To verify YouTube Restricted Mode:** With protection **ON**, open **youtube.com** in Chrome. Restricted Mode is switched on automatically (check the profile menu), and age-restricted videos are hidden.
7. **To test adult content detection (use an adult test device):** With protection **ON**, open an adult website in **Chrome**. Within a few seconds the phone returns to the home screen with the message "This site can't be reached". Opening the same site again shows the browser's own "This site can't be reached" page, and the domain is saved in the app's auto blocklist.
8. **To test restart protection:** Restart the phone and unlock it. After a few seconds the VPN key icon returns without opening the app.

> **Tip:** Set the app's battery usage to **Unrestricted** (Settings, Apps, SafeSpace Guard, Battery) so the system does not stop the Accessibility Guard or the restart after reboot.

> **Note:** The VPN settings, Accessibility settings, App info and uninstall screens for SafeSpace Guard are always blocked while the Accessibility Guard is on, even when protection is OFF. Entering the Parent PIN pauses the blocks for 30 seconds, then they turn back on automatically.

---

## 🔐 Privacy
- Screenshots are scored in memory by the on-device model and thrown away immediately. They are never saved, logged or uploaded.
- Only the website name (domain) and a score are kept, in the app's private storage, so a site that was blocked stays blocked.
- Website-name lookups (DNS) are forwarded to Cloudflare for Families (1.1.1.3) as a second filtering layer. No page content or screen content is ever sent.

## ⚠️ Known Limitations
- **Safe Mode and factory reset** can disable any normal app. Stopping those needs Device Owner (MDM) enrollment, which this version does not include.
- **Incognito tabs** are protected by Android from screenshots, so they cannot be scanned by the image detector (DNS filtering still applies).
- **In-app browsers** (for example inside TikTok or Instagram) do not show a readable address bar. The user is sent home when adult content appears, but the domain cannot be learned. Opening links in Chrome gives full protection.
- **AI detection is not perfect.** It can miss content or, rarely, flag a normal picture. Sites such as search engines, social networks, Wikipedia and news are never auto-blocked.

## 🙏 Credits
- [NudeNet](https://github.com/notAI-tech/nudenet) by notAI-tech (MIT license) for on-device nudity detection. The model file is unchanged except for its ONNX format version number, set to 9 for compatibility with ONNX Runtime 1.17.
- [Cloudflare for Families](https://one.one.one.one/family/) DNS as the upstream resolver.
