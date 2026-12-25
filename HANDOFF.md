# Blizi - Handoff after Phase 2 + system presence plan (2026-12-25)

User-facing state: **Phase 2 (photo-orb interface + six animated preview states) is implemented, host-tested and
committed as version 0.2.0. The 0.2.0 APK has since been installed on the phone (`adb install -r` reported
"Success"; versionCode 2 / versionName 0.2.0), but the agent has NOT launched it, seen it on screen or run any
on-device checks - the user is testing the interface themselves.** Per the standing rules, Phase 3 must not start
until a **phone screenshot of the Phase 2 interface is captured and shown to the user** and the user gives an
explicit OK.

Later on 2026-12-25 the user added a new goal: **Blizi should feel like she IS the phone** - settable as Home
screen and default Digital Assistant, available in the background, starts after reboot, controls any app and
supported system settings, with the limits Android imposes without root. They asked for **plan only; do not start
Phase 3**. Only `BLIZI_BUILD_PROMPT.md` and this file were changed (no code, manifest, permissions or version
changes). The master plan is now 10 phases; see **System presence plan** below.

## What Blizi is

Jarvis-style Android assistant (Kotlin + Jetpack Compose). Master spec: `BLIZI_BUILD_PROMPT.md`.
User's only interface photo: `interface/reference-idle.jpeg` (738x1599, tracked in git — do not lose it).

- Package / applicationId: `ai.blizi.app` · versionName `0.2.0` · versionCode 2 · minSdk 26 · target/compileSdk 35
  (`BliziInfo.VERSION = "0.2.0"`, `BliziInfo.PHASE = 2`).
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
  PowerShell 5.1 gotcha: always pass `-Encoding UTF8` when reading/rewriting repo files — the default
  `Get-Content -Raw` + `Set-Content` round-trip mangled `·`/`…` in the new Kotlin files once (fixed, verified by
  code-point scan); PowerShell 5.1 cannot use `&&`, and binary pulls use `cmd /c "adb exec-out ... > file"`.

## Modules

| Module | Type | Contents |
|---|---|---|
| `:core:common` | pure JVM | `BliziInfo`, `BliziMode` (six states + `next()`), `OrbDynamics` (pure motion/timing/audio math), `LogLevel`, `LogRecord`, `BliziLog`, `LogStore`, `ConnectionResult`, `SecretRedactor` |
| `:core:data` | Android lib + Room/KSP | `KeystoreSecretStore` (AES-256-GCM via AndroidKeyStore, key alias `blizi_master_key_v1`, prefs `blizi_secrets`), `SecretStore`, `SecretKeys`, `SettingsRepository` (non-secret prefs `blizi_settings`), `BliziDatabase` (`blizi.db`, table `logs`), `DatabaseLog` |
| `:core:ui` | Compose lib | `BliziTheme`/`BliziPalette` (dark cyan), `BliziTopBar`, `StatusBadge` |
| `:feature:brain` | Android lib | `NvidiaApi.verifyKey()` |
| `:feature:voice` | Android lib | `FishAudioApi.verify()` |
| `:feature:settings` | Compose lib | `SettingsViewModel` + `SettingsScreen` |
| `:feature:logs` | Compose lib | `LogsViewModel` + `LogsScreen` |
| `:feature:interface` | Compose lib (new in Phase 2) | layer PNGs + `OrbClock.kt`, `BliziOrb.kt`, `BliziInterfaceScreen.kt`, `BliziHomeRoute.kt`, `InterfaceStyle.kt`. **Gradle namespace / Kotlin package is `ai.blizi.feature.orb`** because Gradle rejects `interface` (Java keyword) in a namespace; the module path is still `:feature:interface`. |
| `:app` | application | `BliziApplication`, `AppContainer` (manual DI), `MainActivity`, `BliziNavHost`, `HomeScreen` (now a thin `HomeRoute`: maps `SettingsRepository.keyStatus` → `InterfaceSetup` booleans + address name, logs preview changes, hosts `BliziHomeRoute`), manifest/icon/resources |

## How Phase 2 works

### Photo layers (user's photo only; no repaint/restyle)

- The full reference JPEG is not used as a page background because its baked labels (`ONLINE`, `AUDIO · IDLE`,
  `TAP THE ORB TO SPEAK`, `INTERFACE PROTOTYPE — NO BACKEND CONNECTED`, sample bubble, input placeholder,
  `UI SHELL · VOICE & AI NOT WIRED`) would be false in the real app and covering them would need painted patches.
- Instead the clean orb/dial circle was extracted from `interface/reference-idle.jpeg` (orb centre `(367.5, 287.0)`,
  448 px source square, 2× Catmull-Rom upscale → 896×896 RGBA) by radius only. Generated files in
  `feature/interface/src/main/res/drawable-nodpi/` (source pixels, circular alpha masks, no drawn text):
  - `blizi_orb_dial.png` (940,014 B): full disk, opaque to `r 209.8 px`, alpha fade `209.8 → 215.5` (source radii).
  - `blizi_orb_arcs.png` (312,608 B): annulus, alpha fade-in `131.9 → 132.9`, opaque, fade-out `166.9 → 168.4`.
  - `blizi_orb_core.png` (357,754 B): central orb with the baked `BLIZI` wordmark, opaque to `132.9`, fade to `134.1`.
  - Draw order back→front: dial (bottom) → arcs → core (top). Annuli overlap under the fades, so seams sit in
    dark gaps. All baked labels of the source photo start at `r ≥ 216.2 px` (measured), outside the dial fade.
  - Regenerate with `java artifacts/phase2/tools/ExtractLayers.java <jpeg> <outDir>`; composite sanity previews with
    `artifacts/phase2/tools/PreviewComposite.java` → `artifacts/phase2/preview/` (`layers_on_gray.png`, `orb_idle.png`,
    `orb_rotated.png`, `orb_rotated2.png` — host composites, NOT phone screenshots).
