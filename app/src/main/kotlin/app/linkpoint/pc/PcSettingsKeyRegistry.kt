package app.linkpoint.pc

import java.io.File
import kotlin.math.roundToInt

/**
 * Six canonical settings categories for backup, selective restore, and scoped reset,
 * matching Linkpoint Android's `SettingsCategory` wire keys exactly.
 */
enum class PcSettingsCategory(
    val wireKey: String,
    val displayName: String,
    val summary: String,
) {
    APPEARANCE_UI(
        wireKey = "appearance_ui",
        displayName = "Appearance & UI",
        summary = "Theme palette, layout pack, custom theme, CRT/glass effects, docked layout, and exit guard.",
    ),
    GRAPHICS_PHOTOTOOLS(
        wireKey = "graphics_phototools",
        displayName = "Graphics & Phototools",
        summary = "Quality presets, draw distance, LOD, shadows, glow, animesh, phototools, and camera presets.",
    ),
    CONTROLS_AUDIO(
        wireKey = "controls_audio",
        displayName = "Controls & Audio",
        summary = "Audio mixer, parcel music/media, movement, gamepad, keyboard bindings, and chat commands.",
    ),
    GRIDS_NAVIGATION(
        wireKey = "grids_navigation",
        displayName = "Grids & Navigation",
        summary = "Last grid, start location, custom grid URL, and saved login profiles (never passwords).",
    ),
    SOCIAL_AO(
        wireKey = "social_ao",
        displayName = "Social & AO",
        summary = "Chat logs, presence messages, in-app alerts, AO profiles, omnifilter rules, and asset blacklist.",
    ),
    ADVANCED_STORAGE(
        wireKey = "advanced_storage",
        displayName = "Advanced & Storage",
        summary = "Disk cache limits and buckets, automation macros, text-only mode, and diagnostic settings.",
    ),
    ;

    companion object {
        private val byWireKeyMap = entries.associateBy { it.wireKey }

        fun fromWireKey(wireKey: String?): PcSettingsCategory? = wireKey?.let { byWireKeyMap[it] }
    }
}

/** Primitive preference value types matching Android's `PrefValueType` wire names. */
enum class PcPrefValueType(val wireName: String) {
    STRING("string"),
    BOOLEAN("boolean"),
    INT("int"),
    LONG("long"),
    FLOAT("float"),
    ;

    companion object {
        private val byWireNameMap = entries.associateBy { it.wireName }

        fun fromWireName(name: String?): PcPrefValueType? = name?.let { byWireNameMap[it] }
    }
}

/** Strongly-typed preference value carried in backup JSON documents and rollback snapshots. */
sealed class PcTypedPrefValue {
    abstract val type: PcPrefValueType

    data class StringVal(val value: String) : PcTypedPrefValue() {
        override val type: PcPrefValueType = PcPrefValueType.STRING
    }

    data class BooleanVal(val value: Boolean) : PcTypedPrefValue() {
        override val type: PcPrefValueType = PcPrefValueType.BOOLEAN
    }

    data class IntVal(val value: Int) : PcTypedPrefValue() {
        override val type: PcPrefValueType = PcPrefValueType.INT
    }

    data class LongVal(val value: Long) : PcTypedPrefValue() {
        override val type: PcPrefValueType = PcPrefValueType.LONG
    }

    data class FloatVal(val value: Float) : PcTypedPrefValue() {
        override val type: PcPrefValueType = PcPrefValueType.FLOAT
    }
}

/** Resolved allowlist specification for a preference key. */
data class PcResolvedPrefKey(
    val key: String,
    val category: PcSettingsCategory,
    val valueType: PcPrefValueType,
    val androidAllowlisted: Boolean,
    val supportedOnPc: Boolean,
)

/**
 * Registered desktop feature stores persisted alongside [AppConfig] in [AppDataPaths.dataDir].
 * Each store maps to one canonical [PcSettingsCategory] and enforces strict leaf-filename validation.
 */
enum class PcDesktopStoreId(
    val wireKey: String,
    val category: PcSettingsCategory,
    val displayName: String,
) {
    PHOTO_SETTINGS("photo_settings", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, "PhotoTools"),
    CAMERA_PRESETS("camera_presets", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, "Camera Presets"),
    CONTROLS("controls", PcSettingsCategory.CONTROLS_AUDIO, "Controls & Keybindings"),
    CMDLINE("cmdline", PcSettingsCategory.CONTROLS_AUDIO, "Chat Command Line"),
    OMNIFILTER("omnifilter", PcSettingsCategory.SOCIAL_AO, "Omnifilter Rules"),
    ASSET_BLACKLIST("asset_blacklist", PcSettingsCategory.SOCIAL_AO, "Asset Blacklist"),
    MACROS("macros", PcSettingsCategory.ADVANCED_STORAGE, "Automation Macros"),
    TEXT_MODE("text_mode", PcSettingsCategory.ADVANCED_STORAGE, "Text-Only Mode"),
    ;

    /** Returns true when [fileName] is a safe leaf file belonging to this store. */
    fun acceptsFileName(fileName: String): Boolean {
        if (!PcSettingsKeyRegistry.isSafeLeafFileName(fileName)) return false
        val lower = fileName.lowercase()
        if (PcSettingsKeyRegistry.isExcludedStoreFileName(lower)) return false
        return when (this) {
            PHOTO_SETTINGS -> lower.startsWith("photo-settings-") && lower.endsWith(".properties")
            CAMERA_PRESETS -> lower == CameraPresetStore.SETTINGS_FILE_NAME.lowercase()
            CONTROLS -> lower.startsWith(PcControlsStore.FILE_PREFIX) && lower.endsWith(PcControlsStore.FILE_SUFFIX)
            CMDLINE -> lower.startsWith(CmdLineStore.FILE_PREFIX) && lower.endsWith(CmdLineStore.FILE_SUFFIX)
            OMNIFILTER -> lower.startsWith(OmnifilterStore.FILE_PREFIX) && lower.endsWith(OmnifilterStore.FILE_SUFFIX)
            ASSET_BLACKLIST -> lower.startsWith("asset-blacklist-") && lower.endsWith(".txt")
            MACROS -> lower == MacroStore.SETTINGS_FILE_NAME.lowercase() || lower.endsWith(".macro")
            TEXT_MODE -> lower == TextModeStore.SETTINGS_FILE_NAME.lowercase()
        }
    }

    /** Discovers all existing store files in [dataDir] belonging to this store. */
    fun discoverFiles(dataDir: File): List<File> {
        val children = runCatching { dataDir.listFiles()?.toList() }.getOrNull().orEmpty()
        val matched = LinkedHashMap<String, File>()
        for (child in children) {
            if (child.isFile && acceptsFileName(child.name)) {
                matched[child.name] = child
            }
        }
        if (this == MACROS) {
            val macroSettings = MacroStore.loadSettings(dataDir)
            val scriptFile = MacroStore.scriptFile(macroSettings, dataDir)
            val leaf = scriptFile.name
            if (scriptFile.isFile &&
                PcSettingsKeyRegistry.isSafeLeafFileName(leaf) &&
                !PcSettingsKeyRegistry.isExcludedStoreFileName(leaf.lowercase())
            ) {
                matched[leaf] = scriptFile
            }
        }
        return matched.values.sortedBy { it.name }
    }

    companion object {
        private val byWireKeyMap = entries.associateBy { it.wireKey }

        fun fromWireKey(wireKey: String?): PcDesktopStoreId? = wireKey?.let { byWireKeyMap[it] }

        fun storesFor(category: PcSettingsCategory): List<PcDesktopStoreId> =
            entries.filter { it.category == category }
    }
}

