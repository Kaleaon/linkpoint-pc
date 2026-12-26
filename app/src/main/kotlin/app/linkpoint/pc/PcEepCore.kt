package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.RegionEnvironment
import app.linkpoint.core.env.Sky
import app.linkpoint.core.env.Water
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException
import java.util.Locale
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Kind of EEP Settings asset (`AssetType = 56`). */
enum class PcEnvironmentSettingsKind(val label: String) {
    SKY("Sky"),
    WATER("Water"),
    DAY_CYCLE("Day Cycle"),
}

/** Filter chips for [PcMyEnvironmentsPanel]. */
enum class PcMyEnvironmentsFilter(val label: String) {
    ALL("All"),
    SKY("Sky"),
    WATER("Water"),
    DAY_CYCLE("Day Cycle"),
}

/** Active environment selection slot, matching Android `EnvironmentSelection`. */
enum class PcEnvironmentSelection {
    REGION,
    LOCAL,
}

/** Target asset type when saving from [PcEepEditorPanel] to inventory. */
enum class PcEepSaveTarget(val label: String) {
    DAY_CYCLE("Day Cycle"),
    SKY("Sky"),
    WATER("Water"),
    ;

    override fun toString(): String = label
}

/** Result of uploading an EEP Settings asset (`AssetType = 56`) via `NewFileAgentInventory`. */
data class PcEepUploadedAsset(
    val assetId: Uuid,
    val inventoryItemId: Uuid,
    val folderId: Uuid,
)

/** Typed result of parsing an EEP Settings LLSD XML asset (`LLSettingsSky`, `LLSettingsWater`, or `LLSettingsDayCycle`). */
sealed interface PcParsedEnvironmentSettings {
    val name: String
    val kind: PcEnvironmentSettingsKind

    data class SkySettings(
        override val name: String,
        val sky: Sky,
        val cloudScale: Double = 0.42,
        val reflectionProbeAmbiance: Double = 0.0,
    ) : PcParsedEnvironmentSettings {
        override val kind: PcEnvironmentSettingsKind get() = PcEnvironmentSettingsKind.SKY
    }

    data class WaterSettings(
        override val name: String,
        val water: Water,
    ) : PcParsedEnvironmentSettings {
        override val kind: PcEnvironmentSettingsKind get() = PcEnvironmentSettingsKind.WATER
    }

    data class DayCycleSettings(
        override val name: String,
        val dayCycle: Map<String, Any?>,
        val dayLength: Double = 14400.0,
        val dayOffset: Double = 57600.0,
    ) : PcParsedEnvironmentSettings {
        override val kind: PcEnvironmentSettingsKind get() = PcEnvironmentSettingsKind.DAY_CYCLE
    }
}

/**
 * Parses Second Life / OpenSim EEP Settings LLSD XML (`AssetType = 56`) into typed
 * [PcParsedEnvironmentSettings] models using [Env.normalizeSky] and [Env.normalizeWater].
 */
object PcEnvironmentSettingsParser {

    fun parse(bytes: ByteArray): PcParsedEnvironmentSettings {
        if (bytes.isEmpty()) throw IllegalArgumentException("EEP settings payload is empty")
        return parseXml(bytes.decodeToString())
    }

    fun parseXml(xml: String): PcParsedEnvironmentSettings {
        val trimmed = xml.trim()
        if (trimmed.isEmpty() || !trimmed.startsWith("<")) {
            throw IllegalArgumentException("Invalid EEP settings XML")
        }
        val parsed = try {
            Llsd.parseXml(trimmed)
        } catch (e: Exception) {
            throw IllegalArgumentException("Malformed EEP settings XML: ${e.message ?: "parse error"}", e)
        }
        val root = parsed.asLlsdMap()
            ?: throw IllegalArgumentException("EEP settings XML must contain a top-level LLSD map")
        if (root.isEmpty()) {
            throw IllegalArgumentException("EEP settings LLSD map is empty")
        }

        // Unwrap ExtEnvironment envelope if present (`environment` -> `day_cycle`).
        val envEnvelope = root["environment"].asLlsdMap()
        if (envEnvelope != null && envEnvelope["day_cycle"].asLlsdMap() != null) {
            val cycle = envEnvelope["day_cycle"].asLlsdMap()!!
            val dayLength = positiveFinite(envEnvelope["day_length"], 14400.0)
            val dayOffset = finiteOrDefault(envEnvelope["day_offset"], 57600.0)
            return parseDayCycle(cycle, dayLength = dayLength, dayOffset = dayOffset)
        }

        val rawType = (root["type"] as? String)?.trim()?.lowercase(Locale.ROOT)
        val inferredType = rawType ?: inferType(root)
            ?: throw IllegalArgumentException("Unrecognized EEP settings payload (missing type and known keys)")

        return when (inferredType) {
            "sky" -> {
                if (rawType == "sky" && root.size == 1) {
                    throw IllegalArgumentException("EEP sky settings payload has no parameters")
                }
                val name = (root["name"] as? String)?.takeIf { it.isNotBlank() } ?: "Linkpoint Sky"
                val cloudScale = finiteOrDefault(root["cloud_scale"] ?: root["cloudScale"], 0.42).coerceIn(0.1, 3.0)
                val probeAmbiance = finiteOrDefault(
                    root["reflection_probe_ambiance"] ?: root["reflectionProbeAmbiance"],
                    0.0,
                ).coerceIn(0.0, 2.0)
                PcParsedEnvironmentSettings.SkySettings(
                    name = name,
                    sky = Env.normalizeSky(root),
                    cloudScale = cloudScale,
                    reflectionProbeAmbiance = probeAmbiance,
                )
            }

            "water" -> {
                if (rawType == "water" && root.size == 1) {
                    throw IllegalArgumentException("EEP water settings payload has no parameters")
                }
                val name = (root["name"] as? String)?.takeIf { it.isNotBlank() } ?: "Linkpoint Water"
                PcParsedEnvironmentSettings.WaterSettings(name = name, water = Env.normalizeWater(root))
            }

            "daycycle", "day_cycle" -> {
                val dayLength = positiveFinite(root["day_length"], 14400.0)
                val dayOffset = finiteOrDefault(root["day_offset"], 57600.0)
                parseDayCycle(root, dayLength = dayLength, dayOffset = dayOffset)
            }

            else -> throw IllegalArgumentException("Unsupported EEP settings type: $inferredType")
        }
    }

