package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.pc.AutomationStorageCodec.boolArg
import app.linkpoint.pc.AutomationStorageCodec.intArg
import app.linkpoint.pc.AutomationStorageCodec.stringArg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-JVM (Swing-free) Quick Routine runner, non-destructive policy controller,
 * debounced [AutomationRuleEngine], and PC session action executor.
 *
 * Mirrors Linkpoint Android's `QuickRoutineRunner.kt` and `AutomationRuleEngine.kt`
 * without requiring an external MCP server or changes to `linkpoint-base`.
 */

/** Semantic icon identifier for curated and custom Quick Routines. */
enum class QuickRoutineIcon {
    PHOTO_CAMERA,
    MUSIC_NOTE,
    BATTERY_SAVER,
    DARK_MODE,
    SHIELD,
    CHECKROOM,
    ACCESSIBILITY,
    WB_SUNNY,
    PLACE,
    TUNE,
    AUTO_AWESOME,
}

/** Single ordered tool invocation within a [QuickRoutine]. */
data class QuickRoutineStep(
    val label: String,
    val toolName: String,
    val arguments: JsonObject = buildJsonObject {},
)

/** Curated or user-authored multi-step on-device automation routine built from safe tools. */
data class QuickRoutine(
    val id: String,
    val name: String,
    val summary: String,
    val icon: QuickRoutineIcon,
    val steps: List<QuickRoutineStep>,
    val isBuiltIn: Boolean = true,
)

/** Observable lifecycle state of [QuickRoutineRunner]. */
sealed class QuickRoutineStatus {
    data object Idle : QuickRoutineStatus()

    data class Running(
        val routineId: String,
        val routineName: String,
        val stepIndex: Int,
        val totalSteps: Int,
        val stepLabel: String,
        val stepToolName: String,
        val triggerSource: String? = null,
    ) : QuickRoutineStatus()

    data class Completed(
        val routineId: String,
        val routineName: String,
        val stepsExecuted: Int,
        val summary: String,
        val triggerSource: String? = null,
    ) : QuickRoutineStatus()

    data class Cancelled(
        val routineId: String,
        val routineName: String,
        val completedSteps: Int,
        val totalSteps: Int,
        val reason: String,
    ) : QuickRoutineStatus()

    data class Failed(
        val routineId: String,
        val routineName: String,
        val failedStepIndex: Int,
        val totalSteps: Int,
        val failedStepLabel: String,
        val failedToolName: String,
        val errorMessage: String,
    ) : QuickRoutineStatus()
}

/** Outcome of attempting to start a routine via [QuickRoutineRunner.startWithResult]. */
enum class QuickRoutineStartResult {
    STARTED,
    ALREADY_RUNNING,
    BLOCKED_BY_KILL_SWITCH,
}

/** Non-destructive tool category floor mirrored from Android's `McpCatalog`. */
enum class PcAutomationToolCategory {
    SAFE_ACTION,
    READ_ONLY,
    WORLD_BUILD,
}

/** Static tool descriptor enforcing the non-destructive routine floor. */
data class PcAutomationToolDescriptor(
    val name: String,
    val title: String,
    val category: PcAutomationToolCategory,
    val requireConfirmationFloor: Boolean = false,
)

/**
 * Authoritative allowlist of non-destructive routine tools.
 * Destructive `WORLD_BUILD` tools (`rez_prim`, `rename_object`, `delete_object`) and
 * confirmation-floor tools (`transfer_linden_dollars`, `pay_object`) are unconditionally rejected.
 */
object PcAutomationToolCatalog {
    val TOOLS: List<PcAutomationToolDescriptor> = listOf(
        PcAutomationToolDescriptor("wear_or_detach_inventory", "Wear Outfit", PcAutomationToolCategory.SAFE_ACTION),
        PcAutomationToolDescriptor("select_ao_set", "Select AO Set", PcAutomationToolCategory.SAFE_ACTION),
        PcAutomationToolDescriptor("set_eep_environment", "EEP Environment", PcAutomationToolCategory.SAFE_ACTION),
        PcAutomationToolDescriptor("teleport_to_slurl", "Teleport to Destination", PcAutomationToolCategory.SAFE_ACTION),
        PcAutomationToolDescriptor("teleport_history_action", "Teleport Home", PcAutomationToolCategory.SAFE_ACTION),
        PcAutomationToolDescriptor("send_social_message", "Set Presence", PcAutomationToolCategory.SAFE_ACTION),
        PcAutomationToolDescriptor("set_camera_preset", "Set Camera Preset", PcAutomationToolCategory.SAFE_ACTION),
        PcAutomationToolDescriptor("set_weather", "Set Weather", PcAutomationToolCategory.SAFE_ACTION),
        PcAutomationToolDescriptor("configure_viewer_settings", "Configure Viewer Settings", PcAutomationToolCategory.SAFE_ACTION),
        PcAutomationToolDescriptor("stop_movement", "Stop Movement", PcAutomationToolCategory.SAFE_ACTION),
        PcAutomationToolDescriptor("apply_avatar_pose", "Apply Avatar Pose", PcAutomationToolCategory.SAFE_ACTION),
        PcAutomationToolDescriptor("set_cinematic_look", "Set Cinematic Look", PcAutomationToolCategory.SAFE_ACTION),
        PcAutomationToolDescriptor("get_avatar_status", "Avatar & RLVa Status", PcAutomationToolCategory.READ_ONLY),
        PcAutomationToolDescriptor("get_nearby_avatars", "Nearby Avatars Scan", PcAutomationToolCategory.READ_ONLY),
        // Explicitly cataloged restricted/destructive tools so policy checks reject them deterministically.
        PcAutomationToolDescriptor("rez_prim", "Rez Prim", PcAutomationToolCategory.WORLD_BUILD, requireConfirmationFloor = true),
        PcAutomationToolDescriptor("rename_object", "Rename Object", PcAutomationToolCategory.WORLD_BUILD, requireConfirmationFloor = true),
        PcAutomationToolDescriptor("delete_object", "Delete Object", PcAutomationToolCategory.WORLD_BUILD, requireConfirmationFloor = true),
        PcAutomationToolDescriptor("transfer_linden_dollars", "Transfer L$", PcAutomationToolCategory.SAFE_ACTION, requireConfirmationFloor = true),
    )

