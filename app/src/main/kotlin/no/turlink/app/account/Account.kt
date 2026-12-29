package no.turlink.app.account

import java.time.Instant

/**
 * The user object shared by all account responses (see the server's `docs/passkeys.md`).
 */
data class AccountUser(
    val id: Long,
    val name: String,
    val username: String,
    val email: String,
) {
    /**
     * What the welcome calls the person (`map-note-welcome`, docs/decisions.md D41): the first word of the name, or the username when
     * the name is empty. The account has one `name` field and no first name; the e-mail is never a fallback.
     */
    fun firstName(): String =
        name
            .trim()
            .split(WHITESPACE)
            .firstOrNull { it.isNotEmpty() }
            ?: username

    private companion object {
        /** Unicode white space, so a no-break space between two names is a break too. */
        val WHITESPACE = Regex("[\\s\\u00A0]+")
    }
}

/** How long a link that a new share makes lives: some days, or for ever (`share_link_days`, decision 26). */
sealed interface LinkLifetime {
    /** The link never expires: the server leaves `share_link_days` out of its answer, and takes `null` for it. */
    data object Never : LinkLifetime

    /** The link dies after [days] days, 1 to 365. */
    data class Days(
        val days: Int,
    ) : LinkLifetime
}

/**
 * Sharing defaults, friend requests and optional body measurements: the account's settings of
 * decision 26 (`docs/app-api.md`, "The user, settings and badges"). They live on the server; the
 * device's own settings (decision 25) are not here and never go there.
 */
data class AccountSettings(
    /** How much of a trip's start and end a new share hides, in metres along the track: 0 to 2000. */
    val hideEndsMeters: Int,
    /** Whether a new share allows the GPX download. */
    val shareGpx: Boolean,
    val linkLifetime: LinkLifetime,
    /** False: nobody can ask this account to be friends. */
    val acceptFriendRequests: Boolean,
    /** Current weight used for estimated active calories, absent until the owner supplies it. */
    val weightKg: Double? = null,
    /** Optional height in centimetres. It has no effect on the estimate. */
    val heightCm: Int? = null,
)

/** Each setting on the profile saves independently. */
enum class SettingName { HideEnds, LinkDays, ShareGpx, FriendRequests, Weight, Height }

/** The settings that this patch changes. */
fun SettingsPatch.names(): Set<SettingName> =
    setOfNotNull(
        SettingName.HideEnds.takeIf { hideEndsMeters != null },
        SettingName.LinkDays.takeIf { linkLifetime != null },
        SettingName.ShareGpx.takeIf { shareGpx != null },
        SettingName.FriendRequests.takeIf { acceptFriendRequests != null },
        SettingName.Weight.takeIf { weightKg != null },
        SettingName.Height.takeIf { heightCm != null },
    )

/** This patch with the change of [name] alone. */
fun SettingsPatch.only(name: SettingName): SettingsPatch =
    SettingsPatch(
        hideEndsMeters = hideEndsMeters.takeIf { name == SettingName.HideEnds },
        linkLifetime = linkLifetime.takeIf { name == SettingName.LinkDays },
        shareGpx = shareGpx.takeIf { name == SettingName.ShareGpx },
        acceptFriendRequests = acceptFriendRequests.takeIf { name == SettingName.FriendRequests },
        weightKg = weightKg.takeIf { name == SettingName.Weight },
        heightCm = heightCm.takeIf { name == SettingName.Height },
    )

/** This patch without the change of [name]. */
fun SettingsPatch.without(name: SettingName): SettingsPatch =
    SettingsPatch(
        hideEndsMeters = hideEndsMeters.takeIf { name != SettingName.HideEnds },
        linkLifetime = linkLifetime.takeIf { name != SettingName.LinkDays },
        shareGpx = shareGpx.takeIf { name != SettingName.ShareGpx },
        acceptFriendRequests = acceptFriendRequests.takeIf { name != SettingName.FriendRequests },
        weightKg = weightKg.takeIf { name != SettingName.Weight },
        heightCm = heightCm.takeIf { name != SettingName.Height },
    )