/** Specification of a single [AppConfig] field exposed to backup, import, and scoped reset. */
data class PcConfigKeyBinding(
    val key: String,
    val category: PcSettingsCategory,
    val valueType: PcPrefValueType,
    val androidAllowlisted: Boolean,
    val read: (AppConfig) -> PcTypedPrefValue?,
    val apply: (AppConfig, PcTypedPrefValue) -> AppConfig,
    val reset: (AppConfig, AppConfig) -> AppConfig,
)

private data class AndroidKeySpec(
    val key: String,
    val category: PcSettingsCategory,
    val valueType: PcPrefValueType,
)

private data class PrefixKeySpec(
    val prefix: String,
    val category: PcSettingsCategory,
    val valueType: PcPrefValueType,
    val androidAllowlisted: Boolean,
    val supportedOnPc: Boolean,
)

/**
 * Explicit allowlist and mapping registry bridging Linkpoint PC [AppConfig] + desktop stores
 * with Linkpoint Android's `PrefsKeyRegistry` (`schemaVersion` 1).
 *
 * Security exclusion invariant: `deviceId`, `device`, `PcMfaTokenStore` files, passwords,
 * `tosAcceptedGrids` / `tos_accepted_*`, `updateLastCheckMs`, `updateSkippedTag`,
 * `updatePendingVersion`, `updateAttempts`, `bugPromptAcknowledgedIds`, `bugGitHubSentIds`,
 * and security-critical trust/remote-control keys (`rlva_*`, `lovense_*`, `mcp_*`,
 * `biometric_*`, `linden_spend_guardrails_*`) are strictly excluded and never exported,
 * overwritten, or reset.
 */
object PcSettingsKeyRegistry {
    /** Exact keys that must NEVER be exported, overwritten, or reset. */
    val EXCLUDED_EXACT_KEYS: Set<String> = setOf(
        // Desktop & Android device-bound identifiers
        "deviceId",
        "device",
        // Passwords & MFA / token secrets
        "password",
        "mfaHash",
        "local_grid_access_code",
        "mcp_bearer_token",
        "mcp_relay_token",
        "external_routine_trigger_token",
        // ToS compliance, update bookkeeping, crash prompt bookkeeping
        "tosAcceptedGrids",
        "updateLastCheckMs",
        "update_last_check_ms",
        "updateSkippedTag",
        "update_skipped_tag",
        "updatePendingVersion",
        "updateAttempts",
        "bugPromptAcknowledgedIds",
        "bugGitHubSentIds",
        "bug_unacknowledged_crash_id",
        "bug_last_exit_ts",
        // Security-critical trust, auth, remote-control, and diagnostic-upload controls (Android parity)
        "rlva_enabled",
        "rlva_owner_verification_mode",
        "rlva_trusted_owners",
        "lovense_enabled",
        "lovense_host",
        "lovense_http_port",
        "lovense_https_port",
        "lovense_use_https",
        "lovense_intensity_cap",
        "lovense_trusted_owners",
        "biometric_payment_confirm_enabled",
        "biometric_payment_threshold_linden",
        "biometric_saved_account_unlock_enabled",
        "mcp_enabled",
        "mcp_app_functions_enabled",
        "external_routine_intent_enabled",
        "mcp_lan_enabled",
        "mcp_access_scope",
        "mcp_public_endpoint_url",
        "mcp_relay_url",
        "mcp_port",
        "mcp_tool_permissions",
        "mcp_approval_timeout_ms",
        "bug_auto_upload",
        "bug_upload_endpoint",
        // Ephemeral / permission / migration flags
        "notification_permission_requested",
        "microphone_permission_requested",
        "camera_permission_requested",
        "last_mute_crc",
        "notify_im_group",
        "notify_im_group_migrated",
        "notify_radar_importance_migrated",
        "retired_notification_channels",
        "pending_notify_channel_restore_reconcile",
        "notify_dnd_override_lost_channels",
        "app_locale_migrated_to_platform",
    )

    /** Key prefixes that must NEVER be exported, overwritten, or reset. */
    val EXCLUDED_PREFIXES: Set<String> = setOf(
        "pwd:",
        "password",
        "mfa:",
        "mfa_",
        "tos_accepted_",
        "mute_raw_",
        "mute_crc_",
        "notifications_",
        "cached_favorites_",
        "outfit_metadata_",
        "notify_channel_rev_",
        "last_logoff_epoch_sec_v1_",
        "rlva_trusted_owners_v2_",
        "lovense_trusted_owners_v2_",
        "linden_spend_guardrails_v1_",
    )

    private val EXCLUDED_STORE_FILE_EXACT: Set<String> = setOf(
        "linkpoint-pc.properties",
        "linkpoint-mfa-tokens.properties",
        "linkpoint-credentials.properties",
        "linkpoint-pc.log",
        "linkpoint-pc.log.1",
        "portable.txt",
        "linkpoint-portable.marker",
        AppDataMigration.MIGRATION_MARKER_NAME,
    )

    private val SAFE_LEAF_NAME_RE = Regex("^[A-Za-z0-9._-]{1,160}$")

    fun isSafeLeafFileName(name: String): Boolean {
        if (name.isBlank() || name == "." || name == "..") return false
        if (name.contains('/') || name.contains('\\') || name.contains("..")) return false
        return SAFE_LEAF_NAME_RE.matches(name)
    }

    fun isExcludedStoreFileName(lowerName: String): Boolean {
        if (lowerName in EXCLUDED_STORE_FILE_EXACT) return true
        if (lowerName.contains("mfa") || lowerName.contains("credential") || lowerName.contains("password")) return true
        return false
    }

    /** Returns true if [key] is explicitly forbidden from export, import, or reset. */
    fun isExcludedKey(key: String): Boolean {
        if (key.isBlank()) return true
        if (key in EXCLUDED_EXACT_KEYS) return true
        val lower = key.lowercase()
        if (lower in EXCLUDED_EXACT_KEYS) return true
        return EXCLUDED_PREFIXES.any { prefix -> key.startsWith(prefix) || lower.startsWith(prefix) }
    }

