package no.turlink.app.i18n

import android.app.Application
import android.app.Notification
import android.content.res.Configuration
import android.os.LocaleList
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.R
import no.turlink.app.follow.FollowNoteKind
import no.turlink.app.follow.FollowNotifications
import no.turlink.app.follow.FollowText
import no.turlink.app.recording.service.NotificationKind
import no.turlink.app.recording.service.RecordingNotifications
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The app's language on a phone (R25): the phone's until one is chosen, and a choice that lasts and reaches the
 * notifications. Android 9 stands for every version before 13, where AppCompat and not the system keeps the choice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AppLanguageTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val record = File(app.filesDir, "androidx.appcompat.app.AppCompatDelegate.application_locales_record_file")

    @After
    fun forgetTheChoice() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
        record.delete()
    }

    private fun titles(): List<String> =
        listOf(
            RecordingNotifications.build(app, RecordingNotifications.plan(NotificationKind.RECORDING, time = "00:10", distance = "1 km")),
            FollowNotifications.build(app, FollowNotifications.plan(FollowNoteKind.ONGOING, FollowText.Said(R.string.map_follow_on_route))),
        ).map { it.extras.getString(Notification.EXTRA_TITLE).orEmpty() }

    @Test
    @Config(qualifiers = "en-rGB")
    fun `an English phone gets English from the first start`() {
        assertEquals(AppLocale.EN, AppLocale.of(app))
        assertEquals("Record a trip", app.getString(R.string.map_record_start))
    }

    @Test
    @Config(qualifiers = "nn-rNO")
    fun `a Nynorsk phone gets Nynorsk`() = assertEquals(AppLocale.NN, AppLocale.of(app))

    @Test
    @Config(qualifiers = "de-rDE")
    fun `a German phone gets Bokmal, the words and the numbers`() {
        assertEquals(AppLocale.NB, AppLocale.of(app))
        assertEquals("Ta opp tur", app.getString(R.string.map_record_start))
    }

    /** The libraries have their words in French: with those in the app, Android stopped at the first language and fell back to Bokmål. */
    @Test
    fun `a phone in French and then English gets English, as D46 has it`() {
        val phone = Configuration(app.resources.configuration).apply { setLocales(LocaleList.forLanguageTags("fr-FR,en-GB")) }
        val there = app.createConfigurationContext(phone)
        assertEquals(AppLocale.EN, AppLocale.of(phone))
        assertEquals("Record a trip", there.getString(R.string.map_record_start))
    }

    /** The record is what the next start reads. It is written when a screen of the app opens, if the manifest asks for it. */
    @Test
    @Config(qualifiers = "en-rGB")
    fun `a language chosen on Android 12 or older is kept, and the notifications speak it`() {
        val english = titles()

        AppLocale.apply(AppLocale.ES)
        Robolectric.buildActivity(AppCompatActivity::class.java).get()

        assertTrue("the choice was not kept", record.exists() && record.readText().contains("es"))
        assertEquals(AppLocale.ES, AppLocale.of(app))
        val spanish = titles()
        english.zip(spanish).forEach { (before, now) -> assertTrue("$before / $now", now.isNotEmpty() && now != before) }
    }
}
