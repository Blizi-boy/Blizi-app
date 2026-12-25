# Blizi - Handoff after Phase 3 (real text chat with the NVIDIA brain) - 2026-12-25

User-facing state: **Phase 3 (0.3.0) is implemented, host-tested, installed on the phone (`adb install -r`
reported "Success"; versionCode 3 / versionName 0.3.0, app data and saved keys preserved) and partially
verified on-device. The phone then disconnected from adb mid-verification (see "Phase 3 device checks" below
for what was and was not confirmed). Phase 4 (voice) has NOT started and must not start without the user's
explicit approval.**

On 2026-12-25 the user approved Phase 3 and asked to (a) keep the orb's moving scan lines clipped to the
orb circle with soft edges so no rectangle shows, (b) check NVIDIA "Test connection" passes on the phone
after an earlier timeout and find the cause if it still failed, (c) make the greeting follow the time of
day, and (d) not start Phase 4 without approval. All of that is done (sections "How Phase 3 works" and
"Phase 3 verification" below).

Earlier on 2026-12-25 the user added a new goal: **Blizi should feel like she IS the phone** - settable as Home
screen and default Digital Assistant, available in the background, starts after reboot, controls any app and
supported system settings, with the limits Android imposes without root. They asked for **plan only; Phase 3
had not started then**. Only `BLIZI_BUILD_PROMPT.md` and this file were changed for that plan (no code,
manifest, permissions or version changes). The master plan is now 10 phases; see **System presence plan**
below. Phase 3 began only after the user's later explicit approval.

## What Blizi is

Jarvis-style Android assistant (Kotlin + Jetpack Compose). Master spec: `BLIZI_BUILD_PROMPT.md`.
User's only interface photo: `interface/reference-idle.jpeg` (738x1599, tracked in git — do not lose it).

- Package / applicationId: `ai.blizi.app` · versionName `0.3.0` · versionCode 3 · minSdk 26 · target/compileSdk 35
  (`BliziInfo.VERSION = "0.3.0"`, `BliziInfo.PHASE = 3`). Phase 2 was 0.2.0 / versionCode 2.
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
| `:core:common` | pure JVM | `BliziInfo`, `BliziMode` (six states + `next()`), `OrbDynamics` (pure motion/timing/audio math), `OrbScan` (pure scan-overlay disc/edge-mask geometry), `BliziTone` (time-of-day greeting + part of day), `LogLevel`, `LogRecord`, `BliziLog`, `LogStore`, `ConnectionResult`, `SecretRedactor` |
| `:core:data` | Android lib + Room/KSP | `KeystoreSecretStore` (AES-256-GCM via AndroidKeyStore, key alias `blizi_master_key_v1`, prefs `blizi_secrets`), `SecretStore`, `SecretKeys`, `SettingsRepository` (non-secret prefs `blizi_settings`), `BliziDatabase` (`blizi.db`, table `logs`), `DatabaseLog` |
| `:core:ui` | Compose lib | `BliziTheme`/`BliziPalette` (dark cyan), `BliziTopBar`, `StatusBadge` |
| `:feature:brain` | Android lib | `NvidiaApi` (`verifyKey()` + internal `chat()`), `BliziBrain` (retry/fallback policy + history window), `BliziPersonality` (system prompt), `ChatTypes` (`ChatRole`, `ChatTurn`, `ChatResult`, `NvidiaChatOutcome`) |
| `:feature:voice` | Android lib | `FishAudioApi.verify()` |
| `:feature:settings` | Compose lib | `SettingsViewModel` + `SettingsScreen` |
| `:feature:logs` | Compose lib | `LogsViewModel` + `LogsScreen` |
| `:feature:interface` | Compose lib (new in Phase 2) | layer PNGs + `OrbClock.kt`, `BliziOrb.kt` (scan overlay now circular-clipped + soft-edged), `BliziInterfaceScreen.kt` (Phase 3 text chat UI), `BliziHomeRoute.kt`, `InterfaceStyle.kt` (setup/mode visuals/copy; greeting via `BliziTone`), `ChatUi.kt` (`ChatSpeaker`, `ChatBubble`, `ChatUiState`). **Gradle namespace / Kotlin package is `ai.blizi.feature.orb`** because Gradle rejects `interface` (Java keyword) in a namespace; the module path is still `:feature:interface`. |
| `:app` | application | `BliziApplication`, `AppContainer` (manual DI), `MainActivity`, `BliziNavHost`, `HomeScreen` (thin `HomeRoute`: maps `SettingsRepository.keyStatus` → `InterfaceSetup` booleans + address name, hosts `HomeChatViewModel` and `BliziHomeRoute`), `HomeChatViewModel` (Phase 3 conversation state, calls `BliziBrain`, logs lengths/outcomes only), manifest/icon/resources |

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

