package app.linkpoint.pc

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Export mode controlling whether desktop-only keys and feature stores are included. */
enum class PcBackupExportMode(val displayName: String) {
    /** Exports shared Android keys, PC-only keys, and validated desktop feature store payloads. */
    FULL_DESKTOP("Full Desktop Backup"),

    /** Exports strictly keys allowlisted by Android `PrefsKeyRegistry` for fail-closed mobile import. */
    ANDROID_COMPATIBLE("Android-Compatible Export"),
}

/** Parsed, validated representation of a versioned Linkpoint settings backup JSON document. */
data class PcSettingsBackupDocument(
    val schemaVersion: Int,
    val exportedAtUtc: String,
    val appVersion: String,
    val categories: Map<PcSettingsCategory, Map<String, PcTypedPrefValue>>,
    val desktopStores: Map<PcDesktopStoreId, Map<String, String>> = emptyMap(),
    val skippedAndroidOnlyKeys: Map<PcSettingsCategory, List<String>> = emptyMap(),
) {
    /** Total number of PC-applicable preference entries across all categories. */
    val totalPcEntryCount: Int
        get() = categories.values.sumOf { entries ->
            entries.keys.count { PcSettingsKeyRegistry.resolve(it)?.supportedOnPc == true }
        }

    /** Total number of desktop store files carried in [desktopStores]. */
    val totalDesktopStoreFileCount: Int
        get() = desktopStores.values.sumOf { it.size }

    /** Total number of Android-only keys that will be skipped on PC restore. */
    val totalSkippedAndroidOnlyCount: Int
        get() = skippedAndroidOnlyKeys.values.sumOf { it.size }

    /** Applicable PC entry count (AppConfig keys + desktop store files) for [category]. */
    fun applicableCountFor(category: PcSettingsCategory): Int {
        val prefCount = categories[category]?.keys?.count {
            PcSettingsKeyRegistry.resolve(it)?.supportedOnPc == true
        } ?: 0
        val storeCount = PcDesktopStoreId.storesFor(category).sumOf { desktopStores[it]?.size ?: 0 }
        return prefCount + storeCount
    }

    /** Categories that have at least one applicable PC entry or desktop store file. */
    fun nonEmptyCategories(): Set<PcSettingsCategory> =
        PcSettingsCategory.entries.filterTo(LinkedHashSet()) { cat ->
            applicableCountFor(cat) > 0 || (categories[cat]?.isNotEmpty() == true)
        }
}

/** Fail-closed error codes returned by [PcSettingsBackupCodec]. */
enum class PcSettingsBackupError {
    FILE_TOO_LARGE,
    MALFORMED_JSON,
    UNSUPPORTED_SCHEMA_VERSION,
    MISSING_CATEGORIES,
    UNKNOWN_CATEGORY,
    UNKNOWN_OR_FORBIDDEN_KEY,
    TYPE_MISMATCH,
    INVALID_DESKTOP_STORE,
}

/** Result of decoding and validating a settings backup document. */
sealed class PcSettingsBackupParseResult {
    data class Success(val document: PcSettingsBackupDocument) : PcSettingsBackupParseResult()

    data class Failure(
        val error: PcSettingsBackupError,
        val detail: String,
    ) : PcSettingsBackupParseResult()
}

/**
 * Clean-room JSON codec for Linkpoint PC settings backup files using `kotlinx.serialization.json`.
 *
 * Matches Linkpoint Android's `SettingsBackupCodec` (`schemaVersion` 1, typed `{type, value}`
 * entries, 2 MiB maximum file size, fail-closed validation) while adding an optional validated
 * `desktopStores` object for Full Desktop Backup mode.
 */
object PcSettingsBackupCodec {
    const val CURRENT_SCHEMA_VERSION: Int = 1
    const val MAX_BACKUP_FILE_BYTES: Long = 2L * 1024L * 1024L

    private const val FIELD_SCHEMA_VERSION = "schemaVersion"
    private const val FIELD_EXPORTED_AT_UTC = "exportedAtUtc"
    private const val FIELD_APP_VERSION = "appVersion"
    private const val FIELD_CATEGORIES = "categories"
    private const val FIELD_DESKTOP_STORES = "desktopStores"
    private const val FIELD_TYPE = "type"
    private const val FIELD_VALUE = "value"