    val TOOLS_BY_NAME: Map<String, PcAutomationToolDescriptor> = TOOLS.associateBy { it.name }

    fun titleFor(toolName: String): String? = TOOLS_BY_NAME[toolName]?.title
}

/** Curated built-in Quick Routines using safe desktop-mapped steps. */
object BuiltInRoutines {
    val PHOTO_STUDIO = QuickRoutine(
        id = "photo_studio",
        name = "Photo Studio",
        summary = "Front camera, high draw distance, and pose reset",
        icon = QuickRoutineIcon.PHOTO_CAMERA,
        steps = listOf(
            QuickRoutineStep(
                label = "Front Camera",
                toolName = "set_camera_preset",
                arguments = buildJsonObject { put("preset", "front") },
            ),
            QuickRoutineStep(
                label = "High Graphics · 256 m Draw",
                toolName = "configure_viewer_settings",
                arguments = buildJsonObject {
                    put("graphicsPreset", "high")
                    put("drawDistanceMeters", 256)
                },
            ),
            QuickRoutineStep(
                label = "Reset Pose",
                toolName = "apply_avatar_pose",
                arguments = buildJsonObject { put("preset", "reset") },
            ),
        ),
    )

    val CLUB_ARRIVAL = QuickRoutine(
        id = "club_arrival",
        name = "Club Arrival",
        summary = "Online presence, balanced venue graphics, and rear camera",
        icon = QuickRoutineIcon.MUSIC_NOTE,
        steps = listOf(
            QuickRoutineStep(
                label = "Online Presence",
                toolName = "send_social_message",
                arguments = buildJsonObject {
                    put("mode", "presence")
                    put("presence", "online")
                },
            ),
            QuickRoutineStep(
                label = "Venue Graphics · 96 m Draw",
                toolName = "configure_viewer_settings",
                arguments = buildJsonObject {
                    put("graphicsPreset", "medium")
                    put("drawDistanceMeters", 96)
                },
            ),
            QuickRoutineStep(
                label = "Rear Camera",
                toolName = "set_camera_preset",
                arguments = buildJsonObject { put("preset", "behind") },
            ),
        ),
    )

    val BATTERY_SAVER = QuickRoutine(
        id = "battery_saver",
        name = "Battery Saver",
        summary = "Low graphics preset, 64 m draw distance, and 30 FPS power saver",
        icon = QuickRoutineIcon.BATTERY_SAVER,
        steps = listOf(
            QuickRoutineStep(
                label = "Low Graphics",
                toolName = "configure_viewer_settings",
                arguments = buildJsonObject {
                    put("graphicsPreset", "low")
                    put("batterySaverEnabled", true)
                },
            ),
            QuickRoutineStep(
                label = "64 m Draw Distance",
                toolName = "configure_viewer_settings",
                arguments = buildJsonObject { put("drawDistanceMeters", 64) },
            ),
        ),
    )

    val STEALTH_AWAY = QuickRoutine(
        id = "stealth_away",
        name = "Stealth Away",
        summary = "Stop movement, set presence to Away, and reset avatar pose",
        icon = QuickRoutineIcon.DARK_MODE,
        steps = listOf(
            QuickRoutineStep(
                label = "Stop Movement",
                toolName = "stop_movement",
            ),
            QuickRoutineStep(
                label = "Away Presence",
                toolName = "send_social_message",
                arguments = buildJsonObject {
                    put("mode", "presence")
                    put("presence", "away")
                },
            ),
            QuickRoutineStep(
                label = "Reset Pose",
                toolName = "apply_avatar_pose",
                arguments = buildJsonObject { put("preset", "reset") },
            ),
        ),
    )

    val SAFETY_CHECK = QuickRoutine(
        id = "safety_check",
        name = "Safety Check",
        summary = "Stop movement, inspect RLVa status, and scan nearby avatars",
        icon = QuickRoutineIcon.SHIELD,
        steps = listOf(
            QuickRoutineStep(
                label = "Stop Movement",
                toolName = "stop_movement",
            ),
            QuickRoutineStep(
                label = "Avatar & RLVa Status",
                toolName = "get_avatar_status",
            ),
            QuickRoutineStep(
                label = "Nearby Avatars Scan",
                toolName = "get_nearby_avatars",
            ),
        ),
    )

    val ALL: List<QuickRoutine> = listOf(
        PHOTO_STUDIO,
        CLUB_ARRIVAL,
        BATTERY_SAVER,
        STEALTH_AWAY,
        SAFETY_CHECK,
    )

    fun byId(id: String): QuickRoutine? = ALL.firstOrNull { it.id == id }
}

/** Result of executing a single routine step on desktop. */
data class PcAutomationToolResult(
    val text: String,
    val isError: Boolean = false,
)

/** Audit decision recorded by [PcAutomationPolicyController]. */
enum class PcAutomationAuditDecision {
    ALLOWED,
    DENIED_BY_POLICY,
    DENIED_BY_USER,
    KILLED,
}

/** Single audit event emitted by routine and rule execution. */
data class PcAutomationAuditEvent(
    val timestampMs: Long,
    val clientName: String,
    val action: String,
    val summary: String,
    val decision: PcAutomationAuditDecision,
    val note: String = "",
)

/** Host seam that executes an authorized routine step against desktop session services. */
interface PcAutomationStepExecutor {
    suspend fun executeStep(step: QuickRoutineStep): PcAutomationToolResult
    fun onKillSwitchTriggered() {}
}

/**
 * Pure-JVM policy controller governing routine and rule safety:
 * - Emergency Kill Switch (`killSwitchEngaged`)
 * - Non-destructive tool floor (`QuickRoutineRunner.isToolAllowedInRoutine`)
 * - Bounded in-memory audit log
 */
