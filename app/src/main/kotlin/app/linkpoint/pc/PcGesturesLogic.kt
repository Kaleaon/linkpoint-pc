package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.scene.Gesture
import app.linkpoint.core.scene.GestureStep
import java.io.File
import java.util.Locale

/**
 * Pure headless logic for the desktop Gestures Manager and multi-step Gesture Editor.
 * Reuses [Gesture] and [GestureStep] from `linkpoint-base` directly without duplicating
 * the gesture parser or step model.
 */
object PcGestureCodec {
    const val GESTURE_ASSET_TYPE: Int = 21
    const val GESTURE_INV_TYPE: Int = 20

    /**
     * Serialize a [Gesture] into the canonical Second Life LLGesture v2 text format
     * so `Gesture.parse(serialize(gesture))` round-trips cleanly.
     */
    fun serialize(gesture: Gesture): ByteArray {
        val sb = StringBuilder()
        sb.append("2\n")
        sb.append(gesture.triggerKey).append('\n')
        sb.append(gesture.triggerKeyMask).append('\n')
        sb.append(sanitizeLine(gesture.trigger)).append('\n')
        sb.append(sanitizeLine(gesture.replaceWith)).append('\n')
        sb.append(gesture.steps.size).append('\n')
        for (step in gesture.steps) {
            when (step) {
                is GestureStep.Animation -> {
                    sb.append("0\n")
                    sb.append(sanitizeLine(step.name)).append('\n')
                    sb.append(step.id.toString()).append('\n')
                    sb.append(if (step.start) 0 else 1).append('\n')
                }
                is GestureStep.Sound -> {
                    sb.append("1\n")
                    sb.append(sanitizeLine(step.name)).append('\n')
                    sb.append(step.id.toString()).append('\n')
                    sb.append("0\n")
                }
                is GestureStep.Chat -> {
                    sb.append("2\n")
                    sb.append(sanitizeLine(step.text)).append('\n')
                    sb.append("0\n")
                }
                is GestureStep.Wait -> {
                    val flags = (if (step.forTime) 0x01 else 0) or (if (step.forAnimation) 0x02 else 0)
                    sb.append("3\n")
                    sb.append(String.format(Locale.US, "%.6f", step.seconds.coerceAtLeast(0f))).append('\n')
                    sb.append(flags).append('\n')
                }
            }
        }
        return sb.toString().encodeToByteArray()
    }

    private fun sanitizeLine(raw: String): String =
        raw.replace("\r", "").replace("\n", " ")
}

/** Validation result for a gesture draft edited in the multi-step Gesture Editor. */
data class PcGestureValidation(
    val valid: Boolean,
    val errors: List<String> = emptyList(),
)

object PcGestureValidator {
    fun validate(name: String, gesture: Gesture): PcGestureValidation {
        val errors = ArrayList<String>()
        if (name.trim().isEmpty()) {
            errors += "Gesture name cannot be empty."
        }
        if (gesture.steps.isEmpty()) {
            errors += "Add at least one step (Animation, Sound, Chat, or Wait)."
        }
        gesture.steps.forEachIndexed { idx, step ->
            val n = idx + 1
            when (step) {
                is GestureStep.Animation -> {
                    if (step.id == Uuid.ZERO) errors += "Step $n (Animation): asset UUID cannot be zero."
                }
                is GestureStep.Sound -> {
                    if (step.id == Uuid.ZERO) errors += "Step $n (Sound): asset UUID cannot be zero."
                }
                is GestureStep.Chat -> {
                    if (step.text.trim().isEmpty()) errors += "Step $n (Chat): message text cannot be empty."
                }
                is GestureStep.Wait -> {
                    if (!step.forTime && !step.forAnimation) {
                        errors += "Step $n (Wait): select Wait for Time and/or Wait for Animation."
                    }
                    if (step.forTime && (!step.seconds.isFinite() || step.seconds < 0f || step.seconds > 60f)) {
                        errors += "Step $n (Wait): wait duration must be between 0 and 60 seconds."
                    }
                }
            }
        }
        return PcGestureValidation(errors.isEmpty(), errors)
    }

    fun stepSummary(step: GestureStep): String = when (step) {
        is GestureStep.Animation -> "${if (step.start) "Start" else "Stop"} Anim: ${step.name.ifBlank { step.id.toString().take(8) }}"
        is GestureStep.Sound -> "Sound: ${step.name.ifBlank { step.id.toString().take(8) }}"
        is GestureStep.Chat -> "Chat: \"${step.text}\""
        is GestureStep.Wait -> buildString {
            append("Wait: ")
            val parts = mutableListOf<String>()
            if (step.forTime) parts += String.format(Locale.US, "%.2fs", step.seconds)
            if (step.forAnimation) parts += "until animation ends"
            append(parts.joinToString(" + ").ifEmpty { "none" })
        }
    }
}

