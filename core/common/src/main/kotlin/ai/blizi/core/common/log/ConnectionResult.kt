package ai.blizi.core.common.log

/** Outcome of a service connectivity check. Messages never contain credentials. */
sealed interface ConnectionResult {
    data class Success(val detail: String) : ConnectionResult
    data class Failure(val reason: String) : ConnectionResult

    fun message(): String = when (this) {
        is Success -> detail
        is Failure -> reason
    }
}