    private fun parseDayCycle(
        cycle: Map<String, Any?>,
        dayLength: Double,
        dayOffset: Double,
    ): PcParsedEnvironmentSettings.DayCycleSettings {
        val frames = cycle["frames"].asLlsdMap()
        val tracks = cycle["tracks"].asLlsdList()
        val hasFrames = frames != null && frames.isNotEmpty()
        val hasTrackEntries = tracks != null && tracks.any { track ->
            track.asLlsdList()?.isNotEmpty() == true
        }
        if (!hasFrames && !hasTrackEntries) {
            throw IllegalArgumentException("EEP day cycle settings payload has no frames or tracks")
        }
        val name = (cycle["name"] as? String)?.takeIf { it.isNotBlank() } ?: "Linkpoint Day Cycle"
        return PcParsedEnvironmentSettings.DayCycleSettings(
            name = name,
            dayCycle = cycle,
            dayLength = dayLength,
            dayOffset = dayOffset,
        )
    }

    private fun inferType(root: Map<String, Any?>): String? = when {
        root["tracks"].asLlsdList() != null && root["frames"].asLlsdMap() != null -> "daycycle"
        root.containsKey("water_fog_color") || root.containsKey("waterFogColor") || root.containsKey("water_fog_density") -> "water"
        root.containsKey("sunlight_color") || root.containsKey("sunlightColor") || root.containsKey("blue_horizon") || root.containsKey("blueHorizon") -> "sky"
        else -> null
    }

    private fun positiveFinite(value: Any?, fallback: Double): Double {
        val d = (value as? Number)?.toDouble() ?: (value as? String)?.toDoubleOrNull()
        return if (d != null && d.isFinite() && d > 0.0) d else fallback
    }

    private fun finiteOrDefault(value: Any?, fallback: Double): Double {
        val d = (value as? Number)?.toDouble() ?: (value as? String)?.toDoubleOrNull()
        return if (d != null && d.isFinite()) d else fallback
    }
}

/**
 * Serializes [Sky], [Water], and day cycles to LLSD XML (`LLSettingsSky` / `LLSettingsWater` /
 * `LLSettingsDayCycle`) for inventory settings assets (`AssetType = 56`) and `ExtEnvironment`
 * parcel/region updates.
 */
object PcEnvironmentSerializer {

    /**
     * Build the unit quaternion `(x, y, z, w)` that rotates `+X` to the direction at
     * `(azimuthRad, elevationRad)` in Z-up world space, matching [Env.directionFrom].
     */
    fun convertAzimuthAltitudeToQuat(azimuthRad: Double, elevationRad: Double): DoubleArray {
        val halfAz = azimuthRad * 0.5
        val halfEl = elevationRad * 0.5
        val sinAz = sin(halfAz)
        val cosAz = cos(halfAz)
        val sinEl = sin(halfEl)
        val cosEl = cos(halfEl)
        return doubleArrayOf(
            sinAz * sinEl,
            -cosAz * sinEl,
            sinAz * cosEl,
            cosAz * cosEl,
        )
    }

    fun quatToAzimuthAltitudeDeg(q: DoubleArray): Pair<Float, Float> {
        val dir = Env.directionFrom(q)
        val elevRad = asin(dir[2].coerceIn(-1.0, 1.0))
        val azimRad = atan2(dir[1], dir[0])
        val azimDeg = ((Math.toDegrees(azimRad) % 360.0) + 360.0) % 360.0
        val elevDeg = Math.toDegrees(elevRad)
        return azimDeg.toFloat() to elevDeg.toFloat()
    }

    fun withSunAngles(
        base: Sky,
        azimuthDeg: Double,
        elevationDeg: Double,
        sunlight: DoubleArray = base.sunlightColor,
        ambient: DoubleArray = base.ambient,
        blueHorizon: DoubleArray = base.blueHorizon,
        starBrightness: Double = base.starBrightness,
        blueDensity: DoubleArray = base.blueDensity,
        hazeHorizon: Double = base.hazeHorizon,
    ): Sky {
        val sunQ = convertAzimuthAltitudeToQuat(Math.toRadians(azimuthDeg), Math.toRadians(elevationDeg))
        val moonQ = convertAzimuthAltitudeToQuat(Math.toRadians(azimuthDeg + 180.0), Math.toRadians(-elevationDeg))
        return Sky(
            sunlightColor = sunlight.copyOf(),
            ambient = ambient.copyOf(),
            blueHorizon = blueHorizon.copyOf(),
            blueDensity = blueDensity.copyOf(),
            hazeHorizon = hazeHorizon,
            hazeDensity = base.hazeDensity,
            densityMultiplier = base.densityMultiplier,
            distanceMultiplier = base.distanceMultiplier,
            maxY = base.maxY,
            glow = base.glow.copyOf(),
            cloudShadow = base.cloudShadow,
            gamma = base.gamma,
            sunRotation = sunQ,
            moonRotation = moonQ,
            moonBrightness = base.moonBrightness,
            starBrightness = starBrightness,
            sunScale = base.sunScale,
            moonScale = base.moonScale,
            cloudColor = base.cloudColor.copyOf(),
        )
    }

    /** Build a [Sky] from a [PcQuickSkyPreset], or null for [PcQuickSkyPreset.REGION]. */
    fun buildPresetSky(preset: PcQuickSkyPreset, base: Sky = Env.DEFAULT_SKY): Sky? {
        if (preset.clearsFixedEnvironment) return null
        return withSunAngles(
            base = base,
            azimuthDeg = preset.azimuthDeg ?: 20.0,
            elevationDeg = preset.elevationDeg ?: 76.0,
            sunlight = preset.sunlight ?: base.sunlightColor,
            ambient = preset.ambient ?: base.ambient,
            blueHorizon = preset.blueHorizon ?: base.blueHorizon,
            blueDensity = preset.blueDensity ?: base.blueDensity,
            hazeHorizon = preset.hazeHorizon ?: base.hazeHorizon,
            starBrightness = preset.starBrightness ?: base.starBrightness,
        )
    }

    fun skyToLlsd(
        sky: Sky,
        name: String = "Linkpoint Sky",
        cloudScale: Double = 0.42,
        reflectionProbeAmbiance: Double = 0.0,
    ): Map<String, Any?> = linkedMapOf(
        "type" to "sky",
        "name" to name.ifBlank { "Linkpoint Sky" },
        "sunlight_color" to sky.sunlightColor.toList(),
        "ambient" to sky.ambient.toList(),
        "blue_horizon" to sky.blueHorizon.toList(),
        "blue_density" to sky.blueDensity.toList(),
        "haze_horizon" to sky.hazeHorizon,
        "haze_density" to sky.hazeDensity,
        "density_multiplier" to sky.densityMultiplier,
        "distance_multiplier" to sky.distanceMultiplier,
        "max_y" to sky.maxY,
        "glow" to sky.glow.toList(),
        "cloud_shadow" to sky.cloudShadow,
        "gamma" to sky.gamma,
        "sun_rotation" to sky.sunRotation.toList(),
        "moon_rotation" to sky.moonRotation.toList(),
        "moon_brightness" to sky.moonBrightness,
        "star_brightness" to sky.starBrightness,
        "sun_scale" to sky.sunScale,
        "moon_scale" to sky.moonScale,
        "cloud_color" to sky.cloudColor.toList(),
        "cloud_scale" to cloudScale,
        "reflection_probe_ambiance" to reflectionProbeAmbiance,
    )

