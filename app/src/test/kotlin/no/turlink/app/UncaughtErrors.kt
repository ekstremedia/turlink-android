package no.turlink.app

import org.junit.Assert.assertEquals
import org.junit.rules.ExternalResource
import java.util.concurrent.CopyOnWriteArrayList

/** Fails the test for an error that nobody caught: on a phone it ends the app, while a test alone would go on and never know. */
class UncaughtErrors : ExternalResource() {
    private val seen = CopyOnWriteArrayList<Throwable>()
    private var before: Thread.UncaughtExceptionHandler? = null

    override fun before() {
        before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> seen += error }
    }

    /** Nothing has ended the app so far. */
    fun none() = assertEquals("the app would have closed", emptyList<Throwable>(), seen.toList())

    override fun after() {
        Thread.setDefaultUncaughtExceptionHandler(before)
        none()
    }
}
