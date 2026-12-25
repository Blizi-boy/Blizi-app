package ai.blizi.core.common.log

import kotlinx.coroutines.flow.Flow

/** Read/clear side of the local log store (newest entries first). */
interface LogStore {
    fun observe(limit: Int = DEFAULT_LIMIT): Flow<List<LogRecord>>
    suspend fun clear()

    companion object {
        const val DEFAULT_LIMIT = 500
    }
}
