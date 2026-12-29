package no.turlink.app.i18n

import org.junit.Assert.assertEquals
import org.junit.Test

class AppLocaleTest {
    @Test
    fun `falls back to Bokmal when tag is missing or unsupported`() {
        assertEquals(AppLocale.NB, AppLocale.firstSpoken(emptyList()))
        assertEquals(AppLocale.NB, AppLocale.firstSpoken(listOf("")))
        assertEquals(AppLocale.NB, AppLocale.firstSpoken(listOf("   ")))
        assertEquals(AppLocale.NB, AppLocale.firstSpoken(listOf("de-DE")))
        assertEquals(AppLocale.NB, AppLocale.firstSpoken(listOf("fr")))
    }

    @Test
    fun `maps Norwegian macro and Bokmal tags to NB`() {
        assertEquals(AppLocale.NB, AppLocale.firstSpoken(listOf("nb")))
        assertEquals(AppLocale.NB, AppLocale.firstSpoken(listOf("nb-NO")))
        assertEquals(AppLocale.NB, AppLocale.firstSpoken(listOf("no")))
        assertEquals(AppLocale.NB, AppLocale.firstSpoken(listOf("no_NO")))
    }

    @Test
    fun `maps Nynorsk English and Spanish tags cleanly`() {
        assertEquals(AppLocale.NN, AppLocale.firstSpoken(listOf("nn")))
        assertEquals(AppLocale.NN, AppLocale.firstSpoken(listOf("nn-NO")))
        assertEquals(AppLocale.EN, AppLocale.firstSpoken(listOf("en")))
        assertEquals(AppLocale.EN, AppLocale.firstSpoken(listOf("en-GB")))
        assertEquals(AppLocale.ES, AppLocale.firstSpoken(listOf("es")))
        assertEquals(AppLocale.ES, AppLocale.firstSpoken(listOf("es-ES")))
    }

    @Test
    fun `the first of the person's languages that the app speaks is used, whatever stands before it`() {
        assertEquals(AppLocale.EN, AppLocale.firstSpoken(listOf("de-DE", "en-GB", "nb-NO")))
        assertEquals(AppLocale.NN, AppLocale.firstSpoken(listOf("se-NO", "nn-NO", "en-US")))
        assertEquals(AppLocale.NB, AppLocale.firstSpoken(listOf("de-DE", "fr-FR")))
    }
}
