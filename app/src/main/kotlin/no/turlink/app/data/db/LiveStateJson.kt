package no.turlink.app.data.db

import no.turlink.app.recording.LiveEnd
import no.turlink.app.recording.LiveLinkAccess
import no.turlink.app.recording.LiveShare
import no.turlink.app.recording.LiveState
import org.json.JSONArray
import org.json.JSONObject

/*
 * A walk's live sharing (D72) as the one column of its row. The column holds the walk's secret: the database is never backed up
 * (`allowBackup="false"` and the data extraction rules), and nothing prints a row.
 */

internal fun LiveState.toJson(): String =
    JSONObject()
        .put("secret", secret)
        .put("generation", generation)
        .put("revision", revision)
        .put("stop", stop)
        .put("ended", ended?.name)
        .put("renameUnsure", renameUnsure)
        .put(
            "share",
            share?.toJson(),
        ).toString()

private fun LiveShare.toJson(): JSONObject =
    JSONObject()
        .put("epoch", epoch)
        .put("friends", JSONArray(friends))
        .put("until", untilMs)
        .put("pending", pending)
        .put("link", link?.name)
        .put("mask", mask)
        .put("route", route)
        .put("waits", waits)
        .put("replaces", replaces?.toJson())

private fun shareOf(json: JSONObject): LiveShare {
    val friends = json.getJSONArray("friends")
    val share =
        LiveShare(
            epoch = json.getLong("epoch"),
            friends = (0 until friends.length()).map { friends.getInt(it) },
            untilMs = json.getLong("until"),
            pending = json.getBoolean("pending"),
            link = if (json.has("link")) LiveLinkAccess.valueOf(json.getString("link")) else null,
            route = json.optBoolean("route"),
            waits = json.optBoolean("waits"),
            replaces = json.optJSONObject("replaces")?.let(::shareOf),
        )
    return if (json.has("mask")) share.copy(mask = json.getInt("mask")) else share
}

/**
 * Null for what cannot be read: the walk then has no secret and no sharing here, so nothing more of it is shared, and a sharing that
 * stood lapses on the server within its lease.
 */
internal fun liveStateOfJson(text: String): LiveState? =
    runCatching {
        val json = JSONObject(text)

        fun string(key: String) = json.opt(key) as? String
        LiveState(
            secret = string("secret"),
            generation = string("generation"),
            revision = string("revision"),
            share =
                json.optJSONObject("share")?.let(::shareOf),
            stop = json.getBoolean("stop"),
            ended = string("ended")?.let { name -> LiveEnd.entries.firstOrNull { it.name == name } },
            renameUnsure = json.optBoolean("renameUnsure"),
        )
    }.getOrNull()
