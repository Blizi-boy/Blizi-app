package ai.blizi.core.data.secrets

/** Small key/value store for credentials. Implementations must encrypt values at rest. */
interface SecretStore {
    /** Stores (or replaces) [value] under [key]. Returns false if secure storage failed. */
    fun put(key: String, value: String): Boolean

    /** Returns the plaintext value, or null if absent or undecryptable. */
    fun get(key: String): String?

    /** True only when a non-empty, decryptable value is stored for [key]. */
    fun contains(key: String): Boolean

    fun remove(key: String)

    fun clear()
}
