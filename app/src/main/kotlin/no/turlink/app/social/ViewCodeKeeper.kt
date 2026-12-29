package no.turlink.app.social

/**
 * Keeps the flyover's view code (`POST trips/{uuid}/view`: ten minutes of life, thirty made a minute) for the one trip it was made for,
 * **in memory only**: turning the phone must not make a new code each time. The code is a secret with a short life, so it never goes into
 * saved state, a log or a file; the keeper lives in the view model and is [clear]ed with the screens. A code is handed out for a little
 * less than its life ([KEEP_MS]), so the page never begins with one about to run out; a failure to make one is not kept.
 */
class ViewCodeKeeper(
    private val now: () -> Long,
    private val mint: suspend (String) -> String?,
) {
    private var uuid: String? = null
    private var code: String? = null
    private var madeAt = 0L

    /** The code for [uuid]: the kept one while it is young, else a new one. [fresh] (Retry) always asks for a new one. */
    suspend fun get(
        uuid: String,
        fresh: Boolean = false,
    ): String? {
        val kept = code
        if (!fresh && kept != null && this.uuid == uuid && now() - madeAt < KEEP_MS) return kept
        clear()
        val made = mint(uuid) ?: return null
        this.uuid = uuid
        code = made
        madeAt = now()
        return made
    }

    /** Forgets the code (the screen was left, or the account went). */
    fun clear() {
        uuid = null
        code = null
    }

    companion object {
        /** A code lives ten minutes; one older than nine is not handed out again. */
        const val KEEP_MS = 9 * 60_000L
    }
}
