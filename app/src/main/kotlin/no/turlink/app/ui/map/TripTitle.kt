package no.turlink.app.ui.map

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import no.turlink.app.R
import no.turlink.app.recording.TripNames
import no.turlink.app.recording.Walk

/** A trip's name as the lists show it (R16): the person's, else the server's, else the day, in the language of the app. */
@Composable
internal fun tripTitle(walk: Walk): String =
    title(walk, stringResource(R.string.trip_name_months), stringResource(R.string.trip_name_day_month))

/** The same outside of what is drawn (a note); [words] is a context that speaks the app's language. */
internal fun tripTitle(
    walk: Walk,
    words: Context,
): String = title(walk, words.getString(R.string.trip_name_months), words.getString(R.string.trip_name_day_month))

private fun title(
    walk: Walk,
    months: String,
    pattern: String,
): String =
    TripNames.of(walk) {
        TripNames.day(walk.startedAtMs, walk.utcOffsetS, months) { day, month -> String.format(pattern, day, month) }
    }
