package no.turlink.app.social

/** The most characters of another person's name that are shown. */
internal const val MAX_NAME = 80

/**
 * Another person's name as it may be shown (a friend's live walk, D70; recent activity, D73): no control or formatting characters (a
 * direction override would turn the words beside it around), and no longer than [MAX_NAME] characters.
 */
internal fun shownName(name: String): String {
    val kept = StringBuilder()
    var i = 0
    var count = 0
    while (i < name.length && count < MAX_NAME) {
        val code = name.codePointAt(i)
        i += Character.charCount(code)
        val type = Character.getType(code).toByte()
        if (Character.isISOControl(code) ||
            type == Character.FORMAT ||
            type == Character.LINE_SEPARATOR ||
            type == Character.PARAGRAPH_SEPARATOR
        ) {
            continue
        }
        kept.appendCodePoint(code)
        count++
    }
    return kept.toString().trim()
}
