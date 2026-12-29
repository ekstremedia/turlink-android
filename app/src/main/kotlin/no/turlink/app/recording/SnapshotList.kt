package no.turlink.app.recording

/**
 * An immutable list of the first [size] elements of an append-only backing list, so that adding to the newest snapshot costs one
 * `add` (amortised O(1)) and an older snapshot, which anyone may still hold, never changes: the elements below its [size] are never
 * written again. The recorder's line and heights are lists of these, one per segment, and the state flow gives every screen a
 * value without copying twenty thousand fixes at each new one (a copy for each fix is O(n²) over a walk, and again when a walk is
 * found after a kill).
 *
 * Adding to a snapshot that is not the newest (two branches from one list) copies, so it stays correct, only slower.
 */
class SnapshotList<T> private constructor(
    private val backing: ArrayList<T>,
    override val size: Int,
) : AbstractList<T>(),
    RandomAccess {
    // The lock is the backing list's: the recorder appends while the screens read, and `ArrayList` is not safe for that alone.
    override fun get(index: Int): T {
        if (index < 0 || index >= size) throw IndexOutOfBoundsException("index $index, size $size")
        return synchronized(backing) { backing[index] }
    }

    /** This list and [value] after it. */
    fun appended(value: T): SnapshotList<T> =
        synchronized(backing) {
            if (size == backing.size) {
                backing.add(value)
                SnapshotList(backing, size + 1)
            } else {
                val copy = ArrayList<T>(size + 1)
                copy.addAll(backing.subList(0, size))
                copy.add(value)
                SnapshotList(copy, size + 1)
            }
        }

    companion object {
        /** A list of one element. */
        fun <T> of(value: T): SnapshotList<T> = SnapshotList(ArrayList<T>(INITIAL_CAPACITY).also { it.add(value) }, 1)

        private const val INITIAL_CAPACITY = 16
    }
}
