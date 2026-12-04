package dev.openworkbench.android

/** Cumulative text only. Never publish a known raw secret or its unfinished trailing prefix. */
internal object StreamingCredentialPreview {
    fun safeText(cumulative: String, secrets: List<String>): String {
        val known = secrets.filter(String::isNotEmpty).distinct()
        val redacted = CredentialTextPolicy.redact(cumulative, known)
        val withheld = known.maxOfOrNull { longestPrefixSuffix(redacted, it) } ?: 0
        var end = redacted.length - withheld
        // A transport may temporarily end halfway through a supplementary code point.
        if (end > 0 && Character.isHighSurrogate(redacted[end - 1])) end--
        return redacted.substring(0, end)
    }

    /** KMP bounds work to the secret and trailing text, not quadratic prefix comparisons. */
    private fun longestPrefixSuffix(text: String, secret: String): Int {
        if (secret.length <= 1) return 0 // Entire one-character matches were already redacted.
        val prefixes = IntArray(secret.length)
        var matched = 0
        for (index in 1 until secret.length) {
            while (matched > 0 && secret[index] != secret[matched]) matched = prefixes[matched - 1]
            if (secret[index] == secret[matched]) matched++
            prefixes[index] = matched
        }
        matched = 0
        for (index in maxOf(0, text.length - secret.length + 1) until text.length) {
            while (matched > 0 && text[index] != secret[matched]) matched = prefixes[matched - 1]
            if (text[index] == secret[matched]) matched++
            if (matched == secret.length) matched = prefixes[matched - 1]
        }
        return matched
    }
}
