package ai.blizi.feature.orb

import ai.blizi.core.common.BliziMode
import ai.blizi.core.common.BliziTone
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix

/** Credential state the interface needs to know about, without touching the secrets themselves. */
data class InterfaceSetup(
    val hasNvidiaKey: Boolean = false,
    val hasFishKey: Boolean = false,
    val hasVoiceId: Boolean = false,
) {
    val isComplete: Boolean get() = hasNvidiaKey && hasFishKey && hasVoiceId

    /** Human-readable names of anything still missing, in setup order. */
    val missingLabels: List<String>
        get() = buildList {
            if (!hasNvidiaKey) add("NVIDIA key")
            if (!hasFishKey) add("Fish Audio key")
            if (!hasVoiceId) add("voice model ID")
        }
}

/** Per-state visual identity. Colours only ever apply to overlays/accents; idle is the untouched photo. */
@Immutable
data class ModeVisuals(
    val accent: Color,
    val glow: Color,
    val bubbleTag: String,
    val previewSummary: String,
    val previewFootnote: String,
)

private val IdleVisuals = ModeVisuals(
    accent = Color(0xFF5FD8FF),
    glow = Color(0xFF5FD8FF),
    bubbleTag = "BLIZI",
    previewSummary = "Idle · calm breathing, slow rings, soft glow.",
    previewFootnote = "Resting state · no request is in flight.",
)

private val ModeVisualsMap: Map<BliziMode, ModeVisuals> = mapOf(
    BliziMode.IDLE to IdleVisuals,
    BliziMode.LISTENING to ModeVisuals(
        accent = Color(0xFF4DE8C8),
        glow = Color(0xFF2FE3BE),
        bubbleTag = "BLIZI · LISTENING PREVIEW",
        previewSummary = "Preview listening · faster rings and expanding ripples.",
        previewFootnote = "Preview only · the microphone is not recording.",
    ),
    BliziMode.THINKING to ModeVisuals(
        accent = Color(0xFFFFC24D),
        glow = Color(0xFFFFAE1F),
        bubbleTag = "BLIZI · THINKING PREVIEW",
        previewSummary = "Preview thinking · amber glow, fast rings, radar sweep.",
        previewFootnote = "Preview only · no model call is being made.",
    ),
    BliziMode.SPEAKING to ModeVisuals(
        accent = Color(0xFFA9F4FF),
        glow = Color(0xFF63E2FF),
        bubbleTag = "BLIZI · SPEAKING PREVIEW",
        previewSummary = "Preview speaking · bars, glow and scale follow the audio level.",
        previewFootnote = "Preview only · synthetic envelope; live speech uses the measured audio level.",
    ),
    BliziMode.EXECUTING to ModeVisuals(
        accent = Color(0xFF8FA0FF),
        glow = Color(0xFF6F86FF),
        bubbleTag = "BLIZI · EXECUTING PREVIEW",
        previewSummary = "Preview executing · stepped rings and a blue progress arc.",
        previewFootnote = "Preview only · no task is being carried out.",
    ),
    BliziMode.ERROR to ModeVisuals(
        accent = Color(0xFFFF6B6B),
        glow = Color(0xFFFF4040),
        bubbleTag = "BLIZI · ERROR PREVIEW",
        previewSummary = "Preview error · stalled rings and a slow red pulse.",
        previewFootnote = "Preview only · nothing has actually failed.",
    ),
)

fun modeVisuals(mode: BliziMode): ModeVisuals = ModeVisualsMap.getValue(mode)

/** Summary line for the state-preview panel; live states use real wording, not "preview". */
fun stateSummary(mode: BliziMode, isPreview: Boolean): String = when {
    isPreview -> modeVisuals(mode).previewSummary
    mode == BliziMode.LISTENING -> "Listening · faster rings and expanding ripples."
    mode == BliziMode.THINKING -> "Thinking · amber glow, fast rings, radar sweep."
    mode == BliziMode.SPEAKING -> "Speaking · bars, glow and scale follow the measured audio level."
    mode == BliziMode.ERROR -> "Error · stalled rings and a slow red pulse."
    else -> modeVisuals(mode).previewSummary
}

/** Footnote for the state-preview panel. Live states never claim that nothing happened. */
fun stateFootnote(mode: BliziMode, isPreview: Boolean): String = when {
    isPreview -> modeVisuals(mode).previewFootnote
    mode == BliziMode.LISTENING -> "Live · the microphone is transcribing your speech."
    mode == BliziMode.THINKING -> "Live · waiting for NVIDIA to answer."
    mode == BliziMode.SPEAKING -> "Live · the level comes from the audio being played."
    mode == BliziMode.ERROR -> "Live · the last requested action failed; the reason is in the conversation."
    else -> modeVisuals(mode).previewFootnote
}

/**
 * Colour grading for the photo layers, applied as a graphics filter only (the PNG assets stay
 * untouched). Idle returns null so the reference photo is shown exactly as supplied.
 */
fun orbColorFilter(mode: BliziMode): ColorFilter? = when (mode) {
    BliziMode.IDLE -> null
    BliziMode.LISTENING -> scaledColorFilter(0.94f, 1.05f, 1.02f)
    BliziMode.THINKING -> scaledColorFilter(1.08f, 0.92f, 0.64f)
    BliziMode.SPEAKING -> scaledColorFilter(1.10f, 1.10f, 1.10f)
    BliziMode.EXECUTING -> scaledColorFilter(0.84f, 0.93f, 1.20f)
    BliziMode.ERROR -> scaledColorFilter(1.04f, 0.55f, 0.56f)
}

private fun scaledColorFilter(red: Float, green: Float, blue: Float): ColorFilter =
    ColorFilter.colorMatrix(
        ColorMatrix().apply { setToScale(red, green, blue, 1f) },
    )

/** Time-of-day greeting; single source of truth lives in [BliziTone] and is unit-tested. */
fun greetingForHour(hourOfDay: Int): String = BliziTone.greetingForHour(hourOfDay)

/**
 * The live speech bubble: a real greeting that follows the local time of day and says honestly
 * whether text chat is ready (NVIDIA key saved) or still needs setup.
 */
fun greetingCopy(setup: InterfaceSetup, addressName: String, hourOfDay: Int): String {
    val address = addressName.trim().ifEmpty { "Sir" }
    val greeting = "${greetingForHour(hourOfDay)}, $address."
    return if (setup.hasNvidiaKey) {
        "$greeting At your service. What shall we look into?"
    } else {
        "$greeting Text chat needs an NVIDIA key. Add one in Settings and I am at your service."
    }
}

/**
 * Copy shown in the speech bubble while previewing one of the animated states. Preview lines
 * describe what the animation represents and never claim that a call, microphone or task is live.
 */
fun previewBubbleCopy(mode: BliziMode): String = when (mode) {
    BliziMode.IDLE ->
        "Idle: calm breathing, slow rings and a soft glow while Blizi waits for your next message."
    BliziMode.LISTENING ->
        "Listening preview: the rings quicken and ripples spread the way they will when Blizi listens for your voice."
    BliziMode.THINKING ->
        "Thinking preview: amber light, faster rings and a sweep for the moment Blizi works through a plan."
    BliziMode.SPEAKING ->
        "Speaking preview: the glow, breathing and bars follow the audio level as Blizi will when it speaks."
    BliziMode.EXECUTING ->
        "Executing preview: the rings tick in measured steps as they will while a task is under way."
    BliziMode.ERROR ->
        "Error preview: the rings hold still and the red glow makes a problem plain."
}
