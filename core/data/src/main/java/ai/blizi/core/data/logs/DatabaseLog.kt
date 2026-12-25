package ai.blizi.core.data.logs

import ai.blizi.core.common.log.BliziLog
import ai.blizi.core.common.log.LogLevel
import ai.blizi.core.common.log.LogRecord
import ai.blizi.core.common.log.LogStore
import ai.blizi.core.common.log.SecretRedactor
import ai.blizi.core.data.db.LogDao
import ai.blizi.core.data.db.LogEntity
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Writes logs to logcat and the Room database after redacting secrets.
 *
 * A failure to persist a log line must never crash a feature, so storage errors are
 * swallowed (logcat still receives the redacted line).
 */
class DatabaseLog(
    private val dao: LogDao,
    private val secretSnapshot: () -> List<String>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) : BliziLog, LogStore {

    override suspend fun debug(tag: String, message: String) = write(LogLevel.DEBUG, tag, message, null)

    override suspend fun info(tag: String, message: String) = write(LogLevel.INFO, tag, message, null)

    override suspend fun warn(tag: String, message: String) = write(LogLevel.WARN, tag, message, null)

    override suspend fun error(tag: String, message: String, throwable: Throwable?) {
        val detail = throwable?.let { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
        write(LogLevel.ERROR, tag, message, detail)
    }

    override fun observe(limit: Int): Flow<List<LogRecord>> =
        dao.observe(limit).map { entities -> entities.map { it.toRecord() } }

    override suspend fun clear() {
        withContext(ioDispatcher) { dao.clear() }
    }

    private suspend fun write(level: LogLevel, tag: String, message: String, detail: String?) {
        val raw = if (detail.isNullOrBlank()) message else "$message — $detail"
        val clean = SecretRedactor.redact(raw, safeSecrets()).take(MAX_MESSAGE_LENGTH)
        val cleanTag = tag.take(MAX_TAG_LENGTH)

        try {
            when (level) {
                LogLevel.DEBUG -> Log.d("Blizi/$cleanTag", clean)
                LogLevel.INFO -> Log.i("Blizi/$cleanTag", clean)
                LogLevel.WARN -> Log.w("Blizi/$cleanTag", clean)
                LogLevel.ERROR -> Log.e("Blizi/$cleanTag", clean)
            }
        } catch (_: Throwable) {
            // android.util.Log is unavailable in plain JVM unit tests; ignore.
        }

        try {
            withContext(ioDispatcher) {
                dao.insert(
                    LogEntity(
                        timestampMs = clock(),
                        level = level.name,
                        tag = cleanTag,
                        message = clean,
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Never let logging break the caller.
        }
    }

    private fun safeSecrets(): List<String> = try {
        secretSnapshot()
    } catch (_: Throwable) {
        emptyList()
    }

    private fun LogEntity.toRecord() = LogRecord(
        id = id,
        timestampMs = timestampMs,
        level = runCatching { LogLevel.valueOf(level) }.getOrDefault(LogLevel.INFO),
        tag = tag,
        message = message,
    )

    companion object {
        const val MAX_MESSAGE_LENGTH = 4000
        const val MAX_TAG_LENGTH = 40
    }
}
