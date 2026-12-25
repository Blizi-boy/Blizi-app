package ai.blizi.core.common.log

enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

/** One persisted log line. [message] is always stored after secret redaction. */
data class LogRecord(
    val id: Long = 0,
    val timestampMs: Long = 0,
    val level: LogLevel = LogLevel.INFO,
    val tag: String = "",
    val message: String = "",
)
