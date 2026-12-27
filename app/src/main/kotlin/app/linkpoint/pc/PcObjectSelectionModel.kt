package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.scene.ObjectProperties
import app.linkpoint.core.scene.Vec3

/**
 * Shared desktop object-selection model synchronizing [View3DPanel] 3D picking,
 * [PcObjectsPanel] nearby objects browser, [BuildStudioPanel] scene tree selection,
 * and [MaterialEditorPanel] face binding.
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
    private val selectedIds = LinkedHashSet<Long>()
    private var face: Int? = null
    private var primaryObject: PcSelectedObject? = null
    private val listeners = ArrayList<(Snapshot) -> Unit>()
    private val objectListeners = ArrayList<(PcSelectedObject?) -> Unit>()

    val snapshot: Snapshot
        get() = synchronized(lock) { Snapshot(selectedIds.toList(), face) }

    val primaryLocalId: Long?
        get() = synchronized(lock) { selectedIds.firstOrNull() }

    val selectedLocalIds: List<Long>
        get() = synchronized(lock) { selectedIds.toList() }

    val selectedFace: Int?
        get() = synchronized(lock) { face }

    /** Rich metadata for the primary selected object, or null when nothing is selected. */
    val selected: PcSelectedObject?
        get() = synchronized(lock) { primaryObject }

    fun addListener(listener: (Snapshot) -> Unit) {
        synchronized(lock) { listeners.add(listener) }
    }

    fun removeListener(listener: (Snapshot) -> Unit) {
        synchronized(lock) { listeners.remove(listener) }
    }

    /**
     * Subscribe to rich primary [PcSelectedObject] updates (selection changes,
     * async property enrichment, or clears). Returns an unsubscribe callback.
     */
    fun addObjectListener(listener: (PcSelectedObject?) -> Unit): () -> Unit {
        synchronized(lock) { objectListeners.add(listener) }
        return { removeObjectListener(listener) }
    }

    fun removeObjectListener(listener: (PcSelectedObject?) -> Unit) {
        synchronized(lock) { objectListeners.remove(listener) }
    }

    /** Replace the selection with a rich [PcSelectedObject]. */
    fun select(selection: PcSelectedObject) {
        val snap: Snapshot
        synchronized(lock) {
            if (primaryObject == selection && selectedIds.size == 1 && selectedIds.first() == selection.localId) {
                return
            }
            val keepFace = selectedIds.size == 1 && selectedIds.first() == selection.localId
            selectedIds.clear()
            selectedIds.add(selection.localId)
            if (!keepFace) face = null
            primaryObject = selection
            snap = Snapshot(selectedIds.toList(), face)
        }
        notifyListeners(snap, selection)
    }

    /**
     * Attach freshly fetched [ObjectProperties] if the currently selected
     * object has matching [fullId]. Returns true when the selection updated.
     */
    fun updateProperties(fullId: Uuid, properties: ObjectProperties): Boolean {
        val updated: PcSelectedObject
        synchronized(lock) {
            val existing = primaryObject ?: return false
            if (existing.fullId != fullId) return false
            if (existing.properties == properties) return false
            updated = existing.copy(properties = properties)
            primaryObject = updated
        }
        notifyObjectListeners(updated)
        return true
    }

    /** Replace the selection with a single object [localId] and optional [faceIndex]. */
    fun selectSingle(localId: Long, faceIndex: Int? = null) {
        val snap: Snapshot
        val nextObj: PcSelectedObject
        synchronized(lock) {
            val normalizedFace = faceIndex?.takeIf { it >= 0 }
            if (selectedIds.size == 1 && selectedIds.first() == localId && face == normalizedFace) return
            selectedIds.clear()
            selectedIds.add(localId)
            face = normalizedFace
            val existing = primaryObject
            nextObj = if (existing != null && existing.localId == localId) {
                existing
            } else {
                PcSelectedObject(localId = localId, fullId = null, worldPosition = Vec3(0f, 0f, 0f), properties = null)
            }
            primaryObject = nextObj
            snap = Snapshot(selectedIds.toList(), face)
        }
        notifyListeners(snap, nextObj)
    }

    /** Toggle [localId] in the multi-selection set (e.g. Shift+click in 3D view or Objects tree). */
    fun toggleSelect(localId: Long) {
        val snap: Snapshot
        val nextObj: PcSelectedObject?
        synchronized(lock) {
            if (!selectedIds.remove(localId)) {
                selectedIds.add(localId)
            }
            if (selectedIds.size != 1) face = null
            val firstId = selectedIds.firstOrNull()
            nextObj = when {
                firstId == null -> null
                primaryObject?.localId == firstId -> primaryObject
                else -> PcSelectedObject(localId = firstId, fullId = null, worldPosition = Vec3(0f, 0f, 0f), properties = null)
            }
            primaryObject = nextObj
            snap = Snapshot(selectedIds.toList(), face)
        }
        notifyListeners(snap, nextObj)
    }

    /** Replace the selection with an explicit ordered list of [localIds]. */
    fun selectAll(localIds: Collection<Long>, faceIndex: Int? = null) {
        val snap: Snapshot
        val nextObj: PcSelectedObject?
        synchronized(lock) {
            selectedIds.clear()
            selectedIds.addAll(localIds)
            face = if (selectedIds.size == 1) faceIndex?.takeIf { it >= 0 } else null
            val firstId = selectedIds.firstOrNull()
            nextObj = when {
                firstId == null -> null
                primaryObject?.localId == firstId -> primaryObject
                else -> PcSelectedObject(localId = firstId, fullId = null, worldPosition = Vec3(0f, 0f, 0f), properties = null)
            }
            primaryObject = nextObj
            snap = Snapshot(selectedIds.toList(), face)
        }
        notifyListeners(snap, nextObj)
    }

    /** Update the active face index for the current selection (null = all faces). */
    fun setSelectedFace(faceIndex: Int?) {
        val normalized = faceIndex?.takeIf { it >= 0 }
        val snap = synchronized(lock) {
            if (face == normalized) return
            face = normalized
            Snapshot(selectedIds.toList(), face)
        }
        notifySnapshotListeners(snap)
    }

    /** Clear all selected objects and face selection. */
    fun clear() {
        val snap = synchronized(lock) {
            if (selectedIds.isEmpty() && face == null && primaryObject == null) return
            selectedIds.clear()
            face = null
            primaryObject = null
            Snapshot()
        }
        notifyListeners(snap, null)
    }

    private fun notifyListeners(snap: Snapshot, obj: PcSelectedObject?) {
        notifySnapshotListeners(snap)
        notifyObjectListeners(obj)
    }

    private fun notifySnapshotListeners(snap: Snapshot) {
        val copy = synchronized(lock) { listeners.toList() }
        for (l in copy) l(snap)
    }

    private fun notifyObjectListeners(obj: PcSelectedObject?) {
        val copy = synchronized(lock) { objectListeners.toList() }
        for (l in copy) l(obj)
    }
}