class PcAutomationPolicyController(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val _killSwitchEngaged = MutableStateFlow(false)
    val killSwitchEngaged: StateFlow<Boolean> = _killSwitchEngaged.asStateFlow()

    private val _auditLog = MutableStateFlow<List<PcAutomationAuditEvent>>(emptyList())
    val auditLog: StateFlow<List<PcAutomationAuditEvent>> = _auditLog.asStateFlow()

    fun engageKillSwitch(reason: String = QuickRoutineRunner.KILL_SWITCH_REASON) {
        _killSwitchEngaged.value = true
        recordAuditEvent(
            clientName = "Kill Switch",
            action = "KILL_SWITCH_ENGAGED",
            summary = "Emergency Kill Switch engaged — all routines and automatic rules halted",
            decision = PcAutomationAuditDecision.KILLED,
            note = reason,
        )
    }

    fun clearKillSwitch() {
        if (!_killSwitchEngaged.value) return
        _killSwitchEngaged.value = false
        recordAuditEvent(
            clientName = "Kill Switch",
            action = "KILL_SWITCH_CLEARED",
            summary = "Emergency Kill Switch cleared — routines and rules re-enabled",
            decision = PcAutomationAuditDecision.ALLOWED,
        )
    }

    fun recordAuditEvent(
        clientName: String,
        action: String,
        summary: String,
        decision: PcAutomationAuditDecision,
        note: String = "",
    ) {
        val event = PcAutomationAuditEvent(
            timestampMs = clockMs(),
            clientName = clientName,
            action = action,
            summary = summary,
            decision = decision,
            note = note,
        )
        synchronized(lock) {
            val next = (listOf(event) + _auditLog.value).take(MAX_AUDIT_EVENTS)
            _auditLog.value = next
        }
    }

    suspend fun authorizeAndExecuteStep(
        clientName: String,
        step: QuickRoutineStep,
        executor: PcAutomationStepExecutor,
    ): PcAutomationToolResult {
        if (_killSwitchEngaged.value) {
            recordAuditEvent(
                clientName = clientName,
                action = step.toolName,
                summary = "Blocked by Emergency Kill Switch",
                decision = PcAutomationAuditDecision.KILLED,
            )
            return PcAutomationToolResult(QuickRoutineRunner.KILL_SWITCH_REASON, isError = true)
        }
        if (!QuickRoutineRunner.isToolAllowedInRoutine(step.toolName)) {
            val msg = "Tool '${step.toolName}' is disallowed in Quick Routines."
            recordAuditEvent(
                clientName = clientName,
                action = step.toolName,
                summary = msg,
                decision = PcAutomationAuditDecision.DENIED_BY_POLICY,
            )
            return PcAutomationToolResult(msg, isError = true)
        }
        val result = runCatching { executor.executeStep(step) }.getOrElse { err ->
            PcAutomationToolResult(err.message ?: "Step execution failed", isError = true)
        }
        recordAuditEvent(
            clientName = clientName,
            action = step.toolName,
            summary = result.text.take(140),
            decision = if (result.isError) PcAutomationAuditDecision.DENIED_BY_POLICY else PcAutomationAuditDecision.ALLOWED,
        )
        return result
    }

    companion object {
        const val MAX_AUDIT_EVENTS: Int = 100
    }
}

/**
 * Pure-JVM on-device sequential runner for curated and custom [QuickRoutine] workflows.
 * Enforces single-flight execution, non-destructive guardrails, and immediate cancellation
 * on user Cancel or Emergency Kill Switch.
 */