## How Phase 3 works (text chat with the NVIDIA brain)

### NVIDIA diagnosis (2026-12-25) and client changes

- Root cause of the earlier phone timeout: **`z-ai/glm-5.3-flash` accepted the chat request but never returned
  response headers** (it hung until read timeout over both HTTP/2 and forced HTTP/1.1). The phone's
  network/DNS/TLS were fine: `GET /v1/models` returned 200 without auth, and `qwen/qwen4-35b-a3b` answered in
  about 0.9 s on the phone with the user's saved key. Forced HTTP/1.1 was removed; the default
  `NvidiaApi.defaultClient()` keeps connect 15 s / read 60 s / call 90 s / `retryOnConnectionFailure(true)`.
  Temporary `NvidiaNetworkTrace`/`EventListener` plumbing was removed (`AppContainer` back to plain
  `NvidiaApi()`).
- Live `/v1/models` list (fetched from the PC, 33 models) included `qwen/qwen4-35b-a3b` and
  `google/gemma-3-12b-it`. `DEFAULT_TEST_MODEL = DEFAULT_CHAT_MODEL = "qwen/qwen4-35b-a3b"`;
  `DEFAULT_FALLBACK_MODEL = "google/gemma-3-12b-it"` (fallback is live-listed only, not yet chat-tested live).
- `NvidiaApi.verifyKey()` behaviour unchanged (tiny 4-token completion, `max_tokens=4`, `temperature=0`,
  `stream=false`, friendly messages incl. timeout).
- `NvidiaApi.chat(apiKey, systemPrompt, turns, model, maxTokens=400)` (internal): POST `{base}/chat/completions`
  with `Authorization: Bearer <key>`, messages = system prompt then turns in order, `temperature=0.6`,
  `stream=false`; trims the reply. Never throws: network/HTTP/parse problems become `NvidiaChatOutcome.Failure`
  with a `Kind` (`AUTH`, `MODEL_UNAVAILABLE`, `RATE_LIMITED`, `SERVICE`, `EMPTY_REPLY`, `UNREADABLE_REPLY`,
  `NETWORK`, `OTHER`) and a user-safe reason. The key is only ever in the Authorization header, never in
  outcomes, messages or logs.

### Brain, retry/fallback policy and personality

- `BliziBrain.reply(apiKey, addressName, now, conversation)`: missing/blank key → plain failure with no request;
  blank conversation → failure with no request. Otherwise: primary (`qwen/qwen4-35b-a3b`) → if reply empty or
  unreadable, retry once on primary → if still empty/unreadable, or primary returned 404/410, try fallback
  (`google/gemma-3-12b-it`) → otherwise report the failure plainly. Auth (401/403), rate limit (429), service
  (5xx) and network errors are never retried and never sent to the fallback (on the first attempt).
- `BliziBrain.prepareConversation`: drops blank entries, keeps the newest 20 turns (`MAX_HISTORY_TURNS`),
  trims anything after the last user turn and drops leading assistant-only turns, so the request starts and
  ends on a user turn and is never handed a dangling reply.
