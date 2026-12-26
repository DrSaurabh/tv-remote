package app.tvremote.tv

/** What the app remembers about its TV. [token] is a credential: see [Redactor]. */
data class Pairing(
    val ip: String, val duid: String, val mac: String, val model: String,
    val token: String?, val fingerprint: String, val range: String,
) {
    /** Never prints the token, whoever writes a pairing into a message by mistake. */
    override fun toString() = "Pairing(ip=$ip, model=$model, known-to-tv=${token != null})"

    fun toJson(): String = listOf("ip" to ip, "duid" to duid, "mac" to mac, "model" to model,
        "token" to token, "fingerprint" to fingerprint, "range" to range)
        .joinToString(",", "{", "}") { (name, value) -> Json.quote(name) + ":" + (value?.let(Json::quote) ?: "null") }

    companion object {
        /** The saved pairing, or null when [text] is damaged. */
        fun fromJson(text: String): Pairing? {
            val map = Json.objectOrNull(text) ?: return null
            fun field(name: String) = map[name] as? String
            val ip = field("ip")?.takeIf { Ip.parse(it) != null } ?: return null
            val print = field("fingerprint")?.takeIf { Regex("[0-9a-f]{64}").matches(it) } ?: return null
            val duid = field("duid")?.takeIf { it.isNotEmpty() } ?: return null
            return Pairing(ip, duid, field("mac") ?: "", field("model") ?: "", field("token"), print, field("range") ?: "")
        }
    }
}

/** The last power change, kept so that a restart of the app cannot make a second press undo the first. */
data class SavedChange(
    val boot: Int, val startedAt: Long, val turningOn: Boolean,
    val keySent: Boolean, val answered: Boolean, val onSeenAt: Long?, val ended: Boolean,
) {
    fun toJson(): String = "{\"boot\":$boot,\"startedAt\":$startedAt,\"turningOn\":$turningOn,\"keySent\":$keySent," +
        "\"answered\":$answered,\"onSeenAt\":$onSeenAt,\"ended\":$ended}"

    companion object {
        fun fromJson(text: String): SavedChange? {
            val map = Json.objectOrNull(text) ?: return null
            fun flag(name: String) = map[name] as? Boolean
            return SavedChange(
                (map["boot"] as? Double)?.toInt() ?: return null, (map["startedAt"] as? Double)?.toLong() ?: return null,
                flag("turningOn") ?: return null, flag("keySent") ?: return null, flag("answered") ?: return null,
                (map["onSeenAt"] as? Double)?.toLong(), flag("ended") ?: return null)
        }
    }
}

/** The app's private storage. Saving must replace the old text as a whole or not at all. */
interface Store {
    var pairing: Pairing?
    var change: SavedChange?
    /** What the TV takes as OK. */
    var okWay: OkWay
    /** A number that changes each time the device is started. */
    val boot: Int
}
