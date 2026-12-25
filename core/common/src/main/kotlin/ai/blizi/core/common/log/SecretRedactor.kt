package ai.blizi.core.common.log

/**
 * Removes credentials from arbitrary text before it is logged.
 *
 * First every known secret (exact match) is replaced, then common credential shapes
 * (provider key prefixes, bearer tokens, auth headers, JSON secret fields, query
 * parameters and `api_key=...` style assignments) are scrubbed. Purely lexical, so it
 * is unit-testable on the JVM.
 */
object SecretRedactor {
    const val PLACEHOLDER = "[REDACTED]"

    private const val MIN_SECRET_LENGTH = 4

    private val bearerRegex = Regex("""(?i)\b(bearer\s+)[A-Za-z0-9._~+/=-]{6,}""")
    private val nvidiaKeyRegex = Regex("""\bnvapi-[A-Za-z0-9_\-]{6,}""")
    private val fishKeyRegex = Regex("""\bsk-fish-[A-Za-z0-9_\-]{6,}""")
    private val authorizationHeaderRegex = Regex("""(?i)\b(authorization\s*[:=]\s*)(?!bearer\b)(?!\[REDACTED])[^\s,;]+""")
    private val jsonSecretFieldRegex =
        Regex("""(?i)("(?:api[_-]?key|authorization|access[_-]?token|refresh[_-]?token|token|secret|password)"\s*:\s*")[^"]*(")""")
    private val queryParamRegex = Regex("""(?i)([?&](?:api[_-]?key|key|token|access_token)=)[^&\s]+""")
    private val assignmentRegex =
        Regex("""(?i)\b([a-z_]*(?:api[_-]?key|token|secret|password)[a-z_]*\s*[=:]\s*)(?!\[REDACTED])[^\s,;&"']+""")

    fun redact(input: String, secrets: Collection<String> = emptyList()): String {
        if (input.isEmpty()) return input
        var out = input

        for (secret in secrets) {
            val trimmed = secret.trim()
            if (trimmed.length >= MIN_SECRET_LENGTH) {
                out = out.replace(trimmed, PLACEHOLDER)
            }
        }

        out = nvidiaKeyRegex.replace(out, PLACEHOLDER)
        out = fishKeyRegex.replace(out, PLACEHOLDER)
        out = bearerRegex.replace(out) { match -> match.groupValues[1] + PLACEHOLDER }
        out = jsonSecretFieldRegex.replace(out) { match ->
            match.groupValues[1] + PLACEHOLDER + match.groupValues[2]
        }
        out = authorizationHeaderRegex.replace(out) { match ->
            match.groupValues[1] + PLACEHOLDER
        }
        out = queryParamRegex.replace(out) { match ->
            match.groupValues[1] + PLACEHOLDER
        }
        out = assignmentRegex.replace(out) { match ->
            match.groupValues[1] + PLACEHOLDER
        }
        return out
    }
}
