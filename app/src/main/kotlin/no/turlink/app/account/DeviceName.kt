package no.turlink.app.account

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.util.Locale

/**
 * What this phone is called in the account's list of signed-in devices and on the passkeys made on it.
 *
 * It is the name the phone goes by in Android's own settings, which its owner knows ("Galaxy S24", or what they called it). The model
 * alone does not do: a Samsung's is a code ("SM-S921B"). Only the account's owner is shown it.
 */
object DeviceName {
    /** This phone's name. */
    fun of(context: Context): String =
        choose(
            // A provider that refuses or is not there costs the name, never the login.
            named = runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull(),
            maker = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
        )

    /** The name the phone was given, else its maker and model without saying the maker twice ("Google Pixel 9"). */
    internal fun choose(
        named: String?,
        maker: String,
        model: String,
    ): String {
        named?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val brand = maker.trim().replaceFirstChar { it.titlecase(Locale.ROOT) }
        return if (model.trim().startsWith(brand, ignoreCase = true)) model.trim() else "$brand ${model.trim()}".trim()
    }
}
