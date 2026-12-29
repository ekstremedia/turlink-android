package no.turlink.app.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.autofill.FillableData
import androidx.compose.ui.autofill.createFromText
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.fillableData
import androidx.compose.ui.semantics.onFillData
import androidx.compose.ui.semantics.semantics

/** Only the two sign-in fields opt in. All other editors keep their IME and accessibility actions. */
internal fun Modifier.fieldAutofill(loginHint: ContentType? = null): Modifier =
    semantics {
        if (loginHint != null) {
            contentType = loginHint
        } else {
            removeKeyboardHint()
            contentDataType = ContentDataType.None
            // Compose can dispatch a fill directly and writes a value to the view structure even for None.
            onFillData { false }
            fillableData = EmptyAutofillValue
        }
    }

// The app's minimum API is 28. Android supports text autofill values from API 26.
private val EmptyAutofillValue = checkNotNull(FillableData.createFromText(""))

/**
 * Compose 1.13.1 infers a hint from email and password keyboards and commits based on its presence.
 * There is no public single-key removal. Keep this access isolated and recheck `AutofillTest` on upgrades (D40).
 */
@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
private fun SemanticsPropertyReceiver.removeKeyboardHint() {
    (this as SemanticsConfiguration).props.remove(SemanticsProperties.ContentType)
}
