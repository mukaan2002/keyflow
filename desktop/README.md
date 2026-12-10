# Keyflow

**Write anywhere. Improve instantly. Never switch tabs.**

Keyflow is a system-wide AI writing assistant for macOS and Windows. Select text in any app, press
**Ctrl + Shift + Space**, and a small floating toolbar suggests a better version. Press **Enter** and the
selection is replaced in place.

<p>
<img src="docs/screenshots/toolbar-light.png" width="520" alt="Keyflow toolbar, light mode"><br>
<img src="docs/screenshots/toolbar-dark.png" width="520" alt="Keyflow toolbar, dark mode">
</p>

## What's in this MVP

| MVP requirement | How it works |
|---|---|
| System-wide selection + shortcut | Global hotkey (customisable). Keyflow copies the selection via a synthesized Cmd/Ctrl+C, then restores your clipboard. |
| AI grammar & spelling correction | **Fix** runs automatically when the toolbar opens and changes as little as possible. |
| Floating minimalist toolbar | ✦ Fix · Improve · Tone · Shorten · Translate, opened next to the mouse cursor. Word-level diff preview; click any change to keep the original. |
| One-click replacement | **Replace** (or Enter) pastes the result over the selection, then restores the clipboard. Cmd/Ctrl+Z in the app undoes it; the tray menu also has "Undo last replacement". |
| Professional / casual / academic modes | Under **Tone**: Professional, Friendly, Academic, Native speaker, Expand. Also a default style and per-app styles in Settings. |
| Automatic language detection | Local, offline detection (`whatlang`) feeds the model; it always answers in the text's language, including mixed-language text. |
| Customisable shortcuts | Shortcut recorder in Settings › Shortcut. |
| Light and dark mode | System / Light / Dark, applied live to both windows. |
| Essential privacy controls | Skips password/secure fields, per-app exclusions (password managers excluded by default), no keystroke logging, API key in the OS keychain, content-free local stats, optional local AI via Ollama. |

Also included: context awareness (Gmail, LinkedIn, WhatsApp, Slack/Teams, Word/Docs… detected from the app and
window title), personal dictionary, "Alternative" (regenerate), copy instead of replace, launch at login,
pause, writing statistics.

### Keyboard (toolbar)

`Enter` replace · `1`–`5` Fix / Improve / Tone / Shorten / Translate · `←` `→` choose in a row · `R` another version ·
`D` changes ↔ clean text · `Cmd/Ctrl+C` copy · `Esc` close

## Build and run

You need **Node.js 20+** and **Rust (stable)**: <https://rustup.rs>.

**macOS:** Xcode Command Line Tools (`xcode-select --install`).
**Windows:** Microsoft C++ Build Tools ("Desktop development with C++") and WebView2 (preinstalled on Windows 10/11).

```bash
npm install
npm run tauri dev        # run in development
npm run tauri build      # make an installer: .dmg/.app on macOS, .msi/.exe on Windows
```

Installers land in `src-tauri/target/release/bundle/`.

**First launch:** Settings opens. Paste an Anthropic API key (create one at console.anthropic.com › API keys) and click
**Test**. Keyflow lives in the menu bar (macOS) or system tray (Windows); closing Settings keeps it running.

### Permissions

- **macOS: Accessibility is required.** System Settings › Privacy & Security › Accessibility › enable Keyflow.
  Without it, macOS silently blocks the copy/paste keystrokes and the password-field check. Keyflow prompts for it and
  links there. When you run with `npm run tauri dev`, macOS asks for the permission for your terminal app instead.
  After a rebuild you may need to remove and re-add the entry, because unsigned builds change identity.
- **Windows:** nothing to grant. Windows does not let a normal app type into apps running **as Administrator**, so
  Keyflow can't replace text there unless Keyflow also runs elevated.
- **Unsigned builds:** macOS Gatekeeper and Windows SmartScreen warn on first open. Right-click › Open on macOS, or
  "More info › Run anyway" on Windows. Code signing is the next step for distribution.

