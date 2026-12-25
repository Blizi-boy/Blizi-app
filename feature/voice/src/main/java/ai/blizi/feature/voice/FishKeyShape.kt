package ai.blizi.feature.voice

/**
 * Describes the *shape* of a Fish Audio API key for diagnostics and paste validation without
 * revealing any part of it.
 *
 * Logs only a prefix category, the length and a few boolean flags. [problem] gives the user a
 * plain reason when a pasted value cannot be a Fish Audio API key (for example an NVIDIA
 * `nvapi-` key, a one-time `ek-fish-` token or a value with a stray `Bearer ` prefix).
 */
object FishKeyShape {
    const val PREFIX_FISH = "sk-fish-"
    const val PREFIX_EPHEMERAL_FISH = "ek-fish-"
    const val PREFIX_NVIDIA = "nvapi-"
    const val PREFIX_BEARER = "Bearer-prefixed"
    const val PREFIX_JWT = "jwt-like"
    const val PREFIX_SK_OTHER = "sk-other"
    const val PREFIX_HEX32 = "hex32"
    const val PREFIX_UUID = "uuid"
    const val PREFIX_OTHER = "other"

    private const val MIN_SECRET_CHARS = 9

    private val hex32 = Regex("[0-9a-fA-F]{32}")
    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    fun prefixCategory(key: String): String {
        val trimmed = key.trim()
        return when {
            trimmed.startsWith(PREFIX_FISH, ignoreCase = true) -> PREFIX_FISH
            trimmed.startsWith(PREFIX_EPHEMERAL_FISH, ignoreCase = true) -> PREFIX_EPHEMERAL_FISH
            trimmed.startsWith(PREFIX_NVIDIA, ignoreCase = true) -> PREFIX_NVIDIA
            trimmed.startsWith("Bearer ", ignoreCase = true) -> PREFIX_BEARER
            trimmed.startsWith("eyJ") -> PREFIX_JWT
            trimmed.startsWith("sk-", ignoreCase = true) -> PREFIX_SK_OTHER
            hex32.matches(trimmed) -> PREFIX_HEX32
            uuid.matches(trimmed) -> PREFIX_UUID
            else -> PREFIX_OTHER
        }
    }

    /** Safe one-line description; never includes characters from the key itself. */
    fun describe(key: String): String {
        val trimmed = key.trim()
        val hasOuterWhitespace = key != trimmed
        val hasInnerWhitespace = trimmed.any { it.isWhitespace() }
        val hasNonAsciiOrControl = trimmed.any { it.code < 33 || it.code > 126 }
        val hasQuotes = trimmed.startsWith("\"") || trimmed.startsWith("'") ||
            trimmed.endsWith("\"") || trimmed.endsWith("'")
        return "prefix=${prefixCategory(key)}, length=${trimmed.length}, " +
            "outerWhitespace=$hasOuterWhitespace, innerWhitespace=$hasInnerWhitespace, " +
            "nonAsciiOrControl=$hasNonAsciiOrControl, quotes=$hasQuotes"
    }

    /**
     * Returns a user-facing explanation when [key] cannot be a Fish Audio API key, or null when
     * it has the documented `sk-fish-…` shape. The message never includes any part of the key.
     */
    fun problem(key: String): String? {
        val trimmed = key.trim()
        return when {
            trimmed.startsWith(PREFIX_NVIDIA, ignoreCase = true) ->
                "This is an NVIDIA API key (nvapi-…), not a Fish Audio key. " +
                    "Create a Fish Audio key at fish.audio → API Keys (it starts with sk-fish-)."
            trimmed.startsWith(PREFIX_EPHEMERAL_FISH, ignoreCase = true) ->
                "This is a one-time Fish Audio token (ek-fish-…), not a saved API key. " +
                    "Use a key that starts with sk-fish-."
            trimmed.startsWith(PREFIX_FISH, ignoreCase = true) &&
                trimmed.length >= PREFIX_FISH.length + MIN_SECRET_CHARS -> null
            trimmed.startsWith(PREFIX_FISH, ignoreCase = true) ->
                "This Fish Audio key is incomplete. Copy the full key (sk-fish-…) from fish.audio → API Keys."
            trimmed.startsWith("Bearer ", ignoreCase = true) ->
                "Paste only the Fish Audio key itself, without the word \"Bearer\". It starts with sk-fish-."
            else ->
                "This does not look like a Fish Audio key. Fish Audio keys start with sk-fish-; " +
                    "copy the whole key from fish.audio → API Keys."
        }
    }
}
