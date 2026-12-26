package app.linkpoint.pc

/**
 * Shared desktop object-selection model synchronizing [View3DPanel] 3D picking,
 * [BuildStudioPanel] scene tree selection, and [MaterialEditorPanel] face binding.
 *
 * Pure Kotlin (no Swing dependency) so `SelfTest.kt` verifies selection transitions
 * headlessly in CI.
 */
class PcObjectSelectionModel {

    /** Snapshot of the current selection state. */
    data class Snapshot(
        val selectedLocalIds: List<Long> = emptyList(),
        val selectedFace: Int? = null,
    ) {
        val primaryLocalId: Long? get() = selectedLocalIds.firstOrNull()
        val isEmpty: Boolean get() = selectedLocalIds.isEmpty()
        val count: Int get() = selectedLocalIds.size
        val canLink: Boolean get() = selectedLocalIds.size >= 2
    }

    private val lock = Any()
    private val selected = LinkedHashSet<Long>()
    private var face: Int? = null
    private val listeners = ArrayList<(Snapshot) -> Unit>()

    val snapshot: Snapshot
        get() = synchronized(lock) { Snapshot(selected.toList(), face) }

    val primaryLocalId: Long?
        get() = synchronized(lock) { selected.firstOrNull() }

    val selectedLocalIds: List<Long>
        get() = synchronized(lock) { selected.toList() }

    val selectedFace: Int?
        get() = synchronized(lock) { face }

    fun addListener(listener: (Snapshot) -> Unit) {
        synchronized(lock) { listeners.add(listener) }
    }

    fun removeListener(listener: (Snapshot) -> Unit) {
        synchronized(lock) { listeners.remove(listener) }
    }

    /** Replace the selection with a single object [localId] and optional [faceIndex]. */
    fun selectSingle(localId: Long, faceIndex: Int? = null) {
        val next = synchronized(lock) {
            if (selected.size == 1 && selected.first() == localId && face == faceIndex) return
            selected.clear()
            selected.add(localId)
            face = faceIndex?.takeIf { it >= 0 }
            Snapshot(selected.toList(), face)
        }
        notifyListeners(next)
    }

    /** Toggle [localId] in the multi-selection set (e.g. Shift+click in 3D view or Objects tree). */
    fun toggleSelect(localId: Long) {
        val next = synchronized(lock) {
            if (!selected.remove(localId)) {
                selected.add(localId)
            }
            if (selected.size != 1) face = null
            Snapshot(selected.toList(), face)
        }
        notifyListeners(next)
    }

    /** Replace the selection with an explicit ordered list of [localIds]. */
    fun selectAll(localIds: Collection<Long>, faceIndex: Int? = null) {
        val next = synchronized(lock) {
            selected.clear()
            selected.addAll(localIds)
            face = if (selected.size == 1) faceIndex?.takeIf { it >= 0 } else null
            Snapshot(selected.toList(), face)
        }
        notifyListeners(next)
    }

    /** Update the active face index for the current selection (null = all faces). */
    fun setSelectedFace(faceIndex: Int?) {
        val normalized = faceIndex?.takeIf { it >= 0 }
        val next = synchronized(lock) {
            if (face == normalized) return
            face = normalized
            Snapshot(selected.toList(), face)
        }
        notifyListeners(next)
    }

    /** Clear all selected objects and face selection. */
    fun clear() {
        val next = synchronized(lock) {
            if (selected.isEmpty() && face == null) return
            selected.clear()
            face = null
            Snapshot()
        }
        notifyListeners(next)
    }

    private fun notifyListeners(snap: Snapshot) {
        val copy = synchronized(lock) { listeners.toList() }
        for (l in copy) l(snap)
    }
}