## Architecture

```
src-tauri/src/            Rust core (Tauri 2)
  lib.rs                  app wiring: shortcut flow, windows, tray, commands
  platform/               OS layer, one module per OS, same functions
    macos.rs              AX API (secure fields, window title), Quartz key events, NSWorkspace
    windows.rs            UI Automation (IsPassword), SendInput, Win32 foreground window
    linux.rs              xdotool backend (used for automated tests; not a product target)
  capture.rs              clipboard-based selection capture and replacement with clipboard restore
  ai/
    mod.rs                AiProvider trait + provider registry  <- add new model vendors here
    anthropic.rs          Claude Messages API, streaming (SSE), refusal fallback
    ollama.rs             local models via Ollama (nothing leaves the machine)
    prompts.rs            mode prompts; selected text is treated as data, never as instructions
  language.rs             offline language detection
  context.rs              app/site to tone context (Gmail, Slack, WhatsApp, …)
  settings.rs secrets.rs stats.rs
src/                      UI (TypeScript, no framework, ~35 KB)
  toolbar/                floating toolbar
  settings/               settings dashboard
  shared/                 design tokens, theme, IPC types, diff, shortcut recorder
```

**Why Tauri:** it uses the OS's own webview, so Keyflow idles at tens of MB of RAM instead of hundreds with
Electron, and the installer is a few MB. The native work (key events, accessibility, credential store) is direct Rust
calls into each OS's APIs.

**Swapping models:** implement `AiProvider` (one async `transform` method that streams text) and add it to
`ai::provider_for`. The default is Claude Opus 5.5 with low effort for speed. Sonnet 5.5 and Haiku 5.5 can be
chosen in Settings, and Local (Ollama) works offline.

**Adding an OS:** add `platform/<os>.rs` with the same seven functions as `macos.rs`.

## Testing

```bash
npm test                                        # diff + shortcut recorder (vitest)
cargo test --manifest-path src-tauri/Cargo.toml # 20 Rust unit tests: prompts, SSE parsing, settings, context, language, stats
tests/e2e/linux_e2e.sh                          # full app under Xvfb against a mock Claude server
```

The end-to-end script launches the real Keyflow binary and a GTK text editor, selects text, presses the global
shortcut, waits for the streamed suggestion, presses Enter, and checks the editor now holds the corrected text and
the user's clipboard was restored.

## Verified vs. not yet verified

**Verified (in a Linux CI container):**
- Rust core builds; 20 unit tests and 9 frontend tests pass.
- The macOS (`aarch64-apple-darwin`) and Windows (`x86_64-pc-windows-msvc`) code type-checks and passes clippy
  with no warnings.
- End-to-end on Linux/X11 with the real binary: global shortcut → selection capture → streamed AI response →
  diff preview → per-change accept → in-place paste → clipboard restored. Also tested: empty-selection notice,
  keyboard-only Translate, Esc returning focus, dark mode, settings window, single-instance relaunch.
- The request sent to the Claude API (model, headers, streaming, fallback) was checked against a mock server.
  **No call to the real Claude API was made**, because no key was available here.

**Not yet verified (needs a real Mac and Windows PC):**
- The macOS and Windows backends running for real: key synthesis, password-field detection, refocusing the original
  app, toolbar transparency and focus behaviour. They compile, but nobody has run them yet.
- Behaviour in specific apps (Electron apps like Slack, Word, browsers).
- Launch at login and the installers.

## Known limitations

- Clipboard restore covers text and images. Other clipboard formats (copied files, rich text) are not put back after
  a Keyflow action.
- Linux secure-field detection is not implemented (Linux is only a test target).
- The spec's inline underlines while typing, offline spell-check, and learning your writing style are planned after
  the MVP. They need a continuous text-observation layer, which the MVP doesn't include on purpose.
- The toolbar opens at the mouse cursor, not the text caret.
