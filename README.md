# TCL 40" Android TV Remote (RC902V Layout)

Native Android remote control app built in Kotlin to match the physical **TCL RC902V** remote layout over Wi-Fi using the **Android TV Remote Protocol v2**.

## Button Layout (Matching Physical Remote)
- **Top Row:** Mute | LED transmit indicator | Power
- **Row 2:** Watchlist (Bookmark) | Google Assistant | Settings
- **D-Pad / Touchpad Mode Toggle:**
  - **D-Pad:** Sculpted circular light-grey navigation ring (Up/Down/Left/Right with hold-to-repeat) + matte dark center **OK** button
  - **Touchpad:** Smooth gesture pad — swipe to navigate, tap for **OK**, long-press for **Back**, two-finger vertical swipe for **Volume +/-**
- **Row 4:** Back | Home | Live TV / Guide
- **Row 5–6:** Input / Source & Menu | Vertical Volume Rocker (`+` / `−`, hold-to-repeat) | `P+` / `P−` (hold-to-repeat)
- **Row 7:** Switch (Last Channel; long-press = Info) | Keyboard (`TV par type karein`) | Number Pad (`0–9`, Media Controls, CC/Info, Color Keys)
- **Bottom White Pill Shortcuts (long-press any button to customize its link/package):**
  - `NETFLIX` | `prime video`
  - `Guard` | `Media`
  - `YouTube` | `TCL CHANNEL`

## How It Works
- **Wi-Fi Discovery:** Automatically scans the local Wi-Fi network for Android TVs (`_androidtvremote2._tcp.`).
- **Manual IP Entry:** Also supports entering the TV IP address directly from *TV Settings → Network & Internet → Wi-Fi*.
- **Pairing:** Mutual TLS over port `6467` (`polo.proto`) with a persistent self-signed RSA-2048 certificate and 6-character hex PIN verification.
- **Control:** Mutual TLS over port `6466` (`remotemessage.proto`) supporting keys, hold-to-repeat, live volume badge, IME text input, and app deep links.
- **Bonus:** Physical phone volume buttons also adjust TV volume while connected.

## Build
```bash
gradle testDebugUnitTest assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`
