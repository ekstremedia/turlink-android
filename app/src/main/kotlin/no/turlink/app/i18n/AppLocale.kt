package no.turlink.app.i18n

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import no.turlink.app.R

/**
 * The four product languages supported across TurLink web and mobile.
 *
 * Until the person chooses one, in the app or in Android's per-app language settings, the app speaks the phone's language when it is
 * one of the four and Bokmål ([NB]) when it is not (map-screen R25, D46). A choice is kept across runs: by the system from Android 13,
 * by AppCompat before (`AppLocalesMetadataHolderService` in the manifest).
 */
enum class AppLocale(
    val tag: String,
    @StringRes val labelRes: Int,
) {
    NB("nb", R.string.lang_nb),
    NN("nn", R.string.lang_nn),
    EN("en", R.string.lang_en),
    ES("es", R.string.lang_es),
    ;

    companion object {
        /** The app's language for a BCP-47 tag (`"nb-NO"`, `"no"`, `"nn"`, `"en-US"`), or null when it speaks no such one. */
        private fun spoken(tag: String): AppLocale? =
            when (
                tag
                    .trim()
                    .lowercase()
                    .substringBefore('-')
                    .substringBefore('_')
            ) {
                "nb", "no" -> NB
                "nn" -> NN
                "en" -> EN
                "es" -> ES
                else -> null
            }

        /**
         * The first of [tags], the person's languages in their own order, that the app speaks, else [NB]. It is how Android picks the
         * strings (`values/` is Bokmål), so that the numbers and the marked choice are in the language of the words around them.
         */
        fun firstSpoken(tags: List<String>): AppLocale = tags.firstNotNullOfOrNull(::spoken) ?: NB

        /** The language of the words on a screen with this [configuration]: the choice when there is one, it comes first in the list. */
        fun of(configuration: Configuration): AppLocale =
            firstSpoken(List(configuration.locales.size()) { configuration.locales[it].toLanguageTag() })

        /** The language outside a screen: a service, a notification, a name made for a trip. */
        fun of(context: Context): AppLocale = of(words(context).resources.configuration)

        /**
         * [context] with its texts in the app's language. A screen has it already; before Android 13 a service has the phone's, so
         * what reads a text there reads it through this.
         */
        fun words(context: Context): Context = ContextCompat.getContextForLanguage(context)

        /** Persists and applies [locale] immediately through Android's per-app language API. */
        fun apply(locale: AppLocale) {
            AppCompatDelegate.setApplicationLocales(
                LocaleListCompat.forLanguageTags(locale.tag),
            )
        }
    }
}
