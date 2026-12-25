package ai.blizi.feature.logs

import ai.blizi.core.common.log.BliziLog
import ai.blizi.core.common.log.LogLevel
import ai.blizi.core.common.log.LogRecord
import ai.blizi.core.common.log.LogStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class LogFilter(val label: String, val level: LogLevel?) {
    ALL("All", null),
    DEBUG("Debug", LogLevel.DEBUG),
    INFO("Info", LogLevel.INFO),
    WARN("Warn", LogLevel.WARN),
    ERROR("Error", LogLevel.ERROR),
}

data class LogsUiState(
    val logs: List<LogRecord> = emptyList(),
    val filter: LogFilter = LogFilter.ALL,
    val totalCount: Int = 0,
)

class LogsViewModel(
    private val logStore: LogStore,
    private val log: BliziLog,
) : ViewModel() {

    private val filter = MutableStateFlow(LogFilter.ALL)

    private val source = logStore.observe(LogStore.DEFAULT_LIMIT).catch { emit(emptyList()) }

    val uiState: StateFlow<LogsUiState> = combine(source, filter) { records, selected ->
        val visible = if (selected.level == null) records else records.filter { it.level == selected.level }
        LogsUiState(logs = visible, filter = selected, totalCount = records.size)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LogsUiState())

    fun setFilter(value: LogFilter) {
        filter.value = value
    }

    fun clearLogs() {
        viewModelScope.launch {
            logStore.clear()
            log.info(TAG, "Logs cleared by user")
        }
    }

    companion object {
        private const val TAG = "Logs"
    }
}
