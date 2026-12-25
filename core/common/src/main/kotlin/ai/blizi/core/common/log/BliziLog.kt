package ai.blizi.core.common.log

/**
 * Application log facade. Every message passed through here is redacted before it is
 * written anywhere (database or logcat), so callers may pass error text safely.
 */
interface BliziLog {
    suspend fun debug(tag: String, message: String)
    suspend fun info(tag: String, message: String)
    suspend fun warn(tag: String, message: String)
    suspend fun error(tag: String, message: String, throwable: Throwable? = null)
}
