package no.turlink.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import no.turlink.app.recording.Cut
import no.turlink.app.recording.Fix
import no.turlink.app.recording.Original
import no.turlink.app.recording.QueueEntry
import no.turlink.app.recording.SeqRange
import no.turlink.app.recording.UploadFailure
import no.turlink.app.recording.Walk
import no.turlink.app.recording.Zone

/*
 * The tables of version 2 of the database (docs/decisions.md D16). Six of them, and one rule that shapes them all: **the upload
 * queue has no way to read the originals** (map-screen R19). They are two tables with no foreign key between them, each with its
 * own DAO, and the uploader is only ever handed the queue's:
 *
 *   trips          one row per walk: whose it is, how far the upload has got, the pause and the clock;
 *   fixes          the originals: every fix the GPS gave, hidden-zone ones too (the person's own line and export);
 *   upload_queue   the same fixes AFTER the hidden zones cut them, numbered by position: all the uploader reads;
 *   zones          the hidden zones, with the random shift they were made with. They exist nowhere else and are never sent;
 *   discards       trips the person threw away that the server has not yet been told of (they outlive "Remove everything");
 *   owner_meta     small answers the device keeps for an owner.
 *
 * `Fix` is embedded as it is, so the 22 columns of a point are one definition, and the column names are its property names.
 */

/** A walk on the device: [Walk] as a row. */
@Entity(tableName = "trips", indices = [Index("owner")])
data class WalkEntity(
    @PrimaryKey val uuid: String,
    val owner: String,
    val startedAtMs: Long,
    val endedAtMs: Long?,
    val running: Boolean,
    val utcOffsetS: Int,
    val lang: String,
    val name: String?,
    val nextN: Int,
    val lastFixMs: Long,
    val distanceM: Double,
    val runMs: Long,
    val clockFromMs: Long?,
    val pausedAtMs: Long?,
    val pauseReminded: Boolean,
    val typedName: String?,
    val lastStepCounter: Long?,
    val stepsTotal: Int,
    val stepsOutside: Int,
    val putSent: Boolean,
    val created: Boolean,
    val nextSeq: Int,
    val maybeSentTo: Int?,
    val endSent: Boolean,
    /** `from-to` pairs separated by commas, the contract's own spelling of `ranges`. */
    val pendingDeletes: String,
    val failed: String?,
    /** [Cut] as JSON; null for a walk that is whole. */
    val cut: String?,
    /** The live sharing of the walk as JSON (D72, [toJson]), its secret with it; null for a walk that has none. */
    val live: String?,
    /** The hidden zones changed after the walk started: it is never shared live again (D72). */
    @ColumnInfo(defaultValue = "0") val zonesChanged: Boolean,
    @ColumnInfo(defaultValue = "0") val uploadEpoch: Long,
    @ColumnInfo(defaultValue = "''") val hiddenRanges: String,
)

/**
 * The originals: every fix of a walk, in the order it was taken. Read only by the recorder and the person's own export, through
 * `OriginalsDao`, which asks for the owner. A walk's rows go with it (cascade) and follow it when its uuid changes.
 */
