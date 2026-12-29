package no.turlink.app.account

import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/**
 * Encode and decode account payloads defined in the server's `docs/passkeys.md`.
 *
 * Every reader throws [JSONException] when a field the contract promises is missing, so the caller
 * can answer "not what the contract says" instead of showing half a user.
 */
internal object AccountJson {
    // The typed readers below are strict on purpose. Android's `getString` answers the text "null"
    // for a JSON null and text for a number, and its `getInt` and `getBoolean` read "7" and "true"
    // from text; the JVM's `org.json` differs in each. Checking the type here makes the device and
    // the unit tests agree, and keeps a user called "null" from ever being shown.

    private fun JSONObject.text(key: String): String = opt(key) as? String ?: throw JSONException("$key is not text")

    private fun JSONObject.whole(key: String): Long =
        when (val value = opt(key)) {
            is Int -> value.toLong()
            is Long -> value
            else -> throw JSONException("$key is not a whole number")
        }

    private fun JSONObject.small(key: String): Int =
        whole(key).let {
            if (it in
                Int.MIN_VALUE..Int.MAX_VALUE
            ) {
                it.toInt()
            } else {
                throw JSONException("$key is out of range")
            }
        }

    private fun JSONObject.flag(key: String): Boolean = opt(key) as? Boolean ?: throw JSONException("$key is not true or false")

    private fun JSONObject.record(key: String): JSONObject = opt(key) as? JSONObject ?: throw JSONException("$key is not an object")

    /** `{ "id": 42, "name": "…", "username": "…", "email": "…" }`. */
    fun user(json: JSONObject): AccountUser =
        AccountUser(
            id = json.whole("id"),
            name = json.text("name"),
            username = json.text("username"),
            email = json.text("email"),
        )

    /** `{ "token": "…", "user": { … } }`, the answer of both login routes. */
    fun session(json: JSONObject): Session {
        val token = json.text("token")
        if (token.isBlank()) throw JSONException("empty token")
        return Session(token = token, user = user(json.record("user")))
    }

    /**
     * `GET /api/me`: `{ "user": { … }, "settings": { … }, "badges": { … }, "server_time": "…" }`. The
     * badges and the time are for the map screen and are not read here.
     */
    fun profile(json: JSONObject): AccountProfile =
        AccountProfile(
            user = user(json.record("user")),
            // An older server answers only the user.
            settings = json.optJSONObject("settings")?.let(::settings),
        )

    /**
     * The account's settings. `share_link_days` is **absent** when a link never expires
     * (`docs/app-api.md`, "Conventions this file adds").
     */
    fun settings(json: JSONObject): AccountSettings =
        AccountSettings(
            hideEndsMeters = json.small("share_hide_ends_m"),
            shareGpx = json.flag("share_gpx"),
            linkLifetime = if (json.isNull("share_link_days")) LinkLifetime.Never else LinkLifetime.Days(json.small("share_link_days")),
            acceptFriendRequests = json.flag("accept_friend_requests"),
            weightKg =
                if (json.isNull("weight_kg")) {
                    null
                } else {
                    val kg = (json.opt("weight_kg") as? Number)?.toDouble() ?: throw JSONException("weight_kg is not a number")
                    if (kg !in 10.0..500.0 || kg * 10 % 1 != 0.0) throw JSONException("Invalid weight_kg")
                    kg
                },
            heightCm =
                if (json.isNull("height_cm")) {
                    null
                } else {
                    json.small("height_cm").also { if (it !in 50..280) throw JSONException("Invalid height_cm") }
                },
        )

    /** The body of `PATCH /api/me`: only the keys that are set (a key left out means "no change"). */
    fun patch(patch: ProfilePatch): JSONObject =
        JSONObject().apply {
            patch.name?.let { put("name", it) }
            patch.username?.let { put("username", it) }
            patch.email?.let { put("email", it) }
            patch.settings?.let { put("settings", settingsPatch(it)) }
        }

    private fun settingsPatch(patch: SettingsPatch): JSONObject =
        JSONObject().apply {
            patch.hideEndsMeters?.let { put("share_hide_ends_m", it) }
            patch.shareGpx?.let { put("share_gpx", it) }
            patch.linkLifetime?.let {
                // A null lifetime means the link never expires.
                put(
                    "share_link_days",
                    when (it) {
                        LinkLifetime.Never -> JSONObject.NULL
                        is LinkLifetime.Days -> it.days
                    },
                )
            }
            patch.acceptFriendRequests?.let { put("accept_friend_requests", it) }
            patch.weightKg?.let { put("weight_kg", it.value ?: JSONObject.NULL) }
            patch.heightCm?.let { put("height_cm", it.value ?: JSONObject.NULL) }
        }

    /** A [Session] as the text the encrypted store keeps; [session] reads it back. */
    fun encode(session: Session): String =
        JSONObject()
            .put("token", session.token)
            .put(
                "user",
                JSONObject()
                    .put("id", session.user.id)
                    .put("name", session.user.name)
                    .put("username", session.user.username)
                    .put("email", session.user.email),
            ).toString()

    /** `{ "id": 7, "name": "…", "created_at": "…", "last_used_at": null }`. */
    fun passkey(json: JSONObject): Passkey =
        Passkey(
            id = json.whole("id"),
            name = json.text("name"),
            createdAt = instant(json, "created_at"),
            lastUsedAt = instant(json, "last_used_at"),
        )

    /**
     * `{ "id": "app-12", "kind": "app", "name": "Pixel 9", "created_at": "…", "last_used_at": "…", "current": true }`; the name and the
     * last use are absent when the server has none.
     */
    fun signIn(json: JSONObject): SignIn =
        SignIn(
            id = json.text("id"),
            isBrowser = json.text("kind") == "browser",
            name = (json.opt("name") as? String)?.trim()?.takeIf { it.isNotEmpty() },
            createdAt = instant(json, "created_at"),
            lastUsedAt = instant(json, "last_used_at"),
            current = json.flag("current"),
        )

    /** `{ "ceremony": "…", "publicKey": { … } }`: the options stay JSON text for Credential Manager. */
    fun ceremony(json: JSONObject): PasskeyCeremony =
        PasskeyCeremony(
            id = json.text("ceremony"),
            publicKeyJson = json.record("publicKey").toString(),
        )

    /**
     * An RFC 3339 time, or null when the field is null, absent or unreadable: a date the app cannot
     * read costs one line of a list its date, not the whole list.
     */
    private fun instant(
        json: JSONObject,
        key: String,
    ): Instant? {
        val text = json.opt(key) as? String ?: return null
        return try {
            // OffsetDateTime reads both "…Z" and "…+00:00"; Instant.parse on Android 9 reads only "Z".
            OffsetDateTime.parse(text).toInstant()
        } catch (_: DateTimeParseException) {
            null
        }
    }
}
