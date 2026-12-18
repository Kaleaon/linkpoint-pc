package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.VisualParam
import app.linkpoint.core.scene.VisualParams
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * Pure headless state, categorization, undo/redo, and LLWearable v22 codec for
 * Body Shape Studio. Consumes [VisualParams] from `linkpoint-base` directly so
 * the 253-parameter wire table is never duplicated in `app/`.
 */
enum class PcShapeCategory(val title: String) {
    BODY("Body"),
    HEAD("Head"),
    EYES("Eyes"),
    EARS("Ears"),
    NOSE("Nose"),
    MOUTH("Mouth"),
    CHIN("Chin"),
    TORSO("Torso"),
    LEGS("Legs"),
}

/**
 * Categorization and display formatting over `linkpoint-base`'s [VisualParams.TRANSMITTED].
 */
object PcShapeCatalog {
    /** All transmitted visual parameters belonging to the `shape` wearable. */
    val shapeParams: List<VisualParam> by lazy {
        VisualParams.TRANSMITTED.filter { it.wearable == "shape" }
    }

    /** Human-readable label for a [VisualParam] name (`Big_Brow` -> `Big Brow`). */
    fun displayName(param: VisualParam): String =
        param.name.replace('_', ' ').trim().replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
        }

    /** Assign each shape [VisualParam] to its Android/viewer Body Shape Studio category. */
    fun categoryOf(param: VisualParam): PcShapeCategory {
        val n = param.name.lowercase(Locale.US)
        return when {
            n.contains("eye") || n.contains("eyelash") || n.contains("eyelid") || n.contains("brow") -> PcShapeCategory.EYES
            n.contains("ear") -> PcShapeCategory.EARS
            n.contains("nose") || n.contains("nostril") -> PcShapeCategory.NOSE
            n.contains("lip") || n.contains("mouth") || n.contains("smile") || n.contains("frown") -> PcShapeCategory.MOUTH
            n.contains("chin") || n.contains("jaw") || n.contains("cheek") || n.contains("jowl") -> PcShapeCategory.CHIN
            n.contains("head") || n.contains("forehead") || n.contains("face") || n.contains("skull") || n.contains("egg") -> PcShapeCategory.HEAD
            n.contains("torso") || n.contains("shoulder") || n.contains("chest") || n.contains("breast") ||
                n.contains("arm") || n.contains("hand") || n.contains("neck") || n.contains("belly") ||
                n.contains("waist") || n.contains("love_handle") || n.contains("cleavage") || n.contains("pec") -> PcShapeCategory.TORSO
            n.contains("leg") || n.contains("hip") || n.contains("butt") || n.contains("saddle") ||
                n.contains("knee") || n.contains("foot") || n.contains("feet") || n.contains("calf") ||
                n.contains("package") -> PcShapeCategory.LEGS
            else -> PcShapeCategory.BODY
        }
    }

    /** Shape parameters grouped by [PcShapeCategory], preserving wire order within each group. */
    val byCategory: Map<PcShapeCategory, List<VisualParam>> by lazy {
        val grouped = PcShapeCategory.entries.associateWith { mutableListOf<VisualParam>() }
        for (p in shapeParams) {
            grouped[categoryOf(p)]?.add(p)
        }
        grouped.mapValues { it.value.toList() }
    }

    /** Filter shape parameters by optional category and case-insensitive search query. */
    fun filter(category: PcShapeCategory?, query: String): List<VisualParam> {
        val base = if (category == null) shapeParams else byCategory[category].orEmpty()
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return base
        return base.filter { p ->
            displayName(p).lowercase(Locale.US).contains(q) ||
                p.name.lowercase(Locale.US).contains(q) ||
                p.id.toString() == q
        }
    }

    /** Map a param weight in `[minWeight, maxWeight]` to a 0..100 percentage for display/spinners. */
    fun weightToPercent(param: VisualParam, weight: Float): Double {
        val span = param.maxWeight - param.minWeight
        if (span <= 1e-6f) return 50.0
        return (((weight - param.minWeight) / span).coerceIn(0f, 1f) * 100.0)
    }

    /** Map a 0..100 percentage back to a clamped weight in `[minWeight, maxWeight]`. */
    fun percentToWeight(param: VisualParam, percent: Double): Float {
        val t = (percent / 100.0).coerceIn(0.0, 1.0).toFloat()
        return param.minWeight + (param.maxWeight - param.minWeight) * t
    }
}

/**
 * Immutable Body Shape Studio draft state with bounded undo/redo stacks,
 * compare-with-original preview mode, and dirty tracking.
 */