/** One gesture entry displayed in the Active or Inactive list. */
data class PcGestureItemEntry(
    val itemId: Uuid,
    val assetId: Uuid?,
    val name: String,
    val trigger: String = "",
    val active: Boolean = false,
)

/**
 * Pure list partitioner for Gestures Manager: separates active gestures from
 * inactive inventory gestures (`assetType == 21`) and finds the Gestures system folder.
 */
object PcGestureListLogic {
    /** Locate the Gestures system folder (`typeDefault == 21`) in [state]. */
    fun gesturesFolderId(state: InventoryState): Uuid? =
        state.folders.values.firstOrNull { it.typeDefault == PcGestureCodec.GESTURE_ASSET_TYPE }?.id

    /** All inventory items in [state] whose `assetType == 21`. */
    fun inventoryGestures(state: InventoryState): List<InventoryItem> =
        state.items.values.flatten()
            .filter { it.assetType == PcGestureCodec.GESTURE_ASSET_TYPE }
            .sortedBy { it.name.lowercase(Locale.US) }

    /** Partition [items] into `(activeList, inactiveList)` filtered by [query]. */
    fun partition(
        items: List<PcGestureItemEntry>,
        activeIds: Set<Uuid>,
        query: String = "",
    ): Pair<List<PcGestureItemEntry>, List<PcGestureItemEntry>> {
        val q = query.trim().lowercase(Locale.US)
        val filtered = items.filter { entry ->
            q.isEmpty() ||
                entry.name.lowercase(Locale.US).contains(q) ||
                entry.trigger.lowercase(Locale.US).contains(q)
        }
        val active = filtered.filter { it.itemId in activeIds || it.active }
            .map { it.copy(active = true) }
            .sortedBy { it.name.lowercase(Locale.US) }
        val inactive = filtered.filter { it.itemId !in activeIds && !it.active }
            .map { it.copy(active = false) }
            .sortedBy { it.name.lowercase(Locale.US) }
        return active to inactive
    }
}

/** Per-account persistence for active gesture item IDs and locally authored gesture payloads. */
object PcGestureStore {
    fun activeFile(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): File =
        File(dir, "gestures-active-${accountSlug(gridKey, username)}.txt")

    fun loadActiveIds(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): Set<Uuid> {
        val text = AtomicFiles.readTextOrNull(activeFile(gridKey, username, dir)) ?: return emptySet()
        return text.lines()
            .mapNotNull { line -> line.trim().takeIf { it.isNotEmpty() }?.let { runCatching { Uuid.fromString(it) }.getOrNull() } }
            .toSet()
    }

    fun saveActiveIds(gridKey: String, username: String, ids: Set<Uuid>, dir: File = AtomicFiles.appDir()): Boolean {
        val body = ids.map { it.toString() }.sorted().joinToString("\n")
        return AtomicFiles.writeText(activeFile(gridKey, username, dir), body)
    }

    fun draftFile(gridKey: String, username: String, name: String, dir: File = AtomicFiles.appDir()): File =
        File(dir, "gesture-${accountSlug(gridKey, username)}-${sanitisePresetName(name)}.gesture")

    fun saveDraft(gridKey: String, username: String, name: String, gesture: Gesture, dir: File = AtomicFiles.appDir()): Boolean =
        AtomicFiles.writeText(draftFile(gridKey, username, name, dir), PcGestureCodec.serialize(gesture).decodeToString())
}

/**
 * Canonical routing from [PcMoreScreen] entries to desktop panel IDs in `LpLayoutModel.PANEL_CATALOG`.
 */
object PcMoreScreenRoute {
    fun panelIdFor(screen: PcMoreScreen): String = when (screen) {
        PcMoreScreen.INVENTORY -> "inventory"
        PcMoreScreen.OUTFITS -> "outfits"
        PcMoreScreen.GROUPS -> "groups"
        PcMoreScreen.GRID_SEARCH -> "search"
        PcMoreScreen.GESTURES -> "gestures"
        PcMoreScreen.ASSET_UPLOAD -> "asset_upload"
        PcMoreScreen.CONTROLS -> "camera"
        PcMoreScreen.AREA_SEARCH -> "area_search"
        PcMoreScreen.OBJECTS -> "objects"
        PcMoreScreen.PARCEL -> "parcel"
        PcMoreScreen.SOUND -> "voice"
        PcMoreScreen.CONTACTS -> "friends"
        PcMoreScreen.BLOCKED -> "mute_list"
        PcMoreScreen.CALENDAR -> "calendar"
        PcMoreScreen.SETTINGS -> "settings"
        PcMoreScreen.DIAGNOSTICS -> "diagnostics"
        PcMoreScreen.DEVELOPER_SETTINGS -> "diagnostics"
    }
}