class QuickRoutineRunner(
    private val policy: PcAutomationPolicyController,
    private val executor: PcAutomationStepExecutor,
    private val clientName: String = DEFAULT_CLIENT_NAME,
) {
    private val stateLock = Any()
    private val runningFlag = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)

    @Volatile
    private var stopReason: String = DEFAULT_STOP_REASON

    @Volatile
    private var activeJob: Job? = null

    private val _status = MutableStateFlow<QuickRoutineStatus>(QuickRoutineStatus.Idle)
    val status: StateFlow<QuickRoutineStatus> = _status.asStateFlow()

    val isRunning: Boolean
        get() = runningFlag.get()

    /**
     * Launch [routine] asynchronously in [scope]. Returns `false` if another routine is already
     * running or if the kill switch is engaged.
     */
    fun start(
        routine: QuickRoutine,
        scope: CoroutineScope,
        triggerSource: String? = null,
    ): Boolean = startWithResult(routine, scope, triggerSource) == QuickRoutineStartResult.STARTED

    fun startWithResult(
        routine: QuickRoutine,
        scope: CoroutineScope,
        triggerSource: String? = null,
    ): QuickRoutineStartResult {
        if (policy.killSwitchEngaged.value) {
            policy.recordAuditEvent(
                clientName = clientName,
                action = "ROUTINE_BLOCKED",
                summary = "${routine.name} blocked by Emergency Kill Switch",
                decision = PcAutomationAuditDecision.KILLED,
                note = KILL_SWITCH_REASON,
            )
            _status.value = QuickRoutineStatus.Cancelled(
                routineId = routine.id,
                routineName = routine.name,
                completedSteps = 0,
                totalSteps = routine.steps.size,
                reason = KILL_SWITCH_REASON,
            )
            return QuickRoutineStartResult.BLOCKED_BY_KILL_SWITCH
        }
        synchronized(stateLock) {
            if (!runningFlag.compareAndSet(false, true)) {
                return QuickRoutineStartResult.ALREADY_RUNNING
            }
            stopRequested.set(false)
            stopReason = DEFAULT_STOP_REASON
            val firstStep = routine.steps.firstOrNull()
            if (firstStep != null) {
                _status.value = QuickRoutineStatus.Running(
                    routineId = routine.id,
                    routineName = routine.name,
                    stepIndex = 1,
                    totalSteps = routine.steps.size,
                    stepLabel = firstStep.label,
                    stepToolName = firstStep.toolName,
                    triggerSource = triggerSource,
                )
            }
            val job = scope.launch {
                executeOwned(routine, triggerSource)
            }
            activeJob = job
            job.invokeOnCompletion {
                synchronized(stateLock) {
                    if (activeJob === job) {
                        activeJob = null
                        runningFlag.set(false)
                    }
                }
            }
            return QuickRoutineStartResult.STARTED
        }
    }

    /**
     * Run [routine] sequentially on the caller's coroutine. Returns the terminal
     * [QuickRoutineStatus], or the current active [QuickRoutineStatus] if another routine is
     * already running.
     */
    suspend fun run(
        routine: QuickRoutine,
        triggerSource: String? = null,
        clientNameOverride: String? = null,
    ): QuickRoutineStatus {
        if (!runningFlag.compareAndSet(false, true)) {
            return _status.value
        }
        stopRequested.set(false)
        stopReason = DEFAULT_STOP_REASON
        return executeOwned(
            routine = routine,
            triggerSource = triggerSource,
            clientNameOverride = clientNameOverride,
        )
    }

    /** Cancel any in-progress routine, halt movement, and record the cancellation. */
    fun stop(reason: String = DEFAULT_STOP_REASON) {
        val currentStatus = _status.value
        val wasRunning = runningFlag.get()
        stopReason = reason
        stopRequested.set(true)

        val jobToCancel = synchronized(stateLock) { activeJob }
        jobToCancel?.cancel(CancellationException(reason))

        if (wasRunning && currentStatus is QuickRoutineStatus.Running) {
            executor.onKillSwitchTriggered()
            policy.recordAuditEvent(
                clientName = clientName,
                action = "ROUTINE_CANCELLED",
                summary = "${currentStatus.routineName} cancelled at step ${currentStatus.stepIndex}/${currentStatus.totalSteps}",
                decision = PcAutomationAuditDecision.DENIED_BY_USER,
                note = reason,
            )
            _status.value = QuickRoutineStatus.Cancelled(
                routineId = currentStatus.routineId,
                routineName = currentStatus.routineName,
                completedSteps = (currentStatus.stepIndex - 1).coerceAtLeast(0),
                totalSteps = currentStatus.totalSteps,
                reason = reason,
            )
        }
    }

    /** Called when the Emergency Kill Switch is engaged to immediately halt any active routine. */
    fun onKillSwitchTriggered() {
        val currentStatus = _status.value
        stopReason = KILL_SWITCH_REASON
        stopRequested.set(true)

        val jobToCancel = synchronized(stateLock) { activeJob }
        jobToCancel?.cancel(CancellationException(KILL_SWITCH_REASON))
        executor.onKillSwitchTriggered()

        if (currentStatus is QuickRoutineStatus.Running) {
            _status.value = QuickRoutineStatus.Cancelled(
                routineId = currentStatus.routineId,
                routineName = currentStatus.routineName,
                completedSteps = (currentStatus.stepIndex - 1).coerceAtLeast(0),
                totalSteps = currentStatus.totalSteps,
                reason = KILL_SWITCH_REASON,
            )
        }
    }

    /** Dismiss a terminal status (`Completed`, `Cancelled`, `Failed`) back to [QuickRoutineStatus.Idle]. */
    fun dismissStatus() {
        if (_status.value !is QuickRoutineStatus.Running) {
            _status.value = QuickRoutineStatus.Idle
        }
    }

    private suspend fun executeOwned(
        routine: QuickRoutine,
        triggerSource: String? = null,
        clientNameOverride: String? = null,
    ): QuickRoutineStatus {
        val effectiveClientName = clientNameOverride?.takeIf { it.isNotBlank() } ?: clientName
        var completedSteps = 0
        try {
            val forbiddenStep = routine.steps.firstOrNull { step ->
                !isToolAllowedInRoutine(step.toolName)
            }
            if (forbiddenStep != null) {
                val failed = QuickRoutineStatus.Failed(
                    routineId = routine.id,
                    routineName = routine.name,
                    failedStepIndex = routine.steps.indexOf(forbiddenStep) + 1,
                    totalSteps = routine.steps.size,
                    failedStepLabel = forbiddenStep.label,
                    failedToolName = forbiddenStep.toolName,
                    errorMessage = "Blocked: Quick Routines cannot execute world-building or restricted tool '${forbiddenStep.toolName}'.",
                )
                _status.value = failed
                return failed
            }

            if (policy.killSwitchEngaged.value) {
                policy.recordAuditEvent(
                    clientName = effectiveClientName,
                    action = "ROUTINE_BLOCKED",
                    summary = "${routine.name} blocked by Emergency Kill Switch",
                    decision = PcAutomationAuditDecision.KILLED,
                    note = KILL_SWITCH_REASON,
                )
                val cancelled = QuickRoutineStatus.Cancelled(
                    routineId = routine.id,
                    routineName = routine.name,
                    completedSteps = 0,
                    totalSteps = routine.steps.size,
                    reason = KILL_SWITCH_REASON,
                )
                _status.value = cancelled
                return cancelled
            }

            for ((idx, step) in routine.steps.withIndex()) {
                currentCoroutineContext().ensureActive()

                if (policy.killSwitchEngaged.value) {
                    val cancelled = QuickRoutineStatus.Cancelled(
                        routineId = routine.id,
                        routineName = routine.name,
                        completedSteps = completedSteps,
                        totalSteps = routine.steps.size,
                        reason = KILL_SWITCH_REASON,
                    )
                    _status.value = cancelled
                    return cancelled
                }

                if (stopRequested.get()) {
                    val cancelled = QuickRoutineStatus.Cancelled(
                        routineId = routine.id,
                        routineName = routine.name,
                        completedSteps = completedSteps,
                        totalSteps = routine.steps.size,
                        reason = stopReason,
                    )
                    _status.value = cancelled
                    return cancelled
                }

                _status.value = QuickRoutineStatus.Running(
                    routineId = routine.id,
                    routineName = routine.name,
                    stepIndex = idx + 1,
                    totalSteps = routine.steps.size,
                    stepLabel = step.label,
                    stepToolName = step.toolName,
                    triggerSource = triggerSource,
                )

                val result = policy.authorizeAndExecuteStep(
                    clientName = effectiveClientName,
                    step = step,
                    executor = executor,
                )

                if (policy.killSwitchEngaged.value) {
                    val cancelled = QuickRoutineStatus.Cancelled(
                        routineId = routine.id,
                        routineName = routine.name,
                        completedSteps = completedSteps,
                        totalSteps = routine.steps.size,
                        reason = KILL_SWITCH_REASON,
                    )
                    _status.value = cancelled
                    return cancelled
                }

                if (stopRequested.get()) {
                    val cancelled = QuickRoutineStatus.Cancelled(
                        routineId = routine.id,
                        routineName = routine.name,
                        completedSteps = completedSteps,
                        totalSteps = routine.steps.size,
                        reason = stopReason,
                    )
                    _status.value = cancelled
                    return cancelled
                }

                if (result.isError) {
                    val failed = QuickRoutineStatus.Failed(
                        routineId = routine.id,
                        routineName = routine.name,
                        failedStepIndex = idx + 1,
                        totalSteps = routine.steps.size,
                        failedStepLabel = step.label,
                        failedToolName = step.toolName,
                        errorMessage = result.text,
                    )
                    _status.value = failed
                    return failed
                }

                completedSteps = idx + 1
            }

            val completed = QuickRoutineStatus.Completed(
                routineId = routine.id,
                routineName = routine.name,
                stepsExecuted = completedSteps,
                summary = triggerSource ?: "${routine.name} complete ($completedSteps steps)",
                triggerSource = triggerSource,
            )
            _status.value = completed
            return completed
        } catch (e: CancellationException) {
            if (_status.value !is QuickRoutineStatus.Cancelled) {
                _status.value = QuickRoutineStatus.Cancelled(
                    routineId = routine.id,
                    routineName = routine.name,
                    completedSteps = completedSteps,
                    totalSteps = routine.steps.size,
                    reason = if (policy.killSwitchEngaged.value) KILL_SWITCH_REASON else stopReason,
                )
            }
            throw e
        } finally {
            synchronized(stateLock) {
                activeJob = null
                runningFlag.set(false)
            }
        }
    }

    companion object {
        const val DEFAULT_CLIENT_NAME = "Quick Routine"
        const val DEFAULT_STOP_REASON = "Stopped by user"
        const val KILL_SWITCH_REASON = "Halted by Emergency Kill Switch"

        /**
         * Returns `true` iff [toolName] is a known non-destructive tool allowed inside manual and
         * automated routines (never `WORLD_BUILD` or `requireConfirmationFloor`).
         */
        fun isToolAllowedInRoutine(toolName: String): Boolean {
            val def = PcAutomationToolCatalog.TOOLS_BY_NAME[toolName] ?: return false
            return def.category != PcAutomationToolCategory.WORLD_BUILD && !def.requireConfirmationFloor
        }
    }
}

