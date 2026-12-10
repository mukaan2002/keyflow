# Keyflow

AI writing keyboard for iOS and Android. Type in any app, tap ✦, and Keyflow fixes, improves, changes the tone of,
shortens or translates your text, then replaces it in place with one tap.

| | Android | iOS |
|---|---|---|
| Keyboard | Full QWERTY + symbols, long-press accents (incl. Polish/Turkish), auto-caps, double-space period | Same |
| AI bar | ✦ Fix / Improve, Tone ▾ (Professional, Friendly, Academic, Native speaker, Expand), Shorten, Translate ▾ | Same |
| Review | Streams in, word-level changes you can tap to keep or reject, Replace / Another / Copy, Undo for 8 s | Same |
| Language | Detected on device (TextClassifier) | Detected on device (NaturalLanguage) |
| App context (email, chat, LinkedIn…) | Yes, from the app's package name (can be turned off) | No: iOS does not tell keyboards which app they are in |
| Privacy | AI off in password and incognito fields and in excluded apps; no keystroke storage | iOS uses the system keyboard in password fields; AI off in one-time-code fields; no keystroke storage |
| API key | Encrypted with an Android Keystore key | iOS Keychain, this device only |

AI runs on the Claude API (default `claude-opus-5-5`, Sonnet 5.5 and Haiku 5.5 selectable). Each user pastes their
own API key from [console.anthropic.com](https://console.anthropic.com) into the companion app. Text is sent to
Anthropic only when the user taps an AI action.

## Layout

- `shared/prompts.json`: the AI instructions for every mode and app context. Both apps load this one file.
- `android/core`: Kotlin logic with no Android dependency (prompts, Claude streaming client, word diff). 14 tests.
- `android/app`: the keyboard (`InputMethodService`) and the Compose companion app. 6 Robolectric keyboard flow tests.
- `ios/KeyflowCore`: Swift package with the same logic. 15 tests, also run on Linux.
- `ios/Keyboard`: the keyboard extension (UIKit). `ios/App`: the SwiftUI companion app. `ios/project.yml`: XcodeGen project.
- `desktop/`: an earlier macOS/Windows version (Tauri), shelved and kept for reference.

## Android

Requirements: JDK 17 and the Android SDK (Android Studio installs both).

```sh
cd android
./gradlew :core:test :app:testDebugUnitTest   # tests
./gradlew :app:assembleRelease                # app/build/outputs/apk/release/app-release.apk
```

Install the APK (`adb install app-release.apk`, or open it on the phone), open **Keyflow**, and follow the three
setup steps: enable the keyboard, switch to it, paste your Claude API key. Release builds are signed with the
debug key so they install directly; use your own keystore before publishing to Google Play.

CI builds the APK on every push: download it from the **Mobile build and tests** run's artifacts.

## iOS

Requirements: a Mac with Xcode 16+, and [XcodeGen](https://github.com/yonaskolb/XcodeGen) (`brew install xcodegen`).

```sh
cd ios
# First set KEYFLOW_ID in project.yml to something unique, e.g. com.yourname.keyflow
xcodegen                     # creates Keyflow.xcodeproj
open Keyflow.xcodeproj
```

1. In Xcode, select the **Keyflow** and **KeyflowKeyboard** targets and set your Team under Signing & Capabilities.
   `KEYFLOW_ID` sets the app id, keyboard id, App Group and Keychain group in one place.
2. Run the **Keyflow** scheme on your iPhone.
3. On the phone: Settings › General › Keyboard › Keyboards › Add New Keyboard › Keyflow, then tap Keyflow and turn
   on **Allow Full Access** (needed for the network).
4. Open the Keyflow app and paste your API key. In any app, hold 🌐 and choose Keyflow.

Shared logic tests run anywhere Swift is installed: `cd ios/KeyflowCore && swift test`.

## What has been verified

- Android: all 20 tests pass; debug and release APKs build (release 1.8 MB, minified). The keyboard flow tests drive
  the real keyboard service against a real text field and a mock Claude server. Not yet tried on a physical phone.
- iOS: the 15 KeyflowCore tests pass on Linux and macOS. CI compiles the app and keyboard for the iOS Simulator.
  Not yet run on a simulator or iPhone, so expect some layout polish to be needed.
- No real Claude API calls were made in testing; the request format follows the current Messages API.
