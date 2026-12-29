package no.turlink.app

import android.app.Application

/**
 * Process entry point for the TurLink Android application.
 *
 * Intentionally performs zero network calls, zero third-party SDK initialisation, and leaves
 * MapLibre Native to initialise lazily when a map screen enters composition so cold start stays fast.
 */
class TurLinkApplication : Application()