/** This patch with the changes of [newer] over it. */
operator fun SettingsPatch.plus(newer: SettingsPatch): SettingsPatch =
    SettingsPatch(
        hideEndsMeters = newer.hideEndsMeters ?: hideEndsMeters,
        linkLifetime = newer.linkLifetime ?: linkLifetime,
        shareGpx = newer.shareGpx ?: shareGpx,
        acceptFriendRequests = newer.acceptFriendRequests ?: acceptFriendRequests,
        weightKg = newer.weightKg ?: weightKg,
        heightCm = newer.heightCm ?: heightCm,
    )

/** These settings as they are once [patch] is made. */
fun AccountSettings.with(patch: SettingsPatch): AccountSettings =
    copy(
        hideEndsMeters = patch.hideEndsMeters ?: hideEndsMeters,
        linkLifetime = patch.linkLifetime ?: linkLifetime,
        shareGpx = patch.shareGpx ?: shareGpx,
        acceptFriendRequests = patch.acceptFriendRequests ?: acceptFriendRequests,
        weightKg = if (patch.weightKg == null) weightKg else patch.weightKg.value,
        heightCm = if (patch.heightCm == null) heightCm else patch.heightCm.value,
    )

/** What `GET /api/me` answers that the app uses: the user and, from a server that has them, the settings. */
data class AccountProfile(
    val user: AccountUser,
    val settings: AccountSettings?,
)

/** A change to the profile: each field that is not null is sent, and only those (`PATCH /api/me`). */
data class ProfilePatch(
    val name: String? = null,
    val username: String? = null,
    val email: String? = null,
    val settings: SettingsPatch? = null,
)

/** An explicit measurement edit. A null [value] clears the field, an absent edit leaves it alone. */
data class Measurement<out T : Number>(
    val value: T?,
)

/** A change to the account's settings: each field that is not null is sent, and only those. */
data class SettingsPatch(
    val hideEndsMeters: Int? = null,
    val shareGpx: Boolean? = null,
    val linkLifetime: LinkLifetime? = null,
    val acceptFriendRequests: Boolean? = null,
    val weightKg: Measurement<Double>? = null,
    val heightCm: Measurement<Int>? = null,
)

/**
 * A login on this device: the bearer token and the user it belongs to.
 *
 * The user is kept beside the token so that the app can show who is signed in without the network
 * (a cold start in the mountains must not wait for `GET /api/me`).
 */
data class Session(
    val token: String,
    val user: AccountUser,
) {
    /** The token never reaches a log line, a crash report or a debugger's default view. */
    override fun toString(): String = "Session(token=<redacted>, user=${user.id})"
}

/** One passkey of the account, as listed by `GET /api/passkeys`. */
data class Passkey(
    val id: Long,
    val name: String,
    val createdAt: Instant?,
    val lastUsedAt: Instant?,
)

/**
 * One place the account is signed in, as listed by `GET /api/sign-ins`: an app or a browser (`docs/app-api.md`, "Where the account is
 * signed in"). [id] is the server's own text and means nothing here.
 */
data class SignIn(
    val id: String,
    /** A browser says the day it signed in as well as its last use. Any other kind, one this version does not know too, is a row like an app's. */
    val isBrowser: Boolean,
    /** What the app called itself, or the browser and its system; null when the server knows neither. */
    val name: String?,
    val createdAt: Instant?,
    val lastUsedAt: Instant?,
    /** The sign-in this very app uses: it is ended by logging out, not from the list. */
    val current: Boolean,
)

/**
 * A WebAuthn ceremony the server has opened: its single-use ID and the `publicKey` options, kept as
 * the JSON text Credential Manager takes unchanged.
 */
data class PasskeyCeremony(
    val id: String,
    val publicKeyJson: String,
)
