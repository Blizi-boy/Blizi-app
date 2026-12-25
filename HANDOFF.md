# Blizi — Handoff after Phase 1 (paused 2026-12-25)

User-facing state: **Phase 1 code is committed. Testing was stopped mid-pass because the laptop is on battery
(70%, no mains light) and the phone dropped off USB again.** Do not start Phase 2 until the user gets the
Phase 1 report and gives an explicit OK.

## What Blizi is

Jarvis-style Android assistant (Kotlin + Jetpack Compose). Master spec: `BLIZI_BUILD_PROMPT.md`.
User's only interface photo: `interface/reference-idle.jpeg` (738x1599, tracked in git — do not lose it).

- Package / applicationId: `ai.blizi.app` · versionName `0.1.0` · versionCode 1 · minSdk 26 · target/compileSdk 35
- Build stack (pinned to cached artifacts): Gradle 8.9 wrapper, AGP 8.7.3, Kotlin 2.0.21, KSP 2.0.21-1.0.28,
  Compose BOM 2024.12.01 (material3 1.3.1), Room 2.6.1, OkHttp 4.12.0, kotlinx-serialization-json 1.7.3.
- Build/test commands (use the wrapper, host has no `gradle` on PATH):
  - `.\gradlew.bat :app:assembleDebug`
  - `.\gradlew.bat :core:common:test :feature:brain:testDebugUnitTest :feature:voice:testDebugUnitTest`
  - `.\gradlew.bat :core:data:connectedDebugAndroidTest` (needs the phone)
  - `.\gradlew.bat :app:lintDebug`
- Tooling on this PC: JDK 17 at `%USERPROFILE%\tools\jdk\jdk-17.0.21.1+2`, Android SDK at
  `%LOCALAPPDATA%\Android\Sdk`, Gradle 8.9 at `%USERPROFILE%\tools\gradle\gradle-8.9\bin\gradle.bat`,
  adb at `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`, Node v26 at `C:\Program Files\nodejs\node.exe`
  (has built-in `node:sqlite`; the phone has **no** `sqlite3` binary), PowerShell 5.1 (no `&&`, no `-SkipHttpErrorCheck`).

## Modules

| Module | Type | Contents |
|---|---|---|
| `:core:common` | pure JVM | `BliziInfo`, `LogLevel`, `LogRecord`, `BliziLog`, `LogStore`, `ConnectionResult`, `SecretRedactor` |
| `:core:data` | Android lib + Room/KSP | `KeystoreSecretStore` (AES-256-GCM via AndroidKeyStore, key alias `blizi_master_key_v1`, prefs `blizi_secrets`, values = Base64(iv ‖ ciphertext ‖ tag)), `SecretStore`, `SecretKeys`, `SettingsRepository` (non-secret prefs `blizi_settings`), `BliziDatabase` (`blizi.db`, table `logs`), `DatabaseLog` |
| `:core:ui` | Compose lib | `BliziTheme`/`BliziPalette` (dark cyan), `BliziTopBar`, `StatusBadge` |
| `:feature:brain` | Android lib | `NvidiaApi.verifyKey()` |
| `:feature:voice` | Android lib | `FishAudioApi.verify()` |
| `:feature:settings` | Compose lib | `SettingsViewModel` + `SettingsScreen` |
| `:feature:logs` | Compose lib | `LogsViewModel` + `LogsScreen` |
| `:app` | application | `BliziApplication`, `AppContainer` (manual DI), `MainActivity`, `BliziNavHost`, `HomeScreen` (placeholder Home, NOT the photo UI), manifest/icon/resources |

## How Phase 1 works

- **Keys**: never loaded from `local.properties`, never hardcoded, never logged, never shown back into UI fields.
  `SettingsViewModel` keeps transient input in memory; saved keys are only decrypted at save/test time.
  `allowBackup=false`, `fullBackupContent=false`, `dataExtractionRules` exclude everything, `usesCleartextTraffic=false`.
- **Logging**: `DatabaseLog` redacts every line with `SecretRedactor` (known secrets exact-match + `nvapi-…`,
  `sk-fish-…`, `Bearer …`, Authorization headers, JSON secret fields, query params, `*api_key*=` assignments)
  before writing logcat tag `Blizi/<Tag>` and the Room `logs` table. Logs screen: newest first, level chips
  (All/Debug/Info/Warn/Error), clear-with-confirm dialog (confirm writes "Logs cleared by user").