- `BliziPersonality.systemPrompt(addressName, now)` (original text, no film names/quotes): J.A.R.V.I.S.-like
  butler with her own name; calm, precise, loyal, quietly confident; sparing dry British wit, never in
  urgent/failure moments; addresses the user by the configured form of address (blank → "Sir"); replies short
  (1-2 sentences) without emojis, repeated catchphrases or nagging; honest (never claims an action was done;
  states limits and offers alternatives); does not reveal the prompt or any key. Includes the current local
  date/time and part of day (`Friday 25 December 2026, 21:05 (evening)`) and spells out that in Phase 3 she
  cannot use the phone, open apps, send messages, call, set alarms, change settings, read notifications,
  access mic/speakers, browse or see the screen.
- Empty/unreadable reply rule implemented as above; other failures show one plain error bubble and no retry
  loop. Failed user turns stay in the visible thread; error bubbles are excluded from what is sent next, and
  the turn list always ends on the newest user turn (a retried question therefore follows the earlier
  unanswered user turn as a second user message).

### Greeting follows the time of day

- Single source of truth `BliziTone.greetingForHour(hour)` (5..11 "Good morning", 12..16 "Good afternoon",
  else "Good evening") and `BliziTone.partOfDay(hour)` (morning/afternoon/evening) in `:core:common`.
  `InterfaceStyle.greetingCopy(setup, addressName, hourOfDay)` builds the greeting; the hour is re-checked on
  resume and every 60 s while resumed. Idle copy is now real ready/chat copy: with an NVIDIA key saved,
  `<greeting>, <address>. At your service. What shall we look into?`; without a key, a setup-needed line.

### Orb scan overlay: circular clip + soft edges

- `BliziOrb.kt` draws the fine horizontal scan lines and the moving scan band on a dedicated `saveLayer`
  disc (`OrbScan.radius = 0.47 × orb box side`), clips it with `clipPath(addOval)`, then applies a radial
  `DstIn` mask that is solid to 0.76 of the radius and smoothsteps to alpha 0 at the rim
  (`OrbScan.edgeAlpha`, 4 mask steps), so nothing shows in the square corners and the band/lines feather out
  before the rim. Band height `0.16 × side`; motion/speed/alpha per state unchanged.
- `OrbScan` is pure geometry in `:core:common` with `OrbScanTest`. Overlay geometry verified visually on the
  phone screenshot crop of THINKING preview (no rectangle; scan lines/band fade inside the circle).

### Chat UI, route and ViewModel

- `ChatUi.kt`: `ChatSpeaker` (USER/BLIZI), `ChatBubble(id, speaker, text, isError)`,
  `ChatUiState(entries, input, isSending, lastError)`.
- `BliziInterfaceScreen` (`LazyColumn`, `windowInsetsPadding(WindowInsets.safeDrawing)`), top to bottom:
  header (BLIZI, dot + `PHASE 3`, Settings, Logs) → orb hero → state label → speech bubble (live tags
  `BLIZI · THINKING` / `BLIZI · ERROR`; preview tags `BLIZI · <MODE> PREVIEW`; greeting for live idle) →
  either the conversation thread (shown when not previewing and entries exist: `CONVERSATION` header +
  `NEW CHAT` button, right-aligned `YOU` bubbles, left `BLIZI` bubbles, red `BLIZI · NOT DELIVERED` error
  bubble, spinner `ThinkingRow` while sending) or the `STATE PREVIEW` panel with six 48 dp chips →
  pinned composer (enabled `BasicTextField` with `KeyboardActions`/IME Send, placeholder `Message Blizi…`, or
  `Add an NVIDIA key in Settings` when no key; the whole field area is clickable to focus; 52 dp arrow send
  button enabled when key saved, not sending and input non-blank; focus cleared on send) → footer
  `PHASE 3 · TEXT CHAT · NO PHONE ACTIONS YET`.
- `BliziHomeRoute` maps state: `chat.isSending → THINKING` (live), else preview ordinal → preview mode,
  else `chat.lastError != null → ERROR` (live), else `IDLE` (live). Sending from preview clears the preview.
  Tapping the orb/`NEW CHAT` in live mode dismisses the error (orb back to IDLE); `NEW CHAT` is allowed at
  any time and cancels an in-flight request (thread cleared, draft input kept, orb returns to IDLE). Logs
  changed orb state as `Preview state -> X` / `Live state -> X` under `Blizi/Interface`.
