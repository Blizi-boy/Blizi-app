package ai.blizi.core.common

/**
 * The six visual/behavioural states Blizi can be in. Phase 2 renders and animates a
 * distinct appearance for each; Phases 3-4+ drive these from the real brain and voice.
 */
enum class BliziMode(val label: String) {
    IDLE("Idle"),
    LISTENING("Listening"),
    THINKING("Thinking"),
    SPEAKING("Speaking"),
    EXECUTING("Executing"),
    ERROR("Error");

    /** Cycles through the preview order and wraps back to idle. */
    fun next(): BliziMode = entries[(ordinal + 1) % entries.size]
}
