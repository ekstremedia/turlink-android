package no.turlink.app.data.db

import no.turlink.app.recording.Original
import no.turlink.app.recording.OriginalsStore
import no.turlink.app.recording.Owner

/**
 * [OriginalsStore] on SQLite: every fix the GPS gave, hidden-zone ones included. Only the recorder and the person's own export are
 * given one; **the upload and the library are never** (map-screen R19, `PrivacyBoundaryTest`). The reads name the owner.
 */
class RoomOriginals(
    private val dao: OriginalsDao,
) : OriginalsStore {
    override suspend fun append(
        uuid: String,
        original: Original,
    ) = dao.append(original.toEntity(uuid))

    override suspend fun originals(
        owner: Owner,
        uuid: String,
    ): List<Original> = dao.originals(owner, uuid).map { it.toOriginal() }

    override suspend fun dropAfter(
        uuid: String,
        n: Int,
    ) = dao.deleteAfter(uuid, n)
}
