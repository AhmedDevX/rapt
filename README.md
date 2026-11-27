# Rabt (ربط)

Rabt links your **Android phone** and your **Windows laptop** over the same Wi-Fi. No account, no server, no cloud, no cost, no ads. MIT licensed.

![Windows app](docs/ui-sheet.png)
![Android app](docs/android-sheet.png)

## What it does
| Feature | Details |
|---|---|
| Clipboard | Copy on the laptop and it appears on the phone automatically. Phone to laptop: see "Clipboard limits" below. |
| Notes and tasks | Edit on either device. Synced within about a second, works offline and merges later. |
| Files | Browse shared folders from the phone, download to `Downloads/Rabt`, upload from the phone. Optional "whole laptop" mode (off by default). Progress, speed and time left are shown on both sides. |
| Media | Search and stream laptop videos and music on the phone, with seeking. |
| Remote | Phone as touchpad, keyboard, volume, media keys and slide clicker for the laptop. Mouse and scroll use a UDP fast path. |

## Install and run

### Windows (laptop)
Option A, from a Release: download `Rabt-vX.Y.Z.exe` from the Releases page and run it.
Option B, from source (needs only Python 3.9+ from python.org, tick "Add python.exe to PATH"):
1. Download or clone this repo.
2. Double-click `windows/run.bat` (or run `py windows/rabt_host.py`). Nothing to pip install.
3. Windows Firewall asks once: allow **Private networks**. This covers the phone connection (TCP 45455), discovery (UDP 45454) and remote control (UDP 45456).
4. The Rabt window opens in an Edge app window (Chrome, then your default browser, as fallbacks). Add folders under **Files & access** and read the 6-digit code on **Connect**.

### Android (phone)
Option A, from a Release: download `Rabt-vX.Y.Z.apk`, open it, allow "install unknown apps". It is signed with a debug key, so Android may warn you.
Option B, build it: open the `android` folder in Android Studio and run Build > Build APK, or `cd android && gradle :app:assembleRelease` (JDK 17, Android SDK 34). The APK is `android/app/build/outputs/apk/release/app-release.apk`.

Open Rabt, tap **Find laptops**, enter the code. Allow notifications: the small "connected" notification keeps sync alive. Set Rabt's battery use to "Unrestricted" so Android doesn't stop it.

## Clipboard limits
Android does not let an app read the clipboard in the background, so a fully silent phone-to-laptop copy is not possible without root or adb. Rabt gives these ways, all one action:
- "Send automatically when I open Rabt" switch (sends whatever is on the clipboard when the app opens).
- "Send clipboard" button in the Rabt notification.
- Quick Settings tile.
- Share > Send to laptop.
The Clipboard tab shows whether the last send worked. Android 12+ shows a small "pasted from clipboard" toast; that is Android.

## Desktop app notes
- The UI is a local web page served on `127.0.0.1:45457` only, protected by a random per-run key, host and origin checks. Other devices on your Wi-Fi cannot reach it. The phone API is on port 45455.
- Closing the window quits Rabt after about 10 seconds. Turn on "Keep running when window closes" in the sidebar to keep syncing in the background; run Rabt again to reopen the window; "Quit Rabt" stops everything. There is no system-tray icon.
- Add folder uses a native dialog from tkinter (included with python.org Python).

