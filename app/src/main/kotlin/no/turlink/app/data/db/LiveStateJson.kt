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
            share?.let {
                JSONObject()
                    .put("epoch", it.epoch)
                    .put("friends", JSONArray(it.friends))
                    .put("until", it.untilMs)
                    .put("pending", it.pending)
                    .put("link", it.link?.name)
            },
        ).toString()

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
                json.optJSONObject("share")?.let { share ->
                    val friends = share.getJSONArray("friends")
                    LiveShare(
                        epoch = share.getLong("epoch"),
                        friends = (0 until friends.length()).map { friends.getInt(it) },
                        untilMs = share.getLong("until"),
                        pending = share.getBoolean("pending"),
                        link = if (share.has("link")) LiveLinkAccess.valueOf(share.getString("link")) else null,
                    )
                },
            stop = json.getBoolean("stop"),
            ended = string("ended")?.let { name -> LiveEnd.entries.firstOrNull { it.name == name } },
            renameUnsure = json.optBoolean("renameUnsure"),
        )
    }.getOrNull()
