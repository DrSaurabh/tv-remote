package app.tvremote.tv

/**
 * Everything the message line can say. Two lines at most; the line break is part of the text.
 * Each fits the space at the drawn size, which a test measures in the app's font.
 */
enum class Message(val text: String) {
    OPENING_NETFLIX("Opening Netflix"),
    OPENING_YOUTUBE("Opening YouTube"),
    OPENING_JIOHOTSTAR("Opening\nJioHotstar"),
    OPENING_SONYLIV("Opening SonyLIV"),
    OPENING_PRIME("Opening Prime\nVideo"),
    OPENING_TVPLUS("Opening Samsung\nTV Plus"),
    OPENING_ZEE5("Opening ZEE5"),
    DID_NOT_OPEN("That did not open.\nPlease try again"),
    VOLUME_UP("Volume up"),
    VOLUME_DOWN("Volume down"),
    SOUND_OFF("Sound is off"),
    SOUND_ON("Sound is on"),
    PAUSING("Pausing"),
    PLAYING("Playing"),
    GOING_BACK("Going back"),
    TO_START("Back to the start"),
    TURNING_ON("Turning the TV on.\nPlease wait"),
    TURNING_OFF("Turning the TV off"),
    PLEASE_WAIT("Please wait"),
    TV_IS_ON("The TV is on"),
    TV_IS_OFF("TV is off. Press\nTV on / off"),
    DID_NOT_TURN_ON("TV did not turn on.\nIs it plugged in?"),
    NO_WIFI("Turn on the Wi-Fi\non this device"),
    OTHER_WIFI("Is this the\nhome Wi-Fi?"),
    NO_ANSWER("TV did not answer.\nPlease try again"),
    CHOOSE_ALLOW("Now choose Allow\non the TV"),
    SETUP_NEEDED("Setup is needed.\nPlease ask for help"),
    KEEP_HOLDING("Keep holding\nfor Setup"),
}

/** The streaming apps. [ids] are tried in turn. */
enum class TvApp(val message: Message, vararg val ids: String) {
    NETFLIX(Message.OPENING_NETFLIX, "3201907018807"),
    YOUTUBE(Message.OPENING_YOUTUBE, "111299001912"),
    JIOHOTSTAR(Message.OPENING_JIOHOTSTAR, "fiZNCxMH9Y.Hotstar"),
    SONYLIV(Message.OPENING_SONYLIV, "EUKHUxrGQA.SonyLIV", "3201709014748"),
    PRIME(Message.OPENING_PRIME, "3201910019365"),
    TVPLUS(Message.OPENING_TVPLUS, "3202405035480"),
    ZEE5(Message.OPENING_ZEE5, "3201810017104"),
}

/** The buttons that send one key. Quick ones may follow each other faster than 300 ms. */
enum class Key(val code: String, val message: Message?, val quick: Boolean = false) {
    VOLUME_UP("KEY_VOLUP", Message.VOLUME_UP, true),
    VOLUME_DOWN("KEY_VOLDOWN", Message.VOLUME_DOWN, true),
    MUTE("KEY_MUTE", null),
    UP("KEY_UP", null, true),
    DOWN("KEY_DOWN", null, true),
    LEFT("KEY_LEFT", null, true),
    RIGHT("KEY_RIGHT", null, true),
    OK("KEY_ENTER", null),
    BACK("KEY_RETURN", Message.GOING_BACK),
    PAUSE("KEY_PAUSE", Message.PAUSING),
    PLAY("KEY_PLAY", Message.PLAYING),
    START("KEY_HOME", Message.TO_START),
}