## Honest limits
- **Same Wi-Fi only.** No internet mode yet. Pairing and transport are designed so it can be added (see PROTOCOL.md).
- **Traffic is plain HTTP**, not encrypted. Anyone sniffing your Wi-Fi could read it. Pairing needs the code and tokens are random, but use a network you trust. This matters most for **Whole laptop** mode, which lets a paired phone read, copy and upload any file on the laptop. It is off by default and asks for confirmation. TLS with pinning is the first item for an internet mode.
- The laptop must be on with Rabt running to reach its files.
- Guest Wi-Fi or router "client isolation" blocks discovery and connection.
- Remote control cannot type into admin (UAC) windows or the lock screen.
- Some video formats (MKV/HEVC) may not play on the phone; download them instead.
- After a phone restart, open Rabt once to restart sync.
- Laptop-side transfer progress covers uploads from the phone. Downloads show progress on the phone only.
- Not in this version: screen mirroring, phone control, camera.
- **Tested** by automated tests (laptop core and UI API), the real Android UI rendered with Robolectric against a real host, and the desktop UI rendered in headless Chrome. **Not tested on real hardware** during development: a physical phone, real Windows/Edge, the Windows clipboard API, and the folder dialog. Please report bugs.

## Tests
```
python tests/test_core.py   # laptop core: pairing, clipboard, sync, file safety, uploads, streaming, remote control, discovery
python tests/test_ui.py     # desktop UI API: auth, host/origin checks, every action
```
Android screenshot test: `cd android && gradle :app:testDebugUnitTest` (needs the demo host from `tests/dev/demo_host.py`, which uses pair code 123456; paths in `tests/dev` are for development).

## Releases
Push a tag like `v2.2.1`. The workflow in `.github/workflows/release.yml` builds the APK (Ubuntu) and a single `Rabt.exe` with PyInstaller (Windows), and attaches both to a GitHub Release. You can also run it by hand from Actions; then the files appear as run artifacts.

## Layout
`android/` Kotlin app, no third-party libraries. `windows/` Python host (`rabt_core.py` API, `rabt_ui.py` window server, `ui/index.html`, `rabt_rc.py` remote control). `PROTOCOL.md` API description.

## Licence
MIT, see LICENSE.

---
## بالعربي
**ربط** بيوصّل موبايل أندرويد بلابتوب ويندوز على نفس الواي فاي. من غير حساب ولا سيرفر ولا تكلفة. مفتوح المصدر (MIT).

**الميزات:** clipboard مشترك، ملاحظات ومهام متزامنة، تصفح الملفات وتنزيلها ورفعها مع شريط تقدم، تشغيل فيديو وصوت اللابتوب على الموبايل، والموبايل يتحول لماوس وكيبورد وريموت.

**ويندوز:** نزّل ملف exe من صفحة Releases، أو ثبّت Python وشغّل `windows/run.bat`. وافق على الـ Firewall للشبكات الخاصة. ضيف الفولدرات من "Files & access" وخد الكود من "Connect".
**أندرويد:** نزّل ملف APK من Releases وثبّته، افتح التطبيق، اضغط Find laptops، وأدخل الكود.

**نسخ الـ clipboard من الموبايل:** أندرويد يمنع القراءة في الخلفية، فالأسرع: مفتاح "الإرسال التلقائي عند فتح التطبيق"، أو زر الإشعار، أو الاختصار السريع، أو Share > Send to laptop.

**حدود صريحة:** نفس الواي فاي بس، والاتصال HTTP بدون تشفير، وخيار "كل اللابتوب" مقفول افتراضيا وخطير على شبكة مش موثوقة. ما اتجرّبش على موبايل أو ويندوز حقيقي أثناء التطوير.

## Changelog
- 2.2.1: Fixed the desktop window sometimes showing only "Open Rabt from its own window." The launch key is now exchanged for a cookie and redirected to a clean URL, and each launch uses a fresh browser profile so no old window or stale cookie is restored. Rabt never opens a normal browser tab: if neither Edge nor Chrome is found, it shows a message and exits. Add folder now uses a native Windows dialog (PowerShell), which also works in the .exe.
- 2.2.2: Fixed a second copy of Rabt silently sharing the same ports on Windows (so the new window talked to an old, invisible copy and showed "out of date"). Ports are now exclusive; starting Rabt while it is already running just reopens its window. If an old Rabt still holds the phone port, a message tells you to close Rabt.exe in Task Manager. The app window starts with Edge sync and sign-in prompts turned off.
