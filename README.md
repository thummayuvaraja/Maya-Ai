# Maya Optical v2.0 FINAL (Android)

Your custom cinematic JARVIS-style AI companion — built to go beyond basic Skydive / Jarvis wrappers while keeping your key, screen, and Memory completely under your control.

## What's Inside
- **Full Android OS Operator (`MayaAccessibilityService`)**: Voice-controlled `tap`, `double_tap`, `long_press`, `tap_text`, `scroll`, `type`, `back`, `home`, `recents`, `notifications`, and `read_screen`.
- **Act + Guide Dual Mode (`MayaOverlayService`)**: Act performs taps/types for you; Guide draws a glowing red reticle + label without touching.
- **YouTube & Media Control (`MayaActionExecutor`)**: `play`, `pause`, `toggle`, `next`, `previous`, `stop`, plus **10s forward / 10s back** (uses Accessibility double-tap on YouTube with media key fallback) and direct in-app search (`YouTube`, `Spotify`, `Maps`, `Play Store`).
- **Privacy Superior to Joyride**:
  - **Hard Banking / UPI / Password Blocklist** (`PhonePe`, `GPay`, `Paytm`, `BHIM`, `CRED`, banks, password managers) auto-pauses screen reading and triggers a `SHIELD ON` overlay.
  - **10-Minute Auto-Off Safety Cap** + draggable floating **STOP** pill.
  - **OTP Filtering** in `MayaNotificationListener`.
- **Quick Settings Tile + Home Screen Widget**: Launch Maya in one swipe or tap.
- **Optical Core HUD**: Sharingan ↔ Mangekyo burst spin, 8 Gemini Live voices, Telugu/Hindi/Hinglish/English young friend persona, continent-textured 3D Globe, floating-label 3D OSI/Architecture Layers, formatted `T/B/M/K` Charts, Live Weather, Gemini Image Generation, Paintable Whiteboard, Rear + Selfie Camera vision, and persistent History/Memory JSON backup.

## Build on GitHub Actions
1. Unzip into a GitHub repo (keep `.github/workflows/build-apk.yml` at the root).
2. *(Optional for permanent update signing without wiping Memory)* Add these Repository Secrets under **Settings → Secrets and variables → Actions**:
   - `MAYA_KEYSTORE_BASE64`
   - `MAYA_KEYSTORE_PASS`
   - `MAYA_KEY_ALIAS`
   - `MAYA_KEY_PASS`
   (If omitted, GitHub safely falls back to debug signing so your first build succeeds immediately.)
3. Run the **Build Maya Optical v2.0 FINAL APK** workflow and download `Maya-Optical-v2.0-FINAL-apk`.

## Enable Permissions on Your Phone
After installing on Android 13–17 (OPPO ColorOS):
1. Grant **Mic**, **Camera**, **Contacts**, and **Notifications** on launch.
2. **Settings → Accessibility → Downloaded apps → Maya Controls → Enable** (if blocked on sideloaded APK, go to App Info → `⋮` → **Allow restricted settings** first).
3. **Settings → Apps → Display over other apps → Maya → Allow** (for Floating Stop Pill + Guide Mode reticle).
4. Optional: Enable **Maya Notifications** in Notification Access for safe non-OTP notification summaries.