@Entity(
    tableName = "fixes",
    primaryKeys = ["tripUuid", "n"],
    foreignKeys = [
        ForeignKey(
            entity = WalkEntity::class,
            parentColumns = ["uuid"],
            childColumns = ["tripUuid"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
)
data class FixEntity(
    val tripUuid: String,
    val n: Int,
    val hidden: Boolean,
    val gap: Boolean,
    @Embedded val fix: Fix,
)

/**
 * The upload queue: the fixes after the zones cut them. `n` is the number of the original it came from, **a plain number and not
 * a key into `fixes`**: nothing joins the two, so a query over the queue cannot reach an original. Order by `n` is the order of
 * the `seq` numbers.
 */
@Entity(
    tableName = "upload_queue",
    primaryKeys = ["tripUuid", "n"],
    foreignKeys = [
        ForeignKey(
            entity = WalkEntity::class,
            parentColumns = ["uuid"],
            childColumns = ["tripUuid"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
)
data class QueueRow(
    val tripUuid: String,
    val n: Int,
    val newSegment: Boolean,
    @Embedded val fix: Fix,
)

/**
 * A hidden zone. The numbers are nullable only so that a damaged row can be read at all: a zone without a usable place, radius or
 * shift cuts everything, never nothing (R19, R20), and that is decided by [toZone], not by a crash.
 */
@Entity(tableName = "zones")
data class ZoneEntity(
    @PrimaryKey(autoGenerate = true) val id: Long,
    val lat: Double?,
    val lon: Double?,
    val radius: Double?,
    val name: String?,
    val shiftBearing: Double?,
    val shiftFraction: Double?,
)

/**
 * A trip the person discarded whose delete the server has not answered. Holds a trip's uuid and nothing else, so it has no foreign
 * key (the walk is gone) and is the one table "Remove everything" leaves.
 */
@Entity(tableName = "discards", primaryKeys = ["owner", "uuid"])
data class DiscardEntity(
    val owner: String,
    val uuid: String,
)

/** A small answer the device keeps for an owner (`adopt-declined`, the `server_time` of the last trip list). */
@Entity(tableName = "owner_meta", primaryKeys = ["owner", "name"])
data class MetaEntity(
    val owner: String,
    val name: String,
    val value: String,
)

// ----------------------------------------------------------------------------------------------------------------------
// Row <-> domain

internal fun Walk.toEntity() =
    WalkEntity(
        uuid,
        owner,
        startedAtMs,
        endedAtMs,
        running,
        utcOffsetS,
        lang,
        name,
        nextN,
        lastFixMs,
        distanceM,
        runMs,
        clockFromMs,
        pausedAtMs,
        pauseReminded,
        typedName,
        lastStepCounter,
        stepsTotal,
        stepsOutside,
        putSent,
        created,
        nextSeq,
        maybeSentTo,
        endSent,
        pendingDeletes.encodeRanges(),
        failed?.name,
        cut?.toJson(),
        live?.toJson(),
        zonesChanged,
        uploadEpoch,
        hiddenRanges.encodeRanges(),
    )

private fun List<SeqRange>.encodeRanges() = joinToString(",") { "${it.from}-${it.to}" }

private fun String.decodeRanges() =
    split(',').filter(String::isNotEmpty).map { SeqRange(it.substringBefore('-').toInt(), it.substringAfter('-').toInt()) }

internal fun WalkEntity.toWalk() =
    Walk(
        uuid,
        owner,
        startedAtMs,
        endedAtMs,
        running,
        utcOffsetS,
        lang,
        name,
        nextN,
        lastFixMs,
        distanceM,
        runMs,
        clockFromMs,
        pausedAtMs,
        pauseReminded,
        typedName,
        lastStepCounter,
        stepsTotal,
        stepsOutside,
        putSent,
        created,
        nextSeq,
        maybeSentTo,
        endSent,
        pendingDeletes.decodeRanges(),
        failed?.let { runCatching { UploadFailure.valueOf(it) }.getOrNull() },
        cut?.let(Cut::ofJson),
        live?.let(::liveStateOfJson),
        zonesChanged,
        uploadEpoch,
        hiddenRanges.decodeRanges(),
    )

internal fun Original.toEntity(tripUuid: String) = FixEntity(tripUuid, n, hidden, gap, fix)

internal fun FixEntity.toOriginal() = Original(n, fix, hidden, gap)

internal fun QueueEntry.toRow(tripUuid: String) = QueueRow(tripUuid, n, newSegment, fix)

internal fun QueueRow.toEntry() = QueueEntry(n, fix, newSegment)

internal fun Zone.toEntity() = ZoneEntity(id, lat, lon, radius, name, shiftBearing, shiftFraction)

/** A damaged number (null) is NaN: [no.turlink.app.recording.Zones] fails closed on it. */
internal fun ZoneEntity.toZone() =
    Zone(id, lat ?: Double.NaN, lon ?: Double.NaN, radius ?: Double.NaN, name, shiftBearing ?: Double.NaN, shiftFraction ?: Double.NaN)