/** Event emitted by [AutomationRuleEngine] when an automatic rule fires or is blocked. */
sealed class AutomationRuleEvent {
    data class Fired(
        val rule: AutomationRule,
        val routine: QuickRoutine,
        val reason: String,
        val triggeredAtMs: Long,
    ) : AutomationRuleEvent()

    data class Blocked(
        val rule: AutomationRule,
        val reason: String,
        val timestampMs: Long,
    ) : AutomationRuleEvent()
}

/**
 * Pure-JVM event-driven automation engine evaluating [AutomationRule] bindings against
 * debounced transitions from region, parcel, power saver, and window focus snapshots.
 */
class AutomationRuleEngine(
    private val runner: QuickRoutineRunner,
    private val policy: PcAutomationPolicyController,
    private val scope: CoroutineScope,
    private val rulesProvider: () -> List<AutomationRule>,
    private val routinesProvider: () -> List<QuickRoutine>,
    private val onBeforeExecute: ((AutomationRule, QuickRoutine, String) -> Unit)? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var previousSnapshot: AutomationContextSnapshot? = null
    private val pendingJobs = LinkedHashMap<String, Job>()
    private val lastFiredAtMs = LinkedHashMap<String, Long>()

    private val _events = MutableSharedFlow<AutomationRuleEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<AutomationRuleEvent> = _events.asSharedFlow()

    /**
     * Feed a new [AutomationContextSnapshot]. The first snapshot establishes the baseline without
     * firing rules; subsequent transitions schedule debounced rule evaluations.
     */
    fun onContextChanged(next: AutomationContextSnapshot) {
        if (policy.killSwitchEngaged.value) {
            synchronized(lock) {
                cancelAllPendingLocked()
                previousSnapshot = next
            }
            return
        }

        val prev: AutomationContextSnapshot?
        val gridChanged: Boolean
        synchronized(lock) {
            prev = previousSnapshot
            gridChanged = prev != null &&
                !prev.gridScope.isNullOrBlank() &&
                !next.gridScope.isNullOrBlank() &&
                !prev.gridScope.equals(next.gridScope, ignoreCase = true)
            if (gridChanged) {
                cancelAllPendingLocked()
            }
            previousSnapshot = next
        }
        if (prev == null || gridChanged) return

        val rules = rulesProvider()
        for (rule in rules) {
            if (!rule.enabled) {
                cancelPending(rule.id)
                continue
            }

            if (!isConditionActive(rule, next)) {
                cancelPending(rule.id)
                continue
            }

            val transitionReason = evaluateTransitionReason(rule, prev, next) ?: continue
            scheduleDebouncedExecution(rule, next, transitionReason)
        }
    }

    /** Immediately cancel all pending debounced triggers (e.g. when Kill Switch is engaged). */
    fun onKillSwitchTriggered() {
        synchronized(lock) {
            cancelAllPendingLocked()
        }
    }

    /** Reset pending triggers and baseline snapshot when the active grid changes. */
    fun onGridSwitched() {
        synchronized(lock) {
            cancelAllPendingLocked()
            previousSnapshot = null
        }
    }

    /** Cancel any pending trigger for [ruleId]. */
    fun cancelRule(ruleId: String) {
        cancelPending(ruleId)
    }

    /** Clear cooldown timestamps (primarily for testing or explicit user reset). */
    fun resetCooldowns() {
        synchronized(lock) {
            lastFiredAtMs.clear()
        }
    }

    private fun scheduleDebouncedExecution(
        rule: AutomationRule,
        expectedSnapshot: AutomationContextSnapshot,
        reason: String,
    ) {
        val nowMs = clockMs()
        synchronized(lock) {
            val lastFired = lastFiredAtMs[rule.id]
            if (lastFired != null && (nowMs - lastFired) < rule.cooldownMs) {
                return
            }
            pendingJobs.remove(rule.id)?.cancel()

            if (rule.debounceMs <= 0L) {
                executeRuleIfEligibleLocked(rule, expectedSnapshot, reason)
                return
            }

            val job = scope.launch {
                delay(rule.debounceMs)
                synchronized(lock) {
                    pendingJobs.remove(rule.id)
                    val current = previousSnapshot ?: return@launch
                    if (!isConditionActive(rule, current)) return@launch
                    val latestRule = rulesProvider().firstOrNull { it.id == rule.id } ?: return@launch
                    if (!latestRule.enabled) return@launch
                    executeRuleIfEligibleLocked(latestRule, current, reason)
                }
            }
            pendingJobs[rule.id] = job
        }
    }

    private fun executeRuleIfEligibleLocked(
        rule: AutomationRule,
        snapshot: AutomationContextSnapshot,
        reason: String,
    ) {
        val nowMs = clockMs()
        if (policy.killSwitchEngaged.value) {
            _events.tryEmit(
                AutomationRuleEvent.Blocked(
                    rule = rule,
                    reason = QuickRoutineRunner.KILL_SWITCH_REASON,
                    timestampMs = nowMs,
                ),
            )
            return
        }

        val lastFired = lastFiredAtMs[rule.id]
        if (lastFired != null && (nowMs - lastFired) < rule.cooldownMs) {
            return
        }

        val routine = routinesProvider().firstOrNull { it.id == rule.routineId } ?: return

        val forbiddenStep = routine.steps.firstOrNull { !QuickRoutineRunner.isToolAllowedInRoutine(it.toolName) }
        if (forbiddenStep != null) {
            val blockMsg = "Blocked automatic rule '${rule.name}': tool '${forbiddenStep.toolName}' is not permitted."
            policy.recordAuditEvent(
                clientName = AUTOMATION_CLIENT_NAME,
                action = "RULE_BLOCKED",
                summary = blockMsg,
                decision = PcAutomationAuditDecision.DENIED_BY_POLICY,
                note = rule.triggerType.name,
            )
            _events.tryEmit(AutomationRuleEvent.Blocked(rule, blockMsg, nowMs))
            return
        }

        if (rule.triggerType.blocksTeleportSteps && AutomationStepBuilders.containsTeleportStep(routine)) {
            val blockMsg = "Blocked automatic rule '${rule.name}': teleport steps are disallowed on ${rule.triggerType.name} triggers."
            policy.recordAuditEvent(
                clientName = AUTOMATION_CLIENT_NAME,
                action = "RULE_LOOP_GUARD",
                summary = blockMsg,
                decision = PcAutomationAuditDecision.DENIED_BY_POLICY,
                note = "teleport_loop_guard",
            )
            _events.tryEmit(AutomationRuleEvent.Blocked(rule, blockMsg, nowMs))
            return
        }

        if (!isConditionActive(rule, snapshot)) return

        onBeforeExecute?.invoke(rule, routine, reason)
        val started = runner.start(routine = routine, scope = scope, triggerSource = reason)
        if (started) {
            lastFiredAtMs[rule.id] = nowMs
            _events.tryEmit(
                AutomationRuleEvent.Fired(
                    rule = rule,
                    routine = routine,
                    reason = reason,
                    triggeredAtMs = nowMs,
                ),
            )
        }
    }

    private fun cancelPending(ruleId: String) {
        synchronized(lock) {
            pendingJobs.remove(ruleId)?.cancel()
        }
    }

    private fun cancelAllPendingLocked() {
        for (job in pendingJobs.values) {
            job.cancel()
        }
        pendingJobs.clear()
    }

    private fun isConditionActive(
        rule: AutomationRule,
        snapshot: AutomationContextSnapshot,
    ): Boolean {
        if (!matchesGridScope(rule, snapshot)) return false
        return when (rule.triggerType) {
            AutomationTriggerType.REGION_ENTER -> matchesLocation(rule.matchValue, snapshot.regionName)
            AutomationTriggerType.PARCEL_ENTER -> matchesLocation(rule.matchValue, snapshot.parcelName)
            AutomationTriggerType.BATTERY_SAVER -> snapshot.batterySaverActive
            AutomationTriggerType.THERMAL_THROTTLE -> snapshot.thermalThrottlingActive
            AutomationTriggerType.BATTERY_OR_THERMAL -> snapshot.batterySaverActive || snapshot.thermalThrottlingActive
            AutomationTriggerType.APP_BACKGROUND -> !snapshot.appInForeground
        }
    }

    private fun evaluateTransitionReason(
        rule: AutomationRule,
        prev: AutomationContextSnapshot,
        next: AutomationContextSnapshot,
    ): String? {
        if (!matchesGridScope(rule, next)) return null
        return when (rule.triggerType) {
            AutomationTriggerType.REGION_ENTER -> {
                val regionChanged = next.regionHandle != prev.regionHandle ||
                    !next.regionName.equals(prev.regionName, ignoreCase = true)
                if (regionChanged && matchesLocation(rule.matchValue, next.regionName)) {
                    "${rule.name} ran on arrival at ${next.regionName.orEmpty().ifBlank { "region" }}"
                } else {
                    null
                }
            }

            AutomationTriggerType.PARCEL_ENTER -> {
                val parcelChanged = next.parcelLocalId != prev.parcelLocalId ||
                    next.regionHandle != prev.regionHandle ||
                    !next.parcelName.equals(prev.parcelName, ignoreCase = true)
                if (parcelChanged && matchesLocation(rule.matchValue, next.parcelName)) {
                    "${rule.name} ran on entering ${next.parcelName.orEmpty().ifBlank { "parcel" }}"
                } else {
                    null
                }
            }

            AutomationTriggerType.BATTERY_SAVER -> {
                if (!prev.batterySaverActive && next.batterySaverActive) {
                    "${rule.name} ran when Battery Saver activated"
                } else {
                    null
                }
            }

            AutomationTriggerType.THERMAL_THROTTLE -> {
                if (!prev.thermalThrottlingActive && next.thermalThrottlingActive) {
                    "${rule.name} ran on thermal throttling"
                } else {
                    null
                }
            }

            AutomationTriggerType.BATTERY_OR_THERMAL -> {
                val prevActive = prev.batterySaverActive || prev.thermalThrottlingActive
                val nextActive = next.batterySaverActive || next.thermalThrottlingActive
                if (!prevActive && nextActive) {
                    val cause = if (next.thermalThrottlingActive) "thermal throttling" else "Battery Saver"
                    "${rule.name} ran on $cause"
                } else {
                    null
                }
            }

            AutomationTriggerType.APP_BACKGROUND -> {
                if (prev.appInForeground && !next.appInForeground) {
                    "${rule.name} ran when window lost focus"
                } else {
                    null
                }
            }
        }
    }

    private fun matchesGridScope(
        rule: AutomationRule,
        snapshot: AutomationContextSnapshot,
    ): Boolean {
        val ruleScope = rule.gridScope.trim()
        if (ruleScope.isEmpty()) return true
        val snapshotScope = snapshot.gridScope?.trim().orEmpty()
        if (snapshotScope.isEmpty()) return false
        return ruleScope.equals(snapshotScope, ignoreCase = true)
    }

    private fun matchesLocation(matchValue: String, actualName: String?): Boolean {
        val candidate = actualName?.trim().orEmpty()
        if (candidate.isEmpty()) return false
        val filter = matchValue.trim()
        if (filter.isEmpty()) return true
        return candidate.contains(filter, ignoreCase = true)
    }

    companion object {
        const val AUTOMATION_CLIENT_NAME = "Auto Rule"
    }
}