    @OptIn(ExperimentalSerializationApi::class)
    private val backupJson = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
        encodeDefaults = true
    }

    @Serializable
    private data class TypedPrefEntryDto(
        val type: String,
        val value: JsonPrimitive,
    )

    @Serializable
    private data class AndroidCompatibleEnvelopeDto(
        val schemaVersion: Int,
        val exportedAtUtc: String,
        val appVersion: String,
        val categories: Map<String, Map<String, TypedPrefEntryDto>>,
    )

    @Serializable
    private data class FullDesktopEnvelopeDto(
        val schemaVersion: Int,
        val exportedAtUtc: String,
        val appVersion: String,
        val categories: Map<String, Map<String, TypedPrefEntryDto>>,
        val desktopStores: Map<String, Map<String, String>>,
    )

    private val FILE_NAME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(ZoneOffset.UTC)

    /** Builds the default export filename (`linkpoint-settings-YYYYMMDD-HHMM.json`, UTC). */
    fun defaultBackupFileName(now: Instant = Instant.now()): String =
        "linkpoint-settings-${FILE_NAME_FORMATTER.format(now)}.json"

    /**
     * Encodes [document] into pretty-printed `schemaVersion` 1 JSON.
     *
     * In [PcBackupExportMode.ANDROID_COMPATIBLE], only Android-allowlisted keys are emitted and
     * `desktopStores` is omitted so Android's fail-closed `SettingsBackupCodec.decode` accepts
     * the file without rejection.
     */
    fun encode(
        document: PcSettingsBackupDocument,
        mode: PcBackupExportMode = PcBackupExportMode.FULL_DESKTOP,
    ): String {
        require(document.schemaVersion == CURRENT_SCHEMA_VERSION) {
            "Unsupported schemaVersion ${document.schemaVersion}"
        }
        val categoriesMap = LinkedHashMap<String, Map<String, TypedPrefEntryDto>>()
        for (category in PcSettingsCategory.entries) {
            val entries = document.categories[category] ?: continue
            val catMap = LinkedHashMap<String, TypedPrefEntryDto>()
            for (key in entries.keys.sorted()) {
                val resolved = if (mode == PcBackupExportMode.ANDROID_COMPATIBLE) {
                    PcSettingsKeyRegistry.resolveAndroidOnly(key) ?: continue
                } else {
                    PcSettingsKeyRegistry.resolve(key)
                        ?: throw IllegalArgumentException("Key '$key' is not allowlisted for settings export")
                }
                require(resolved.category == category) {
                    "Key '$key' belongs to ${resolved.category.wireKey}, not ${category.wireKey}"
                }
                val typed = entries.getValue(key)
                require(typed.type == resolved.valueType) {
                    "Key '$key' expects ${resolved.valueType.wireName}, got ${typed.type.wireName}"
                }
                val primitive = when (typed) {
                    is PcTypedPrefValue.StringVal -> JsonPrimitive(typed.value)
                    is PcTypedPrefValue.BooleanVal -> JsonPrimitive(typed.value)
                    is PcTypedPrefValue.IntVal -> JsonPrimitive(typed.value)
                    is PcTypedPrefValue.LongVal -> JsonPrimitive(typed.value)
                    is PcTypedPrefValue.FloatVal -> {
                        require(typed.value.isFinite()) { "Key '$key' has non-finite float value" }
                        JsonPrimitive(typed.value.toDouble())
                    }
                }
                catMap[key] = TypedPrefEntryDto(type = typed.type.wireName, value = primitive)
            }
            categoriesMap[category.wireKey] = catMap
        }

        if (mode == PcBackupExportMode.ANDROID_COMPATIBLE) {
            return backupJson.encodeToString(
                AndroidCompatibleEnvelopeDto.serializer(),
                AndroidCompatibleEnvelopeDto(
                    schemaVersion = document.schemaVersion,
                    exportedAtUtc = document.exportedAtUtc,
                    appVersion = document.appVersion,
                    categories = categoriesMap,
                ),
            )
        }

        val storesMap = LinkedHashMap<String, Map<String, String>>()
        for (storeId in PcDesktopStoreId.entries) {
            val files = document.desktopStores[storeId] ?: continue
            if (files.isEmpty()) continue
            val safeFiles = LinkedHashMap<String, String>()
            for (fileName in files.keys.sorted()) {
                require(storeId.acceptsFileName(fileName)) {
                    "Unsafe or invalid store filename '$fileName' for ${storeId.wireKey}"
                }
                safeFiles[fileName] = files.getValue(fileName)
            }
            if (safeFiles.isNotEmpty()) {
                storesMap[storeId.wireKey] = safeFiles
            }
        }

        return backupJson.encodeToString(
            FullDesktopEnvelopeDto.serializer(),
            FullDesktopEnvelopeDto(
                schemaVersion = document.schemaVersion,
                exportedAtUtc = document.exportedAtUtc,
                appVersion = document.appVersion,
                categories = categoriesMap,
                desktopStores = storesMap,
            ),
        )
    }

    /** Reads [file] with an upfront 2 MiB size check before parsing UTF-8/JSON. */
    fun decodeFile(file: File): PcSettingsBackupParseResult {
        if (!file.isFile) {
            return PcSettingsBackupParseResult.Failure(
                error = PcSettingsBackupError.MALFORMED_JSON,
                detail = "Backup file does not exist or is not a regular file",
            )
        }
        val length = runCatching { file.length() }.getOrDefault(-1L)
        if (length > MAX_BACKUP_FILE_BYTES) {
            return PcSettingsBackupParseResult.Failure(
                error = PcSettingsBackupError.FILE_TOO_LARGE,
                detail = "Backup file exceeds the 2 MiB limit ($length bytes)",
            )
        }
        val bytes = runCatching { file.readBytes() }.getOrElse { ex ->
            return PcSettingsBackupParseResult.Failure(
                error = PcSettingsBackupError.MALFORMED_JSON,
                detail = "Could not read backup file: ${ex.message ?: "I/O error"}",
            )
        }
        return decodeBytes(bytes)
    }

    /** Validates size <= 2 MiB before UTF-8 decoding and fail-closed JSON parsing. */
    fun decodeBytes(bytes: ByteArray): PcSettingsBackupParseResult {
        if (bytes.size.toLong() > MAX_BACKUP_FILE_BYTES) {
            return PcSettingsBackupParseResult.Failure(
                error = PcSettingsBackupError.FILE_TOO_LARGE,
                detail = "Backup payload exceeds the 2 MiB limit (${bytes.size} bytes)",
            )
        }
        return decode(bytes.toString(Charsets.UTF_8))
    }

    /**
     * Parses and fail-closed validates a JSON backup string.
     * Rejects oversized strings (> 2 MiB UTF-8), malformed JSON, unsupported `schemaVersion`,
     * unknown categories, excluded/unknown keys, type mismatches, and invalid `desktopStores`.
     */
    fun decode(rawJson: String): PcSettingsBackupParseResult {
        val utf8Bytes = rawJson.toByteArray(Charsets.UTF_8)
        if (utf8Bytes.size.toLong() > MAX_BACKUP_FILE_BYTES) {
            return PcSettingsBackupParseResult.Failure(
                error = PcSettingsBackupError.FILE_TOO_LARGE,
                detail = "Backup JSON exceeds the 2 MiB limit (${utf8Bytes.size} bytes)",
            )
        }
        if (rawJson.isBlank()) {
            return PcSettingsBackupParseResult.Failure(
                error = PcSettingsBackupError.MALFORMED_JSON,
                detail = "Backup file is empty",
            )
        }
        val rootElement = try {
            backupJson.parseToJsonElement(rawJson)
        } catch (e: SerializationException) {
            return PcSettingsBackupParseResult.Failure(
                error = PcSettingsBackupError.MALFORMED_JSON,
                detail = e.message ?: "Invalid JSON syntax",
            )
        } catch (e: IllegalArgumentException) {
            return PcSettingsBackupParseResult.Failure(
                error = PcSettingsBackupError.MALFORMED_JSON,
                detail = e.message ?: "Invalid JSON syntax",
            )
        }
        val root = rootElement as? JsonObject
            ?: return PcSettingsBackupParseResult.Failure(
                error = PcSettingsBackupError.MALFORMED_JSON,
                detail = "Backup JSON root must be a JSON object",
            )

        val schemaVersion = parseStrictInt(root[FIELD_SCHEMA_VERSION])
            ?: return PcSettingsBackupParseResult.Failure(
                error = PcSettingsBackupError.UNSUPPORTED_SCHEMA_VERSION,
                detail = "Missing or non-integer schemaVersion",
            )
        if (schemaVersion < 1 || schemaVersion > CURRENT_SCHEMA_VERSION) {
            return PcSettingsBackupParseResult.Failure(
                error = PcSettingsBackupError.UNSUPPORTED_SCHEMA_VERSION,
                detail = "Unsupported schemaVersion $schemaVersion (supported: 1..$CURRENT_SCHEMA_VERSION)",
            )
        }

        val exportedAtUtc = (root[FIELD_EXPORTED_AT_UTC] as? JsonPrimitive)
            ?.takeIf { it !is JsonNull }
            ?.content
            ?.trim()
            ?: ""
        val appVersion = (root[FIELD_APP_VERSION] as? JsonPrimitive)
            ?.takeIf { it !is JsonNull }
            ?.content
            ?.trim()
            ?: ""

        val categoriesObj = root[FIELD_CATEGORIES] as? JsonObject
            ?: return PcSettingsBackupParseResult.Failure(
                error = PcSettingsBackupError.MISSING_CATEGORIES,
                detail = "Backup JSON is missing the 'categories' object",
            )

        val parsedCategories = LinkedHashMap<PcSettingsCategory, Map<String, PcTypedPrefValue>>()
        val skippedByCategory = LinkedHashMap<PcSettingsCategory, MutableList<String>>()
        for ((catKey, catElem) in categoriesObj) {
            val category = PcSettingsCategory.fromWireKey(catKey)
                ?: return PcSettingsBackupParseResult.Failure(
                    error = PcSettingsBackupError.UNKNOWN_CATEGORY,
                    detail = "Unknown settings category '$catKey'",
                )
            val catObj = catElem as? JsonObject
                ?: return PcSettingsBackupParseResult.Failure(
                    error = PcSettingsBackupError.MALFORMED_JSON,
                    detail = "Category '$catKey' must be a JSON object",
                )

            val entries = LinkedHashMap<String, PcTypedPrefValue>()
            for ((prefKey, entryElem) in catObj) {
                val resolved = PcSettingsKeyRegistry.resolve(prefKey)
                    ?: return PcSettingsBackupParseResult.Failure(
                        error = PcSettingsBackupError.UNKNOWN_OR_FORBIDDEN_KEY,
                        detail = "Key '$prefKey' is unknown or forbidden from settings backup",
                    )
                if (resolved.category != category) {
                    return PcSettingsBackupParseResult.Failure(
                        error = PcSettingsBackupError.UNKNOWN_OR_FORBIDDEN_KEY,
                        detail = "Key '$prefKey' is not allowed in category '${category.wireKey}'",
                    )
                }
                val entryObj = entryElem as? JsonObject
                    ?: return PcSettingsBackupParseResult.Failure(
                        error = PcSettingsBackupError.TYPE_MISMATCH,
                        detail = "Entry '$prefKey' must be a typed {type, value} object",
                    )
                val declaredTypeRaw = (entryObj[FIELD_TYPE] as? JsonPrimitive)
                    ?.takeIf { it !is JsonNull }
                    ?.content
                    ?: ""
                val declaredType = PcPrefValueType.fromWireName(declaredTypeRaw)
                if (declaredType != resolved.valueType) {
                    return PcSettingsBackupParseResult.Failure(
                        error = PcSettingsBackupError.TYPE_MISMATCH,
                        detail = "Key '$prefKey' expects type '${resolved.valueType.wireName}'",
                    )
                }
                val valueElem = entryObj[FIELD_VALUE]
                if (valueElem == null || valueElem is JsonNull) {
                    return PcSettingsBackupParseResult.Failure(
                        error = PcSettingsBackupError.TYPE_MISMATCH,
                        detail = "Key '$prefKey' is missing a non-null value",
                    )
                }
                val typedValue = decodeTypedValue(valueElem, resolved.valueType)
                    ?: return PcSettingsBackupParseResult.Failure(
                        error = PcSettingsBackupError.TYPE_MISMATCH,
                        detail = "Key '$prefKey' has an invalid ${resolved.valueType.wireName} value",
                    )
                entries[prefKey] = typedValue
                if (!resolved.supportedOnPc) {
                    skippedByCategory.getOrPut(category) { mutableListOf() }.add(prefKey)
                }
            }
            parsedCategories[category] = entries
        }

        val parsedDesktopStores = LinkedHashMap<PcDesktopStoreId, Map<String, String>>()
        val storesElem = root[FIELD_DESKTOP_STORES]
        if (storesElem != null && storesElem !is JsonNull) {
            val storesObj = storesElem as? JsonObject
                ?: return PcSettingsBackupParseResult.Failure(
                    error = PcSettingsBackupError.INVALID_DESKTOP_STORE,
                    detail = "'desktopStores' must be a JSON object",
                )
            for ((storeKey, storeVal) in storesObj) {
                val storeId = PcDesktopStoreId.fromWireKey(storeKey)
                    ?: return PcSettingsBackupParseResult.Failure(
                        error = PcSettingsBackupError.INVALID_DESKTOP_STORE,
                        detail = "Unknown desktop store '$storeKey'",
                    )
                val filesObj = storeVal as? JsonObject
                    ?: return PcSettingsBackupParseResult.Failure(
                        error = PcSettingsBackupError.INVALID_DESKTOP_STORE,
                        detail = "Desktop store '$storeKey' must map filenames to string payloads",
                    )
                val fileMap = LinkedHashMap<String, String>()
                for ((fileName, contentElem) in filesObj) {
                    if (!storeId.acceptsFileName(fileName)) {
                        return PcSettingsBackupParseResult.Failure(
                            error = PcSettingsBackupError.INVALID_DESKTOP_STORE,
                            detail = "Invalid or unsafe filename '$fileName' in desktop store '$storeKey'",
                        )
                    }
                    val contentPrim = (contentElem as? JsonPrimitive)?.takeIf { it.isString }
                        ?: return PcSettingsBackupParseResult.Failure(
                            error = PcSettingsBackupError.INVALID_DESKTOP_STORE,
                            detail = "Desktop store file '$fileName' must have a string payload",
                        )
                    fileMap[fileName] = contentPrim.content
                }
                parsedDesktopStores[storeId] = fileMap
            }
        }

        val immutableSkipped = skippedByCategory.mapValues { (_, list) -> list.sorted() }
        return PcSettingsBackupParseResult.Success(
            PcSettingsBackupDocument(
                schemaVersion = schemaVersion,
                exportedAtUtc = exportedAtUtc,
                appVersion = appVersion,
                categories = parsedCategories,
                desktopStores = parsedDesktopStores,
                skippedAndroidOnlyKeys = immutableSkipped,
            ),
        )
    }

    private fun decodeTypedValue(raw: JsonElement, expectedType: PcPrefValueType): PcTypedPrefValue? = when (expectedType) {
        PcPrefValueType.STRING -> (raw as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.let { PcTypedPrefValue.StringVal(it.content) }

        PcPrefValueType.BOOLEAN -> parseStrictBoolean(raw)?.let { PcTypedPrefValue.BooleanVal(it) }
        PcPrefValueType.INT -> parseStrictInt(raw)?.let { PcTypedPrefValue.IntVal(it) }
        PcPrefValueType.LONG -> parseStrictLong(raw)?.let { PcTypedPrefValue.LongVal(it) }
        PcPrefValueType.FLOAT -> parseFiniteFloat(raw)?.let { PcTypedPrefValue.FloatVal(it) }
    }

    private fun parseStrictBoolean(raw: JsonElement?): Boolean? {
        val primitive = raw as? JsonPrimitive ?: return null
        if (primitive.isString || primitive is JsonNull) return null
        return when (primitive.content) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    private fun parseStrictInt(raw: JsonElement?): Int? {
        val primitive = raw as? JsonPrimitive ?: return null
        if (primitive.isString || primitive is JsonNull) return null
        val longVal = primitive.content.toLongOrNull() ?: return null
        return if (longVal in Int.MIN_VALUE..Int.MAX_VALUE) longVal.toInt() else null
    }

    private fun parseStrictLong(raw: JsonElement?): Long? {
        val primitive = raw as? JsonPrimitive ?: return null
        if (primitive.isString || primitive is JsonNull) return null
        return primitive.content.toLongOrNull()
    }

    private fun parseFiniteFloat(raw: JsonElement?): Float? {
        val primitive = raw as? JsonPrimitive ?: return null
        if (primitive.isString || primitive is JsonNull) return null
        if (primitive.content == "true" || primitive.content == "false") return null
        val number = primitive.doubleOrNull ?: return null
        val f = number.toFloat()
        return if (f.isFinite()) f else null
    }
}