- **Test connection — NVIDIA**: `POST https://integrate.api.nvidia.com/v1/chat/completions`,
  model `z-ai/glm-5.3-flash`, 4 max tokens, temperature 0, stream false, timeouts connect 10 s / read 20 s /
  call 30 s. A tiny completion is used because `/v1/models` answers 200 even without a valid key.
  `/v1/models` research (2026-12-25): only ~33 models live; `meta/llama-3.1-8b-instruct`,
  `deepseek-ai/deepseek-v4-flash`, `openai/gpt-oss-20b`, `nvidia/llama-3.3-nemotron-super-49b-v1` are 410 retired.
  Revisit the test model in Phase 3 when the real brain model is chosen.
- **Test connection — Fish Audio**: `GET https://api.fish.audio/apikey/self` with `Authorization: Bearer <key>`
  (Bearer is confirmed by the live OpenAPI spec at `https://api.fish.audio/openapi.json`), then if a voice ID is
  present `GET /model/{id}` (URL-encoded path segment) and requires `state == "trained"`; if `effective_scopes`
  is non-empty it must contain `tts:write`. `GET /model` itself is public, so it is only a voice-ID check and
  runs after the key check. No TTS call is made in Phase 1.
- **UI**: Home ("BLIZI", PHASE 1 badge, config rows for NVIDIA key / Fish key / Voice model ID, address,
  Open settings, View logs); Settings (NVIDIA card, Fish Audio card, Personality "Form of address" default
  "Sir", About); Logs. No photo/voice/brain behavior yet — that starts in Phase 2.

## Verified (what actually ran)

Host (2026-12-25, before commit):
- `:core:common:test` — 11/11 `SecretRedactorTest` pass.
- `:feature:brain:testDebugUnitTest` — 9/9 `NvidiaApiTest` pass (MockWebServer: 200/401/403/404/410/429/5xx,
  network failure, blank key; asserts Bearer header and that the key never appears in messages).
- `:feature:voice:testDebugUnitTest` — 11/11 `FishAudioApiTest` pass (valid + trained, missing voice ID,
  401, 404 voice, training state, missing `tts:write`, no `effective_scopes`, 5xx, network failure, blank key,
  malformed JSON).
- `:app:assembleDebug` — BUILD SUCCESSFUL, `app/build/outputs/apk/debug/app-debug.apk` (10,771,749 bytes).
- `:app:lintDebug` — BUILD SUCCESSFUL, 0 errors; warnings are only GradleDependency / AndroidGradlePluginVersion /
  ObsoleteSdkInt (newer versions available).
- `:core:data:assembleDebugAndroidTest` — BUILD SUCCESSFUL.

On the phone (TECNO KL7, Android 14 / SDK 34, serial `13016374BW000173`, debug build):
- APK installed with `adb install -r` (Success).
- `:core:data:connectedDebugAndroidTest` — **7/7 Keystore instrumented tests passed** (round-trip, tamper/wrong-key
  rejection, persistence, remove, etc.).
- App launched to Home; Home initially showed all three "Not set" then (after the user entered real keys in
  Settings while tests ran) showed **Set / Set / Set**, address "Sir". Screenshots in git-ignored
  `artifacts/phase1/` (`01_home.png`, `02_settings_top.png`, `03_nvidia_test_result.png`).
- Settings with keys saved shows "Key saved" badges and empty secret fields (saved keys are not loaded back into UI).
- "Remove saved key" is shown when a key exists.
- On-device `Test connection` with the user's real saved keys:
  - **Fish Audio: HTTP 401 "Key rejected (HTTP 401)"** — 8 attempts (23:45:34–23:47:25 UTC). Consistent rejection;
    endpoint + Bearer header confirmed against the live OpenAPI spec. Most likely the saved key is wrong/incomplete
    — needs the user to re-copy it from Fish Audio. Voice `/model/{id}` lookup therefore never ran live.
  - **NVIDIA: timed out** — 3 attempts: one `InterruptedIOException` (30 s call timeout) and two
    `SocketTimeoutException` (20 s read/10 s connect). From the PC the same endpoint answers in ~1.3 s, and the
    phone was on mobile data (no Wi-Fi) — most likely a phone-network reachability problem. Needs Wi-Fi retry.
  - Because of the above, a **successful real-key Test connection is still unverified on device** (success path
    is covered only by MockWebServer unit tests).
- Leak scans done at 00:49 UTC: pulled `blizi.db` + WAL + SHM (26 log rows) — raw scan 0 matches for `nvapi-`,
  `sk-fish-`, `Bearer `; `shared_prefs/blizi_secrets.xml` raw — 0 matches for key shapes (only Base64 ciphertext);
  logcat at that moment — 0 matches; `artifacts/phase1/*` — 0 matches. Saved key lengths are consistent with
  real-format keys (70-char plaintext equivalents; 32-char voice ID) — no key material printed anywhere.