data class PcBodyShapeDraftState(
    val shapeName: String = "My Shape",
    val originalWeights: Map<Int, Float> = defaultWeights(),
    val currentWeights: Map<Int, Float> = originalWeights,
    val undoStack: List<Map<Int, Float>> = emptyList(),
    val redoStack: List<Map<Int, Float>> = emptyList(),
    val compareWithOriginal: Boolean = false,
) {
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    /** Effective weights shown in the editor and sent to the avatar (original when comparing). */
    val effectiveWeights: Map<Int, Float>
        get() = if (compareWithOriginal) originalWeights else currentWeights

    /** True when at least one shape parameter differs from [originalWeights]. */
    val isDirty: Boolean
        get() = PcShapeCatalog.shapeParams.any { p ->
            val a = currentWeights[p.id] ?: p.defaultWeight
            val b = originalWeights[p.id] ?: p.defaultWeight
            abs(a - b) > 1e-4f
        }

    fun weightFor(param: VisualParam): Float =
        effectiveWeights[param.id] ?: param.defaultWeight

    /** Update a single shape parameter, pushing the previous map to [undoStack] and clearing [redoStack]. */
    fun withParam(paramId: Int, rawWeight: Float): PcBodyShapeDraftState {
        val param = VisualParams.byId(paramId) ?: return this
        val clamped = rawWeight.coerceIn(param.minWeight, param.maxWeight)
        val prev = currentWeights[paramId] ?: param.defaultWeight
        if (abs(prev - clamped) <= 1e-5f) return this
        val next = LinkedHashMap(currentWeights).apply { put(paramId, clamped) }
        val nextUndo = (undoStack + listOf(currentWeights)).takeLast(MAX_UNDO)
        return copy(
            currentWeights = next,
            undoStack = nextUndo,
            redoStack = emptyList(),
            compareWithOriginal = false,
        )
    }

    /** Reset a single parameter to its original value. */
    fun resetParam(paramId: Int): PcBodyShapeDraftState {
        val param = VisualParams.byId(paramId) ?: return this
        val orig = originalWeights[paramId] ?: param.defaultWeight
        return withParam(paramId, orig)
    }

    /** Undo the last edit; no-op when [undoStack] is empty. */
    fun undo(): PcBodyShapeDraftState {
        if (undoStack.isEmpty()) return this
        val prev = undoStack.last()
        return copy(
            currentWeights = prev,
            undoStack = undoStack.dropLast(1),
            redoStack = (redoStack + listOf(currentWeights)).takeLast(MAX_UNDO),
            compareWithOriginal = false,
        )
    }

    /** Redo the last undone edit; no-op when [redoStack] is empty. */
    fun redo(): PcBodyShapeDraftState {
        if (redoStack.isEmpty()) return this
        val next = redoStack.last()
        return copy(
            currentWeights = next,
            undoStack = (undoStack + listOf(currentWeights)).takeLast(MAX_UNDO),
            redoStack = redoStack.dropLast(1),
            compareWithOriginal = false,
        )
    }

    /** Revert all shape parameters back to [originalWeights]. */
    fun revertAll(): PcBodyShapeDraftState {
        if (!isDirty) return copy(compareWithOriginal = false)
        val nextUndo = (undoStack + listOf(currentWeights)).takeLast(MAX_UNDO)
        return copy(
            currentWeights = originalWeights,
            undoStack = nextUndo,
            redoStack = emptyList(),
            compareWithOriginal = false,
        )
    }

    /** Toggle compare-with-original preview without mutating [currentWeights]. */
    fun toggleCompare(enabled: Boolean = !compareWithOriginal): PcBodyShapeDraftState =
        copy(compareWithOriginal = enabled)

    /** Mark current edits as saved (updates [originalWeights] baseline). */
    fun markSaved(newName: String = shapeName): PcBodyShapeDraftState =
        copy(
            shapeName = newName.trim().ifEmpty { shapeName },
            originalWeights = currentWeights,
            compareWithOriginal = false,
        )

    companion object {
        const val MAX_UNDO: Int = 64

        fun defaultWeights(): Map<Int, Float> =
            PcShapeCatalog.shapeParams.associate { it.id to it.defaultWeight }

        fun fromSession(session: ViewerSession, shapeName: String = "Current Shape"): PcBodyShapeDraftState {
            val merged = LinkedHashMap(defaultWeights())
            for ((id, w) in session.ownAppearance.visualParamWeights) {
                val p = VisualParams.byId(id)
                if (p != null && p.wearable == "shape") {
                    merged[id] = w.coerceIn(p.minWeight, p.maxWeight)
                }
            }
            return PcBodyShapeDraftState(
                shapeName = shapeName,
                originalWeights = merged,
                currentWeights = merged,
            )
        }
    }
}

/**
 * Second Life LLWearable v22 text codec for shape wearables (`type 0`).
 * Used for local backup copies and future `ViewerSession` wearable upload wiring.
 */
object PcWearableCodec {
    const val WEARABLE_VERSION: Int = 22
    const val TYPE_SHAPE: Int = 0

