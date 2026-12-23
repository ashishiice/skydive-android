# Skydive for Android (by Hermes)

A voice-first phone-use agent for Android — an on-device take on OpenAI's Skydive.
Say (or type) what you want. Skydive reads the screen, asks an LLM what to do next,
and taps / scrolls / types until the job is done. Works with **any OpenAI-compatible
API key**: OpenRouter, Ollama Cloud, Google Gemini (OpenAI-compat), Kimi, or any
custom endpoint (e.g. a local Ollama).

## Install

1. Copy `Skydive-1.0.apk` to the phone (Telegram / Drive / USB).
2. Tap it → allow "install from this source" → Install.
3. Open **Skydive**.
4. Tap **Enable Accessibility Service →**, find **Skydive** in Settings → Accessibility → turn it on.
5. Tap **Settings**: pick a provider preset (OpenRouter by default), paste your API key, tap **Test connection** → **Save**.
6. Tap the big blue mic and say something like: *"Open WhatsApp and send Mom the message I'm running late"*.

## What it does

- Reads the accessibility tree of the current screen as a numbered list (`[3] Button "Send" ...`)
  and, if a vision model is configured, also sends a screenshot.
- One JSON action per step: `click`, `long_click`, `type`, `scroll`, `swipe`, `tap`,
  `back`, `home`, `recents`, `notifications`, `open_app`, `wait`, `done`.
- Runs in a foreground service with a notification (Stop button) — you can watch the live step log in the app.
- **Safety:** before it clicks anything that looks like send / pay / delete / buy / call / submit etc.,
  it posts a high-priority notification with **Allow / Deny** and waits up to 90 s. You can also turn
  the confirmation off per action type in Settings.
- Voice input: Android's speech recognizer (en-IN). A Quick Settings tile ("Skydive") opens the app and starts listening.
- Works with text-only models too: if the model rejects the screenshot it automatically continues text-only.

## Providers (Settings presets)

| Preset | Base URL | Default model |
|---|---|---|
| OpenRouter | https://openrouter.ai/api/v1 | google/gemini-3.8-flash (vision) |
| Ollama Cloud | https://ollama.com/v1 | deepseek-v4.1-flash:1214 |
| Google Gemini (OpenAI-compat) | https://generativelanguage.googleapis.com/v1beta/openai | gemini-3.5-flash |
| Kimi / Moonshot | https://api.moonshot.ai/v1 | kimi-k2.6 |
| Custom | any OpenAI-compatible /chat/completions | any |

## Build

```
cd skydive-android
./gradlew.bat assembleRelease
# app/build/outputs/apk/release/app-release.apk
```

- Kotlin? No — plain Java, minSdk 26, targetSdk 34, AGP 8.7.3, Gradle 8.11.1, JDK 17.
- Signing: `skydive.keystore` (alias `skydive`, password `skydive123` — change for real distribution).
- Source layout: `app/src/main/java/com/hermes/skydive/`
  - `MainActivity.java` — mic + task box + live log
  - `SettingsActivity.java` — provider, key, model, toggles, test
  - `AgentService.java` — AccessibilityService: screen tree snapshot, action execution, screenshot
  - `AgentFgService.java` — foreground service: the agent loop, confirmations, notifications
  - `LlmClient.java` — OpenAI-compatible HTTP client
  - `Prompts.java` — the system prompt
  - `SkydiveTile.java` — Quick Settings tile