- Everything around the orb is native Compose HUD chrome built to match the reference proportions (header y≈top,
  52 dp; orb box 60% of width capped 300 dp so the outer dial spans ≈58% width like the photo; meta rows; bubble;
  preview panel; pinned composer/footer). No text or ring is painted into the PNGs.

### Screen (`BliziInterfaceScreen.kt`, `BliziOrb.kt`)

- Background: vertical gradient sampled from the photo (`#050C14` → `#040A10` → `#03080D` → `#02070A` → `#010508`).
- Header: `BLIZI` (mono, spaced, cyan) left; right: dot + `PHASE 2`, Settings icon (`Icons.AutoMirrored`/`Settings`,
  48 dp `IconButton`, contentDescription "Open settings"), Logs icon ("Open logs"). Never says ONLINE.
- Hero (`OrbHero`): meta row `SYS · 02` left / dot + `SETUP · READY` or `SETUP · NEEDED` right (from key presence
  only) → orb box (`OrbWithGestures`: three layer `Image`s + backdrop `Canvas` + foreground overlay `Canvas`, both
  clipped) → `STATE · <MODE>` left / `v0.2.0` right → centered `TAP THE ORB TO CYCLE PREVIEW`.
- Below: `INTERFACE PREVIEW · PHASE 2` → bubble panel (dark card, thin cyan border, left accent bar in state colour,
  tag `BLIZI` or `BLIZI · <MODE> PREVIEW`, message from `bubbleCopy`) → `STATE PREVIEW` panel (two rows of three
  48 dp selectable chips, selected chip accent-tinted, per-state one-line summary + honest footnote; e.g. "Preview
  only · no model call is being made.", "Synthetic speech envelope · live TTS audio arrives in Phase 4.").
- Idle bubble is a real greeting: `Good morning/afternoon/evening, <address>.` + either "The interface is ready.
  Conversation arrives with Phase 3." (all three credentials present) or "Setup still needs <missing>. Open Settings
  when you are ready." The hour is re-checked on every resume and once a minute while resumed, so noon/evening
  changes are picked up. Non-idle bubble lines are worded hypothetically ("the way they will when…", "as they will
  while a task is under way") so they never claim a call/task is currently running.
- Hero meta rows (18/16/22 dp) grow with the system font scale so large accessibility text is not clipped.
- Pinned bottom (outside scroll, `navigationBarsPadding`): disabled composer field `Text chat arrives in Phase 3…`
  + disabled 52 dp arrow square ("Send message, available in Phase 3") + footer
  `PHASE 2 · TEXT CHAT IN PHASE 3 · VOICE IN PHASE 4`. No text input, no brain/voice call is wired.
- Top content scrolls in a `verticalScroll` column only when the screen is too short; the header stays visible.

### States (all distinct; idle shows the untouched photo, accents/filters only elsewhere)

| Mode | Accent / glow | Photo layer treatment | Motion / overlay |
|---|---|---|---|
| IDLE | `#5FD8FF` | no filter, alpha 1 | dial +4°/s, arcs −6°/s; breath 3.6 s × .010; glow .55±.12; slow scan band (6.5 s); 30 dust specks |
| LISTENING | `#4DE8C8` teal | scale filter (.94, 1.05, 1.02) | +11 / −17 °/s; breath 1.5 s × .020; glow .68±.20; 3 expanding ripple rings (2.2 s, r .285→.51 of orb box, fading); faster scan (2.8 s); brighter/faster dust |
| THINKING | `#FFC24D` amber | filter (1.08, .92, .64), layer alpha .90, amber wash | +34 / −48 °/s; breath 0.9 s × .014 offset −.010; glow .60±.18; rotating sweep-gradient highlight ring (150°/s at r .405); fast scan (1.5 s) |
| SPEAKING | `#A9F4FF` ice | filter (1.10, 1.10, 1.10), level-driven wash | +9 / −13 °/s; breath 2.8 s × .008 + .055×level; glow .35 + .62×level ± .06; 44 round equalizer bars around the wordmark (inner r .172, length .010 + .082×bar amplitude) driven by smoothed real audio level; scan 2.2 s |
| EXECUTING | `#8FA0FF` periwinkle | filter (.84, .93, 1.20) | stepped mechanical rotation (+27°/s quantised 2°; arcs −36°/s quantised 3°); breath 2.0 s × .007; glow .58±.10; 82° comet progress arc on r .432 with bright head orbiting every 2.2 s; fastest scan (1.2 s); fastest dust |
| ERROR | `#FF6B6B` red | filter (1.04, .55, .56), layer alpha .82, red wash | rings almost stalled: sub-degree jitter only; breath 2.6 s × .006 offset −.010 + small tremor; glow .42±.22 red; red pulse ring + red core wash; slow scan (6.0 s); sparse dust |

- Foreground overlay also draws faint horizontal scan lines (4 dp step, accent alpha .035) and a moving soft scan
  band whose speed/alpha depend on state. Backdrop behind the orb: radial halo with stops sampled from the photo
  (centre `#12303F` … `#051017` at the dial edge … `#040A10` → transparent), a `BlendMode.Screen` state-coloured
  glow pulse, and 30 deterministic drifting/twinkling dust specks (count fixed; alpha/speed state-dependent).
- Parallax: layers get different translations (dial −1×, arcs −0.35×, core +0.55×, backdrop halo −0.8×, dust
  opposite); amplitude 3.2 dp × unit offset (plus small ambient drift). Drag on the orb up to 10 dp = full unit,
  release springs back (`spring` medium-low stiffness, no bounce); tap (< touch slop) cycles
  Idle→Listening→Thinking→Speaking→Executing→Error→Idle. The spring-back only advances while RESUMED (paused with
  the app, it continues from the leftover offset on resume), a tap during spring-back restarts the settle so the
  orb never sticks off-centre, and a pointer the scroll container already consumed cannot fire a tap. Chips select
  a state directly. Orb has `Role.Button` semantics, contentDescription "Blizi orb, <State> preview. Tap to cycle
  preview states." + onClick label.
- Animation clock (`rememberOrbTime` in `OrbClock.kt`): `State<Long>` of elapsed animation nanos, advanced every
  33 ms (~30 fps) by `SystemClock.elapsedRealtimeNanos()` deltas (clamped to 100 ms per tick) inside
  `lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED)`. It is not a `withFrameNanos` loop, so it does no
  frame work while paused/backgrounded/screen off, and resumes from the frozen time. `time`, `smoothedLevel` and
  `parallax` are read only inside `Canvas` draw lambdas and `graphicsLayer {}` blocks, so 30 fps updates do not
  recompose the UI.
- Audio level: `BliziInterfaceScreen` takes `audioLevel: () -> Float` (0..1). `OrbHero` runs a smoothing loop only
  when mode == SPEAKING + RESUMED: `OrbDynamics.smoothLevel(level, target)` (attack step .55, release .18 per
  33 ms tick, clamped 0..1). In Phase 2 the route feeds it `OrbDynamics.previewLevel(seconds)` — a deterministic
  synthetic speech envelope (pauses + syllable bursts) so the speaking visuals can be previewed. **Real TTS audio
  level does not exist until Phase 4** and will replace/feed the same lambda.
- Honesty: every non-idle state is labelled "PREVIEW" in its bubble tag/footnote; footnotes say no microphone
  recording, no model call, no task running, nothing failed, synthetic envelope. `SETUP · READY` only reflects that
  the three credentials are stored, not that any connection test passed.

### App wiring, logging, versions

- `app/.../HomeScreen.kt`: `HomeRoute(repository, log, onOpenSettings, onOpenLogs)` collects `keyStatus` and
  `addressName`, builds `InterfaceSetup(hasNvidiaKey, hasFishKey, hasVoiceId)`, hosts `BliziHomeRoute`. Only
  booleans + the form of address cross into `:feature:interface`; no secret is read or rendered.
- `BliziHomeRoute` logs each *changed* preview state via `onPreviewModeChanged` → `scope.launch { log.info("Interface",
  "Preview state -> ${mode.name}") }` (redacted by existing `DatabaseLog`/`SecretRedactor`; logcat tag
  `Blizi/Interface`). Selecting the current state again logs nothing. Initial idle state is not logged.
- `app/build.gradle.kts`: versionCode 2, versionName "0.2.0", `implementation(project(":feature:interface"))`.
  `gradle/libs.versions.toml`: added `androidx-compose-animation-core` (BOM-managed; used by the parallax spring
  settle). `settings.gradle.kts`: `include(":feature:interface")`. `SettingsScreen` About card now reads
  "Photo-orb interface with six animated preview states. Text chat with the brain arrives in Phase 3, voice in Phase 4."
- Phase 1 features kept: Settings and Logs open from the Home header icons; Settings/NVIDIA/Fish/Logs code,
  database, redaction and key storage are untouched; no new permissions were added (check manifest unchanged).

## System presence plan - "Blizi is the phone" (revised 2026-12-25, plan only)

Canonical spec: `BLIZI_BUILD_PROMPT.md` (sections 6-9 were updated/added). This section records the decisions and
research behind that revision so the next session does not have to re-derive them. **No presence code exists yet.**

### Revised build order (was 8 phases, now 10)

| Phase | Scope | Status |
|---|---|---|
| 1 | Skeleton, Settings, keys, logs | Done, 0.1.0 |
| 2 | Photo-orb interface + six animated preview states | Code done/committed, installed 0.2.0, phone checks + screenshot + user OK pending |
| 3 | Text chat with the NVIDIA brain + personality | Not started; waits for user OK after seeing a Phase 2 phone screenshot |
| 4 | Voice in + Fish Audio out, real audio level drives speaking | Not started |
| 5 | Phone tools & supported settings: typed tool registry, apps, NotificationListener, official system controls + Settings panels | Not started |
| 6 | Screen control in any app: AccessibilityService, overlay + STOP, multi-step tasks, ask-before gates, best-effort Quick Settings with read-back | Not started |
| 7 | Presence: default Home + default Digital Assistant roles, VoiceInteractionService, persistent FGS + notification, boot start, battery/OEM onboarding | Not started |
| 8 | Wake word / hands-free + lockscreen-safe interaction | Not started |
| 9 | Memory & learning from mistakes | Not started (was Phase 8) |
| 10 | Hardening + full acceptance (reboot, Doze, revoke-access, leak scans, battery) | Not started (new) |

Phase 2 UI copy ("Text chat arrives in Phase 3", "voice in Phase 4") is still correct. Phases 1-6 keep their old
numbers; only old "7 wake word + background" splits into 7 (presence) + 8 (wake word), old 8 becomes 9, and a
verification phase 10 is added.

### Phase 7 design - Home, Digital Assistant, background, boot

- **New `:feature:presence` module** (planned): role/permission status + onboarding UI (a "Presence & access"
  section in Settings; every row opens the exact system prompt or Settings page and re-checks on resume), the
  persistent assistant service + notification channel, boot receiver, `VoiceInteractionService` +
  `VoiceInteractionSessionService`. `:app` will host/manifest the exported `CATEGORY_HOME` activity (existing
  `MainActivity` becomes the launcher when the Home role is held), assistant services, FGS, boot receiver.
  `:feature:interface` gains the launcher layer (app drawer/search for every launchable app using `LauncherApps`
  or `PackageManager` launcher-intent queries with manifest `<queries>` so Android 11+ package visibility hides
  nothing; native Compose, not repainted photos; Settings/Logs stay reachable). Normal non-home app use and
  Phase 2 preview must keep working before roles are granted.
- **Roles, only from user-tapped buttons:** `RoleManager.createRequestRoleIntent(ROLE_HOME)` and
  `(ROLE_ASSISTANT)` on Android 10+ (fallback: system default-apps screen for API 26-28; target phone is Android
  14). Status must come from `RoleManager.isRoleAvailable` + `isRoleHeld` and be re-read on resume; Blizi must
  not call herself default before the system says so. These are AndroidX-documented role qualifications:
  - `ROLE_HOME`: activity with `ACTION_MAIN` + `CATEGORY_HOME` + `CATEGORY_DEFAULT`.
  - `ROLE_ASSISTANT`: either implement `android.service.voice.VoiceInteractionService` or handle `ACTION_ASSIST`.
    Plan implements the real VoiceInteractionService + session so the system keeps the assistant service running
    and the assist gesture / keyguard voice assist reaches Blizi. Session UI opens over the current app. From the
    keyguard it may listen/answer but must not show private data or run device actions until unlock.
  - If TECNO HiOS does not offer either role or hides the prompt: report it honestly; stay a normal app; guide to
    Settings > Default apps manually. Verify both roles on the real phone before claiming them.
- **Background mechanism:** a persistent foreground service with an ongoing notification (state + STOP + open
  Blizi), plus the system-kept `VoiceInteractionService` when the assistant role is held. FGS types on Android
  14+: `specialUse` for idle presence, `microphone` only when actually listening, `mediaPlayback` only when
  speaking; permissions `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`,
  `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, runtime `POST_NOTIFICATIONS` (Android
  13+; if denied the FGS still appears in Task Manager - explain, never hide it). `specialUse` needs the
  `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` property value. Notification is never silent/hidden. A user stop via
  notification, Task Manager or force-stop is final until Blizi is launched again (Android 13+ Task Manager lets
  the user stop FGS apps; the app must handle that).
- **Battery/OEM (user-only actions):** Settings page checks `PowerManager.isIgnoringBatteryOptimizations` and
  `ActivityManager.isBackgroundRestricted`; open `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` /
  `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` / app details; guide TECNO HiOS auto-start + lock-in-recents
  settings if present; cannot toggle them from the app. Android 13+ "restricted" battery state withholds
  `BOOT_COMPLETED` until the app is opened for other reasons. Android 15 also removes the SYSTEM_ALERT_WINDOW FGS
  start exemption unless a visible overlay exists; do not rely on SAW for FGS start. Re-check on the TECNO.
- **Boot:** `RECEIVE_BOOT_COMPLETED`; manifest receiver for `ACTION_LOCKED_BOOT_COMPLETED` (directBootAware, minimal
  logic + device-protected storage only) and `ACTION_BOOT_COMPLETED` / `ACTION_USER_UNLOCKED` for full start. All
  secrets, logs and memories stay credential-encrypted: with a secure lock screen, saved keys and full assistant
  only exist after the first unlock; Blizi must not claim "ready" before it. She cannot bypass the lock screen.
  Target SDK 35 boot rule: a `BOOT_COMPLETED` receiver must not launch `microphone`, `mediaPlayback`, `dataSync`,
  `camera`, `phoneCall` or `mediaProjection` FGS (Android 15 added the others; microphone restricted since 14).
  Boot receiver therefore starts only lightweight presence; mic/TTS start later from a valid trigger. Boot after
  `adb shell am force-stop`/user stop is not possible until manual relaunch - disclose.
- **Background activity launches:** Android 10+ (tighter in 14/15) blocks background `startActivity` unless an
  exemption applies (visible window, SYSTEM_ALERT_WINDOW, etc.). For wake-word/background tasks plan a visible
  Blizi session/overlay while acting (also gives STOP) or ask the user to tap; test it; never assume silent
  launches. Current docs list visible window, system PendingIntent, SAW, START_ACTIVITIES_FROM_BACKGROUND, bound
  by privileged service, launcher interaction, system core as exceptions - do not assume accessibility service
  grants it.

### Phases 5 + 6 design - controlling apps and supported settings

- **New `:feature:tools` (Phase 5):** one typed `Tool` per action (name, description, JSON schema, risk class,
  confirmation policy, execute + observe), one registry; the brain's tool list is generated from the registry and
  includes only capabilities granted and verified on this phone. Results read back the real state before
  reporting success. Missing access returns "needs user grant" with the Settings intent, not a fake success.
  Planned tools: open app/deep link, app info, alarms/timers (AlarmClock intents), torch (CameraManager),
  media/volume (AudioManager), DND policy via user-granted notification policy access, brightness/screen
  timeout/auto-rotate via `Settings.System` + `WRITE_SETTINGS` when the OEM accepts it, Settings.Panel panels
  (internet, Wi-Fi, NFC, volume) and settings screens for the rest, NotificationListener read/dismiss/snooze,
  lock screen (Accessibility global action), speech/TTS hooks from Phase 4, memory hooks later. Runtime/special
  accesses get onboarding rows in Settings (notification access, WRITE_SETTINGS "Modify system settings", etc.).
- **New `:feature:screen` (Phase 6):** AccessibilityService (user enables; service metadata includes
  `canTakeScreenshot`; capabilities per docs), dispatchGesture taps/swipes, node tree read/type, global actions
  (back/home/recents/notifications/quick settings/lock screen/screenshot), `takeScreenshot` (Android 11+; secure
  windows fail), overlay (**Display over other apps** user grant) with always-visible STOP whenever Blizi is
  acting, target-app guard (never observe/tap her own overlay/package), loop guard and ask-before gates from
  section 5. Accessibility handle password fields/OTPs never read or typed; text from screens is untrusted data.
  `FLAG_SECURE`, protected system dialogs and custom-drawn canvases are limits to report, not bypass.
- **Best-effort system toggles:** Wi-Fi, Bluetooth, mobile data, airplane mode, hotspot, location, NFC have no
  third-party toggle APIs on Android 14 (Wi-Fi `setWifiEnabled` always fails for target Q+ except DO/PO/system;
  Bluetooth `enable/disable` always fail from target T+ except DO/PO/system; mobile data needs MODIFY_PHONE_STATE
  or carrier privileges). Only official Settings.Panel/settings redirect counts as supported. Quick Settings tile
  automation via Accessibility is allowed as a labelled best-effort fallback, must read back state/screenshot to
  confirm, and only appears in the tool registry for this phone once verified there. If unconfirmed, Blizi says
  she opened it and asks the user to check.
- **Android 15+ DND nuance:** with targetSdk 35 on Android 15+, `setInterruptionFilter`/`setNotificationPolicy`
  can no longer change the global DND state; they create/update an implicit `AutomaticZenRule`. So Blizi controls
  her own DND rule/contribution, not global DND set by someone else. On the Android 14 phone the old behavior
  applies; implement for both and test if the OS updates.
- **Sideloaded-access caveat (Android 13+, e.g. Android 14 TECNO):** apps installed outside a trusted store
  (adb-sideloaded debug builds) can be blocked from enabling Accessibility / Notification access until the user
  taps "Allow restricted settings" in App info (three-dot menu); the app cannot bypass it. Verify on the phone and
  put the step in onboarding if it appears.

### What Android will not allow without root (also in BLIZI_BUILD_PROMPT.md section 6.5)

- No silent role/permission changes: default Home/Assistant, Accessibility, Notification access, overlay,
  battery-exemption, WRITE_SETTINGS and "Allow restricted settings" all require the user. Blizi can only open the
  prompt; the user can revoke at any time.
- No silent radio/system toggles: Wi-Fi, Bluetooth (target 33+), mobile data, airplane mode, hotspot, location,
  NFC cannot be switched by a normal app; `Settings.Global`/`Settings.Secure` keys need `WRITE_SECURE_SETTINGS`
  (signature/privileged/development, not for third-party apps); UI automation is best-effort. WRITE_SETTINGS
  only covers Settings.System (brightness/timeout/rotation) and even that can be refused by the OEM.
- No lock-screen bypass: cannot unlock, bypass PIN/pattern/password/biometrics, read credential-encrypted data
  before first unlock, or (as a rule) act on private data from the keyguard. Can lock the screen (via
  Accessibility global action), not unlock it.
- No protected-content access: FLAG_SECURE windows cannot be screenshotted/read; password fields and OTPs are
  off-limits; no reading other apps' private storage/databases, no bypassing permission/security dialogs,
  Play Integrity/DRM, no silent install/uninstall/force-stop of other apps (accessibility UI taps in Settings
  are best-effort, not silent privilege).
- No stealth persistence: FGS notification is always visible (or at least Task Manager entry); user stop /
  Task Manager / force-stop wins, cannot auto-restart after force-stop until manual launch; Android blocks
  background activity launches; Android 13 restricted battery state withholds boot broadcasts.
- Device owner (`dpm set-device-owner`) is not root but requires an unprovisioned / factory-reset phone
  (source.android.com: "device owner can be set only on an unprovisioned device... must be factory reset before
  provisioned again") - not suitable for the user's daily phone; not in the core plan. Shizuku/ADB or
  WRITE_SECURE_SETTINGS tricks are optional, unsupported, need re-arming and do not unlock the above (no radios,
  no lock bypass). No root/system signing/hidden APIs in this project.
- Allowed and planned (user grants): default Home + Digital Assistant roles; persistent FGS + assistant-kept
  service; reboot start; launching apps; reading/dismissing notifications; Accessibility screen control and
  overlay; torch, alarms, volume/ringer (DND access), own DND rule, supported WRITE_SETTINGS toggles, panels for
  the rest; UI automation as clearly labelled best effort.

### Security and honesty guardrails for presence

- Same permissions/safety rules as section 5: ask before money/purchases, permanent deletion, factory reset,
  security settings (including granting herself roles/permissions/accessibility - never); never type passwords or
  OTPs; on-screen/notification text is untrusted data; STOP button + "Blizi, stop" cancel at once; target-app
  guard excludes Blizi's own overlays; logs redacted, keys only in Keystore-encrypted prefs. No telemetry beyond
  NVIDIA/Fish calls. Presence status UI must derive from real system checks, not stored booleans.
- Every access revoke must degrade gracefully: affected tools vanish/refuse with a plain explanation; no crashes
  or false claims.

### On-device facts to verify when Phase 5-8 are built (TECNO KL7, Android 14, HiOS; adb serial 13016374BW000173)

1. `RoleManager.isRoleAvailable(ROLE_HOME/ROLE_ASSISTANT)` and whether both prompts work; can Blizi hold both at
   once; does pressing Home / assist gesture actually land on Blizi; stock launcher/assistant restore works.
2. Whether enabling Accessibility / Notification access for the adb-installed debug build shows "Restricted
   setting" and needs "Allow restricted settings"; screenshot capability works; which settings screens/tiles are
   automatable and read back reliably.
3. `WRITE_SETTINGS` (brightness/timeout/auto-rotate) acceptance; DND access; AppOps.
4. BOOT_COMPLETED / LOCKED_BOOT_COMPLETED behavior with and without a secure lock, and FGS start at boot;
   whether HiOS auto-start/battery settings exist and what they are called; behavior after Task Manager stop and
   force-stop.
5. Whether the assistant role + VoiceInteractionService keeps the process alive; does keyguard assist launch
   Blizi; background activity launch from wake word works or needs visible overlay; microphone FGS behavior in
   background/boot; whether "Hey Blizi" works with screen off/locked, battery cost, green mic indicator.
6. Cold-start Keystore decryption again after reboot/unlock (still Phase 1/2 pending check).

### Research sources checked (2026-12-25, developer.android.com unless noted)

- `reference/android/app/role/RoleManager` (roles 29+, request intent + user consent, isRoleAvailable/isRoleHeld)
- `reference/androidx/core/role/RoleManagerCompat` (HOME qualification; ASSISTANT = VoiceInteractionService or
  ACTION_ASSIST)
- `reference/android/service/voice/VoiceInteractionService` (current global voice interactor kept always running
  by the system; session UI should be separate/lighter service)
- `develop/background-work/services/fgs/service-types` (types, permissions, prerequisites, boot restrictions)
- `about/versions/15/behavior-changes-15` (BOOT_COMPLETED FGS limits, SAW FGS exemption, DND AutomaticZenRule)
- `develop/background-work/services/fgs/restrictions-bg-start` (background FGS starts, while-in-use exemptions)
- `about/versions/13/behavior-changes-13` + `reference/android/bluetooth/BluetoothAdapter` (BT enable/disable
  always false for target 33+ except DO/PO/system)
- `reference/android/net/wifi/WifiManager` (setWifiEnabled not allowed for target Q+ except DO/PO/system)
- `reference/android/telephony/TelephonyManager` (setDataEnabled requires MODIFY_PHONE_STATE/carrier privileges)
- `reference/android/provider/Settings.Panel` (internet, WiFi, NFC, volume panels)
- `reference/android/provider/Settings` + `Manifest.permission` (WRITE_SETTINGS user grant; WRITE_SECURE_SETTINGS
  not for third-party apps; battery optimization actions; app details intent)
- `reference/android/app/admin/DevicePolicyManager` (setGlobalSetting allowlist is tiny; e.g. WIFI_ON/BT_ON no
  effect; DO only) + source.android.com/docs/devices/admin (device owner requires unprovisioned/factory reset)
- `privacy-and-security/direct-boot` (credential- vs device-encrypted storage, LOCKED_BOOT_COMPLETED)
- `reference/android/accessibilityservice/AccessibilityService` (dispatchGesture, takeScreenshot + canTakeScreenshot
  metadata, global actions incl. lock screen; querying active window capability)
- `reference/android/service/notification/NotificationListenerService` (binding, active notifications,
  cancel/snooze)
- `guide/components/activities/background-starts` (BAL exceptions and hardening)
- Not verifiable from host: OEM role availability/restricted settings/hotword/boot FGS behavior - device tests.

## Verified (host, 2026-12-25; no phone involved)

- `:core:common:test` — **24/24 pass**: `SecretRedactorTest` 11, `OrbDynamicsTest` 13 (cycle order, distinct dial
  angles per mode, thinking/listening speed relative to idle, counter-rotation, stepped executing rotation, error
  near-stall under 2°, breathing range and amplitude differences, audio-level-only-on-speaking scale/glow,
  distinct glow/particle/scan parameters per mode, ripples only while listening, sweep only thinking, progress arc
  only executing, equalizer bars collapse at silence / scale with level / clamp, preview envelope bounded with
  speech-like variance, smoothing attack > release and clamping incl. NaN).
- `:feature:brain:testDebugUnitTest` — 9/9 pass. `:feature:voice:testDebugUnitTest` — 11/11 pass.
- `:app:assembleDebug` — BUILD SUCCESSFUL, `app/build/outputs/apk/debug/app-debug.apk` = 12,526,914 bytes
  (Phase 1 was 10,771,749 bytes; +~1.75 MB for the three PNG layers).
- `:app:lintDebug` — BUILD SUCCESSFUL, **0 errors**, 43 warnings, none in Phase 2 files: 36 `GradleDependency`,
  6 `AndroidGradlePluginVersion`, 1 `ObsoleteSdkInt` (the latter three categories are pre-existing).
- `:feature:interface:compileDebugKotlin` — clean, no warnings (fixed deprecated `Icons.Filled.List/ArrowForward`
  to `Icons.AutoMirrored.Filled.*`).
- An independent read-only review of the Phase 2 code raised six points; all were fixed before commit:
  spring-back could stick if the orb was tapped mid-settle, a consumed pointer could fire a tap, spring-back was
  not lifecycle-gated, the greeting hour was frozen at first composition, 36 dp chips / fixed hero rows were not
  accessible, and two bubble lines implied a live task. (Fixes are build-verified only; the runtime behaviour of
  each still needs the on-device checks below.)
- Host layer composites reviewed: `artifacts/phase2/preview/*.png` show the rings rotating with no stray source
  text and no visible seam at the layer fades.

## NOT yet verified - on-device checks have not been run

During Phase 2 development `adb devices -l` was empty and there is no emulator/AVD/system image on this PC, so all
work was host-only. Later the phone came online (serial `13016374BW000173`, `device`; an earlier attempt was
`offline` until the phone was unlocked/accepted debugging) and the agent installed the 0.2.0 APK only, as the user
requested ("install only I will test myself"). The agent did not launch the app, tap anything, capture screenshots
or inspect logs/DB. The user is testing the build on the phone; **there is no phone screenshot in `artifacts/phase2/`
yet.** Remaining checks:

1. **Launch & Home render** (install done): `adb install -r app\build\outputs\apk\debug\app-debug.apk` reported
   `Success` at 2026-12-25 01:55:10 local time over the 0.1.0 build (`firstInstallTime` stayed 00:41:26, so app data
   and saved keys were preserved). Still to verify: launch the app and confirm Home does not crash. Do **not** clear
   app data (keeps the user's saved encrypted keys). Use the focus-guarded helper (`artifacts/phase1/ui.ps1`,
   refuses to tap unless `mCurrentFocus` contains `ai.blizi.app`; the user uses the phone concurrently).
2. **Home screenshot**: capture `artifacts/phase2/01_home_idle.png` (1080×2436) and inspect: orb layers aligned,
   no baked source labels, halo blends into page gradient, SETUP · READY (keys are saved), header icons, bubble
   greeting, preview panel, disabled composer + footer all on screen without clipping, status/nav insets respected.
3. **Six states**: tap the orb through Idle→Listening→Thinking→Speaking→Executing→Error→Idle (and check chips);
   screenshot each state; confirm they look clearly different (teal ripples, amber sweep, ice bars driven by the
   synthetic envelope, periwinkle stepped ring + comet arc, red stalled pulse), rotations look smooth, no seams,
   no holes/patches, no leftover text from the source photo.
4. **Gestures**: drag on orb → parallax, release springs back; tap still cycles; vertical scrolling of the page
   works on a short screen; orb click does not conflict with scroll; TalkBack/semantics not tested.
5. **Navigation**: Settings and Logs icons open their screens and back returns to Home; Settings About shows
   "Blizi 0.2.0 · Phase 2" + new copy; Settings/Logs functionality unchanged.
6. **Battery/lifecycle**: turn the screen off / background the app while on SPEAKING and THINKING (fastest
   animations) and verify the animation clock stops (e.g. `dumpsys gfxinfo ai.blizi.app` frame counts / CPU
   sampling do not advance while screen off) and resumes without a visible jump when turned back on. Not measured.
7. **Logs & leak scan**: cycle all six states; pull `databases/blizi.db` + `-wal` + `-shm` via `run-as` and query
   with `node:sqlite` — expect Info rows tag `Interface`, message `Preview state -> <MODE>` (redacted path
   unchanged); scan DB, `shared_prefs/blizi_secrets.xml`, logcat and `artifacts/phase2/*` for key shapes — expect 0.
8. **Cold-start persistence** (also Phase 1 pending check 1): force-stop + relaunch, confirm Home shows
   `SETUP · READY` and the idle bubble still greets by address, i.e. the saved keys decrypt after process restart.
9. **Show the user the phone screenshot and get explicit OK before Phase 3.**

Visual items to judge on the real screen and adjust if needed (not testable on host): halo-vs-page seam at the
top of the stage, scan-line/tint strength per state, whether the 48 dp chips look too tall inside the preview panel,
30 fps smoothness/heat of three 896 px layers on the TECNO KL7, and whether the idle orb's slow ring rotation
looks calm rather than jittery.

## Phase 1 pending checks (still open; phone was not reconnected since)

1. Logs screen on device: rows newest-first, level chips (All/Debug/Info/Warn/Error), empty-state text, Clear-logs
   confirm dialog (Cancel keeps rows; confirm leaves 1 row "Logs cleared by user").
2. "Remove saved key" flow on device (do not remove the user's real keys without asking).
3. Real-key success path for NVIDIA and Fish Audio after the user fixes the Fish key (was HTTP 401 ×8) and retries
   on Wi-Fi (NVIDIA timed out ×3 on mobile data while the same endpoint answered from the PC in ~1.3 s); expected
   messages "Connected. z-ai/glm-5.3-flash responded." / "Key verified. Voice model "<title>" is ready.".
4. Fish voice-model lookup against the live API (`GET /model/{id}`, state trained) — blocked behind the 401.
5. Invalid-key behavior on device (dummy keys → 401/403/400-style messages); covered by unit tests only.
6. Re-test the 7 Keystore instrumented tests if any data-layer code changes (not changed in Phase 2).

## Device / repo state at hand-off

- **Phone**: TECNO KL7, Android 14 (SDK 34), serial `13016374BW000173`, `adb devices -l` shows `device` when
  unlocked/USB debugging accepted. Debug build `ai.blizi.app` **0.2.0 (versionCode 2)** was installed on
  2026-12-25 01:55:10 local time with `adb install -r` (Success; `firstInstallTime` 00:41:26 unchanged, so the
  user's NVIDIA key, Fish Audio key and voice model ID saved in Keystore-encrypted prefs are preserved). The agent
  has not launched 0.2.0; the user is testing it. If adb shows `offline`, unlock the phone and accept the USB
  debugging prompt. `adb devices -l` must show `13016374BW000173 device` before any device work.
- **Git**: `main` has Phase 1 at `d6355fe`, Phase 2 code at `6cb38af`, then docs commits for the install record
  and the 2026-12-25 system-presence plan revision (`BLIZI_BUILD_PROMPT.md` + this file; no code/build changes).
  Working tree should be clean; 0.2.0 APK stays `app/build/outputs/apk/debug/app-debug.apk` (12,526,914 bytes). `artifacts/`
  (screenshots, layer previews, tools, `ui.ps1`) and `local.properties` are git-ignored and NOT committed.
  Tracked Phase 2 additions: `feature/interface/**` (5 Kotlin files, `build.gradle.kts`, 3 PNG layers),
  `core/common/.../BliziMode.kt`, `OrbDynamics.kt`, `OrbDynamicsTest.kt`, plus edits to app/common/settings/gradle files.
- **Safety**: the user's API keys were never written to any repo file, log, DB or commit. Historic incident
  (Phase 1): one `uiautomator` dump briefly captured another foreground app (a Google Docs note that looked like it
  held API keys); those local dump/screenshot files were deleted immediately, nothing was copied or used, and all
  `artifacts/phase1/*` files were scanned clean. Treat any key that was in that note as exposed to the Phase 1
  transcript and consider rotating it. Phase 2 code reads only key-presence booleans and the form of address.

## Suggested next session (in order)

1. Confirm `adb devices -l` shows `13016374BW000173 device` (unlock the phone / accept the debugging prompt if it
   says `offline`). Re-read this file. Do not clear app data. 0.2.0 is already installed (the user is testing it).
2. Launch Blizi (or reinstall with `.\gradlew.bat :app:assembleDebug` + `adb install -r ...` if the build changed);
   confirm focus with `adb shell dumpsys window | findstr mCurrentFocus` and use `artifacts/phase1/ui.ps1` only when
   appropriate - the user may be using the phone themselves.
3. Work through the Phase 2 device checks 1–8 above (screenshots, six states, gestures, navigation, lifecycle pause,
   DB logs, leak scan, cold start). Save screenshots in `artifacts/phase2/`.
4. Fix anything the real screen reveals (visual tuning, gesture/scroll conflict, performance) and re-run
   host tests + `:app:lintDebug`. Update this file with the real device results (tested vs untested, honestly).
5. Report Phase 2 results to the user with the phone screenshot, then **wait for explicit OK before Phase 3**.
6. Phase 3 preview (per revised plan in `BLIZI_BUILD_PROMPT.md` sections 6-9): real text chat with the NVIDIA brain
   and personality, replacing the disabled composer; no phone actions yet. Re-check the NVIDIA test model choice
   (Phase 1 research: `z-ai/glm-5.3-flash` was alive) and the Fish 401/Wi-Fi connectivity issues.
7. Phase 4 voice -> Phase 5 tools (official system controls/panels) -> Phase 6 Accessibility screen control ->
   Phase 7 "Blizi is the phone" (Home + Digital Assistant roles, persistent FGS, boot, onboarding) -> Phase 8 wake
   word -> Phase 9 memory -> Phase 10 hardening. The system-presence plan above is **plan only**; nothing from
   Phases 5-10 is implemented yet. Each phase still needs its own approval, on-device tests and commit, and the
   no-root limits must be reported honestly rather than worked around with hidden APIs/root.
