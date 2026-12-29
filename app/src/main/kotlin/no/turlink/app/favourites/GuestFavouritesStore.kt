package no.turlink.app.favourites

import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Where a guest's favourites are kept (`docs/map-screen.md` R51): on the phone, as one text ([FavouritesJson]), and nothing of it is
 * sent unless it is moved to an account at a sign-in. "Remove everything" takes it with the app's other preferences (R23).
 */
interface GuestFavouritesStore {
    fun read(): String?

    fun write(text: String)
}

/**
 * [GuestFavouritesStore] in a preferences file of its own, which is not backed up. The file is asked for at every use: after "Remove
 * everything" an instance that was held would still have the old list, and would write it back.
 */
class PreferencesGuestFavourites(
    private val preferences: () -> SharedPreferences,
) : GuestFavouritesStore {
    override fun read(): String? = preferences().getString(KEY, null)

    override fun write(text: String) = preferences().edit { putString(KEY, text) }

    companion object {
        const val PREFS_NAME = "turlink_favourites"
        private const val KEY = "guest"
    }
}

/** Held in memory only: a graph that was given no store, and tests. */
class MemoryGuestFavourites(
    private var text: String? = null,
) : GuestFavouritesStore {
    override fun read() = text

    override fun write(text: String) {
        this.text = text
    }
}