    fun waterToLlsd(water: Water, name: String = "Linkpoint Water"): Map<String, Any?> = linkedMapOf(
        "type" to "water",
        "name" to name.ifBlank { "Linkpoint Water" },
        "water_fog_color" to water.fogColor.toList(),
        "water_fog_density" to water.fogDensity,
        "underwater_fog_mod" to water.fogMod,
        "fresnel_offset" to water.fresnelOffset,
        "fresnel_scale" to water.fresnelScale,
        "blur_multiplier" to water.blurMultiplier,
        "normal_scale" to water.normalScale.toList(),
        "scale_above" to water.scaleAbove,
        "scale_below" to water.scaleBelow,
        "wave1_direction" to water.wave1Direction.toList(),
        "wave2_direction" to water.wave2Direction.toList(),
    )

    fun singleFrameDayCycle(
        sky: Sky,
        water: Water,
        name: String = "Linkpoint Fixed Day",
        cloudScale: Double = 0.42,
        reflectionProbeAmbiance: Double = 0.0,
    ): Map<String, Any?> = dayCycleToLlsd(
        skyFrames = listOf(0.0 to sky),
        waterFrames = listOf(0.0 to water),
        name = name,
        cloudScale = cloudScale,
        reflectionProbeAmbiance = reflectionProbeAmbiance,
    )

    fun dayCycleToLlsd(
        skyFrames: List<Pair<Double, Sky>>,
        waterFrames: List<Pair<Double, Water>>,
        name: String = "Linkpoint Day Cycle",
        cloudScale: Double = 0.42,
        reflectionProbeAmbiance: Double = 0.0,
    ): Map<String, Any?> {
        val frames = LinkedHashMap<String, Any?>()
        val waterTrack = ArrayList<Map<String, Any?>>()
        val skyTrack = ArrayList<Map<String, Any?>>()

        val sortedWater = waterFrames.sortedBy { it.first }
        for ((idx, pair) in sortedWater.withIndex()) {
            val frameKey = "water_$idx"
            frames[frameKey] = waterToLlsd(pair.second, frameKey)
            waterTrack += mapOf(
                "key_keyframe" to pair.first.coerceIn(0.0, 1.0),
                "key_name" to frameKey,
            )
        }

        val sortedSky = skyFrames.sortedBy { it.first }
        for ((idx, pair) in sortedSky.withIndex()) {
            val frameKey = "sky_$idx"
            frames[frameKey] = skyToLlsd(
                sky = pair.second,
                name = frameKey,
                cloudScale = cloudScale,
                reflectionProbeAmbiance = reflectionProbeAmbiance,
            )
            skyTrack += mapOf(
                "key_keyframe" to pair.first.coerceIn(0.0, 1.0),
                "key_name" to frameKey,
            )
        }

        val tracks: List<List<Map<String, Any?>>> = listOf(
            waterTrack,
            skyTrack,
            emptyList(),
            emptyList(),
            emptyList(),
        )
        return linkedMapOf(
            "type" to "daycycle",
            "name" to name.ifBlank { "Linkpoint Day Cycle" },
            "frames" to frames,
            "tracks" to tracks,
        )
    }

    /** Build a balanced 4-keyframe day cycle (Midnight 0.0, Sunrise 0.25, Midday 0.5, Sunset 0.75). */
    fun presetFourPointDayCycle(
        baseSky: Sky,
        water: Water,
        name: String = "4-Phase Day Cycle",
        cloudScale: Double = 0.42,
        reflectionProbeAmbiance: Double = 0.0,
    ): Map<String, Any?> {
        val midnight = withSunAngles(
            base = baseSky,
            azimuthDeg = 180.0,
            elevationDeg = -28.0,
            sunlight = doubleArrayOf(0.10, 0.12, 0.20),
            ambient = doubleArrayOf(0.09, 0.11, 0.18),
            blueHorizon = doubleArrayOf(0.07, 0.10, 0.20),
            starBrightness = 420.0,
        )
        val sunrise = withSunAngles(
            base = baseSky,
            azimuthDeg = 85.0,
            elevationDeg = 10.0,
            sunlight = doubleArrayOf(0.96, 0.62, 0.40),
            ambient = doubleArrayOf(0.26, 0.22, 0.22),
            blueHorizon = doubleArrayOf(0.76, 0.50, 0.44),
            starBrightness = 40.0,
        )
        val midday = withSunAngles(
            base = baseSky,
            azimuthDeg = 20.0,
            elevationDeg = 76.0,
            sunlight = baseSky.sunlightColor,
            ambient = baseSky.ambient,
            blueHorizon = baseSky.blueHorizon,
            starBrightness = 0.0,
        )
        val sunset = withSunAngles(
            base = baseSky,
            azimuthDeg = 265.0,
            elevationDeg = 6.0,
            sunlight = doubleArrayOf(0.98, 0.44, 0.24),
            ambient = doubleArrayOf(0.22, 0.16, 0.22),
            blueHorizon = doubleArrayOf(0.84, 0.34, 0.28),
            starBrightness = 120.0,
        )
        return dayCycleToLlsd(
            skyFrames = listOf(0.0 to midnight, 0.25 to sunrise, 0.5 to midday, 0.75 to sunset),
            waterFrames = listOf(0.0 to water),
            name = name,
            cloudScale = cloudScale,
            reflectionProbeAmbiance = reflectionProbeAmbiance,
        )
    }

    fun extEnvironmentPayload(
        dayCycle: Map<String, Any?>,
        dayLength: Double = 14400.0,
        dayOffset: Double = 57600.0,
        trackAltitudes: List<Double> = listOf(1000.0, 2000.0, 3000.0),
    ): Map<String, Any?> = linkedMapOf(
        "environment" to linkedMapOf(
            "day_cycle" to dayCycle,
            "day_length" to dayLength,
            "day_offset" to dayOffset,
            "track_altitudes" to trackAltitudes,
        ),
    )

    fun toSettingsAssetXml(llsdMap: Map<String, Any?>): String = Llsd.toXml(llsdMap)

    fun environmentUrl(capUrl: String, parcelLocalId: Int?): String {
        if (parcelLocalId == null) return capUrl
        val sep = if ('?' in capUrl) '&' else '?'
        return "$capUrl${sep}parcelid=$parcelLocalId"
    }
}