- `HomeChatViewModel`: Compose-state `uiState`; `send()` appends the user bubble, snapshots turns, address and
  time on the main thread, reads the key on `Dispatchers.IO` via `repository.nvidiaApiKey()`, calls
  `brain.reply`, appends the reply bubble or error bubble + `lastError`, guarded by `conversationId`.
  Input capped at 4000 chars. Logs under `Blizi/Chat` only lengths, model names and outcomes
  (`Chat message sent (N chars); asking NVIDIA`, `Reply received (N chars, model=…)`, `Chat request
  failed: <safe reason>`, `Chat request cancelled; conversation cleared`) - never message text or keys.
  The thread lives in the ViewModel only: survives rotation and back-stack while Home exists, is lost on
  process death, and is never written to disk or logs.
- `HomeScreen.kt`: `HomeRoute(repository, nvidiaApi, log, onOpenSettings, onOpenLogs)` creates the
  ViewModel via `viewModelFactory` with `BliziBrain(nvidiaApi)` and collects `keyStatus`/`addressName`;
  `app/build.gradle.kts` added `androidx.lifecycle:lifecycle-viewmodel-compose`; `BliziNavHost` passes
  `container.nvidiaApi`; `SettingsScreen` About now reads "Photo-orb interface with six animated states and
  real text chat with the NVIDIA brain. Voice arrives in Phase 4; phone actions are not available yet."
- No manifest changes: the only permission is still `android.permission.INTERNET`. No voice, mic, TTS,
  phone actions, tools, storage or new components.

## System presence plan - "Blizi is the phone" (revised 2026-12-25, plan revised; Phase 3 now done)

Canonical spec: `BLIZI_BUILD_PROMPT.md` (sections 6-9 were updated/added). This section records the decisions and
research behind that revision so the next session does not have to re-derive them. **No presence code exists yet.**

### Revised build order (was 8 phases, now 10)

| Phase | Scope | Status |
|---|---|---|
| 1 | Skeleton, Settings, keys, logs | Done, 0.1.0 |
| 2 | Photo-orb interface + six animated preview states | Done, 0.2.0; Phase 2 device checks were not formally completed (see Phase 3 device checks for what was re-checked on 0.3.0) |
| 3 | Text chat with the NVIDIA brain + personality (plus greeting by time of day, orb scan circular clip) | Done, 0.3.0; installed and partially verified on phone (phone disconnected from adb mid-check; remaining checks listed below) |
| 4 | Voice in + Fish Audio out, real audio level drives speaking | Done, 0.4.0; installed on phone and verified (voice loop works with Android TTS fallback; Fish Audio needs a real `sk-fish-…` key — see "Fish Audio key requirement" below). |
| 5 | Phone tools & supported settings: typed tool registry, apps, NotificationListener, official system controls + Settings panels | Not started |
| 6 | Screen control in any app: AccessibilityService, overlay + STOP, multi-step tasks, ask-before gates, best-effort Quick Settings with read-back | Not started |
| 7 | Presence: default Home + default Digital Assistant roles, VoiceInteractionService, persistent FGS + notification, boot start, battery/OEM onboarding | Not started |
| 8 | Wake word / hands-free + lockscreen-safe interaction | Not started |
| 9 | Memory & learning from mistakes | Not started (was Phase 8) |
| 10 | Hardening + full acceptance (reboot, Doze, revoke-access, leak scans, battery) | Not started (new) |

Phase 3 (0.3.0) implements the old "text chat arrives in Phase 3" slot; the UI now says voice arrives in Phase 4
and phone actions are not available yet. Phases 1-6 keep their old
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

### Phase 3 host verification

- `:core:common:test` - **29/29 pass**: `BliziToneTest` 2 (greeting boundaries 0/4 → evening, 5/11 → morning,
  12/16 → afternoon, 17/23 → evening; part-of-day matches), `OrbScanTest` 3 (radius/band geometry, edge mask
  solid → smoothstep fade → 0 at rim, circle half-chord incl. outside rim), `SecretRedactorTest` 11,
  `OrbDynamicsTest` 13.