    /**
     * All [AppConfig] preference bindings mapped to the six canonical categories.
     * Bindings with `androidAllowlisted = true` use exact Android `PrefsKeyRegistry` wire keys
     * and types so cross-device backups round-trip cleanly.
     */
    val PC_CONFIG_BINDINGS: List<PcConfigKeyBinding> = buildList {
        // ---- Appearance & UI ----
        add(
            PcConfigKeyBinding(
                key = "palette",
                category = PcSettingsCategory.APPEARANCE_UI,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(it.paletteKey) },
                apply = { cfg, v -> cfg.copy(paletteKey = PcPalettes.byKey((v as PcTypedPrefValue.StringVal).value).key) },
                reset = { cfg, def -> cfg.copy(paletteKey = def.paletteKey) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "layout",
                category = PcSettingsCategory.APPEARANCE_UI,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(it.layoutKey) },
                apply = { cfg, v -> cfg.copy(layoutKey = PcLayoutPacks.byKey((v as PcTypedPrefValue.StringVal).value).key) },
                reset = { cfg, def -> cfg.copy(layoutKey = def.layoutKey) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "custom_theme_v1",
                category = PcSettingsCategory.APPEARANCE_UI,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(it.customThemeJson) },
                apply = { cfg, v ->
                    val raw = (v as PcTypedPrefValue.StringVal).value
                    val parsed = PcCustomThemeCodec.parsePersistedOrNull(raw)
                    if (parsed != null) cfg.copy(customThemeJson = raw) else cfg.copy(customThemeJson = "", customThemeActive = false)
                },
                reset = { cfg, def -> cfg.copy(customThemeJson = def.customThemeJson, customThemeActive = def.customThemeActive) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "crt_effects_enabled",
                category = PcSettingsCategory.APPEARANCE_UI,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.crtEffectsEnabled) },
                apply = { cfg, v -> cfg.copy(crtEffectsEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(crtEffectsEnabled = def.crtEffectsEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "glass_effects_enabled",
                category = PcSettingsCategory.APPEARANCE_UI,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.glassEffectsEnabled) },
                apply = { cfg, v -> cfg.copy(glassEffectsEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(glassEffectsEnabled = def.glassEffectsEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_custom_theme_active",
                category = PcSettingsCategory.APPEARANCE_UI,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.customThemeActive) },
                apply = { cfg, v ->
                    val want = (v as PcTypedPrefValue.BooleanVal).value
                    val valid = PcCustomThemeCodec.parsePersistedOrNull(cfg.customThemeJson) != null
                    cfg.copy(customThemeActive = want && valid)
                },
                reset = { cfg, def -> cfg.copy(customThemeActive = def.customThemeActive) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_docked_layout_enabled",
                category = PcSettingsCategory.APPEARANCE_UI,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.dockedLayoutEnabled) },
                apply = { cfg, v -> cfg.copy(dockedLayoutEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(dockedLayoutEnabled = def.dockedLayoutEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_confirm_session_exit",
                category = PcSettingsCategory.APPEARANCE_UI,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.confirmSessionExit) },
                apply = { cfg, v -> cfg.copy(confirmSessionExit = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(confirmSessionExit = def.confirmSessionExit) },
            ),
        )

        // ---- Graphics & Phototools ----
        add(
            PcConfigKeyBinding(
                key = "draw_distance_meters",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.FLOAT,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.FloatVal(it.drawDistance.toFloat()) },
                apply = { cfg, v -> cfg.copy(drawDistance = LodUi.clampDrawDistance((v as PcTypedPrefValue.FloatVal).value.roundToInt())) },
                reset = { cfg, def -> cfg.copy(drawDistance = def.drawDistance) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "mesh_lod_factor",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.FLOAT,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.FloatVal(it.renderVolumeLodFactor) },
                apply = { cfg, v -> cfg.copy(renderVolumeLodFactor = LodUi.clampLodFactor((v as PcTypedPrefValue.FloatVal).value)) },
                reset = { cfg, def -> cfg.copy(renderVolumeLodFactor = def.renderVolumeLodFactor) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "max_drawn_objects",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.INT,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.IntVal(PcRenderOptimization.clampMaxObjects(it.maxDrawnObjects)) },
                apply = { cfg, v -> cfg.copy(maxDrawnObjects = PcRenderOptimization.clampMaxObjects((v as PcTypedPrefValue.IntVal).value)) },
                reset = { cfg, def -> cfg.copy(maxDrawnObjects = def.maxDrawnObjects) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "dynamic_resolution_enabled",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.dynamicResolutionEnabled) },
                apply = { cfg, v -> cfg.copy(dynamicResolutionEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(dynamicResolutionEnabled = def.dynamicResolutionEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "battery_saver_enabled",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.batterySaverEnabled) },
                apply = { cfg, v -> cfg.copy(batterySaverEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(batterySaverEnabled = def.batterySaverEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "vsync_mode",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(PcVSyncMode.byKey(it.vsyncModeKey).key) },
                apply = { cfg, v -> cfg.copy(vsyncModeKey = PcVSyncMode.byKey((v as PcTypedPrefValue.StringVal).value).key) },
                reset = { cfg, def -> cfg.copy(vsyncModeKey = def.vsyncModeKey) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "predictive_texture_preloading",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.predictiveTexturePreloading) },
                apply = { cfg, v -> cfg.copy(predictiveTexturePreloading = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(predictiveTexturePreloading = def.predictiveTexturePreloading) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "saved_graphics_presets_v1",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(PcSavedGraphicsPresetCodec.encode(it.savedGraphicsPresets)) },
                apply = { cfg, v -> cfg.copy(savedGraphicsPresets = PcSavedGraphicsPresetCodec.decode((v as PcTypedPrefValue.StringVal).value)) },
                reset = { cfg, def -> cfg.copy(savedGraphicsPresets = def.savedGraphicsPresets) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "shadow_detail",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.INT,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.IntVal(clampShadowDetail(it.shadowDetail)) },
                apply = { cfg, v -> cfg.copy(shadowDetail = clampShadowDetail((v as PcTypedPrefValue.IntVal).value)) },
                reset = { cfg, def -> cfg.copy(shadowDetail = def.shadowDetail) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "glow_on",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.glowOn) },
                apply = { cfg, v -> cfg.copy(glowOn = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(glowOn = def.glowOn) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "show_render_stats",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.showRenderStats) },
                apply = { cfg, v -> cfg.copy(showRenderStats = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(showRenderStats = def.showRenderStats) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "max_avatar_complexity",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.INT,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.IntVal(pcClampMaxComplexity(it.maxAvatarComplexity)) },
                apply = { cfg, v -> cfg.copy(maxAvatarComplexity = pcClampMaxComplexity((v as PcTypedPrefValue.IntVal).value)) },
                reset = { cfg, def -> cfg.copy(maxAvatarComplexity = def.maxAvatarComplexity) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_show_lod_debug",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.showLodDebug) },
                apply = { cfg, v -> cfg.copy(showLodDebug = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(showLodDebug = def.showLodDebug) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_geometry_budget_mb",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.INT,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.IntVal(AppConfig.clampGeometryBudgetMb(it.geometryBudgetMb)) },
                apply = { cfg, v -> cfg.copy(geometryBudgetMb = AppConfig.clampGeometryBudgetMb((v as PcTypedPrefValue.IntVal).value)) },
                reset = { cfg, def -> cfg.copy(geometryBudgetMb = def.geometryBudgetMb) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_show_hud_attachments",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.showHudAttachments) },
                apply = { cfg, v -> cfg.copy(showHudAttachments = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(showHudAttachments = def.showHudAttachments) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_adaptive_quality_enabled",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.adaptiveQualityEnabled) },
                apply = { cfg, v -> cfg.copy(adaptiveQualityEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(adaptiveQualityEnabled = def.adaptiveQualityEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_animesh_allow_left_click",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.animeshAllowLeftClick) },
                apply = { cfg, v -> cfg.copy(animeshAllowLeftClick = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(animeshAllowLeftClick = def.animeshAllowLeftClick) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_animesh_max_legal_offset",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.FLOAT,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.FloatVal(it.animeshMaxLegalOffset) },
                apply = { cfg, v -> cfg.copy(animeshMaxLegalOffset = (v as PcTypedPrefValue.FloatVal).value.coerceIn(0.5f, 30.0f)) },
                reset = { cfg, def -> cfg.copy(animeshMaxLegalOffset = def.animeshMaxLegalOffset) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_animesh_max_legal_size",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.FLOAT,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.FloatVal(it.animeshMaxLegalSize) },
                apply = { cfg, v -> cfg.copy(animeshMaxLegalSize = (v as PcTypedPrefValue.FloatVal).value.coerceIn(1.0f, 512.0f)) },
                reset = { cfg, def -> cfg.copy(animeshMaxLegalSize = def.animeshMaxLegalSize) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_animesh_debug",
                category = PcSettingsCategory.GRAPHICS_PHOTOTOOLS,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.animeshDebug) },
                apply = { cfg, v -> cfg.copy(animeshDebug = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(animeshDebug = def.animeshDebug) },
            ),
        )

        // ---- Controls & Audio ----
        add(
            PcConfigKeyBinding(
                key = "movement_control_style",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(PcMovementControlStyle.fromKey(it.movementControlStyleKey).name) },
                apply = { cfg, v -> cfg.copy(movementControlStyleKey = PcMovementControlStyle.fromKey((v as PcTypedPrefValue.StringVal).value).name) },
                reset = { cfg, def -> cfg.copy(movementControlStyleKey = def.movementControlStyleKey) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "joystick_horizontal_mode",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(PcJoystickHorizontalMode.fromKey(it.joystickHorizontalModeKey).name) },
                apply = { cfg, v -> cfg.copy(joystickHorizontalModeKey = PcJoystickHorizontalMode.fromKey((v as PcTypedPrefValue.StringVal).value).name) },
                reset = { cfg, def -> cfg.copy(joystickHorizontalModeKey = def.joystickHorizontalModeKey) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "haptic_feedback_enabled",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.hapticFeedbackEnabled) },
                apply = { cfg, v -> cfg.copy(hapticFeedbackEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(hapticFeedbackEnabled = def.hapticFeedbackEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "disable_camera_constraints",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.disableCameraConstraints) },
                apply = { cfg, v -> cfg.copy(disableCameraConstraints = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(disableCameraConstraints = def.disableCameraConstraints) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "master_muted",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(!it.soundEnabled) },
                apply = { cfg, v -> cfg.copy(soundEnabled = !(v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(soundEnabled = def.soundEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "master_volume",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.FLOAT,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.FloatVal(it.soundVolume.coerceIn(0, 100) / 100f) },
                apply = { cfg, v -> cfg.copy(soundVolume = ((v as PcTypedPrefValue.FloatVal).value.coerceIn(0f, 1f) * 100f).roundToInt()) },
                reset = { cfg, def -> cfg.copy(soundVolume = def.soundVolume) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "sound_on",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(!it.soundsMuted) },
                apply = { cfg, v -> cfg.copy(soundsMuted = !(v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(soundsMuted = def.soundsMuted) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "sound_volume",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.FLOAT,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.FloatVal(it.soundsVolume.coerceIn(0, 100) / 100f) },
                apply = { cfg, v -> cfg.copy(soundsVolume = ((v as PcTypedPrefValue.FloatVal).value.coerceIn(0f, 1f) * 100f).roundToInt()) },
                reset = { cfg, def -> cfg.copy(soundsVolume = def.soundsVolume) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "music_on",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(!it.musicMuted) },
                apply = { cfg, v -> cfg.copy(musicMuted = !(v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(musicMuted = def.musicMuted) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "music_volume",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.FLOAT,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.FloatVal(it.musicVolume.coerceIn(0, 100) / 100f) },
                apply = { cfg, v -> cfg.copy(musicVolume = ((v as PcTypedPrefValue.FloatVal).value.coerceIn(0f, 1f) * 100f).roundToInt()) },
                reset = { cfg, def -> cfg.copy(musicVolume = def.musicVolume) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "media_on",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(!it.mediaMuted) },
                apply = { cfg, v -> cfg.copy(mediaMuted = !(v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(mediaMuted = def.mediaMuted) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "media_volume",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.FLOAT,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.FloatVal(it.mediaVolume.coerceIn(0, 100) / 100f) },
                apply = { cfg, v -> cfg.copy(mediaVolume = ((v as PcTypedPrefValue.FloatVal).value.coerceIn(0f, 1f) * 100f).roundToInt()) },
                reset = { cfg, def -> cfg.copy(mediaVolume = def.mediaVolume) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "ui_sounds_on",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(!it.uiMuted) },
                apply = { cfg, v -> cfg.copy(uiMuted = !(v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(uiMuted = def.uiMuted) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "ui_sounds_volume",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.FLOAT,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.FloatVal(it.uiVolume.coerceIn(0, 100) / 100f) },
                apply = { cfg, v -> cfg.copy(uiVolume = ((v as PcTypedPrefValue.FloatVal).value.coerceIn(0f, 1f) * 100f).roundToInt()) },
                reset = { cfg, def -> cfg.copy(uiVolume = def.uiVolume) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "custom_music_url",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(it.customMusicUrl.trim()) },
                apply = { cfg, v -> cfg.copy(customMusicUrl = (v as PcTypedPrefValue.StringVal).value.trim()) },
                reset = { cfg, def -> cfg.copy(customMusicUrl = def.customMusicUrl) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "media_auto_play_enable",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.mediaAutoPlayEnable) },
                apply = { cfg, v -> cfg.copy(mediaAutoPlayEnable = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(mediaAutoPlayEnable = def.mediaAutoPlayEnable) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "media_tentative_auto_play",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.mediaTentativeAutoPlay) },
                apply = { cfg, v -> cfg.copy(mediaTentativeAutoPlay = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(mediaTentativeAutoPlay = def.mediaTentativeAutoPlay) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_voice_volume",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.INT,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.IntVal(it.voiceVolume.coerceIn(0, 100)) },
                apply = { cfg, v -> cfg.copy(voiceVolume = (v as PcTypedPrefValue.IntVal).value.coerceIn(0, 100)) },
                reset = { cfg, def -> cfg.copy(voiceVolume = def.voiceVolume) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_voice_muted",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.voiceMuted) },
                apply = { cfg, v -> cfg.copy(voiceMuted = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(voiceMuted = def.voiceMuted) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_ambient_volume",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.INT,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.IntVal(it.ambientVolume.coerceIn(0, 100)) },
                apply = { cfg, v -> cfg.copy(ambientVolume = (v as PcTypedPrefValue.IntVal).value.coerceIn(0, 100)) },
                reset = { cfg, def -> cfg.copy(ambientVolume = def.ambientVolume) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_ambient_muted",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.ambientMuted) },
                apply = { cfg, v -> cfg.copy(ambientMuted = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(ambientMuted = def.ambientMuted) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_parcel_music_enabled",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.parcelMusicEnabled) },
                apply = { cfg, v -> cfg.copy(parcelMusicEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(parcelMusicEnabled = def.parcelMusicEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_parcel_music_volume",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.INT,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.IntVal(it.parcelMusicVolume.coerceIn(0, 100)) },
                apply = { cfg, v -> cfg.copy(parcelMusicVolume = (v as PcTypedPrefValue.IntVal).value.coerceIn(0, 100)) },
                reset = { cfg, def -> cfg.copy(parcelMusicVolume = def.parcelMusicVolume) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_parcel_media_enabled",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.parcelMediaEnabled) },
                apply = { cfg, v -> cfg.copy(parcelMediaEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(parcelMediaEnabled = def.parcelMediaEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_parcel_media_volume",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.INT,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.IntVal(it.parcelMediaVolume.coerceIn(0, 100)) },
                apply = { cfg, v -> cfg.copy(parcelMediaVolume = (v as PcTypedPrefValue.IntVal).value.coerceIn(0, 100)) },
                reset = { cfg, def -> cfg.copy(parcelMediaVolume = def.parcelMediaVolume) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_shared_media_enabled",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.sharedMediaEnabled) },
                apply = { cfg, v -> cfg.copy(sharedMediaEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(sharedMediaEnabled = def.sharedMediaEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_input_device",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.StringVal(it.inputDevice) },
                apply = { cfg, v -> cfg.copy(inputDevice = (v as PcTypedPrefValue.StringVal).value) },
                reset = { cfg, def -> cfg.copy(inputDevice = def.inputDevice) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_output_device",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.StringVal(it.outputDevice) },
                apply = { cfg, v -> cfg.copy(outputDevice = (v as PcTypedPrefValue.StringVal).value) },
                reset = { cfg, def -> cfg.copy(outputDevice = def.outputDevice) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_game_control_on",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.gameControlOn) },
                apply = { cfg, v -> cfg.copy(gameControlOn = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(gameControlOn = def.gameControlOn) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_game_control_sensitivity",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.FLOAT,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.FloatVal(it.gameControlSensitivity.coerceIn(0.5f, 2.0f)) },
                apply = { cfg, v -> cfg.copy(gameControlSensitivity = (v as PcTypedPrefValue.FloatVal).value.coerceIn(0.5f, 2.0f)) },
                reset = { cfg, def -> cfg.copy(gameControlSensitivity = def.gameControlSensitivity) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_game_control_dead_zones",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.StringVal(it.gameControlDeadZones) },
                apply = { cfg, v -> cfg.copy(gameControlDeadZones = (v as PcTypedPrefValue.StringVal).value) },
                reset = { cfg, def -> cfg.copy(gameControlDeadZones = def.gameControlDeadZones) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_game_control_invert_mask",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.INT,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.IntVal(it.gameControlInvertMask) },
                apply = { cfg, v -> cfg.copy(gameControlInvertMask = (v as PcTypedPrefValue.IntVal).value) },
                reset = { cfg, def -> cfg.copy(gameControlInvertMask = def.gameControlInvertMask) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_game_control_send_to_server",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.gameControlSendToServer) },
                apply = { cfg, v -> cfg.copy(gameControlSendToServer = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(gameControlSendToServer = def.gameControlSendToServer) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_game_control_mode",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.StringVal(it.gameControlMode) },
                apply = { cfg, v -> cfg.copy(gameControlMode = (v as PcTypedPrefValue.StringVal).value) },
                reset = { cfg, def -> cfg.copy(gameControlMode = def.gameControlMode) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_game_control_rumble_teleport",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.gameControlRumbleTeleport) },
                apply = { cfg, v -> cfg.copy(gameControlRumbleTeleport = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(gameControlRumbleTeleport = def.gameControlRumbleTeleport) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_game_control_rumble_im",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.gameControlRumbleIm) },
                apply = { cfg, v -> cfg.copy(gameControlRumbleIm = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(gameControlRumbleIm = def.gameControlRumbleIm) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_game_control_rumble_collision",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.gameControlRumbleCollision) },
                apply = { cfg, v -> cfg.copy(gameControlRumbleCollision = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(gameControlRumbleCollision = def.gameControlRumbleCollision) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_gamepad_mapping",
                category = PcSettingsCategory.CONTROLS_AUDIO,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.StringVal(it.gamepadMapping) },
                apply = { cfg, v -> cfg.copy(gamepadMapping = (v as PcTypedPrefValue.StringVal).value) },
                reset = { cfg, def -> cfg.copy(gamepadMapping = def.gamepadMapping) },
            ),
        )

        // ---- Grids & Navigation ----
        add(
            PcConfigKeyBinding(
                key = "grid",
                category = PcSettingsCategory.GRIDS_NAVIGATION,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(it.gridKey) },
                apply = { cfg, v -> cfg.copy(gridKey = (v as PcTypedPrefValue.StringVal).value) },
                reset = { cfg, def -> cfg.copy(gridKey = def.gridKey) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "name",
                category = PcSettingsCategory.GRIDS_NAVIGATION,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(it.username) },
                apply = { cfg, v -> cfg.copy(username = (v as PcTypedPrefValue.StringVal).value) },
                reset = { cfg, def -> cfg.copy(username = def.username) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "start",
                category = PcSettingsCategory.GRIDS_NAVIGATION,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(it.startLocation) },
                apply = { cfg, v -> cfg.copy(startLocation = (v as PcTypedPrefValue.StringVal).value) },
                reset = { cfg, def -> cfg.copy(startLocation = def.startLocation) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_custom_url",
                category = PcSettingsCategory.GRIDS_NAVIGATION,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.StringVal(it.customUrl) },
                apply = { cfg, v -> cfg.copy(customUrl = (v as PcTypedPrefValue.StringVal).value) },
                reset = { cfg, def -> cfg.copy(customUrl = def.customUrl) },
            ),
        )

        // ---- Social & AO ----
        add(
            PcConfigKeyBinding(
                key = "chat_logs_enabled",
                category = PcSettingsCategory.SOCIAL_AO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.chatLogsEnabled) },
                apply = { cfg, v -> cfg.copy(chatLogsEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(chatLogsEnabled = def.chatLogsEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "presence_away_message",
                category = PcSettingsCategory.SOCIAL_AO,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(it.presenceAwayMessage) },
                apply = { cfg, v ->
                    val msg = (v as PcTypedPrefValue.StringVal).value.take(500)
                    cfg.copy(presenceAwayMessage = msg.ifBlank { PcPresenceConfig.DEFAULT_AWAY_MESSAGE })
                },
                reset = { cfg, def -> cfg.copy(presenceAwayMessage = def.presenceAwayMessage) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "presence_busy_message",
                category = PcSettingsCategory.SOCIAL_AO,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.StringVal(it.presenceBusyMessage) },
                apply = { cfg, v ->
                    val msg = (v as PcTypedPrefValue.StringVal).value.take(500)
                    cfg.copy(presenceBusyMessage = msg.ifBlank { PcPresenceConfig.DEFAULT_BUSY_MESSAGE })
                },
                reset = { cfg, def -> cfg.copy(presenceBusyMessage = def.presenceBusyMessage) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "presence_busy_auto_decline_tp",
                category = PcSettingsCategory.SOCIAL_AO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.presenceBusyAutoDeclineTp) },
                apply = { cfg, v -> cfg.copy(presenceBusyAutoDeclineTp = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(presenceBusyAutoDeclineTp = def.presenceBusyAutoDeclineTp) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "notify_private_im",
                category = PcSettingsCategory.SOCIAL_AO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.alertImEnabled) },
                apply = { cfg, v -> cfg.copy(alertImEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(alertImEnabled = def.alertImEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "notify_group_chat",
                category = PcSettingsCategory.SOCIAL_AO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.alertGroupEnabled) },
                apply = { cfg, v -> cfg.copy(alertGroupEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(alertGroupEnabled = def.alertGroupEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "notify_inventory_offers",
                category = PcSettingsCategory.SOCIAL_AO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.alertOfferEnabled) },
                apply = { cfg, v -> cfg.copy(alertOfferEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(alertOfferEnabled = def.alertOfferEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "friend_presence_toast",
                category = PcSettingsCategory.SOCIAL_AO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.alertFriendOnlineEnabled) },
                apply = { cfg, v -> cfg.copy(alertFriendOnlineEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(alertFriendOnlineEnabled = def.alertFriendOnlineEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_alert_toasts_enabled",
                category = PcSettingsCategory.SOCIAL_AO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.alertToastsEnabled) },
                apply = { cfg, v -> cfg.copy(alertToastsEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(alertToastsEnabled = def.alertToastsEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_alert_sounds_enabled",
                category = PcSettingsCategory.SOCIAL_AO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.alertSoundsEnabled) },
                apply = { cfg, v -> cfg.copy(alertSoundsEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(alertSoundsEnabled = def.alertSoundsEnabled) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_alert_taskbar_flash_enabled",
                category = PcSettingsCategory.SOCIAL_AO,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.alertTaskbarFlashEnabled) },
                apply = { cfg, v -> cfg.copy(alertTaskbarFlashEnabled = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(alertTaskbarFlashEnabled = def.alertTaskbarFlashEnabled) },
            ),
        )

        // ---- Advanced & Storage ----
        add(
            PcConfigKeyBinding(
                key = "cache_total_limit_mb",
                category = PcSettingsCategory.ADVANCED_STORAGE,
                valueType = PcPrefValueType.INT,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.IntVal(it.cacheTotalLimitMb.coerceIn(PcAssetCacheManager.MIN_TOTAL_LIMIT_MB, PcAssetCacheManager.MAX_TOTAL_LIMIT_MB)) },
                apply = { cfg, v ->
                    cfg.copy(
                        cacheTotalLimitMb = (v as PcTypedPrefValue.IntVal).value.coerceIn(
                            PcAssetCacheManager.MIN_TOTAL_LIMIT_MB,
                            PcAssetCacheManager.MAX_TOTAL_LIMIT_MB,
                        ),
                    )
                },
                reset = { cfg, def -> cfg.copy(cacheTotalLimitMb = def.cacheTotalLimitMb) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "cache_location_external",
                category = PcSettingsCategory.ADVANCED_STORAGE,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = true,
                read = { PcTypedPrefValue.BooleanVal(it.cacheLocationExternal) },
                apply = { cfg, v -> cfg.copy(cacheLocationExternal = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(cacheLocationExternal = def.cacheLocationExternal) },
            ),
        )
        for (bucket in PcCacheBucket.entries) {
            val dirName = bucket.dirName
            add(
                PcConfigKeyBinding(
                    key = "cache_bucket_$dirName",
                    category = PcSettingsCategory.ADVANCED_STORAGE,
                    valueType = PcPrefValueType.BOOLEAN,
                    androidAllowlisted = true,
                    read = { PcTypedPrefValue.BooleanVal(it.cacheBucketEnabled[dirName] ?: true) },
                    apply = { cfg, v ->
                        val next = cfg.cacheBucketEnabled.toMutableMap()
                        next[dirName] = (v as PcTypedPrefValue.BooleanVal).value
                        cfg.copy(cacheBucketEnabled = next)
                    },
                    reset = { cfg, def ->
                        val next = cfg.cacheBucketEnabled.toMutableMap()
                        next[dirName] = def.cacheBucketEnabled[dirName] ?: true
                        cfg.copy(cacheBucketEnabled = next)
                    },
                ),
            )
        }
        add(
            PcConfigKeyBinding(
                key = "pc_text_mode",
                category = PcSettingsCategory.ADVANCED_STORAGE,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.textMode) },
                apply = { cfg, v -> cfg.copy(textMode = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(textMode = def.textMode) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_bug_reports_on",
                category = PcSettingsCategory.ADVANCED_STORAGE,
                valueType = PcPrefValueType.BOOLEAN,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.BooleanVal(it.bugReportsOn) },
                apply = { cfg, v -> cfg.copy(bugReportsOn = (v as PcTypedPrefValue.BooleanVal).value) },
                reset = { cfg, def -> cfg.copy(bugReportsOn = def.bugReportsOn) },
            ),
        )
        add(
            PcConfigKeyBinding(
                key = "pc_bug_report_endpoint",
                category = PcSettingsCategory.ADVANCED_STORAGE,
                valueType = PcPrefValueType.STRING,
                androidAllowlisted = false,
                read = { PcTypedPrefValue.StringVal(it.bugReportEndpoint) },
                apply = { cfg, v -> cfg.copy(bugReportEndpoint = (v as PcTypedPrefValue.StringVal).value.trim()) },
                reset = { cfg, def -> cfg.copy(bugReportEndpoint = def.bugReportEndpoint) },
            ),
        )
    }

    /**
     * Additional Android-only allowlisted keys from `linkpoint-android` `PrefsKeyRegistry`.
     * Recognized during fail-closed decoding and reported as skipped in the restore preview
     * rather than failing Android-to-PC imports.
     */
    private val ANDROID_ONLY_EXACT_KEYS: List<AndroidKeySpec> = listOf(
        // Appearance & UI
        AndroidKeySpec("inventory_layout_mode", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("places_layout_mode", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("inventory_recents_strip_collapsed", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("inventory_sort_system_folders_to_top", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("inventory_always_sort_folders_by_name", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("layout_pack_overrides_v1", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("large_type_enabled", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("compact_density_enabled", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("desktop_floaters_enabled", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("reduce_motion_enabled", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("show_favorites_bar", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("minimap_visible", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("minimap_auto_center", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("minimap_show_chat_rings", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("minimap_show_whisper_ring", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("minimap_show_chat_ring", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("minimap_show_shout_ring", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("minimap_show_objects", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("minimap_show_property_lines", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("minimap_show_parcels_for_sale", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("display_name_format", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("app_language_tag", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("share_language_with_objects", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("app_locale_tags", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("privacy_shield_manual_enabled", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lookat_hide_from_others", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lookat_dont_send_any", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lookat_show_crosshairs", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lookat_show_names", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lookat_hide_own", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lookat_show_lines", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("build_grid_frame", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("build_grid_snap_enabled", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("build_grid_unit_meters", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.FLOAT),
        AndroidKeySpec("build_grid_snap_sub_units", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("build_grid_rotation_step_deg", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.FLOAT),
        AndroidKeySpec("build_grid_decimal_precision", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.INT),
        AndroidKeySpec("build_stretch_both_sides", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("build_stretch_textures", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("build_select_owned_only", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("build_select_movable_only", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("build_limit_select_distance", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("build_max_select_distance_meters", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.FLOAT),
        AndroidKeySpec("default_creation_perms_objects", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("default_creation_perms_uploads", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("default_creation_perms_scripts", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("default_creation_perms_notecards", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("default_creation_perms_gestures", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("default_creation_perms_wearables", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),
        AndroidKeySpec("lsl_preprocessor_enabled", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lsl_preproc_optimizer", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lsl_preproc_switch", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lsl_preproc_lazy_lists", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lsl_preproc_local_include_uri", PcSettingsCategory.APPEARANCE_UI, PcPrefValueType.STRING),

        // Graphics & Phototools
        AndroidKeySpec("render_engine_backend", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("filament_graphics_api", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("pbr_materials_enabled", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("dynamic_sky_ibl", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("shadow_resolution_scale", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.FLOAT),
        AndroidKeySpec("show_hover_text", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("show_avatar_nameplates", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("show_chat_bubbles", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_bubble_opacity", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.FLOAT),
        AndroidKeySpec("chat_bubble_fade_seconds", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.INT),
        AndroidKeySpec("show_object_chat_bubbles", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("show_property_lines", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("show_land_owners", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("ban_line_mode", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("anti_aliasing_mode", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("ssao_quality", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("ssr_enabled", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("bounce_light_level", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.INT),
        AndroidKeySpec("adaptive_exposure", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("vram_budget_mb", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.INT),
        AndroidKeySpec("max_texture_dimension", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.INT),
        AndroidKeySpec("avatar_physics_detail", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.FLOAT),
        AndroidKeySpec("always_show_friends", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("avatar_overrides_v1", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("stereo_preview_enabled", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("gpu_skinning_enabled", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("frame_rate_cap", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("keep_world_scene_in_background", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("picture_in_picture_enabled", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("show_lag_meter", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("telemetry_verbosity", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("xr_ipd_mm", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.FLOAT),
        AndroidKeySpec("xr_head_tracking_enabled", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("aurora_god_rays_enabled", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("aurora_god_rays_intensity", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.FLOAT),
        AndroidKeySpec("aurora_sky_enabled", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("aurora_sky_intensity", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.FLOAT),
        AndroidKeySpec("aurora_fog_density_multiplier", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.FLOAT),
        AndroidKeySpec("aurora_bloom_strength", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.FLOAT),
        AndroidKeySpec("aurora_progressive_avatar_streaming", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("aurora_avatar_loading_silhouette_mode", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("weather_preset_key", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("graphics_auto_tier_applied_v1", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("camera_bookmarks_v1", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("camera_rails_v1", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("phototools_camera_bookmarks_json", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("phototools_cinematic_look_json", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("phototools_saved_look_presets_json", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("avatar_pose_presets_json", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("avatar_group_pose_presets_json", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),
        AndroidKeySpec("custom_camera_snap", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING),

        // Controls & Audio
        AndroidKeySpec("input_config_v1", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING),
        AndroidKeySpec("thumbstick_placement", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING),
        AndroidKeySpec("double_tap_land_action", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING),
        AndroidKeySpec("quick_touch_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("radial_pie_menu_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("world_haptics_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("gamepad_rumble_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("world_haptics_intensity", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("world_haptics_quiet_mode", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("music_beat_haptics_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("music_beat_haptics_intensity", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("auto_send_dictated_chat", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("play_typing_animation", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("send_local_typing_indicators", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("send_im_typing_indicators", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_bar_command_line_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_allow_mu_pose", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_auto_close_ooc", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_auto_split_long_messages", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_auto_replace_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_auto_replace_lists_xml", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING),
        AndroidKeySpec("hide_self_in_mouselook", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("mouselook_self_visibility", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING),
        AndroidKeySpec("show_huds_in_mouselook", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("handheld_gyro_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("media_filter_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("ui_interaction_sounds_on", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("ui_pack_audio_theme_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("ui_sounds_chat_on", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("ui_sounds_im_groups_on", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("ui_sounds_inventory_commerce_on", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("ui_sounds_world_events_on", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("ui_sounds_camera_ui_on", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("ears_at_camera", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("head_tracked_spatial_audio", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("environment_acoustics_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("sound_radar_mode", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING),
        AndroidKeySpec("voice_ptt_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("voice_ptt_toggle_mode", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("voice_hardware_ptt_binding", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING),
        AndroidKeySpec("voice_live_captions_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("voice_live_captions_layout_mode", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING),
        AndroidKeySpec("voice_live_captions_vertical_offset", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("spoken_readout_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("spoken_readout_volume", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("spoken_readout_rate", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("spoken_readout_headset_only", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("spoken_readout_local_chat", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("spoken_readout_private_im", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("spoken_readout_group_chat", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("spoken_readout_radar_alerts", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("spoken_readout_script_dialogs", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("voice_handheld_speaker_default", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("voice_echo_cancellation", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("voice_automatic_gain_control", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("voice_noise_suppression_level", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.INT),
        AndroidKeySpec("hud_global_scale", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_padding_horizontal", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_padding_top", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_padding_bottom", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_2d_cluster_positions", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING),
        AndroidKeySpec("hud_2d_cluster_positions_landscape", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING),
        AndroidKeySpec("hud_scale_top_essentials", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_scale_movement_pad", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_scale_action_cluster", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_scale_chat_bar", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_scale_minimap", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_scale_perf_overlay", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_scale_desktop_camera_hud", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_scale_macro_strip", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_scale_voice_captions", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_scale_hop_itinerary", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_scale_sound_radar", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.FLOAT),
        AndroidKeySpec("hud_one_handed_mode", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING),
        AndroidKeySpec("hud_show_top_essentials_bar", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("hud_show_movement_pad", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("hud_show_action_cluster", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("hud_show_bottom_chat_bar", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("hud_show_desktop_camera_hud", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("hud_show_hop_itinerary", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("hud_show_inline_cam_gfx_overlay", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("hud_macro_strip_visible", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lsl_bridge_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lsl_bridge_flight_assist_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lsl_bridge_movelock_enabled", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("lsl_bridge_movelock_auto_release", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.BOOLEAN),

        // Grids & Navigation
        AndroidKeySpec("remember", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("save_password", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("custom_grids", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.STRING),
        AndroidKeySpec("saved_account_profiles", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.STRING),
        AndroidKeySpec("auto_reconnect", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("max_bandwidth_kbps", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.INT),
        AndroidKeySpec("keep_wifi_on", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("android_handoff_enabled", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("local_handoff_release_enabled", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("cellular_data_saver_mode", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.STRING),
        AndroidKeySpec("cellular_data_saver_preset", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.STRING),
        AndroidKeySpec("cellular_data_budget_mb", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.INT),
        AndroidKeySpec("local_grid_enabled", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("local_grid_shareable", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("account_maturity_rating", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.STRING),
        AndroidKeySpec("world_map_show_people", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("world_map_show_infohubs", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("world_map_show_land_for_sale", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("world_map_show_general_events", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("world_map_show_moderate_events", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("world_map_show_adult_events", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.BOOLEAN),

        // Social & AO
        AndroidKeySpec("gestures_enabled", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("contacts", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING),
        AndroidKeySpec("server_dm_history_sync_enabled", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_translation_target_lang", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING),
        AndroidKeySpec("chat_translation_local_auto", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_translation_auto_threads", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING),
        AndroidKeySpec("chat_translation_wifi_only", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_ai_digest_enabled", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_ai_smart_reply_enabled", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_ai_smart_reply_auto_send", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("chat_ai_digest_unread_threshold", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.INT),
        AndroidKeySpec("chat_ai_wifi_only", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("notify_vip_friend_im", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("notify_local_chat", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("script_debug_mirror_local_chat", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("script_debug_clear_on_close", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("notify_world_alerts", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("notify_radar_alerts", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("notify_mcp_approvals", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("notify_event_reminders", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("notify_incoming_voice_calls", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("notify_missed_voice_calls", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("notify_app_updates", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("radar_alert_chat_range", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("radar_alert_draw_distance", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("radar_alert_region", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("radar_alert_local_chat", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("radar_alert_toast", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("radar_alert_sound", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("friend_presence_local_chat", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("friend_presence_sound", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("keyword_alerts_enabled", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("keyword_alerts_list", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING),
        AndroidKeySpec("keyword_alerts_include_avatar_name", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("keyword_alerts_whole_words", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("keyword_alerts_watch_local", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("keyword_alerts_watch_private_im", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("keyword_alerts_watch_group", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("keyword_alerts_highlight_style", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING),
        AndroidKeySpec("pose_stand_auto_stand", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("pose_stand_selected_stance", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING),
        AndroidKeySpec("presence_auto_accept_friend_tp", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("presence_busy_exempt_friends_tp_decline", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("presence_busy_auto_decline_inventory", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("presence_auto_away_timeout_seconds", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.INT),
        AndroidKeySpec("presence_auto_away_on_background", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("presence_sync_android_dnd_to_busy", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("presence_vip_friends_skip_auto_reply", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("presence_auto_response_enabled", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("presence_auto_response_message", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING),
        AndroidKeySpec("presence_auto_response_non_friends_enabled", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("presence_auto_response_non_friends_message", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING),
        AndroidKeySpec("presence_auto_response_muted_enabled", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("presence_auto_response_muted_message", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING),
        AndroidKeySpec("automation_custom_routines_v1", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING),
        AndroidKeySpec("automation_rules_v1", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING),

        // Advanced & Storage
        AndroidKeySpec("system_search_indexing_enabled", PcSettingsCategory.ADVANCED_STORAGE, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("auto_backup_settings_enabled", PcSettingsCategory.ADVANCED_STORAGE, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("cache_auto_purge_enabled", PcSettingsCategory.ADVANCED_STORAGE, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("cache_min_free_disk_mb", PcSettingsCategory.ADVANCED_STORAGE, PcPrefValueType.INT),
        AndroidKeySpec("developer_mode_enabled", PcSettingsCategory.ADVANCED_STORAGE, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("keypad_mode_override_enabled", PcSettingsCategory.ADVANCED_STORAGE, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("performance_monitor_enabled", PcSettingsCategory.ADVANCED_STORAGE, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("bug_auto_capture", PcSettingsCategory.ADVANCED_STORAGE, PcPrefValueType.BOOLEAN),
        AndroidKeySpec("bug_auto_save_downloads", PcSettingsCategory.ADVANCED_STORAGE, PcPrefValueType.BOOLEAN),
    )

    private val PREFIX_KEYS: List<PrefixKeySpec> = listOf(
        PrefixKeySpec("ao_profile_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = true),
        PrefixKeySpec("avatar_overrides_v2_", PcSettingsCategory.GRAPHICS_PHOTOTOOLS, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("multi_hud_state_", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("hud_tap_macros_", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("media_filter_v1_", PcSettingsCategory.CONTROLS_AUDIO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("recent_teleports_", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("favorites_order_v1_", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("account_maturity_rating_v2_", PcSettingsCategory.GRIDS_NAVIGATION, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("contacts_v2_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("chat_translation_auto_threads_v2_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("chat_ai_optout_threads_v1_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("group_chat_mute_rules_v1_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("automation_custom_routines_v2_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("automation_rules_v2_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("asset_blacklist_v1_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("outfit_pinned_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("protected_folders_v1_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("contact_sets_v1_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("vip_friends_v1_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("recent_people_v1_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("roleplay_personas_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("avatar_hover_z_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.FLOAT, androidAllowlisted = true, supportedOnPc = false),
        PrefixKeySpec("notify_tone_", PcSettingsCategory.SOCIAL_AO, PcPrefValueType.STRING, androidAllowlisted = true, supportedOnPc = false),
    )

    private val pcBindingByKey: Map<String, PcConfigKeyBinding> = PC_CONFIG_BINDINGS.associateBy { it.key }
    private val androidOnlyByKey: Map<String, AndroidKeySpec> = ANDROID_ONLY_EXACT_KEYS.associateBy { it.key }

    /** Resolves [key] for fail-closed decoding (accepts both PC keys and Android-allowlisted keys; rejects excluded/unknown). */
    fun resolve(key: String): PcResolvedPrefKey? {
        if (isExcludedKey(key)) return null
        pcBindingByKey[key]?.let { b ->
            return PcResolvedPrefKey(
                key = key,
                category = b.category,
                valueType = b.valueType,
                androidAllowlisted = b.androidAllowlisted,
                supportedOnPc = true,
            )
        }
        androidOnlyByKey[key]?.let { a ->
            return PcResolvedPrefKey(
                key = key,
                category = a.category,
                valueType = a.valueType,
                androidAllowlisted = true,
                supportedOnPc = false,
            )
        }
        for (spec in PREFIX_KEYS) {
            if (key.startsWith(spec.prefix) && key.length > spec.prefix.length) {
                return PcResolvedPrefKey(
                    key = key,
                    category = spec.category,
                    valueType = spec.valueType,
                    androidAllowlisted = spec.androidAllowlisted,
                    supportedOnPc = spec.supportedOnPc,
                )
            }
        }
        return null
    }

    /** Resolves [key] strictly against Android's `PrefsKeyRegistry` allowlist. */
    fun resolveAndroidOnly(key: String): PcResolvedPrefKey? =
        resolve(key)?.takeIf { it.androidAllowlisted }

    /** Looks up a PC [AppConfig] binding for [key], or null if not a fixed PC binding. */
    fun pcBinding(key: String): PcConfigKeyBinding? = pcBindingByKey[key]

    /** All PC [AppConfig] bindings belonging to [category]. */
    fun pcBindingsFor(category: PcSettingsCategory): List<PcConfigKeyBinding> =
        PC_CONFIG_BINDINGS.filter { it.category == category }
}