/**
 * Downloads EEP Settings assets (`AssetType = 56`) from the region's `ViewerAsset` capability
 * (`?settings_id=<uuid>`) and parses the LLSD XML into [PcParsedEnvironmentSettings].
 * Successful parses are cached in memory; failures are never persistently negatively cached.
 */
class PcSettingsAssetFetcher(
    private val http: Http,
    private val scope: CoroutineScope,
    private val capability: () -> String?,
) {
    private val lock = Any()
    private val cache = LinkedHashMap<Uuid, PcParsedEnvironmentSettings>()
    private val inflight = HashMap<Uuid, Deferred<Result<PcParsedEnvironmentSettings>>>()
    private val _completionRevision = MutableStateFlow(0L)

    val completionRevision: StateFlow<Long> = _completionRevision

    fun peek(id: Uuid): PcParsedEnvironmentSettings? = synchronized(lock) { cache[id] }

    fun putCachedForTest(id: Uuid, parsed: PcParsedEnvironmentSettings) {
        synchronized(lock) {
            cache[id] = parsed
            _completionRevision.value += 1L
        }
    }

    fun request(id: Uuid): Deferred<Result<PcParsedEnvironmentSettings>>? {
        synchronized(lock) {
            cache[id]?.let { existing ->
                return scope.async { Result.success(existing) }
            }
            inflight[id]?.let { return it }
        }
        val cap = capability()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val sep = if ('?' in cap) '&' else '?'
        val url = "$cap${sep}settings_id=$id"
        val deferred = scope.async {
            try {
                val resp = http.get(
                    url = url,
                    headers = mapOf("Accept" to "application/llsd+xml"),
                    timeoutMs = 30_000,
                )
                if (!resp.ok) {
                    throw IOException("ViewerAsset settings fetch failed (HTTP ${resp.status})")
                }
                val parsed = PcEnvironmentSettingsParser.parse(resp.body)
                synchronized(lock) {
                    cache[id] = parsed
                    if (cache.size > MAX_CACHED_ENTRIES) {
                        val oldest = cache.entries.firstOrNull()?.key
                        if (oldest != null) cache.remove(oldest)
                    }
                    _completionRevision.value += 1L
                }
                Result.success(parsed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            } finally {
                synchronized(lock) { inflight.remove(id) }
            }
        }
        synchronized(lock) { inflight[id] = deferred }
        return deferred
    }

    suspend fun fetch(id: Uuid): PcParsedEnvironmentSettings {
        peek(id)?.let { return it }
        val deferred = request(id)
            ?: throw IOException("This region does not advertise ViewerAsset")
        return deferred.await().getOrThrow()
    }

    fun clear() {
        synchronized(lock) {
            cache.clear()
            inflight.values.forEach { it.cancel() }
            inflight.clear()
            _completionRevision.value += 1L
        }
    }

    companion object {
        private const val MAX_CACHED_ENTRIES = 128
    }
}

/** One resolved inventory entry shown in [PcMyEnvironmentsPanel]. */
data class PcEepInventoryEntry(
    val item: InventoryItem,
    val resolved: InventoryItem,
    val kind: PcEnvironmentSettingsKind,
    val breadcrumb: String,
    val isLink: Boolean,
)

/**
 * Pure inventory discovery, `AT_LINK` resolution, kind inference, and filtering helpers for
 * EEP Settings assets (`AssetType = 56`).
 */
object PcEepInventoryHelper {
    const val ASSET_TYPE_SETTINGS = 56
    const val INV_TYPE_SETTINGS = 25
    const val ASSET_TYPE_LINK = 24

    /** Follow `AT_LINK` (`assetType == 24`) chains safely with a cycle guard. */
    fun resolveItem(
        inv: InventoryState,
        item: InventoryItem,
        itemsById: Map<Uuid, InventoryItem>? = null,
    ): InventoryItem {
        val lookup = itemsById ?: buildItemIndex(inv)
        var current = item
        val visited = HashSet<Uuid>()
        var hops = 0
        while (current.assetType == ASSET_TYPE_LINK && hops < 8 && visited.add(current.id)) {
            val targetId = current.assetId ?: break
            val target = lookup[targetId] ?: break
            current = target
            hops++
        }
        return current
    }

    private fun buildItemIndex(inv: InventoryState): Map<Uuid, InventoryItem> {
        val map = HashMap<Uuid, InventoryItem>()
        for (folderItems in inv.items.values) {
            for (item in folderItems) {
                map[item.id] = item
            }
        }
        return map
    }

    /** Collect all Settings items (`AssetType = 56`) and `AT_LINK` items pointing to Settings items. */
    fun collectSettingsItems(inv: InventoryState, query: String = ""): List<Pair<InventoryItem, InventoryItem>> {
        val needle = query.trim().lowercase(Locale.ROOT)
        val byId = buildItemIndex(inv)
        val out = ArrayList<Pair<InventoryItem, InventoryItem>>()
        for (folderItems in inv.items.values) {
            for (item in folderItems) {
                val resolved = resolveItem(inv, item, byId)
                if (resolved.assetType != ASSET_TYPE_SETTINGS) continue
                if (needle.isNotEmpty()) {
                    val hayName = item.name.lowercase(Locale.ROOT)
                    val hayResolved = resolved.name.lowercase(Locale.ROOT)
                    val hayDesc = resolved.description.lowercase(Locale.ROOT)
                    if (needle !in hayName && needle !in hayResolved && needle !in hayDesc) continue
                }
                out.add(item to resolved)
            }
        }
        out.sortBy { it.first.name.lowercase(Locale.ROOT) }
        return out
    }

    /** Infer the EEP Settings kind from cached parsed asset, item flags, or name/description fallback. */
    fun inferSettingsKind(
        resolved: InventoryItem,
        cached: PcParsedEnvironmentSettings? = null,
    ): PcEnvironmentSettingsKind {
        if (cached != null) return cached.kind
        // Second Life stores LLSettingsType in the lower byte of InventoryItem.flags:
        // 0 = Sky, 1 = Water, 2 = Day Cycle. When flags == 0, still check name hints so
        // water/day-cycle items from OpenSim or synthetic fixtures classify intuitively.
        when (resolved.flags and 0xFF) {
            1 -> return PcEnvironmentSettingsKind.WATER
            2 -> return PcEnvironmentSettingsKind.DAY_CYCLE
        }
        val text = "${resolved.name} ${resolved.description}".lowercase(Locale.ROOT)
        return when {
            "day cycle" in text || "daycycle" in text || "day_cycle" in text || "24h" in text ->
                PcEnvironmentSettingsKind.DAY_CYCLE
            "water" in text || "ocean" in text || "lake" in text || "lagoon" in text || "underwater" in text ->
                PcEnvironmentSettingsKind.WATER
            else -> PcEnvironmentSettingsKind.SKY
        }
    }

    fun folderBreadcrumb(inv: InventoryState, folderId: Uuid): String {
        val parts = ArrayList<String>(4)
        var current = inv.folders[folderId]
        val visited = HashSet<Uuid>()
        var depth = 0
        while (current != null && depth < 12 && visited.add(current.id)) {
            if (current.id == inv.rootId && parts.isNotEmpty()) break
            if (current.name.isNotBlank()) parts.add(current.name)
            val parent = current.parentId ?: break
            current = inv.folders[parent]
            depth++
        }
        parts.reverse()
        return if (parts.isEmpty()) "Inventory" else parts.joinToString(" / ")
    }

    fun filterEntries(
        inv: InventoryState,
        query: String = "",
        filter: PcMyEnvironmentsFilter = PcMyEnvironmentsFilter.ALL,
        peekCached: (Uuid) -> PcParsedEnvironmentSettings? = { null },
    ): List<PcEepInventoryEntry> {
        val pairs = collectSettingsItems(inv, query)
        val out = ArrayList<PcEepInventoryEntry>(pairs.size)
        for ((item, resolved) in pairs) {
            val cached = resolved.assetId?.let(peekCached)
            val kind = inferSettingsKind(resolved, cached)
            val matches = when (filter) {
                PcMyEnvironmentsFilter.ALL -> true
                PcMyEnvironmentsFilter.SKY -> kind == PcEnvironmentSettingsKind.SKY
                PcMyEnvironmentsFilter.WATER -> kind == PcEnvironmentSettingsKind.WATER
                PcMyEnvironmentsFilter.DAY_CYCLE -> kind == PcEnvironmentSettingsKind.DAY_CYCLE
            }
            if (!matches) continue
            out += PcEepInventoryEntry(
                item = item,
                resolved = resolved,
                kind = kind,
                breadcrumb = folderBreadcrumb(inv, item.parentId),
                isLink = item.assetType == ASSET_TYPE_LINK,
            )
        }
        return out
    }
}

/**
 * Unified immutable draft state for all 17 Sky sliders, 9 Water sliders, and Day Cycle controls
 * in [PcEepEditorPanel], matching Android's `EepDraftState`.
 */
data class PcEepDraftState(
    val baseSky: Sky,
    val baseWater: Water,
    // Sky parameters (17)
    val sunAzimuth: Float,
    val sunElevation: Float,
    val sunlightR: Float,
    val sunlightG: Float,
    val sunlightB: Float,
    val ambientLevel: Float,
    val blueHorizonR: Float,
    val blueHorizonG: Float,
    val blueHorizonB: Float,
    val hazeHorizon: Float,
    val hazeDensity: Float,
    val cloudShadow: Float,
    val cloudScale: Float,
    val starBrightness: Float,
    val moonBrightness: Float,
    val gamma: Float,
    val probeAmbiance: Float,
    // Water parameters (9)
    val fogR: Float,
    val fogG: Float,
    val fogB: Float,
    val waterFogDensity: Float,
    val underwaterFogMod: Float,
    val fresnelScale: Float,
    val fresnelOffset: Float,
    val blurMultiplier: Float,
    val waveSpeed: Float,
    // Day cycle parameters (3)
    val useFourPhaseCycle: Boolean = false,
    val dayLengthHours: Float = 4f,
    val timeOfDayFraction: Float = 0.5f,
) {
    fun buildSky(): Sky {
        val base = baseSky
        val sunQ = PcEnvironmentSerializer.convertAzimuthAltitudeToQuat(
            Math.toRadians(sunAzimuth.toDouble()),
            Math.toRadians(sunElevation.toDouble()),
        )
        val moonQ = PcEnvironmentSerializer.convertAzimuthAltitudeToQuat(
            Math.toRadians(sunAzimuth.toDouble() + 180.0),
            Math.toRadians(-sunElevation.toDouble()),
        )
        return Sky(
            sunlightColor = doubleArrayOf(sunlightR.toDouble(), sunlightG.toDouble(), sunlightB.toDouble()),
            ambient = doubleArrayOf(ambientLevel.toDouble(), ambientLevel.toDouble(), ambientLevel.toDouble()),
            blueHorizon = doubleArrayOf(blueHorizonR.toDouble(), blueHorizonG.toDouble(), blueHorizonB.toDouble()),
            blueDensity = base.blueDensity.copyOf(),
            hazeHorizon = hazeHorizon.toDouble(),
            hazeDensity = hazeDensity.toDouble(),
            densityMultiplier = base.densityMultiplier,
            distanceMultiplier = base.distanceMultiplier,
            maxY = base.maxY,
            glow = base.glow.copyOf(),
            cloudShadow = cloudShadow.toDouble(),
            gamma = gamma.toDouble(),
            sunRotation = sunQ,
            moonRotation = moonQ,
            moonBrightness = moonBrightness.toDouble(),
            starBrightness = starBrightness.toDouble(),
            sunScale = base.sunScale,
            moonScale = base.moonScale,
            cloudColor = base.cloudColor.copyOf(),
        )
    }

    fun buildWater(): Water {
        val base = baseWater
        return Water(
            fogColor = doubleArrayOf(fogR.toDouble(), fogG.toDouble(), fogB.toDouble()),
            fogDensity = waterFogDensity.toDouble(),
            fogMod = underwaterFogMod.toDouble(),
            fresnelOffset = fresnelOffset.toDouble(),
            fresnelScale = fresnelScale.toDouble(),
            blurMultiplier = blurMultiplier.toDouble(),
            normalScale = base.normalScale.copyOf(),
            scaleAbove = base.scaleAbove,
            scaleBelow = base.scaleBelow,
            wave1Direction = doubleArrayOf(waveSpeed.toDouble(), base.wave1Direction[1]),
            wave2Direction = doubleArrayOf(waveSpeed.toDouble() * 1.05, base.wave2Direction[1]),
        )
    }

    fun toLlsdMap(target: PcEepSaveTarget, assetName: String): Map<String, Any?> {
        val sky = buildSky()
        val water = buildWater()
        val cleanName = assetName.ifBlank { "Linkpoint Environment" }
        return when (target) {
            PcEepSaveTarget.SKY -> PcEnvironmentSerializer.skyToLlsd(
                sky = sky,
                name = cleanName,
                cloudScale = cloudScale.toDouble(),
                reflectionProbeAmbiance = probeAmbiance.toDouble(),
            )
            PcEepSaveTarget.WATER -> PcEnvironmentSerializer.waterToLlsd(water, cleanName)
            PcEepSaveTarget.DAY_CYCLE -> if (useFourPhaseCycle) {
                PcEnvironmentSerializer.presetFourPointDayCycle(
                    baseSky = sky,
                    water = water,
                    name = cleanName,
                    cloudScale = cloudScale.toDouble(),
                    reflectionProbeAmbiance = probeAmbiance.toDouble(),
                )
            } else {
                PcEnvironmentSerializer.singleFrameDayCycle(
                    sky = sky,
                    water = water,
                    name = cleanName,
                    cloudScale = cloudScale.toDouble(),
                    reflectionProbeAmbiance = probeAmbiance.toDouble(),
                )
            }
        }
    }

    fun toSettingsXml(target: PcEepSaveTarget, assetName: String): String =
        PcEnvironmentSerializer.toSettingsAssetXml(toLlsdMap(target, assetName))

    companion object {
        fun fromSample(
            sample: EnvSample,
            dayLengthSeconds: Double = 14400.0,
            cloudScale: Double = 0.42,
            probeAmbiance: Double = 0.0,
            useFourPhaseCycle: Boolean = false,
        ): PcEepDraftState {
            val initSun = PcEnvironmentSerializer.quatToAzimuthAltitudeDeg(sample.sky.sunRotation)
            val rawDayHours = (dayLengthSeconds / 3600.0).toFloat()
            val dayHours = if (rawDayHours.isFinite() && rawDayHours > 0f) {
                rawDayHours.coerceIn(1f, 24f)
            } else {
                4f
            }
            return PcEepDraftState(
                baseSky = sample.sky,
                baseWater = sample.water,
                sunAzimuth = initSun.first.coerceIn(0f, 360f),
                sunElevation = initSun.second.coerceIn(-45f, 88f),
                sunlightR = sample.sky.sunlightColor[0].toFloat().coerceIn(0f, 1.5f),
                sunlightG = sample.sky.sunlightColor[1].toFloat().coerceIn(0f, 1.5f),
                sunlightB = sample.sky.sunlightColor[2].toFloat().coerceIn(0f, 1.5f),
                ambientLevel = sample.sky.ambient[0].toFloat().coerceIn(0f, 1f),
                blueHorizonR = sample.sky.blueHorizon[0].toFloat().coerceIn(0f, 1.2f),
                blueHorizonG = sample.sky.blueHorizon[1].toFloat().coerceIn(0f, 1.2f),
                blueHorizonB = sample.sky.blueHorizon[2].toFloat().coerceIn(0f, 1.2f),
                hazeHorizon = sample.sky.hazeHorizon.toFloat().coerceIn(0f, 2f),
                hazeDensity = sample.sky.hazeDensity.toFloat().coerceIn(0f, 3f),
                cloudShadow = sample.sky.cloudShadow.toFloat().coerceIn(0f, 1f),
                cloudScale = cloudScale.toFloat().coerceIn(0.1f, 3f),
                starBrightness = sample.sky.starBrightness.toFloat().coerceIn(0f, 500f),
                moonBrightness = sample.sky.moonBrightness.toFloat().coerceIn(0f, 2f),
                gamma = sample.sky.gamma.toFloat().coerceIn(0.4f, 3f),
                probeAmbiance = probeAmbiance.toFloat().coerceIn(0f, 2f),
                fogR = sample.water.fogColor[0].toFloat().coerceIn(0f, 1f),
                fogG = sample.water.fogColor[1].toFloat().coerceIn(0f, 1f),
                fogB = sample.water.fogColor[2].toFloat().coerceIn(0f, 1f),
                waterFogDensity = sample.water.fogDensity.toFloat().coerceIn(0f, 10f),
                underwaterFogMod = sample.water.fogMod.toFloat().coerceIn(0.05f, 2f),
                fresnelScale = sample.water.fresnelScale.toFloat().coerceIn(0f, 1f),
                fresnelOffset = sample.water.fresnelOffset.toFloat().coerceIn(0f, 1f),
                blurMultiplier = sample.water.blurMultiplier.toFloat().coerceIn(0f, 0.25f),
                waveSpeed = sample.water.wave1Direction[0].toFloat().coerceIn(-3f, 3f),
                useFourPhaseCycle = useFourPhaseCycle,
                dayLengthHours = dayHours,
                timeOfDayFraction = 0.5f,
            )
        }

        fun fromParsedSettings(
            parsed: PcParsedEnvironmentSettings,
            fallbackSample: EnvSample,
            nowSeconds: Double = System.currentTimeMillis() / 1000.0,
        ): PcEepDraftState = when (parsed) {
            is PcParsedEnvironmentSettings.SkySettings -> {
                val sample = EnvSample(parsed.sky, fallbackSample.water, Env.skyState(parsed.sky), false)
                fromSample(
                    sample = sample,
                    cloudScale = parsed.cloudScale,
                    probeAmbiance = parsed.reflectionProbeAmbiance,
                    useFourPhaseCycle = false,
                )
            }
            is PcParsedEnvironmentSettings.WaterSettings -> {
                val sample = EnvSample(fallbackSample.sky, parsed.water, Env.skyState(fallbackSample.sky), false)
                fromSample(sample = sample, useFourPhaseCycle = false)
            }
            is PcParsedEnvironmentSettings.DayCycleSettings -> {
                val env = RegionEnvironment(parsed.dayCycle, parsed.dayLength, parsed.dayOffset)
                fromSample(
                    sample = env.sample(nowSeconds),
                    dayLengthSeconds = parsed.dayLength,
                    useFourPhaseCycle = true,
                )
            }
        }
    }
}

/**
 * Testable desktop contract for all EEP environment operations, implemented by [PcEepController]
 * for live sessions and by fakes in `SelfTest`.
 */
interface PcEepEnvironmentSession {
    val environmentSelection: StateFlow<PcEnvironmentSelection>
    val fixedSkyAssetId: StateFlow<Uuid?>
    val activePresetLabel: StateFlow<String>
    val inventoryState: InventoryState
    val parcelLocalId: Int?
    val parcelName: String?
    val regionName: String?
    val hasExtEnvironmentCap: Boolean
    val hasNewFileAgentInventoryCap: Boolean

    fun canSetEnvironment(): Boolean
    fun currentSample(nowSeconds: Double = System.currentTimeMillis() / 1000.0): EnvSample
    fun peekCachedSettings(assetId: Uuid): PcParsedEnvironmentSettings?
    fun setFixedEnvironment(sky: Sky, water: Water, sourceAssetId: Uuid? = null, presetLabel: String = "Custom"): Boolean
    fun clearFixedEnvironment(): Boolean
    fun applyQuickSkyPreset(preset: PcQuickSkyPreset): Boolean
    fun setPreviewDayCycle(dayCycle: Map<String, Any?>, dayLength: Double = 14400.0, scrubFraction: Double = 0.5): Boolean
    suspend fun applySettingsAssetLocally(assetId: Uuid, displayName: String? = null): PcParsedEnvironmentSettings?
    suspend fun saveSettingsAsset(name: String, settingsXml: String): PcEepUploadedAsset
    suspend fun applyEnvironmentToGrid(
        sky: Sky,
        water: Water,
        parcelLocalId: Int? = null,
        dayLength: Double = 14400.0,
        dayCycleOverride: Map<String, Any?>? = null,
        dayOffset: Double = 0.0,
    )
}

/** Internal lock-free local environment override snapshot sampled on the OpenGL render thread. */
private sealed interface PcLocalEnvironmentOverride {
    data class Fixed(val sample: EnvSample) : PcLocalEnvironmentOverride
    data class DayCycle(val environment: RegionEnvironment) : PcLocalEnvironmentOverride
}

/**
 * Desktop EEP environment controller layering fixed local environments, `ViewerAsset` Settings
 * fetching, `NewFileAgentInventory` Settings uploads, and `ExtEnvironment` parcel/region apply
 * over the pinned `linkpoint-base` [ViewerSession].
 *
 * Fixed local environments persist across region crossings and teleports until
 * [clearFixedEnvironment] is called (matching Android's `ViewerSession.setFixedEnvironment`).
 */
class PcEepController(
    private val session: ViewerSession,
    private val http: Http,
    scope: CoroutineScope,
    private val canSetEnvironmentCheck: () -> Boolean = { true },
    private val onNotice: (String) -> Unit = {},
) : PcEepEnvironmentSession {

    @Volatile
    private var localOverride: PcLocalEnvironmentOverride? = null

    private val _environmentSelection = MutableStateFlow(PcEnvironmentSelection.REGION)
    override val environmentSelection: StateFlow<PcEnvironmentSelection> = _environmentSelection

    private val _fixedSkyAssetId = MutableStateFlow<Uuid?>(null)
    override val fixedSkyAssetId: StateFlow<Uuid?> = _fixedSkyAssetId

    private val _activePresetLabel = MutableStateFlow(PcQuickSkyPreset.REGION.label)
    override val activePresetLabel: StateFlow<String> = _activePresetLabel

    val settingsAssets: PcSettingsAssetFetcher = PcSettingsAssetFetcher(
        http = http,
        scope = scope,
        capability = { session.capabilities.value["ViewerAsset"]?.takeIf { it.isNotBlank() } },
    )

    override val inventoryState: InventoryState
        get() = session.inventory.value

    override val parcelLocalId: Int?
        get() = session.parcel.value?.localId

    override val parcelName: String?
        get() = session.parcel.value?.name?.takeIf { it.isNotBlank() }

    override val regionName: String?
        get() = session.region.value?.name?.takeIf { it.isNotBlank() }

    override val hasExtEnvironmentCap: Boolean
        get() = !session.capabilities.value["ExtEnvironment"].isNullOrBlank()

    override val hasNewFileAgentInventoryCap: Boolean
        get() = !session.capabilities.value[PcNewFileAgentInventoryProtocol.CAP_NAME].isNullOrBlank()

    override fun canSetEnvironment(): Boolean = canSetEnvironmentCheck()

    /**
     * Lock-free render-thread environment override read for [SceneRenderer.sampleEnvironment].
     * Returns null when the region's shared environment is active.
     */
    fun sampleOverride(nowSeconds: Double): EnvSample? = when (val ov = localOverride) {
        null -> null
        is PcLocalEnvironmentOverride.Fixed -> ov.sample
        is PcLocalEnvironmentOverride.DayCycle -> ov.environment.sample(nowSeconds)
    }

    override fun currentSample(nowSeconds: Double): EnvSample =
        sampleOverride(nowSeconds) ?: session.environment.value.sample(nowSeconds)

    override fun peekCachedSettings(assetId: Uuid): PcParsedEnvironmentSettings? =
        settingsAssets.peek(assetId)

    override fun setFixedEnvironment(
        sky: Sky,
        water: Water,
        sourceAssetId: Uuid?,
        presetLabel: String,
    ): Boolean {
        if (!canSetEnvironment()) {
            onNotice(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            return false
        }
        val sample = EnvSample(sky, water, Env.skyState(sky), false)
        localOverride = PcLocalEnvironmentOverride.Fixed(sample)
        _environmentSelection.value = PcEnvironmentSelection.LOCAL
        _fixedSkyAssetId.value = sourceAssetId
        _activePresetLabel.value = presetLabel
        return true
    }

    override fun clearFixedEnvironment(): Boolean {
        if (!canSetEnvironment()) {
            onNotice(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            return false
        }
        localOverride = null
        _environmentSelection.value = PcEnvironmentSelection.REGION
        _fixedSkyAssetId.value = null
        _activePresetLabel.value = PcQuickSkyPreset.REGION.label
        return true
    }

    override fun applyQuickSkyPreset(preset: PcQuickSkyPreset): Boolean {
        if (preset.clearsFixedEnvironment) {
            return clearFixedEnvironment()
        }
        val sky = PcEnvironmentSerializer.buildPresetSky(preset) ?: return clearFixedEnvironment()
        return setFixedEnvironment(sky, Env.DEFAULT_WATER, sourceAssetId = null, presetLabel = preset.label)
    }

    override fun setPreviewDayCycle(
        dayCycle: Map<String, Any?>,
        dayLength: Double,
        scrubFraction: Double,
    ): Boolean {
        if (!canSetEnvironment()) {
            onNotice(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            return false
        }
        val safeLength = if (dayLength.isFinite() && dayLength > 0.0) dayLength else 14400.0
        val payload = PcEnvironmentSerializer.extEnvironmentPayload(dayCycle, dayLength = safeLength, dayOffset = 0.0)
        val parsed = RegionEnvironment.fromLlsd(payload) ?: return false
        val sample = parsed.sample(scrubFraction.coerceIn(0.0, 1.0) * safeLength)
        return setFixedEnvironment(sample.sky, sample.water, sourceAssetId = null, presetLabel = "Day Cycle Preview")
    }

    override suspend fun applySettingsAssetLocally(
        assetId: Uuid,
        displayName: String?,
    ): PcParsedEnvironmentSettings? {
        if (!canSetEnvironment()) {
            onNotice(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            return null
        }
        val parsed = settingsAssets.fetch(assetId)
        if (!canSetEnvironment()) {
            onNotice(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            return null
        }
        val current = currentSample()
        val label = displayName?.takeIf { it.isNotBlank() } ?: parsed.name
        when (parsed) {
            is PcParsedEnvironmentSettings.SkySettings -> {
                setFixedEnvironment(parsed.sky, current.water, sourceAssetId = assetId, presetLabel = label)
            }
            is PcParsedEnvironmentSettings.WaterSettings -> {
                setFixedEnvironment(current.sky, parsed.water, sourceAssetId = assetId, presetLabel = label)
            }
            is PcParsedEnvironmentSettings.DayCycleSettings -> {
                val localDay = RegionEnvironment(parsed.dayCycle, parsed.dayLength, parsed.dayOffset)
                localOverride = PcLocalEnvironmentOverride.DayCycle(localDay)
                _environmentSelection.value = PcEnvironmentSelection.LOCAL
                _fixedSkyAssetId.value = assetId
                _activePresetLabel.value = label
            }
        }
        return parsed
    }

    override suspend fun saveSettingsAsset(name: String, settingsXml: String): PcEepUploadedAsset {
        if (session.state.value != ConnectionState.CONNECTED) {
            throw IOException("Not connected to a region")
        }
        val capUrl = session.capabilities.value[PcNewFileAgentInventoryProtocol.CAP_NAME]
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("This region does not advertise NewFileAgentInventory")
        val spec = PcUploadVerbSpec(
            assetType = "settings",
            inventoryType = "settings",
            defaultFolderType = PcEepInventoryHelper.ASSET_TYPE_SETTINGS,
            expectedUploadCostLinden = 0,
        )
        val folderId = PcNewFileAgentInventoryProtocol.resolveFolderId(
            inventory = session.inventory.value,
            targetFolderId = null,
            defaultFolderType = PcEepInventoryHelper.ASSET_TYPE_SETTINGS,
        )
        val cleanName = PcUploadTriggerPlan.cleanName(name.ifBlank { "Linkpoint EEP" })
        val step1Xml = PcNewFileAgentInventoryProtocol.buildRequestXml(
            spec = spec,
            name = cleanName,
            description = "EEP Environment Settings",
            folderId = folderId,
            nextOwnerMask = 0x7FFFFFFF,
        )
        val step1Resp = http.post(
            url = capUrl,
            body = step1Xml.encodeToByteArray(),
            contentType = PcNewFileAgentInventoryProtocol.LLSD_CONTENT_TYPE,
            headers = mapOf("Accept" to PcNewFileAgentInventoryProtocol.LLSD_CONTENT_TYPE),
            timeoutMs = PcNewFileAgentInventoryProtocol.UPLOAD_TIMEOUT_MS,
        )
        if (!step1Resp.ok) {
            throw IOException("Settings upload quote failed (HTTP ${step1Resp.status})")
        }
        val uploaderUrl = PcNewFileAgentInventoryProtocol.parseUploaderUrl(step1Resp.body)
        val step2Resp = http.post(
            url = uploaderUrl,
            body = settingsXml.encodeToByteArray(),
            contentType = PcNewFileAgentInventoryProtocol.LLSD_CONTENT_TYPE,
            headers = mapOf("Accept" to PcNewFileAgentInventoryProtocol.LLSD_CONTENT_TYPE),
            timeoutMs = PcNewFileAgentInventoryProtocol.UPLOAD_TIMEOUT_MS,
        )
        if (!step2Resp.ok) {
            throw IOException("Settings asset upload failed (HTTP ${step2Resp.status})")
        }
        val completedAsset = PcNewFileAgentInventoryProtocol.parseCompletedAssetId(step2Resp.body)
        val assetUuid = Uuid.fromString(completedAsset.toString())
        val parsedMap = runCatching { Llsd.parseXml(step2Resp.body) as? Map<*, *> }.getOrNull()
        val rawItem = parsedMap?.get("new_inventory_item") ?: parsedMap?.get("item_id")
        val itemUuid = when (rawItem) {
            is Uuid -> rawItem
            is String -> runCatching { Uuid.fromString(rawItem.trim()) }.getOrNull() ?: Uuid.ZERO
            else -> Uuid.ZERO
        }
        return PcEepUploadedAsset(assetId = assetUuid, inventoryItemId = itemUuid, folderId = folderId)
    }

    override suspend fun applyEnvironmentToGrid(
        sky: Sky,
        water: Water,
        parcelLocalId: Int?,
        dayLength: Double,
        dayCycleOverride: Map<String, Any?>?,
        dayOffset: Double,
    ) {
        if (session.state.value != ConnectionState.CONNECTED) {
            throw IOException("Not connected to a region")
        }
        val cap = session.capabilities.value["ExtEnvironment"]?.takeIf { it.isNotBlank() }
            ?: throw IOException("This region does not advertise ExtEnvironment")
        val targetUrl = PcEnvironmentSerializer.environmentUrl(cap, parcelLocalId)
        val dayCycle = dayCycleOverride ?: PcEnvironmentSerializer.singleFrameDayCycle(sky, water)
        val payload = PcEnvironmentSerializer.extEnvironmentPayload(
            dayCycle = dayCycle,
            dayLength = dayLength,
            dayOffset = dayOffset,
        )
        val xmlBytes = PcEnvironmentSerializer.toSettingsAssetXml(payload).encodeToByteArray()
        val resp = http.request(
            method = "PUT",
            url = targetUrl,
            body = xmlBytes,
            contentType = "application/llsd+xml",
            headers = mapOf("Accept" to "application/llsd+xml"),
            timeoutMs = 30_000,
        )
        if (!resp.ok) {
            val scopeLabel = if (parcelLocalId != null) "Parcel" else "Region"
            val detail = when (resp.status) {
                401, 403 -> if (parcelLocalId != null) {
                    "$scopeLabel EEP update denied (HTTP ${resp.status}): parcel environment rights required"
                } else {
                    "$scopeLabel EEP update denied (HTTP ${resp.status}): estate manager rights required"
                }
                404 -> "$scopeLabel EEP update failed (HTTP 404): ExtEnvironment endpoint not found"
                else -> "$scopeLabel EEP update failed (HTTP ${resp.status})"
            }
            throw IOException(detail)
        }
        // Mirror Android: clearing local fixed override returns to the newly updated shared environment.
        localOverride = null
        _environmentSelection.value = PcEnvironmentSelection.REGION
        _fixedSkyAssetId.value = null
        _activePresetLabel.value = PcQuickSkyPreset.REGION.label
        onNotice(if (parcelLocalId != null) "Applied EEP environment to parcel" else "Applied EEP environment to region")
    }

    fun resetForLogout() {
        localOverride = null
        _environmentSelection.value = PcEnvironmentSelection.REGION
        _fixedSkyAssetId.value = null
        _activePresetLabel.value = PcQuickSkyPreset.REGION.label
        settingsAssets.clear()
    }
}