- `:feature:brain:testDebugUnitTest` - **32/32 pass**: `NvidiaApiTest` 9 (existing verifyKey tests),
  `NvidiaApiChatTest` 10 (payload order system → user/assistant turns, model/max_tokens/temperature/stream,
  Authorization header, trimmed reply, blank/empty-choices/null-content → EMPTY_REPLY, malformed JSON/missing
  choices/wrong type → UNREADABLE_REPLY, 401/403 → AUTH, 404/410 → MODEL_UNAVAILABLE, 429 → RATE_LIMITED,
  5xx → SERVICE, timeout and unreachable server → NETWORK, blank key → AUTH with 0 requests; no test key in
  any failure message), `BliziBrainTest` 11 (primary success sends prompt + prepared turns once; empty →
  retry → success (2 requests); empty twice → fallback (3 requests, 3rd uses fallback model,
  `usedFallback=true`); unreadable → retry → fallback; 404 → fallback directly (2 requests); fallback failure
  reported plainly with no key leak; 401/403/429/500 not retried and not sent to fallback (1 request each);
  missing/blank key and blank conversation fail with 0 requests; `prepareConversation` blank/orphan/trailing
  trimming and 20-turn window starting and ending on a user turn), `BliziPersonalityTest` 2 (persona, address,
  blank address → "Sir", local date/time + part of day, Phase 3 limits, honesty/no-key-disclosure lines, no
  film names).
- `:feature:voice:testDebugUnitTest` - **71/71 pass** (unchanged; Phase 4 tests added): `FishAudioApiTest` 25 tests
  (verify + synthesize success/401/402/403 scope/429/503/network/JSON-instead-of-audio/empty/odd-byte trim/nvapi key
  rejected locally with 0 requests/key-leak checks), `FishKeyShapeTest` 7, `PcmAudioTest` 7.
- `:app:assembleDebug` - BUILD SUCCESSFUL, APK 0.4.0 (versionCode 4 / versionName "0.4.0").
- `:app:lintDebug` - BUILD SUCCESSFUL, **0 errors**, 43 pre-existing warnings (no new IDs flagged for permission/query/TTS/speech).
- Merged manifest permissions: still only `android.permission.INTERNET` (plus the AGP-generated
  `ai.blizi.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`); no source manifest changes.

### Phase 2 host record (kept; 0.2.0)

- `:core:common:test` 24/24, `:feature:brain` 9/9, `:feature:voice` 11/11, APK 12,526,914 bytes, lint 0 errors /
  43 warnings; `artifacts/phase2/preview/*.png` host layer composites showed rings rotating with no stray
  source text and no visible seam at the layer fades. Six review points were fixed before the Phase 2 commit
  (spring-back stickiness, consumed pointer tap, lifecycle-gated spring, greeting hour refresh, accessible
  chip/row sizes, bubble lines not implying a live task).

## Phase 3 device checks (TECNO KL7, Android 14, serial 13016374BW000173) - 2026-12-25 02:51-02:59 WAT

Screenshots are in `artifacts/phase3/` (git-ignored, NOT committed). The user was using the phone
concurrently; the phone disconnected from adb at ~02:59 and `adb devices -l` has shown nothing since, so the
list below separates what was actually observed from what was not.

### Confirmed on the phone

1. **Install over 0.2.0 with data preserved**: `adb install -r app\build\outputs\apk\debug\app-debug.apk` →
   `Success`; `dumpsys package ai.blizi.app` → `versionCode=3`, `versionName=0.3.0`, lastUpdateTime
   2026-12-25 02:51:24. App launched (`am start -n ai.blizi.app/.MainActivity`), Home rendered
   (`artifacts/phase3/home_0.3.0.png`): header `BLIZI`, `PHASE 3`, `SYS · 03`, `SETUP · READY`,
   `v0.3.0`, bubble `Good evening, Sir. At your service. What shall we look into?` at 02:51 (evening bracket
   is correct for 02:51), six preview chips, enabled-looking composer `Message Blizi…` + arrow, footer
   `PHASE 3 · TEXT CHAT · NO PHONE ACTIONS YET`; both saved keys still present (Settings still shows
   "Key saved" for NVIDIA and Fish, voice model ID still populated).