/**
 * Live desktop [PcAutomationStepExecutor] bridging safe routine steps onto
 * `ViewerSession`, `PcQuickPrefsHost`, `TeleportNavigationCoordinator`, `PcAoHost`,
 * and `PcOutfitsSession`.
 */
class PcSessionAutomationExecutor(
    private val session: ViewerSession,
    private val quickPrefsHostProvider: () -> PcQuickPrefsHost?,
    private val teleportNavProvider: () -> TeleportNavigationCoordinator?,
    private val aoHostProvider: () -> PcAoHost?,
    private val outfitsSessionProvider: () -> PcOutfitsSession?,
    private val rlvaStatusSummaryProvider: () -> String = { "RLVa inactive" },
    private val onStopMovement: () -> Unit = { runCatching { session.standUp() } },
    private val onQuickPrefsChanged: () -> Unit = {},
) : PcAutomationStepExecutor {

    override fun onKillSwitchTriggered() {
        runCatching { onStopMovement() }
    }

    override suspend fun executeStep(step: QuickRoutineStep): PcAutomationToolResult {
        PcAutomationStepSupport.unsupportedReasonForTool(step.toolName)?.let { reason ->
            return PcAutomationToolResult(reason, isError = true)
        }
        return when (step.toolName) {
            "wear_or_detach_inventory" -> executeOutfit(step)
            "select_ao_set" -> executeAoSet(step)
            AutomationStepBuilders.TELEPORT_TOOL_NAME -> executeTeleport(step)
            AutomationStepBuilders.TELEPORT_HISTORY_TOOL_NAME -> executeTeleportHistory(step)
            "send_social_message" -> executePresence(step)
            "set_camera_preset" -> executeCameraPreset(step)
            "configure_viewer_settings" -> executeGraphics(step)
            "stop_movement" -> {
                onStopMovement()
                PcAutomationToolResult("Stopped avatar movement.")
            }
            "apply_avatar_pose" -> executeAvatarPose(step)
            "get_avatar_status" -> {
                val region = session.region.value?.name?.ifBlank { "Unknown" } ?: "Disconnected"
                PcAutomationToolResult("Region: $region · ${rlvaStatusSummaryProvider()}")
            }
            "get_nearby_avatars" -> {
                val count = session.nearby.value.size
                PcAutomationToolResult("Nearby avatars: $count")
            }
            else -> PcAutomationToolResult("Unsupported routine step '${step.toolName}'.", isError = true)
        }
    }

    private suspend fun executeOutfit(step: QuickRoutineStep): PcAutomationToolResult {
        val outfits = outfitsSessionProvider()
            ?: return PcAutomationToolResult("Outfits service is unavailable.", isError = true)
        val folderUuidRaw = step.stringArg("folderUuid")
        val query = step.stringArg("query")
        val replace = step.boolArg("replaceOutfit", default = true)
        val explicitId = folderUuidRaw.takeIf { it.isNotEmpty() }?.let { runCatching { Uuid.parse(it) }.getOrNull() }
        val targetFolderId = explicitId ?: run {
            val inv = session.inventory.value
            val outfitsRoot = inv.folders.values.firstOrNull { it.typeDefault == 48 || it.name.equals("My Outfits", ignoreCase = true) }
            val candidates = inv.folders.values.filter { f ->
                outfitsRoot == null || f.parentId == outfitsRoot.id
            }
            candidates.firstOrNull { f ->
                query.isNotEmpty() && f.name.contains(query, ignoreCase = true)
            }?.id
        } ?: return PcAutomationToolResult("No matching outfit found for '${query.ifBlank { folderUuidRaw }}'.", isError = true)

        return outfits.wearOutfit(targetFolderId, replace = replace).fold(
            onSuccess = { msg -> PcAutomationToolResult(msg) },
            onFailure = { err -> PcAutomationToolResult(err.message ?: "Failed to wear outfit.", isError = true) },
        )
    }

    private fun executeAoSet(step: QuickRoutineStep): PcAutomationToolResult {
        val aoHost = aoHostProvider()
            ?: return PcAutomationToolResult("Animation Override host is unavailable.", isError = true)
        val setId = step.stringArg("setId")
        val setName = step.stringArg("setName")
        val enabled = step.boolArg("enabled", default = true)
        val sets = aoHost.profile.sets
        val target = when {
            setId.isNotEmpty() -> sets.firstOrNull { it.id == setId }
            setName.isNotEmpty() -> sets.firstOrNull { it.name.equals(setName, ignoreCase = true) }
                ?: sets.firstOrNull { it.name.contains(setName, ignoreCase = true) }
            else -> sets.firstOrNull()
        } ?: return PcAutomationToolResult("AO set '${setName.ifBlank { setId }}' not found.", isError = true)

        aoHost.selectAoSet(target.id)
        aoHost.setAoEnabled(enabled)
        return PcAutomationToolResult("AO set '${target.name}' ${if (enabled) "enabled" else "disabled"}.")
    }

    private fun executeTeleport(step: QuickRoutineStep): PcAutomationToolResult {
        val dest = step.stringArg("destination")
        if (dest.isBlank()) {
            return PcAutomationToolResult("Teleport destination is empty.", isError = true)
        }
        val landmarks = runCatching { session.landmarks() }.getOrNull().orEmpty()
        val matchedLm = landmarks.firstOrNull { lm ->
            lm.id.toString().equals(dest, ignoreCase = true) ||
                lm.name.equals(dest, ignoreCase = true)
        }
        if (matchedLm != null) {
            val nav = teleportNavProvider()
            if (nav != null) {
                nav.teleportToLandmark(matchedLm.id, matchedLm.name)
            } else {
                session.teleportToLandmark(matchedLm.id)
            }
            return PcAutomationToolResult("Teleporting to landmark '${matchedLm.name}'…")
        }
        val nav = teleportNavProvider()
            ?: return PcAutomationToolResult("Teleport navigation coordinator is unavailable.", isError = true)
        return when (val res = nav.teleportToInput(dest)) {
            is TeleportResolution.Target -> PcAutomationToolResult("Teleporting to ${res.location.toDisplayLabel()}…")
            is TeleportResolution.Unavailable -> PcAutomationToolResult(res.reason, isError = true)
        }
    }

    private fun executeTeleportHistory(step: QuickRoutineStep): PcAutomationToolResult {
        val action = step.stringArg("action").lowercase(Locale.ROOT)
        if (action != "home") {
            return PcAutomationToolResult("Unsupported teleport history action '$action'.", isError = true)
        }
        val nav = teleportNavProvider()
        if (nav != null) {
            nav.teleportHome()
        } else {
            session.teleportHome()
        }
        return PcAutomationToolResult("Teleporting Home…")
    }

    private fun executePresence(step: QuickRoutineStep): PcAutomationToolResult {
        val host = quickPrefsHostProvider()
            ?: return PcAutomationToolResult("Quick Prefs host is unavailable.", isError = true)
        val status = when (step.stringArg("presence").lowercase(Locale.ROOT)) {
            "away" -> PcPresenceStatus.AWAY
            "busy" -> PcPresenceStatus.BUSY
            else -> PcPresenceStatus.ONLINE
        }
        host.setPresenceStatus(status)
        onQuickPrefsChanged()
        return PcAutomationToolResult("Presence set to ${status.label}.")
    }

    private fun executeCameraPreset(step: QuickRoutineStep): PcAutomationToolResult {
        val host = quickPrefsHostProvider()
            ?: return PcAutomationToolResult("Camera controls are unavailable (3D view not active).", isError = true)
        val raw = step.stringArg("preset").lowercase(Locale.ROOT)
        when (raw) {
            "reset" -> {
                host.resetCamera()
                onQuickPrefsChanged()
                return PcAutomationToolResult("Camera reset to default.")
            }
            "mouselook" -> return PcAutomationToolResult(PcQuickPrefsAvailability.MOUSELOOK_BLOCKED_REASON, isError = true)
        }
        val preset = when (raw) {
            "front" -> PcQuickCameraPreset.FRONT
            "side" -> PcQuickCameraPreset.SIDE
            "overhead" -> PcQuickCameraPreset.OVERHEAD
            else -> PcQuickCameraPreset.REAR
        }
        host.applyCameraPreset(preset)
        onQuickPrefsChanged()
        return PcAutomationToolResult("Camera preset applied: ${preset.label}.")
    }

    private fun executeGraphics(step: QuickRoutineStep): PcAutomationToolResult {
        val host = quickPrefsHostProvider()
            ?: return PcAutomationToolResult("Graphics controls are unavailable.", isError = true)
        val preset = step.stringArg("graphicsPreset").lowercase(Locale.ROOT)
        val drawDistance = step.intArg("drawDistanceMeters")
        val hasBatteryArg = step.arguments.containsKey("batterySaverEnabled")
        val batteryArg = step.boolArg("batterySaverEnabled", default = false)

        val notes = mutableListOf<String>()
        when (preset) {
            "low" -> {
                if (drawDistance == null) host.setDrawDistanceMeters(64)
                host.setGlowOn(false)
                host.setBatterySaverEnabled(true)
                notes += "Low graphics"
            }
            "medium" -> {
                if (drawDistance == null) host.setDrawDistanceMeters(128)
                host.setBatterySaverEnabled(false)
                notes += "Medium graphics"
            }
            "high", "ultra" -> {
                if (drawDistance == null) host.setDrawDistanceMeters(256)
                host.setGlowOn(true)
                host.setBatterySaverEnabled(false)
                notes += "High graphics"
            }
        }
        if (drawDistance != null) {
            host.setDrawDistanceMeters(drawDistance)
            notes += "${LodUi.clampDrawDistance(drawDistance)} m draw"
        }
        if (hasBatteryArg) {
            host.setBatterySaverEnabled(batteryArg)
            notes += if (batteryArg) "Battery Saver on" else "Battery Saver off"
        }
        onQuickPrefsChanged()
        return PcAutomationToolResult(
            if (notes.isEmpty()) "Viewer settings unchanged." else "Applied ${notes.joinToString(", ")}.",
        )
    }

    private fun executeAvatarPose(step: QuickRoutineStep): PcAutomationToolResult {
        val preset = step.stringArg("preset").lowercase(Locale.ROOT).ifBlank { "reset" }
        if (preset == "reset") {
            runCatching { session.stopAllAnimations() }
            runCatching { session.standUp() }
            return PcAutomationToolResult("Avatar pose reset (stopped animations and stood up).")
        }
        val animItem = session.inventory.value.items.values.asSequence().flatten().firstOrNull { item ->
            item.assetType == 20 && item.assetId != null && item.name.contains(preset, ignoreCase = true)
        }
        val animAssetId = animItem?.assetId
        if (animItem != null && animAssetId != null) {
            runCatching { session.startAnimation(animAssetId) }
            return PcAutomationToolResult("Applied pose animation '${animItem.name}'.")
        }
        return PcAutomationToolResult("No animation matching pose '$preset' found in inventory.", isError = true)
    }
}
