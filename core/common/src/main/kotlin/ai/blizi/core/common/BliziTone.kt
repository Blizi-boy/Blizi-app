package ai.blizi.core.common

/**
 * Small, pure pieces of Blizi's voice that are shared by the interface and the brain.
 * Keeping them here lets the time-of-day greeting be unit-tested without Android.
 */
object BliziTone {
    /** Time-of-day greeting used in the home bubble and chat opening. */
    fun greetingForHour(hourOfDay: Int): String = when (hourOfDay) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        else -> "Good evening"
    }

    /** Lower-case part of day for the brain's context line. */
    fun partOfDay(hourOfDay: Int): String = when (hourOfDay) {
        in 5..11 -> "morning"
        in 12..16 -> "afternoon"
        else -> "evening"
    }
}