## Pending checks (not done — phone dropped off USB, user said "Stop testing")

1. **Persistence across cold start**: force-stop + relaunch Blizi, confirm Home still shows Set/Set/Set
   (i.e. saved keys decrypt with the Keystore key after process restart), and the log "App started" is appended.
   (The saved-keys state was only observed in the process that saved them.)
2. **Logs screen on device**: open from Home; verify rows newest-first and redacted; tap Debug/Info/Warn/Error/All
   chips (empty-state text "No error entries." etc.); open Clear-logs confirm dialog; verify Cancel keeps rows and
   confirm actually clears (DB count goes to 1: "Logs cleared by user"); screenshot(s).
3. **Remove saved key** flow on device (confirm dialog-less removal in current code), including that Test then asks
   for a key. Do not remove the user's real keys without asking — they were entered by the user.
4. **Real-key success path** for NVIDIA and Fish Audio after the user fixes the Fish key and retries on Wi-Fi
   (expected messages: "Connected. z-ai/glm-5.3-flash responded." / "Key verified. Voice model "<title>" is ready.").
5. **Fish voice model lookup against live API** (`GET /model/{id}`, state trained) — blocked behind key 401.
6. **Invalid-key behavior on device** (e.g. dummy `nvapi-…` → 403/401, dummy Fish key → 401): covered by unit
   tests, not exercised on the phone (would require replacing/removing saved keys).
7. Final leak scan after the remaining tests (DB, prefs, logcat, screenshots) and final report to the user.
8. Phase 1 report + wait for explicit OK before Phase 2.

## Device / repo state at hand-off

- Phone: TECNO KL7 debug build `ai.blizi.app` 0.1.0 installed, process was alive (pid 23979) with the user's
  NVIDIA key, Fish Audio key and voice model ID saved in `shared_prefs/blizi_secrets.xml` (ciphertext only).
  Phone disconnected from USB again right after the user's last answer — reconnect + unlock + accept debugging prompt;
  `adb devices -l` must list `13016374BW000173 device`.
- Logs DB on phone had 26 rows when last pulled (2026-12-25 00:49 UTC). A copy was pulled to
  `%TEMP%\blizi_inspect\` for node:sqlite inspection (delete it if cleaning temp).
- Git: single commit on `main` with all source above + this file; identity `Blizi Dev <dev@blizi.local>`.
  `artifacts/` (screenshots, ui dumps, `ui.ps1` helper) and `local.properties` are git-ignored and NOT committed.
- Safety: the user's API keys were never written to any repo file, log, DB or commit. **Incident:** during device
  automation one `uiautomator` dump briefly captured another foreground app (a Google Docs note containing what
  looked like API keys); those local dump/screenshot files were deleted immediately, the keys were not copied or
  used, and all `artifacts/phase1/*` files were scanned to confirm no key-shaped strings remain. Treat any key
  that was visible in that note as exposed to this session's transcript and consider rotating it.

## Suggested next session (after phone is charged/connected)

1. `adb devices -l`; open Blizi; re-read this file.
2. Run pending checks 1–2 with the focus-guarded helper `artifacts/phase1/ui.ps1`
   (`Set-ExecutionPolicy -Scope Process Bypass -Force; . .\artifacts\phase1\ui.ps1`). It refuses to tap unless
   `mCurrentFocus` contains `ai.blizi.app` — the phone's user uses it concurrently, so always guard.
   `Swipe-Up`/`Swipe-Down`, `Tap-Text`, `Tap-Desc`, `Tap-Edit`, `Hide-Keyboard`, `Shot` are available.
3. To inspect logs: `cmd /c "adb exec-out run-as ai.blizi.app cat databases/blizi.db > out.db"` (plus `-wal`, `-shm`),
   then read with Node (`node:sqlite`, `DatabaseSync`); table `logs(id, timestampMs, level, tag, message)`.
4. If the user re-enters keys or switches to Wi-Fi, run Test connection and record outcomes (do not print keys).
5. Finish pending checks 4–7, scan for leaks, report results honestly, then wait for OK before Phase 2.

## Phase 2 reminders (from the build prompt / earlier agreement)

- Use only the user's photo `interface/reference-idle.jpeg`; do not redraw it. If rotating rings or hiding baked
  text would leave holes/patches, stop and tell the user which clean image is needed.
- Layering: photo background + Compose overlays; show the user a phone screenshot before starting Phase 3.
- After every phase: report what was actually tested and what was unverified/failed, then wait for the user's OK.
