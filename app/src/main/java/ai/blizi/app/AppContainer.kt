package ai.blizi.app

import ai.blizi.feature.brain.NvidiaApi
import ai.blizi.feature.brain.BliziBrain
import ai.blizi.feature.tools.ToolRegistry
import ai.blizi.feature.tools.AttachmentStore
import ai.blizi.feature.tools.phone.PhoneActionTool
import ai.blizi.feature.tools.phone.PhoneScreenshotTool
import ai.blizi.feature.tools.phone.PhoneScreenTool
import ai.blizi.feature.tools.control.PhoneControl
import ai.blizi.feature.tools.control.ServiceHolder
import ai.blizi.feature.voice.AndroidSpeechInput
import ai.blizi.feature.voice.AndroidVoiceSpeaker
import ai.blizi.feature.voice.FishAudioApi
import ai.blizi.feature.voice.SpeechInput
import ai.blizi.feature.voice.VoiceSpeaker
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import ai.blizi.core.data.db.BliziDatabase
import ai.blizi.core.data.logs.DatabaseLog
import ai.blizi.core.data.secrets.KeystoreSecretStore
import ai.blizi.core.data.settings.SettingsRepository

/**
 * Manual dependency container (no DI framework yet). Everything is lazy so app startup
 * only touches what the first screen needs.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(
            secrets = KeystoreSecretStore(appContext),
            prefs = appContext.getSharedPreferences(SettingsRepository.PREFS_NAME, Context.MODE_PRIVATE),
        )
    }

    private val database: BliziDatabase by lazy { BliziDatabase.create(appContext) }

    /** Implements both BliziLog (write) and LogStore (read/clear). */
    val log: DatabaseLog by lazy {
        DatabaseLog(
            dao = database.logDao(),
            secretSnapshot = { settingsRepository.secretSnapshot() },
        )
    }

    val nvidiaApi: NvidiaApi by lazy { NvidiaApi() }

    /** Attachment store for screenshots and files produced by phone control tools. */
    val attachmentStore: AttachmentStore by lazy {
        AttachmentStore(appContext.filesDir)
    }

    /** Holds the AccessibilityService instance and lifecycle. */
    val phoneScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val serviceHolder: ServiceHolder by lazy { ServiceHolder() }

    /** Phone control orchestrator backed by BliziAccessibilityService. */
    val phoneControl: PhoneControl by lazy {
        PhoneControl(appContext, phoneScope, serviceHolder)
    }
    /** Floating living-body orb overlay attached to the phone-control service while tools run. */
    val floatingOverlay: BliziFloatingOverlay by lazy { BliziFloatingOverlay(phoneControl.session) }

    /** Full-screen edge-glow + live cursor overlay attached to the phone-control service. */
    val screenEffectsOverlay: BliziScreenEffectsOverlay by lazy { BliziScreenEffectsOverlay(phoneControl.session) }

    /** Tool registry: built-in + connected tools, permission-aware execution. */
    val toolRegistry: ToolRegistry by lazy {
        ToolRegistry(
            builtIn = listOf(
                PhoneScreenTool(phoneControl, attachmentStore),
                PhoneScreenshotTool(phoneControl, attachmentStore),
                PhoneActionTool(phoneControl, attachmentStore),
            ).map { OverlayPhoneTool(it, floatingOverlay) },
        )
    }

    /** Brain with tool support wired to the registry and settings-provided permissions. */
    val brain: BliziBrain by lazy {
        BliziBrain(
            api = nvidiaApi,
            toolRegistry = toolRegistry,
        )
    }

    val fishAudioApi: FishAudioApi by lazy { FishAudioApi() }

    /** Speech-to-text through Android's SpeechRecognizer (system recognition service). */
    val speechInput: SpeechInput by lazy { AndroidSpeechInput(appContext) }

    /** Speaker playback with measured levels: AudioTrack for Fish PCM, Android TTS fallback. */
    val voiceSpeaker: VoiceSpeaker by lazy { AndroidVoiceSpeaker(appContext) }
}
