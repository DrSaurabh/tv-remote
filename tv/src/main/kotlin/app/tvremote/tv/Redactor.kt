package app.tvremote.tv

/** Removes the token and shortens identifiers in every line before it is written. */
class Redactor {
    @Volatile private var secrets: List<String> = emptyList()
    @Volatile private var identifiers: List<String> = emptyList()

    /** Remembers a token, in every form in which it could turn up. Call before logging anything about it. */
    @Synchronized fun addSecret(token: String?) {
        if (token.isNullOrEmpty()) return
        val forms = listOf(token, java.net.URLEncoder.encode(token, "UTF-8"), Json.quote(token).drop(1).dropLast(1))
        secrets = (secrets + forms).distinct().sortedByDescending { it.length }
    }

    /** Remembers an identifier (such as the TV's duid) of which only the last 4 characters may be shown. */
    @Synchronized fun addIdentifier(id: String?) {
        if (id == null || id.length < 5) return
        identifiers = (identifiers + listOf(id, id.removePrefix("uuid:"))).distinct().sortedByDescending { it.length }
    }

    /** A MAC address is also hidden when it is written without separators. */
    fun addMac(mac: String?) = addIdentifier(mac?.filterNot { it == ':' || it == '-' })

    fun clean(text: String): String {
        var out = text
        for (secret in secrets) out = out.replace(secret, "[token]")
        for (id in identifiers) if (id.length > 4) out = out.replace(id, "..." + id.takeLast(4), ignoreCase = true)
        out = TOKEN_IN_URL.replace(out) { it.groupValues[1] + "[token]" }
        out = TOKEN_IN_JSON.replace(out) { it.groupValues[1] + "[token]" }
        out = UUID.replace(out) { "..." + it.value.takeLast(4) }
        return MAC.replace(out) { "..." + it.value.replace(Regex("[:-]"), "").takeLast(4) }
    }

    private companion object {
        val TOKEN_IN_URL = Regex("(token=)[^&\\s\"']+", RegexOption.IGNORE_CASE)
        val TOKEN_IN_JSON = Regex("(\\\\*\"token\\\\*\"\\s*:\\s*)(\\\\*\"[^\"]*\"?|[^,}\\s]+)", RegexOption.IGNORE_CASE)
        val UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        val MAC = Regex("(?<![0-9a-fA-F])[0-9a-fA-F]{2}([:-][0-9a-fA-F]{2}){5}(?![0-9a-fA-F])")
    }
}