    fun serializeShape(name: String, weights: Map<Int, Float>): String {
        val cleanName = name.replace('\n', ' ').replace('\r', ' ').trim().ifEmpty { "My Shape" }
        val sortedParams = PcShapeCatalog.shapeParams.sortedBy { it.id }
        val sb = StringBuilder()
        sb.append("LLWearable version ").append(WEARABLE_VERSION).append('\n')
        sb.append(cleanName).append('\n')
        sb.append('\n')
        sb.append("\tpermissions 0\n")
        sb.append("\t{\n")
        sb.append("\t\tbase_mask\t7fffffff\n")
        sb.append("\t\towner_mask\t7fffffff\n")
        sb.append("\t\tgroup_mask\t00000000\n")
        sb.append("\t\teveryone_mask\t00000000\n")
        sb.append("\t\tnext_owner_mask\t00082000\n")
        sb.append("\t\tcreator_id\t00000000-0000-0000-0000-000000000000\n")
        sb.append("\t\towner_id\t00000000-0000-0000-0000-000000000000\n")
        sb.append("\t\tlast_owner_id\t00000000-0000-0000-0000-000000000000\n")
        sb.append("\t\tgroup_id\t00000000-0000-0000-0000-000000000000\n")
        sb.append("\t}\n")
        sb.append("\tsale_info\t0\n")
        sb.append("\t{\n")
        sb.append("\t\tsale_type\tnot\n")
        sb.append("\t\tsale_price\t10\n")
        sb.append("\t}\n")
        sb.append("type ").append(TYPE_SHAPE).append('\n')
        sb.append("parameters ").append(sortedParams.size).append('\n')
        for (p in sortedParams) {
            val w = (weights[p.id] ?: p.defaultWeight).coerceIn(p.minWeight, p.maxWeight)
            sb.append(p.id).append(' ').append(String.format(Locale.US, "%.4f", w)).append('\n')
        }
        sb.append("textures 0\n")
        return sb.toString()
    }

    /** Parse shape weights from LLWearable text; returns null if not a valid LLWearable header. */
    fun parseShapeWeights(text: String): Map<Int, Float>? {
        val lines = text.lines()
        val first = lines.firstOrNull()?.trim() ?: return null
        if (!first.startsWith("LLWearable version ")) return null
        val paramHeaderIndex = lines.indexOfFirst { it.trim().startsWith("parameters ") }
        if (paramHeaderIndex < 0) return null
        val count = lines[paramHeaderIndex].trim().removePrefix("parameters ").trim().toIntOrNull() ?: return null
        if (count < 0) return null
        val out = LinkedHashMap<Int, Float>()
        for (i in 1..count) {
            val line = lines.getOrNull(paramHeaderIndex + i)?.trim() ?: break
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 2) continue
            val id = parts[0].toIntOrNull() ?: continue
            val value = parts[1].toFloatOrNull() ?: continue
            val param = VisualParams.byId(id)
            if (param != null && param.wearable == "shape") {
                out[id] = value.coerceIn(param.minWeight, param.maxWeight)
            }
        }
        return out
    }
}

/** Result of applying or saving a body shape draft. */
data class PcShapeSaveResult(val ok: Boolean, val message: String)

/**
 * Gateway for live preview and saving shape updates. Bridges `ViewerSession.ownAppearance`
 * and local LLWearable backups while keeping a clean seam for server wearable asset upload.
 */
interface PcShapeSaveGateway {
    fun applyLiveWeights(weights: Map<Int, Float>): Boolean
    fun saveInPlace(shapeName: String, weights: Map<Int, Float>): PcShapeSaveResult
    fun saveAsCopy(copyName: String, weights: Map<Int, Float>): PcShapeSaveResult
}

class SessionShapeSaveGateway(
    private val session: ViewerSession,
    private val gridKey: String,
    private val username: String,
    private val dir: File = AtomicFiles.appDir(),
) : PcShapeSaveGateway {
    override fun applyLiveWeights(weights: Map<Int, Float>): Boolean {
        val merged = LinkedHashMap(session.ownAppearance.visualParamWeights)
        merged.putAll(weights)
        session.ownAppearance.visualParamWeights = merged
        return session.ownAppearance.sendAppearance()
    }

    override fun saveInPlace(shapeName: String, weights: Map<Int, Float>): PcShapeSaveResult {
        val sent = applyLiveWeights(weights)
        val file = shapeFile(shapeName)
        val wrote = AtomicFiles.writeText(file, PcWearableCodec.serializeShape(shapeName, weights))
        return when {
            sent && wrote -> PcShapeSaveResult(true, "Saved '$shapeName' and sent appearance update.")
            wrote -> PcShapeSaveResult(true, "Saved '$shapeName' locally (offline; appearance will send once connected).")
            else -> PcShapeSaveResult(false, "Failed to write shape file ${file.name}.")
        }
    }

    override fun saveAsCopy(copyName: String, weights: Map<Int, Float>): PcShapeSaveResult {
        val clean = copyName.trim()
        if (clean.isEmpty()) return PcShapeSaveResult(false, "Enter a name for the shape copy.")
        val sent = applyLiveWeights(weights)
        val file = shapeFile(clean)
        val wrote = AtomicFiles.writeText(file, PcWearableCodec.serializeShape(clean, weights))
        return when {
            sent && wrote -> PcShapeSaveResult(true, "Saved copy '$clean' and sent appearance update.")
            wrote -> PcShapeSaveResult(true, "Saved copy '$clean' locally.")
            else -> PcShapeSaveResult(false, "Failed to write shape copy ${file.name}.")
        }
    }

    private fun shapeFile(name: String): File =
        File(dir, "shape-${accountSlug(gridKey, username)}-${sanitisePresetName(name)}.wearable")
}