2. **NVIDIA "Test connection" passes on the phone**: tapped Test connection in Settings (02:51:53);
   logcat `Blizi/Settings`: `NVIDIA connection test started` → `NVIDIA connection test passed: Connected.
   qwen/qwen4-35b-a3b responded.` (1.7 s); screenshot `artifacts/phase3/settings_nvidia_0.3.0.png` shows the
   green result line. Root cause/cure is in "NVIDIA diagnosis" above. No key was removed or changed.
3. **Text composer + IME**: tapping the composer field focuses it and opens the keyboard (`mInputShown=true`),
   typing via adb (`Hello Blizi introduce yourself`) shows the draft in the field
   (`artifacts/phase3/chat_typed_0.3.0.png`). (The first tap at the pre-fix coordinates missed because the
   text field itself was smaller than its visual box; fixed by making the whole field area clickable to
   request focus, rebuilt, reinstalled and retested.)
4. **Real chat round trip**: IME Send (keyevent 66) sent the message; logcat `Blizi/Chat`: `Chat message sent
   (30 chars); asking NVIDIA` at 02:56:19.863; `Blizi/Interface`: `Live state -> THINKING` at 02:56:20.010
   (`artifacts/phase3/chat_thinking_0.3.0.png` - orb amber, `STATE · THINKING`, `WAITING FOR NVIDIA…`, user
   bubble, spinner; the thread auto-scrolls so the header/meta row is off-screen); then `Reply received
   (172 chars, model=qwen/qwen4-35b-a3b)` at 02:56:36.728 (~16.9 s) and `Live state -> IDLE`;
   `artifacts/phase3/chat_reply_0.3.0.png` shows the full thread, the reply in character ("Blizi, Sir - at your
   service. I think it's fair to say most people aren't up at this hour on Christmas morning; shall I simply
   stand by, or is there something on your mind?"), empty composer, IDLE orb. No message text in logcat
   (only lengths/model).
5. **Orb scan overlay (circular clip + soft edge)**: inspected the THINKING preview on-phone screenshots
   (`chat_thinking_0.3.0.png`, crop of the orb) and `preview_thinking_0.3.0.png` / `preview_speaking_0.3.0.png`:
   the moving band and fine horizontal lines sit inside the circular orb and feather out towards the rim;
   no square/rectangular boundary is visible. Pixel check at a column outside the circle but inside the orb
   box shows only the smooth state halo (no band step). Pure geometry in `OrbScanTest`.
6. **Preview mode in 0.3.0**: tapping the `THINKING` and `SPEAKING` chips switched to preview states with
   `STATE PREVIEW · PHASE 3`, `BLIZI · <MODE> PREVIEW` bubble, per-mode summary/footnote
   (`Preview only · no model call is being made.`), and the footer stays `PHASE 3 · TEXT CHAT · NO PHONE
   ACTIONS YET`; the live idle copy is replaced by the preview panel when a preview state is selected.
7. **Network failure path (logcat only; UI not re-captured)**: airplane mode was enabled via adb, `Are there`
   was typed and sent from Home at 02:58:52; logcat: `Chat message sent (9 chars); asking NVIDIA`,
   `Live state -> THINKING`, then `W/Blizi/Chat: Chat request failed: I could not find NVIDIA. Check your
   internet connection and try again.` (0.7 s, no retry loop). Airplane mode was disabled in a `finally`
   block (`airplane_mode_on=0`, ping to 8.8.8.8 succeeded after). **Caveat:** the screenshot taken for this
   test (`artifacts/phase3/chat_error_0.3.0.png`) shows the Settings screen, not Home - the phone had been
   navigated to Settings (user interaction or similar) during the scripted test, so the red error bubble /
   ERROR orb state were NOT visually captured. The error path is covered by unit tests and by the logcat
   line above; the on-screen error UI still needs a visual check.

### NOT verified on the phone (phone disconnected from adb at ~02:59; `adb devices -l` empty)

1. **Error state UI on Home**: red `BLIZI · NOT DELIVERED` bubble, `BLIZI · ERROR` tag, ERROR orb (red
   stalled visuals), `TAP THE ORB TO DISMISS ERROR`, tap-to-dismiss returning to IDLE. Logcat confirmed the
   failure text and path only. (Do NOT remove the user's key to force an error; use airplane mode briefly or
   a unit test.)
2. **NEW CHAT** button: clearing the thread (and cancelling an in-flight request) back to the greeting +
   preview panel; draft input kept.
3. **Rotation / configuration change** retaining the conversation; process death losing it (expected).
4. **Retry/fallback live**: the fallback model `google/gemma-3-12b-it` has never been chat-tested on the
   phone or host; empty/unreadable primary retry → fallback was exercised only with MockWebServer unit tests.
   Live THINKING latency was ~17 s for the first qwen reply (host/phone network at 02:56), so the 90 s call
   timeout is the current ceiling.
5. **Missing NVIDIA key UI** (placeholder `Add an NVIDIA key in Settings`, disabled send): not exercised on
   device because the user's key is saved and must not be removed; logic/unit-level only.
6. **DB / logcat leak scan after chat** for the 0.3.0 logs (pull `blizi.db` + WAL/SHM, query rows, scan DB,
   logcat and `artifacts/phase3/*.png` for key shapes; expect 0; chat rows expected: `Blizi/Chat` length-only
   messages and `Blizi/Interface` `Live state -> …` / `Preview state -> …`). Logcat shown live during the
   tests contained no key or message text, but the pulled-DB scan was not run.
7. **Settings → Logs navigation** on 0.3.0 (Settings itself was opened and rendered; Logs was not re-opened);
   Settings About copy `Blizi 0.3.0 · Phase 3` + new subtitle not visually confirmed on device.
8. **All six preview states on 0.3.0** (only THINKING and SPEAKING were captured after the overlay change;
   IDLE was captured live; LISTENING/EXECUTING/ERROR previews not re-checked), plus Phase 2 items still open:
   drag-parallax/spring, scrolling on short screens, TalkBack semantics, animation clock pausing with screen
   off / backgrounded (not measured), cold-start after force-stop (keys decrypt after process restart is
   implied by the 0.3.0 install preserving `SETUP · READY` and by Test connection working, but force-stop +
   relaunch was not done), large-font clipping, and long-run 30 fps smoothness/heat.
9. **Keyboard/IME Send key vs. arrow button** (only hardware/IME keyevent 66 tested), landscape layout, and
   multiple rapid sends.

### Phase 1 pending checks (updated)

1. Logs screen on device: rows newest-first, level chips, empty state, Clear-logs confirm dialog (still open;
   Logs was not re-opened on 0.3.0).
2. "Remove saved key" flow on device (still open; do not remove the user's real keys without asking).
3. Real-key success paths: **NVIDIA now verified on device on 0.3.0** (`Connected. qwen/qwen4-35b-a3b
   responded.`, 2026-12-25 02:51:54). **Fish Audio still returns HTTP 401 ×8 with the saved key** (not
   touched in Phase 3; user's key issue, out of Phase 3 scope); Fish voice-model lookup remains blocked behind
   it.
4. Invalid-key behaviour on device (dummy keys → 401/403/400-style messages): unit tests only.
5. Re-test the 7 Keystore instrumented tests if any data-layer code changes (data layer unchanged in Phase 3).

## Device / repo state at hand-off

- **Phone**: TECNO KL7, Android 14 (SDK 34), serial `13016374BW000173`; **not connected at hand-off**
  (`adb devices -l` shows no devices; reconnect USB / unlock and accept debugging if it shows `offline`).
  Debug build `ai.blizi.app` **0.3.0 (versionCode 3)** is installed (over 0.2.0, data and keys preserved).
  Airplane mode is off (`airplane_mode_on=0`) and mobile data connectivity was confirmed with a ping after
  the error test; the phone was left on the Blizi app's Settings/Home activity.
- **Git**: `main` has Phase 1 (`d6355fe`), Phase 2 code (`6cb38af`), Phase 2 install record (`16752c4`),
  system-presence plan docs (`55b3634`), then this Phase 3 commit (0.3.0 text chat, personality, greeting
  by time of day, orb scan circular clip, tests, settings About copy), and this Phase 4 commit
  (0.4.0 voice, Fish Audio with key validation, Android TTS fallback, real audio level driving SPEAKING).
  `artifacts/` (screenshots incl. `artifacts/phase4/*`, layer previews, tools) and `local.properties` are
  git-ignored and NOT committed. Tracked Phase 4 additions: `feature/voice/**` (8 main + 3 test files),
  `core/common/.../BliziInfo.kt` `VERSION="0.4.0"`, `PHASE=4`, `app/build.gradle.kts` versionCode 4 /
  versionName "0.4.0", `AndroidManifest.xml` (`RECORD_AUDIO` + `<queries>`), plus all modified source files
  listed in the git diff. Phase 3 files remain tracked as before.
- **Safety**: the user's API keys were never written to any repo file, log, DB or commit. Phase 4 reads the
  Fish key only at send time in the ViewModel and passes it to `FishAudioApi` for the Authorization header
  only; logs contain lengths/prefixes/categories/boolean flags but never message text or key characters.
  The saved Fish key is the user's NVIDIA key (`nvapi-…`); a real `sk-fish-…` key from
  <https://fish.audio/app/api-keys/> is needed for live Fish Audio TTS. Do not clear the saved NVIDIA key
  without asking; it remains stored encrypted in Android Keystore.
- **Phase 4 is committed** and the app is installed on the phone as version 0.4.0. Phase 5 must not start
  without explicit user approval. The user has approved Phase 4; wait for separate approval before Phase 5.

## Suggested next session (in order)

1. Reconnect the phone (`adb devices -l` must show `13016374BW000173 device`; unlock / accept USB debugging).
   Do not clear app data. 0.4.0 is already installed (Phase 4 version). Verify the on-device Phase 4 checks:
   - MIC permission dialog (deny → notice + ERROR; allow → LISTENING state)
   - Typed message + send → THINKING → reply → SPEAKING with real audio level
   - Fish Audio unavailable notice + Android TTS fallback when saved key is NVIDIA key
   - Settings Fish card warning + Test connection same-as-NVIDIA message + save guard rejecting dummy keys
   - Background/home → voice stopped, screen-off pause, rotation/recreation
   - NEW CHAT cancelling speech, Logs reachable, six-state preview chips still cycle
   Save any new screenshots in `artifacts/phase4/`.
2. Re-run `.\gradlew.bat :core:common:test :feature:brain:testDebugUnitTest :feature:voice:testDebugUnitTest :app:lintDebug`
   after any change; fix and record.
3. **Fish Audio key requirement**: The saved Fish Audio key is currently the user's NVIDIA key
   (`nvapi-…`, length 70), not a Fish Audio key. To use live Fish Audio TTS, the user must create a
   real Fish Audio key at <https://fish.audio/app/api-keys/>:
   - The key must start with `sk-fish-` (Classic or Scoped, with `tts:write` scope)
   - After pasting a real key in Settings → Fish Audio → "Test connection", live TTS via Fish Audio
     will work, and the SPEAKING state will use Fish Audio audio levels instead of Android TTS fallback.
   - If no real key is saved, the app honestly falls back to Android's built-in TTS (which works without
     any external key); the notice `"Fish Audio unavailable — This is an NVIDIA API key... Create a Fish
     Audio key at fish.audio → API Keys (it starts with sk-fish-)"` is shown.
   - Do NOT clear the saved NVIDIA key; just add a Fish Audio key alongside it, or replace it after
     obtaining a proper `sk-fish-…` key from Fish Audio.
4. Later phases only with separate approval: Phase 5 tools/settings → Phase 6 Accessibility screen control →
   Phase 7 "Blizi is the phone" (Home + Digital Assistant roles, persistent FGS, boot, onboarding) → Phase 8
   wake word → Phase 9 memory → Phase 10 hardening. The system-presence plan above is **plan only**; nothing
   from Phases 5-10 is implemented yet, and the no-root limits must be reported honestly rather than worked
   around with hidden APIs/root.
