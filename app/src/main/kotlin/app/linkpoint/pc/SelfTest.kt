package app.linkpoint.pc

import app.linkpoint.core.cmdline.CmdLine
import app.linkpoint.core.diagnostics.BugReport
import app.linkpoint.core.diagnostics.BugReportJson
import app.linkpoint.core.diagnostics.BugReportKind
import app.linkpoint.core.diagnostics.DiagnosticsReporter
import app.linkpoint.core.diagnostics.LogBuffer
import app.linkpoint.core.diagnostics.LpLog
import app.linkpoint.core.diagnostics.ReportRedactor
import app.linkpoint.core.cmdline.CmdLineSettings
import app.linkpoint.core.filter.FieldMatchKind
import app.linkpoint.core.filter.FilterLogEntry
import app.linkpoint.core.filter.MessageHaystack
import app.linkpoint.core.filter.MessageRule
import app.linkpoint.core.filter.MessageRuleEngine
import app.linkpoint.core.filter.MessageSourceType
import app.linkpoint.core.filter.OmnifilterNotecard
import app.linkpoint.core.filter.OmnifilterRuleSet
import app.linkpoint.core.filter.OmnifilterSettings
import app.linkpoint.core.ViewerIdentity
import app.linkpoint.core.im.ChatHistoryCsv
import app.linkpoint.core.im.ChatHistoryProtocol
import app.linkpoint.core.im.ChatHistoryStore
import app.linkpoint.core.im.LiveOccurrence
import app.linkpoint.core.im.LiveTimeSource
import app.linkpoint.core.im.ServiceChatRow
import app.linkpoint.core.im.createdAtUnix
import app.linkpoint.core.im.directConversationId
import app.linkpoint.core.im.filterDuplicates
import app.linkpoint.core.im.interleaveHistory
import app.linkpoint.core.im.mergeHistoryRows
import app.linkpoint.core.im.parseTimeUuid
import app.linkpoint.core.login.CredentialPrefill
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.JoinFlow
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.macro.MacroActions
import app.linkpoint.core.macro.MacroCallbackKind
import app.linkpoint.core.macro.MacroEngine
import app.linkpoint.core.macro.MacroError
import app.linkpoint.core.macro.MacroOutcome
import app.linkpoint.core.macro.MacroRunResult
import app.linkpoint.core.macro.MacroSettings
import app.linkpoint.core.macro.MacroSource
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupChatInvite
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.GroupNoticeAttachment
import app.linkpoint.core.model.GroupNoticeSummary
import app.linkpoint.core.mute.MuteType
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.input.GameControl
import app.linkpoint.core.input.GameControlAxisOptions
import app.linkpoint.core.input.GameControlButton
import app.linkpoint.core.input.GameControlMiscAction
import app.linkpoint.core.input.GameControlMode
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.money.MoneyTransactionType
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.mode.CameraOffset
import app.linkpoint.core.mode.TextModeSettings
import app.linkpoint.core.mode.ViewerMode
import app.linkpoint.core.mode.ViewerModeState
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundEvent
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.audio.SoundScene
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.Sky
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.render.JellyReason
import app.linkpoint.core.render.RenderComplexityMode
import app.linkpoint.core.render.RenderDecision
import app.linkpoint.core.render.RenderDecisionInputs
import app.linkpoint.core.render.RenderExceptions
import app.linkpoint.core.render.RenderInfoRegionReport
import app.linkpoint.core.render.RenderOthersMode
import app.linkpoint.core.render.RenderSettings
import app.linkpoint.core.render.VisualMuteSettings
import app.linkpoint.core.render.computeTooSlow
import app.linkpoint.core.render.computeUpdatePeriod
import app.linkpoint.core.render.decideRender
import app.linkpoint.core.render.isTooComplex
import app.linkpoint.core.render.isTooSlow
import app.linkpoint.core.render.isVisuallyMuted
import app.linkpoint.core.render.jellyColor
import app.linkpoint.core.render.shouldImpostor
import app.linkpoint.core.render.shouldNotifyRegion
import app.linkpoint.core.render.updateImpostorRendering
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.macro.AllowAllMacroEnforcement
import app.linkpoint.core.macro.EnforcementDecision
import app.linkpoint.core.macro.MacroEnforcement
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.DirectorCurve
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MaterialOverride
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.DirectorFormat
import app.linkpoint.core.scene.DirectorFrameClock
import app.linkpoint.core.scene.DirectorJoint
import app.linkpoint.core.scene.DirectorKeyframe
import app.linkpoint.core.scene.DirectorLockResolver
import app.linkpoint.core.scene.DirectorLockTarget
import app.linkpoint.core.scene.DirectorPersistence
import app.linkpoint.core.scene.DirectorPlaybackMachine
import app.linkpoint.core.scene.DirectorPlaybackState
import app.linkpoint.core.scene.DirectorSampler
import app.linkpoint.core.scene.DirectorTrack
import app.linkpoint.core.scene.FakeDirectorClock
import app.linkpoint.core.scene.OrbitController
import app.linkpoint.core.scene.OrbitState
import app.linkpoint.core.scene.rollOf
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraPreset
import app.linkpoint.core.scene.CameraPresetSettings
import app.linkpoint.core.scene.CameraState
import app.linkpoint.core.scene.LeapCameraApi
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.AoAnimation
import app.linkpoint.core.scene.AoEngine
import app.linkpoint.core.scene.AoInventoryLayout
import app.linkpoint.core.scene.AoSet
import app.linkpoint.core.scene.AoSignaled
import app.linkpoint.core.scene.AoState
import app.linkpoint.core.scene.AoStateConfig
import app.linkpoint.core.scene.AoStep
import app.linkpoint.core.scene.AoToggle
import app.linkpoint.core.scene.AoTrack
import app.linkpoint.core.scene.BuiltInAnimations
import app.linkpoint.core.scene.CycleMode
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarSkeleton
import app.linkpoint.core.scene.BlackAndWhiteSettings
import app.linkpoint.core.scene.DepthOfFieldSettings
import app.linkpoint.core.scene.JointPose
import app.linkpoint.core.scene.LensFlareSettings
import app.linkpoint.core.scene.MotionBlurSettings
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PhotoSettings
import app.linkpoint.core.scene.Poser
import app.linkpoint.core.scene.PrimMesh
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.ShadowDistanceSettings
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VignetteSettings
import app.linkpoint.core.scene.mayaQuatXyz
import app.linkpoint.core.i18n.LanguagePreference
import app.linkpoint.core.i18n.LanguageResolver
import app.linkpoint.core.i18n.StringKeys
import app.linkpoint.core.i18n.StringsTable
import app.linkpoint.core.voice.TrustRank
import app.linkpoint.core.voice.VoiceModeration
import app.linkpoint.core.voice.VoiceProcessingSettings
import java.awt.event.KeyEvent
import java.io.File
import java.util.Properties
import app.linkpoint.base.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt
import java.nio.ByteOrder

/**
 * Non-network self-checks for the bridge app: grid selection, name parsing,
 * password hashing, login-request construction (through the real core),
 * config round-trip, and the MFA failure mapping. Run with `--selftest`.
 * No grid is contacted and no real credential is used.
 */
object SelfTest {
    private var failures = 0

    private fun check(name: String, ok: Boolean, detail: String = "") {
        if (ok) {
            println("PASS: $name")
        } else {
            failures++
            println("FAIL: $name${if (detail.isNotEmpty()) " ($detail)" else ""}")
        }
    }

    private fun waitUntil(timeoutMs: Long, cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(20)
        }
        return cond()
    }

    /** The smallest byte string the core's OggInfo accepts: one page carrying a Vorbis identification header. */
    private fun fakeOggBytes(): ByteArray {
        val body = ByteArray(30)
        body[0] = 1
        "vorbis".toByteArray(Charsets.ISO_8859_1).copyInto(body, 1)
        body[11] = 2 // channels
        body[12] = 0x44 // sample rate 44100 = 0xAC44, little-endian
        body[13] = 0xAC.toByte()
        body[29] = 1 // framing bit
        val page = ByteArray(27 + 1 + body.size)
        "OggS".toByteArray(Charsets.ISO_8859_1).copyInto(page, 0)
        page[5] = 2 // beginning-of-stream flag
        page[14] = 1 // serial number
        page[26] = 1 // one segment
        page[27] = body.size.toByte()
        body.copyInto(page, 28)
        return page
    }


    /** A real Ogg Vorbis file (0.1 s 440 Hz mono sine, 22050 Hz, libvorbis q0) for the 6.0.4 decoder regression check. */
    private val REAL_OGG_TONE_B64 =
            "T2dnUwACAAAAAAAAAAAx3G0SAAAAAPICz8oBHgF2b3JiaXMAAAAAASJWAAAAAAAAwF0AAAAAAACqAU9nZ1MAAAAAAAAAAAAAMdxt" +
            "EgEAAACYgZ4rDkD///////////////+aA3ZvcmJpcw0AAABMYXZmNjIuMTIuMTAyAQAAAB8AAABlbmNvZGVyPUxhdmM2Mi4yOC4x" +
            "MDIgbGlidm9yYmlzAQV2b3JiaXMiQkNWAQAIAACAIAoZxoDQkFUAABAAAEKIRsZQp5QEl4KFEEfEUIeQ81Bq6SB4SmHJmPQUaxBC" +
            "CN97z7333nsgNGQVAAAEAEAYBQ5i4DEJQgihGMUJUZwpCEIIYTkJlnIeOglC9yCEEC7n3nLuvfceCA1ZBQAAAgAwCCGEEEIIIYQQ" +
            "QgoppRRSiimmmGLKMcccc8wxyCCDDDropJNOMqmkk44yyaij1FpKLcUUU2y5xVhrrTXn3GtQyhhjjDHGGGOMMcYYY4wxxghCQ1YB" +
            "ACAAAIRBBhlkEEIIIYUUUoopphxzzDHHgNCQVQAAIACAAAAAAEeRFMmRHMmRJEmyJEvSJM/yLM/yLE8TNVFTRVV1Vdu1fduXfdt3" +
            "ddm3fdl2dVmXZVl3bVuXdVfXdV3XdV3XdV3XdV3XdV3XdSA0ZBUAIAEAoCM5jiM5jiM5kiMpkgKEhqwCAGQAAAQA4CiO4jiSIzmW" +
            "Y0mWpEma5Vme5WmeJmqiB4SGrAIAAAEABAAAAAAAoCiK4iiOI0mWpWma56meKIqmqqqiaaqqqpqmaZqmaZqmaZqmaZqmaZqmaZqm" +
            "aZqmaZqmaZqmaZqmaZpAaMgqAEACAEDHcRzHURzHcRzJkSQJCA1ZBQDIAAAIAMBQFEeRHMuxJM3SLM/yNNEzPVeUTd3UVRsIDVkF" +
            "AAACAAgAAAAAAMDxHM/xHE/yJM/yHM/xJE/SNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TgNCQVQAA" +
            "AgAAIIhChjEgNGQVAAAEAIAQopEx1CklwaVgIcQRMdQh5DyUWjoInlJYMiY9xRqEEML33nPvvfceCA1ZBQAAAQAQRoGDGHhMghBC" +
            "KEZxQhRnCoIQQlhOgqWch06C0D0IIYTLubece++9B0JDVgEAgAAADEIIIYQQQgghhJBCSimFlGKKKaaYcswxxxxzDDLIIIMOOumk" +
            "k0wq6aSjTDLqKLWWUksxxRRbbjHWWmvNOfcalDLGGGOMMcYYY4wxxhhjjDGC0JBVAAAIAABhkEEGGYQQQkghhZRiiinHHHPMMSA0" +
            "ZBUAAAgAIAAAAMBRJEVyJEdyJEmSLMmSNMmzPMuzPMvTRE3UVFFVXdV2bd/2Zd/2XV32bV+2XV3WZVnWXdvWZd3VdV3XdV3XdV3X" +
            "dV3XdV3XdR0IDVkFAEgAAOhIjuNIjuNIjuRIiqQAoSGrAAAZAAABADiKoziO5EiO5ViSJWmSZnmWZ3map4ma6AGhIasAAEAAAAEA" +
            "AAAAACiKojiK40iSZWma5nmqJ4qiqaqqaJqqqqqmaZqmaZqmaZqmaZqmaZqmaZqmaZqmaZqmaZqmaZqmaZomEBqyCgCQAADQcRzH" +
            "cRTHcRxHciRJAkJDVgEAMgAAAgAwFMVRJMdyLEmzNMuzPE30TM8VZVM3ddUGQkNWAQCAAAACAAAAAABwPMdzPMeTPMmzPMdzPMmT" +
            "NE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNE3TNCA0ZCUAAAQAgCDHtIMkCYSgguQZxBzEpBmFoILkOgYl" +
            "xeQhp6Bi5DnJmEHkgtJFpiIIDVkRAEQBAADGIMYQc8g5J6WTFDnnpHRSGgihpY5SZ6m0WmLMKJXaUq0NhI5SSC2jVGItrXbUSq0l" +
            "tgIAAAIcAAACLIRCQ1YEAFEAAIQxSCmkFGKMOcgcRIwx6BhkhjEGIXNOQccchVQqBx11UFLDGHOOQaigg1Q6R5WDUFJHnQAAgAAH" +
            "AIAAC6HQkBUBQJwAgEGSNM3SNM+zNM/zPFFUVU8UVdUSPdP0TFNVPdNUVVM1ZVdUTVm2PNE0PdNUVc80VVU0Vdk1TdV1PVW1ZdNV" +
            "dVl0Vd12bdm3XVkWbk9VZVtUXVs3VVfWVVm2fVe2bV8SRVUVVdV1PVV1XdV1ddt0XV33VFV2TdeVZdN1bdl1ZVtXZVn4NVWVZdN1" +
            "bdl0Xdl2ZVe3VVnWbdF1fV2VZeE3Zdn3ZVvXfVm3lWF0XdtXZVn3TVkWftmWhd3VdV+YRFFVPVWVXVFVXdd0XVtXXde2NdWUXdN1" +
            "bdlUXVlWZVn3XVfWdU1VZdmUZds2XVeWVVn2dVeWdVt0XV03ZVn4VVfWdVe3jWO2bV8YXVf3TVnWfVWWdV/WdWGYddvXNVXVfVN2" +
            "feF0ZV3Yfd8YZl0Xjs91fV+VbeFYZdn4deEXllvXhd9zXV9XbdkYVtk2ht33jWH2feNYddsYZls3urpOGH5hOG7fOKq2LXR1W1he" +
            "3Tbqxk+4jd+oqaqvm65r/KYs+7qs28Jw+75yfK7r+6osG78q28Jv67py7L5P+VzXF1ZZFobVloVh1nVh2YVhqdq6Mry6bxyvrSvD" +
            "7QuN31eGqm0by6vbwjD7tvDbwm8cu7EzBgAADDgAAASYUAYKDVkRAMQJAFgkyfMsyxJFy7JEUTRFVRVFUVUtTTNNTfNMU9M80zRN" +
            "U3VF01RdS9NMU/M009Q8zTRN1XRV0zRlUzRN1zVV03ZFVZVl1ZVlWXVdXRZN05VF1XRl01RdWXVdV1ZdV5YlTTNNzfNMU/M80zRV" +
            "05VNU3Vdy/NUU/NE0/VEUVVVU1VdU1VlV/M8U/VETzU9UVRV0zVl1VRVWTZV05ZNU5Vl01Vt2VVlV5Zd2bZNVZVlUzVd2XRd13Zd" +
            "13Zd2RV2SdNMU/M809Q8TzVNU3VdU1Vd2fI81fREUVU1TzRVVVVd1zRVV7Y8z1Q9UVRVTdRU03RdWVZVU1ZF1bRlVVV12TRVWXZl" +
            "2bZd1XVlU1Vd2VRdWTZVU3ZdV7a5siqrnmnKsqmqtmyqquzKtm3rruvqtqiasmuaqmyrqqq7smvrvizLtiyqquuarirLpqrKtizL" +
            "ui7LtrCrrmvbpurKuivLdFm1Xd/2bbrquravyq6vu7Js667t6rJu277vmaYsm6op26aqyrIsu7Zty7IvjKbp2qar2rKpurLtuq6u" +
            "y7Js26JpyrKpuq5tqqYsy7Js+7Is27bqyrrs2rLtu64s27JtC7vsCrOvurKtu7JtC6ur2rbs2z5bV3VVAADAgAMAQIAJZaDQkJUA" +
            "QBQAAGAMY4xBaJRyzjkIjVLOOQchcw5CCKlkzkEIoaTMOQilpJQ5B6GUlEIIpaTUWgihlJRaKwAAoMABACDABk2JxQEKDVkJAKQC" +
            "ABgcR9NM03Vl2RgWyxJFVZVl2zaGxbJEUVVl2baFYxNFVZVl29Z1NFFUVVm2bd1XjlNVZdm2fV04MlVVlm1b130jVZZtW9eFoZIq" +
            "y7Zt675RSbZtXTeG46gk27bu+75xLPGFobAslfCVXzgqgQAA8AQHAKACG1ZHOCkaCyw0ZCUAkAEAABiklFFKKaOUUkopxpRSjAkA" +
            "ABhwAAAIMKEMFBqyIgCIAgAAnHPOOeecc84555xzzjnnnHPOOecYY4wxxhhjjDHGGGOMMcYYY4wxxhhjjDHGGGOMMcYEAOxEOADs" +
            "RFgIhYasBADCAQAAhBSCklIppZQSOeeklFJKKaWUyEEIpZRSSimlRNJJKaWUUkoppXFQSimllFJKKaGUUkoppZRSSgmllFJKKaWU" +
            "UkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWU" +
            "UkoBACYPDgBQCTbOsJJ0VjgaXGjISgAgNwAAUIo5xiSUkEpIJYQQSuUYhM5JCSm1VkIKrYQKOmido5BSS62VlEpJmYQQQiihhFJa" +
            "KSW1UjIIoYRQSgghpVJKCaFlUEIKJZSUUkkttFRKySCEUFoJqZXUWgollZRBKamEklIqrbWUSkqtg9JSKa211kpKIZWWUgelpJZS" +
            "KaW1FkprrbVOUiktpNZSa62VVkopnaWUSkmttZZaaymlVkIprbTSWikltdZSay2V1FpLraXWUmutpdZKKSWlllprrbWWWioptZRC" +
            "KaWVkkJqqaXWSiothNBSSaWVVlprKaWUSigllZRaKqm1llJopYXSSkklpZZKKiml1FIqoZQSUiqhldRSa6mllkoqLbXUUiuplJZK" +
            "SqkUAAB04AAAEGBEpYXYacaVR+CIQoYJKAAAEAQAGIiQmUCgAAoMZADAAUKCFABQWGAoXeiCECJIF0EWD1w4ceOJG07o0AYAGIiQ" +
            "mQChGCIkZAPABEWFdACwuMAoXeiCECJIF0EWD1w4ceOJG07o0AIBAAAAAAACAB8AAAcGEBHRXIbGBkeHxwdIiAgAAAAAAAAAAAAA" +
            "AIBPZ2dTAASdCAAAAAAAADHcbRICAAAAROesJQYaFxcXGyc6V+5oUgDKo3AEAW3/CQEAAIDI8zxStM9XA0pdyU5WAMnXoBoBAAAA" +
            "gJIAgHRHHyIGSl3JTusAktegGgEAAACAURMA1JZZRwhKXclOqQCSb4BqBAAAAACkBABMYZ1xAEJf7t6MUE75OiJHAPruCwAAADTz" +
            "T00z3+0mARZJw9mLFG/Q18wRgG79UlkoAABQ99m068R1JQu0Ji0+FTtp8RE7AQ=="

    fun run(): Int {
        println("linkpoint-pc bridge app selftest")
        println("================================")

        // Grid picker wiring.
        check("Agni preset is the Linden login URL",
            gridForSelection(Grid.AGNI.label, "").loginUrl == "https://login.agni.lindenlab.com/cgi-bin/login.cgi")
        check("OSGrid preset resolves", gridForSelection(Grid.OSGRID.label, "").key == "osgrid")
        check("local OpenSim preset is 127.0.0.1:9000",
            gridForSelection(LOCAL_GRID.label, "").loginUrl == "http://127.0.0.1:9000/")
        check("custom grid uses the typed URI",
            gridForSelection(CUSTOM_LABEL, "http://example.org:9000/").loginUrl == "http://example.org:9000/")

        // Name parsing through the core.
        check("parseName splits 'First Last'", LoginClient.parseName("First Last") == ("First" to "Last"))
        check("parseName splits 'first.last'", LoginClient.parseName("first.last") == ("first" to "last"))
        check("parseName defaults last name to Resident", LoginClient.parseName("Solo").second == "Resident")

        // Password hashing through the core: $1$ + md5 of the first 16 chars.
        val probe = "selftest-password-not-a-real-one"
        val hash = LoginClient.hashPassword(probe)
        check("password hash has the $1$ form", hash.startsWith("$1$") && hash.length == 35, hash)
        check("hash uses only the first 16 characters",
            LoginClient.hashPassword("0123456789abcdefX") == LoginClient.hashPassword("0123456789abcdefY"))
        check("hash differs for different passwords", LoginClient.hashPassword("alpha") != LoginClient.hashPassword("beta"))

        // Login-request construction through the core.
        val req = LoginRequest(
            grid = Grid.AGNI,
            username = "Selftest Resident",
            password = probe,
            deviceId = "selftest-device",
            platformVersion = platformVersion(),
        )
        val params = LoginClient.buildParams(req)
        check("request carries first/last name", params["first"] == "Selftest" && params["last"] == "Resident")
        check("request carries the hashed password", params["passwd"] == hash)
        check("raw password appears nowhere in the request",
            params.values.none { it.toString().contains(probe) })
        check("request channel is the viewer identity", params["channel"] == ViewerIdentity.CHANNEL)
        check("request start defaults to last location", params["start"] == "last")
        check("request platform_version is set", (params["platform_version"] as? String)?.isNotEmpty() == true)

        // MFA failure mapping through the core.
        val mfa = LoginClient.describeFailure(mapOf("reason" to "mfa_challenge", "message" to "challenge"))
        check("MFA challenge maps to mfaRequired", mfa.mfaRequired && mfa.code == "mfa_required")
        val bad = LoginClient.describeFailure(mapOf("reason" to "key", "message" to "no"))
        check("bad credentials map without MFA", !bad.mfaRequired && bad.code == "bad_credentials")

        // Config round-trip (pure functions; nothing is written to disk here).
        val cfg = AppConfig(gridKey = "custom", customUrl = "http://example.org:9000/", username = "Some One",
            deviceId = "device-123", mfaHash = "hash-abc")
        val back = AppConfig.fromProperties(cfg.toProperties())
        check("config round-trips", back == cfg)
        val sw = java.io.StringWriter()
        cfg.toProperties().store(sw, "")
        val serialized = sw.toString()
        check("config never contains a password field", !serialized.contains("password", ignoreCase = true))

        // A fresh config always has a device id (the core hashes it, never sends it raw).
        val fresh = AppConfig.fromProperties(Properties())
        check("fresh config generates a device id", fresh.deviceId.isNotBlank())

        // U-58 animesh settings: the shell persists the official viewer's
        // AnimatedObjects* values per account; the core owns the shape
        // and the defaults (D57.9 pattern, like the sound settings).
        val aniCfg = AppConfig(
            animeshAllowLeftClick = true, animeshMaxLegalOffset = 5.5f,
            animeshMaxLegalSize = 128.0f, animeshDebug = true,
        )
        val aniBack = AppConfig.fromProperties(aniCfg.toProperties())
        check(
            "config round-trips animesh settings",
            aniBack.animeshAllowLeftClick && aniBack.animeshMaxLegalOffset == 5.5f &&
                aniBack.animeshMaxLegalSize == 128.0f && aniBack.animeshDebug,
        )
        check(
            "config maps to the core AnimeshSettings",
            aniBack.toAnimeshSettings() == app.linkpoint.core.scene.AnimeshSettings(
                allowLeftClick = true, maxLegalOffset = 5.5f, maxLegalSize = 128.0f, debug = true,
            ),
        )
        val aniDefault = app.linkpoint.core.scene.AnimeshSettings.DEFAULT
        check(
            "AnimeshSettings.DEFAULT is the official viewer defaults",
            !aniDefault.allowLeftClick && aniDefault.maxLegalOffset == 3.0f &&
                aniDefault.maxLegalSize == 64.0f && !aniDefault.debug,
        )
        val aniCorrupt = Properties().apply {
            setProperty("animeshAllowLeftClick", "maybe")
            setProperty("animeshMaxLegalOffset", "not-a-number")
            setProperty("animeshMaxLegalSize", "not-a-number")
            setProperty("animeshDebug", "yes")
        }
        val aniFallback = AppConfig.fromProperties(aniCorrupt)
        check(
            "corrupt animesh settings fail open to viewer defaults",
            aniFallback.toAnimeshSettings() == app.linkpoint.core.scene.AnimeshSettings.DEFAULT,
        )
        val aniRange = Properties().apply {
            setProperty("animeshMaxLegalOffset", "99")
            setProperty("animeshMaxLegalSize", "0")
        }
        val aniClamped = AppConfig.fromProperties(aniRange)
        check(
            "out-of-range animesh settings clamp to the spinner range",
            aniClamped.animeshMaxLegalOffset == 30.0f && aniClamped.animeshMaxLegalSize == 1.0f,
        )

        // U-59 macros: the shell's automation-script file store
        // (MacroStore), the /lua console result formatting, and the core
        // engine through a recording fake — all offline, no grid, no
        // live sockets. The session-level macro tests live in the core's
        // MacroSessionTest (scripted socket only).
        val macroSettings = MacroSettings(
            automationScriptName = "automation.macro", commandPrefix = "/lua",
            acceptLslCommands = true, lslCommandPrefix = "/lua!", maxStepsPerRun = 500,
        )
        val macroBack = MacroSettings.parse(macroSettings.serialize())
        check("macro settings round-trip", macroBack == macroSettings)
        check("macro settings file header is the v1 marker",
            macroSettings.serialize().startsWith("# linkpoint-macro-settings v1"))
        val macroCorrupt = MacroSettings.parse(
            "# linkpoint-macro-settings v1\nautomation_script=\naccept_lsl_commands=maybe\nmax_steps_per_run=999999\n",
        )
        check("corrupt macro settings fail safe (LSL stays off, steps clamp)",
            !macroCorrupt.acceptLslCommands && macroCorrupt.maxStepsPerRun == 100_000 &&
                macroCorrupt.automationScriptName == "automation.macro")
        check("macro settings default is LSL off with /lua prefix",
            !MacroSettings.DEFAULT.acceptLslCommands && MacroSettings.DEFAULT.commandPrefix == "/lua" &&
                MacroSettings.DEFAULT.maxStepsPerRun == 1000)
        val macroDir = java.nio.file.Files.createTempDirectory("linkpoint-macro-selftest").toFile()
        try {
            MacroStore.saveSettings(macroSettings, macroDir)
            check("macro store round-trips settings through a file",
                MacroStore.loadSettings(macroDir) == macroSettings)
            check("missing macro script reads as null",
                MacroStore.loadScript(macroSettings, macroDir) == null)
            MacroStore.saveScript(macroSettings, "print \"hi\"\n", macroDir)
            check("macro store round-trips the automation script",
                MacroStore.loadScript(macroSettings, macroDir) == "print \"hi\"\n")
            check("macro store keeps the script inside the app dir",
                MacroStore.scriptFile(macroSettings.copy(automationScriptName = "../escape.macro"), macroDir).parentFile == macroDir)
        } finally {
            macroDir.deleteRecursively()
        }
        check("chat-bar /lua line is detected", isMacroChatLine("/lua say \"hi\"", "/lua"))
        check("bare /lua prefix is a macro line", isMacroChatLine("/lua", "/lua"))
        check("/luax is not the /lua prefix", !isMacroChatLine("/luax say \"hi\"", "/lua"))
        check("plain chat is not a macro line", !isMacroChatLine("hello there", "/lua"))
        check("leading spaces do not hide the /lua prefix", isMacroChatLine("  /lua print \"x\"", "/lua"))
        val macroDone = MacroRunResult(MacroOutcome.COMPLETED, 2, listOf("hello"), null)
        check("console formats print output with the outcome",
            formatMacroResult(macroDone).contains("hello") &&
                formatMacroResult(macroDone).contains("completed", ignoreCase = true))
        val macroBad = MacroRunResult(
            MacroOutcome.FAILED, 0, emptyList(), MacroError.ParseError(3, "unterminated quoted string"),
        )
        check("console reports parse errors with line numbers",
            formatMacroResult(macroBad).contains("Line 3"))
        check("console reports the step budget plainly",
            formatMacroResult(MacroRunResult(MacroOutcome.FAILED, 1000, emptyList(), MacroError.BudgetExceeded))
                .contains("budget", ignoreCase = true))
        check("console reports a denial with its reason",
            formatMacroResult(MacroRunResult(
                MacroOutcome.FAILED, 1, emptyList(),
                MacroError.Denied("teleport", "LSL commands are not accepted"),
            )).contains("teleport"))
        val said = mutableListOf<String>()
        val fakeActions = object : MacroActions {
            override suspend fun say(text: String, chatType: Int) { said += text }
            override suspend fun im(toId: Uuid, text: String) { error("im not used here") }
            override suspend fun teleport(region: String, x: Float, y: Float, z: Float) { error("teleport not used here") }
            override suspend fun teleportHome() { error("home not used here") }
            override suspend fun sit() { error("sit not used here") }
            override suspend fun stand() { error("stand not used here") }
            override suspend fun moveItem(itemId: Uuid, folderId: Uuid, newName: String) { error("moveitem not used here") }
            override fun log(text: String) { /* the run log carries print lines */ }
        }
        val engine = MacroEngine()
        val macroResult = kotlinx.coroutines.runBlocking {
            engine.executeText(
                "print \"hi\"\nsay \"yo\"\non chat say \"echo\"\n",
                MacroSource.CONSOLE, fakeActions, MacroSettings.DEFAULT,
            )
        }
        check("macro engine runs print + say through the shell's fake actions",
            macroResult.outcome == MacroOutcome.COMPLETED && macroResult.log == listOf("hi") && said == listOf("yo"))
        check("macro engine registers the on-chat callback",
            engine.registeredCallbacks.size == 1 && engine.registeredCallbacks[0].kind == MacroCallbackKind.CHAT)
        check("console lists the registered callback",
            formatMacroCallbacks(engine.registeredCallbacks).contains("on chat") &&
                formatMacroCallbacks(engine.registeredCallbacks).contains("echo"))
        val macroLslDenied = kotlinx.coroutines.runBlocking {
            engine.executeText("print \"nope\"", MacroSource.LSL, fakeActions, MacroSettings.DEFAULT)
        }
        check("LSL macros are refused while the channel is off",
            macroLslDenied.outcome == MacroOutcome.FAILED && macroLslDenied.error is MacroError.Denied)
        val fireEntry = ChatEntry(
            900, ChatKind.LOCAL,
            Uuid.fromString("11111111-1111-1111-1111-111111111111"),
            "Alice A", "hello", 1, null, false, 9_000,
        )
        kotlinx.coroutines.runBlocking { engine.fire(fireEntry, fakeActions, MacroSettings.DEFAULT) }
        check("an inbound chat line fires the on-chat callback", said == listOf("yo", "echo"))

        // ---- U-60 text-only client mode (design §14; text-mode-ui-spec.md §19) ----
        // The shell's half: the text-mode toggle in AppConfig, the
        // per-account TextModeStore file (the core's verbatim v1
        // format), the pure panel helpers, and the wire shape of the
        // four verb families' builders. The session-level verb tests
        // live in the core's MessagesGrabTest / GesturePlayerTest /
        // GestureTest / TextModeSessionTest (28 U-60 tests); the live
        // leg is Joe-gated. No live sockets here.
        val tmCfg = AppConfig(textMode = true)
        check("config round-trips the text-mode toggle",
            AppConfig.fromProperties(tmCfg.toProperties()).textMode)
        check("text mode defaults to off",
            AppConfig.fromProperties(Properties()).textMode == false)
        val tmOn = TextModeSettings(noAssetFetch = true)
        check("text-mode settings round-trip",
            TextModeSettings.parse(tmOn.serialize()) == tmOn)
        check("text-mode settings file header is the v1 marker",
            tmOn.serialize().startsWith("# linkpoint-text-mode-settings v1"))
        check("text-mode settings round-trip false",
            TextModeSettings.parse(TextModeSettings.DEFAULT.serialize()) == TextModeSettings.DEFAULT)
        check("text-mode default fetches assets",
            TextModeSettings.DEFAULT.noAssetFetch == false)
        val tmCorrupt = TextModeSettings.parse(
            "# linkpoint-text-mode-settings v1\nno_asset_fetch=banana\nunknown_key=yes\n\n",
        )
        check("corrupt text-mode settings fail safe to assets fetching",
            tmCorrupt.noAssetFetch == false)
        val tmDir = java.nio.file.Files.createTempDirectory("linkpoint-textmode-selftest").toFile()
        try {
            TextModeStore.saveSettings(tmOn, tmDir)
            check("text-mode store round-trips settings through a file",
                TextModeStore.loadSettings(tmDir) == tmOn)
            check("missing text-mode settings read as the default",
                TextModeStore.loadSettings(java.io.File(tmDir, "absent")).noAssetFetch == false)
        } finally {
            tmDir.deleteRecursively()
        }
        // The four verb families' wire shape (T3–T6 vectors, builder
        // level): the message numbers the templates pin, and the
        // surface-count byte the touch/grab shape turns on.
        val agentId = Uuid.fromString("11111111-1111-1111-1111-111111111111")
        val sessionId = Uuid.fromString("22222222-2222-2222-2222-222222222222")
        val grabZero = Messages.objectGrab(agentId, sessionId, 42L, surface = Messages.GrabSurfaceInfo.ZERO)
        val grabNull = Messages.objectGrab(agentId, sessionId, 42L, surface = null)
        check("touch/grab builder is ObjectGrab (Low 117)", grabZero.id == Msg.ObjectGrab)
        check("touch with a zero surface carries one surface entry",
            grabZero.body.size == 113 && grabZero.body[48] == 1.toByte())
        check("grab with no surface carries zero surface entries",
            grabNull.body.size == 49 && grabNull.body[48] == 0.toByte())
        val grabMove = Messages.objectGrabUpdate(
            agentId, sessionId, Uuid.fromString("33333333-3333-3333-3333-333333333333"),
            floatArrayOf(0f, 0f, 0f), floatArrayOf(1f, 0f, 0f), 50L,
        )
        check("move-grab builder is ObjectGrabUpdate (Low 118)", grabMove.id == Msg.ObjectGrabUpdate)
        val deGrab = Messages.objectDeGrab(agentId, sessionId, 42L, Messages.GrabSurfaceInfo.ZERO)
        check("release builder is ObjectDeGrab (Low 119)", deGrab.id == Msg.ObjectDeGrab)
        val landmarkMsg = Messages.createInventoryItem(
            agentId, sessionId, Uuid.fromString("44444444-4444-4444-4444-444444444444"),
            Uuid.ZERO, 0x7FFFFFFF, 3, 3, 0, "Home", "",
        )
        check("landmark create builder is CreateInventoryItem (Low 305)", landmarkMsg.id == Msg.CreateInventoryItem)
        val teleportMsg = Messages.teleportLandmark(
            agentId, sessionId, Uuid.fromString("55555555-5555-5555-5555-555555555555"),
        )
        check("landmark teleport builder is TeleportLandmarkRequest (Low 65)",
            teleportMsg.id == Msg.TeleportLandmarkRequest)
        val animMsg = Messages.agentAnimation(
            agentId, sessionId,
            listOf(Uuid.fromString("66666666-6666-6666-6666-666666666666") to true),
        )
        check("animation builder is AgentAnimation (High 5)", animMsg.id == Msg.AgentAnimation)
        // The panel's pure helpers: landmark gating, row text, UUID
        // fields, and the one-grab-at-a-time hold state.
        check("landmark create needs the folder known",
            !landmarkCreateEnabled(folderKnown = false, name = "Home") &&
                landmarkCreateEnabled(folderKnown = true, name = "Home"))
        check("landmark create needs a non-blank name",
            !landmarkCreateEnabled(folderKnown = true, name = "   "))
        val landmarkItem = InventoryItem(
            Uuid.fromString("77777777-7777-7777-7777-777777777777"),
            Uuid.ZERO, "Home", 3, 3, "My place", null,
        )
        check("landmark row shows name and description",
            formatLandmarkRow(landmarkItem) == "Home — My place")
        check("landmark row without a description is the bare name",
            formatLandmarkRow(landmarkItem.copy(description = "")) == "Home")
        check("UUID fields accept a canonical UUID",
            parseUuidOrNull("11111111-1111-1111-1111-111111111111") != null)
        check("UUID fields reject junk and blank input",
            parseUuidOrNull("not-a-uuid") == null && parseUuidOrNull("   ") == null)
        val grab = GrabState()
        check("a fresh grab state holds nothing", !grab.isHolding)
        check("grab starts a hold", grab.start(42L, Uuid.fromString("88888888-8888-8888-8888-888888888888")))
        check("a second grab while holding is refused",
            !grab.start(43L, Uuid.fromString("99999999-9999-9999-9999-999999999999")) &&
                grab.heldLocalId == 42L)
        check("drag time clamps to the sim's 100 ms cap",
            grab.moveTick(grab.lastMoveAtMs + 250) == 100L)
        check("release returns the held object and clears the hold",
            grab.release() == 42L && !grab.isHolding)
        check("release with nothing held returns null", grab.release() == null)

        // ---- E-3 punctual lights (design §6; mirror of Android LightParamsTest + NearbyLightsTest) ----
        // Wire order is colour, radius, CUTOFF, falloff — cutoff 45 before
        // falloff 0.75 pins the order; swapped, they read back swapped.
        // No live feed exists yet (the base decodes no 0x20/0x40 payloads),
        // so these checks cover the decode, the resolver, the store, and
        // the forward-GL shader hook — not a live light.
        fun lightPayload(r: Int, g: Int, b: Int, a: Int, radius: Float, cutoff: Float, falloff: Float): ByteArray {
            val bb = java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            bb.put(r.toByte()); bb.put(g.toByte()); bb.put(b.toByte()); bb.put(a.toByte())
            bb.putFloat(radius); bb.putFloat(cutoff); bb.putFloat(falloff)
            return bb.array()
        }
        fun lightImagePayload(texture: Uuid, fov: Float, focus: Float, ambiance: Float): ByteArray {
            val bb = java.nio.ByteBuffer.allocate(28)
            bb.putLong(texture.mostSignificantBits); bb.putLong(texture.leastSignificantBits)
            bb.order(java.nio.ByteOrder.LITTLE_ENDIAN)
            bb.putFloat(fov); bb.putFloat(focus); bb.putFloat(ambiance)
            return bb.array()
        }
        fun closeTo(a: Float, b: Float) = abs(a - b) < 0.001f
        check("E-3: param type is 0x20", PARAMS_LIGHT == 0x20)
        check("E-3: image param type is 0x40", PARAMS_LIGHT_IMAGE == 0x40)
        val e3parsed = LightParams.parse(lightPayload(255, 128, 64, 204, 10f, 45f, 0.75f))!!
        check("E-3: parses colour, radius, cutoff, falloff in wire order",
            closeTo(e3parsed.colorR, 1f) && closeTo(e3parsed.colorG, 128f / 255f) &&
                closeTo(e3parsed.colorB, 64f / 255f) && closeTo(e3parsed.intensity, 204f / 255f) &&
                closeTo(e3parsed.radius, 10f) && closeTo(e3parsed.cutoff, 45f) &&
                closeTo(e3parsed.falloff, 0.75f))
        check("E-3: short light payload returns null",
            LightParams.parse(ByteArray(15)) == null && LightParams.parse(ByteArray(0)) == null)
        check("E-3: defaults are the viewer ctor (white, 1, 10, 0.75, 0)",
            LightParams.DEFAULT == LightParams(1f, 1f, 1f, 1f, 10f, 0.75f, 0f))
        val e3high = LightParams.parse(lightPayload(255, 255, 255, 255, 25f, 200f, 3f))!!
        val e3low = LightParams.parse(lightPayload(0, 0, 0, 0, -1f, -5f, -0.5f))!!
        check("E-3: unpack clamps out-of-range scalars like the setters",
            closeTo(e3high.radius, 20f) && closeTo(e3high.cutoff, 180f) && closeTo(e3high.falloff, 2f) &&
                closeTo(e3low.radius, 0f) && closeTo(e3low.cutoff, 0f) && closeTo(e3low.falloff, 0f))
        val e3round = LightParams(1f, 128f / 255f, 0f, 204f / 255f, radius = 10f, falloff = 0.75f, cutoff = 45f)
        check("E-3: light encode round-trips (16 bytes)",
            e3round.encode().size == 16 && LightParams.parse(e3round.encode()) == e3round)
        val e3tex = Uuid.fromString("11111111-2222-3333-4444-555555555555")
        val e3img = LightImageParams.parse(lightImagePayload(e3tex, 1.2f, -0.5f, 0.25f))!!
        check("E-3: image parses texture, fov, focus, ambiance and is a spot",
            e3img.texture == e3tex && closeTo(e3img.fov, 1.2f) && closeTo(e3img.focus, -0.5f) &&
                closeTo(e3img.ambiance, 0.25f) && e3img.isSpotlight)
        check("E-3: image with a null texture is not a spot",
            LightImageParams.parse(lightImagePayload(Uuid.ZERO, 1f, 0f, 0f))?.isSpotlight == false)
        check("E-3: short image payload returns null",
            LightImageParams.parse(ByteArray(27)) == null)
        check("E-3: image defaults are the viewer ctor (fov pi/2, focus 0, ambiance 0)",
            closeTo(LightImageParams.DEFAULT.fov, PI.toFloat() / 2f) &&
                closeTo(LightImageParams.DEFAULT.focus, 0f) && closeTo(LightImageParams.DEFAULT.ambiance, 0f))
        val e3imgRound = LightImageParams(
            Uuid.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"), 1.2f, -0.5f, 0.25f,
        )
        check("E-3: image encode round-trips (28 bytes)",
            e3imgRound.encode().size == 28 && LightImageParams.parse(e3imgRound.encode()) == e3imgRound)
        check("E-3: legacy attenuation matches the shader (2.0 / 0.5 / 0.0 at falloff 0)",
            closeTo(legacyDistanceAttenuation(0f, 0f), 2f) &&
                closeTo(legacyDistanceAttenuation(0.5f, 0f), 0.5f) &&
                closeTo(legacyDistanceAttenuation(1f, 0f), 0f) &&
                closeTo(legacyDistanceAttenuation(2f, 0f), 0f))
        check("E-3: legacy attenuation with falloff (0.653 / 0.5)",
            closeTo(legacyDistanceAttenuation(0f, 0.75f), 0.653f) &&
                closeTo(legacyDistanceAttenuation(0.25f, 0.5f), 0.5f))
        check("E-3: light size scales only when deferred (x1.5 / x1.0)",
            closeTo(lightSize(10f, true), 15f) && closeTo(lightSize(10f, false), 10f))
        check("E-3: forward factor is full at the light, zero outside its volume",
            closeTo(punctualLightFactor(0f, 10f, 0f), 2f) &&
                closeTo(punctualLightFactor(10f, 10f, 0f), 0f) &&
                closeTo(punctualLightFactor(0f, 0f, 0f), 0f))
        check("E-3: deferred constants (falloff 0.5, size 1.5, PBR 3.0 / 3.25, batch 16, cap 6, count 256)",
            closeTo(DEFERRED_LIGHT_FALLOFF, 0.5f) && closeTo(DEFERRED_LIGHT_SIZE_SCALE, 1.5f) &&
                closeTo(PBR_PUNCTUAL_INTENSITY, 3.0f) && closeTo(DEFERRED_POINT_LIGHT_INTENSITY, 3.25f) &&
                DEFERRED_MULTI_LIGHT_COUNT == 16 && MAX_LOCAL_LIGHTS == 6 &&
                LOCAL_LIGHT_COUNT_DEFAULT == 256)
        val e3cam = Vec3.ZERO
        fun e3light(
            localId: Long, x: Float, radius: Float = 10f, intensity: Float = 1f,
            isMoving: Boolean = false, isSelected: Boolean = false,
        ) = LightCandidate(
            localId, Vec3(x, 0f, 0f),
            LightParams(1f, 1f, 1f, intensity, radius, 0.75f, 0f), isMoving, isSelected,
        )
        check("E-3: intensity below 0.001 is excluded, 0.001 is kept",
            selectNearbyLights(
                listOf(e3light(1, 12f, intensity = 0f), e3light(2, 12f, intensity = 0.0009f), e3light(3, 12f, intensity = 0.001f)),
                e3cam, farClip = 128f, deferred = true,
            ).map { it.localId } == listOf(3L))
        val e3sel = selectNearbyLights(listOf(e3light(1, 11f), e3light(2, 200f, isSelected = true)), e3cam, farClip = 128f, deferred = true)
        check("E-3: a selected light gets highest priority (distance 0, first)",
            e3sel.map { it.localId } == listOf(2L, 1L) && closeTo(e3sel[0].distance, 0f))
        check("E-3: camera inside the volume is distance zero",
            selectNearbyLights(listOf(e3light(1, 5f)), e3cam, farClip = 128f, deferred = true)
                .single().distance.let { closeTo(it, 0f) })
        val e3r0 = selectNearbyLights(listOf(e3light(1, 5f, radius = 0f)), e3cam, farClip = 128f, deferred = true)
        check("E-3: radius zero does not exclude (distance 5)",
            e3r0.size == 1 && closeTo(e3r0.single().distance, 5f))
        val e3static = selectNearbyLights(listOf(e3light(1, 12f)), e3cam, farClip = 128f, deferred = true).single()
        val e3moving = selectNearbyLights(listOf(e3light(1, 12f, isMoving = true)), e3cam, farClip = 128f, deferred = true).single()
        check("E-3: a moving light gets the surface-distance bonus (2.0 static, 0.0 moving)",
            closeTo(e3static.distance, 2f) && closeTo(e3moving.distance, 0f))
        val e3eight = (1L..8L).map { e3light(it, 10f + it) }
        check("E-3: non-deferred keeps the 6 closest",
            selectNearbyLights(e3eight, e3cam, farClip = 128f, deferred = false).map { it.localId } ==
                listOf(1L, 2L, 3L, 4L, 5L, 6L))
        check("E-3: deferred is uncapped",
            selectNearbyLights(e3eight, e3cam, farClip = 128f, deferred = true).map { it.localId } ==
                (1L..8L).toList())
        val e3far = e3light(1, 100f) // surface distance 90
        val e3beyond = e3light(2, 140f) // surface distance 130
        check("E-3: maxDist is far clip deferred, capped at 80 otherwise",
            selectNearbyLights(listOf(e3far), e3cam, farClip = 128f, deferred = true).isNotEmpty() &&
                selectNearbyLights(listOf(e3far), e3cam, farClip = 128f, deferred = false).isEmpty() &&
                selectNearbyLights(listOf(e3beyond), e3cam, farClip = 128f, deferred = true).isEmpty())
        check("E-3: local light count below 1 returns empty",
            selectNearbyLights(listOf(e3light(1, 11f)), e3cam, farClip = 128f, deferred = true, localLightCount = 0).isEmpty() &&
                selectNearbyLights(listOf(e3light(1, 11f)), e3cam, farClip = 128f, deferred = true, localLightCount = -5).isEmpty())
        check("E-3: results are closest first",
            selectNearbyLights(listOf(e3light(1, 15f), e3light(2, 11f), e3light(3, 13f)), e3cam, farClip = 128f, deferred = true)
                .map { it.localId } == listOf(2L, 3L, 1L))
        val e3store = PunctualLightStore()
        e3store.ingest(7, Vec3(12f, 0f, 0f), lightPayload(255, 255, 255, 255, 10f, 0f, 0.75f))
        check("E-3: store ingests a light payload and reports it nearby",
            e3store.count() == 1 && e3store.hasLight(7) &&
                e3store.nearby(e3cam, farClip = 128f, deferred = true).single().let {
                    it.localId == 7L && closeTo(it.distance, 2f)
                })
        e3store.ingest(7, Vec3(12f, 0f, 0f), lightPayload(255, 255, 255, 255, 10f, 0f, 0.75f),
            lightImagePayload(e3tex, 1.2f, -0.5f, 0.25f))
        check("E-3: store keeps the projection block and the light is a spot",
            e3store.isSpotlight(7))
        e3store.ingest(8, Vec3(12f, 0f, 0f), lightPayload(255, 255, 255, 255, 10f, 0f, 0.75f))
        e3store.ingest(8, Vec3(20f, 0f, 0f), null)
        check("E-3: a motion-only ingest moves the light without dropping its params",
            e3store.hasLight(8) &&
                e3store.nearby(e3cam, farClip = 128f, deferred = true).first { it.localId == 8L }
                    .let { closeTo(it.distance, 10f) })
        e3store.ingest(9, Vec3(12f, 0f, 0f), ByteArray(5))
        check("E-3: a malformed light payload drops the entry, never the update",
            !e3store.hasLight(9))
        e3store.remove(8)
        check("E-3: store remove clears the light",
            !e3store.hasLight(8) && e3store.count() == 1)
        val e3fwd = forwardLights(
            selectNearbyLights(e3eight, e3cam, farClip = 128f, deferred = true),
        )
        check("E-3: forward pass takes at most 6 lights with colour premultiplied by intensity",
            e3fwd.size == 6 && closeTo(e3fwd[0].colorR, 1f) && closeTo(e3fwd[0].size, 10f) &&
                closeTo(e3fwd[0].falloff, 0.75f))
        val e3dim = forwardLights(listOf(NearbyLight(1, Vec3.ZERO, LightParams(1f, 0.5f, 0.25f, 0.8f, 10f, 0.75f, 45f), 0f)))
        check("E-3: forward colour is colour x intensity, never x3.0 (that factor is deferred-PBR only)",
            e3dim.single().let { closeTo(it.colorR, 0.8f) && closeTo(it.colorG, 0.4f) && closeTo(it.colorB, 0.2f) })
        check("E-3: spot attenuation is 1 dead ahead, 0 behind, squared at 45 degrees, 1 for points",
            closeTo(spotAttenuation(Vec3(0f, 0f, -10f), Vec3(0f, 0f, -1f), true), 1f) &&
                closeTo(spotAttenuation(Vec3(0f, 0f, 10f), Vec3(0f, 0f, -1f), true), 0f) &&
                closeTo(spotAttenuation(Vec3(0f, -7.07f, -7.07f), Vec3(0f, 0f, -1f), true), 0.5f, ) &&
                closeTo(spotAttenuation(Vec3(0f, 0f, 10f), Vec3(0f, 0f, -1f), false), 1f))
        val e3spotNear = NearbyLight(
            11, Vec3(0f, 0f, 0f), LightParams(1f, 1f, 1f, 1f, 10f, 0.75f, 0f), 0f,
            LightImageParams(e3tex, 1.2f, -0.5f, 0.25f), Quat.IDENTITY,
        )
        val e3spotFwd = forwardLights(listOf(e3spotNear)).single()
        check("E-3: a spot uploads its flag and its (0,0,-1) direction at identity rotation",
            e3spotFwd.isSpot && closeTo(e3spotFwd.spotDir.x, 0f) && closeTo(e3spotFwd.spotDir.y, 0f) &&
                closeTo(e3spotFwd.spotDir.z, -1f))
        val e3rotSpot = NearbyLight(
            12, Vec3(0f, 0f, 0f), LightParams(1f, 1f, 1f, 1f, 10f, 0.75f, 0f), 0f,
            LightImageParams(e3tex, 1.2f, -0.5f, 0.25f), Quat.aroundAxis(Vec3(1f, 0f, 0f), PI.toFloat() / 2f),
        )
        check("E-3: the spot direction rotates with the prim quaternion (X +90deg: (0,0,-1) -> (0,1,0))",
            forwardLights(listOf(e3rotSpot)).single().let {
                closeTo(it.spotDir.x, 0f) && closeTo(it.spotDir.y, 1f) && closeTo(it.spotDir.z, 0f)
            })
        check("E-3: a point light uploads no spot flag (SpotExponent 0 / Cutoff 180 in viewer terms)",
            !forwardLights(listOf(NearbyLight(13, Vec3.ZERO, LightParams.DEFAULT, 0f))).single().isSpot)
        e3store.ingest(10, Vec3(0f, 0f, 0f), lightPayload(255, 255, 255, 255, 10f, 0f, 0.75f),
            lightImagePayload(e3tex, 1.2f, -0.5f, 0.25f),
            rotation = Quat.aroundAxis(Vec3(1f, 0f, 0f), PI.toFloat() / 2f))
        check("E-3: the store carries a spot with its rotated direction through selection",
            e3store.nearby(e3cam, farClip = 128f, deferred = true).first { it.localId == 10L }.let {
                it.isSpotlight && closeTo(it.spotDirection.y, 1f)
            })
        // Constructing the renderer is GL-free (init() does the GL work),
        // so the shader-string pins run here without a context.
        val e3renderer = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        check("E-3: lit shader declares the punctual uniforms",
            e3renderer.litShaderHasPunctualUniforms())
        check("E-3: cutoff reaches no shader uniform (it has no renderer caller)",
            e3renderer.litShaderHasNoCutoff())

        // ---- E-3 fade hysteresis (design §6; mirror of iOS LightFade.swift
        // + its E3-PUNCTUAL-LIGHTS-IOS.md vectors V1–V6, mirror cycle 12) ----
        // The fader is the viewer's calcNearbyLights UPDATE/FIND/INSERT +
        // setupHWLights fade tick: fade is a TIME in seconds (LIGHT_FADE_TIME
        // = 0.2), new lights enter at fade 0, a swap takes ~0.4 s. Camera at
        // origin, light radius 10 / intensity 1, dt = 1/60 — the iOS numbers.
        // No live feed exists yet (the base decodes no 0x20/0x40 payloads),
        // so these checks cover the state machine, not a live light.
        val e3dt = 1f / 60f
        fun e3fadeFrames(
            fader: NearbyLightFader, cands: List<LightCandidate>, n: Int,
            deferred: Boolean = true, farClip: Float = 512f,
        ): List<FadedNearbyLight> {
            var shown: List<FadedNearbyLight> = emptyList()
            repeat(n) { shown = fader.update(cands, e3cam, farClip, deferred, e3dt) }
            return shown
        }
        check("E-3 fade: LIGHT_FADE_TIME is the viewer pin, 0.2 seconds",
            closeTo(LIGHT_FADE_TIME, 0.2f))
        val e3fader1 = NearbyLightFader()
        val e3fadeCand = listOf(e3light(1, 15f))
        val e3v1f1 = e3fader1.update(e3fadeCand, e3cam, farClip = 512f, deferred = true, e3dt)
        check("E-3 fade V1: a new light is invisible on its first frame (fade 0)",
            e3v1f1.isEmpty() && e3fader1.fade(1) != null)
        val e3v1f2 = e3fader1.update(e3fadeCand, e3cam, farClip = 512f, deferred = true, e3dt)
        check("E-3 fade V1: frame 2 visibility is 0.0833 (one dt of 0.2 s)",
            e3v1f2.single().let { closeTo(it.visibility, 0.0833f) })
        e3fadeFrames(e3fader1, e3fadeCand, 9)
        val e3v1f12 = e3fader1.update(e3fadeCand, e3cam, farClip = 512f, deferred = true, e3dt)
        check("E-3 fade V1: frame 12 visibility is 0.9167",
            e3v1f12.single().let { closeTo(it.visibility, 0.9167f) })
        val e3v1f13 = e3fader1.update(e3fadeCand, e3cam, farClip = 512f, deferred = true, e3dt)
        check("E-3 fade V1: frame 13 is fully visible (fade reached 0.2 s)",
            e3v1f13.single().let { closeTo(it.visibility, 1f) })
        // V2: fully visible, then out of range — fades out over 12 frames,
        // dropped on the 13th.
        val e3v2out = listOf(e3light(1, 600f))
        val e3v2f1 = e3fader1.update(e3v2out, e3cam, farClip = 512f, deferred = true, e3dt)
        check("E-3 fade V2: first frame out of range is still 0.9995 visible (fade -0.0001)",
            e3v2f1.single().let { closeTo(it.visibility, 0.9995f) })
        e3fadeFrames(e3fader1, e3v2out, 10)
        val e3v2f12 = e3fader1.update(e3v2out, e3cam, farClip = 512f, deferred = true, e3dt)
        check("E-3 fade V2: frame 12 out of range is 0.0828 visible",
            e3v2f12.single().let { closeTo(it.visibility, 0.0828f) })
        val e3v2f13 = e3fader1.update(e3v2out, e3cam, farClip = 512f, deferred = true, e3dt)
        check("E-3 fade V2: frame 13 out of range drops the light (fade -0.2001 <= -0.2)",
            e3v2f13.isEmpty() && e3fader1.fade(1) == null)
        // V3: reversal preserves visibility — a light at fade 0.1667
        // (visibility 0.8333) leaving range keeps 0.8333, now falling.
        val e3fader3 = NearbyLightFader()
        e3fadeFrames(e3fader3, e3fadeCand, 10)
        val e3v3 = e3fader3.update(e3v2out, e3cam, farClip = 512f, deferred = true, e3dt)
        check("E-3 fade V3: leaving range mid-fade keeps visibility 0.8333, now falling",
            e3v3.single().let { closeTo(it.visibility, 0.8333f) } &&
                e3fader3.fade(1)?.let { closeTo(it, -0.05f) } == true)
        // V4: non-deferred replacement — 6 settled lights (distances
        // 10...60), a 7th arrives at distance 15. Frame 1: the 7th waits,
        // the farthest is marked to fade out. Frame 13: the farthest
        // drops, the 7th joins at fade 0 (not shown). Frame 14: the 7th
        // shown at 0.0833, closest first.
        val e3fader4 = NearbyLightFader()
        val e3six = (1L..6L).map { e3light(it, 10f + it * 10f) } // x 20..70, distances 10..60
        e3fadeFrames(e3fader4, e3six, 13, deferred = false, farClip = 128f)
        val e3seven = e3six + e3light(7, 25f) // distance 15
        val e3v4f1 = e3fader4.update(e3seven, e3cam, farClip = 128f, deferred = false, e3dt)
        check("E-3 fade V4: frame 1 the 7th waits and the farthest starts fading out",
            e3v4f1.map { it.localId } == listOf(1L, 2L, 3L, 4L, 5L, 6L) &&
                e3v4f1.single { it.localId == 6L }.let { closeTo(it.visibility, 0.9995f) } &&
                e3fader4.fade(7) == null)
        e3fadeFrames(e3fader4, e3seven, 11, deferred = false, farClip = 128f)
        val e3v4f13 = e3fader4.update(e3seven, e3cam, farClip = 128f, deferred = false, e3dt)
        check("E-3 fade V4: frame 13 the farthest drops and the 7th joins, still invisible",
            e3v4f13.map { it.localId } == listOf(1L, 2L, 3L, 4L, 5L) &&
                e3fader4.fade(6) == null && e3fader4.fade(7) != null)
        val e3v4f14 = e3fader4.update(e3seven, e3cam, farClip = 128f, deferred = false, e3dt)
        check("E-3 fade V4: frame 14 the 7th is shown at 0.0833, closest first",
            e3v4f14.map { it.localId } == listOf(1L, 7L, 2L, 3L, 4L, 5L) &&
                e3v4f14.single { it.localId == 7L }.let { closeTo(it.visibility, 0.0833f) })
        // V5: a selected light at x=600 stays — distance 0, fades in,
        // never fades out.
        val e3fader5 = NearbyLightFader()
        val e3selCand = listOf(e3light(1, 600f, isSelected = true))
        e3fadeFrames(e3fader5, e3selCand, 12)
        val e3v5f13 = e3fader5.update(e3selCand, e3cam, farClip = 512f, deferred = true, e3dt)
        check("E-3 fade V5: a selected light far away fades in to full visibility",
            e3v5f13.single().let { closeTo(it.visibility, 1f) && closeTo(it.distance, 0f) })
        val e3v5f20 = e3fadeFrames(e3fader5, e3selCand, 7)
        check("E-3 fade V5: the selected light never fades out",
            e3v5f20.single().let { closeTo(it.visibility, 1f) })
        // V6: a settled light dimmed below the 0.001 intensity gate fades
        // out exactly like an out-of-range light.
        val e3fader6 = NearbyLightFader()
        e3fadeFrames(e3fader6, e3fadeCand, 13)
        val e3dimCand = listOf(e3light(1, 15f, intensity = 0.0005f))
        val e3v6f1 = e3fader6.update(e3dimCand, e3cam, farClip = 512f, deferred = true, e3dt)
        check("E-3 fade V6: first dim frame is still 0.9995 visible",
            e3v6f1.single().let { closeTo(it.visibility, 0.9995f) })
        // The localLightCount<1 rule: the viewer leaves a STALE set; the
        // shell clears instead (deliberate deviation, recorded in
        // LightFade.swift and NearbyLightFader). Turning lights off must
        // turn them off, not freeze them.
        val e3v6clear = e3fader6.update(e3dimCand, e3cam, farClip = 512f, deferred = true, e3dt, localLightCount = 0)
        check("E-3 fade: localLightCount below 1 clears the set instead of leaving it stale",
            e3v6clear.isEmpty() && e3fader6.fade(1) == null)
        val e3v6back = e3fader6.update(e3fadeCand, e3cam, farClip = 512f, deferred = true, e3dt)
        check("E-3 fade: after the clear the light re-enters at fade 0, invisible again",
            e3v6back.isEmpty() && e3fader6.fade(1) != null)
        // forget() / reset(): the shell analogue of the viewer's
        // LIGHT-state drop, and the logout / region-change clear.
        val e3fader7 = NearbyLightFader()
        e3fadeFrames(e3fader7, e3fadeCand, 13)
        e3fader7.forget(1)
        val e3forget = e3fader7.update(e3fadeCand, e3cam, farClip = 512f, deferred = true, e3dt)
        check("E-3 fade: forget drops the entry, so the light re-enters at fade 0",
            e3forget.isEmpty() && e3fader7.fade(1) != null)
        e3fader7.reset()
        check("E-3 fade: reset clears all fade state",
            e3fader7.fade(1) == null)
        // The forward pass applies visibility: colour x intensity x fade.
        val e3faded = FadedNearbyLight(
            1, Vec3.ZERO, LightParams(1f, 0.5f, 0.25f, 0.8f, 10f, 0.75f, 45f), null, 0f, 0.5f,
        )
        check("E-3 fade: the forward upload multiplies colour by intensity AND visibility (0.8 x 0.5)",
            forwardFadedLights(listOf(e3faded)).single().let {
                closeTo(it.colorR, 0.4f) && closeTo(it.colorG, 0.2f) && closeTo(it.colorB, 0.1f)
            })
        check("E-3 fade: a faded light keeps its spot flag and direction through the upload",
            forwardFadedLights(listOf(e3spotNear.let {
                FadedNearbyLight(it.localId, it.position, it.params, it.image, it.distance, 0.5f, it.rotation)
            })).single().let { it.isSpot && closeTo(it.spotDir.z, -1f) })

        // ---- E-3 renderer remainder (design §6; mirror of Android
        // FilamentLights.kt + WorldRenderer.syncLights, sessions 238/239,
        // mirror cycle 19) ----
        // Candela goldens: 3.25 x legacyDistanceAttenuation(0.5,
        // falloff x 0.5) x 0.64 x radius^2 x alpha, calibrated to the
        // viewer at half the influence size (python-verified).
        check("E-3 remainder: candela golden (r10 f0.75 a1 = 55.008)",
            closeTo(filamentIntensityCandela(LightParams(1f, 1f, 1f, 1f, 10f, 0.75f, 0f)), 55.008f))
        check("E-3 remainder: candela golden (r5 f1 a0.5 = 5.778)",
            closeTo(filamentIntensityCandela(LightParams(1f, 1f, 1f, 0.5f, 5f, 1f, 0f)), 5.778f))
        check("E-3 remainder: candela scales with radius squared (r20 = 4x r10)",
            closeTo(filamentIntensityCandela(LightParams(1f, 1f, 1f, 1f, 20f, 0.75f, 0f)), 220.033f))
        check("E-3 remainder: candela follows the legacy ramp with falloff (f0 = 104, f2 = 26)",
            closeTo(filamentIntensityCandela(LightParams(1f, 1f, 1f, 1f, 10f, 0f, 0f)), 104f) &&
                closeTo(filamentIntensityCandela(LightParams(1f, 1f, 1f, 1f, 10f, 2f, 0f)), 26f))
        check("E-3 remainder: zero intensity is zero candela",
            closeTo(filamentIntensityCandela(LightParams(1f, 1f, 1f, 0f, 10f, 0.75f, 0f)), 0f))
        check("E-3 remainder: spot cone is fov/2 hard-edged (pi/2 fov -> pi/4, pi/4)",
            spotConeAngles(LightImageParams(e3tex, PI.toFloat() / 2f, 0f, 0f)).let {
                closeTo(it.first, PI.toFloat() / 4f) && closeTo(it.second, PI.toFloat() / 4f)
            })
        check("E-3 remainder: spot cone clamps to Filament's 0.00873..pi/2",
            spotConeAngles(LightImageParams(e3tex, 0f, 0f, 0f)).let {
                closeTo(it.first, SPOT_CONE_MIN_RAD) && closeTo(it.second, SPOT_CONE_MIN_RAD)
            } &&
                spotConeAngles(LightImageParams(e3tex, 4f * PI.toFloat(), 0f, 0f)).let {
                    closeTo(it.first, SPOT_CONE_MAX_RAD) && closeTo(it.second, SPOT_CONE_MAX_RAD)
                })
        check("E-3 remainder: null image takes the ctor-default fov (pi/4 cone)",
            spotConeAngles(null).let {
                closeTo(it.first, PI.toFloat() / 4f) && closeTo(it.second, PI.toFloat() / 4f)
            })
        check("E-3 remainder: resolver constants (far clip 256, cap 256, calibration 0.64)",
            closeTo(LIGHT_FAR_CLIP, 256f) && MAX_SYNCED_LIGHTS == 256 &&
                closeTo(FILAMENT_INTENSITY_CALIBRATION, 0.64f))
        // The two-stage shape: selection keeps a radius-0 light (the
        // forward path), the resolver drops it (the viewer's render-time
        // skip at renderDeferredLighting :8731).
        val e3r0near = selectNearbyLights(listOf(e3light(1, 5f, radius = 0f)), e3cam, farClip = 128f, deferred = true)
        check("E-3 remainder: radius zero survives selection but not the Filament resolver",
            e3r0near.size == 1 && resolveFilamentLights(e3r0near).isEmpty())
        check("E-3 remainder: effective colour x intensity below 0.001 is dropped, 0.001 kept",
            resolveFilamentLights(listOf(
                NearbyLight(1, Vec3.ZERO, LightParams(0.0005f, 0f, 0f, 1f, 10f, 0.75f, 0f), 0f),
                NearbyLight(2, Vec3.ZERO, LightParams(1f, 1f, 1f, 0.0009f, 10f, 0.75f, 0f), 0f),
                NearbyLight(3, Vec3.ZERO, LightParams(1f, 1f, 1f, 0.001f, 10f, 0.75f, 0f), 0f),
            )).map { it.localId } == listOf(3L))
        val e3many = (1L..300L).map { NearbyLight(it, Vec3(it.toFloat(), 0f, 0f), LightParams.DEFAULT, 0f) }
        check("E-3 remainder: the 256 cap applies first (300 in, 256 out, closest first)",
            resolveFilamentLights(e3many).let { it.size == 256 && it.first().localId == 1L && it.last().localId == 256L })
        val e3filSpot = resolveFilamentLights(listOf(e3spotNear)).single()
        check("E-3 remainder: a spot spec carries direction, cone, falloff radius x 1.5 and its texture",
            e3filSpot.isSpot && closeTo(e3filSpot.direction?.z ?: 0f, -1f) &&
                closeTo(e3filSpot.spotOuter, 0.6f) && closeTo(e3filSpot.spotInner, 0.6f) &&
                closeTo(e3filSpot.falloff, 15f) && e3filSpot.projectionTexture == e3tex &&
                closeTo(e3filSpot.intensityCandela, 55.008f))
        val e3filPoint = resolveFilamentLights(listOf(
            NearbyLight(13, Vec3.ZERO, LightParams.DEFAULT, 0f),
        )).single()
        check("E-3 remainder: a point spec has no direction, no cone, no texture",
            !e3filPoint.isSpot && e3filPoint.direction == null &&
                closeTo(e3filPoint.spotInner, 0f) && closeTo(e3filPoint.spotOuter, 0f) &&
                e3filPoint.projectionTexture == null)
        // The sync model, against a recording backend: applied-spec
        // tracking by local id, only re-issues what moved.
        class E3RecordingBackend : FilamentLightBackend {
            var nextHandle = 1000L
            val creates = ArrayList<Triple<FilamentLightSpec, Float, Boolean>>()
            val updates = ArrayList<Triple<Long, FilamentLightSpec, Float>>()
            val intensities = ArrayList<Pair<Long, Float>>()
            val destroys = ArrayList<Long>()
            override fun create(spec: FilamentLightSpec, visibility: Float, castShadows: Boolean): Long {
                creates += Triple(spec, visibility, castShadows)
                return nextHandle++
            }
            override fun update(entity: Long, spec: FilamentLightSpec, visibility: Float) {
                updates += Triple(entity, spec, visibility)
            }
            override fun setIntensity(entity: Long, intensityCandela: Float) {
                intensities += entity to intensityCandela
            }
            override fun destroy(entity: Long) {
                destroys += entity
            }
        }
        val e3backend = E3RecordingBackend()
        val e3sync = FilamentLightSync(e3backend)
        fun e3filSpec(localId: Long, x: Float, spot: Boolean = false) =
            resolveFilamentLights(listOf(
                if (spot) NearbyLight(localId, Vec3(x, 0f, 0f), LightParams.DEFAULT, 0f,
                    LightImageParams(e3tex, 1.2f, 0f, 0f))
                else NearbyLight(localId, Vec3(x, 0f, 0f), LightParams.DEFAULT, 0f),
            )).single()
        val e3s1 = e3sync.sync(listOf(e3filSpec(1, 10f)), mapOf(1L to 1f))
        check("E-3 remainder: first sync creates one entity with castShadows(false)",
            e3s1 == FilamentLightSyncResult(1, 0, 0, 0, 1) &&
                e3backend.creates.single().let { it.second == 1f && !it.third } &&
                e3sync.lightCount == 1)
        val e3ops1 = e3backend.creates.size + e3backend.updates.size + e3backend.intensities.size + e3backend.destroys.size
        val e3s2 = e3sync.sync(listOf(e3filSpec(1, 10f)), mapOf(1L to 1f))
        check("E-3 remainder: an identical re-sync issues nothing",
            e3s2 == FilamentLightSyncResult(0, 0, 0, 0, 1) &&
                e3backend.creates.size + e3backend.updates.size + e3backend.intensities.size + e3backend.destroys.size == e3ops1)
        val e3s3 = e3sync.sync(listOf(e3filSpec(1, 12f)), mapOf(1L to 1f))
        check("E-3 remainder: a moved light re-issues in place (update only, same entity)",
            e3s3 == FilamentLightSyncResult(0, 1, 0, 0, 1) &&
                e3backend.updates.single().let { it.first == 1000L && closeTo(it.second.position.x, 12f) })
        val e3s4 = e3sync.sync(listOf(e3filSpec(1, 12f)), mapOf(1L to 0.5f))
        check("E-3 remainder: a visibility-only change re-issues candela alone (fade tick)",
            e3s4 == FilamentLightSyncResult(0, 0, 1, 0, 1) &&
                e3backend.intensities.single().let {
                    it.first == 1000L && closeTo(it.second, 55.008f * 0.5f)
                })
        val e3s5 = e3sync.sync(listOf(e3filSpec(1, 12f, spot = true)), mapOf(1L to 0.5f))
        check("E-3 remainder: a point-to-spot flip destroys and recreates (no setType)",
            e3s5 == FilamentLightSyncResult(1, 0, 0, 1, 1) &&
                e3backend.destroys == listOf(1000L) && e3backend.creates.size == 2 &&
                e3backend.creates.last().first.isSpot)
        val e3s6 = e3sync.sync(listOf(e3filSpec(1, 12f, spot = true), e3filSpec(2, 20f)), mapOf(1L to 0.5f, 2L to 1f))
        check("E-3 remainder: a second light joins without touching the first",
            e3s6 == FilamentLightSyncResult(1, 0, 0, 0, 2) && e3sync.lightCount == 2)
        val e3s7 = e3sync.sync(listOf(e3filSpec(2, 20f)), mapOf(2L to 1f))
        check("E-3 remainder: a light that leaves the list is destroyed",
            e3s7 == FilamentLightSyncResult(0, 0, 0, 1, 1) &&
                e3backend.destroys.last() == 1001L && e3sync.lightCount == 1)
        e3sync.forget(2)
        check("E-3 remainder: forget destroys immediately (object killed)",
            e3sync.lightCount == 0 && e3backend.destroys.last() == 1002L)
        e3sync.sync(listOf(e3filSpec(3, 30f)), mapOf(3L to 1f))
        val e3torn = e3sync.teardown()
        check("E-3 remainder: teardown destroys every held entity",
            e3torn == 1 && e3sync.lightCount == 0 && e3backend.destroys.size == 4)
        // Spec-only mode (the bridge: no backend): the reconcile runs,
        // the counts are real, no backend call exists to make.
        val e3specOnly = FilamentLightSync()
        val e3so = e3specOnly.sync(listOf(e3filSpec(9, 40f)), mapOf(9L to 1f))
        check("E-3 remainder: spec-only sync tracks the light with no backend",
            e3so == FilamentLightSyncResult(1, 0, 0, 0, 1) && e3specOnly.lightCount == 1 &&
                e3specOnly.teardown() == 1 && e3specOnly.lightCount == 0)
        // Renderer wiring: construction is GL-free, the sync starts
        // empty, and clearLights leaves it empty (no live feed yet).
        val e3renderer2 = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        e3renderer2.clearLights()
        check("E-3 remainder: the renderer starts with zero Filament lights and clearLights keeps it there",
            e3renderer2.filamentLightCount == 0 && e3renderer2.punctualLightCount == 0)

        // ---- Spot shadows (design §6, E-3 spot shadows; mirror of
        // Android SpotShadowTest, sessions 241/242, mirror cycle 25) ----
        // The 2 maps, the ≥ 2 gate, spots only, and the projected-area
        // priority (ported as the (radius/distance)² proxy at the
        // doubly-offset point: position + direction × radius − cameraAt
        // × radius, llvovolume.cpp:3342–3350). The vectors below are the
        // Android test's, recomputed for the same double offset — the
        // −Z case pins eval to the light position.
        val ssCam = Vec3.ZERO
        /** Camera looking down −Z (the at-axis used by every vector below). */
        val ssCamAt = Vec3(0f, 0f, -1f)
        fun ssSpot(
            localId: Long, position: Vec3, radius: Float = 5f,
            rotation: Quat = Quat.IDENTITY,
        ) = resolveFilamentLights(listOf(
            NearbyLight(localId, position, LightParams(1f, 1f, 1f, 1f, radius, 0.75f, 0f), 0f,
                LightImageParams(e3tex, 1.2f, 0f, 0f), rotation),
        )).single()
        fun ssPoint(localId: Long, position: Vec3, radius: Float = 20f) =
            resolveFilamentLights(listOf(
                NearbyLight(localId, position, LightParams(1f, 1f, 1f, 1f, radius, 0.75f, 0f), 0f),
            )).single()
        check("spot shadows: constants (2 maps, gate at 2, default 2)",
            MAX_SPOT_SHADOWS == 2 && SPOT_SHADOW_DETAIL_MIN == 2 && SHADOW_DETAIL_DEFAULT == 2)
        check("spot shadows: the gate is off below 2",
            selectSpotShadowLights(listOf(ssSpot(1, Vec3(0f, 0f, 10f))), ssCam, ssCamAt, 0).isEmpty() &&
                selectSpotShadowLights(listOf(ssSpot(1, Vec3(0f, 0f, 10f))), ssCam, ssCamAt, 1).isEmpty())
        check("spot shadows: the gate is on at 2 and above",
            selectSpotShadowLights(listOf(ssSpot(1, Vec3(0f, 0f, 10f))), ssCam, ssCamAt, 2) == setOf(1L) &&
                selectSpotShadowLights(listOf(ssSpot(1, Vec3(0f, 0f, 10f))), ssCam, ssCamAt, 3) == setOf(1L))
        check("spot shadows: point lights never win (a huge close point loses to a small far spot)",
            selectSpotShadowLights(
                listOf(ssPoint(1, Vec3(1f, 0f, 0f)), ssSpot(2, Vec3(0f, 0f, 50f))),
                ssCam, ssCamAt, 2,
            ) == setOf(2L))
        check("spot shadows: the cap is the two highest priorities",
            selectSpotShadowLights(
                listOf(
                    ssSpot(1, Vec3(0f, 0f, 30f)),
                    ssSpot(2, Vec3(0f, 0f, 10f)),
                    ssSpot(3, Vec3(0f, 0f, 20f)),
                ),
                ssCam, ssCamAt, 2,
            ) == setOf(2L, 3L))
        check("spot shadows: empty and no-spots are empty",
            selectSpotShadowLights(emptyList(), ssCam, ssCamAt, 2).isEmpty() &&
                selectSpotShadowLights(listOf(ssPoint(1, Vec3.ZERO)), ssCam, ssCamAt, 2).isEmpty())
        check("spot shadows: priority golden at the doubly-offset point (1.0 exactly)",
            closeTo(spotShadowPriority(ssSpot(1, Vec3(0f, 0f, 5f)), ssCam, ssCamAt), 1f))
        check("spot shadows: closer beats farther at equal radius",
            spotShadowPriority(ssSpot(1, Vec3(0f, 0f, 10f)), ssCam, ssCamAt) >
                spotShadowPriority(ssSpot(3, Vec3(0f, 0f, 30f)), ssCam, ssCamAt) &&
                selectSpotShadowLights(
                    listOf(
                        ssSpot(3, Vec3(0f, 0f, 30f)),
                        ssSpot(2, Vec3(0f, 0f, 20f)),
                        ssSpot(1, Vec3(0f, 0f, 10f)),
                    ),
                    ssCam, ssCamAt, 2,
                ) == setOf(1L, 2L))
        check("spot shadows: bigger beats smaller at equal distance",
            spotShadowPriority(ssSpot(1, Vec3(0f, 0f, 20f), radius = 10f), ssCam, ssCamAt) >
                spotShadowPriority(ssSpot(2, Vec3(0f, 0f, 20f), radius = 2f), ssCam, ssCamAt))
        check("spot shadows: the double offset decides (4/68, 0.04, 4/148)",
            closeTo(
                spotShadowPriority(
                    ssSpot(1, Vec3(10f, 0f, 0f), radius = 2f,
                        rotation = Quat.aroundAxis(Vec3(0f, 1f, 0f), PI.toFloat() / 2f)),
                    ssCam, ssCamAt,
                ), (4f / 68f),
            ) &&
                closeTo(
                    spotShadowPriority(ssSpot(2, Vec3(10f, 0f, 0f), radius = 2f), ssCam, ssCamAt),
                    0.04f,
                ) &&
                closeTo(
                    spotShadowPriority(
                        ssSpot(3, Vec3(10f, 0f, 0f), radius = 2f,
                            rotation = Quat.aroundAxis(Vec3(0f, 1f, 0f), -PI.toFloat() / 2f)),
                        ssCam, ssCamAt,
                    ), (4f / 148f),
                ) &&
                selectSpotShadowLights(
                    listOf(
                        ssSpot(3, Vec3(10f, 0f, 0f), radius = 2f,
                            rotation = Quat.aroundAxis(Vec3(0f, 1f, 0f), -PI.toFloat() / 2f)),
                        ssSpot(2, Vec3(10f, 0f, 0f), radius = 2f),
                        ssSpot(1, Vec3(10f, 0f, 0f), radius = 2f,
                            rotation = Quat.aroundAxis(Vec3(0f, 1f, 0f), PI.toFloat() / 2f)),
                    ),
                    ssCam, ssCamAt, 2,
                ) == setOf(1L, 2L))
        check("spot shadows: ties keep input order (stable sort, the viewer's insertion sort)",
            selectSpotShadowLights(
                listOf(
                    ssSpot(5, Vec3(0f, 0f, 10f)),
                    ssSpot(6, Vec3(0f, 0f, 10f)),
                    ssSpot(7, Vec3(0f, 0f, 10f)),
                ),
                ssCam, ssCamAt, 2,
            ) == setOf(5L, 6L))
        // Radius zero cannot come through the resolver — it drops
        // radius ≤ 0 lights (the viewer's render-time skip, already
        // pinned by the E-3 check above) — so the zero-radius spec is
        // hand-built here to test the selector itself.
        val ssZeroSpec = FilamentLightSpec(
            localId = 1, isSpot = true, position = Vec3(0f, 0f, 1f), direction = Vec3(0f, 0f, -1f),
            colorR = 1f, colorG = 1f, colorB = 1f, intensityCandela = 10f, falloff = 0f, radius = 0f,
            spotInner = 0.785f, spotOuter = 0.785f, projectionTexture = e3tex,
        )
        check("spot shadows: radius zero scores zero and is out of the cap",
            closeTo(spotShadowPriority(ssZeroSpec, ssCam, ssCamAt), 0f) &&
                selectSpotShadowLights(
                    listOf(
                        ssZeroSpec,
                        ssSpot(2, Vec3(0f, 0f, 50f)),
                        ssSpot(3, Vec3(0f, 0f, 10f)),
                    ),
                    ssCam, ssCamAt, 2,
                ) == setOf(2L, 3L))
        check("spot shadows: a camera on the eval point scores finite, not infinite/NaN",
            spotShadowPriority(ssSpot(1, Vec3(0f, 0f, 0f), radius = 5f), Vec3(0f, 0f, 0f), ssCamAt)
                .let { it.isFinite() && abs(it.toDouble() - 25_000_000.0) < 10.0 })
        check("spot shadows: the resolver carries the light radius (the priority input)",
            closeTo(e3filSpot.radius, 10f) &&
                closeTo(ssSpot(9, Vec3(0f, 0f, 5f), radius = 5f).radius, 5f))
        check("spot shadows: the Settings rows carry the viewer labels (None / Sun/Moon / Sun/Moon + Projectors)",
            SHADOW_DETAIL_LEVELS.map { it.first } == listOf(0, 1, 2) &&
                SHADOW_DETAIL_LEVELS.map { it.second } ==
                listOf("None", "Sun/Moon", "Sun/Moon + Projectors"))
        // The sync rebuild-on-flip, against a fresh recording backend:
        // a slot change rebuilds the entity (no setCastShadows).
        val ssBackend = E3RecordingBackend()
        val ssSync = FilamentLightSync(ssBackend)
        val ssSpec = e3filSpec(1, 12f, spot = true)
        val ssW1 = ssSync.sync(listOf(ssSpec), mapOf(1L to 1f), setOf(1L))
        check("spot shadows: a winning spot is created with castShadows(true)",
            ssW1 == FilamentLightSyncResult(1, 0, 0, 0, 1) &&
                ssBackend.creates.single().third && ssSync.shadowWinners() == setOf(1L))
        val ssW2 = ssSync.sync(listOf(ssSpec), mapOf(1L to 1f), emptySet())
        check("spot shadows: losing a slot destroys and recreates with castShadows(false) — no setCastShadows",
            ssW2 == FilamentLightSyncResult(1, 0, 0, 1, 1) &&
                ssBackend.destroys.size == 1 && !ssBackend.creates.last().third &&
                ssSync.shadowWinners().isEmpty())
        val ssBackend2 = E3RecordingBackend()
        val ssPointSync = FilamentLightSync(ssBackend2)
        val ssW3 = ssPointSync.sync(listOf(e3filSpec(2, 20f)), mapOf(2L to 1f), setOf(2L))
        check("spot shadows: a point light listed as a winner still never casts",
            ssW3 == FilamentLightSyncResult(1, 0, 0, 0, 1) &&
                !ssBackend2.creates.single().third && ssPointSync.shadowWinners().isEmpty())
        // The setting persists per account, fails open, and clamps.
        val shCfg = AppConfig(shadowDetail = 1)
        val shBack = AppConfig.fromProperties(shCfg.toProperties())
        check("spot shadows: config round-trips the shadow-detail level",
            shBack.shadowDetail == 1)
        check("spot shadows: the default level is 2 (viewer default)",
            AppConfig().shadowDetail == SHADOW_DETAIL_DEFAULT)
        val shCorrupt = Properties().apply { setProperty("shadowDetail", "maybe") }
        check("spot shadows: a corrupt level fails open to the viewer default",
            AppConfig.fromProperties(shCorrupt).shadowDetail == SHADOW_DETAIL_DEFAULT)
        val shRange = Properties().apply {
            setProperty("shadowDetail", "9")
        }
        check("spot shadows: an out-of-range level clamps to 2",
            AppConfig.fromProperties(shRange).shadowDetail == 2)
        val shNeg = Properties().apply { setProperty("shadowDetail", "-1") }
        check("spot shadows: a negative level clamps to 0",
            AppConfig.fromProperties(shNeg).shadowDetail == 0)
        // Renderer wiring: construction is GL-free; the level defaults
        // to 2 and is settable; no winners before the first sync.
        val ssRenderer = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        check("spot shadows: the renderer defaults to shadow detail 2 with no winners before the first sync",
            ssRenderer.shadowDetail == SHADOW_DETAIL_DEFAULT &&
                ssRenderer.lastSpotShadowWinners.isEmpty())
        ssRenderer.shadowDetail = 0
        check("spot shadows: the renderer shadow detail is settable (Settings writes it)",
            ssRenderer.shadowDetail == 0)

        runSunShadowChecks()

        // ---- Spot projector (design §6, E-3 projection texture /
        // focus / ambiance; mirror of Android SpotProjectorTest,
        // sessions 244/245, mirror cycle 29) ----
        // Hand-computed vectors, derived from the viewer's
        // `setupSpotLight` frustum math and the deferredUtil helpers
        // — not from the trunk's own code, so a wrong resolver fails.
        // The 19 checks below are Android's 19/19, one per test.
        val pjTex = e3tex
        // 90° about Y: maps (0,0,−1) → (−1,0,0).
        val pjRotY90 = Quat.aroundAxis(Vec3(0f, 1f, 0f), PI.toFloat() / 2f)
        fun pjProjector(
            origin: Vec3 = Vec3(0f, 0f, -1f),
            axis: Vec3 = Vec3(0f, 0f, -1f),
            right: Vec3 = Vec3(1f, 0f, 0f),
            up: Vec3 = Vec3(0f, 1f, 0f),
            tanHalfFov: Float = 1f,
            aspect: Float = 1f,
            near: Float = 2f,
            far: Float = 11f,
            range: Float = 9f,
            size: Float = 15f,
            center: Vec3 = Vec3(0f, 0f, 0f),
        ) = SpotProjector(
            localId = 1L, texture = pjTex, origin = origin, axis = axis,
            right = right, up = up, tanHalfFov = tanHalfFov, aspect = aspect,
            near = near, far = far, range = range, focus = 2f, ambiance = 0.25f,
            projLod = 8f, colorR = 0.5f, colorG = 0.5f, colorB = 0.5f,
            falloff = 0.375f, size = size, center = center,
        )
        fun pjVecEq(a: Vec3, b: Vec3) =
            closeTo(a.x, b.x) && closeTo(a.y, b.y) && closeTo(a.z, b.z)
        check("spot projector: origin identity case (at (0,0,−3), dist 2, origin (0,0,−1))",
            pjVecEq(
                projectorOrigin(Vec3(0f, 0f, 0f), Quat.IDENTITY, Vec3(2f, 4f, 6f), (PI / 2).toFloat()),
                Vec3(0f, 0f, -1f),
            ))
        check("spot projector: origin narrow fov (fov π/3, origin z √3−1)",
            closeTo(
                projectorOrigin(Vec3(0f, 0f, 0f), Quat.IDENTITY, Vec3(2f, 2f, 2f), (PI / 3).toFloat()).z,
                0.7320508f,
            ))
        check("spot projector: origin rotated 90 about Y (origin (−1,0,0))",
            pjVecEq(
                projectorOrigin(Vec3(0f, 0f, 0f), pjRotY90, Vec3(2f, 4f, 6f), (PI / 2).toFloat()),
                Vec3(-1f, 0f, 0f),
            ))
        check("spot projector: range is radius ×1.5 minus scaleZ (10 → 9)",
            closeTo(projectorRange(10f, 6f), 9f))
        check("spot projector: range clamps degenerate far below near to 1e-3",
            closeTo(projectorRange(10f, 20f), 1e-3f) &&
                closeTo(projectorRange(0f, 6f), 1e-3f))
        check("spot projector: on-axis point projects to centre",
            projectToTc(pjProjector(), Vec3(0f, 0f, -5f)).let {
                !it.clipped && closeTo(it.u, 0.5f) && closeTo(it.v, 0.5f) && insideCone(it)
            })
        check("spot projector: off-axis point projects to u 0.75",
            projectToTc(pjProjector(), Vec3(2f, 0f, -5f)).let {
                !it.clipped && closeTo(it.u, 0.75f) && closeTo(it.v, 0.5f) && insideCone(it)
            })
        check("spot projector: aspect widens u (0.5 aspect → u 1.0, outside the cone)",
            projectToTc(pjProjector(aspect = 0.5f), Vec3(2f, 0f, -5f)).let {
                !it.clipped && closeTo(it.u, 1f) && !insideCone(it)
            })
        check("spot projector: point behind near plane is clipped (the light center itself)",
            projectToTc(pjProjector(), Vec3(0f, 0f, 0f)).let { it.clipped && !insideCone(it) })
        check("spot projector: point beyond size is clipped, exactly at size too",
            projectToTc(pjProjector(), Vec3(0f, 0f, -16f)).clipped &&
                projectToTc(pjProjector(), Vec3(0f, 0f, -15f)).clipped)
        check("spot projector: cone test is strict on 0 and 1",
            !insideCone(ProjectedTc(0f, 0.5f, false)) &&
                !insideCone(ProjectedTc(1f, 0.5f, false)) &&
                !insideCone(ProjectedTc(0.5f, 0f, false)) &&
                !insideCone(ProjectedTc(0.5f, 1f, false)) &&
                insideCone(ProjectedTc(0.999f, 0.001f, false)) &&
                !insideCone(ProjectedTc(0.5f, 0.5f, true)))
        check("spot projector: focus lod is 0 at focus and projLod at focus plus range",
            closeTo(focusLodFor(2f, 2f, 9f, 8f), 0f) &&
                closeTo(focusLodFor(11f, 2f, 9f, 8f), 8f) &&
                closeTo(focusLodFor(6.5f, 2f, 9f, 8f), 4f) &&
                closeTo(focusLodFor(0f, 2f, 9f, 8f), 0f) &&
                closeTo(focusLodFor(99f, 2f, 9f, 8f), 8f))
        check("spot projector: focus lod degenerate range takes the limit",
            closeTo(focusLodFor(5f, 2f, 0f, 8f), 8f) &&
                closeTo(focusLodFor(1f, 2f, 0f, 8f), 0f))
        check("spot projector: diffuse edge fade (centre 1, edge 0.2, lod 0 sharp, projLod 0 sharp)",
            closeTo(diffuseEdgeFade(0.5f, 0.5f, 8f, 8f), 1f) &&
                closeTo(diffuseEdgeFade(0.5f, 0.5f, 0f, 8f), 1f) &&
                closeTo(diffuseEdgeFade(0.05f, 0.5f, 8f, 8f), 0.2f) &&
                closeTo(diffuseEdgeFade(0f, 0.5f, 8f, 8f), 0f) &&
                closeTo(diffuseEdgeFade(0.05f, 0.5f, 8f, 0f), 1f) &&
                closeTo(diffuseEdgeFade(0.05f, 0.5f, 4f, 8f), 0.2f) &&
                closeTo(diffuseEdgeFade(0.05f, 0.5f, 2f, 8f), 0.4f))
        check("spot projector: ambient radial falloff (centre 1, edge 0, quarter 0.75)",
            closeTo(ambientRadialFalloff(0.5f, 0.5f), 1f) &&
                closeTo(ambientRadialFalloff(0.5f, 1f), 0f) &&
                closeTo(ambientRadialFalloff(0f, 0f), 0f) &&
                closeTo(ambientRadialFalloff(0.75f, 0.5f), 0.75f))
        check("spot projector: projector lod is log2 of width (256 → 8, 1024 → 10, ≤1 → 0)",
            closeTo(projectorLod(256), 8f) &&
                closeTo(projectorLod(1024), 10f) &&
                closeTo(projectorLod(1), 0f) &&
                closeTo(projectorLod(0), 0f))
        // The resolve vectors: intensity 0.5 / falloff 0.75 through the
        // resolver, so colorA 0.5 and lightFalloff 0.375 — the same
        // numbers Android's spotSpec pins by hand.
        fun pjSpotSpec() = resolveFilamentLights(listOf(
            NearbyLight(7L, Vec3(0f, 0f, 0f),
                LightParams(1f, 1f, 1f, 0.5f, 10f, 0.75f, 0f), 0f,
                LightImageParams(pjTex, (PI / 2).toFloat(), 2f, 0.25f)),
        )).single()
        check("spot projector: resolve identity spot (origin, basis, near/far/range, colour × alpha, falloff)",
            resolveSpotProjector(pjSpotSpec(), LightImageParams(pjTex, (PI / 2).toFloat(), 2f, 0.25f),
                Quat.IDENTITY, Vec3(2f, 4f, 6f), 256)?.let { p ->
                p.localId == 7L && p.texture == pjTex &&
                    pjVecEq(p.origin, Vec3(0f, 0f, -1f)) &&
                    pjVecEq(p.axis, Vec3(0f, 0f, -1f)) &&
                    pjVecEq(p.right, Vec3(1f, 0f, 0f)) &&
                    pjVecEq(p.up, Vec3(0f, 1f, 0f)) &&
                    closeTo(p.tanHalfFov, 1f) && closeTo(p.aspect, 0.5f) &&
                    closeTo(p.near, 2f) && closeTo(p.far, 11f) && closeTo(p.range, 9f) &&
                    closeTo(p.focus, 2f) && closeTo(p.ambiance, 0.25f) &&
                    closeTo(p.projLod, 8f) &&
                    closeTo(p.colorR, 0.5f) && closeTo(p.colorG, 0.5f) && closeTo(p.colorB, 0.5f) &&
                    closeTo(p.falloff, 0.375f) && closeTo(p.size, 15f) &&
                    pjVecEq(p.center, Vec3(0f, 0f, 0f))
            } == true)
        check("spot projector: resolve rotated spot (origin/axis/right rotate with the prim)",
            resolveSpotProjector(pjSpotSpec(), LightImageParams(pjTex, (PI / 2).toFloat(), 2f, 0.25f),
                pjRotY90, Vec3(2f, 4f, 6f), 256)?.let { p ->
                pjVecEq(p.origin, Vec3(-1f, 0f, 0f)) &&
                    pjVecEq(p.axis, Vec3(-1f, 0f, 0f)) &&
                    pjVecEq(p.right, Vec3(0f, 0f, -1f)) &&
                    pjVecEq(p.up, Vec3(0f, 1f, 0f))
            } == true)
        check("spot projector: resolve returns null without spot, texture, or width",
            resolveSpotProjector(pjSpotSpec().copy(isSpot = false),
                LightImageParams(pjTex, (PI / 2).toFloat(), 2f, 0.25f),
                Quat.IDENTITY, Vec3(2f, 4f, 6f), 256) == null &&
                resolveSpotProjector(pjSpotSpec().copy(projectionTexture = null),
                    LightImageParams(pjTex, (PI / 2).toFloat(), 2f, 0.25f),
                    Quat.IDENTITY, Vec3(2f, 4f, 6f), 256) == null &&
                resolveSpotProjector(pjSpotSpec(), LightImageParams(pjTex, (PI / 2).toFloat(), 2f, 0.25f),
                    Quat.IDENTITY, Vec3(2f, 4f, 6f), null) == null)
        // Resolver fields: colorA is the intensity, lightFalloff is the
        // stored falloff × 0.5 — the deferred shader uniform, distinct
        // from Filament's falloff distance (radius × 1.5).
        check("spot projector: the resolver carries colorA (= intensity) and lightFalloff (= falloff × 0.5)",
            closeTo(pjSpotSpec().colorA, 0.5f) &&
                closeTo(pjSpotSpec().lightFalloff, 0.375f) &&
                closeTo(pjSpotSpec().falloff, 15f))
        // Prefetch wiring: residency only — a resident texture is
        // returned (and marked used-this-frame by the store), a
        // missing one is absent and picked up by a later sync once
        // recorded (retry, no back-off); a point light is never
        // prefetched.
        val pjStore = GpuTextureStore()
        val pjTexB = Uuid.fromString("22222222-3333-4444-5555-666666666666")
        val pjPointSpec = resolveFilamentLights(listOf(
            NearbyLight(9L, Vec3(0f, 0f, 0f), LightParams.DEFAULT, 0f),
        )).single()
        pjStore.record(pjTex, 42, 1024L)
        check("spot projector: prefetch returns the resident texture and skips the missing one",
            prefetchProjectorTextures(listOf(pjSpotSpec(), pjSpotSpec().copy(localId = 8L, projectionTexture = pjTexB), pjPointSpec)) { pjStore.get(it) } == setOf(pjTex))
        pjStore.record(pjTexB, 43, 1024L)
        check("spot projector: prefetch picks a texture up on a later sync once it is recorded (retry, no back-off)",
            prefetchProjectorTextures(listOf(pjSpotSpec().copy(localId = 8L, projectionTexture = pjTexB))) { pjStore.get(it) } == setOf(pjTexB))
        check("spot projector: prefetch of an empty spec list is empty",
            prefetchProjectorTextures(emptyList()) { pjStore.get(it) }.isEmpty())
        // Bound-projector selection: first resident in selection
        // order wins; a non-resident first candidate is skipped; null
        // when nothing is resident or no spot carries a texture.
        val pjImage = LightImageParams(pjTex, (PI / 2).toFloat(), 2f, 0.25f)
        val pjWidths = mapOf(pjTex to 256)
        check("spot projector: the bound projector is the first resident candidate in selection order",
            selectBoundProjector(
                listOf(
                    ProjectorCandidate(pjSpotSpec(), pjImage, Quat.IDENTITY, Vec3(2f, 4f, 6f)),
                    ProjectorCandidate(pjSpotSpec().copy(localId = 8L, projectionTexture = pjTexB), pjImage, Quat.IDENTITY, Vec3(2f, 4f, 6f)),
                ),
                { pjWidths[it] },
            )?.localId == 7L)
        check("spot projector: a non-resident first candidate is skipped for the next resident one",
            selectBoundProjector(
                listOf(
                    ProjectorCandidate(pjSpotSpec().copy(localId = 8L, projectionTexture = pjTexB), pjImage, Quat.IDENTITY, Vec3(2f, 4f, 6f)),
                    ProjectorCandidate(pjSpotSpec(), pjImage, Quat.IDENTITY, Vec3(2f, 4f, 6f)),
                ),
                { if (it == pjTex) 256 else null },
            )?.localId == 7L)
        check("spot projector: no bound projector when nothing is resident or no spot carries a texture",
            selectBoundProjector(
                listOf(ProjectorCandidate(pjSpotSpec(), pjImage, Quat.IDENTITY, Vec3(2f, 4f, 6f))),
                { null },
            ) == null &&
                selectBoundProjector(
                    listOf(ProjectorCandidate(pjPointSpec, pjImage, Quat.IDENTITY, Vec3(2f, 4f, 6f))),
                    { 256 },
                ) == null)
        // Renderer wiring: construction is GL-free; no projector
        // textures before the first sync, and clearLights leaves the
        // set empty (no live feed yet).
        val pjRenderer = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        check("spot projector: the renderer starts with no resident projector textures and clearLights keeps it there",
            pjRenderer.lastProjectorTextures.isEmpty() &&
                pjRenderer.filamentLightCount == 0)

        // ---- GPU texture eviction (design §6; mirror of Android TextureEvictionTest, sessions 231/232/233) ----
        // The policy is a pure port: same 256 MiB default, same
        // oldest-first never-used-this-frame victims, same exact
        // mip-chain byte sum. The store checks below run without GL
        // (GpuTextureStore takes the delete callback, so the test
        // collects deleted handles instead of calling glDeleteTextures).
        fun evictId(n: Int) = Uuid(0L, n.toLong())
        fun evictEntry(n: Int, bytes: Long, frame: Long) = TextureEviction.Entry(evictId(n), bytes, frame)
        check("eviction: gpuBytes sums the mip levels",
            TextureEviction.gpuBytes(TextureData(4, 4, false, listOf(ByteArray(64), ByteArray(16), ByteArray(4)))) == 84L)
        check("eviction: default budget is 256 MiB",
            TextureEviction.DEFAULT_BUDGET_BYTES == 256L * 1024 * 1024)
        check("eviction: under budget evicts nothing",
            TextureEviction.selectVictims(listOf(evictEntry(1, 100, 1), evictEntry(2, 100, 2)), 100, 1000, emptySet()).isEmpty())
        check("eviction: exactly at budget evicts nothing",
            TextureEviction.selectVictims(listOf(evictEntry(1, 400, 1), evictEntry(2, 400, 2)), 200, 1000, emptySet()).isEmpty())
        check("eviction: evicts oldest first until under budget",
            TextureEviction.selectVictims(
                listOf(evictEntry(1, 400, 1), evictEntry(2, 400, 5), evictEntry(3, 400, 3)),
                200, 1000, emptySet(),
            ) == listOf(evictId(1)))
        check("eviction: evicts several oldest in order",
            TextureEviction.selectVictims(
                listOf(evictEntry(1, 300, 1), evictEntry(2, 300, 2), evictEntry(3, 300, 3), evictEntry(4, 300, 4)),
                300, 1000, emptySet(),
            ) == listOf(evictId(1), evictId(2)))
        check("eviction: never evicts a texture used this frame",
            TextureEviction.selectVictims(
                listOf(evictEntry(1, 400, 1), evictEntry(2, 400, 5), evictEntry(3, 400, 3)),
                200, 1000, setOf(evictId(1)),
            ) == listOf(evictId(3)))
        check("eviction: all used this frame means nothing can be evicted",
            TextureEviction.selectVictims(
                listOf(evictEntry(1, 400, 1), evictEntry(2, 400, 2)),
                500, 1000, setOf(evictId(1), evictId(2)),
            ).isEmpty())
        check("eviction: oversize incoming is still admitted after evicting all eligible",
            TextureEviction.selectVictims(
                listOf(evictEntry(1, 400, 1), evictEntry(2, 400, 2)),
                2000, 1000, emptySet(),
            ) == listOf(evictId(1), evictId(2)))
        check("eviction: oversize incoming keeps textures used this frame",
            TextureEviction.selectVictims(
                listOf(evictEntry(1, 400, 1), evictEntry(2, 400, 2)),
                2000, 1000, setOf(evictId(1)),
            ) == listOf(evictId(2)))
        check("eviction: empty entries evict nothing",
            TextureEviction.selectVictims(emptyList(), 100, 1000, emptySet()).isEmpty())
        check("eviction: equal lastUsedFrame keeps insertion order",
            TextureEviction.selectVictims(
                listOf(evictEntry(1, 300, 7), evictEntry(2, 300, 7), evictEntry(3, 300, 7)),
                300, 600, emptySet(),
            ) == listOf(evictId(1), evictId(2)))
        // Viewer budget formula (llviewertexture.cpp:483): budget =
        // max(1024, VRAM/2) when RenderMaxVRAMBudget is 0, else the
        // setting; target = max(min(budget−512, budget×0.8), 768 MB).
        check("eviction: viewer budget autodetects as max(1024, VRAM/2)",
            TextureEviction.viewerBudgetMb(2048, 0) == 1024L &&
                TextureEviction.viewerBudgetMb(4096, 0) == 2048L &&
                TextureEviction.viewerBudgetMb(512, 0) == 1024L)
        check("eviction: viewer budget honours a non-zero RenderMaxVRAMBudget",
            TextureEviction.viewerBudgetMb(4096, 512) == 512L)
        check("eviction: viewer target is max(min(budget−512, budget×0.8), 768)",
            TextureEviction.viewerTargetMb(1024) == 768L &&
                TextureEviction.viewerTargetMb(2048) == 1536L &&
                TextureEviction.viewerTargetMb(4096) == 3276L)
        // Store: frame counter, lastUsed/bytes accounting, evictFor
        // on upload, textureCount/textureBytesUsed diagnostics.
        val evictStore = GpuTextureStore(budgetBytes = 1000L)
        evictStore.beginFrame()
        evictStore.record(evictId(1), 11, 400)
        evictStore.record(evictId(2), 22, 400)
        check("eviction: store admits and reports count + bytes",
            evictStore.textureCount == 2 && evictStore.textureBytesUsed == 800L)
        val evictDeleted = ArrayList<Int>()
        val evictStore2 = GpuTextureStore(budgetBytes = 1000L) { evictDeleted += it }
        evictStore2.beginFrame()
        evictStore2.evictFor(400); evictStore2.record(evictId(1), 11, 400)
        // Each admission lands in its own frame: a texture recorded
        // this frame is used this frame, so it is protected from
        // eviction by a later upload in the SAME frame (the Android
        // GpuTextures shape — evictFor runs before the upload is
        // recorded, and usedThisFrame already holds this frame's
        // admissions). Admitting all three in one frame would leave
        // nothing evictable, which is the next check's case, not this one.
        evictStore2.beginFrame()
        evictStore2.evictFor(400); evictStore2.record(evictId(2), 22, 400)
        evictStore2.beginFrame()
        evictStore2.evictFor(400); evictStore2.record(evictId(3), 33, 400)
        check("eviction: store evicts on upload past the budget and deletes the GL handle",
            evictStore2.textureCount == 2 && evictStore2.textureBytesUsed == 800L &&
                evictDeleted == listOf(11) && evictStore2.get(evictId(1)) == null)
        val evictStore3 = GpuTextureStore(budgetBytes = 1000L)
        evictStore3.beginFrame()
        evictStore3.record(evictId(1), 11, 400)
        evictStore3.record(evictId(2), 22, 400)
        evictStore3.beginFrame()
        evictStore3.get(evictId(1))
        check("eviction: store never evicts a texture used this frame",
            evictStore3.evictFor(900) == listOf(evictId(2)))
        check("eviction: store frame counter advances once per beginFrame",
            evictStore3.frameCount == 2L)
        check("eviction: Filament spec budget matches the bridge budget",
            FilamentTextureEvictionSpec.BUDGET_BYTES == TextureEviction.DEFAULT_BUDGET_BYTES)

        // E-3 material pass checks live in runMaterialPassChecks() below —
        // extracted because run() hit the JVM 64 KB method limit (same as U-65).
        runMaterialPassChecks()

        // E-4 water-fog checks live in runWaterFogChecks() below — a
        // separate function for the same 64 KB reason.
        runWaterFogChecks()

        // U-66 Director checks live in runDirectorChecks() below — a
        // separate function for the same 64 KB reason.
        runDirectorChecks()

        // HUD attachment checks live in runHudChecks() below — a
        // separate function for the same 64 KB reason.
        runHudChecks()

        // Script dialogs + PBR water glint / underwater variant checks
        // (mirror cycle 37) — separate functions for the same 64 KB reason.
        runScriptDialogChecks()
        runWaterGlintChecks()

        // Killer Frost water prims — render decision (mirror cycle 85).
        runWaterPrimRenderChecks()

        // Mesh LOD policy checks live in runMeshLodChecks() below — a
        // separate function because run() hit the JVM 64 KB method limit
        // (mirror cycle 37: the HUD + script-dialog / water-glint
        // registrations pushed it over).
        runMeshLodChecks()

        // ---- Mesh LOD UI (design §6; lod-ui-spec.md §11, mirror cycle 14) ----
        // The §11 test vectors T2–T4/T7–T9 as resolver checks (T1/T5/T6/T10
        // are already asserted in the cycle-13 block above), plus the
        // LOD-UI state + formatting: settings clamps, RESET, the
        // histogram strip, the T11 card, and the draw-distance cull.
        // The vectors were computed in Decimal (half-up ll_round) and
        // re-verified in float32 before landing. T7 CAUGHT A REAL BUG on
        // the first run: the cycle-13 port used kotlin.math.round, which
        // is round-half-to-even on the JVM, not the viewer's
        // floor(x/b + 0.5)*b — tan 0.065 resolved to detail 1 and 0.245
        // to detail 2. MeshLod.selectDetail now implements ll_round with
        // the floor form; these vectors pin it.
        check("lod ui: T2 0.03 boundary rounds into lowest",
            MeshLod.selectDetail(33.33f, 1f) == 0 && MeshLod.selectDetail(33.34f, 1f) == 0)
        check("lod ui: T3 0.06 boundary is detail 1 on both sides",
            MeshLod.selectDetail(16.67f, 1f) == 1 && MeshLod.selectDetail(16.66f, 1f) == 1)
        check("lod ui: T4 0.24 boundary is detail 2 on both sides",
            MeshLod.selectDetail(4.17f, 1f) == 2 && MeshLod.selectDetail(4.16f, 1f) == 2)
        check("lod ui: T7 tan rounding flips the detail",
            MeshLod.selectDetail(10f, 0.25f) == 0 && MeshLod.selectDetail(10f, 0.35f) == 1 &&
                MeshLod.selectDetail(10f, 0.65f) == 2 && MeshLod.selectDetail(10f, 2.45f) == 3 &&
                MeshLod.selectDetail(10f, 0.3f) == 0 && MeshLod.selectDetail(10f, 0.6f) == 1 &&
                MeshLod.selectDetail(10f, 2.4f) == 2)
        check("lod ui: T8 lodFactor scales the apparent angle",
            MeshLod.selectDetail(20f, 2f, 0.5f) == 1)
        check("lod ui: T9 radius from scale",
            meshLodFor(10f, Vec3(2f, 2f, 2f)) == "medium_lod" &&
                meshLodDetailFor(10f, Vec3(2f, 2f, 2f)) == 2)
        check("lod ui: settings clamp to the slider ranges",
            LodUi.clampLodFactor(0.005f) == 0.01f && LodUi.clampLodFactor(9.9f) == 4.0f &&
                LodUi.clampLodFactor(Float.NaN) == 1.0f &&
                LodUi.clampDrawDistance(10) == 16 && LodUi.clampDrawDistance(600) == 512 &&
                LodUi.LodSettings.defaults() == LodUi.LodSettings(1.0f, 192, false))
        check("lod ui: RESET restores the 1.0 factor and keeps the rest",
            LodUi.LodSettings(2.5f, 300, true).withResetFactor() ==
                LodUi.LodSettings(1.0f, 300, true))
        check("lod ui: avatar factor default is shown, never a mesh factor",
            LodUi.AVATAR_LOD_FACTOR_DEFAULT == 0.5f && LodUi.LOD_FACTOR_MAX == 4.0f)
        run {
            val tmp = java.io.File.createTempFile("lod-ui-test", ".properties")
            try {
                val saved = AppConfig().copy(
                    renderVolumeLodFactor = 2.5f, drawDistance = 300, showLodDebug = true,
                )
                saved.save(tmp)
                val back = AppConfig.load(tmp)
                check("lod ui: AppConfig round-trips the LOD prefs",
                    back.renderVolumeLodFactor == 2.5f && back.drawDistance == 300 &&
                        back.showLodDebug && back.toLodSettings() ==
                        LodUi.LodSettings(2.5f, 300, true) &&
                        AppConfig().toLodSettings() == LodUi.LodSettings.defaults())
            } finally {
                tmp.delete()
            }
        }
        check("lod ui: histogram strip formats counts, dashes before the first frame",
            LodUi.formatLodHistogram(null) == "—" &&
                LodUi.formatLodHistogram(LodUi.LodHistogram(12, 40, 88, 5)) ==
                "lowest 12 · low 40 · medium 88 · high_lod 5" &&
                LodUi.formatLodHistogram(LodUi.LodHistogram(0, 0, 0, 0)) ==
                "lowest 0 · low 0 · medium 0 · high_lod 0" &&
                LodUi.LodHistogram(12, 40, 88, 5).total() == 145 &&
                LodUi.LodHistogram(12, 40, 88, 5).detailCount(2) == 88)
        check("lod ui: T11 card renders the canned snapshot, dashes for unreported inputs",
            LodUi.formatLodCard(LodUi.LodSelected(2, 4.17f, 1.0f, 0.2398f, 1.0f)) ==
                "LOD 2\nDistance: 4.2 m\nRadius: 1.00 m\ntan: 0.2398\nLOD factor: 1.00" &&
                LodUi.formatLodCard(LodUi.LodSelected(3, null, null, null, null)) ==
                "LOD 3\nDistance: —\nRadius: —\ntan: —\nLOD factor: —" &&
                LodUi.formatLodCard(null) == "No selection")
        check("lod ui: draw-distance cull is inclusive at the boundary",
            LodUi.withinDrawDistance(192f, 192) && !LodUi.withinDrawDistance(192.01f, 192) &&
                !LodUi.withinDrawDistance(Float.NaN, 192) && LodUi.withinDrawDistance(0f, 192))

        // ---- Retry-teleport race hardening (Android sessions 236/237, remote 37e6d3af; mirror cycle 15) ----
        // Pure port (TeleportSession.kt): the bridge app has no live teleport
        // session surface yet, so these checks pin the guard rules against
        // the tracker itself, mirroring TeleportSessionLifecycleTest — the
        // two new trunk tests plus the lifecycle/unguarded behaviour they
        // build on. The trunk's connected-restart async path (INITIATING
        // set, coroutine launched) is covered by its socket suite
        // (RegionSwitchTest, excluded in this sandbox); here the restart
        // is a synchronous callback, so determinism is asserted by the
        // callback never firing on the disconnected path.
        run {
            val t = TeleportSessionTracker { 1_700_000_000_000L }
            check("retry-teleport: lifecycle walks INITIATING -> CONTACTING -> PREPARING -> ARRIVING -> COMPLETED",
                run {
                    t.startTeleportSession("Ahern")
                    val initiating = t.current
                    t.updateTeleportProgress(PcTeleportPhase.CONTACTING, 40, "Contacting destination region...")
                    val contacting = t.current
                    t.updateTeleportProgress(PcTeleportPhase.PREPARING, 65, "Preparing avatar transfer...")
                    val preparing = t.current
                    t.updateTeleportProgress(PcTeleportPhase.ARRIVING, 90, "Arriving at destination...")
                    val arriving = t.current
                    t.completeTeleportSession("Ahern")
                    val completed = t.current
                    initiating?.phase == PcTeleportPhase.INITIATING && initiating?.stepPercent == 15 &&
                        initiating?.statusText?.contains("Ahern") == true &&
                        initiating?.attemptId == 1L && initiating?.startedAt == 1_700_000_000_000L &&
                        contacting?.phase == PcTeleportPhase.CONTACTING && contacting?.stepPercent == 40 &&
                        preparing?.phase == PcTeleportPhase.PREPARING && preparing?.stepPercent == 65 &&
                        arriving?.phase == PcTeleportPhase.ARRIVING && arriving?.stepPercent == 90 &&
                        completed?.phase == PcTeleportPhase.COMPLETED && completed?.stepPercent == 100 &&
                        completed?.statusText == "Arrived at destination" &&
                        completed?.regionName == "Ahern" && completed?.completedAt == 1_700_000_000_000L
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("retry-teleport: unguarded failure marks FAILED and cancel clears it",
                run {
                    t.startTeleportSession("Full Region")
                    t.failTeleportSession("Target region is full")
                    val failed = t.current
                    t.cancelTeleportSession()
                    failed?.phase == PcTeleportPhase.FAILED && failed?.error == "Target region is full" &&
                        failed?.statusText?.contains("Target region is full") == true &&
                        t.current == null
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("retry-teleport: unguarded failure on a null session fabricates FAILED (legacy, message handlers)",
                run {
                    t.failTeleportSession("late message")
                    val fabricated = t.current
                    fabricated?.phase == PcTeleportPhase.FAILED && fabricated?.error == "late message" &&
                        fabricated?.destination == "Destination"
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("retry-teleport: stale-attempt failure is a no-op once a newer attempt exists (s236 test 1)",
                run {
                    val first = t.startTeleportSession("First Target")
                    val second = t.startTeleportSession("Second Target")
                    t.failTeleportSession("stale lookup failed", attemptId = first.attemptId)
                    val kept = t.current
                    val staleNoop = second.attemptId > first.attemptId &&
                        kept?.destination == "Second Target" &&
                        kept?.phase == PcTeleportPhase.INITIATING && kept?.error == null
                    t.failTeleportSession("current lookup failed", attemptId = second.attemptId)
                    val failed = t.current
                    staleNoop && failed?.destination == "Second Target" &&
                        failed?.phase == PcTeleportPhase.FAILED &&
                        failed?.error == "current lookup failed"
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("retry-teleport: guarded failure does not resurrect a cleared session (s236 test 2)",
                run {
                    val started = t.startTeleportSession("Gone Target")
                    t.cancelTeleportSession()
                    t.failTeleportSession("late lookup failure", attemptId = started.attemptId)
                    t.current == null
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("retry-teleport: disconnected retry fails synchronously, session still FAILED, no restart launched (s236)",
                run {
                    t.startTeleportSession("Retry Target")
                    t.failTeleportSession("Connection lost")
                    var restarts = 0
                    t.retryTeleport(connected = false) { restarts++ }
                    val retried = t.current
                    retried?.destination == "Retry Target" &&
                        retried?.phase == PcTeleportPhase.FAILED &&
                        retried?.error == "Not connected to Second Life" && restarts == 0
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("retry-teleport: connected retry restarts under a new attempt id",
                run {
                    val first = t.startTeleportSession("Retry Target")
                    t.failTeleportSession("Connection lost")
                    var restartedWith: String? = null
                    t.retryTeleport(connected = true) { restartedWith = it }
                    val retried = t.current
                    restartedWith == "Retry Target" &&
                        retried?.destination == "Retry Target" &&
                        retried?.phase == PcTeleportPhase.INITIATING &&
                        retried?.attemptId == first.attemptId + 1L
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("retry-teleport: a restart that throws before starting fails under the new attempt id",
                run {
                    t.startTeleportSession("Retry Target")
                    t.retryTeleport(connected = true) { throw IllegalStateException("logout raced the retry") }
                    val failed = t.current
                    failed?.phase == PcTeleportPhase.FAILED &&
                        failed?.error == "logout raced the retry"
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("retry-teleport: beginLookup stamps the attempt id the lookup failure is guarded with",
                run {
                    val attempt = t.beginLookup("Lookup Target")
                    val newer = t.startTeleportSession("Newer Target")
                    t.failTeleportSession("lookup failed", attemptId = attempt)
                    val kept = t.current
                    attempt > 0L && newer.attemptId > attempt &&
                        kept?.destination == "Newer Target" &&
                        kept?.phase == PcTeleportPhase.INITIATING
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("retry-teleport: retry with no session does nothing and never restarts",
                run {
                    var restarts = 0
                    t.retryTeleport(connected = true) { restarts++ }
                    t.retryTeleport(connected = false) { restarts++ }
                    t.current == null && restarts == 0
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("retry-teleport: progress on a null session starts a stamped session, percent clamped",
                run {
                    t.updateTeleportProgress(PcTeleportPhase.CONTACTING, 140, "Contacting...")
                    val cur = t.current
                    cur?.phase == PcTeleportPhase.CONTACTING && cur?.stepPercent == 100 &&
                        cur?.attemptId == 1L
                })
        }

        // ---- Teleport progress panel (mirror cycle 17, on the cycle-15 guard) ----
        // Pure panel logic (TeleportPanel.kt): phase/destination/attempt/
        // elapsed display, Retry gated to FAILED through the epoch guard
        // (RETRY HOME included — Android cycle-17 hardening gap), Cancel
        // local-only, Dismiss of terminal states, lookup failures
        // guarded by attempt id. No Swing here (headless selftest); the
        // controls mount in Main.kt when a live session consumer exists.
        run {
            check("teleport-panel: phase labels cover all seven trunk phases, no invented phase",
                PcTeleportPhase.values().all { TeleportPanel.phaseLabel(it).isNotBlank() } &&
                    TeleportPanel.phaseLabel(PcTeleportPhase.INITIATING) == "Initiating…" &&
                    TeleportPanel.phaseLabel(PcTeleportPhase.CONTACTING) == "Contacting region…" &&
                    TeleportPanel.phaseLabel(PcTeleportPhase.PREPARING) == "Preparing transfer…" &&
                    TeleportPanel.phaseLabel(PcTeleportPhase.ARRIVING) == "Arriving…" &&
                    TeleportPanel.phaseLabel(PcTeleportPhase.COMPLETED) == "Arrived" &&
                    TeleportPanel.phaseLabel(PcTeleportPhase.FAILED) == "Teleport failed" &&
                    TeleportPanel.phaseLabel(PcTeleportPhase.CANCELLED) == "Cancelled")
        }
        run {
            val t = TeleportSessionTracker { 1_700_000_000_000L }
            check("teleport-panel: destination shows region name when resolved, else the destination",
                run {
                    t.startTeleportSession("Ahern")
                    val unresolved = TeleportPanel.viewFor(t.current, connected = true, restartAvailable = true, now = 1_700_000_000_000L)
                    t.updateTeleportProgress(PcTeleportPhase.ARRIVING, 90, "Arriving at destination...", regionName = "Ahern")
                    val resolved = TeleportPanel.viewFor(t.current, connected = true, restartAvailable = true, now = 1_700_000_000_000L)
                    unresolved?.destinationText == "Ahern" && resolved?.destinationText == "Ahern" &&
                        unresolved?.phaseLabel == "Initiating…" && resolved?.phaseLabel == "Arriving…" &&
                        resolved?.stepPercent == 90
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("teleport-panel: 'Home' destination displays as Home",
                run {
                    t.startTeleportSession("Home")
                    TeleportPanel.viewFor(t.current, connected = true, restartAvailable = true, now = 0L)
                        ?.destinationText == "Home"
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("teleport-panel: blank destination falls back to Unknown destination and disables retry",
                run {
                    t.startTeleportSession("   ")
                    t.failTeleportSession("lookup failed")
                    val view = TeleportPanel.viewFor(t.current, connected = true, restartAvailable = true, now = 0L)
                    view?.destinationText == "Unknown destination" && view?.retryEnabled == false &&
                        view?.retryUnavailableReason == "Unknown destination" &&
                        view?.dismissEnabled == true
                })
        }
        run {
            val t = TeleportSessionTracker { 1_700_000_000_000L }
            check("teleport-panel: attempt id shows only when stamped, elapsed formats seconds and minutes",
                run {
                    t.startTeleportSession("Ahern")
                    val start = TeleportPanel.viewFor(t.current, connected = true, restartAvailable = true, now = 1_700_000_000_000L)
                    val later = TeleportPanel.viewFor(t.current, connected = true, restartAvailable = true, now = 1_700_000_000_000L + 65_000L)
                    t.completeTeleportSession("Ahern")
                    val done = TeleportPanel.viewFor(t.current, connected = true, restartAvailable = true, now = 1_700_000_000_000L + 65_000L)
                    start?.attemptText == "Attempt #1" && start?.elapsedText == "0s" &&
                        later?.elapsedText == "1m 05s" && done?.elapsedText == "0s" &&
                        done?.phaseLabel == "Arrived" && done?.dismissEnabled == true &&
                        done?.retryEnabled == false && done?.cancelEnabled == false
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("teleport-panel: no session hides the panel",
                TeleportPanel.viewFor(t.current, connected = true, restartAvailable = true, now = 0L) == null)
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("teleport-panel: retry is FAILED-only — never mid-flight, never disconnected, never unwired (RETRY HOME included)",
                run {
                    t.startTeleportSession("Home")
                    val midFlight = TeleportPanel.viewFor(t.current, connected = true, restartAvailable = true, now = 0L)
                    t.failTeleportSession("Connection lost")
                    val failedConnected = TeleportPanel.viewFor(t.current, connected = true, restartAvailable = true, now = 0L)
                    val failedDisconnected = TeleportPanel.viewFor(t.current, connected = false, restartAvailable = true, now = 0L)
                    val failedUnwired = TeleportPanel.viewFor(t.current, connected = true, restartAvailable = false, now = 0L)
                    midFlight?.retryEnabled == false && midFlight?.cancelEnabled == true &&
                        failedConnected?.retryEnabled == true && failedConnected?.retryUnavailableReason == null &&
                        failedDisconnected?.retryEnabled == false &&
                        failedDisconnected?.retryUnavailableReason == "Not connected" &&
                        failedUnwired?.retryEnabled == false &&
                        failedUnwired?.retryUnavailableReason == "Retry launch not wired yet" &&
                        failedConnected?.cancelEnabled == false
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            val c = TeleportPanel.Controller(t, isConnected = { true }) { _ -> }
            check("teleport-panel: retry routes through the epoch guard — restart gets the destination under a new attempt id",
                run {
                    val first = t.startTeleportSession("Retry Target")
                    t.failTeleportSession("Connection lost")
                    var restartedWith: String? = null
                    val retrying = TeleportPanel.Controller(t, isConnected = { true }) { restartedWith = it }
                    retrying.retry()
                    val retried = t.current
                    restartedWith == "Retry Target" && retried?.phase == PcTeleportPhase.INITIATING &&
                        retried?.attemptId == first.attemptId + 1L && c.view(0L)?.retryEnabled == false
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("teleport-panel: retry after a newer session started retries the NEWER destination, never the stale one",
                run {
                    t.startTeleportSession("First Target")
                    t.failTeleportSession("first failed")
                    t.startTeleportSession("Second Target")
                    t.failTeleportSession("second failed")
                    var restartedWith: String? = null
                    TeleportPanel.Controller(t, isConnected = { true }) { restartedWith = it }.retry()
                    restartedWith == "Second Target" && t.current?.destination == "Second Target"
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("teleport-panel: disconnected retry never launches a restart and leaves the session FAILED",
                run {
                    t.startTeleportSession("Retry Target")
                    t.failTeleportSession("Connection lost")
                    var restarts = 0
                    TeleportPanel.Controller(t, isConnected = { false }) { restarts++ }.retry()
                    t.current?.phase == PcTeleportPhase.FAILED && restarts == 0
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("teleport-panel: cancel clears an in-flight session, dismiss clears a terminal state",
                run {
                    t.startTeleportSession("Cancel Target")
                    val c = TeleportPanel.Controller(t, isConnected = { true }, onRestart = null)
                    c.view(0L)?.cancelEnabled == true && c.view(0L)?.dismissEnabled == false &&
                        run { c.cancel(); t.current == null } &&
                        run {
                            t.startTeleportSession("Dismiss Target")
                            t.failTeleportSession("Target region is full")
                            val failed = c.view(0L)
                            failed?.dismissEnabled == true && failed?.cancelEnabled == false &&
                                run { c.dismiss(); t.current == null }
                        }
                })
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("teleport-panel: lookup failure for the current attempt surfaces the error; a stale one is a silent no-op",
                run {
                    val attempt = t.beginLookup("Lookup Target")
                    val c = TeleportPanel.Controller(t, isConnected = { true }, onRestart = null)
                    t.startTeleportSession("Newer Target")
                    c.lookupFailed("stale lookup failed", attempt)
                    val kept = c.view(0L)
                    val staleSilent = kept?.destinationText == "Newer Target" &&
                        kept?.phase == PcTeleportPhase.INITIATING && kept?.errorText == null
                    val currentAttempt = t.current?.attemptId ?: 0L
                    c.lookupFailed("current lookup failed", currentAttempt)
                    val failed = c.view(0L)
                    staleSilent && failed?.phase == PcTeleportPhase.FAILED &&
                        failed?.errorText == "current lookup failed" &&
                        failed?.statusText?.contains("current lookup failed") == true
                })
        }
        run {
            check("teleport-panel: no auto-clear invented — FAILED auto-clear seam is null (OPEN) and COMPLETED's 500 ms is the trunk's, not this panel's",
                TeleportPanel.FAILED_AUTO_CLEAR_MS == null)
        }
        run {
            val t = TeleportSessionTracker { 0L }
            check("teleport-panel: failed state shows the error text and the state's own status line, never an invented phase line",
                run {
                    t.startTeleportSession("Full Region")
                    t.updateTeleportProgress(PcTeleportPhase.CONTACTING, 40, "Contacting destination region...")
                    val inFlight = TeleportPanel.viewFor(t.current, connected = true, restartAvailable = true, now = 0L)
                    t.failTeleportSession("Target region is full")
                    val failed = TeleportPanel.viewFor(t.current, connected = true, restartAvailable = true, now = 0L)
                    inFlight?.errorText == null &&
                        inFlight?.statusText == "Contacting destination region..." &&
                        failed?.errorText == "Target region is full" &&
                        failed?.statusText?.contains("Target region is full") == true
                })
        }

        // ---- U-61: camera presets + LEAP-style camera API (pure + session verbs; no network) ----
        // Pinned against base remote main fe95aaba (local c32d129, tree
        // 9e63fb91): official viewer preset files at cf586871 + Penny
        // Patton over-the-shoulder table. The bridge port
        // (BridgeCameraPresets) is checked against the core on every
        // field, so a drift in either copy fails here, not on Joe's PC.
        fun u61close(a: Float, b: Float, eps: Float = 1e-4f) = abs(a - b) <= eps
        fun u61vclose(a: Vec3, b: Vec3, eps: Float = 1e-4f) =
            u61close(a.x, b.x, eps) && u61close(a.y, b.y, eps) && u61close(a.z, b.z, eps)

        // Preset vectors, exact numbers from the core landing record.
        check("camera: Front preset vectors are the official file values",
            CameraPreset.FRONT.cameraOffset == CameraOffset(2.2f, 0.0f, 0.0f) &&
                CameraPreset.FRONT.focusOffset == CameraOffset(0.0f, 0.0f, 0.0f))
        check("camera: Rear preset vectors are the official file values",
            CameraPreset.REAR.cameraOffset == CameraOffset(-3.0f, 0.0f, 0.75f) &&
                CameraPreset.REAR.focusOffset == CameraOffset(1.0f, 0.0f, 1.0f))
        check("camera: Side preset vectors are the official file values",
            CameraPreset.SIDE.cameraOffset == CameraOffset(-1.0f, 0.7f, 0.5f) &&
                CameraPreset.SIDE.focusOffset == CameraOffset(1.5f, 0.7f, 1.0f))
        check("camera: Penny Patton over-the-shoulder presets carry scale 1.5",
            CameraPreset.OVER_SHOULDER_LEFT.offsetScale == 1.5f &&
                CameraPreset.OVER_SHOULDER_CENTRE.offsetScale == 1.5f &&
                CameraPreset.OVER_SHOULDER_RIGHT.offsetScale == 1.5f &&
                CameraPreset.OVER_SHOULDER_LEFT.cameraOffset == CameraOffset(-2.0f, 0.4f, -0.2f) &&
                CameraPreset.OVER_SHOULDER_CENTRE.cameraOffset == CameraOffset(-2.0f, 0.0f, -0.2f) &&
                CameraPreset.OVER_SHOULDER_RIGHT.cameraOffset == CameraOffset(-2.0f, -0.4f, -0.2f))
        check("camera: FoV is 60 degrees in radians, zoom fraction is the preset-file value",
            u61close(CameraPreset.DEFAULT_FOV_RADIANS, 1.047197551f, 1e-6f) &&
                u61close(CameraPreset.DEFAULT_ZOOM_FRACTION, 0.90322577953338623f, 1e-6f) &&
                CameraPreset.DEFAULT_OFFSET_SCALE == 1.0f &&
                CameraPreset.DEFAULT_ACTIVE_NAME == "Rear View")
        // The bridge port equals the core on every built-in (drift guard).
        check("camera: bridge port matches the core on all six built-ins",
            BridgeCameraPresets.BUILT_INS.size == 6 &&
                BridgeCameraPresets.FRONT == CameraPreset.FRONT &&
                BridgeCameraPresets.REAR == CameraPreset.REAR &&
                BridgeCameraPresets.SIDE == CameraPreset.SIDE &&
                BridgeCameraPresets.OVER_SHOULDER_LEFT == CameraPreset.OVER_SHOULDER_LEFT &&
                BridgeCameraPresets.OVER_SHOULDER_CENTRE == CameraPreset.OVER_SHOULDER_CENTRE &&
                BridgeCameraPresets.OVER_SHOULDER_RIGHT == CameraPreset.OVER_SHOULDER_RIGHT &&
                BridgeCameraPresets.DEFAULT_FOV_RADIANS == CameraPreset.DEFAULT_FOV_RADIANS &&
                BridgeCameraPresets.DEFAULT_ZOOM_FRACTION == CameraPreset.DEFAULT_ZOOM_FRACTION &&
                BridgeCameraPresets.DEFAULT_OFFSET_SCALE == CameraPreset.DEFAULT_OFFSET_SCALE &&
                BridgeCameraPresets.DEFAULT_ACTIVE_NAME == CameraPreset.DEFAULT_ACTIVE_NAME)

        // Resolve vectors at the origin, facing +X (identity rotation).
        // Rear: focus (1,0,1) unscaled; offset (-3,0,0.75) x 0.9032257795.
        val rearResolved = CameraPreset.REAR.resolve(Vec3.ZERO, Quat.IDENTITY)
        check("camera: Rear resolves with the focus unscaled and the offset scaled",
            u61vclose(rearResolved.focus, Vec3(1f, 0f, 1f)) &&
                u61vclose(rearResolved.position, Vec3(-1.7096773f, 0f, 1.6774193f)) &&
                rearResolved.mode == CameraMode.ThirdPerson &&
                u61close(rearResolved.fovRadians, 1.047197551f, 1e-6f))
        val frontResolved = CameraPreset.FRONT.resolve(Vec3.ZERO, Quat.IDENTITY)
        check("camera: Front resolves in front of the avatar at focus (0,0,0)",
            u61vclose(frontResolved.focus, Vec3.ZERO) &&
                u61vclose(frontResolved.position, Vec3(1.9870968f, 0f, 0f)))
        val sideResolved = CameraPreset.SIDE.resolve(Vec3.ZERO, Quat.IDENTITY)
        check("camera: Side resolves with the scaled side offset",
            u61vclose(sideResolved.focus, Vec3(1.5f, 0.7f, 1.0f)) &&
                u61vclose(sideResolved.position, Vec3(0.5967742f, 1.3322581f, 1.4516129f)))
        val pattonResolved = CameraPreset.OVER_SHOULDER_LEFT.resolve(Vec3.ZERO, Quat.IDENTITY)
        check("camera: Penny Patton Left resolves with offset scale 1.5 on the camera offset only",
            u61vclose(pattonResolved.focus, Vec3(0.9f, 0.7f, 0.2f)) &&
                u61vclose(pattonResolved.position, Vec3(-1.8096774f, 1.2419355f, -0.0709677f)))
        // The lookAt rotation maps +X onto the focus direction.
        check("camera: resolved rotation looks from the eye at the focus",
            run {
                val dir = (rearResolved.focus - rearResolved.position).normalized()
                val mapped = rearResolved.rotation.rotate(Vec3(1f, 0f, 0f))
                u61vclose(mapped, dir, 1e-3f)
            })
        // The bridge resolve equals the core resolve, including a rotated avatar frame.
        val yaw90 = Quat.aroundZ(PI.toFloat() / 2f)
        check("camera: bridge resolve matches the core resolve, rotated frame included",
            BridgeCameraPresets.resolve(CameraPreset.REAR, Vec3.ZERO, Quat.IDENTITY) == rearResolved &&
                BridgeCameraPresets.resolve(CameraPreset.SIDE, Vec3(10f, 20f, 30f), yaw90) ==
                    CameraPreset.SIDE.resolve(Vec3(10f, 20f, 30f), yaw90))

        // Settings round-trip + corrupt fail-safe (the core format, the shell's file).
        val settingsWithCustom = CameraPresetSettings.DEFAULT
            .withCustom(CameraPreset("My Closeup", CameraOffset(-1.5f, 0.3f, 0.4f), CameraOffset(0.8f, 0.2f, 0.9f)))
            .copy(activeName = "My Closeup")
        val settingsRoundTrip = CameraPresetSettings.parse(settingsWithCustom.serialize())
        check("camera: settings serialize then parse back identically",
            settingsRoundTrip == settingsWithCustom &&
                settingsWithCustom.serialize().startsWith("# linkpoint-camera-presets v1"))
        check("camera: unknown active name fails safe to Rear View",
            CameraPresetSettings.parse("active=No Such Preset\n").activePreset() == CameraPreset.REAR)
        check("camera: corrupt numbers fail safe to the preset defaults",
            run {
                val parsed = CameraPresetSettings.parse(
                    "[preset \"Broken\"]\ncamera_offset=banana\nfocus_offset=1,2\nfov=not-a-number\n",
                )
                val broken = parsed.presetByName("Broken")
                broken != null && broken.cameraOffset == CameraOffset(-3.0f, 0.0f, 0.75f) &&
                    broken.focusOffset == CameraOffset(1.0f, 0.0f, 1.0f) &&
                    u61close(broken.fovRadians, 1.047197551f, 1e-6f)
            })
        check("camera: blank custom block is dropped, comments and unknown keys ignored",
            run {
                val parsed = CameraPresetSettings.parse(
                    "# a comment\nunknown_key=1\n[preset \"\"]\ncamera_offset=1,2,3\n[preset \"Kept\"]\ncamera_offset=-2,0,0.5\n",
                )
                parsed.customs.size == 1 && parsed.customs[0].name == "Kept"
            })

        // Custom preset CRUD at the settings level.
        val afterAdd = CameraPresetSettings.DEFAULT.withCustom(
            CameraPreset("Mine", CameraOffset(-2f, 0f, 0.5f), CameraOffset(1f, 0f, 1f)),
        )
        check("camera: withCustom stores a custom and it becomes the active lookup",
            afterAdd.presetByName("Mine")?.cameraOffset == CameraOffset(-2f, 0f, 0.5f))
        val afterReplace = afterAdd.withCustom(
            CameraPreset("Mine", CameraOffset(-1f, 0f, 0.5f), CameraOffset(1f, 0f, 1f)),
        )
        check("camera: saving the same name replaces the custom instead of duplicating it",
            afterReplace.customs.size == 1 &&
                afterReplace.presetByName("Mine")?.cameraOffset == CameraOffset(-1f, 0f, 0.5f))
        val afterDelete = afterReplace.withoutCustom("Mine")
        check("camera: withoutCustom drops the custom",
            afterDelete.customs.isEmpty() && afterDelete.presetByName("Mine") == null)
        check("camera: reset restores Rear View active with no customs",
            afterAdd.reset() == CameraPresetSettings.DEFAULT &&
                afterAdd.reset().activeName == "Rear View")

        // The per-account file store round-trips through a scratch dir (removed afterwards).
        val u61Scratch = File(System.getProperty("java.io.tmpdir"), "u61-camera-selftest-${System.nanoTime()}")
        u61Scratch.mkdirs()
        try {
            CameraPresetStore.saveSettings(settingsWithCustom, u61Scratch)
            val loaded = CameraPresetStore.loadSettings(u61Scratch)
            check("camera: store round-trips settings through the per-account file",
                loaded == settingsWithCustom)
            CameraPresetStore.settingsFile(u61Scratch).writeText("active=Rear View\ncamera_offset=garbage\n")
            check("camera: store loads a corrupt file as the defaults, not a crash",
                CameraPresetStore.loadSettings(u61Scratch) == CameraPresetSettings.DEFAULT)
            check("camera: store loads a missing file as the defaults",
                CameraPresetStore.loadSettings(File(u61Scratch, "no-such-dir")) == CameraPresetSettings.DEFAULT)
        } finally {
            u61Scratch.deleteRecursively()
        }

        // Session verbs through the real ViewerSession (stub Http — no network is touched).
        val stubHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                throw UnsupportedOperationException("selftest stub — no network")
            override suspend fun post(
                url: String, body: ByteArray, contentType: String,
                headers: Map<String, String>, timeoutMs: Int,
            ): HttpResponse = throw UnsupportedOperationException("selftest stub — no network")
        }
        val cameraScope = CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        val cameraSession = ViewerSession(stubHttp, cameraScope)
        check("camera: session starts on Rear View at the default state",
            cameraSession.cameraPresetSettings.value == CameraPresetSettings.DEFAULT &&
                cameraSession.cameraState.value == CameraPresetSettings.DEFAULT_STATE)
        val applied = cameraSession.applyCameraPreset("Rear View")
        val appliedState = cameraSession.cameraState.value
        check("camera: session apply resolves Rear View at the fallback avatar position (128,128,30)",
            applied && cameraSession.cameraPresetSettings.value.activeName == "Rear View" &&
                u61vclose(appliedState.focus, Vec3(129f, 128f, 31f)) &&
                u61vclose(appliedState.position, Vec3(126.29032f, 128f, 31.67742f)))
        check("camera: session apply of an unknown preset returns false",
            !cameraSession.applyCameraPreset("No Such Preset"))
        val customPreset = CameraPreset("Session Custom", CameraOffset(-1f, 0.5f, 0.3f), CameraOffset(0.9f, 0f, 0.8f))
        check("camera: session save + apply + delete of a custom preset",
            cameraSession.saveCameraPreset(customPreset) &&
                cameraSession.applyCameraPreset("Session Custom") &&
                cameraSession.cameraPresetSettings.value.activeName == "Session Custom" &&
                cameraSession.deleteCameraPreset("Session Custom") &&
                cameraSession.cameraPresetSettings.value.presetByName("Session Custom") == null)
        check("camera: session refuses to delete a built-in preset",
            !cameraSession.deleteCameraPreset("Rear View"))
        cameraSession.resetCameraPresets()
        check("camera: session reset restores Rear View with no customs",
            cameraSession.cameraPresetSettings.value == CameraPresetSettings.DEFAULT)

        // LEAP getCamera read-out over the live session state.
        cameraSession.applyCameraPreset("Side View")
        val leapReply = cameraSession.leapCameraReply()
        check("camera: LEAP getCamera reply carries position, rotation, fov and focus_position",
            (leapReply["position"] as? List<*>)?.size == 3 &&
                (leapReply["rotation"] as? List<*>)?.size == 4 &&
                (leapReply["fov"] as? Double)?.let { u61close(it.toFloat(), 1.047197551f, 1e-6f) } == true &&
                (leapReply["focus_position"] as? List<*>)?.size == 3)
        check("camera: LEAP dispatch answers LLAgent/getCamera and nothing else",
            LeapCameraApi.dispatch("LLAgent", "getCamera", cameraSession.cameraState.value) != null &&
                LeapCameraApi.dispatch("LLAgent", "setCamera", cameraSession.cameraState.value) == null &&
                LeapCameraApi.dispatch("LLLeap", "getCamera", cameraSession.cameraState.value) == null)
        check("camera: LEAP read-out formatter prints the four reply keys",
            run {
                val text = formatLeapCameraReply(leapReply)
                text.contains("position") && text.contains("rotation") &&
                    text.contains("fov") && text.contains("focus_position")
            })
        check("camera: offset parser accepts \"x, y, z\" and rejects the rest",
            parseCameraOffset("-3, 0, 0.75") == CameraOffset(-3.0f, 0.0f, 0.75f) &&
                parseCameraOffset("banana") == null &&
                parseCameraOffset("1, 2") == null)
        check("camera: FoV helper converts 60 degrees to the preset radians",
            u61close(fovDegrees(1.047197551f), 60f, 1e-3f))

        // Mirror cycle 42 — session-scope rule checks live in
        // runSessionScopeChecks() below (same 64 KB reason as the rest).
        runSessionScopeChecks()

        // Mirror cycle 43 — U-74 accessibility pack checks live in
        // runAccessibilityChecks() below (same 64 KB reason).
        runAccessibilityChecks()

        // Appearance (design §7, Android parity) — theme checks live in
        // runThemeChecks() below (same 64 KB reason).
        runThemeChecks()

        // Group notices (design §14 U-14, C2) — merge/render checks live
        // in runGroupNoticesChecks() below (same 64 KB reason).
        runGroupNoticesChecks()

        // Streaming cache (mirror cycle 75, C3) — disk-cache checks live
        // in runStreamingCacheChecks() below (same 64 KB reason).
        runStreamingCacheChecks()

        // Self-update (mirror cycle 76, C4) — release-parse/compare/
        // state checks live in runMirrorCycle76UpdateChecks() below
        // (same 64 KB reason).
        runMirrorCycle76UpdateChecks()

        // Group chat sessions + offer cards (mirror cycle 82, PR #5) —
        // conversation-merge/preview checks live in
        // runGroupChatSessionChecks() and the card-rule checks in
        // runOfferCardsChecks() below (same 64 KB reason).
        runGroupChatSessionChecks()
        runOfferCardsChecks()

        // Map / radar / logo a11y (mirror cycle 81, PR #7) — minimap
        // description, radar bearings + summary, logo lockup vectors
        // live in runMirrorCycle81A11yChecks() below (same 64 KB reason).
        runMirrorCycle81A11yChecks()

        // Post-crash popup (mirror cycle 84, PR #20) — prompt gate,
        // crash-path marker, dismiss/reopen/send, builder + sanitizer
        // vectors. Same 64 KB reason for a separate function.
        runMirrorCycle84CrashPopupChecks()

        // Group-owned payment owner resolution (mirror cycle 86, PR #18) —
        // "Group-owned" / "<Name> (Group)" owner labels, zero-UUID owner
        // drop, group id on the pay target. Same 64 KB reason for a
        // separate function.
        runMirrorCycle86PaymentGroupOwnedChecks()

        // Accessible form controls + live regions (mirror cycle 90,
        // PR #12) — slider formatting, 44px floor, live-region flags,
        // teleport progress + milestones, 144-combo contrast, chat
        // formatting + coalescing. Same 64 KB reason for a separate
        // function.
        runMirrorCycle90A11yChecks()

        // Reflections cubemap bind for prim water (mirror cycle 91,
        // Android 0985e441) — the pure resolver (7 trunk vectors) + the
        // bind-state holder (create-after-bind rule). Same 64 KB reason
        // for a separate function.
        runMirrorCycle91EnvMapBindChecks()

        // Underwater variant for prim water (mirror cycle 92, Android
        // 84017d51) — the "camera inside" parity test (6 trunk vectors)
        // + the U0 opt-out, the modified wall fog density, and the
        // below-the-volume edge case. Same 64 KB reason for a separate
        // function.
        runMirrorCycle92UnderwaterChecks()

        // Reflections cubemap source (mirror cycle 93, Android tree
        // 993924d9) — the DynamicCubemap pure port (12 trunk
        // DynamicCubemapTest vectors, adapted to the bridge's sky function)
        // + the ReflectionsManager lifecycle (fingerprint gate, 1 s
        // throttle, fresh-id rebuilds, retired-texture destroy, teardown,
        // format gate, build failure) + the region-water bind state
        // (C91-4). Same 64 KB reason for a separate function.
        runMirrorCycle93ReflectionsChecks()

        // S/W/O renderer keys for prim water (mirror cycle 94, Android
        // 1e424b26) — the :core WaterPrimWind resolver, ported as
        // PcWaterPrimWind (10 trunk WaterPrimWindTest vectors, 1:1) +
        // the description → params → resolver integration. Same 64 KB
        // reason for a separate function.
        runMirrorCycle94WindChecks()
        runMirrorCycle95ScrollChecks()
        runMirrorCycle96TurbulenceChecks()
        runMirrorCycle97AnalyticChecks()

        // ---- U-61 floater follow-up (mirror cycle 11): preset editor, Esc-cancel, mode row ----
        // The WinUI 3 floater position (child Window + CAMERA header
        // button, D-U61-UI-1) is spec-only in FilamentCameraSpec — the
        // panel behaviour below is its parity reference, proven here
        // through the pure CameraPresetEditor the panel drives.
        val floaterEditor = CameraPresetEditor(CameraPreset.REAR)
        check("camera-floater: editor starts clean on the selected preset's saved values",
            !floaterEditor.isDirty &&
                floaterEditor.editedZoomFraction == CameraPreset.REAR.zoomFraction &&
                floaterEditor.editedFovRadians == CameraPreset.REAR.fovRadians)
        floaterEditor.setZoomFraction(0.5f)
        floaterEditor.setFovRadians(1.2f)
        check("camera-floater: slider edits mark the editor dirty and leave the saved preset untouched",
            floaterEditor.isDirty &&
                floaterEditor.editedPreset().zoomFraction == 0.5f &&
                floaterEditor.editedPreset().fovRadians == 1.2f &&
                floaterEditor.selected.zoomFraction == CameraPreset.DEFAULT_ZOOM_FRACTION &&
                floaterEditor.selected.fovRadians == CameraPreset.DEFAULT_FOV_RADIANS)
        check("camera-floater: slider positions round-trip through the range mapping",
            u61close(CameraPresetEditor.zoomFromSlider(floaterEditor.zoomSliderPosition()), 0.5f, 0.002f) &&
                u61close(CameraPresetEditor.fovRadiansFromSlider(floaterEditor.fovSliderPosition()), 1.2f, 0.002f))
        floaterEditor.cancelEdits()
        check("camera-floater: Esc-cancel restores the saved values and clears dirty, writing nothing",
            !floaterEditor.isDirty &&
                u61close(floaterEditor.editedZoomFraction, CameraPreset.DEFAULT_ZOOM_FRACTION, 1e-6f) &&
                u61close(floaterEditor.editedFovRadians, CameraPreset.DEFAULT_FOV_RADIANS, 1e-6f))
        check("camera-floater: the open slider range holds the pinned defaults",
            CameraSliderRange.ZOOM_MIN < CameraPreset.DEFAULT_ZOOM_FRACTION &&
                CameraPreset.DEFAULT_ZOOM_FRACTION < CameraSliderRange.ZOOM_MAX &&
                CameraSliderRange.FOV_DEGREES_MIN < 60f && 60f < CameraSliderRange.FOV_DEGREES_MAX)
        floaterEditor.setZoomFraction(0.45f)
        floaterEditor.setFovRadians(0.9f)
        val floaterEdited = floaterEditor.editedPreset().copy(name = "My Edited")
        val floaterSettings = CameraPresetSettings.DEFAULT.withCustom(floaterEdited)
        check("camera-floater: slider-edited values round-trip through the per-account file format",
            CameraPresetSettings.parse(floaterSettings.serialize()) == floaterSettings &&
                floaterSettings.serialize().contains("zoom_fraction=0.45") &&
                floaterSettings.serialize().contains("fov=0.9"))
        floaterEditor.select(CameraPreset.SIDE)
        check("camera-floater: selecting another preset discards unsaved edits",
            !floaterEditor.isDirty &&
                floaterEditor.editedZoomFraction == CameraPreset.SIDE.zoomFraction &&
                floaterEditor.editedFovRadians == CameraPreset.SIDE.fovRadians)
        check("camera-floater: display names tag a replaced built-in MODIFIED and the active preset",
            cameraPresetDisplayName("Rear View", true, true) == "Rear View — MODIFIED — active" &&
                cameraPresetDisplayName("Side View", false, false) == "Side View" &&
                cameraPresetNameFromDisplay("Rear View — MODIFIED — active") == "Rear View")
        check("camera-floater: pose readout formats position, focus, FoV and mode exactly",
            formatCameraReadout(
                CameraState(
                    position = Vec3(1f, 2f, 3f), rotation = Quat.IDENTITY,
                    focus = Vec3(4f, 5f, 6f), fovRadians = 1.047197551f,
                    mode = CameraMode.ThirdPerson,
                ),
            ) == "position (1.00, 2.00, 3.00) · focus (4.00, 5.00, 6.00) · FoV 60.0° (1.0472 rad) · ThirdPerson")
        check("camera-floater: mode row names the mode, with the active preset in ThirdPerson",
            formatModeRow(CameraMode.ThirdPerson, "Rear View") == "MODE: THIRD PERSON — Rear View" &&
                formatModeRow(CameraMode.Mouselook, "Rear View") == "MODE: MOUSELOOK" &&
                formatModeRow(CameraMode.Flycam, "Rear View") == "MODE: FLYCAM" &&
                formatModeRow(CameraMode.Orbit, "Rear View") == "MODE: ORBIT")
        check("camera-floater: corrupt zoom/fov lines in a custom fail safe to the preset defaults",
            run {
                val parsed = CameraPresetSettings.parse(
                    "[preset \"Broken Zoom\"]\ncamera_offset=-2,0,0.5\nzoom_fraction=banana\nfov=not-a-number\n",
                )
                val broken = parsed.presetByName("Broken Zoom")
                broken != null &&
                    u61close(broken.zoomFraction, CameraPreset.DEFAULT_ZOOM_FRACTION, 1e-6f) &&
                    u61close(broken.fovRadians, CameraPreset.DEFAULT_FOV_RADIANS, 1e-6f)
            })
        // Session verbs: delete of the ACTIVE custom falls back to Rear View; reset drops a slider-edited custom.
        check("camera-floater: session save + apply + delete of an active custom falls back to Rear View",
            cameraSession.saveCameraPreset(floaterEdited) &&
                cameraSession.applyCameraPreset("My Edited") &&
                cameraSession.cameraPresetSettings.value.activeName == "My Edited" &&
                cameraSession.deleteCameraPreset("My Edited") &&
                cameraSession.cameraPresetSettings.value.activeName == "Rear View" &&
                cameraSession.cameraPresetSettings.value.presetByName("My Edited") == null)
        cameraSession.saveCameraPreset(floaterEdited)
        cameraSession.resetCameraPresets()
        check("camera-floater: session reset drops the slider-edited custom and restores Rear View",
            cameraSession.cameraPresetSettings.value == CameraPresetSettings.DEFAULT)
        // LEAP read-out for the slider-edited preset's resolved state shows the edited FoV.
        val floaterEditedState = floaterEdited.resolve(Vec3.ZERO, Quat.IDENTITY)
        val floaterLeap = LeapCameraApi.getCameraReply(floaterEditedState)
        check("camera-floater: LEAP reply display shows the edited FoV, read-only",
            run {
                val text = formatLeapCameraReply(floaterLeap)
                text.contains("0.9000 rad") && text.contains("51.6°") &&
                    text.contains("focus_position")
            })
        // Store round-trip for the slider-edited settings, then a corrupt file fails safe.
        val floaterScratch = File(System.getProperty("java.io.tmpdir"), "u61-floater-selftest-${System.nanoTime()}")
        floaterScratch.mkdirs()
        try {
            CameraPresetStore.saveSettings(floaterSettings, floaterScratch)
            check("camera-floater: store round-trips slider-edited settings through the file",
                CameraPresetStore.loadSettings(floaterScratch) == floaterSettings)
            CameraPresetStore.settingsFile(floaterScratch).writeText(
                "# linkpoint-camera-presets v1\nactive=Rear View\n[preset \"Junk\"]\nzoom_fraction=banana\nfov=nope\n",
            )
            val loadedCorrupt = CameraPresetStore.loadSettings(floaterScratch)
            check("camera-floater: store loads a corrupt slider-edited file with default values, not a crash",
                loadedCorrupt.activeName == "Rear View" &&
                    loadedCorrupt.presetByName("Junk")?.let {
                        u61close(it.zoomFraction, CameraPreset.DEFAULT_ZOOM_FRACTION, 1e-6f) &&
                            u61close(it.fovRadians, CameraPreset.DEFAULT_FOV_RADIANS, 1e-6f)
                    } == true)
        } finally {
            floaterScratch.deleteRecursively()
        }
        cameraScope.cancel()

        // The 3D view drive: OrbitCamera.lookFrom inverts eye() (U-61 live-camera drive).
        val driveCam = OrbitCamera()
        driveCam.lookFrom(rearResolved.position, rearResolved.focus)
        check("camera: lookFrom points the orbit camera at the resolved eye + focus",
            u61vclose(driveCam.eye(), rearResolved.position, 1e-3f) &&
                u61vclose(driveCam.target, rearResolved.focus, 1e-3f))
        val levelCam = OrbitCamera()
        levelCam.lookFrom(frontResolved.position, frontResolved.focus)
        check("camera: lookFrom clamps a level preset to the 0.02 pitch floor",
            levelCam.pitch == 0.02f && u61close(levelCam.distance, 1.9870968f, 1e-3f))
        val stillCam = OrbitCamera()
        stillCam.lookFrom(Vec3(5f, 5f, 5f), Vec3(5f, 5f, 5f))
        check("camera: lookFrom with a zero-length vector leaves the camera alone",
            stillCam.distance == 35f && stillCam.target == Vec3(128f, 128f, 25f))
        check("camera: Filament spec constants match the bridge port",
            FilamentCameraSpec.DEFAULT_FOV_RADIANS == BridgeCameraPresets.DEFAULT_FOV_RADIANS &&
                FilamentCameraSpec.DEFAULT_ACTIVE_NAME == BridgeCameraPresets.DEFAULT_ACTIVE_NAME)

        // ---- U-62: parcel/group voice moderation + AI noise suppression (bridge-app piece; no network) ----
        // T1 enablement matrix (voice-moderation-menu-spec.md §10): the
        // core predicate over fixture contexts. Godlike is false in all
        // cases (O62.1 — the login carries no god level).
        val u62self = Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        val u62owner = Uuid.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        val u62group = Uuid.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc")
        fun u62ctx(
            webRtc: Boolean = true,
            spatial: Boolean = true,
            connected: Boolean = true,
            parcel: VoiceModeration.ParcelView? = VoiceModeration.ParcelView(
                localId = 1, ownerId = u62owner, groupId = null, isGroupOwned = false,
                voiceRestricted = false, allowsVoice = true,
            ),
            estateManager: Boolean = true,
            regionOwner: Uuid? = null,
            groupPower: Boolean = false,
        ) = VoiceModeration.Context(
            regionWebRtcEnabled = webRtc,
            isSpatialChannel = spatial,
            voiceConnected = connected,
            parcel = parcel,
            isGodlike = false,
            isEstateManager = estateManager,
            regionOwnerId = regionOwner,
            localAgentId = u62self,
            hasGroupPower = { _, _ -> groupPower },
        )
        val u62restrictedSelf = VoiceModeration.ParcelView(
            localId = 2, ownerId = u62self, groupId = null, isGroupOwned = false,
            voiceRestricted = true, allowsVoice = true,
        )
        val u62restrictedGroup = VoiceModeration.ParcelView(
            localId = 3, ownerId = u62group, groupId = u62group, isGroupOwned = true,
            voiceRestricted = true, allowsVoice = true,
        )
        val u62noVoiceParcel = VoiceModeration.ParcelView(
            localId = 4, ownerId = u62owner, groupId = null, isGroupOwned = false,
            voiceRestricted = false, allowsVoice = false,
        )
        check("u62 T1a: estate manager sees the moderation menu",
            VoiceModeration.isNearbyChatModerator(u62ctx()))
        check("u62 T1b: region owner sees the moderation menu",
            VoiceModeration.isNearbyChatModerator(u62ctx(estateManager = false, regionOwner = u62self)))
        check("u62 T1c: parcel owner on a restricted parcel sees the moderation menu",
            VoiceModeration.isNearbyChatModerator(u62ctx(estateManager = false, parcel = u62restrictedSelf)))
        check("u62 T1d: group moderator of the parcel-owning group sees the moderation menu",
            VoiceModeration.isNearbyChatModerator(u62ctx(estateManager = false, parcel = u62restrictedGroup, groupPower = true)))
        check("u62 T1e: ordinary resident does not see the moderation menu",
            !VoiceModeration.isNearbyChatModerator(u62ctx(estateManager = false)))
        check("u62 T1f: voice not connected hides the moderation menu",
            !VoiceModeration.isNearbyChatModerator(u62ctx(connected = false)))
        check("u62 T1g: group call hides the moderation menu",
            !VoiceModeration.isNearbyChatModerator(u62ctx(spatial = false)))
        check("u62 T1h: parcel disallowing voice hides the moderation menu",
            !VoiceModeration.isNearbyChatModerator(u62ctx(parcel = u62noVoiceParcel)))
        check("u62 T1i: no parcel yet + estate manager shows the menu (viewer fall-through)",
            VoiceModeration.isNearbyChatModerator(u62ctx(parcel = null)))
        check("u62 T1j: no parcel yet + parcel owner hides the menu (ownership unknowable yet)",
            !VoiceModeration.isNearbyChatModerator(u62ctx(parcel = null, estateManager = false)))
        check("u62 T1: non-WebRTC region hides the moderation menu",
            !VoiceModeration.isNearbyChatModerator(u62ctx(webRtc = false)))
        check("u62 T1: group member without the moderator power sees no menu on a group parcel",
            !VoiceModeration.isNearbyChatModerator(u62ctx(estateManager = false, parcel = u62restrictedGroup)))

        // Voice-processing settings: viewer defaults (echo on, AGC on,
        // noise suppression VeryHigh 4), v1 file round-trip, and the
        // tolerant parse — a bad file fails safe to the defaults and
        // can never silently disable processing.
        check("u62 settings: defaults are echo on, AGC on, noise suppression VeryHigh (4)",
            VoiceProcessingSettings.DEFAULT ==
                VoiceProcessingSettings(true, true, VoiceProcessingSettings.NS_VERY_HIGH))
        check("u62 settings: file header is the v1 marker",
            VoiceProcessingSettings.DEFAULT.serialize().startsWith("# linkpoint-voice-processing-settings v1"))
        check("u62 settings: defaults round-trip through the v1 file",
            VoiceProcessingSettings.parse(VoiceProcessingSettings.DEFAULT.serialize()) ==
                VoiceProcessingSettings.DEFAULT)
        val u62custom = VoiceProcessingSettings(false, false, 2)
        check("u62 settings: custom values round-trip through the v1 file",
            VoiceProcessingSettings.parse(u62custom.serialize()) == u62custom)
        check("u62 settings: corrupt file fails safe (bad bool keeps the default, level 9 clamps to 4)",
            VoiceProcessingSettings.parse("echo_cancellation=maybe\nnoise_suppression_level=9\n") ==
                VoiceProcessingSettings.DEFAULT)
        check("u62 settings: explicit off values parse (echo off, AGC 0, level 2)",
            VoiceProcessingSettings.parse(
                "echo_cancellation=false\nautomatic_gain_control=0\nnoise_suppression_level=2\n",
            ) == VoiceProcessingSettings(false, false, 2))
        check("u62 settings: unknown keys and comments are ignored",
            VoiceProcessingSettings.parse("# note\nunknown_key=1\nnoise_suppression_level=1\n") ==
                VoiceProcessingSettings(true, true, 1))
        check("u62 settings: UI builder clamps the noise level into 0..4",
            voiceProcessingFromUi(true, true, 9).noiseSuppressionLevel == 4 &&
                voiceProcessingFromUi(true, true, -1).noiseSuppressionLevel == 0)
        check("u62 settings: noise labels are the viewer scale None..VeryHigh",
            noiseSuppressionLabel(0) == "None (0)" && noiseSuppressionLabel(2) == "Moderate (2)" &&
                noiseSuppressionLabel(4) == "VeryHigh (4)" && noiseSuppressionLabel(9) == "VeryHigh (4)")
        val u62storeDir = java.nio.file.Files.createTempDirectory("linkpoint-voice-processing-selftest").toFile()
        val u62emptyDir = java.nio.file.Files.createTempDirectory("linkpoint-voice-processing-empty").toFile()
        try {
            VoiceProcessingStore.saveSettings(u62custom, u62storeDir)
            check("u62 settings: store round-trips settings through a file",
                VoiceProcessingStore.loadSettings(u62storeDir) == u62custom)
            check("u62 settings: missing file reads as the viewer defaults",
                VoiceProcessingStore.loadSettings(u62emptyDir) == VoiceProcessingSettings.DEFAULT)
        } finally {
            u62storeDir.deleteRecursively()
            u62emptyDir.deleteRecursively()
        }

        // T8 trust-rank header (spec §7): a display badge, never
        // moderation power. Age null (no profile fetched) never
        // promotes above Visitor on its own.
        check("u62 T8a: friend, old account, shared group is Trusted User",
            TrustRank.forAvatar(400, true, 1, false) == TrustRank.TRUSTED_USER)
        check("u62 T8b: stranger, 3 days old is Visitor",
            TrustRank.forAvatar(3, false, 0, false) == TrustRank.VISITOR)
        check("u62 T8c: locally muted avatar is Nuisance",
            TrustRank.forAvatar(400, true, 1, true) == TrustRank.NUISANCE)
        check("u62 T8d: no profile fetched (age null) is Visitor, never guessed",
            TrustRank.forAvatar(null, false, 0, false) == TrustRank.VISITOR)
        check("u62 T8: a friend is at least a User whatever their age",
            TrustRank.forAvatar(3, true, 0, false) == TrustRank.USER)
        check("u62 T8: suggestLocalMute fires for Nuisance and for a brand-new stranger in a crowd only",
            TrustRank.suggestLocalMute(TrustRank.NUISANCE, 1) &&
                TrustRank.suggestLocalMute(TrustRank.VISITOR, 10) &&
                !TrustRank.suggestLocalMute(TrustRank.VISITOR, 9) &&
                !TrustRank.suggestLocalMute(TrustRank.USER, 50))

        // T9 menu separation (spec §3.1/§3.2): exactly the header + the
        // four moderator verbs for a moderator, nothing at all for a
        // non-moderator — no personal-mute item, no gain item, no
        // settings item.
        val u62menu = buildModerationMenuItems("Nyx Vaher", TrustRank.TRUSTED_USER, true)
        check("u62 T9: moderator menu is exactly header + four verbs",
            u62menu.map { it.kind } == listOf(
                ModerationMenuKind.HEADER, ModerationMenuKind.MUTE_ONE, ModerationMenuKind.UNMUTE_ONE,
                ModerationMenuKind.MUTE_ALL, ModerationMenuKind.UNMUTE_ALL,
            ))
        check("u62 T9: menu header names the avatar and its trust rank",
            u62menu.first().label == "Nyx Vaher — Trusted User")
        check("u62 T9: menu item labels are the pinned strings",
            u62menu.drop(1).map { it.label } == listOf(
                "Mute voice", "Unmute voice", "Mute all voices", "Unmute all voices",
            ))
        check("u62 T9: menu carries no personal-mute item",
            u62menu.none { it.label.contains("for me", ignoreCase = true) })
        check("u62 T9: non-moderator gets no menu at all (hidden, never disabled)",
            buildModerationMenuItems("Nyx Vaher", TrustRank.USER, false).isEmpty())

        // §5.3 status lines: every action reports, never silently. A
        // false verb with no granted cap is the honest OpenSim case;
        // with the cap granted it is a failed POST.
        check("u62 status: mute success line names the avatar",
            moderationStatusLine(ModerationMenuKind.MUTE_ONE, "Nyx Vaher", true, true) == "Muted Nyx Vaher's voice.")
        check("u62 status: unmute success line names the avatar",
            moderationStatusLine(ModerationMenuKind.UNMUTE_ONE, "Nyx Vaher", true, true) == "Unmuted Nyx Vaher's voice.")
        check("u62 status: mute-all success line is parcel-wide",
            moderationStatusLine(ModerationMenuKind.MUTE_ALL, "Nyx Vaher", true, true) == "Muted all voices on this parcel.")
        check("u62 status: unmute-all success line is parcel-wide",
            moderationStatusLine(ModerationMenuKind.UNMUTE_ALL, "Nyx Vaher", true, true) == "Unmuted all voices on this parcel.")
        check("u62 status: failed verb with no cap says moderation is not available here",
            moderationStatusLine(ModerationMenuKind.MUTE_ONE, "Nyx Vaher", false, false) ==
                "Voice moderation is not available in this region.")
        check("u62 status: failed verb with the cap granted says the request failed",
            moderationStatusLine(ModerationMenuKind.MUTE_ONE, "Nyx Vaher", false, true) ==
                "Voice moderation request failed.")

        // §6 self-mute: the mute line notes the mic cut; the unmute
        // line promises the mic stays muted until the user unmutes it.
        check("u62 self-mute: mute line notes the microphone cut and push-to-talk",
            selfModeratorMutedLine(true).contains("microphone is muted") &&
                selfModeratorMutedLine(true).contains("push-to-talk"))
        check("u62 self-mute: unmute line never promises a mic re-enable",
            selfModeratorMutedLine(false).contains("stays muted"))

        // ---- Milestone 2: chat / social helpers (pure, no network) ----
        val alice = Uuid.fromString("11111111-1111-1111-1111-111111111111")
        val bob = Uuid.fromString("22222222-2222-2222-2222-222222222222")
        fun entry(
            id: Long, kind: ChatKind, from: Uuid?, name: String, text: String,
            outgoing: Boolean = false, at: Long = 0L,
        ) = ChatEntry(id, kind, from, name, text, 1, null, outgoing, at)

        // IM partner + grouping: incoming carries the sender, outgoing the recipient.
        val imIn1 = entry(1, ChatKind.IM, alice, "Alice A", "hi", at = 1_000)
        val imOut = entry(2, ChatKind.IM, alice, "Me Myself", "hello back", outgoing = true, at = 3_000)
        val imIn2 = entry(3, ChatKind.IM, alice, "Alice A", "how are you", at = 2_000)
        val imBob = entry(4, ChatKind.IM, bob, "Bob B", "yo", at = 5_000)
        val localLine = entry(5, ChatKind.LOCAL, alice, "Alice A", "local hello", at = 4_000)
        val systemLine = entry(6, ChatKind.SYSTEM, null, "", "Alice A accepted your friendship offer", at = 6_000)
        check("IM partner is the sender for incoming", imPartnerId(imIn1) == alice)
        check("IM partner is the recipient for outgoing", imPartnerId(imOut) == alice)
        check("local chat has no IM partner", imPartnerId(localLine) == null)
        val grouped = groupImConversations(listOf(imIn1, imOut, imIn2, imBob, localLine, systemLine))
        check("IM grouping keeps one conversation per partner", grouped.keys == setOf(alice, bob))
        check("IM grouping sorts a conversation by time",
            grouped[alice]?.map { it.id } == listOf(1L, 3L, 2L))
        check("IM grouping excludes local and system lines",
            grouped.values.flatten().none { it.kind != ChatKind.IM })

        // Conversation summaries + display names.
        val friends = listOf(Friend(bob, "Bob B", true, 0, 0))
        val summaries = conversationSummaries(listOf(imIn1, imOut, imIn2, imBob), friends, emptyList())
        check("summaries are most-recent first", summaries.map { it.partnerId } == listOf(bob, alice))
        check("summary counts messages", summaries.first { it.partnerId == alice }.messageCount == 3)
        check("summary names a friend from the friends list",
            summaries.first { it.partnerId == bob }.title == "Bob B")
        check("summary names a stranger from their incoming IM",
            summaries.first { it.partnerId == alice }.title == "Alice A")
        check("display name falls back to the UUID when only outgoing exists",
            conversationDisplayName(bob, listOf(entry(7, ChatKind.IM, bob, "Me Myself", "hi", outgoing = true)), emptyList(), emptyList()) == bob.toString())
        check("display name prefers a nearby name over the UUID",
            conversationDisplayName(bob, emptyList(), emptyList(), listOf(NearbyAvatar(bob, "Bob Nearby", 1, 2, 3, 4.0))) == "Bob Nearby")

        // Line formatting.
        check("chat time formats as HH:mm:ss", Regex("\\d{2}:\\d{2}:\\d{2}").matches(formatChatTime(0L)))
        check("local line carries time, name and text",
            formatLocalChatLine(localLine).let { it.contains("Alice A: local hello") && it.startsWith("[") })
        check("system line is marked as system",
            formatLocalChatLine(systemLine).contains("* Alice A accepted your friendship offer"))
        check("object IM line is marked as object",
            formatLocalChatLine(entry(8, ChatKind.OBJECT_IM, alice, "Doorbell", "ding dong")).contains("Doorbell (object): ding dong"))
        check("IM line attributes outgoing to us",
            formatImLine(imOut, "Me Myself").contains("Me Myself: hello back"))
        check("IM line attributes incoming to the sender",
            formatImLine(imIn1, "Me Myself").contains("Alice A: hi"))

        // Presence, friends, nearby, offers, Uuid parsing.
        check("presence labels", presenceLabel(true) == "Online" && presenceLabel(false) == "Offline" && presenceLabel(null) == "Presence unknown")
        check("friend line shows name and presence",
            friendLine(Friend(alice, "Alice A", true, 0, 0)).let { it.contains("Alice A") && it.contains("Online") })
        check("friend line falls back to UUID without a name",
            friendLine(Friend(alice, null, null, 0, 0)).contains(alice.toString()))
        check("nearby line shows whole-metre distance",
            nearbyLine(NearbyAvatar(alice, "Alice A", 10, 20, 30, 42.7)).contains("42 m away"))
        check("nearby line handles unknown distance",
            nearbyLine(NearbyAvatar(alice, "Alice A", 10, 20, 30, null)).contains("distance unknown"))
        check("offer titles name the kind and sender",
            offerTitle(PendingOffer.Friend(bob, alice, "Alice A", "be friends")) == "Friend request from Alice A" &&
                offerTitle(PendingOffer.Lure(bob, alice, "Alice A", "join me")) == "Teleport offer from Alice A")
        check("parseUuid accepts a canonical UUID", parseUuid(" 11111111-1111-1111-1111-111111111111 ") == alice)
        check("parseUuid rejects junk", parseUuid("not-a-uuid") == null && parseUuid("") == null)

        // ---- Milestone 3: 3D view maths (pure, no GL, no network) ----
        fun close(a: Float, b: Float, eps: Float = 1e-4f) = abs(a - b) <= eps
        fun vclose(a: Vec3, b: Vec3, eps: Float = 1e-4f) = close(a.x, b.x, eps) && close(a.y, b.y, eps) && close(a.z, b.z, eps)

        check("matrix identity leaves a point unchanged",
            vclose(Mat4.identity().transform(Vec3(3f, -2f, 7f)), Vec3(3f, -2f, 7f)))
        check("model matrix translates",
            vclose(Mat4.model(Vec3(10f, 20f, 30f), Quat.IDENTITY, Vec3(1f, 1f, 1f)).transform(Vec3(1f, 2f, 3f)), Vec3(11f, 22f, 33f)))
        check("model matrix scales",
            vclose(Mat4.model(Vec3.ZERO, Quat.IDENTITY, Vec3(2f, 3f, 4f)).transform(Vec3(1f, 1f, 1f)), Vec3(2f, 3f, 4f)))
        val quarter = Quat.aroundZ((PI / 2).toFloat())
        check("model matrix rotates +x to +y about z",
            vclose(Mat4.model(Vec3.ZERO, quarter, Vec3(1f, 1f, 1f)).transform(Vec3(1f, 0f, 0f)), Vec3(0f, 1f, 0f), 1e-3f))
        val packed = Quat.fromPacked(0.2f, 0.3f, 0.1f)
        check("matrix rotation matches the core quaternion rotation",
            vclose(Mat4.rotation(packed).transform(Vec3(0.4f, -0.7f, 1.2f)), packed.rotate(Vec3(0.4f, -0.7f, 1.2f)), 1e-4f))

        // Normal matrix: under scale (2,1,1) a transformed normal stays perpendicular to its tangent.
        run {
            val nm = Mat4.normalMatrix(Mat4.model(Vec3.ZERO, Quat.IDENTITY, Vec3(2f, 1f, 1f)))
            fun applyM3(x: Float, y: Float, z: Float): Vec3 = Vec3(
                nm[0] * x + nm[3] * y + nm[6] * z,
                nm[1] * x + nm[4] * y + nm[7] * z,
                nm[2] * x + nm[5] * y + nm[8] * z,
            )
            val s = sqrt(0.5f)
            val n2 = applyM3(s, s, 0f)
            val t2 = Mat4.model(Vec3.ZERO, Quat.IDENTITY, Vec3(2f, 1f, 1f)).transformDir(Vec3(s, -s, 0f))
            check("normal matrix keeps normals perpendicular under non-uniform scale",
                abs(n2.dot(t2)) < 1e-4f && n2.x < n2.y)
        }

        // Perspective: near plane maps to NDC z = -1, far to +1 (after the divide the GPU does).
        run {
            val p = Mat4.perspective(1.0f, 1.5f, 0.5f, 500f)
            fun ndcZ(viewZ: Float): Float {
                val clipZ = p.m[10] * viewZ + p.m[14]
                val w = -viewZ
                return clipZ / w
            }
            check("perspective maps near to -1 and far to +1",
                close(ndcZ(-0.5f), -1f, 1e-3f) && close(ndcZ(-500f), 1f, 1e-3f) && p.m[11] == -1f)
        }

        // Camera: yaw 0 looks north; the target lands at (0, 0, -distance) in view space.
        run {
            val cam = OrbitCamera()
            cam.target = Vec3(128f, 128f, 25f); cam.yaw = 0f; cam.pitch = 0f; cam.distance = 10f
            check("camera eye sits south of the target at yaw 0", vclose(cam.eye(), Vec3(128f, 118f, 25f)))
            check("camera forward is north at yaw 0", vclose(cam.forward2d(), Vec3(0f, 1f, 0f)))
            check("camera right is east at yaw 0", vclose(cam.right2d(), Vec3(1f, 0f, 0f)))
            check("view matrix puts the target straight ahead",
                vclose(cam.viewMatrix().transform(cam.target), Vec3(0f, 0f, -10f), 1e-3f))
            cam.yaw = (PI / 2).toFloat()
            check("camera forward is west at yaw 90 degrees", vclose(cam.forward2d(), Vec3(-1f, 0f, 0f), 1e-5f))
            cam.orbit(0f, 99f)
            check("camera pitch clamps", cam.pitch <= 1.52f)
            cam.zoomBy(1e9f)
            check("camera distance clamps", cam.distance <= 500f)
        }

        // Terrain mesh from a synthetic heightfield.
        run {
            val flat = FloatArray(256 * 256) { 5f }
            val mesh = TerrainMeshBuilder.build(flat, 256, 2, null)
            check("terrain grid covers the whole region", mesh.vertexCount == 129 * 129 && mesh.indices.size == 128 * 128 * 6)
            val mid = (64 * 129 + 64) * 3
            check("flat terrain normals point straight up",
                close(mesh.normals[mid], 0f) && close(mesh.normals[mid + 1], 0f) && close(mesh.normals[mid + 2], 1f))
            check("flat terrain heights are the field heights", close(mesh.positions[mid + 2], 5f))
            val ramp = FloatArray(256 * 256) { (it % 256) * 0.5f }
            val slope = TerrainMeshBuilder.build(ramp, 256, 2, null)
            check("ramped terrain normals lean against the slope",
                close(slope.normals[mid], -0.4472f, 1e-3f) && close(slope.normals[mid + 1], 0f) && slope.normals[mid + 2] > 0f)
            val comp = FloatArray(256 * 256) { 2f }
            val withComp = TerrainMeshBuilder.build(flat, 256, 4, comp)
            check("terrain composition values ride along per-vertex", withComp.comps.all { it == 2f })
        }

        // Prim geometry through the core: the default prim is a half-metre unit box in unit space.
        run {
            val bounds = PrimVolume.build(PrimParams(), 8).bounds()
            check("core prim volume builds a unit box",
                bounds != null && close(bounds[0], -0.5f) && close(bounds[3], 0.5f) && close(bounds[5], 0.5f))
        }

        // ---- Milestone 4: sound + voice (fake line / stub cap, no network, no audio hardware) ----
        run {
            // PCM maths.
            val g1 = shortArrayOf(10000, -10000, 20000, -20000)
            PcmMath.applyStereoGain(g1, 0.5f, 0.25f)
            check("stereo gain applies per ear", g1.contentEquals(shortArrayOf(5000, -2500, 10000, -5000)))
            val g2 = shortArrayOf(30000, -30000)
            PcmMath.applyStereoGain(g2, 2f, 2f)
            check("stereo gain clips at full scale", g2.contentEquals(shortArrayOf(32767, -32768)))
            val g3 = shortArrayOf(12345, -12345)
            PcmMath.applyStereoGain(g3, 0f, 0f)
            check("zero gain silences", g3.all { it.toInt() == 0 })
            check("rms of a half-scale signal", abs(PcmMath.rms(ShortArray(64) { 16384 }) - 0.5f) < 0.001f)

            // The core's sound fetcher, fed by a stub cap that serves the fake Ogg header.
            val ogg = fakeOggBytes()
            val stubHttp = object : app.linkpoint.core.net.Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int) =
                    app.linkpoint.core.net.HttpResponse(200, ogg)
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int) =
                    throw UnsupportedOperationException("post not used")
            }
            val testScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
            val fetcher = SoundFetcher(stubHttp, testScope, { "http://cap.example/" })
            val soundId = Uuid.random()
            fetcher.request(soundId)
            check("sound fetcher readies a sound through the stub cap", waitUntil(3000) { fetcher.isReady(soundId) })

            // The app backend over a fake line (throttled like a real line) and a fixed-clip decoder.
            class FakeLine : PcmLine {
                private val out = java.io.ByteArrayOutputStream()
                @Volatile var closed = false
                override fun write(bytes: ByteArray, off: Int, len: Int): Int {
                    Thread.sleep(5)
                    synchronized(out) { out.write(bytes, off, len) }
                    return len
                }
                override fun drain() {}
                override fun stop() {}
                override fun close() { closed = true }
                fun size(): Int = synchronized(out) { out.size() }
                fun firstFrame(): Pair<Int, Int> {
                    val b = synchronized(out) { out.toByteArray() }
                    return ((b[0].toInt() and 0xFF) or (b[1].toInt() shl 8)) to ((b[2].toInt() and 0xFF) or (b[3].toInt() shl 8))
                }
            }
            val fakeLines = java.util.concurrent.CopyOnWriteArrayList<FakeLine>()
            val backend = JavaSoundBackend(
                fetcher,
                decoder = VorbisDecoder { DecodedPcm(8000, ShortArray(800) { 1000 }) },
                lineFactory = LineFactory { _, _ -> FakeLine().also { fakeLines += it } },
            )
            val finished = java.util.concurrent.CountDownLatch(1)
            backend.onFinished = { finished.countDown() }
            backend.play(1, soundId, false, 0.5f, 0.5f)
            val oneShotDone = waitUntil(3000) { fakeLines.isNotEmpty() && fakeLines[0].size() > 0 } &&
                finished.await(3, java.util.concurrent.TimeUnit.SECONDS)
            check("backend plays a one-shot to the line and reports it finished", oneShotDone)
            check(
                "backend applied the channel gains to the samples",
                fakeLines.isNotEmpty() && fakeLines[0].firstFrame() == (500 to 500),
                if (fakeLines.isEmpty()) "no line" else "${fakeLines[0].firstFrame()}",
            )

            // REGRESSION (6.0.4): the REAL JorbisDecoder on a REAL Ogg
            // Vorbis file. Before 6.0.4 every check above used a fake
            // decoder, so the feed() bug — oy.buffer() returns an int
            // offset into oy.data, not a byte array, and the old code
            // passed that Int to System.arraycopy — shipped and killed
            // ALL in-world sound on Joe's PC (2026-12-01 log: every
            // channel ArrayStoreException). Fixture: a 0.1 s 440 Hz
            // mono sine at 22050 Hz, libvorbis quality 0, base64.
            val realOgg = java.util.Base64.getDecoder().decode(REAL_OGG_TONE_B64)
            val realPcm = try {
                JorbisDecoder().decode(realOgg)
            } catch (t: Throwable) {
                null
            }
            check(
                "real JorbisDecoder decodes a real Ogg Vorbis file (6.0.4 regression)",
                realPcm != null && realPcm.sampleRate == 22050 && realPcm.frames > 1000,
                if (realPcm == null) "decode threw" else "rate=${realPcm.sampleRate} frames=${realPcm.frames}",
            )
            check(
                "real decode is not silent",
                realPcm != null && realPcm.samples.maxOf { kotlin.math.abs(it.toInt()) } > 1000,
            )
            backend.play(2, soundId, true, 1f, 1f)
            val loopAlive = waitUntil(3000) { backend.activeCount == 1 } && run { Thread.sleep(250); backend.activeCount == 1 }
            check("looped channel keeps playing", loopAlive)
            backend.stop(2)
            check("stop ends the looped channel", waitUntil(2000) { backend.activeCount == 0 && fakeLines.last().closed })

            // The core's own mixer end to end: a trigger at the listener's position plays centred at its gain.
            class RecBackend : app.linkpoint.core.audio.SoundBackend {
                val plays = java.util.concurrent.CopyOnWriteArrayList<Triple<Int, Float, Float>>()
                override fun play(channel: Int, soundId: Uuid, loop: Boolean, left: Float, right: Float) {
                    plays += Triple(channel, left, right)
                }
                override fun setVolume(channel: Int, left: Float, right: Float) {}
                override fun stop(channel: Int) {}
            }
            val rec = RecBackend()
            val soundScene = SoundScene(rec, fetcher)
            soundScene.onEvent(SoundEvent.Trigger(soundId, Uuid.random(), Uuid.random(), Vec3(10f, 10f, 20f), 0.8f))
            val played = waitUntil(3000) {
                soundScene.tick(Listener(Vec3(10f, 10f, 20f)), SceneStore())
                rec.plays.isNotEmpty()
            }
            check("core sound scene plays a trigger through the backend", played)
            check(
                "trigger at the listener plays centred at its gain",
                rec.plays.isNotEmpty() && abs(rec.plays[0].second - 0.8f) < 0.01f && abs(rec.plays[0].third - 0.8f) < 0.01f,
                if (rec.plays.isEmpty()) "no plays" else "${rec.plays[0].second}/${rec.plays[0].third}",
            )

            // Voice readiness: the core's caps, honestly read. (Mirror
            // cycle 69: the core HAS signaling now — a granted
            // provisioning cap means SIGNALING_READY, not the old
            // SIGNALING_NOT_IN_CORE that said the core could not open a
            // channel. Joinability is decided by the gate + engine.)
            check("voice: no caps means no voice service", evaluateVoice(emptyMap()).stage == VoiceStage.NO_VOICE_CAPS)
            val provOnly = evaluateVoice(mapOf("ProvisionVoiceAccountRequest" to "http://cap.example/voice"))
            check(
                "voice: provisioning cap alone means signaling is ready",
                provOnly.stage == VoiceStage.SIGNALING_READY && provOnly.provisioningCap && !provOnly.parcelCap,
            )
            val parcelOnly = evaluateVoice(mapOf("ParcelVoiceInfoRequest" to "http://cap.example/parcel"))
            check(
                "voice: parcel cap alone means signaling is ready",
                parcelOnly.stage == VoiceStage.SIGNALING_READY && parcelOnly.parcelCap && !parcelOnly.provisioningCap,
            )

            // Config: the sound + device settings round-trip.
            val cfg = AppConfig(soundEnabled = false, soundVolume = 33, inputDevice = "Mic X", outputDevice = "Speakers Y")
            val cfgBack = AppConfig.fromProperties(cfg.toProperties())
            check(
                "config round-trips sound and device settings",
                !cfgBack.soundEnabled && cfgBack.soundVolume == 33 && cfgBack.inputDevice == "Mic X" && cfgBack.outputDevice == "Speakers Y",
            )
        }

        // ---- Milestone 5: voice engine adapter (translations + gate + plumbing; no natives, no network) ----
        run {
            // ICE server translation: urls carry over, the credential lands in the engine's password field.
            val coreServer = app.linkpoint.core.voice.IceServerConfig(
                listOf("stun:stun1.agni.secondlife.io:3478", "turn:turn.example:3478"), "user", "secret",
            )
            val engineServer = VoiceEngineTranslation.iceServer(coreServer)
            check("voice engine: ICE server urls translate", engineServer.urls == coreServer.urls)
            check("voice engine: ICE username translates", engineServer.username == "user")
            check("voice engine: ICE credential lands in the password field", engineServer.password == "secret")
            val bareServer = VoiceEngineTranslation.iceServer(
                app.linkpoint.core.voice.IceServerConfig(listOf("stun:x.example:3478")),
            )
            check(
                "voice engine: credential-less ICE server stays credential-less",
                bareServer.username == null && bareServer.password == null,
            )

            // The boundary's fixed RTC configuration.
            val rtcConfig = VoiceEngineTranslation.configuration(listOf(coreServer))
            check(
                "voice engine: configuration carries the ICE servers",
                rtcConfig.iceServers.size == 1 && rtcConfig.iceServers[0].urls == coreServer.urls,
            )
            check(
                "voice engine: configuration is max-bundle with required rtcp-mux",
                rtcConfig.bundlePolicy == dev.onvoid.webrtc.RTCBundlePolicy.MAX_BUNDLE &&
                    rtcConfig.rtcpMuxPolicy == dev.onvoid.webrtc.RTCRtcpMuxPolicy.REQUIRE,
            )

            // Candidate translation into the trickle wire shape.
            val coreCandidate = VoiceEngineTranslation.candidate(
                dev.onvoid.webrtc.RTCIceCandidate("audio", 0, "candidate:1 1 udp 2122260223 192.0.2.1 54321 typ host"),
            )
            check(
                "voice engine: candidate translates to wire shape",
                coreCandidate.sdpMid == "audio" && coreCandidate.sdpMLineIndex == 0 &&
                    coreCandidate.candidate.startsWith("candidate:1"),
            )

            // Data-channel frames: SLData text round-trips as UTF-8; binary frames are dropped.
            val frame = "{\"j\":{\"p\":true}}"
            check(
                "voice engine: SLData text frame round-trips",
                VoiceEngineTranslation.dataChannelText(VoiceEngineTranslation.dataChannelBuffer(frame)) == frame,
            )
            val binaryBuffer = dev.onvoid.webrtc.RTCDataChannelBuffer(java.nio.ByteBuffer.wrap(byteArrayOf(1, 2, 3)), true)
            check("voice engine: binary data-channel frames are dropped", VoiceEngineTranslation.dataChannelText(binaryBuffer) == null)

            // The join gate: engine presence, region type, caps and session state.
            val provCaps = mapOf(
                "ProvisionVoiceAccountRequest" to "https://sim.test/provision",
                "ParcelVoiceInfoRequest" to "https://sim.test/parcel",
                "VoiceSignalingRequest" to "https://sim.test/signaling",
            )
            val webrtc = app.linkpoint.core.voice.VoiceAvailability.WebRtc
            val idle = app.linkpoint.core.voice.VoiceSessionState.IDLE
            check("voice gate: no engine refuses the join", !evaluateJoin(webrtc, provCaps, idle, false).canJoin)
            check("voice gate: WebRTC region with caps may join", evaluateJoin(webrtc, provCaps, idle, true).canJoin)
            check(
                "voice gate: non-WebRTC region refuses",
                !evaluateJoin(app.linkpoint.core.voice.VoiceAvailability.Unavailable("vivox"), provCaps, idle, true).canJoin,
            )
            check("voice gate: no caps refuses", !evaluateJoin(webrtc, emptyMap(), idle, true).canJoin)
            check(
                "voice gate: unknown region type still tries (parcel decides)",
                evaluateJoin(app.linkpoint.core.voice.VoiceAvailability.Unknown, provCaps, idle, true).canJoin,
            )
            check(
                "voice gate: an active session is not joinable again",
                !evaluateJoin(webrtc, provCaps, app.linkpoint.core.voice.VoiceSessionState.CONNECTED, true).canJoin,
            )

            // Participant rows.
            val peerId = Uuid.fromString("33333333-3333-3333-3333-333333333333")
            val speakingPeer = app.linkpoint.core.voice.VoiceParticipant(peerId, level = 0.5f, speaking = true)
            check(
                "participant line names, levels and speaking state",
                participantLine(peerId, "Alice A", speakingPeer).let {
                    it.contains("Alice A") && it.contains("speaking") && it.contains("50%")
                },
            )
            check(
                "participant line falls back to the short id",
                participantLine(peerId, null, speakingPeer).startsWith("33333333"),
            )

            // Error wording: every failure a user can hit maps to plain
            // words with a next step; the raw string is for the log.
            check(
                "voice errors: a missing provisioning cap names the real cause",
                voiceFailureMessage("ProvisionVoiceAccountRequest cap not granted").contains("did not grant the voice provisioning cap"),
            )
            check(
                "voice errors: a silent provision answer tells the user to retry",
                voiceFailureMessage("ProvisionVoiceAccountRequest failed").contains("did not answer the join request"),
            )
            check(
                "voice errors: parcel voice off says so plainly",
                voiceFailureMessage("Voice is disabled on this parcel").contains("turned off on this parcel"),
            )
            check(
                "voice errors: a non-WebRTC parcel is explained, not dumped raw",
                voiceFailureMessage("Parcel voice server is vivox, not WebRTC").contains("cannot use"),
            )
            check(
                "voice errors: ICE failure names the likely cause",
                voiceFailureMessage("ICE connection failed").contains("firewall"),
            )
            check(
                "voice errors: an AudioDeviceModule failure is NOT mislabelled as firewall/NAT (6.0.4 regression)",
                !voiceFailureMessage("Voice engine start failed: Create AudioDeviceModule failed").contains("firewall") &&
                    !voiceFailureMessage("Create AudioDeviceModule failed").contains("firewall"),
            )
            check(
                "voice errors: the audio-device creation message passes through with its checks",
                voiceFailureMessage(
                    "The voice engine could not create an audio device on this PC (Create AudioDeviceModule failed). " +
                        "Check that a microphone and speakers/headphones are plugged in",
                ).contains("could not create an audio device"),
            )
            check(
                "voice errors: an unknown failure still tells the user what to send",
                voiceFailureMessage(null).contains("linkpoint-pc.log") &&
                    voiceFailureMessage("something odd happened").contains("something odd happened"),
            )
            check(
                "voice errors: a native load Error reads as a native load problem",
                voiceThrowableMessage(UnsatisfiedLinkError("no webrtc-java")).contains("native library could not load"),
            )

            // Engine failure conversion: native Errors become the
            // boundary's VoiceException (the core catches Exception
            // only — a raw Error wedged the session in CONNECTING).
            val converted = voiceEngineFailure("Voice engine start", UnsatisfiedLinkError("no webrtc-java in java.library.path"))
            check(
                "voice engine: a native load Error converts to VoiceException with plain wording",
                converted.message?.contains("native library could not load") == true,
            )
            check(
                "voice engine: an ordinary failure keeps its detail",
                voiceEngineFailure("Microphone start", RuntimeException("device busy")).message?.contains("device busy") == true,
            )
            val original = app.linkpoint.core.voice.VoiceException("already a voice exception")
            check(
                "voice engine: a VoiceException passes through unchanged",
                voiceEngineFailure("anything", original) === original,
            )

            // Join/leave plumbing: the REAL VoiceController over a fake
            // engine and fake caps (the core suite's own pattern). This
            // exercises the exact boundary the webrtc-java adapter
            // implements — call order, trickle, participants, teardown.
            class FakeVoiceChannel : app.linkpoint.core.voice.VoiceDataChannel {
                override var listener: app.linkpoint.core.voice.VoiceDataChannelListener? = null
                override var isOpen: Boolean = false
                val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
                var closed = false
                override fun send(text: String): Boolean {
                    if (!isOpen) return false
                    sent += text
                    return true
                }
                override fun close() { closed = true; isOpen = false }
                fun simulateOpen() { isOpen = true; listener?.onOpen() }
                fun simulateMessage(text: String) = listener?.onMessage(text)
            }
            class FakeVoicePeer : app.linkpoint.core.voice.VoicePeerConnection {
                override var listener: app.linkpoint.core.voice.VoicePeerListener? = null
                val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
                val channel = FakeVoiceChannel()
                var closed = false
                override fun createDataChannel(label: String): app.linkpoint.core.voice.VoiceDataChannel {
                    calls += "createDataChannel:$label"
                    return channel
                }
                override fun addMicrophoneTrack() { calls += "addMicrophoneTrack" }
                override suspend fun createOffer(): String {
                    calls += "createOffer"
                    return "v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n" +
                        "m=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\n"
                }
                override suspend fun setLocalDescription(sdp: String) { calls += "setLocalDescription" }
                override suspend fun setRemoteDescription(sdp: String) { calls += "setRemoteDescription" }
                override fun setMicrophoneEnabled(enabled: Boolean) { calls += "setMicrophoneEnabled:$enabled" }
                override fun close() { closed = true }
                fun ice(candidate: String) =
                    listener?.onIceCandidate(app.linkpoint.core.voice.VoiceCandidate(candidate, "0", 0))
                fun iceComplete() = listener?.onIceGatheringComplete()
            }
            class FakeVoiceEngine : app.linkpoint.core.voice.VoiceEngine {
                val peers = java.util.concurrent.CopyOnWriteArrayList<FakeVoicePeer>()
                var lastIceServers: List<app.linkpoint.core.voice.IceServerConfig>? = null
                override fun createPeerConnection(
                    iceServers: List<app.linkpoint.core.voice.IceServerConfig>,
                ): app.linkpoint.core.voice.VoicePeerConnection {
                    lastIceServers = iceServers
                    val peer = FakeVoicePeer()
                    peers += peer
                    return peer
                }
            }
            val signalingPosts = java.util.concurrent.CopyOnWriteArrayList<String>()
            fun voiceHttpFor(serverType: String?, parcelType: String = "webrtc", seedAnswers: Boolean = true) =
                object : app.linkpoint.core.net.Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int) =
                    app.linkpoint.core.net.HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String, body: ByteArray, contentType: String,
                    headers: Map<String, String>, timeoutMs: Int,
                ): app.linkpoint.core.net.HttpResponse {
                    // A region that never answers its seed cap: the
                    // features fetch fails and the gate stays Unknown.
                    if (url.endsWith("/seed") && !seedAnswers) {
                        return app.linkpoint.core.net.HttpResponse(404, ByteArray(0))
                    }
                    val reply: Map<String, Any?> = when {
                        url.endsWith("/parcel") -> mapOf(
                            "parcel_local_id" to 42,
                            "region_name" to "Test Region",
                            "voice_credentials" to mapOf(
                                "channel_uri" to "sip:channel",
                                "channel_credentials" to "cred",
                                "voice_server_type" to parcelType,
                            ),
                        )
                        url.endsWith("/provision") -> mapOf(
                            "viewer_session" to "vs-123",
                            "jsep" to mapOf("type" to "answer", "sdp" to "v=0\r\no=- 2 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n"),
                            "ice_servers" to listOf(mapOf("urls" to listOf("stun:server.example:3478"))),
                        )
                        url.endsWith("/signaling") -> {
                            signalingPosts += body.toString(Charsets.UTF_8)
                            emptyMap()
                        }
                        url.endsWith("/seed") -> mapOf(
                            // A null server type means the region's
                            // features map carries NO VoiceServerType key
                            // at all — the Pailistia shape.
                            "SimulatorFeatures" to if (serverType == null) emptyMap<String, Any?>()
                            else mapOf("VoiceServerType" to serverType),
                        )
                        else -> emptyMap()
                    }
                    return app.linkpoint.core.net.HttpResponse(
                        200, app.linkpoint.core.llsd.Llsd.toXml(reply).toByteArray(),
                    )
                }
            }

            val voiceScope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
            )
            val controller = app.linkpoint.core.voice.VoiceController(voiceHttpFor("webrtc"), voiceScope) { provCaps }
            val fakeEngine = FakeVoiceEngine()
            controller.engine = fakeEngine
            controller.gridKey = "agni"
            kotlinx.coroutines.runBlocking { controller.onRegionEntered("https://sim.test/seed") }
            check(
                "voice plumbing: gate opens for a WebRTC region",
                controller.availability.value == app.linkpoint.core.voice.VoiceAvailability.WebRtc,
            )
            kotlinx.coroutines.runBlocking { controller.joinLocal() }
            check(
                "voice plumbing: join reaches CONNECTED",
                controller.state.value == app.linkpoint.core.voice.VoiceSessionState.CONNECTED,
            )
            check(
                "voice plumbing: engine got the grid STUN defaults",
                fakeEngine.lastIceServers?.size == 3 &&
                    fakeEngine.lastIceServers!!.first().urls == listOf("stun:stun1.agni.secondlife.io:3478"),
            )
            val peer = fakeEngine.peers.single()
            val callOrder = listOf(
                "createDataChannel:SLData", "addMicrophoneTrack", "createOffer",
                "setLocalDescription", "setRemoteDescription",
            ).map { peer.calls.indexOf(it) }
            check(
                "voice plumbing: boundary call order (channel, mic, offer, descriptions)",
                callOrder.all { it >= 0 } && callOrder == callOrder.sorted(),
                peer.calls.toString(),
            )
            peer.channel.simulateOpen()
            check(
                "voice plumbing: join frame sent once the channel opens",
                waitUntil(3000) { peer.channel.sent.any { it.contains("\"j\"") } },
                peer.channel.sent.toString(),
            )
            peer.ice("candidate:1 1 udp 2122260223 192.0.2.1 54321 typ host")
            peer.iceComplete()
            check(
                "voice plumbing: candidates trickle after the answer",
                waitUntil(4000) { signalingPosts.any { it.contains("candidate:") } },
            )
            check(
                "voice plumbing: trickle completion sentinel follows",
                waitUntil(4000) { signalingPosts.any { it.contains("completed") } },
            )
            peer.channel.simulateMessage("{\"$peerId\":{\"j\":{\"p\":true}}}")
            peer.channel.simulateMessage("{\"$peerId\":{\"p\":100,\"V\":true}}")
            check(
                "voice plumbing: participants flow tracks join + speaking level",
                waitUntil(3000) {
                    val p = controller.participants.value[peerId]
                    p != null && p.speaking && p.level > 0.5f
                },
            )
            kotlinx.coroutines.runBlocking { controller.leave() }
            check(
                "voice plumbing: leave returns to IDLE and closes the peer",
                controller.state.value == app.linkpoint.core.voice.VoiceSessionState.IDLE &&
                    peer.closed && peer.channel.closed,
            )
            voiceScope.cancel()

            // A region advertising "vivox": since the official viewer
            // 26.5.1 removed Vivox entirely, the gate defaults to WebRTC
            // (empty/absent values included) — this is the region type
            // Joe's Pailistia report came from, where the old strict
            // gate refused a join the parcel was offering. The join
            // proceeds; strictness lives at the parcel check below.
            val vivoxScope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
            )
            val vivoxController = app.linkpoint.core.voice.VoiceController(voiceHttpFor("vivox"), vivoxScope) { provCaps }
            val vivoxEngine = FakeVoiceEngine()
            vivoxController.engine = vivoxEngine
            kotlinx.coroutines.runBlocking { vivoxController.onRegionEntered("https://sim.test/seed") }
            check(
                "voice plumbing: gate opens even when the region advertises vivox (viewer 26.5.1 rule)",
                vivoxController.availability.value == app.linkpoint.core.voice.VoiceAvailability.WebRtc,
            )
            kotlinx.coroutines.runBlocking { vivoxController.joinLocal() }
            check(
                "voice plumbing: join proceeds on a vivox-advertising region whose parcel offers WebRTC",
                // waitUntil: the controller's state is mirrored from the
                // session by a collector coroutine, so it can land a
                // beat after joinLocal returns.
                waitUntil(3000) {
                    vivoxController.state.value == app.linkpoint.core.voice.VoiceSessionState.CONNECTED &&
                        vivoxEngine.peers.size == 1
                },
                "state=${vivoxController.state.value} peers=${vivoxEngine.peers.size} failure=${vivoxController.failure.value}",
            )
            kotlinx.coroutines.runBlocking { vivoxController.leave() }
            vivoxScope.cancel()

            // The Pailistia case, exactly: the parcel offers a channel,
            // but the region advertises NO voice server type at all (the
            // VoiceServerType key is absent from SimulatorFeatures).
            // Under the old strict gate this refused the join; under the
            // viewer 26.5.1 rule any fetched features map selects
            // WebRTC, so the gate opens and the join proceeds.
            val pailistiaScope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
            )
            val pailistiaController = app.linkpoint.core.voice.VoiceController(voiceHttpFor(null), pailistiaScope) { provCaps }
            val pailistiaEngine = FakeVoiceEngine()
            pailistiaController.engine = pailistiaEngine
            kotlinx.coroutines.runBlocking { pailistiaController.onRegionEntered("https://sim.test/seed") }
            check(
                "voice plumbing: gate opens when the region advertises no voice type (Pailistia)",
                pailistiaController.availability.value == app.linkpoint.core.voice.VoiceAvailability.WebRtc,
            )
            kotlinx.coroutines.runBlocking { pailistiaController.joinLocal() }
            check(
                "voice plumbing: join proceeds on a typeless region whose parcel offers WebRTC",
                waitUntil(3000) {
                    pailistiaController.state.value == app.linkpoint.core.voice.VoiceSessionState.CONNECTED &&
                        pailistiaEngine.peers.size == 1
                },
                "state=${pailistiaController.state.value} peers=${pailistiaEngine.peers.size} failure=${pailistiaController.failure.value}",
            )
            kotlinx.coroutines.runBlocking { pailistiaController.leave() }
            pailistiaScope.cancel()

            // An empty VoiceServerType value defaults to WebRTC the
            // same way (the viewer's getVoiceModule default) — the
            // gate row the core test pins as fromFeatures("").
            val emptyTypeScope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
            )
            val emptyTypeController = app.linkpoint.core.voice.VoiceController(voiceHttpFor(""), emptyTypeScope) { provCaps }
            emptyTypeController.engine = FakeVoiceEngine()
            kotlinx.coroutines.runBlocking { emptyTypeController.onRegionEntered("https://sim.test/seed") }
            check(
                "voice plumbing: gate opens when the region advertises an empty voice type",
                emptyTypeController.availability.value == app.linkpoint.core.voice.VoiceAvailability.WebRtc,
            )
            emptyTypeScope.cancel()

            // A region whose seed cap never answers SimulatorFeatures
            // leaves the gate Unknown (not Unavailable), and the join
            // still proceeds: Unknown lets the parcel check and the
            // provisioning answer decide.
            val silentScope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
            )
            val silentController = app.linkpoint.core.voice.VoiceController(
                voiceHttpFor("webrtc", seedAnswers = false), silentScope,
            ) { provCaps }
            val silentEngine = FakeVoiceEngine()
            silentController.engine = silentEngine
            kotlinx.coroutines.runBlocking { silentController.onRegionEntered("https://sim.test/seed") }
            check(
                "voice plumbing: a region that never answers features stays Unknown, not Unavailable",
                silentController.availability.value == app.linkpoint.core.voice.VoiceAvailability.Unknown,
            )
            kotlinx.coroutines.runBlocking { silentController.joinLocal() }
            check(
                "voice plumbing: join proceeds from Unknown when the parcel offers WebRTC",
                waitUntil(3000) {
                    silentController.state.value == app.linkpoint.core.voice.VoiceSessionState.CONNECTED &&
                        silentEngine.peers.size == 1
                },
                "state=${silentController.state.value} peers=${silentEngine.peers.size} failure=${silentController.failure.value}",
            )
            kotlinx.coroutines.runBlocking { silentController.leave() }
            silentScope.cancel()

            // The strict check that remains: a parcel whose OWN voice
            // report is not WebRTC refuses the join before any peer is
            // created, and the session lands in FAILED (retryable), not
            // wedged in CONNECTING.
            val strictScope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
            )
            val strictController = app.linkpoint.core.voice.VoiceController(
                voiceHttpFor("webrtc", parcelType = "vivox"), strictScope,
            ) { provCaps }
            val strictEngine = FakeVoiceEngine()
            strictController.engine = strictEngine
            kotlinx.coroutines.runBlocking { strictController.onRegionEntered("https://sim.test/seed") }
            val parcelRefused = try {
                kotlinx.coroutines.runBlocking { strictController.joinLocal() }
                false
            } catch (e: app.linkpoint.core.voice.VoiceException) {
                true
            }
            check(
                "voice plumbing: a non-WebRTC parcel refuses the join and creates no peer",
                parcelRefused && strictEngine.peers.isEmpty(),
            )
            check(
                "voice plumbing: the refused join lands in FAILED with the parcel's reason",
                waitUntil(3000) {
                    strictController.state.value == app.linkpoint.core.voice.VoiceSessionState.FAILED &&
                        (strictController.failure.value ?: "").contains("vivox")
                },
                strictController.failure.value ?: "no failure recorded",
            )
            strictScope.cancel()
        }

        // ---- Mirror cycle 69: Phase 5 voice signaling (U-10) + moderation/processing (U-62) ----
        // The core surface (VoiceSignaling / VoiceChannelSession /
        // VoiceController / SdpMunger / SlData / VoiceProcessingSettings /
        // VoiceModeration) arrives through linkpoint-base, which this
        // bridge compiles directly — so these checks pin the wire shapes,
        // the gate, the APM plan and the Windows engine translation
        // against the Android trunk landing (remote main af0f1b4a,
        // sessions 270/271), mirroring the trunk's VoiceSignalingTest /
        // VoiceApmConfigTest. No network, no natives: the HTTP layer is
        // a recording fake, the engine translation builds plain POJOs.
        // A local function, not an inline run {} block: SelfTest.run()
        // is already near the JVM 64 KiB method limit, and this block
        // pushed it over (MethodTooLargeException) — the body compiles
        // to its own method this way.
        fun runMirrorCycle69VoiceChecks() {
            // The gate (viewer 26.5.1: Vivox fully removed): any fetched
            // features map selects WebRTC; only a region that never
            // answers stays Unknown.
            val gate = app.linkpoint.core.voice.VoiceAvailability
            val webRtc = app.linkpoint.core.voice.VoiceAvailability.WebRtc
            val unknown = app.linkpoint.core.voice.VoiceAvailability.Unknown
            check(
                "voice signaling: gate selects WebRTC for webrtc/vivox/empty/absent, Unknown for null",
                gate.fromFeatures(mapOf("VoiceServerType" to "webrtc")) == webRtc &&
                    gate.fromFeatures(mapOf("VoiceServerType" to "vivox")) == webRtc &&
                    gate.fromFeatures(mapOf("VoiceServerType" to "")) == webRtc &&
                    gate.fromFeatures(emptyMap()) == webRtc &&
                    gate.fromFeatures(null) == unknown,
            )

            // Grid STUN defaults: Agni three hosts, every other SL grid two, unknown grids none.
            val stun = app.linkpoint.core.voice.IceServerConfig
            check(
                "voice signaling: Agni gets three STUN hosts, aditi two, unknown grids none",
                stun.defaultStunServers("agni").size == 3 &&
                    stun.defaultStunServers("agni")[0].urls == listOf("stun:stun1.agni.secondlife.io:3478") &&
                    stun.defaultStunServers("aditi").size == 2 &&
                    stun.defaultStunServers(null).isEmpty() &&
                    stun.defaultStunServers("  ").isEmpty(),
            )

            // SDP munging: stock offers advertise mono Opus; the
            // munged offer must carry stereo 48 kHz + the SL fmtp.
            val offer = listOf(
                "v=0", "o=- 1 1 IN IP4 127.0.0.1", "s=-", "t=0 0",
                "m=audio 9 UDP/TLS/RTP/SAVPF 111 126",
                "a=rtpmap:111 opus/48000/1",
                "a=fmtp:111 minptime=10;useinbandfec=1",
                "a=rtpmap:126 telephone-event/8000",
                "m=application 9 DTLS/SCTP 5000",
                "a=sctp-port:5000",
            ).joinToString("\r\n")
            val munged = app.linkpoint.core.voice.SdpMunger.mungeSecondLifeOpusSdp(offer)
            check(
                "voice signaling: SDP munge forces Opus stereo 48 kHz with the SL fmtp",
                munged.contains("a=rtpmap:111 opus/48000/2") &&
                    munged.contains("a=fmtp:111 ${app.linkpoint.core.voice.SdpMunger.SL_OPUS_FMTP}") &&
                    !munged.contains("opus/48000/1") &&
                    munged.contains("m=application 9 DTLS/SCTP 5000"),
            )
            val bareOffer = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000\r\n"
            val bareMunged = app.linkpoint.core.voice.SdpMunger.mungeSecondLifeOpusSdp(bareOffer)
            check(
                "voice signaling: SDP munge adds the fmtp when the offer omits it",
                bareMunged.contains("a=rtpmap:111 opus/48000/2") &&
                    bareMunged.contains("a=fmtp:111 ${app.linkpoint.core.voice.SdpMunger.SL_OPUS_FMTP}"),
            )

            // SLData frames: fixed wire shapes, the viewer's gain quirk
            // (x200 on join, x220 from the slider), global-centimetre
            // positions, and lenient inbound parsing.
            val slPeer = Uuid(3, 4)
            val slData = app.linkpoint.core.voice.SlData
            check(
                "voice signaling: SLData join/leave frames have the wire shapes",
                slData.joinFrame(true) == "{\"j\":{\"p\":true}}" &&
                    slData.joinFrame(false) == "{\"j\":{\"p\":false}}" &&
                    slData.leaveFrame() == "{\"l\":true}",
            )
            check(
                "voice signaling: SLData mute/gain frames (x200 join, x220 slider)",
                slData.muteFrame(slPeer, true) == "{\"m\":{\"$slPeer\":true}}" &&
                    slData.gainFrame(slPeer, 0.5f, initialJoin = true) == "{\"ug\":{\"$slPeer\":100}}" &&
                    slData.gainFrame(slPeer, 0.5f, initialJoin = false) == "{\"ug\":{\"$slPeer\":110}}",
            )
            val slPos = app.linkpoint.core.voice.SlData.GlobalPos.fromLocal(256000.0, 256256.0, floatArrayOf(10.5f, 20.25f, 30f))
            check(
                "voice signaling: SLData global positions are region metres to centimetres",
                slPos == app.linkpoint.core.voice.SlData.GlobalPos(25601050, 25627625, 3000),
            )
            val slFrame = slData.spatialFrame(
                slPos, app.linkpoint.core.voice.SlData.Heading(0, 0, 0, 100),
                slPos, app.linkpoint.core.voice.SlData.Heading(0, 0, 0, 100),
            )
            check(
                "voice signaling: SLData spatial frame carries speaker + listener",
                slFrame == "{\"sp\":{\"x\":25601050,\"y\":25627625,\"z\":3000},\"sh\":{\"x\":0,\"y\":0,\"z\":0,\"w\":100}," +
                    "\"lp\":{\"x\":25601050,\"y\":25627625,\"z\":3000},\"lh\":{\"x\":0,\"y\":0,\"z\":0,\"w\":100}}",
            )
            val slInbound = slData.parseInbound("{\"$slPeer\":{\"j\":{\"p\":true}}}")
            check(
                "voice signaling: SLData inbound parses a peer join",
                slInbound == listOf(app.linkpoint.core.voice.SlData.Inbound.PeerJoined(slPeer, true)),
            )
            val slLevel = slData.parseInbound("{\"$slPeer\":{\"p\":40.0,\"V\":true}}").singleOrNull()
            check(
                "voice signaling: SLData mixer power maps onto the viewer level curve",
                slLevel is app.linkpoint.core.voice.SlData.Inbound.PeerLevel &&
                    slLevel.level.let { it > 0.37f && it < 0.39f } &&
                    slLevel.speaking,
            )
            val slMod = slData.parseInbound("{\"m\":{\"$slPeer\":true},\"ug\":{\"$slPeer\":150}}")
            check(
                "voice signaling: SLData inbound parses moderator mute + gain frames",
                slMod.contains(app.linkpoint.core.voice.SlData.Inbound.ModeratorMute(slPeer, true)) &&
                    slMod.contains(app.linkpoint.core.voice.SlData.Inbound.ModeratorGain(slPeer, 150)),
            )
            check(
                "voice signaling: SLData inbound never throws on garbage",
                slData.parseInbound("not json").isEmpty() &&
                    slData.parseInbound("{\"unknown\":{}}").isEmpty() &&
                    slData.parseInbound("{\"$slPeer\":{\"l\":true}}") ==
                        listOf(app.linkpoint.core.voice.SlData.Inbound.PeerLeft(slPeer)),
            )
            check(
                "voice signaling: mixer level is 0 silent, speaking at the viewer threshold",
                slData.computeLevel(0f, false) == 0f &&
                    slData.isSpeaking(slData.computeLevel(40f, true), true) &&
                    !slData.isSpeaking(slData.computeLevel(0f, false), false),
            )

            // VoiceSignaling POST shapes over a recording fake HTTP
            // layer (the trunk's VoiceSignalingTest, same vectors).
            val signalingPosts = java.util.concurrent.CopyOnWriteArrayList<Pair<String, ByteArray>>()
            fun signalingHttp(reply: (String) -> app.linkpoint.core.net.HttpResponse) =
                object : app.linkpoint.core.net.Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int) =
                        app.linkpoint.core.net.HttpResponse(404, ByteArray(0))

                    override suspend fun post(
                        url: String, body: ByteArray, contentType: String,
                        headers: Map<String, String>, timeoutMs: Int,
                    ): app.linkpoint.core.net.HttpResponse {
                        signalingPosts += url to body
                        return reply(url)
                    }
                }
            fun okLlsd(map: Map<String, Any?>) =
                app.linkpoint.core.net.HttpResponse(200, Llsd.toXml(map).toByteArray())
            fun lastSentBody(): Map<String, Any?> =
                Llsd.parseXml(signalingPosts.last().second).asLlsdMap()!!
            val signaling = app.linkpoint.core.voice.VoiceSignaling(
                signalingHttp { url ->
                    when {
                        url.endsWith("/parcel") -> okLlsd(
                            mapOf(
                                "parcel_local_id" to 42,
                                "region_name" to "Test Region",
                                "voice_credentials" to mapOf(
                                    "channel_uri" to "sip:channel",
                                    "channel_credentials" to "secret",
                                    "voice_server_type" to "webrtc",
                                ),
                            ),
                        )
                        url.endsWith("/provision") -> okLlsd(
                            mapOf(
                                "viewer_session" to "vs-1",
                                "jsep" to mapOf("type" to "answer", "sdp" to "ANSWER-SDP"),
                                "ice_servers" to listOf(
                                    mapOf(
                                        "urls" to listOf("stun:a.example:3478", "turn:b.example:3478"),
                                        "username" to "u", "credential" to "p",
                                    ),
                                    mapOf("urls" to "stun:c.example:3478"),
                                    mapOf("username" to "no-urls-here"),
                                ),
                            ),
                        )
                        url.endsWith("/seed") -> okLlsd(
                            mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")),
                        )
                        else -> okLlsd(emptyMap())
                    }
                },
            )
            val parcelInfo = kotlinx.coroutines.runBlocking { signaling.parcelVoiceInfo("https://sim/parcel") }
            check(
                "voice signaling: ParcelVoiceInfo parses credentials and POSTs an empty map",
                parcelInfo != null && parcelInfo.parcelLocalId == 42 &&
                    parcelInfo.regionName == "Test Region" &&
                    parcelInfo.channelUri == "sip:channel" &&
                    parcelInfo.channelCredentials == "secret" &&
                    parcelInfo.voiceServerType == "webrtc" &&
                    lastSentBody().isEmpty(),
            )
            val errorSignaling = app.linkpoint.core.voice.VoiceSignaling(
                signalingHttp { app.linkpoint.core.net.HttpResponse(404, ByteArray(0)) },
            )
            check(
                "voice signaling: ParcelVoiceInfo is null on HTTP error",
                kotlinx.coroutines.runBlocking { errorSignaling.parcelVoiceInfo("https://sim/parcel") } == null,
            )
            val provision = kotlinx.coroutines.runBlocking {
                signaling.provision("https://sim/provision", mapOf("channel_type" to "local"), "OFFER-SDP")
            }
            check(
                "voice signaling: provision parses the answer + ICE servers and POSTs voice_server_type + jsep offer",
                provision != null && provision.viewerSession == "vs-1" &&
                    provision.answerSdp == "ANSWER-SDP" &&
                    provision.iceServers.size == 2 &&
                    provision.iceServers[0].urls == listOf("stun:a.example:3478", "turn:b.example:3478") &&
                    provision.iceServers[0].username == "u" &&
                    provision.iceServers[0].credential == "p" &&
                    provision.iceServers[1].urls == listOf("stun:c.example:3478") &&
                    lastSentBody().let {
                        it["voice_server_type"] == "webrtc" && it["channel_type"] == "local" &&
                            it["jsep"].asLlsdMap()?.let { jsep ->
                                jsep["type"] == "offer" && jsep["sdp"] == "OFFER-SDP"
                            } == true
                    },
            )
            val noJsepSignaling = app.linkpoint.core.voice.VoiceSignaling(
                signalingHttp { okLlsd(mapOf("viewer_session" to "vs-1")) },
            )
            check(
                "voice signaling: provision is null without a jsep answer",
                kotlinx.coroutines.runBlocking {
                    noJsepSignaling.provision("https://sim/provision", emptyMap(), "OFFER")
                } == null,
            )
            val trickleBefore = signalingPosts.size
            val trickled = kotlinx.coroutines.runBlocking {
                signaling.trickle(
                    "https://sim/sig", "vs-1",
                    listOf(app.linkpoint.core.voice.VoiceCandidate("candidate:1", "0", 0)), completed = false,
                )
            }
            check(
                "voice signaling: trickle sends candidates (never the completion key)",
                trickled && lastSentBody().let {
                    it["viewer_session"] == "vs-1" && it["voice_server_type"] == "webrtc" &&
                        it.containsKey("candidates") && !it.containsKey("candidate") &&
                        it["candidates"].asLlsdList()?.let { list ->
                            list[0].asLlsdMap()?.let { first ->
                                first["candidate"] == "candidate:1" && first["sdpMid"] == "0" &&
                                    first["sdpMLineIndex"] == 0
                            }
                        } == true
                },
            )
            val completed = kotlinx.coroutines.runBlocking {
                signaling.trickle("https://sim/sig", "vs-1", candidates = null, completed = true)
            }
            check(
                "voice signaling: trickle completion sends only the sentinel",
                completed && lastSentBody().let {
                    !it.containsKey("candidates") &&
                        it["candidate"].asLlsdMap()?.get("completed") == true
                },
            )
            val neitherCount = signalingPosts.size
            val neither = kotlinx.coroutines.runBlocking {
                signaling.trickle("https://sim/sig", "vs-1", candidates = null, completed = false)
            }
            check(
                "voice signaling: trickle with neither form sends nothing",
                !neither && signalingPosts.size == neitherCount,
            )
            val logoutGone = app.linkpoint.core.voice.VoiceSignaling(
                signalingHttp { app.linkpoint.core.net.HttpResponse(404, ByteArray(0)) },
            )
            check(
                "voice signaling: logout treats 404 as benign (server already reaped the session)",
                kotlinx.coroutines.runBlocking { logoutGone.logout("https://sim/provision", "vs-1") },
            )
            val logoutBroken = app.linkpoint.core.voice.VoiceSignaling(
                signalingHttp { app.linkpoint.core.net.HttpResponse(500, ByteArray(0)) },
            )
            check(
                "voice signaling: logout reports a 500 as failure",
                !kotlinx.coroutines.runBlocking { logoutBroken.logout("https://sim/provision", "vs-1") },
            )
            val features = kotlinx.coroutines.runBlocking { signaling.simulatorFeatures("https://sim/seed") }
            check(
                "voice signaling: SimulatorFeatures parses the nested map",
                features?.get("VoiceServerType") == "webrtc",
            )
            val flatSignaling = app.linkpoint.core.voice.VoiceSignaling(
                signalingHttp { okLlsd(mapOf("VoiceServerType" to "vivox")) },
            )
            check(
                "voice signaling: SimulatorFeatures also parses a flat features map",
                kotlinx.coroutines.runBlocking { flatSignaling.simulatorFeatures("https://sim/seed") }
                    ?.get("VoiceServerType") == "vivox",
            )
            check(
                "voice signaling: SimulatorFeatures is null when the region never answers",
                kotlinx.coroutines.runBlocking { errorSignaling.simulatorFeatures("https://sim/seed") } == null,
            )
            val modTarget = Uuid(9, 10)
            val modReply = kotlinx.coroutines.runBlocking {
                signaling.moderate("https://sim/moderate", app.linkpoint.core.voice.VoiceModeration.Operand.MUTE, modTarget)
            }
            check(
                "voice signaling: moderate posts operand + agent_id for an individual mute",
                modReply.successful && lastSentBody().let {
                    it["operand"] == "mute" && it["agent_id"] == modTarget
                },
            )
            val modAllReply = kotlinx.coroutines.runBlocking {
                signaling.moderate(
                    "https://sim/moderate",
                    app.linkpoint.core.voice.VoiceModeration.Operand.MUTE_ALL, null,
                )
            }
            check(
                "voice signaling: moderate _all omits agent_id",
                modAllReply.successful && lastSentBody().let {
                    it["operand"] == "mute_all" && !it.containsKey("agent_id")
                },
            )
            val modUnmuteAll = kotlinx.coroutines.runBlocking {
                signaling.moderate(
                    "https://sim/moderate",
                    app.linkpoint.core.voice.VoiceModeration.Operand.UNMUTE_ALL, null,
                )
            }
            check(
                "voice signaling: moderate unmute_all posts its operand",
                modUnmuteAll.successful && lastSentBody()["operand"] == "unmute_all",
            )
            val modFailed = kotlinx.coroutines.runBlocking {
                app.linkpoint.core.voice.VoiceSignaling(
                    signalingHttp { app.linkpoint.core.net.HttpResponse(500, ByteArray(0)) },
                ).moderate(
                    "https://sim/moderate",
                    app.linkpoint.core.voice.VoiceModeration.Operand.MUTE, Uuid(1, 2),
                )
            }
            check(
                "voice signaling: moderate reports HTTP failure with its status",
                !modFailed.successful && modFailed.httpCode == 500,
            )

            // The APM plan (U-32, trunk VoiceApmConfigTest vectors):
            // the viewer mapping from settings to libwebrtc config.
            val apmDefault = VoiceApmConfig.fromSettings(VoiceProcessingSettings.DEFAULT)
            check(
                "voice apm: viewer defaults map to echo on, AGC2 on, NS VeryHigh, invariants held",
                apmDefault.echoCancellerEnabled &&
                    apmDefault.gainController2Enabled &&
                    apmDefault.noiseSuppressionEnabled &&
                    apmDefault.noiseSuppressionLevel == VoiceApmConfig.NoiseSuppressionLevel.VERY_HIGH &&
                    !apmDefault.echoCancellerMobileMode &&
                    !apmDefault.gainController1Enabled &&
                    apmDefault.gainController2AdaptiveDigital &&
                    apmDefault.highPassFilterEnabled &&
                    apmDefault.transientSuppressionEnabled &&
                    apmDefault.pipelineMultiChannelRender &&
                    apmDefault.pipelineMultiChannelCapture &&
                    apmDefault.sampleRateHz == 48000 && apmDefault.channels == 2,
            )
            val apmEchoOff = VoiceApmConfig.fromSettings(VoiceProcessingSettings(echoCancellation = false))
            check(
                "voice apm: echo off disables only the echo canceller",
                !apmEchoOff.echoCancellerEnabled &&
                    apmEchoOff.gainController2Enabled &&
                    apmEchoOff.noiseSuppressionEnabled &&
                    apmEchoOff.noiseSuppressionLevel == VoiceApmConfig.NoiseSuppressionLevel.VERY_HIGH,
            )
            val apmAgcOff = VoiceApmConfig.fromSettings(VoiceProcessingSettings(automaticGainControl = false))
            check(
                "voice apm: AGC off disables only gain controller 2 (AGC1 stays off)",
                !apmAgcOff.gainController2Enabled &&
                    apmAgcOff.echoCancellerEnabled &&
                    apmAgcOff.noiseSuppressionEnabled &&
                    !apmAgcOff.gainController1Enabled,
            )
            val apmNsNone = VoiceApmConfig.fromSettings(
                VoiceProcessingSettings(noiseSuppressionLevel = VoiceProcessingSettings.NS_NONE),
            )
            check(
                "voice apm: NS None disables suppression with no level",
                !apmNsNone.noiseSuppressionEnabled &&
                    apmNsNone.noiseSuppressionLevel == null &&
                    apmNsNone.echoCancellerEnabled && apmNsNone.gainController2Enabled,
            )
            val apmLevels = mapOf(
                VoiceProcessingSettings.NS_LOW to VoiceApmConfig.NoiseSuppressionLevel.LOW,
                VoiceProcessingSettings.NS_MODERATE to VoiceApmConfig.NoiseSuppressionLevel.MODERATE,
                VoiceProcessingSettings.NS_HIGH to VoiceApmConfig.NoiseSuppressionLevel.HIGH,
                VoiceProcessingSettings.NS_VERY_HIGH to VoiceApmConfig.NoiseSuppressionLevel.VERY_HIGH,
            )
            check(
                "voice apm: NS levels 1..4 map to the native levels",
                apmLevels.all { (level, native) ->
                    val plan = VoiceApmConfig.fromSettings(VoiceProcessingSettings(noiseSuppressionLevel = level))
                    plan.noiseSuppressionEnabled && plan.noiseSuppressionLevel == native
                },
            )
            val apmAllOff = VoiceApmConfig.fromSettings(
                VoiceProcessingSettings(
                    echoCancellation = false,
                    automaticGainControl = false,
                    noiseSuppressionLevel = VoiceProcessingSettings.NS_NONE,
                ),
            )
            check(
                "voice apm: all off still keeps the viewer invariants",
                !apmAllOff.echoCancellerEnabled &&
                    !apmAllOff.gainController2Enabled &&
                    !apmAllOff.noiseSuppressionEnabled &&
                    apmAllOff.noiseSuppressionLevel == null &&
                    !apmAllOff.echoCancellerMobileMode &&
                    !apmAllOff.gainController1Enabled &&
                    apmAllOff.gainController2AdaptiveDigital &&
                    apmAllOff.highPassFilterEnabled &&
                    apmAllOff.transientSuppressionEnabled &&
                    apmAllOff.pipelineMultiChannelRender &&
                    apmAllOff.pipelineMultiChannelCapture &&
                    apmAllOff.sampleRateHz == VoiceApmConfig.SAMPLE_RATE_HZ &&
                    apmAllOff.channels == VoiceApmConfig.CHANNELS,
            )
            check(
                "voice apm: out-of-range NS level coerces instead of crashing",
                VoiceApmConfig.fromSettings(VoiceProcessingSettings(noiseSuppressionLevel = 99))
                    .noiseSuppressionLevel == VoiceApmConfig.NoiseSuppressionLevel.VERY_HIGH &&
                    VoiceApmConfig.fromSettings(VoiceProcessingSettings(noiseSuppressionLevel = -3))
                        .let { !it.noiseSuppressionEnabled && it.noiseSuppressionLevel == null },
            )
            val apmFilePlan = VoiceApmConfig.fromSettings(
                VoiceProcessingSettings.parse(
                    VoiceProcessingSettings(
                        echoCancellation = false,
                        automaticGainControl = true,
                        noiseSuppressionLevel = VoiceProcessingSettings.NS_HIGH,
                    ).serialize(),
                ),
            )
            check(
                "voice apm: the per-account file round-trips into the plan",
                !apmFilePlan.echoCancellerEnabled &&
                    apmFilePlan.gainController2Enabled &&
                    apmFilePlan.noiseSuppressionEnabled &&
                    apmFilePlan.noiseSuppressionLevel == VoiceApmConfig.NoiseSuppressionLevel.HIGH,
            )

            // The Windows engine translation: plan → webrtc-java
            // AudioProcessingConfig. Pure POJO construction — no natives.
            val engineConfig = VoiceApmTranslation.toEngineConfig(apmDefault)
            check(
                "voice apm: engine config carries the viewer defaults",
                engineConfig.echoCanceller.enabled &&
                    !engineConfig.gainController.enabled &&
                    engineConfig.gainControllerDigital.enabled &&
                    engineConfig.gainControllerDigital.adaptiveDigital.enabled &&
                    engineConfig.highPassFilter.enabled &&
                    engineConfig.noiseSuppression.enabled &&
                    engineConfig.noiseSuppression.level ==
                        dev.onvoid.webrtc.media.audio.AudioProcessingConfig.NoiseSuppression.Level.VERY_HIGH,
            )
            val engineConfigNone = VoiceApmTranslation.toEngineConfig(apmNsNone)
            check(
                "voice apm: engine config disables suppression at NS None",
                !engineConfigNone.noiseSuppression.enabled,
            )
            val engineConfigEchoOff = VoiceApmTranslation.toEngineConfig(apmEchoOff)
            check(
                "voice apm: engine config disables only the echo canceller when echo is off",
                !engineConfigEchoOff.echoCanceller.enabled &&
                    engineConfigEchoOff.gainControllerDigital.enabled &&
                    engineConfigEchoOff.noiseSuppression.enabled,
            )
            val engineConfigAgcOff = VoiceApmTranslation.toEngineConfig(apmAgcOff)
            check(
                "voice apm: engine config disables only gain controller 2 when AGC is off",
                !engineConfigAgcOff.gainControllerDigital.enabled &&
                    engineConfigAgcOff.echoCanceller.enabled &&
                    !engineConfigAgcOff.gainController.enabled,
            )

            // The engine records the plan without touching natives:
            // creating the engine loads nothing (the factory is lazy),
            // and applyVoiceProcessing with no live AudioProcessing
            // only stages the plan for the first factory creation.
            val stagedEngine = WebRtcVoiceEngine({ null }, { null })
            val stagedSettings = VoiceProcessingSettings(false, false, 2)
            stagedEngine.applyVoiceProcessing(stagedSettings)
            check(
                "voice apm: the engine stages the plan with no natives loaded",
                stagedEngine.lastAppliedApmPlan == VoiceApmConfig.fromSettings(stagedSettings),
            )
            stagedEngine.applyVoiceProcessing(VoiceProcessingSettings.DEFAULT)
            check(
                "voice apm: a later settings change replaces the staged plan",
                stagedEngine.lastAppliedApmPlan == VoiceApmConfig.fromSettings(VoiceProcessingSettings.DEFAULT),
            )
        }
        runMirrorCycle69VoiceChecks()

        // Mirror cycle 70 (U-32 engine boundary): the mic-source
        // AudioOptions pinned from the APM plan + the deliberate
        // port-range non-set. Pure POJO construction — no natives.
        // A local function, like the cycle-69 block: SelfTest.run()
        // is near the JVM 64 KiB method limit.
        fun runMirrorCycle70VoiceChecks() {
            // The trap: the bare AudioOptions() default is all four
            // fields false (the constructor assigns nothing — javap
            // on webrtc-java 1.0.2), the opposite of the viewer shape.
            val bareOptions = dev.onvoid.webrtc.media.audio.AudioOptions()
            check(
                "voice apm: the bare AudioOptions default is all false",
                !bareOptions.echoCancellation && !bareOptions.autoGainControl &&
                    !bareOptions.noiseSuppression && !bareOptions.highpassFilter,
            )

            // The plan → source options: viewer values, not defaults.
            val defaultOptions = VoiceEngineTranslation.audioOptions(
                VoiceApmConfig.fromSettings(VoiceProcessingSettings.DEFAULT),
            )
            check(
                "voice apm: source options carry the viewer defaults (all four on)",
                defaultOptions.echoCancellation && defaultOptions.autoGainControl &&
                    defaultOptions.noiseSuppression && defaultOptions.highpassFilter,
            )
            val allOffOptions = VoiceEngineTranslation.audioOptions(
                VoiceApmConfig.fromSettings(
                    VoiceProcessingSettings(
                        echoCancellation = false,
                        automaticGainControl = false,
                        noiseSuppressionLevel = VoiceProcessingSettings.NS_NONE,
                    ),
                ),
            )
            check(
                "voice apm: source options follow an all-off plan except high-pass (always on)",
                !allOffOptions.echoCancellation && !allOffOptions.autoGainControl &&
                    !allOffOptions.noiseSuppression && allOffOptions.highpassFilter,
            )
            val nsNoneOptions = VoiceEngineTranslation.audioOptions(
                VoiceApmConfig.fromSettings(
                    VoiceProcessingSettings(noiseSuppressionLevel = VoiceProcessingSettings.NS_NONE),
                ),
            )
            check(
                "voice apm: source options disable only noise suppression at NS None",
                nsNoneOptions.echoCancellation && nsNoneOptions.autoGainControl &&
                    !nsNoneOptions.noiseSuppression && nsNoneOptions.highpassFilter,
            )
            val echoOffOptions = VoiceEngineTranslation.audioOptions(
                VoiceApmConfig.fromSettings(VoiceProcessingSettings(echoCancellation = false)),
            )
            check(
                "voice apm: source options disable only echo cancellation when echo is off",
                !echoOffOptions.echoCancellation && echoOffOptions.autoGainControl &&
                    echoOffOptions.noiseSuppression && echoOffOptions.highpassFilter,
            )

            // The engine's staged plan is what the mic source would
            // get: a settings change before the first join reaches
            // addMicrophoneTrack through the same translation.
            val stagedEngine = WebRtcVoiceEngine({ null }, { null })
            val stagedSettings = VoiceProcessingSettings(false, true, VoiceProcessingSettings.NS_HIGH)
            stagedEngine.applyVoiceProcessing(stagedSettings)
            val stagedOptions = stagedEngine.lastAppliedApmPlan?.let(VoiceEngineTranslation::audioOptions)
            check(
                "voice apm: the staged plan translates to the source options the mic would use",
                stagedOptions != null && !stagedOptions.echoCancellation &&
                    stagedOptions.autoGainControl && stagedOptions.noiseSuppression &&
                    stagedOptions.highpassFilter,
            )

            // The viewer port range 60000–60100 is deliberately NOT
            // set: the binding defaults the allocator to 0/0
            // (unrestricted), and no live ICE leg exists to prove
            // the 100-port range from Joe's network.
            val rtcConfig = VoiceEngineTranslation.configuration(emptyList())
            check(
                "voice apm: the RTC configuration leaves the port range unrestricted (viewer range deferred)",
                rtcConfig.portAllocatorConfig != null &&
                    rtcConfig.portAllocatorConfig.minPort == 0 &&
                    rtcConfig.portAllocatorConfig.maxPort == 0,
            )
        }
        runMirrorCycle70VoiceChecks()

        // ---- Mirror cycle 71: Phase 6 XR seam, step 1 (design §9) ----
        fun runMirrorCycle71XrChecks() {
            // A tolerance for double math: goldens below were computed
            // independently in Python (float64) from the same formulas.
            fun near(a: Double, b: Double, eps: Double = 1e-9) = kotlin.math.abs(a - b) <= eps
            fun vecNear(a: XrVec3, b: XrVec3) = near(a.x, b.x) && near(a.y, b.y) && near(a.z, b.z)
            fun matNear(a: DoubleArray, b: DoubleArray) =
                a.size == b.size && a.indices.all { near(a[it], b[it]) }

            val identity = XrQuat(0.0, 0.0, 0.0, 1.0)
            // Identity orientation looks along +X with up +Z: the trunk
            // orbit camera's convention (WorldRenderer yaw 0 = +X).
            check(
                "xr rig: identity quaternion rotates the basis to itself",
                vecNear(XrCameraRig.rotate(identity, XrVec3(1.0, 0.0, 0.0)), XrVec3(1.0, 0.0, 0.0)) &&
                    vecNear(XrCameraRig.rotate(identity, XrVec3(0.0, 0.0, 1.0)), XrVec3(0.0, 0.0, 1.0)) &&
                    vecNear(XrCameraRig.rotate(identity, XrVec3(0.0, 1.0, 0.0)), XrVec3(0.0, 1.0, 0.0)),
            )
            // +90 deg about Z (yaw): forward +X -> +Y, up stays +Z,
            // right +Y -> -X.
            val yaw90 = XrQuat(0.0, 0.0, kotlin.math.sin(Math.PI / 4), kotlin.math.cos(Math.PI / 4))
            check(
                "xr rig: +90deg yaw about Z sends forward +X to +Y and right +Y to -X",
                vecNear(XrCameraRig.rotate(yaw90, XrVec3(1.0, 0.0, 0.0)), XrVec3(0.0, 1.0, 0.0)) &&
                    vecNear(XrCameraRig.rotate(yaw90, XrVec3(0.0, 0.0, 1.0)), XrVec3(0.0, 0.0, 1.0)) &&
                    vecNear(XrCameraRig.rotate(yaw90, XrVec3(0.0, 1.0, 0.0)), XrVec3(-1.0, 0.0, 0.0)),
            )
            // +90 deg about Y: forward +X -> -Z, up +Z -> +X, right stays +Y.
            val pitch90 = XrQuat(0.0, kotlin.math.sin(Math.PI / 4), 0.0, kotlin.math.cos(Math.PI / 4))
            check(
                "xr rig: +90deg about Y sends forward +X to -Z and up +Z to +X",
                vecNear(XrCameraRig.rotate(pitch90, XrVec3(1.0, 0.0, 0.0)), XrVec3(0.0, 0.0, -1.0)) &&
                    vecNear(XrCameraRig.rotate(pitch90, XrVec3(0.0, 0.0, 1.0)), XrVec3(1.0, 0.0, 0.0)) &&
                    vecNear(XrCameraRig.rotate(pitch90, XrVec3(0.0, 1.0, 0.0)), XrVec3(0.0, 1.0, 0.0)),
            )
            // +90 deg about X (roll): forward stays +X, up +Z -> -Y,
            // right +Y -> +Z.
            val roll90 = XrQuat(kotlin.math.sin(Math.PI / 4), 0.0, 0.0, kotlin.math.cos(Math.PI / 4))
            check(
                "xr rig: +90deg about X sends up +Z to -Y and right +Y to +Z",
                vecNear(XrCameraRig.rotate(roll90, XrVec3(1.0, 0.0, 0.0)), XrVec3(1.0, 0.0, 0.0)) &&
                    vecNear(XrCameraRig.rotate(roll90, XrVec3(0.0, 0.0, 1.0)), XrVec3(0.0, -1.0, 0.0)) &&
                    vecNear(XrCameraRig.rotate(roll90, XrVec3(0.0, 1.0, 0.0)), XrVec3(0.0, 0.0, 1.0)),
            )

            // Identity head at the origin, default IPD 0.064: left eye
            // (0,-0.032,0), right eye (0,+0.032,0); targets one metre
            // forward of each eye; up is +Z for both.
            val (leftId, rightId) = XrCameraRig.eyeViews(XrVec3(0.0, 0.0, 0.0), identity)
            check(
                "xr rig: identity head splits the default IPD along +-Y with +X targets and +Z up",
                vecNear(leftId.eye, XrVec3(0.0, -0.032, 0.0)) &&
                    vecNear(leftId.target, XrVec3(1.0, -0.032, 0.0)) &&
                    vecNear(leftId.up, XrVec3(0.0, 0.0, 1.0)) &&
                    vecNear(rightId.eye, XrVec3(0.0, 0.032, 0.0)) &&
                    vecNear(rightId.target, XrVec3(1.0, 0.032, 0.0)) &&
                    vecNear(rightId.up, XrVec3(0.0, 0.0, 1.0)),
            )
            // Yawed head at (1,2,3): right is -X, so the left eye sits
            // at +0.032 in X and the right eye at -0.032; both targets
            // step one metre along the yawed forward (+Y).
            val (leftYaw, rightYaw) = XrCameraRig.eyeViews(XrVec3(1.0, 2.0, 3.0), yaw90)
            check(
                "xr rig: yawed head splits the IPD along the rotated right axis with rotated targets",
                vecNear(leftYaw.eye, XrVec3(1.032, 2.0, 3.0)) &&
                    vecNear(leftYaw.target, XrVec3(1.032, 3.0, 3.0)) &&
                    vecNear(leftYaw.up, XrVec3(0.0, 0.0, 1.0)) &&
                    vecNear(rightYaw.eye, XrVec3(0.968, 2.0, 3.0)) &&
                    vecNear(rightYaw.target, XrVec3(0.968, 3.0, 3.0)) &&
                    vecNear(rightYaw.up, XrVec3(0.0, 0.0, 1.0)),
            )
            // Zero IPD collapses both eyes onto the head; a custom IPD
            // splits by exactly that width.
            val (leftZero, rightZero) = XrCameraRig.eyeViews(XrVec3(5.0, 6.0, 7.0), identity, 0.0)
            val (leftWide, rightWide) = XrCameraRig.eyeViews(XrVec3(5.0, 6.0, 7.0), identity, 0.1)
            check(
                "xr rig: zero IPD collapses both eyes onto the head and a 0.1 IPD splits by 0.1",
                leftZero.eye == XrVec3(5.0, 6.0, 7.0) && rightZero.eye == XrVec3(5.0, 6.0, 7.0) &&
                    vecNear(leftWide.eye, XrVec3(5.0, 5.95, 7.0)) &&
                    vecNear(rightWide.eye, XrVec3(5.0, 6.05, 7.0)),
            )
            check(
                "xr rig: a negative IPD is rejected, not silently mirrored",
                try {
                    XrCameraRig.eyeViews(XrVec3(0.0, 0.0, 0.0), identity, -0.064)
                    false
                } catch (_: IllegalArgumentException) {
                    true
                },
            )

            // Flat mode: both eyes ARE the orbit camera's triple —
            // XR as a second presentation of the one world.
            val orbitEye = XrVec3(10.0, -20.0, 5.0)
            val orbitTarget = XrVec3(0.0, 0.0, 1.5)
            val orbitUp = XrVec3(0.0, 0.0, 1.0)
            val (flatLeft, flatRight) = XrCameraRig.flatEyeViews(orbitEye, orbitTarget, orbitUp)
            check(
                "xr rig: flat mode gives both eyes the orbit camera eye/target/up unchanged",
                flatLeft == XrEyeView(orbitEye, orbitTarget, orbitUp) &&
                    flatRight == XrEyeView(orbitEye, orbitTarget, orbitUp),
            )

            // Projection goldens (row-major, OpenGL clip): symmetric
            // 60 deg vertical, 16:9, near 0.1, far 100.
            val sym = XrCameraRig.symmetricProjection(60.0, 16.0 / 9.0, 0.1, 100.0)
            check(
                "xr rig: symmetric 60deg 16:9 projection matches the frustum golden",
                matNear(
                    sym,
                    doubleArrayOf(
                        0.974278579257, 0.0, 0.0, 0.0,
                        0.0, 1.73205080757, 0.0, 0.0,
                        0.0, 0.0, -1.002002002, -0.2002002002,
                        0.0, 0.0, -1.0, 0.0,
                    ),
                ),
            )
            // The same frustum through fovToProjection directly: the
            // symmetric helper must agree with the asymmetric path.
            val symViaFov = XrCameraRig.fovToProjection(
                angleLeft = -kotlin.math.atan(kotlin.math.tan(Math.toRadians(30.0)) * 16.0 / 9.0),
                angleRight = kotlin.math.atan(kotlin.math.tan(Math.toRadians(30.0)) * 16.0 / 9.0),
                angleUp = Math.toRadians(30.0),
                angleDown = Math.toRadians(-30.0),
                near = 0.1,
                far = 100.0,
            )
            check(
                "xr rig: fovToProjection reproduces the symmetric 60deg frustum",
                matNear(sym, symViaFov),
            )
            // Asymmetric, centred: L-40 R40 U35 D-35, near 0.1, far 100.
            val asym = XrCameraRig.fovToProjection(
                Math.toRadians(-40.0), Math.toRadians(40.0),
                Math.toRadians(35.0), Math.toRadians(-35.0), 0.1, 100.0,
            )
            check(
                "xr rig: centred asymmetric frustum matches the golden (zero off-centre terms)",
                matNear(
                    asym,
                    doubleArrayOf(
                        1.19175359259, 0.0, 0.0, 0.0,
                        0.0, 1.42814800674, 0.0, 0.0,
                        0.0, 0.0, -1.002002002, -0.2002002002,
                        0.0, 0.0, -1.0, 0.0,
                    ),
                ),
            )
            // Asymmetric, off-centre: L-30 R50 U40 D-20 — the
            // off-centre terms [2] and [6] must be non-zero.
            val asymOff = XrCameraRig.fovToProjection(
                Math.toRadians(-30.0), Math.toRadians(50.0),
                Math.toRadians(40.0), Math.toRadians(-20.0), 0.1, 100.0,
            )
            check(
                "xr rig: off-centre asymmetric frustum matches the golden incl. off-centre terms",
                matNear(
                    asymOff,
                    doubleArrayOf(
                        1.13051587485, 0.0, 0.347296355334, 0.0,
                        0.0, 1.66241384432, 0.394930843635, 0.0,
                        0.0, 0.0, -1.002002002, -0.2002002002,
                        0.0, 0.0, -1.0, 0.0,
                    ),
                ),
            )
            // Clip-convention spot check on the symmetric matrix:
            // eye-space z = -near maps to NDC z -1, z = -far to +1.
            fun ndcZ(m: DoubleArray, z: Double): Double {
                val clipZ = m[10] * z + m[11]
                val clipW = m[14] * z
                return clipZ / clipW
            }
            check(
                "xr rig: projection maps near to NDC -1 and far to NDC +1 (OpenGL clip)",
                near(ndcZ(sym, -0.1), -1.0) && near(ndcZ(sym, -100.0), 1.0),
            )
            // Degenerate frustums are rejected, not rendered.
            check(
                "xr rig: non-positive near, far <= near, and inverted angles are rejected",
                listOf(
                    { XrCameraRig.fovToProjection(-0.5, 0.5, 0.5, -0.5, 0.0, 100.0) },
                    { XrCameraRig.fovToProjection(-0.5, 0.5, 0.5, -0.5, 0.1, 0.1) },
                    { XrCameraRig.fovToProjection(0.5, -0.5, 0.5, -0.5, 0.1, 100.0) },
                    { XrCameraRig.fovToProjection(-0.5, 0.5, -0.5, 0.5, 0.1, 100.0) },
                    { XrCameraRig.symmetricProjection(0.0, 16.0 / 9.0, 0.1, 100.0) },
                    { XrCameraRig.symmetricProjection(60.0, 0.0, 0.1, 100.0) },
                ).all {
                    try {
                        it()
                        false
                    } catch (_: IllegalArgumentException) {
                        true
                    }
                },
            )

            // ---- Session state machine: the full legal/illegal edge table ----
            // Drive a fresh controller into each state, then try every
            // transition and require exactly the legal ones to succeed.
            fun driveTo(state: XrSessionState): XrSessionController {
                val c = XrSessionController()
                when (state) {
                    XrSessionState.IDLE -> Unit
                    XrSessionState.PROBING -> c.beginProbe()
                    XrSessionState.READY -> {
                        c.beginProbe()
                        c.probeSucceeded()
                    }
                    XrSessionState.SESSION_RUNNING -> {
                        c.beginProbe()
                        c.probeSucceeded()
                        c.startSession()
                    }
                    XrSessionState.SESSION_STOPPED -> {
                        c.beginProbe()
                        c.probeSucceeded()
                        c.startSession()
                        c.stopSession()
                    }
                    XrSessionState.NO_RUNTIME -> {
                        c.beginProbe()
                        c.probeFailed()
                    }
                    XrSessionState.ERROR -> c.fail()
                }
                check("xr session: driveTo lands in $state", c.state == state)
                return c
            }
            fun tryEdge(c: XrSessionController, name: String): Boolean = try {
                when (name) {
                    "beginProbe" -> c.beginProbe()
                    "probeSucceeded" -> c.probeSucceeded()
                    "probeFailed" -> c.probeFailed()
                    "startSession" -> c.startSession()
                    "stopSession" -> c.stopSession()
                    "reset" -> c.reset()
                    else -> error("unknown edge $name")
                }
                true
            } catch (_: IllegalStateException) {
                false
            }
            val legalEdges: Map<XrSessionState, Set<String>> = mapOf(
                XrSessionState.IDLE to setOf("beginProbe"),
                XrSessionState.PROBING to setOf("probeSucceeded", "probeFailed"),
                XrSessionState.READY to setOf("startSession"),
                XrSessionState.SESSION_RUNNING to setOf("stopSession"),
                XrSessionState.SESSION_STOPPED to setOf("reset"),
                XrSessionState.NO_RUNTIME to setOf("reset"),
                // Cycle 72: the trunk landed the recovery edge — reset
                // from ERROR returns to IDLE (O-XR-1 closed).
                XrSessionState.ERROR to setOf("reset"),
            )
            val allEdges = listOf(
                "beginProbe", "probeSucceeded", "probeFailed",
                "startSession", "stopSession", "reset",
            )
            var edgesOk = true
            for ((state, legal) in legalEdges) {
                for (edge in allEdges) {
                    val c = driveTo(state)
                    val ok = tryEdge(c, edge)
                    val expected = edge in legal
                    if (ok != expected) edgesOk = false
                    // A legal edge must land in the state §9 names.
                    if (expected) {
                        val landed = when (edge) {
                            "beginProbe" -> XrSessionState.PROBING
                            "probeSucceeded" -> XrSessionState.READY
                            "probeFailed" -> XrSessionState.NO_RUNTIME
                            "startSession" -> XrSessionState.SESSION_RUNNING
                            "stopSession" -> XrSessionState.SESSION_STOPPED
                            "reset" -> XrSessionState.IDLE
                            else -> error("unknown edge $edge")
                        }
                        if (c.state != landed) edgesOk = false
                    } else if (c.state != state) {
                        // An illegal edge must not move the machine.
                        edgesOk = false
                    }
                }
            }
            check(
                "xr session: every legal edge succeeds to the named state and every illegal edge throws without moving",
                edgesOk,
            )
            // The happy path end to end, then reset back to IDLE.
            val happy = XrSessionController()
            happy.beginProbe()
            happy.probeSucceeded()
            happy.startSession()
            happy.stopSession()
            happy.reset()
            check(
                "xr session: IDLE->PROBING->READY->RUNNING->STOPPED->IDLE completes and resets",
                happy.state == XrSessionState.IDLE,
            )
            // The probe-failure path: PROBING -> NO_RUNTIME -> IDLE.
            val noRuntime = XrSessionController()
            noRuntime.beginProbe()
            noRuntime.probeFailed()
            val noRuntimeTerminal = noRuntime.state == XrSessionState.NO_RUNTIME
            noRuntime.reset()
            check(
                "xr session: PROBING->NO_RUNTIME is the probe-failure terminal and reset returns to IDLE",
                noRuntimeTerminal && noRuntime.state == XrSessionState.IDLE,
            )
            // ERROR is reachable from any state, including mid-session
            // and from IDLE; fail() from ERROR stays in ERROR.
            val errorFromIdle = XrSessionController().also { it.fail() }
            val errorFromRunning = XrSessionController().also {
                it.beginProbe()
                it.probeSucceeded()
                it.startSession()
                it.fail()
            }
            errorFromIdle.fail()
            check(
                "xr session: fail() reaches ERROR from IDLE and from RUNNING, and stays in ERROR",
                errorFromIdle.state == XrSessionState.ERROR &&
                    errorFromRunning.state == XrSessionState.ERROR,
            )
            // ERROR is recoverable in the landed trunk: reset from
            // ERROR returns to IDLE (O-XR-1 closed cycle 72 — the
            // trunk's reset() allows ERROR; §9's text alone gave it no
            // outgoing edge, and the trunk's implementation governs).
            check(
                "xr session: reset from ERROR returns to IDLE (trunk recovery edge, cycle 72)",
                run {
                    errorFromIdle.reset()
                    errorFromIdle.state == XrSessionState.IDLE
                },
            )

            // ---- Runtime probe: the shipped stub is the honest degrade ----
            val probeResult = NoRuntimeXrProbe.probe()
            check(
                "xr probe: shipped probe returns Absent with the oracle's line and a null XrResult (no native probe ran)",
                probeResult is XrProbeResult.Absent &&
                    probeResult.reason == "No XR runtime found on this device" &&
                    probeResult.xrResult == null,
            )
            // The three result shapes are distinct values, not aliases.
            val present = XrProbeResult.Present("Test Runtime 1.0")
            val absentWithCode = XrProbeResult.Absent("No runtime", -1000)
            val loaderMissing = XrProbeResult.LoaderMissing("openxr_loader missing")
            check(
                "xr probe: Present / Absent / LoaderMissing are distinct shapes with their payloads intact",
                present.runtimeName == "Test Runtime 1.0" &&
                    absentWithCode.xrResult == -1000 &&
                    loaderMissing.reason == "openxr_loader missing" &&
                    present != absentWithCode && absentWithCode != loaderMissing,
            )
            // The seam owns no native handle: constructing the rig and
            // the controller loads nothing and touches no device.
            check(
                "xr seam: rig + controller construct with no native handle and no device touch",
                XrSessionController().state == XrSessionState.IDLE &&
                    XrCameraRig.DEFAULT_IPD_METRES == 0.064,
            )
        }
        runMirrorCycle71XrChecks()

        // ---- Mirror cycle 72: XR seam re-verification vs landed trunk 94a86e5 ----
        fun runMirrorCycle72XrChecks() {
            fun near(a: Double, b: Double, eps: Double = 1e-9) = kotlin.math.abs(a - b) <= eps
            fun vecNear(a: XrVec3, b: XrVec3) = near(a.x, b.x) && near(a.y, b.y) && near(a.z, b.z)
            val s = kotlin.math.sin(Math.PI / 4)
            val head = XrVec3(10.0, 20.0, 1.7)
            // 90° pitch (about Y, q=(0,s,0,s)) — the trunk suite has NO
            // pitch test; these are the cycle-71 parity-spec goldens,
            // head (10,20,1.7), IPD 0.064: forward +X→(0,0,−1) (straight
            // down), up +Z→(1,0,0), right +Y unchanged.
            val pitch90 = XrQuat(0.0, s, 0.0, s)
            val (leftPitch, rightPitch) = XrCameraRig.eyeViews(head, pitch90)
            check(
                "xr rig c72: 90deg pitch per-eye triples match the parity goldens (down-look, up +X)",
                vecNear(leftPitch.eye, XrVec3(10.0, 19.968, 1.7)) &&
                    vecNear(leftPitch.target, XrVec3(10.0, 19.968, 0.7)) &&
                    vecNear(leftPitch.up, XrVec3(1.0, 0.0, 0.0)) &&
                    vecNear(rightPitch.eye, XrVec3(10.0, 20.032, 1.7)) &&
                    vecNear(rightPitch.target, XrVec3(10.0, 20.032, 0.7)) &&
                    vecNear(rightPitch.up, XrVec3(1.0, 0.0, 0.0)),
            )
            // 90° roll (about X, q=(s,0,0,s)) — forward +X unchanged,
            // up +Z→(0,−1,0), right +Y→(0,0,1): the IPD split runs
            // along +Z, so the eyes differ in z, not y.
            val roll90 = XrQuat(s, 0.0, 0.0, s)
            val (leftRoll, rightRoll) = XrCameraRig.eyeViews(head, roll90)
            check(
                "xr rig c72: 90deg roll per-eye triples match the parity goldens (IPD split along +Z)",
                vecNear(leftRoll.eye, XrVec3(10.0, 20.0, 1.668)) &&
                    vecNear(leftRoll.target, XrVec3(11.0, 20.0, 1.668)) &&
                    vecNear(leftRoll.up, XrVec3(0.0, -1.0, 0.0)) &&
                    vecNear(rightRoll.eye, XrVec3(10.0, 20.0, 1.732)) &&
                    vecNear(rightRoll.target, XrVec3(11.0, 20.0, 1.732)) &&
                    vecNear(rightRoll.up, XrVec3(0.0, -1.0, 0.0)),
            )
            // Quaternion normalisation (trunk behaviour, cycle 72):
            // a scaled quaternion rotates like the unit one, and a
            // zero-norm quaternion is the identity, not a crash.
            // Without normalisation a scaled yaw gives (-3, 4, 0) for
            // +X — not a rotation at all.
            val identity = XrQuat(0.0, 0.0, 0.0, 1.0)
            val yaw90 = XrQuat(0.0, 0.0, s, s)
            check(
                "xr rig c72: non-unit quaternion rotates like the unit one; zero-norm is the identity",
                vecNear(
                    XrCameraRig.rotate(XrQuat(0.0, 0.0, 0.0, 2.0), XrVec3(1.0, 0.0, 0.0)),
                    XrVec3(1.0, 0.0, 0.0),
                ) &&
                    vecNear(
                        XrCameraRig.rotate(XrQuat(0.0, 0.0, 2.0 * s, 2.0 * s), XrVec3(1.0, 0.0, 0.0)),
                        XrVec3(0.0, 1.0, 0.0),
                    ) &&
                    vecNear(
                        XrCameraRig.rotate(XrQuat(0.0, 0.0, 0.0, 0.0), XrVec3(1.0, 2.0, 3.0)),
                        XrVec3(1.0, 2.0, 3.0),
                    ) &&
                    XrCameraRig.eyeViews(
                        XrVec3(0.0, 0.0, 0.0), XrQuat(0.0, 0.0, 0.0, 2.0),
                    ) == XrCameraRig.eyeViews(XrVec3(0.0, 0.0, 0.0), identity) &&
                    XrCameraRig.eyeViews(
                        XrVec3(0.0, 0.0, 0.0), XrQuat(0.0, 0.0, 0.0, 0.0),
                    ) == XrCameraRig.eyeViews(XrVec3(0.0, 0.0, 0.0), identity),
            )
            // flatEyeViews shares ONE instance between the pair — the
            // trunk's shape (view to view), kept matching, not fixed.
            val (flatLeft, flatRight) = XrCameraRig.flatEyeViews(
                XrVec3(5.0, 6.0, 7.0), XrVec3(5.0, 6.0, 6.0), XrVec3(0.0, 0.0, 1.0),
            )
            check(
                "xr rig c72: flatEyeViews returns the trunk's shared-instance pair (left === right)",
                flatLeft === flatRight &&
                    flatLeft == XrEyeView(XrVec3(5.0, 6.0, 7.0), XrVec3(5.0, 6.0, 6.0), XrVec3(0.0, 0.0, 1.0)),
            )
            // project(): the trunk's helper, added cycle 72. Symmetric
            // 90°, aspect 1, near 0.1, far 100 — near → NDC −1, far →
            // +1, and the centre ray's depth is nonlinear (0.8018…).
            val sym90 = XrCameraRig.symmetricProjection(90.0, 1.0, 0.1, 100.0)
            check(
                "xr rig c72: project maps near to NDC -1, far to +1, centre depth is the nonlinear 0.8018 golden",
                near(XrCameraRig.project(sym90, 0.0, 0.0, -0.1)[2], -1.0) &&
                    near(XrCameraRig.project(sym90, 0.0, 0.0, -100.0)[2], 1.0) &&
                    near(XrCameraRig.project(sym90, 0.0, 0.0, -1.0)[2], 0.8018018018018018) &&
                    near(XrCameraRig.project(sym90, 0.0, 0.0, -1.0)[0], 0.0) &&
                    near(XrCameraRig.project(sym90, 0.0, 0.0, -1.0)[1], 0.0),
            )
            // project() through the asymmetric golden: L −30°, R +20°,
            // U/D ±45°, near 0.1, far 100 — the off-centre term is real
            // and the four near-plane edges land on NDC ±1.
            val asym = XrCameraRig.fovToProjection(
                Math.toRadians(-30.0), Math.toRadians(20.0),
                Math.toRadians(45.0), Math.toRadians(-45.0),
                0.1, 100.0,
            )
            val nearPlane = 0.1
            check(
                "xr rig c72: project maps the asymmetric frustum's near edges to NDC edges (m[2] golden)",
                near(asym[2], -0.2266815969056775) &&
                    near(
                        XrCameraRig.project(
                            asym, nearPlane * kotlin.math.tan(Math.toRadians(-30.0)), 0.0, -nearPlane,
                        )[0],
                        -1.0,
                    ) &&
                    near(
                        XrCameraRig.project(
                            asym, nearPlane * kotlin.math.tan(Math.toRadians(20.0)), 0.0, -nearPlane,
                        )[0],
                        1.0,
                    ) &&
                    near(
                        XrCameraRig.project(
                            asym, 0.0, nearPlane * kotlin.math.tan(Math.toRadians(45.0)), -nearPlane,
                        )[1],
                        1.0,
                    ) &&
                    near(
                        XrCameraRig.project(
                            asym, 0.0, nearPlane * kotlin.math.tan(Math.toRadians(-45.0)), -nearPlane,
                        )[1],
                        -1.0,
                    ),
            )
            // The trunk's recovery edge, exercised from mid-session:
            // fail() from RUNNING → ERROR, reset → IDLE, probe again.
            val recovered = XrSessionController().also {
                it.beginProbe()
                it.probeSucceeded()
                it.startSession()
                it.fail()
            }
            val wasError = recovered.state == XrSessionState.ERROR
            recovered.reset()
            val canProbeAgain = run {
                recovered.beginProbe()
                recovered.state == XrSessionState.PROBING
            }
            check(
                "xr session c72: fail from RUNNING latches ERROR and reset returns to IDLE, ready to probe again",
                wasError && canProbeAgain,
            )
            // Non-finite inputs are rejected, not silently rendered.
            check(
                "xr rig c72: non-finite head pose, flat camera, FOV, and quaternion are rejected",
                listOf(
                    { XrCameraRig.eyeViews(XrVec3(0.0, Double.NaN, 0.0), identity) },
                    { XrCameraRig.eyeViews(XrVec3(0.0, 0.0, 0.0), XrQuat(0.0, 0.0, 0.0, Double.NaN)) },
                    {
                        XrCameraRig.flatEyeViews(
                            XrVec3(0.0, 0.0, Double.NaN), XrVec3(0.0, 0.0, 0.0), XrVec3(0.0, 0.0, 1.0),
                        )
                    },
                    { XrCameraRig.fovToProjection(Double.NaN, 0.5, 0.5, -0.5, 0.1, 100.0) },
                    { XrCameraRig.fovToProjection(-0.5, 0.5, 0.5, -0.5, Double.NaN, 100.0) },
                    { XrCameraRig.rotate(XrQuat(0.0, 0.0, 0.0, 1.0), XrVec3(Double.NaN, 0.0, 0.0)) },
                ).all {
                    try {
                        it()
                        false
                    } catch (_: IllegalArgumentException) {
                        true
                    }
                },
            )
            // project() rejects a zero w (a point on the eye plane)
            // and a matrix that is not 16 long.
            check(
                "xr rig c72: project rejects w == 0 and a non-16 matrix",
                listOf(
                    { XrCameraRig.project(sym90, 0.0, 0.0, 0.0) },
                    { XrCameraRig.project(DoubleArray(15), 0.0, 0.0, -1.0) },
                ).all {
                    try {
                        it()
                        false
                    } catch (_: IllegalArgumentException) {
                        true
                    }
                },
            )
        }
        runMirrorCycle72XrChecks()

        fun runMirrorCycle73Checks() {
            // ---- U-32 adapter vs the Android landing (remote main cb2c91d2) ----
            val offer = VoiceEngineTranslation.offerOptions()
            check(
                "voice c73: offer options are the pinned shape (no ICE restart, no restrict-to-stable, VAD on)",
                !offer.iceRestart && !offer.restrictToStableOrHaveLocalOffer && offer.voiceActivityDetection,
            )
            val dcInit = VoiceEngineTranslation.dataChannelInit()
            check(
                "voice c73: data-channel init is ordered, unnegotiated, no retransmit caps (the Android SLData shape)",
                dcInit.ordered && !dcInit.negotiated && dcInit.maxRetransmits == -1 &&
                    dcInit.maxPacketLifeTime == -1 && dcInit.id == -1,
            )
            val defaultPlan = VoiceApmConfig.fromSettings(VoiceProcessingSettings.DEFAULT)
            check(
                "voice c73: DEFAULT settings give the same four APM booleans the Android adapter puts in its MediaConstraints (EC/AGC/NS on, high-pass on)",
                defaultPlan.echoCancellerEnabled && defaultPlan.gainController2Enabled &&
                    defaultPlan.noiseSuppressionEnabled && defaultPlan.highPassFilterEnabled,
            )
            val offPlan = VoiceApmConfig.fromSettings(
                VoiceProcessingSettings(
                    echoCancellation = false,
                    automaticGainControl = false,
                    noiseSuppressionLevel = VoiceProcessingSettings.NS_NONE,
                ),
            )
            check(
                "voice c73: processing fully off still keeps the high-pass on, matching the Android constraint set",
                !offPlan.echoCancellerEnabled && !offPlan.gainController2Enabled &&
                    !offPlan.noiseSuppressionEnabled && offPlan.highPassFilterEnabled,
            )

            // ---- Diagnostics mirror (Android AutoBugReporter / BugReportModels) ----
            LpLog.buffer.clear()
            try {
                BugReports.recordBreadcrumb("session", "Connection state -> CONNECTED")
                check(
                    "diag c73: recordBreadcrumb lands a [category] line in the log buffer (the report's log tail)",
                    LpLog.buffer.tail().any { it == "[session] Connection state -> CONNECTED" },
                )
                BugReports.recordBreadcrumb("login", "login failed password=hunter2")
                check(
                    "diag c73: breadcrumb text is redacted before it reaches the buffer",
                    LpLog.buffer.tail().none { it.contains("hunter2") } &&
                        LpLog.buffer.tail().any { it.contains("password=REDACTED") },
                )
                BugReports.recordBreadcrumb("long", "y".repeat(500))
                check(
                    "diag c73: a breadcrumb longer than 240 chars is capped at 240",
                    LpLog.buffer.tail().any { it.startsWith("[long] ") && it.length == 240 },
                )
            } finally {
                LpLog.buffer.clear()
            }
            val tmpDir = java.nio.file.Files.createTempDirectory("bug-reports-c73").toFile()
            val savedDir = BugReports.reportsDir
            val savedLogFile = AppLog.file
            try {
                BugReports.reportsDir = File(tmpDir, "bug-reports")
                val stub = StubBugReportHttp()
                val offConfig = AppConfig(bugReportsOn = false, bugReportEndpoint = "http://collector.test/report")
                BugReports.configure(stub, offConfig)
                AppLog.file = File(tmpDir, "linkpoint-pc.log")
                BugReports.capture(BugReportKind.CRASH, "c73 crash")
                BugReports.capture(BugReportKind.ERROR, "c73 error")
                check(
                    "diag c73: pendingCrashCount counts only CRASH-kind queued reports",
                    BugReports.pendingCrashCount() == 1 && BugReports.pendingCount() == 2,
                )
                check(
                    "diag c73: a forced flush clears the pending-crash count",
                    kotlinx.coroutines.runBlocking { BugReports.flushNow(force = true) } == 2 &&
                        BugReports.pendingCrashCount() == 0,
                )
            } finally {
                BugReports.reportsDir = savedDir
                AppLog.file = savedLogFile
                LpLog.buffer.clear()
                tmpDir.deleteRecursively()
            }

            // ---- XR step 2: head-tracker math (Android OpenXrSessionManager) ----
            val s = kotlin.math.sin(Math.PI / 4)
            val yaw90 = XrQuat(0.0, 0.0, s, s)
            val (yaw, pitch) = XrHeadTracker.yawPitchDeg(yaw90)
            check(
                "xr c73: 90deg yaw about Z reads yaw 90, pitch 0 (the Android onSensorChanged derivation)",
                kotlin.math.abs(yaw - 90.0) < 1e-9 && kotlin.math.abs(pitch) < 1e-9,
            )
            val pitch90 = XrQuat(0.0, s, 0.0, s)
            val (yaw2, pitch2) = XrHeadTracker.yawPitchDeg(pitch90)
            check(
                "xr c73: 90deg pitch about Y reads pitch 90 (yaw is undefined at the pole — Android float gives 0, bridge double gives 180; either singular value is accepted)",
                // Pitch tolerance is 1e-4, not 1e-9: asin() near ±1
                // amplifies a 1-ulp input error (2·sin²(π/4) is
                // 0.9999999999999998, not 1) into ~1.2e-6 degrees.
                // The error is deterministic IEEE arithmetic, not
                // flakiness — the same input gives the same output on
                // any JVM.
                kotlin.math.abs(pitch2 - 90.0) < 1e-4 &&
                    (kotlin.math.abs(yaw2) < 1e-9 || kotlin.math.abs(kotlin.math.abs(yaw2) - 180.0) < 1e-9),
            )
            check(
                "xr c73: identity delta reads yaw 0, pitch 0",
                XrHeadTracker.yawPitchDeg(XrQuat(0.0, 0.0, 0.0, 1.0)) == (0.0 to 0.0),
            )
            val delta = XrHeadTracker.deltaQuat(XrHeadTracker.recenterQuat(yaw90), yaw90)
            check(
                "xr c73: recenter makes the live delta the identity",
                kotlin.math.abs(delta.x) < 1e-9 && kotlin.math.abs(delta.y) < 1e-9 &&
                    kotlin.math.abs(delta.z) < 1e-9 && kotlin.math.abs(delta.w - 1.0) < 1e-9,
            )
            val scaled = XrQuat(0.0, 0.0, 2 * s, 2 * s)
            val deltaScaled = XrHeadTracker.deltaQuat(XrHeadTracker.recenterQuat(scaled), scaled)
            check(
                "xr c73: a scaled raw pose still recenters to the identity (the delta normalises)",
                kotlin.math.abs(deltaScaled.x) < 1e-9 && kotlin.math.abs(deltaScaled.y) < 1e-9 &&
                    kotlin.math.abs(deltaScaled.z) < 1e-9 && kotlin.math.abs(deltaScaled.w - 1.0) < 1e-9,
            )
            check(
                "xr c73: yawPitchDeg rejects a non-finite quaternion",
                try {
                    XrHeadTracker.yawPitchDeg(XrQuat(Double.NaN, 0.0, 0.0, 1.0))
                    false
                } catch (_: IllegalArgumentException) {
                    true
                },
            )
        }
        runMirrorCycle73Checks()

        fun runMirrorCycle74SlurlChecks() {
            // ---- SLurl parsing vs the Android landing (remote main 9fc18230) ----
            // ToolsTest.slurlParserDecodesSchemesEncodedNamesAndHopGridHosts, ported 1:1.
            val sl = PcSlurlParser.parse("secondlife://Welcome%20Hub/100/200/35")!!
            check("slurl c74: secondlife:// decodes region + coords", sl.region == "Welcome Hub" && sl.x == 100 && sl.y == 200 && sl.z == 35)
            check("slurl c74: secondlife:// carries no grid host", sl.gridHost == null)
            check("slurl c74: destination round-trips to a login start URI", sl.toStartLocationUri() == "uri:Welcome Hub&100&200&35")
            val legacySl = PcSlurlParser.parse("sl://St.%20Martin%27s/64/32/28")!!
            check("slurl c74: sl:// decodes an apostrophe region", legacySl.region == "St. Martin's" && legacySl.x == 64 && legacySl.y == 32 && legacySl.z == 28)
            val appTp = PcSlurlParser.parse("secondlife:///app/teleport/Sandbox%20Cordova/42/88/30")!!
            check("slurl c74: secondlife:///app/teleport/ resolves", appTp.region == "Sandbox Cordova" && appTp.x == 42 && appTp.y == 88 && appTp.z == 30)
            val webMap = PcSlurlParser.parse("https://maps.secondlife.com/secondlife/Bay%20City%20-%20Morton/128/64/25?title=Bay")!!
            check("slurl c74: maps.secondlife.com link resolves, query stripped", webMap.region == "Bay City - Morton" && webMap.x == 128 && webMap.y == 64 && webMap.z == 25)
            val hop = PcSlurlParser.parse("hop://grid.osgrid.org:8002/Wright%20Plaza/128/128/24")!!
            check("slurl c74: hop:// carries the grid host", hop.region == "Wright Plaza" && hop.gridHost == "grid.osgrid.org:8002")
            check("slurl c74: hop grid host maps to the osgrid key", PcSlurlParser.matchKnownGridKey(hop.gridHost) == "osgrid")
            check("slurl c74: hop destination round-trips to a login start URI", hop.toStartLocationUri() == "uri:Wright Plaza&128&128&24")
            // ToolsTest.slurlParserClampsCoordinatesAndFallsBackToPlainRegions, ported 1:1.
            val high = PcSlurlParser.parse("secondlife://Ahern/300/999/5000")!!
            check("slurl c74: coordinates clamp to 255/255/4095", high.x == 255 && high.y == 255 && high.z == 4095)
            check("slurl c74: clamped destination round-trips", high.toStartLocationUri() == "uri:Ahern&255&255&4095")
            val low = PcSlurlParser.parse("Ahern/-15/-1/-200")!!
            check("slurl c74: negative coordinates clamp to 0", low.x == 0 && low.y == 0 && low.z == 0)
            val coordString = PcSlurlParser.parse("Welcome%20Hub/90/180/45")!!
            check("slurl c74: Region/x/y/z coordinate string parses", coordString.region == "Welcome Hub" && coordString.x == 90 && coordString.y == 180 && coordString.z == 45)
            val plain = PcSlurlParser.parse("  Ahern  ")!!
            check("slurl c74: plain region falls back to 128/128/30", plain.region == "Ahern" && plain.x == 128 && plain.y == 128 && plain.z == 30)
            check("slurl c74: parseUrl rejects plain region names", PcSlurlParser.parseUrl("Ahern") == null && PcSlurlParser.parseUrl("Ahern/128/128/30") == null)
            // ToolsTest.slurlParserRejectsNonLocationLinksAndMalformedInputs, ported 1:1.
            check(
                "slurl c74: non-location links and malformed inputs are all rejected",
                PcSlurlParser.parse("") == null &&
                    PcSlurlParser.parse("   ") == null &&
                    PcSlurlParser.parse("secondlife:///app/agent/1234/about") == null &&
                    PcSlurlParser.parse("sl:///app/chat/0/hello") == null &&
                    PcSlurlParser.parse("hop://grid.osgrid.org:8002/") == null &&
                    PcSlurlParser.parse("hop:///Region/128/128/30") == null &&
                    PcSlurlParser.parse("https://example.com/secondlife/Ahern/128/128/30") == null &&
                    PcSlurlParser.parse("https://evil.example/?next=maps.secondlife.com/secondlife/Ahern") == null &&
                    PcSlurlParser.parse("javascript:alert(1)") == null &&
                    PcSlurlParser.parse("Ahern/notacoord") == null &&
                    PcSlurlParser.parse("Ahern/1/2/3/4") == null &&
                    PcSlurlParser.parse("<script>") == null,
            )
            // ToolsTest.slurlStartUriRoundTripsThroughNormalizeStartWithoutChangingPresets, ported 1:1.
            check("slurl c74: normalizeStart leaves home/last presets alone", LoginClient.normalizeStart("home") == "home" && LoginClient.normalizeStart("last") == "last")
            val parsed = PcSlurlParser.parse("hop://login.kitely.com:8002/Kitely%20Welcome%20Center/127.6/64.2")!!
            check("slurl c74: fractional hop coords round to integers", parsed.region == "Kitely Welcome Center" && parsed.x == 128 && parsed.y == 64 && parsed.z == 30)
            check("slurl c74: kitely hop host maps to the kitely key", PcSlurlParser.matchKnownGridKey(parsed.gridHost) == "kitely")
            val startUri = parsed.toStartLocationUri()
            check("slurl c74: start URI is stable through normalizeStart", startUri == "uri:Kitely Welcome Center&128&64&30" && LoginClient.normalizeStart(startUri) == startUri)
            check("slurl c74: start URI re-parses to the same destination", PcSlurlParser.parse(startUri) == parsed.copy(gridHost = null))
            // ---- Bridge login start resolution (the cycle-1 defect, fixed) ----
            check("slurl c74: LAST resolves to last", resolvePcLoginStart(PcStartMode.LAST, "") == "last")
            check("slurl c74: HOME resolves to home", resolvePcLoginStart(PcStartMode.HOME, "") == "home")
            check("slurl c74: CUSTOM region resolves to a uri: start", resolvePcLoginStart(PcStartMode.CUSTOM, "Ahern") == "uri:Ahern&128&128&30")
            check("slurl c74: CUSTOM SLurl resolves to its uri: start", resolvePcLoginStart(PcStartMode.CUSTOM, "secondlife://Ahern/10/20/30") == "uri:Ahern&10&20&30")
            check(
                "slurl c74: CUSTOM invalid input resolves to null (no login attempted)",
                resolvePcLoginStart(PcStartMode.CUSTOM, "Ahern/notacoord") == null &&
                    resolvePcLoginStart(PcStartMode.CUSTOM, "") == null &&
                    resolvePcLoginStart(PcStartMode.CUSTOM, "https://example.com/secondlife/Ahern") == null,
            )
            check(
                "slurl c74: stored start values map back to modes",
                startModeForStored("last") == PcStartMode.LAST && startModeForStored("home") == PcStartMode.HOME &&
                    startModeForStored("uri:Ahern&1&2&3") == PcStartMode.CUSTOM && startModeForStored("bogus") == PcStartMode.LAST,
            )
            check(
                "slurl c74: combo labels map back to modes",
                startModeForSelection("Last location") == PcStartMode.LAST && startModeForSelection("Home") == PcStartMode.HOME &&
                    startModeForSelection("Custom region or SLurl") == PcStartMode.CUSTOM && startModeForSelection(null) == PcStartMode.LAST,
            )
            // ---- External-SLurl grid switching (picker keys only) ----
            val pickerKeys = PICKER_GRIDS.map { it.key }.toSet()
            check("slurl c74: osgrid hop SLurl switches the picker to osgrid", pickerGridKeyForSlurl(hop, pickerKeys) == "osgrid")
            check("slurl c74: kitely hop SLurl does NOT switch the picker (no kitely entry)", pickerGridKeyForSlurl(parsed, pickerKeys) == null)
            val agniQualified = PcSlurlParser.parse("secondlife://login.agni.lindenlab.com/secondlife/Ahern/128/128/30")!!
            check("slurl c74: agni-qualified SLurl switches the picker to agni", pickerGridKeyForSlurl(agniQualified, pickerKeys) == "agni")
            check("slurl c74: aditi-qualified SLurl does NOT switch the picker (no aditi entry)", pickerGridKeyForSlurl(PcSlurlParser.parse("secondlife://util.aditi.lindenlab.com/secondlife/Ahern/128/128/30")!!, pickerKeys) == null)
            check("slurl c74: unqualified SLurl does not switch the grid", pickerGridKeyForSlurl(sl, pickerKeys) == null)
            // ---- AppConfig startLocation persistence ----
            val cfgProps = AppConfig(startLocation = "uri:Ahern&10&20&30").toProperties()
            check("slurl c74: startLocation persists through properties", AppConfig.fromProperties(cfgProps).startLocation == "uri:Ahern&10&20&30")
            val badProps = java.util.Properties().apply { setProperty("startLocation", "uri:Bad Region!&1&2") }
            check("slurl c74: invalid stored startLocation falls back to last", AppConfig.fromProperties(badProps).startLocation == "last")
            check("slurl c74: missing startLocation defaults to last", AppConfig.fromProperties(java.util.Properties()).startLocation == "last")
            // ---- Teleport target from a SLurl ----
            val target = TeleportPanel.slurlTeleportTarget("secondlife://Ahern/10/20/30")!!
            check("slurl c74: teleport target carries region + coords", target.region == "Ahern" && target.x == 10 && target.y == 20 && target.z == 30)
            check("slurl c74: teleport target label is Region (x, y, z)", target.toDisplayLabel() == "Ahern (10, 20, 30)")
            check(
                "slurl c74: teleport restart string re-parses to the same target",
                TeleportPanel.slurlTeleportTarget(target.toRestartString()) == target,
            )
            check(
                "slurl c74: teleport target rejects invalid input",
                TeleportPanel.slurlTeleportTarget("Ahern/notacoord") == null && TeleportPanel.slurlTeleportTarget("") == null,
            )
            check("slurl c74: SLurl destination label is Region (x, y, z)", TeleportPanel.slurlDestinationLabel(sl) == "Welcome Hub (100, 200, 35)")
        }
        fun runMirrorCycle77PaymentChecks() {
            // ---- Confirmed L$ payment modal vs the Android landing (remote main a5a82c21, Merge PR #3) ----
            // Wire numbers (message_template.msg): RequestPayPrice Low 161,
            // PayPriceReply Low 162, MoneyTransferRequest Low 311,
            // MoneyBalanceRequest Low 313.
            check("payment c77: RequestPayPrice is Low 161, PayPriceReply is Low 162",
                Msg.RequestPayPrice == (0xFFFF0000L or 161L).toInt() &&
                    Msg.PayPriceReply == (0xFFFF0000L or 162L).toInt())
            check("payment c77: MoneyTransferRequest is Low 311, MoneyBalanceRequest is Low 313",
                Msg.MoneyTransferRequest == (0xFFFF0000L or 311L).toInt() &&
                    Msg.MoneyBalanceRequest == (0xFFFF0000L or 313L).toInt())
            // ObjectPropertiesFamily is Medium 10 per the generated
            // message_template stubs — NOT the trunk PR #3's Medium 9
            // (Medium 9 is ObjectProperties). The bridge uses the base's
            // Medium 10 decode; the trunk's Medium-9 decode would never
            // fire on a real reply (same class as the 430/431 bug).
            check("payment c77: ObjectPropertiesFamily is Medium 10, not the trunk PR #3's Medium 9",
                Msg.ObjectPropertiesFamily == (0xFF00 or 10) &&
                    Messages.parse((0xFF00 or 9), ByteArray(0)) !is Incoming.ObjectPropertiesFamily)
            // RequestPayPrice body shape (trunk LindenPaymentTest): a
            // single ObjectData block containing ONLY ObjectID (16 bytes).
            // The base has no requestPayPrice builder yet — this pins the
            // shape the base follow-up must produce.
            val payObj = Uuid(1111L, 1L)
            check("payment c77: a PayPrice request body is one UUID, 16 bytes",
                WireWriter().uuid(payObj).toByteArray().size == 16 &&
                    WireReader(WireWriter().uuid(payObj).toByteArray()).uuid() == payObj)
            // BASE GAP, pinned honestly: the base has no PayPriceReply
            // decode, so a real reply body parses as Unhandled today.
            // The mapping below is implemented + verified; the wire
            // delivery is the U-20 base follow-up (see LindenPayment.kt).
            val replyBody = WireWriter().uuid(payObj).s32(PcObjectPayPrice.PAY_HIDE)
                .u8(4).s32(50).s32(100).s32(PcObjectPayPrice.PAY_HIDE).s32(PcObjectPayPrice.PAY_DEFAULT)
                .toByteArray()
            check("payment c77: a PayPriceReply body has NO base decode yet — it parses as Unhandled (base follow-up)",
                Messages.parse(Msg.PayPriceReply, replyBody) is Incoming.Unhandled)
            // Trunk LindenPaymentTest: vendor llSetPayPrice(PAY_HIDE,
            // [50, 100, PAY_HIDE, PAY_DEFAULT]) -> [50, 100, 20].
            val vendor = PcObjectPayPrice(payObj, PcObjectPayPrice.PAY_HIDE, listOf(50, 100, PcObjectPayPrice.PAY_HIDE, PcObjectPayPrice.PAY_DEFAULT))
            check("payment c77: vendor [50,100,HIDE,DEFAULT] resolves to [50,100,20], custom hidden",
                vendor.visiblePresetButtons == listOf(50, 100, 20) && !vendor.allowCustomAmount &&
                    vendor.suggestedCustomAmount == null && vendor.isPayable)
            // Trunk modal test: vendor llSetPayPrice(PAY_HIDE,
            // [75, PAY_HIDE, 150, PAY_DEFAULT]) -> [75, 150, 20].
            val vendor2 = PcObjectPayPrice(payObj, PcObjectPayPrice.PAY_HIDE, listOf(75, PcObjectPayPrice.PAY_HIDE, 150, PcObjectPayPrice.PAY_DEFAULT))
            check("payment c77: vendor [75,HIDE,150,DEFAULT] resolves to [75,150,20], custom hidden",
                PcLindenPayment.visiblePresetAmounts(false, vendor2) == listOf(75, 150, 20) &&
                    !PcLindenPayment.isCustomInputVisible(false, vendor2) &&
                    PcLindenPayment.initialCustomInput(false, vendor2) == "")
            // Trunk modal test: tip jar llSetPayPrice(25,
            // [25, 50, 100, 250]) -> presets + custom prefilled "25".
            val tipJar = PcObjectPayPrice(payObj, 25, listOf(25, 50, 100, 250))
            check("payment c77: tip jar [25,50,100,250] keeps presets, custom visible, prefilled 25",
                PcLindenPayment.visiblePresetAmounts(false, tipJar) == listOf(25, 50, 100, 250) &&
                    PcLindenPayment.isCustomInputVisible(false, tipJar) &&
                    PcLindenPayment.initialCustomInput(false, tipJar) == "25" && tipJar.isPayable)
            // Trunk core test: default prim, PAY_DEFAULT everywhere ->
            // [1, 5, 10, 20] + custom allowed, no suggested amount.
            val defaults = PcObjectPayPrice(payObj, PcObjectPayPrice.PAY_DEFAULT, List(4) { PcObjectPayPrice.PAY_DEFAULT })
            check("payment c77: default prim resolves to [1,5,10,20] with custom allowed",
                defaults.visiblePresetButtons == listOf(1, 5, 10, 20) && defaults.allowCustomAmount &&
                    defaults.suggestedCustomAmount == null && defaults.isPayable)
            // Trunk core test: locked object, PAY_HIDE everywhere ->
            // not payable at all.
            val locked = PcObjectPayPrice(payObj, PcObjectPayPrice.PAY_HIDE, List(4) { PcObjectPayPrice.PAY_HIDE })
            check("payment c77: locked object (all PAY_HIDE) has no presets, no custom, not payable",
                locked.visiblePresetButtons.isEmpty() && !locked.allowCustomAmount && !locked.isPayable &&
                    PcLindenPayment.evaluateDraft(null, "", 500, false, payObj, null, locked).validation ==
                    PcPaymentValidationResult.ObjectNotPayable)
            // Resident: standard [1, 5, 10, 20] + custom, initial "".
            check("payment c77: resident gets [1,5,10,20] + custom, initial empty",
                PcLindenPayment.visiblePresetAmounts(true, null) == listOf(1, 5, 10, 20) &&
                    PcLindenPayment.isCustomInputVisible(true, null) &&
                    PcLindenPayment.initialCustomInput(true, null) == "")
            // Before PayPriceReply arrives, object presets + custom stay
            // hidden (the trunk's loading state).
            check("payment c77: before PayPriceReply, object presets and custom input stay hidden",
                PcLindenPayment.visiblePresetAmounts(false, null).isEmpty() &&
                    !PcLindenPayment.isCustomInputVisible(false, null))
            // Validator parsing (trunk core test): non-positive,
            // decimals and overflow are null; whitespace trims.
            check("payment c77: parsePositiveAmount rejects empty/zero/negative/decimal/overflow",
                PcPaymentValidator.parsePositiveAmount("") == null &&
                    PcPaymentValidator.parsePositiveAmount("0") == null &&
                    PcPaymentValidator.parsePositiveAmount("-5") == null &&
                    PcPaymentValidator.parsePositiveAmount("12.5") == null &&
                    PcPaymentValidator.parsePositiveAmount("999999999999999") == null)
            check("payment c77: parsePositiveAmount accepts 1 and trims 250",
                PcPaymentValidator.parsePositiveAmount("1") == 1 &&
                    PcPaymentValidator.parsePositiveAmount(" 250 ") == 250)
            // Digits-only custom input, max 9 digits (trunk modal test).
            check("payment c77: sanitizeDigitsInput strips non-digits and caps at 9",
                PcLindenPayment.sanitizeDigitsInput("-12.5 L$") == "125" &&
                    PcLindenPayment.sanitizeDigitsInput("1234567890123") == "123456789")
            // Confirm gate (trunk modal test): empty draft cannot
            // advance or transmit; a valid preset in ENTRY can advance
            // but CANNOT transmit; only CONFIRM + valid transmits.
            val self = Uuid(2222L, 1L)
            val recipient = Uuid(2222L, 2L)
            val emptyEval = PcLindenPayment.evaluateDraft(null, "", 500, true, recipient, self, null)
            check("payment c77: empty draft is EmptyAmount and can neither advance nor transmit",
                emptyEval.validation == PcPaymentValidationResult.EmptyAmount &&
                    !PcLindenPayment.canAdvanceToConfirmation(PcPaymentStep.ENTRY, emptyEval.validation) &&
                    !PcLindenPayment.canTransmitMoneyTransfer(PcPaymentStep.CONFIRM, emptyEval.validation))
            val validEval = PcLindenPayment.evaluateDraft(50, "", 500, true, recipient, self, null)
            check("payment c77: valid preset advances ENTRY->CONFIRM but never transmits from ENTRY",
                validEval.validation == PcPaymentValidationResult.Valid(50) && !validEval.usingCustomInput &&
                    PcLindenPayment.canAdvanceToConfirmation(PcPaymentStep.ENTRY, validEval.validation) &&
                    !PcLindenPayment.canTransmitMoneyTransfer(PcPaymentStep.ENTRY, validEval.validation) &&
                    PcLindenPayment.canTransmitMoneyTransfer(PcPaymentStep.CONFIRM, validEval.validation))
            // Balance rejection (trunk modal test): zero is invalid,
            // 501 over a 500 balance is InsufficientBalance(500, 501)
            // with the L$ 500 figure in the message.
            val zeroEval = PcLindenPayment.evaluateDraft(null, "0", 500, true, recipient, self, null)
            check("payment c77: zero amount is InvalidAmount with a message, and cannot advance",
                zeroEval.validation == PcPaymentValidationResult.InvalidAmount &&
                    PcLindenPayment.validationMessage(zeroEval.validation) != null &&
                    !PcLindenPayment.canAdvanceToConfirmation(PcPaymentStep.ENTRY, zeroEval.validation))
            val overEval = PcLindenPayment.evaluateDraft(null, "501", 500, true, recipient, self, null)
            check("payment c77: 501 over a 500 balance is InsufficientBalance(500, 501) naming L$ 500",
                overEval.validation == PcPaymentValidationResult.InsufficientBalance(500, 501) &&
                    (PcLindenPayment.validationMessage(overEval.validation)?.contains("L$ 500") == true) &&
                    !PcLindenPayment.canTransmitMoneyTransfer(PcPaymentStep.CONFIRM, overEval.validation))
            // Rule order (load-bearing): self-transfer beats balance;
            // a fixed vendor's custom input is hidden but its preset
            // is valid; unknown balance blocks before the amount check.
            check("payment c77: self-transfer is rejected before any balance check",
                PcPaymentValidator.validate(10, rawInputEmpty = false, currentBalance = 500, isResident = true, targetId = self, selfId = self) ==
                    PcPaymentValidationResult.SelfTransferNotAllowed)
            val fixedVendor = PcObjectPayPrice(recipient, PcObjectPayPrice.PAY_HIDE, listOf(75, -1, -1, -1))
            check("payment c77: fixed vendor hides custom input but accepts its preset 75",
                PcPaymentValidator.validate(75, rawInputEmpty = false, currentBalance = 500, isResident = false, targetId = recipient, selfId = self, payPrice = fixedVendor, usingCustomInput = true) ==
                    PcPaymentValidationResult.CustomAmountHidden &&
                    PcPaymentValidator.validate(75, rawInputEmpty = false, currentBalance = 500, isResident = false, targetId = recipient, selfId = self, payPrice = fixedVendor, usingCustomInput = false) ==
                    PcPaymentValidationResult.Valid(75))
            check("payment c77: unknown balance blocks a valid amount as BalanceUnavailable",
                PcPaymentValidator.validate(10, rawInputEmpty = false, currentBalance = null, isResident = true, targetId = recipient, selfId = self) ==
                    PcPaymentValidationResult.BalanceUnavailable)
            // Description budget (trunk core test): 100 × U+1F48E
            // (400 UTF-8 bytes) truncates to 252 bytes on a code-point
            // boundary with no replacement character.
            val longEmoji = "💎".repeat(100)
            val sanitized = PcPaymentValidator.sanitizeDescription(longEmoji)
            check("payment c77: description truncates to 252 bytes on a code-point boundary, no U+FFFD",
                sanitized.toByteArray(Charsets.UTF_8).size == 252 && !sanitized.contains('\uFFFD'))
            check("payment c77: description keeps short text and drops to 254 bytes max",
                PcPaymentValidator.sanitizeDescription("hello") == "hello" &&
                    PcPaymentValidator.sanitizeDescription("x".repeat(300)).length == 254)
            // The validator's transaction codes are the base's
            // MoneyTransactionType codes — one source of truth, no drift.
            check("payment c77: TRANS_GIFT/TRANS_PAY_OBJECT equal the base MoneyTransactionType codes",
                PcPaymentValidator.TRANS_GIFT == MoneyTransactionType.GIFT.code &&
                    PcPaymentValidator.TRANS_PAY_OBJECT == MoneyTransactionType.PAY_OBJECT.code)
            // The send primitives the dialog calls: MoneyTransferRequest
            // packs SourceID/dest/flags/amount/type/description in
            // template order, reliable; MoneyBalanceRequest is agent +
            // session + null UUID, reliable; the object-properties
            // request is Medium 5, reliable.
            val agent = Uuid(3333L, 1L)
            val sessionId = Uuid(3333L, 2L)
            val req = Messages.moneyTransferRequest(agent, sessionId, recipient, 50, PcPaymentValidator.TRANS_GIFT, 0, "thanks")
            check("payment c77: moneyTransferRequest is Low 311, reliable, template field order",
                req.id == Msg.MoneyTransferRequest && req.reliable && run {
                    val r = WireReader(req.body)
                    r.uuid() == agent && r.uuid() == sessionId && r.uuid() == agent && r.uuid() == recipient &&
                        r.u8() == 0 && r.s32() == 50 && r.u8() == 0 && r.u8() == 0 &&
                        r.s32() == PcPaymentValidator.TRANS_GIFT && r.str1() == "thanks" && r.remaining == 0
                })
            val balReq = Messages.moneyBalanceRequest(agent, sessionId)
            check("payment c77: moneyBalanceRequest is Low 313, reliable",
                balReq.id == Msg.MoneyBalanceRequest && balReq.reliable)
            val propsReq = Messages.requestObjectPropertiesFamily(agent, sessionId, 0L, payObj)
            check("payment c77: requestObjectPropertiesFamily is Medium 5, reliable",
                propsReq.id == Msg.RequestObjectPropertiesFamily && propsReq.reliable)
            // The bridge-side sent log: newest first, capped at 100.
            val log = PcPaymentNoticeLog()
            repeat(105) { i ->
                log.record(PcPaymentNotice(i.toLong(), PcPaymentDirection.OUTGOING, PcPaymentStatus.SENT, recipient, "R", true, amount = i, timestampMs = i.toLong()))
            }
            val snap = log.snapshot()
            check("payment c77: sent-notice log keeps the newest 100, newest first",
                snap.size == 100 && snap.first().amount == 104 && snap.last().amount == 5)
        }
        fun runMirrorCycle78WorldInputChecks() {
            // ---- World HUD accessibility + input focus vs the Android landing (remote main 8c719052, Merge PR #17) ----
            // Key chords: serialize shape `vk:shift:ctrl:alt`, display labels Ctrl/Alt/Shift-prefixed.
            check("input c78: KeyChord W serializes as 87:0:0:0 and parses back",
                PcKeyChord(KeyEvent.VK_W).serialize() == "87:0:0:0" &&
                    PcKeyChord.parse("87:0:0:0") == PcKeyChord(KeyEvent.VK_W))
            check("input c78: KeyChord display labels are Ctrl+R and Shift+A",
                PcKeyChord(KeyEvent.VK_R, ctrl = true).displayLabel() == "Ctrl+R" &&
                    PcKeyChord(KeyEvent.VK_A, shift = true).displayLabel() == "Shift+A")
            check("input c78: KeyChord.parse rejects malformed chords",
                PcKeyChord.parse("87:0:0") == null && PcKeyChord.parse("xx:0:0:0") == null &&
                    PcKeyChord.parse("") == null)
            // SL defaults, by key meaning: W + Up forward, Shift+A strafe, Ctrl+R run, Enter chat, Esc reset camera.
            val def = PcInputConfig.DEFAULT
            check("input c78: defaults bind W + Up to Move Forward, Shift+A to Strafe Left",
                def.keyBindings[PcWorldAction.MOVE_FORWARD] ==
                    listOf(PcKeyChord(KeyEvent.VK_W), PcKeyChord(KeyEvent.VK_UP)) &&
                    def.keyBindings[PcWorldAction.STRAFE_LEFT]?.firstOrNull() ==
                    PcKeyChord(KeyEvent.VK_A, shift = true))
            check("input c78: defaults bind Ctrl+R to Toggle Run, Enter to Focus Chat, Esc to Reset Camera",
                def.keyBindings[PcWorldAction.TOGGLE_RUN] == listOf(PcKeyChord(KeyEvent.VK_R, ctrl = true)) &&
                    def.keyBindings[PcWorldAction.FOCUS_CHAT] == listOf(PcKeyChord(KeyEvent.VK_ENTER)) &&
                    def.keyBindings[PcWorldAction.RESET_CAMERA] == listOf(PcKeyChord(KeyEvent.VK_ESCAPE)))
            check("input c78: defaults bind Alt+arrows to orbit, Ctrl+= / Ctrl+- to zoom, Space to interact",
                def.keyBindings[PcWorldAction.ORBIT_LEFT] == listOf(PcKeyChord(KeyEvent.VK_LEFT, alt = true)) &&
                    def.keyBindings[PcWorldAction.ZOOM_IN] == listOf(PcKeyChord(KeyEvent.VK_EQUALS, ctrl = true)) &&
                    def.keyBindings[PcWorldAction.ZOOM_OUT] == listOf(PcKeyChord(KeyEvent.VK_MINUS, ctrl = true)) &&
                    def.keyBindings[PcWorldAction.INTERACT_RETICLE] == listOf(PcKeyChord(KeyEvent.VK_SPACE)))
            // Conflict detection + replacement: moving W to Turn Left takes it off Move Forward.
            check("input c78: W conflicts with Move Forward, and rebinding it moves it off",
                def.findKeyConflict(PcWorldAction.TURN_LEFT, PcKeyChord(KeyEvent.VK_W)) == PcWorldAction.MOVE_FORWARD &&
                    run {
                        val moved = def.withKeyBinding(PcWorldAction.TURN_LEFT, PcKeyChord(KeyEvent.VK_W))
                        moved.keyBindings[PcWorldAction.TURN_LEFT]?.contains(PcKeyChord(KeyEvent.VK_W)) == true &&
                            moved.keyBindings[PcWorldAction.MOVE_FORWARD]?.contains(PcKeyChord(KeyEvent.VK_W)) == false
                    })
            // Config serialize/parse round-trip + fail-safe clamps (Android's v=1 format, same keys).
            check("input c78: default config survives a serialize/parse round-trip exactly",
                PcInputConfig.parse(def.serialize()) == def)
            check("input c78: parse clamps deadzone/sensitivity/turnSpeed and ignores unknown keys",
                run {
                    val parsed = PcInputConfig.parse("v=1\ndeadzone=9\nsensitivity=0.01\nturnSpeed=99\nbogus_key=1\n")
                    parsed.stickDeadzone == 0.5f && parsed.lookSensitivity == 0.2f && parsed.turnSpeedRadPerSec == 5.0f
                })
            check("input c78: blank or garbage config parses to the defaults",
                PcInputConfig.parse(null) == PcInputConfig.DEFAULT &&
                    PcInputConfig.parse("nonsense without equals") == PcInputConfig.DEFAULT)
            // Stick shaping: below the deadzone is zero, full deflection is one, mid deflection is quadratic.
            check("input c78: shapeAxis zeroes below the deadzone and squares the mid deflection",
                PcInputConfig.shapeAxis(0.1f, 0.15f) == 0f &&
                    PcInputConfig.shapeAxis(1f, 0.15f) == 1f &&
                    kotlin.math.abs(PcInputConfig.shapeAxis(0.575f, 0.15f) - 0.25f) < 0.001f)
            // The four gates: world-active, text-focus, viewport-focus, overlay. Any gate off consumes nothing.
            // Viewport focus defaults FALSE (Trap T7) — the viewport must affirmatively gain focus first.
            val ctl = PcWorldInputController()
            check("input c78: a fresh controller consumes nothing until the viewport gains focus (T7)",
                !ctl.dispatchKeyDirect(KeyEvent.VK_W, true))
            ctl.worldActive = true
            ctl.viewportFocused = true
            check("input c78: W down drives Move Forward only while the world is active",
                !PcWorldInputController().dispatchKeyDirect(KeyEvent.VK_W, true) &&
                    ctl.dispatchKeyDirect(KeyEvent.VK_W, true) && ctl.axes.moveForward == 1f && ctl.axes.hasMotion)
            check("input c78: W up releases the held axis",
                ctl.dispatchKeyDirect(KeyEvent.VK_W, false) && ctl.axes.moveForward == 0f && !ctl.axes.hasMotion)
            ctl.viewportFocused = false
            check("input c78: losing viewport focus consumes nothing",
                !ctl.dispatchKeyDirect(KeyEvent.VK_W, true) && ctl.axes.moveForward == 0f)
            ctl.viewportFocused = true
            ctl.textInputFocused = true
            check("input c78: a focused text field consumes nothing (no WASD while typing)",
                !ctl.dispatchKeyDirect(KeyEvent.VK_W, true))
            ctl.textInputFocused = false
            ctl.overlayOpen = true
            check("input c78: an open overlay consumes nothing",
                !ctl.dispatchKeyDirect(KeyEvent.VK_W, true))
            ctl.overlayOpen = false
            check("input c78: losing viewport focus mid-hold clears the held axis",
                ctl.dispatchKeyDirect(KeyEvent.VK_W, true) && ctl.axes.moveForward == 1f &&
                    run { ctl.viewportFocused = false; ctl.axes.moveForward == 0f })
            ctl.viewportFocused = true
            // Exact-chord-first: Shift+A strafes before bare A turns.
            check("input c78: Shift+A strafes, bare A turns",
                ctl.dispatchKeyDirect(KeyEvent.VK_A, true, shift = true) && ctl.axes.moveStrafe == 1f &&
                    ctl.axes.turnYaw == 0f &&
                    run {
                        ctl.dispatchKeyDirect(KeyEvent.VK_A, false, shift = true)
                        ctl.dispatchKeyDirect(KeyEvent.VK_A, true) && ctl.axes.turnYaw == 1f &&
                            ctl.axes.moveStrafe == 0f
                    } && run { ctl.dispatchKeyDirect(KeyEvent.VK_A, false); ctl.axes.turnYaw == 0f })
            // One-shot actions fire once, never on repeat or release.
            val fired = ArrayList<PcWorldAction>()
            ctl.onAction = { fired += it }
            check("input c78: F fires Toggle Fly once — not on repeat, not on release",
                ctl.dispatchKeyDirect(KeyEvent.VK_F, true) && fired == listOf(PcWorldAction.TOGGLE_FLY) &&
                    ctl.dispatchKeyDirect(KeyEvent.VK_F, true, repeat = true) && fired.size == 1 &&
                    ctl.dispatchKeyDirect(KeyEvent.VK_F, false) && fired.size == 1)
            // Modifier-change release: holding W, then releasing Ctrl+W (a non-hold chord on the same key) frees it.
            val ctl2 = PcWorldInputController(
                PcInputConfig.DEFAULT.withKeyBinding(PcWorldAction.TOGGLE_FLY, PcKeyChord(KeyEvent.VK_W, ctrl = true)),
            )
            ctl2.worldActive = true
            ctl2.viewportFocused = true
            check("input c78: releasing Ctrl+W frees a W held by Move Forward (modifier-change rule)",
                ctl2.dispatchKeyDirect(KeyEvent.VK_W, true) && ctl2.axes.moveForward == 1f &&
                    ctl2.dispatchKeyDirect(KeyEvent.VK_W, true, ctrl = true) &&
                    ctl2.dispatchKeyDirect(KeyEvent.VK_W, false, ctrl = true) && ctl2.axes.moveForward == 0f)
            // Shift+Tab always escapes the viewport, even when bare Tab is bound.
            // The binding below is built directly (withKeyBinding refuses Tab — Trap T13, tested next),
            // as a hand-edited config file could still carry one.
            val ctl3 = PcWorldInputController(
                PcInputConfig.DEFAULT.copy(
                    keyBindings = PcInputConfig.DEFAULT_SL_KEYS + mapOf(
                        PcWorldAction.INTERACT_RETICLE to listOf(PcKeyChord(KeyEvent.VK_TAB)),
                    ),
                ),
            )
            ctl3.worldActive = true
            ctl3.viewportFocused = true
            val fired3 = ArrayList<PcWorldAction>()
            ctl3.onAction = { fired3 += it }
            check("input c78: Shift+Tab escapes even with Tab bound; bare Tab fires Interact",
                !ctl3.dispatchKeyDirect(KeyEvent.VK_TAB, true, shift = true) &&
                    ctl3.dispatchKeyDirect(KeyEvent.VK_TAB, true) && fired3 == listOf(PcWorldAction.INTERACT_RETICLE))
            // Trap T13: the rebind path refuses traversal chords outright — Tab can never become a world action.
            check("input c78: withKeyBinding refuses bare Tab and Shift+Tab (T13 — traversal is never bindable)",
                PcInputConfig.DEFAULT.withKeyBinding(PcWorldAction.INTERACT_RETICLE, PcKeyChord(KeyEvent.VK_TAB)) ==
                    PcInputConfig.DEFAULT &&
                    PcInputConfig.DEFAULT.withKeyBinding(
                        PcWorldAction.INTERACT_RETICLE, PcKeyChord(KeyEvent.VK_TAB, shift = true),
                    ) == PcInputConfig.DEFAULT &&
                    PcKeyChord(KeyEvent.VK_TAB).isTraversalKey &&
                    PcKeyChord(KeyEvent.VK_TAB, shift = true).isTraversalKey &&
                    !PcKeyChord(KeyEvent.VK_TAB, ctrl = true).isTraversalKey)
            // Rebind capture: E is captured, modifiers and Tab are exempt, Esc cancels, dialog buttons keep Enter/Space.
            val ctl4 = PcWorldInputController()
            val captured = ArrayList<PcCapturedInput>()
            var cancelled = false
            ctl4.captureListener = { captured += it }
            ctl4.captureCancelListener = { cancelled = true }
            check("input c78: capture takes E, ignores a bare modifier and Tab, Esc cancels",
                ctl4.dispatchKeyDirect(KeyEvent.VK_E, true) &&
                    captured == listOf(PcCapturedInput.Keyboard(PcKeyChord(KeyEvent.VK_E))) &&
                    !ctl4.dispatchKeyDirect(KeyEvent.VK_SHIFT, true) &&
                    !ctl4.dispatchKeyDirect(KeyEvent.VK_TAB, true) &&
                    ctl4.dispatchKeyDirect(KeyEvent.VK_ESCAPE, true) && cancelled && ctl4.captureListener == null)
            ctl4.captureListener = { captured += it }
            ctl4.captureDialogButtonFocused = true
            check("input c78: with a dialog button focused, Enter/Space stay with the button",
                !ctl4.dispatchKeyDirect(KeyEvent.VK_ENTER, true) &&
                    !ctl4.dispatchKeyDirect(KeyEvent.VK_SPACE, true) && captured.size == 1)
            // Tap rule (S10): travel ≤24 px Manhattan AND <500 ms, or any duration with touch exploration on.
            check("input c78: the tap rule needs ≤24 px Manhattan and <500 ms (exploration waives duration only)",
                PcTapRule.isTap(24, 499) && !PcTapRule.isTap(25, 100) && !PcTapRule.isTap(0, 500) &&
                    PcTapRule.isTap(0, 5000, explorationActive = true) &&
                    !PcTapRule.isTap(25, 5000, explorationActive = true))
            // Single-pointer router: HUD owns its press (by state, S9), world drags orbit, right/Shift+left pan, release clears.
            val router = PcPointerRouter()
            check("input c78: a HUD press captures the pointer and no camera drag starts",
                router.press(1, hudHit = true, hudShown = false, shiftDown = false, x = 100, y = 100, nowMs = 1000) == PcPointerOwner.HUD &&
                    router.dragDelta(110, 110) == (10 to 10) && !router.ownsDrag() &&
                    router.release(nowMs = 1100) == PcPointerOwner.HUD && router.owner == PcPointerOwner.NONE &&
                    router.lastReleaseWasTap)
            check("input c78: with a HUD shown, a left press owns the HUD even on a miss (S9, by state not region)",
                router.press(1, hudHit = false, hudShown = true, shiftDown = false, x = 0, y = 0, nowMs = 2000) == PcPointerOwner.HUD &&
                    run { router.release(nowMs = 2100); true })
            check("input c78: a world left press drags and reports deltas; a drag past the slop is not a tap",
                router.press(1, hudHit = false, hudShown = false, shiftDown = false, x = 0, y = 0, nowMs = 3000) == PcPointerOwner.WORLD_DRAG &&
                    router.dragDelta(10, 5) == (10 to 5) && router.dragDelta(30, 5) == (20 to 0) &&
                    router.release(nowMs = 3100) == PcPointerOwner.WORLD_DRAG && !router.lastReleaseWasTap)
            check("input c78: a press released within the tap slop and time is a tap",
                router.press(1, hudHit = false, hudShown = false, shiftDown = false, x = 50, y = 50, nowMs = 4000) == PcPointerOwner.WORLD_DRAG &&
                    router.dragDelta(60, 55) == (10 to 5) &&
                    router.release(nowMs = 4100) == PcPointerOwner.WORLD_DRAG && router.lastReleaseWasTap)
            check("input c78: right press and Shift+left pan; middle orbits; other buttons own nothing",
                router.press(3, hudHit = false, hudShown = false, shiftDown = false, nowMs = 5000) == PcPointerOwner.WORLD_PAN && router.isPan &&
                    run { router.release(nowMs = 5100); true } &&
                    router.press(1, hudHit = false, hudShown = false, shiftDown = true, nowMs = 5200) == PcPointerOwner.WORLD_PAN &&
                    run { router.release(nowMs = 5300); true } &&
                    router.press(2, hudHit = false, hudShown = false, shiftDown = false, nowMs = 5400) == PcPointerOwner.WORLD_DRAG &&
                    run { router.release(nowMs = 5500); true } &&
                    router.press(4, hudHit = false, hudShown = false, shiftDown = false, nowMs = 5600) == PcPointerOwner.NONE)
            // Accessible world surface: status text, focus order, HUD-prim labels, virtual nodes.
            check("a11y c78: status text carries objects, fps, avatars and the CSM flag",
                PcWorldSurfaceA11y.worldStatusText(10, 50, 2, 60, 128, 3, 1, 5, true, 0, 0).let {
                    it.contains("10/50 objs (2 culled)") && it.contains("60 fps") &&
                        it.contains("3 avatars") && it.contains("CSM")
                })
            check("a11y c78: status text adds the loading line only while assets are pending",
                !PcWorldSurfaceA11y.worldStatusText(10, 50, 0, 60, 128, 3, 0, 0, false, 0, 0).contains("loading:") &&
                    PcWorldSurfaceA11y.worldStatusText(10, 50, 0, 60, 128, 3, 0, 0, false, 2, 1)
                        .contains("loading: 2 meshes, 1 textures"))
            val focusOrder = PcWorldSurfaceA11y.hudControlFocusOrder()
            check("a11y c78: HUD focus order starts with the status strip and has unique ids incl. D-pad, zoom, scale, fly",
                focusOrder.first().id == "world_status" && focusOrder.first().kind == PcHudControlKind.STATUS &&
                    focusOrder.map { it.id }.toSet().size == focusOrder.size &&
                    setOf("dpad_up", "dpad_down", "zoom_in", "zoom_out", "hud_scale_reset", "toggle_fly")
                        .all { id -> focusOrder.any { it.id == id } })
            check("a11y c78: HUD-prim labels follow Android's name + hover + link-number rules",
                PcWorldSurfaceA11y.hudA11yLabel("Door", "Open the door", 2, 3, "HUD Top") ==
                    "Door: Open the door (HUD Top, Link 2)" &&
                    PcWorldSurfaceA11y.hudA11yLabel(null, "Press me", 1, 1, "HUD") == "Press me (HUD)" &&
                    PcWorldSurfaceA11y.hudA11yLabel(null, null, 1, 1, "HUD Top") == "HUD Top Button (Link 1)" &&
                    PcWorldSurfaceA11y.hudA11yLabel("Btn", null, 1, 2, "HUD") == "Btn (HUD, Link 1)" &&
                    PcWorldSurfaceA11y.hudA11yLabel("Door", "door", 1, 1, "HUD") == "Door (HUD)" &&
                    PcWorldSurfaceA11y.hudA11yLabel(null, "  \n  Hello world  ", 1, 1, "HUD") == "Hello world (HUD)")
            // Root state 241 decodes to attach point 31 = HudCenter2
            // (not HudTopRight, which is 32) — the root label follows.
            val hudMembers = listOf(
                SimObject(localId = 1, state = 241, scale = Vec3(0.5f, 0.5f, 0.5f)),
                SimObject(localId = 2, parentId = 1, position = Vec3(0f, 0.2f, 0.1f), scale = Vec3(0.2f, 0.2f, 0.2f), text = "Press me"),
            )
            val hudState = HudDisplayState().apply { select(1) }
            val hudBounds = Hud.linksetBounds(hudMembers)
            check("a11y c78: virtual nodes project both linkset prims inside the view with a 48 px minimum target (T1)",
                hudBounds != null && run {
                    val nodes = PcWorldSurfaceA11y.virtualNodes(
                        hudMembers, 1, hudBounds, Hud.fit(hudBounds, hudState), 800, 600,
                    )
                    nodes.size == 2 &&
                        nodes.any { it.label == "HUD HudCenter2 Button (HUD HudCenter2, Link 1)" } &&
                        nodes.any { it.label == "Press me (HUD HudCenter2, Link 2)" } &&
                        nodes.all { it.width >= 48 && it.height >= 48 } &&
                        nodes.all { it.left >= 0 && it.top >= 0 && it.right <= 800 && it.bottom <= 600 } &&
                        nodes.all { it.roleDescription == "HUD button" } &&
                        nodes.all { it.virtualId == PcVirtualNodeId.hudVirtualId(it.localId) }
                })
            check("a11y c78: virtual nodes are empty with no members or a zero-size view",
                hudBounds != null &&
                    PcWorldSurfaceA11y.virtualNodes(emptyList(), 1, hudBounds, Hud.fit(hudBounds, hudState), 800, 600).isEmpty() &&
                    PcWorldSurfaceA11y.virtualNodes(hudMembers, 1, hudBounds, Hud.fit(hudBounds, hudState), 0, 600).isEmpty())
            check("a11y c78: a virtual-prim activation yields a HUD touch position but sends nothing",
                PcWorldSurfaceA11y.virtualPrimTouchPosition(AttachmentPoint.HudCenter, 400, 400, 800).let { (hx, hy) ->
                    hx == 0f && hy == 0f
                })
            // Per-account store round-trip (the AccessibilityStore pattern) + capability honesty.
            check("controls c78: the per-account store round-trips a custom config and fails safe to defaults",
                run {
                    val dir = java.nio.file.Files.createTempDirectory("controls-c78").toFile()
                    try {
                        val custom = PcInputConfig.DEFAULT.copy(keyboardEnabled = false, invertLookY = true, stickDeadzone = 0.3f)
                        PcControlsStore.saveSettings(custom, "agni", "Test Resident", dir)
                        val loaded = PcControlsStore.loadSettings("agni", "Test Resident", dir)
                        val missing = PcControlsStore.loadSettings("agni", "Nobody Here", dir)
                        loaded == custom && missing == PcInputConfig.DEFAULT
                    } finally {
                        dir.listFiles()?.forEach { it.delete() }
                        dir.delete()
                    }
                })
            check("controls c78: a garbage controls file fails safe to the defaults",
                run {
                    val dir = java.nio.file.Files.createTempDirectory("controls-c78-bad").toFile()
                    try {
                        PcControlsStore.settingsFile("agni", "Test Resident", dir).writeText("nonsense without equals\n")
                        PcControlsStore.loadSettings("agni", "Test Resident", dir) == PcInputConfig.DEFAULT
                    } finally {
                        dir.listFiles()?.forEach { it.delete() }
                        dir.delete()
                    }
                })
            check("controls c78: capability map is honest — pointer split and focus gates live, rebind UI and a11y activation not yet",
                CONTROLS_CAPABILITIES["controls_pointer_split"] == true &&
                    CONTROLS_CAPABILITIES["controls_viewport_focus_gates"] == true &&
                    CONTROLS_CAPABILITIES["controls_hud_a11y_nodes"] == true &&
                    CONTROLS_CAPABILITIES["controls_keyboard_rebind_ui"] == false &&
                    CONTROLS_CAPABILITIES["controls_hud_a11y_activate"] == false)
            // Collision-free virtual IDs (V6/T2): HUD and scene IDs for the same object never collide.
            check("a11y c78: virtual node IDs are distinct across objects and across HUD/scene namespaces (T2)",
                PcVirtualNodeId.hudVirtualId(101) != PcVirtualNodeId.hudVirtualId(102) &&
                    PcVirtualNodeId.hudVirtualId(101) != PcVirtualNodeId.sceneVirtualId(101) &&
                    PcVirtualNodeId.hudVirtualId(101) > 0 && PcVirtualNodeId.sceneVirtualId(101) > 0 &&
                    PcVirtualNodeId.hudVirtualId(0xFFFF_FFFFL) != PcVirtualNodeId.sceneVirtualId(0xFFFF_FFFFL))
            // Scene nodes (V5/S4): named avatar label, fallback object label, cap 20, range 64 m, root-only, self excluded.
            check("a11y c78: scene-node labels are '<name>, Resident, <d> meters' / '<name>, Interactive object, <d> meters'",
                PcWorldSurfaceA11y.sceneNodeLabel(
                    PcSceneTarget(7, isAvatar = true, isSelf = false, isRoot = true, name = "Ava Resident", hoverText = null, scripted = false, distanceM = 12.3f, screenRect = intArrayOf(0, 0, 10, 10)),
                ) == "Ava Resident, Resident, 12.3 meters" &&
                    PcWorldSurfaceA11y.sceneNodeLabel(
                        PcSceneTarget(9, isAvatar = true, isSelf = false, isRoot = true, name = null, hoverText = null, scripted = false, distanceM = 5f, screenRect = intArrayOf(0, 0, 10, 10)),
                    ) == "Resident #9, Resident, 5.0 meters" &&
                    PcWorldSurfaceA11y.sceneNodeLabel(
                        PcSceneTarget(11, isAvatar = false, isSelf = false, isRoot = true, name = "Tip Jar", hoverText = "Pay L$25", scripted = true, distanceM = 3.25f, screenRect = intArrayOf(0, 0, 10, 10)),
                    ) == "Tip Jar: Pay L$25, Interactive object, 3.3 meters" &&
                    PcWorldSurfaceA11y.sceneNodeLabel(
                        PcSceneTarget(12, isAvatar = false, isSelf = false, isRoot = true, name = null, hoverText = null, scripted = false, distanceM = 8f, screenRect = intArrayOf(0, 0, 10, 10)),
                    ) == "Object #12, Object, 8.0 meters")
            check("a11y c78: scene selection caps at 20, range 64 m, root-only, self excluded, unnamed unscripted last",
                run {
                    val mk = { id: Long, d: Float, root: Boolean, self: Boolean, av: Boolean, scr: Boolean, nm: String? ->
                        PcSceneTarget(id, isAvatar = av, isSelf = self, isRoot = root, name = nm, hoverText = null, scripted = scr, distanceM = d, screenRect = intArrayOf(100, 100, 110, 110))
                    }
                    val cands = listOf(
                        mk(1, 100f, true, false, false, false, "Far"), // out of range
                        mk(2, 5f, false, false, false, false, "Child"), // not a root
                        mk(3, 5f, true, true, true, false, "Me"), // self
                        mk(4, 5f, true, false, false, false, null), // unnamed unscripted fallback
                        mk(5, 9f, true, false, true, false, "Near Ava"),
                        mk(6, 3f, true, false, false, true, "Scripted Box"),
                    ) + (10..20).map { mk(it.toLong(), it.toFloat(), true, false, false, true, "Box $it") }
                    val nodes = PcWorldSurfaceA11y.selectSceneTargets(cands, 800, 600)
                    nodes.size == 14 && nodes.none { it.localId in listOf(1L, 2L, 3L) } &&
                        nodes.first().localId == 6L && // nearest prioritised first
                        nodes.last().localId == 4L && // the unnamed fallback fills last
                        nodes.all { it.virtualId == PcVirtualNodeId.sceneVirtualId(it.localId) } &&
                        nodes.all { it.width >= 48 && it.height >= 48 } &&
                        nodes.all { it.left >= 0 && it.top >= 0 && it.right <= 800 && it.bottom <= 600 }
                })
            check("a11y c78: scene selection never exceeds the 20-node cap",
                run {
                    val many = (1..30).map {
                        PcSceneTarget(it.toLong(), isAvatar = false, isSelf = false, isRoot = true, name = "Box $it", hoverText = null, scripted = true, distanceM = it.toFloat(), screenRect = intArrayOf(100, 100, 110, 110))
                    }
                    PcWorldSurfaceA11y.selectSceneTargets(many, 800, 600).size == 20
                })
            check("a11y c78: scene targets re-select at most every 1 s (S4)",
                PcWorldSurfaceA11y.shouldReselectSceneTargets(null, 1000) &&
                    !PcWorldSurfaceA11y.shouldReselectSceneTargets(1000, 1500) &&
                    PcWorldSurfaceA11y.shouldReselectSceneTargets(1000, 2000))
            // Activation never silently no-ops (S6/V8): a real pick sends; without one the fallback is reported, not swallowed.
            check("a11y c78: HUD activation sends from a real pick, else reports the face-0/centre-UV fallback",
                run {
                    val pick = HudPickResult(localId = 2, faceIndex = 3, u = 0.2f, v = 0.3f, s = 0.4f, t = 0.5f)
                    PcWorldSurfaceA11y.resolveHudActivation(2, hudMembers, pick) == PcHudActivation.Touch(pick) &&
                        PcWorldSurfaceA11y.resolveHudActivation(2, hudMembers, null) ==
                        PcHudActivation.FallbackPending(localId = 2, faceIndex = 0, u = 0.5f, v = 0.5f) &&
                        PcWorldSurfaceA11y.resolveHudActivation(99, hudMembers, null) == PcHudActivation.NoTarget
                })
            // Portable control numbers (S8/S11/V11/V12): D-pad step, zoom step, HUD scale step + clamp, HUD pan clamp.
            check("controls c78: D-pad step is 350 ms / 0.28 rad, opposing buttons cancel, strafe is not a D-pad axis (T3)",
                PcHudControls.STEP_NUDGE_MS == 350L && PcHudControls.STEP_TURN_RAD == 0.28f &&
                    PcHudControls.dpadStep(true, false, false, false) == PcHudControls.DpadStep(1f, 0f) &&
                    PcHudControls.dpadStep(true, true, false, false) == PcHudControls.DpadStep(0f, 0f) &&
                    PcHudControls.dpadStep(false, false, true, false) == PcHudControls.DpadStep(0f, -0.28f) &&
                    PcHudControls.dpadStep(false, false, true, true) == PcHudControls.DpadStep(0f, 0f))
            check("controls c78: zoom step is 1.4 m; HUD scale steps 0.15 clamped [0.4, 1.9]; pan clamps ±1.5",
                PcHudControls.CAMERA_ZOOM_STEP_METERS == 1.4f &&
                    PcHudControls.hudScaleStep(1.0f, true) == 1.15f &&
                    PcHudControls.hudScaleStep(1.9f, true) == 1.9f &&
                    PcHudControls.hudScaleStep(0.4f, false) == 0.4f &&
                    PcHudControls.hudPanOffset(0f, 300, 600) == -1.0f &&
                    PcHudControls.hudPanOffset(1.4f, -300, 600) == 1.5f)
            // Node cache (S7/T11): fresh within 750 ms, stale after; any HUD transform change invalidates, pan included.
            check("a11y c78: node cache is fresh within 750 ms and invalidates on any HUD transform change",
                run {
                    val cache = PcNodeCache()
                    cache.markBuilt(1000)
                    cache.isFreshNow(1500) && !cache.isFreshNow(1750) &&
                        run { cache.invalidate(); !cache.isFreshNow(1200) }
                })
            // Settings a11y (S16): binding rows expose "Action, Slot: binding" with Unbound for empty slots.
            check("controls c78: binding-row labels read 'Move Forward, Primary Key: W' (S16)",
                PcWorldSurfaceA11y.bindingRowLabel(PcWorldAction.MOVE_FORWARD, "Primary Key", PcKeyChord(KeyEvent.VK_W)) ==
                    "Move Forward, Primary Key: W" &&
                    PcWorldSurfaceA11y.bindingRowLabel(PcWorldAction.MOVE_FORWARD, "Alternate Key", null) ==
                    "Move Forward, Alternate Key: Unbound" &&
                    PcWorldSurfaceA11y.bindingRowLabel(PcWorldAction.TOGGLE_FLY, "Controller Button", null, 96) ==
                    "Toggle Fly, Controller Button: Pad A" &&
                    PcKeyChord.gamepadButtonLabel(20) == "Down" &&
                    PcKeyChord.gamepadButtonLabel(999) == "Pad 999")
            // Key scope vectors (V13/V14/V17): arrow keys drive while focused; overlay opening clears holds; keyboard-off consumes nothing.
            val ctl5 = PcWorldInputController()
            ctl5.worldActive = true
            ctl5.viewportFocused = true
            check("input c78: DPAD-Up drives Move Forward while focused (V13)",
                ctl5.dispatchKeyDirect(KeyEvent.VK_UP, true) && ctl5.axes.moveForward > 0.5f &&
                    run { ctl5.dispatchKeyDirect(KeyEvent.VK_UP, false); ctl5.axes.moveForward == 0f })
            check("input c78: holding W+E then opening an overlay clears both axes (V14)",
                ctl5.dispatchKeyDirect(KeyEvent.VK_W, true) && ctl5.dispatchKeyDirect(KeyEvent.VK_E, true) &&
                    ctl5.axes.moveForward == 1f && ctl5.axes.moveUp == 1f &&
                    run { ctl5.overlayOpen = true; ctl5.axes.moveForward == 0f && ctl5.axes.moveUp == 0f })
            val ctl6 = PcWorldInputController(PcInputConfig.DEFAULT.copy(keyboardEnabled = false))
            ctl6.worldActive = true
            ctl6.viewportFocused = true
            check("input c78: keyboard toggle off consumes nothing (V17)",
                !ctl6.dispatchKeyDirect(KeyEvent.VK_W, true) && ctl6.axes.moveForward == 0f)
        }
        runMirrorCycle74SlurlChecks()
        runMirrorCycle77PaymentChecks()
        runMirrorCycle78WorldInputChecks()
        // ---- Milestone 5.1: crash hardening (log file + guarded deferred install; no natives, no network) ----
        run {
            // In the working directory, not the system temp dir: the
            // build sandbox's /tmp is a small tmpfs that can be full
            // under parallel builds, which made these checks flake —
            // the log write is (by design) failure-proof, so a failed
            // write reads back as an empty file.
            val logFile = java.io.File.createTempFile(
                "linkpoint-pc-selftest", ".log", java.io.File(System.getProperty("user.dir")),
            )
            val savedLogFile = AppLog.file
            AppLog.file = logFile
            try {
                AppLog.info("selftest step marker")
                AppLog.error("selftest error marker", IllegalStateException("probe failure"))
                val logText = logFile.readText()
                check("applog: step lines land in the log file", logText.contains("[INFO] selftest step marker"))
                check(
                    "applog: errors land in the log file with their stack trace",
                    logText.contains("selftest error marker") && logText.contains("IllegalStateException: probe failure"),
                )
                check("guarded: a successful block returns its value", guarded("selftest ok") { 42 } == 42)
                check(
                    "guarded: a throwing block returns null instead of propagating",
                    guarded<Int>("selftest boom") { throw IllegalStateException("probe") } == null,
                )
                check(
                    "guarded: even an Error (the class-init failure shape) is contained",
                    guarded<Int>("selftest linkage") { throw LinkageError("probe") } == null,
                )
                check(
                    "guarded: contained failures are written to the log",
                    logFile.readText().contains("selftest linkage failed; continuing without it"),
                )
            } finally {
                AppLog.file = savedLogFile
                logFile.delete()
            }

            // The deferred voice-engine install: the exact function the
            // session window calls after login completes. A stub HTTP
            // layer and a stub engine — installing must not touch the
            // network or create peer connections.
            val stubHttp = object : app.linkpoint.core.net.Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int) =
                    app.linkpoint.core.net.HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String, body: ByteArray, contentType: String,
                    headers: Map<String, String>, timeoutMs: Int,
                ) = app.linkpoint.core.net.HttpResponse(404, ByteArray(0))
            }
            class StubEngine : app.linkpoint.core.voice.VoiceEngine {
                override fun createPeerConnection(
                    iceServers: List<app.linkpoint.core.voice.IceServerConfig>,
                ): app.linkpoint.core.voice.VoicePeerConnection =
                    throw AssertionError("install must not create peer connections")
            }
            val installScope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
            )
            val installCaps = mapOf("ProvisionVoiceAccountRequest" to "https://sim.test/provision")
            fun newController() =
                app.linkpoint.core.voice.VoiceController(stubHttp, installScope) { installCaps }

            val c1 = newController()
            check("voice install: the controller starts engine-less", c1.engine == null && c1.gridKey == null)
            val stub = StubEngine()
            val installed = installVoiceEngine(c1, "agni") { stub }
            check("voice install: a successful install lands the engine", installed === stub && c1.engine === stub)
            check("voice install: a Linden grid key passes through for STUN defaults", c1.gridKey == "agni")

            val c2 = newController()
            val failed = installVoiceEngine(c2, "agni") { throw LinkageError("native library failed to load (probe)") }
            check(
                "voice install: a failing engine factory disables voice and never propagates",
                failed == null && c2.engine == null,
            )

            val c3 = newController()
            installVoiceEngine(c3, "osgrid") { StubEngine() }
            check("voice install: a non-Linden grid gets no STUN-default key", c3.engine != null && c3.gridKey == null)
            installScope.cancel()
        }

        // ---- Milestone 5.2: packaged-classpath completeness (the JAWT lesson; load-only, no class init, no natives) ----
        run {
            // M5.1 shipped without lwjgl-jawt: lwjgl3-awt declares it as
            // a compile dependency and its canvas classes link
            // org.lwjgl.system.jawt.JAWT during class initialisation, so
            // the 3D view died on a real PC with NoClassDefFoundError
            // while every sandbox check passed (the sandbox never builds
            // the canvas). These checks load — never initialise — the
            // classes each feature path links, so a missing jar fails
            // here instead of on Joe's machine. Load-only matters: class
            // initialisation is where the native loads live, and this
            // sandbox cannot load Windows natives.
            fun loadable(name: String): Boolean =
                try {
                    Class.forName(name, false, SelfTest::class.java.classLoader)
                    true
                } catch (t: Throwable) {
                    false
                }

            check(
                "classpath: org.lwjgl.system.jawt.JAWT is loadable (the M5.2 fix)",
                loadable("org.lwjgl.system.jawt.JAWT"),
            )

            fun checkFamily(label: String, classes: List<String>) {
                val missing = classes.filterNot(::loadable)
                check("classpath: $label classes all loadable", missing.isEmpty(), "missing: $missing")
            }

            checkFamily(
                "3D canvas (lwjgl3-awt + jawt + lwjgl)",
                listOf(
                    "org.lwjgl.opengl.awt.AWTGLCanvas",
                    "org.lwjgl.opengl.awt.PlatformWin32GLCanvas",
                    "org.lwjgl.opengl.awt.GLData",
                    "org.lwjgl.awt.AWT",
                    "org.lwjgl.system.jawt.JAWTFunctions",
                    "org.lwjgl.system.jawt.JAWTDrawingSurface",
                    "org.lwjgl.system.jawt.JAWTWin32DrawingSurfaceInfo",
                    "org.lwjgl.system.MemoryUtil",
                    "org.lwjgl.opengl.GL",
                    "org.lwjgl.opengl.GL11",
                ),
            )
            checkFamily(
                "voice engine (webrtc-java)",
                listOf(
                    "dev.onvoid.webrtc.PeerConnectionFactory",
                    "dev.onvoid.webrtc.RTCPeerConnection",
                    "dev.onvoid.webrtc.media.audio.AudioDeviceModule",
                ),
            )
            checkFamily(
                "sound decode (jorbis)",
                listOf(
                    "com.jcraft.jorbis.JOrbisException",
                    "com.jcraft.jogg.Page",
                ),
            )
        }

        // ---- 6.0.3: the 3D view actually draws + stop() never disposes the canvas ----
        run {
            // Defect 1: the jar shipped without the base's bundled
            // Windlight presets, so the fallback environment's sample()
            // threw "missing windlight preset A-12AM" on every frame and
            // the 3D canvas stayed unpainted gray (reproduced live under
            // Xvfb, Nov 30 2026). Pin the resources' presence in the
            // built artifact itself — this check runs identically from
            // the build tree and the packaged layout because both run
            // against the built jar.
            val presetNames = listOf(
                "A-12AM.xml", "A-12PM.xml", "A-3AM.xml", "A-3PM.xml",
                "A-6AM.xml", "A-6PM.xml", "A-9AM.xml", "A-9PM.xml",
            )
            val missingPresets = presetNames.filter {
                SelfTest::class.java.getResource("/windlight/$it") == null
            }
            check(
                "3D resources: all 8 bundled Windlight presets are in the jar (the 6.0.3 fix)",
                missingPresets.isEmpty(), "missing: $missingPresets",
            )
            // The exact call that threw on every frame pre-fix: the
            // fallback environment must sample without throwing.
            val fallbackSample = runCatching {
                app.linkpoint.core.env.RegionEnvironment.FALLBACK.sample(1_783_000_000.0)
            }
            check(
                "3D resources: the fallback environment samples without throwing",
                fallbackSample.isSuccess && fallbackSample.getOrThrow().estimated,
                "error: ${fallbackSample.exceptionOrNull()}",
            )

            // Defect 2: 6.0.1's stop() disposed the canvas explicitly and
            // the JVM died natively in JAWT_FreeDrawingSurface
            // (hs_err_pid18096.log). Disposal is now AWT removeNotify's
            // alone. Pin it on the compiled artifact: View3DPanel's own
            // class (which holds stop()) must not reference disposeCanvas
            // at all, while the canvas subclass must still carry the
            // guarded override the removeNotify path lands in.
            fun classBytes(className: String): ByteArray? =
                SelfTest::class.java.getResourceAsStream(
                    "/" + className.replace('.', '/') + ".class",
                )?.use { it.readBytes() }
            fun referencesDisposeCanvas(bytes: ByteArray?): Boolean =
                bytes != null && String(bytes, Charsets.ISO_8859_1).contains("disposeCanvas")
            check(
                "3D teardown: View3DPanel (stop) never references disposeCanvas (the 6.0.3 fix)",
                classBytes("app.linkpoint.pc.View3DPanel") != null &&
                    !referencesDisposeCanvas(classBytes("app.linkpoint.pc.View3DPanel")),
            )
            check(
                "3D teardown: the canvas subclass still owns the guarded disposeCanvas override",
                referencesDisposeCanvas(classBytes("app.linkpoint.pc.View3DPanel\$canvas\$1")),
            )
        }

        // ---- Milestone 6: base-refresh wirings + self-update (pure helpers; no network) ----
        run {
            // Update manifest parsing, version comparison, digest, apply script.
            val digest = "a".repeat(64)
            val parsed = parseUpdateManifest(
                """{"version":"6.1.0","downloadUrl":"https://example.invalid/linkpoint.zip","sha256":"$digest"}""",
            )
            check("update: manifest parses", parsed?.version == "6.1.0" && parsed?.sha256 == digest &&
                parsed?.downloadUrl == "https://example.invalid/linkpoint.zip")
            check("update: garbage manifest refused", parseUpdateManifest("not json") == null)
            check("update: missing field refused",
                parseUpdateManifest("""{"version":"6.1.0","sha256":"$digest"}""") == null)
            check("update: short digest refused",
                parseUpdateManifest("""{"version":"6.1.0","downloadUrl":"https://x.invalid/","sha256":"abc"}""") == null)
            check("update: newer patch counts as newer", isNewerVersion("6.0.1", "6.0.0"))
            check("update: same version is not newer", !isNewerVersion("6.0.0", "6.0.0"))
            check("update: older is not newer", !isNewerVersion("5.9.9", "6.0.0"))
            check("update: a higher minor beats a higher patch", isNewerVersion("6.1", "6.0.9"))
            check("update: sha256 of abc matches the FIPS vector",
                sha256Hex("abc".encodeToByteArray()) ==
                    "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
            val script = Updater.applyScriptText(4242, "update-staging", "linkpoint-update-6.1.0.zip")
            check("update: apply script waits for this process to exit",
                script.contains("PID=4242") && script.contains("tasklist"))
            check("update: apply script swaps the staging tree in and relaunches",
                script.contains("update-staging") && script.contains("LinkpointPC.bat"))
            check("update: apply script prefers the .exe launcher when present (6.0.4)",
                script.contains("if exist \"LinkpointPC.exe\""))
            // 6.0.2 hardening: Joe's 6.0.1 self-update never applied and
            // left no trace (log 2026-11-30 14:44:19, next start still
            // 6.0.0). The script must log itself, wait on the exact PID,
            // and check the copy before cleaning anything up.
            check("update: apply script waits on the exact PID, not a bare substring",
                script.contains("findstr /C:\" %PID% \"") && !script.contains("find \"%PID%\""))
            check("update: apply script logs its steps to update-apply.log",
                script.contains("set LOG=update-apply.log") &&
                    script.contains("update applied and relaunched"))
            check("update: apply script checks xcopy's errorlevel and retries before failing",
                script.contains("if not errorlevel 1 goto copied") &&
                    script.contains("xcopy FAILED after %TRIES% attempts"))
            check("update: apply script gives up on a stuck PID wait instead of looping forever",
                script.contains("if %WAITS% GEQ 120 goto giveup") &&
                    script.contains("update NOT applied, staging kept"))
            check("update: the running version is the shipped one", LINKPOINT_PC_VERSION == "6.0.5")

            // Group-session traffic is not a one-to-one conversation.
            val groupId = Uuid.fromString("44444444-4444-4444-4444-444444444444")
            val dmKey = Uuid.fromString("55555555-5555-5555-5555-555555555555")
            val groupEntry = ChatEntry(91, ChatKind.IM, alice, "Alice A", "group hello", 1, groupId, false, 5_000)
            val dmEntry = ChatEntry(92, ChatKind.IM, alice, "Alice A", "dm hello", 1, dmKey, false, 6_000)
            check("group session entry is recognised", isGroupSessionEntry(groupEntry, setOf(groupId)))
            check("one-to-one entry is not group traffic", !isGroupSessionEntry(dmEntry, setOf(groupId)))
            check("group transcript holds only that group's entries",
                groupChatEntries(listOf(groupEntry, dmEntry), groupId).map { it.id } == listOf(91L))
            check("summary carries the conversation session key",
                conversationSummaries(listOf(dmEntry), emptyList(), emptyList())
                    .first { it.partnerId == alice }.sessionKey == dmKey)

            // Transactions + mute lines.
            val txn = app.linkpoint.core.money.MoneyTransaction(999999, alice, false, bob, false, 50, "Test payment", true)
            val txnRefused = app.linkpoint.core.money.MoneyTransaction(999999, bob, false, alice, false, 50, "Test payment", false)
            val inEntry = app.linkpoint.core.money.TransactionHistoryEntry(txn, true, alice, false, 50, 150, 7_000)
            val outRefused = app.linkpoint.core.money.TransactionHistoryEntry(txnRefused, false, bob, false, -50, 150, 8_000)
            check("transaction line shows a signed incoming amount",
                transactionLine(inEntry).contains("+L\$50") && transactionLine(inEntry).contains("Test payment"))
            check("transaction line marks a refused outgoing payment",
                transactionLine(outRefused).contains("-L\$50") && transactionLine(outRefused).contains("(refused)"))
            val mute = app.linkpoint.core.mute.MuteEntry(
                app.linkpoint.core.mute.MuteType.RESIDENT, alice, "Alice A", app.linkpoint.core.mute.MuteFlags.ALL,
            )
            check("mute line names kind and resident", muteLine(mute) == "Resident: Alice A")

            // Inventory helpers: tree building, filtering, and item line formatting (pure, no session).
            val invRootId = Uuid.fromString("66666666-6666-6666-6666-666666666661")
            val invClothingId = Uuid.fromString("66666666-6666-6666-6666-666666666662")
            val invObjectsId = Uuid.fromString("66666666-6666-6666-6666-666666666663")
            val invShirtsId = Uuid.fromString("66666666-6666-6666-6666-666666666664")
            val invUnknownId = Uuid.fromString("66666666-6666-6666-6666-666666666669")
            val fRoot = InventoryFolder(invRootId, null, "My Inventory", 8, 1)
            val fObjects = InventoryFolder(invObjectsId, invRootId, "Objects", 6, 1)
            val fClothing = InventoryFolder(invClothingId, invRootId, "Clothing", 5, 1)
            val fShirts = InventoryFolder(invShirtsId, invClothingId, "Shirts", -1, 1)
            val iRedShirt = InventoryItem(
                Uuid.fromString("77777777-7777-7777-7777-777777777771"), invShirtsId, "Red Shirt",
                5, 5, "a red shirt", null, ownerMask = PERM_MODIFY or PERM_COPY,
            )
            val iBlueShirt = InventoryItem(
                Uuid.fromString("77777777-7777-7777-7777-777777777772"), invShirtsId, "Blue Shirt",
                5, 5, "", null, ownerMask = 0x7FFFFFFF,
            )
            val iChair = InventoryItem(
                Uuid.fromString("77777777-7777-7777-7777-777777777773"), invObjectsId, "Wooden Chair",
                6, 6, "oak", null, ownerMask = PERM_TRANSFER,
            )
            val iOrphan = InventoryItem(
                Uuid.fromString("77777777-7777-7777-7777-777777777774"), invUnknownId, "Stray Texture",
                0, 0, "", null,
            )
            val invTree = buildInventoryTree(
                listOf(fObjects, fShirts, fRoot, fClothing),
                listOf(iRedShirt, iBlueShirt, iChair, iOrphan),
                invRootId,
            )
            check("inventory tree: empty folders build empty tree",
                buildInventoryTree(emptyList(), listOf(iChair)).isEmpty())
            check("inventory tree: attaches children sorted by name under root",
                invTree.size == 1 && invTree[0].folder.id == invRootId &&
                    invTree[0].children.map { it.folder.name } == listOf("Clothing", "Objects"))
            val shirtsNode = invTree[0].children[0].children.single()
            check("inventory tree: attaches items sorted by name to their folder",
                shirtsNode.folder.id == invShirtsId &&
                    shirtsNode.items.map { it.name } == listOf("Blue Shirt", "Red Shirt"))
            val cycA = Uuid.fromString("88888888-8888-8888-8888-888888888881")
            val cycB = Uuid.fromString("88888888-8888-8888-8888-888888888882")
            val cycTree = buildInventoryTree(
                listOf(
                    InventoryFolder(cycA, cycB, "Cycle A", -1, 1),
                    InventoryFolder(cycB, cycA, "Cycle B", -1, 1),
                ),
                emptyList(),
            )
            check("inventory tree: breaks parent cycles cleanly",
                cycTree.size == 1 && cycTree[0].children.size == 1)
            val folderMap = listOf(fRoot, fClothing, fObjects, fShirts).associateBy { it.id }
            check("inventory tree: descendant check blocks self and child moves",
                isFolderDescendantOrSelf(folderMap, invClothingId, invClothingId) &&
                    isFolderDescendantOrSelf(folderMap, invClothingId, invShirtsId) &&
                    !isFolderDescendantOrSelf(folderMap, invClothingId, invObjectsId))
            check("inventory tree: flattenFolderChoices builds slash paths",
                flattenFolderChoices(invTree).any { it.id == invShirtsId && it.path == "My Inventory / Clothing / Shirts" })

            // Inventory filtering by name.
            check("inventory filter: blank query keeps tree unchanged",
                filterInventoryTree(invTree, "   ") == invTree)
            val redOnly = filterInventoryTree(invTree, "red")
            check("inventory filter: item match preserves ancestor path and drops non-matches",
                redOnly.size == 1 &&
                    redOnly[0].children.map { it.folder.name } == listOf("Clothing") &&
                    redOnly[0].children[0].children.single().items.map { it.name } == listOf("Red Shirt"))
            val objectsMatch = filterInventoryTree(invTree, "OBJECTS")
            check("inventory filter: folder name match is case-insensitive and retains folder items",
                objectsMatch.size == 1 &&
                    objectsMatch[0].children.map { it.folder.name } == listOf("Objects") &&
                    objectsMatch[0].children[0].items.map { it.name } == listOf("Wooden Chair"))
            check("inventory filter: non-matching query empties tree",
                filterInventoryTree(invTree, "nonexistent-xyz").isEmpty())
            check("inventory filter: flat item filter matches case-insensitively",
                filterInventoryItems(listOf(iRedShirt, iBlueShirt, iChair), "SHIRT").map { it.name } ==
                    listOf("Red Shirt", "Blue Shirt"))

            // Inventory item and folder line formatting.
            check("inventory line: full-perm item shows name, type and M/C/T",
                inventoryItemLine(iBlueShirt) == "Blue Shirt [Clothing] (M/C/T)")
            check("inventory line: partial-perm item shows granted rights",
                inventoryItemLine(iRedShirt) == "Red Shirt [Clothing] (M/C)")
            check("inventory line: transfer-only object shows T",
                inventoryItemLine(iChair) == "Wooden Chair [Object] (T)")
            check("inventory line: zero mask omits permissions suffix",
                inventoryItemLine(iOrphan) == "Stray Texture [Texture]")
            val blankItem = InventoryItem(
                Uuid.fromString("77777777-7777-7777-7777-777777777775"), invObjectsId, "  ",
                99, -1, "", null,
            )
            check("inventory line: blank name falls back to UUID and unknown type shows code",
                inventoryItemLine(blankItem) == "77777777-7777-7777-7777-777777777775 [Type 99]")
            check("inventory folder line: shows count only when loaded",
                inventoryFolderLine(fObjects, loaded = true, itemCount = 3) == "Objects (3)" &&
                    inventoryFolderLine(fObjects, loaded = false, itemCount = 0) == "Objects")

            // Directory search lines (U-25 shell wiring, pure formatting).
            val hitLyra = app.linkpoint.core.names.PeopleHit(alice, "Lyra", "Sunspire", "The Builders", false, 0)
            val hitCove = app.linkpoint.core.names.PeopleHit(bob, "Cove", "Ashworth", "", true, 0)
            check("people line: name plus group title when carried",
                peopleHitLine(hitLyra) == "Lyra Sunspire — The Builders")
            check("people line: bare name without a group, obsolete online flag never rendered",
                peopleHitLine(hitCove) == "Cove Ashworth")
            val placeSale = app.linkpoint.core.directory.PlaceHit(
                Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa1"), "Sunset Parcel", true, false, 123.9f)
            val placeAuction = app.linkpoint.core.directory.PlaceHit(
                Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa2"), "Old Mill", false, true, 7.2f)
            val placePlain = app.linkpoint.core.directory.PlaceHit(
                Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa3"), "Quiet Corner", false, false, 0f)
            check("place line: for-sale marker and whole dwell",
                placeHitLine(placeSale) == "Sunset Parcel (for sale) — dwell 123")
            check("place line: auction beats for-sale wording",
                placeHitLine(placeAuction) == "Old Mill (auction) — dwell 7")
            check("place line: no marker for a plain parcel",
                placeHitLine(placePlain) == "Quiet Corner — dwell 0")
            val eventLive = app.linkpoint.core.directory.EventHit(
                alice, "Live Music Night", 42, "11/30 7:00 PM", 1_700_000_000, app.linkpoint.core.directory.DirEventFlags.MATURE)
            check("event line: name, grid date string and maturity",
                eventHitLine(eventLive) == "Live Music Night — 11/30 7:00 PM [Mature]")
            check("event maturity: PG / Adult / unknown",
                eventMaturityLabel(app.linkpoint.core.directory.DirEventFlags.PG) == "PG" &&
                    eventMaturityLabel(app.linkpoint.core.directory.DirEventFlags.ADULT) == "Adult" &&
                    eventMaturityLabel(9) == "Rating 9")
            check("directory status note: banned word and disabled search surface, clean status is silent",
                directoryStatusNote(app.linkpoint.core.directory.DirSearchStatus.BANNED_WORD) != null &&
                    directoryStatusNote(app.linkpoint.core.directory.DirSearchStatus.SEARCH_DISABLED) != null &&
                    directoryStatusNote(0) == null &&
                    directoryStatusNote(app.linkpoint.core.directory.DirSearchStatus.FOUND_NONE) == null)

            // Profile text (U-26 shell wiring, pure formatting).
            check("profile flags: summary names only the rendered bits",
                profileFlagsSummary(
                    app.linkpoint.core.profile.ProfileFlags.IDENTIFIED or
                        app.linkpoint.core.profile.ProfileFlags.AGE_VERIFIED,
                ) == "payment info on file, age verified" &&
                    profileFlagsSummary(0) == "")
            val profFull = app.linkpoint.core.model.AvatarProfile(
                alice, "About me text.", "2006-03-04", bob, "https://example.invalid/p",
                app.linkpoint.core.profile.ProfileFlags.IDENTIFIED, flAbout = "Real life text.")
            val profText = profileText("Lyra Sunspire", profFull, "met at the fair")
            check("profile text: carries name, born date, partner, about, first life and notes",
                profText.startsWith("Lyra Sunspire") && profText.contains("Resident since 2006-03-04") &&
                    profText.contains("Partner: $bob") && profText.contains("About me text.") &&
                    profText.contains("First Life:") && profText.contains("Real life text.") &&
                    profText.contains("Your notes:") && profText.contains("met at the fair"))
            val profBare = app.linkpoint.core.model.AvatarProfile(alice, "", "", null, "", 0)
            check("profile text: blank sections are omitted, never padded",
                profileText("Cove Ashworth", profBare, null) == "Cove Ashworth" &&
                    profileText("Cove Ashworth", profBare, "  ") == "Cove Ashworth")
            val pick = app.linkpoint.core.profile.ProfilePick(
                Uuid.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbb1"), "Home")
            check("pick line: the pick's name", pickLine(pick) == "Home")
            val pickDetail = app.linkpoint.core.profile.ProfilePickDetail(
                pick.id, alice, false, Uuid.ZERO, "Home", "A quiet spot.",
                Uuid.ZERO, "Lyra Sunspire", "Home", "Blake Sea",
                app.linkpoint.core.profile.Vec3d(300.0, 700.0, 25.0), 0, true)
            check("pick detail: region plus region-local position from global coords",
                pickDetailText(pickDetail).contains("Blake Sea (44, 188, 25)") &&
                    pickDetailText(pickDetail).contains("A quiet spot."))

            // Area search lines + ordering (U-51 shell wiring, pure formatting).
            val chairId = Uuid.fromString("cccccccc-cccc-cccc-cccc-ccccccccccc1")
            val chairProps = app.linkpoint.core.scene.ObjectProperties(
                chairId, alice, Uuid.ZERO, 0, 0, 0, 0, 0, 0, 0, 0, 0, Uuid.ZERO,
                "Wooden Chair", "oak")
            val chairObj = app.linkpoint.core.scene.SimObject(42, chairId)
            val chairHit = app.linkpoint.core.scene.AreaHit(chairObj, chairProps, 12.34f, "Lyra Sunspire")
            check("area line: name, owner and one-decimal distance",
                areaHitLine(chairHit, derendered = false) == "Wooden Chair — owner Lyra Sunspire — 12.3 m")
            check("area line: derendered marker appended",
                areaHitLine(chairHit, derendered = true).endsWith("(derendered)"))
            val anonObj = app.linkpoint.core.scene.SimObject(77, null)
            val anonHit = app.linkpoint.core.scene.AreaHit(anonObj, null, null, null)
            check("area line: unfetched properties fall back to the local id",
                areaHitLine(anonHit, derendered = false) == "Object 77")
            val farHit = app.linkpoint.core.scene.AreaHit(
                app.linkpoint.core.scene.SimObject(9, null), null, 90f, null)
            check("area sort: nearest first, unknown distance last",
                sortedAreaHits(listOf(farHit, anonHit, chairHit)) == listOf(chairHit, farHit, anonHit))
            check("area distance parse: blank and junk mean no bound, positive parses",
                parseMaxDistance("") == null && parseMaxDistance("abc") == null &&
                    parseMaxDistance("-5") == null && parseMaxDistance(" 25.5 ") == 25.5f)
        }

        // ---- E-1: one scene light — sun / moon / straight down + black ----
        // Mirrors Android SceneLightTest (design §6, all-effects audit E-1;
        // official viewer getLightDirection/getLightDiffuse + setupHWLights).
        // The shell derives it in sceneLight because the
        // base's EnvSample does not carry the neither-up branch.
        run {
            val up = doubleArrayOf(0.3, 0.2, 0.9)
            val down = doubleArrayOf(0.3, 0.2, -0.9)
            fun near(expected: DoubleArray, actual: DoubleArray, eps: Double = 1e-9): Boolean {
                if (expected.size != actual.size) return false
                for (i in expected.indices) if (abs(expected[i] - actual[i]) > eps) return false
                return true
            }
            fun norm(v: DoubleArray): DoubleArray {
                val n = sqrt(v.sumOf { it * it })
                return DoubleArray(3) { v[it] / n }
            }
            val black = doubleArrayOf(0.0, 0.0, 0.0)
            val day = Env.skyState(Env.DEFAULT_SKY, up, down)
            val (dayDir, dayDiffuse) = sceneLight(day)
            check(
                "E-1: sun up takes the sun direction and diffuse",
                day.sunUp && !day.moonUp && near(norm(up), dayDir) &&
                    near(day.sunDiffuse, dayDiffuse) && dayDiffuse.sum() > 1.0,
            )
            val night = Env.skyState(Env.DEFAULT_SKY, down, up)
            val (nightDir, nightDiffuse) = sceneLight(night)
            check(
                "E-1: moon only takes the moon direction and diffuse, dimmer than sun",
                !night.sunUp && night.moonUp && near(norm(up), nightDir) &&
                    near(night.moonDiffuse, nightDiffuse) &&
                    near(DoubleArray(3) { night.sunDiffuse[it] * 0.5 }, nightDiffuse) &&
                    nightDiffuse.sum() < night.sunDiffuse.sum(),
            )
            val neither = Env.skyState(Env.DEFAULT_SKY, down, down)
            val (neitherDir, neitherDiffuse) = sceneLight(neither)
            check(
                "E-1: neither up is straight down and black, glow zero",
                !neither.sunUp && !neither.moonUp &&
                    near(doubleArrayOf(0.0, 0.0, -1.0), neitherDir) &&
                    near(black, neitherDiffuse) && neither.sunMoonGlowFactor == 0.0,
            )
            val both = Env.skyState(Env.DEFAULT_SKY, up, up)
            val (bothDir, bothDiffuse) = sceneLight(both)
            check(
                "E-1: sun wins when both are up",
                both.sunUp && both.moonUp && near(norm(up), bothDir) &&
                    near(both.sunDiffuse, bothDiffuse),
            )
            val dflt = Env.skyState(Env.DEFAULT_SKY)
            val (_, dfltDiffuse) = sceneLight(dflt)
            check(
                "E-1: default sky light is the sun",
                dflt.sunUp && near(dflt.sunDiffuse, dfltDiffuse),
            )
            // The 6.0.3 fallback sky is a plain EnvSample, built here the
            // same way SceneRenderer.FALLBACK_ENV is (that constant lives in
            // a private companion and is not reachable from this test):
            // sceneLight must derive the same sun light from it, never throw.
            // Zenith is asserted at 1e-4, not 1e-9: the preset stores 0.7071,
            // not 1/sqrt(2), so the derived sun direction is (1.9e-05, 0, ~1).
            val fallbackEnv = EnvSample(Env.DEFAULT_SKY, Env.DEFAULT_WATER, Env.skyState(Env.DEFAULT_SKY), estimated = true)
            val (fbDir, fbDiffuse) = sceneLight(fallbackEnv.state)
            check(
                "E-1: the 6.0.3 fallback sky still lights as sun",
                fallbackEnv.estimated &&
                    fallbackEnv.state.sunUp &&
                    near(norm(doubleArrayOf(0.0, 0.0, 1.0)), fbDir, 1e-4) &&
                    near(fallbackEnv.state.sunDiffuse, fbDiffuse),
            )
        }

        // ---- Milestone 6.0.1: logout teardown is quiet (Joe's 6.0.0 log) ----
        run {
            check("teardown: an uninterrupted sleep completes", sleepUnlessStopped(30))

            // The 6.0.0 bug: stop() interrupted the render thread and the
            // loop's bare Thread.sleep let the InterruptedException escape
            // to the uncaught handler, logging an ERROR on every logout.
            val escaped = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
            val sleepResult = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
            val sleeper = Thread {
                try {
                    sleepResult.set(sleepUnlessStopped(60_000))
                } catch (t: Throwable) {
                    escaped.set(t)
                }
            }
            sleeper.start()
            Thread.sleep(150)
            sleeper.interrupt()
            sleeper.join(3_000)
            check(
                "teardown: an interrupted sleep reads as a stop, not an error",
                !sleeper.isAlive && sleepResult.get() == false && escaped.get() == null,
            )

            // The 6.0.0 bug, second half: the canvas was disposed twice
            // (stop(), then AWT removeNotify during Frame.dispose) and
            // the second native dispose threw inside lwjgl3-awt. The
            // canvas's dispose override funnels through OnceOnly.
            var disposeRuns = 0
            val disposeOnce = OnceOnly()
            val first = disposeOnce.run { disposeRuns++ }
            val second = disposeOnce.run { disposeRuns++ }
            val third = disposeOnce.run { disposeRuns++ }
            check(
                "teardown: guarded canvas dispose runs exactly once",
                first && !second && !third && disposeRuns == 1,
            )

        // ---- U-64: in-viewer account creation (bridge-app piece; no network) ----
        // Gate (spec §7/T13/T17): the LINKS row is visible iff the
        // selected grid is a Linden system grid, via the base's own
        // isSecondLifeLoginServer — the bridge can never drift from it.
        check("u64 gate T13: Agni shows CREATE ACCOUNT",
            isCreateAccountVisible(Grid.AGNI))
        check("u64 gate T13: Aditi shows CREATE ACCOUNT",
            isCreateAccountVisible(Grid.ADITI))
        check("u64 gate T13: OSgrid hides CREATE ACCOUNT",
            !isCreateAccountVisible(Grid.OSGRID))
        check("u64 gate T13: Kitely hides CREATE ACCOUNT",
            !isCreateAccountVisible(Grid.KITELY))
        check("u64 gate T17: local OpenSim grid hides CREATE ACCOUNT",
            !isCreateAccountVisible(LOCAL_GRID))
        check("u64 gate T13: custom grid hides CREATE ACCOUNT",
            !isCreateAccountVisible(Grid("custom", "Custom grid", "http://login.example.com:8002/")))
        check("u64 gate T13: evil host lindenlab.com.evil.example is not a system grid",
            !LoginClient.isSecondLifeLoginServer("https://lindenlab.com.evil.example/"))
        check("u64 gate T13: notlindenlab.com is not a system grid",
            !LoginClient.isSecondLifeLoginServer("https://notlindenlab.com/"))
        check("u64 gate: secondlife.com host is a system grid",
            LoginClient.isSecondLifeLoginServer("https://login.secondlife.com/cgi-bin/login.cgi"))
        check("u64 gate: host match is case-insensitive",
            LoginClient.isSecondLifeLoginServer("https://LOGIN.AGNI.LINDENLAB.COM/cgi-bin/login.cgi"))

        // Core surface (JoinFlowTest mirrors, remote main 0f915818):
        // the URL constants are the official viewer values, the
        // floater geometry is the floater_join.xml reference, and the
        // forgot-password URL is carried verbatim — http as shipped
        // (G-U64-1 CLOSED; this shell takes no https-upgrade decision).
        check("u64 core: JoinFlow URL constants are the official viewer values",
            JoinFlow.JOIN_URL == "https://join.secondlife.com/" &&
                JoinFlow.TERMS_OF_SERVICE_URL == "https://lindenlab.com/tos" &&
                JoinFlow.TERMS_AND_CONDITIONS_URL == "https://lindenlab.com/legal/second-life-terms-and-conditions" &&
                JoinFlow.PRIVACY_POLICY_URL == "https://lindenlab.com/privacy" &&
                JoinFlow.FORGOT_PASSWORD_URL == "http://secondlife.com/account/request.php")
        check("u64 core: forgot-password URL is http as shipped, not upgraded by this shell",
            JoinFlow.FORGOT_PASSWORD_URL.startsWith("http://") &&
                !JoinFlow.FORGOT_PASSWORD_URL.startsWith("https://"))
        check("u64 core: floater geometry is the official viewer reference",
            JoinFlow.JOIN_FLOATER_WIDTH == 1024 && JoinFlow.JOIN_FLOATER_HEIGHT == 768 &&
                JoinFlow.JOIN_FLOATER_OVERLAY_OPACITY == 0.8f)
        check("u64 core: create-account gate is system grids only (JoinFlowTest)",
            JoinFlow.isAccountCreationAvailable(Grid.AGNI) &&
                JoinFlow.isAccountCreationAvailable(Grid.ADITI) &&
                !JoinFlow.isAccountCreationAvailable(Grid.OSGRID) &&
                !JoinFlow.isAccountCreationAvailable(Grid.KITELY) &&
                !JoinFlow.isAccountCreationAvailable(Grid.MOCK) &&
                JoinFlow.isAccountCreationAvailable(Grid("x", "X", "https://login.agni.lindenlab.com/cgi-bin/login.cgi")) &&
                !JoinFlow.isAccountCreationAvailable(Grid("x", "X", "http://127.0.0.1:9000/")) &&
                !JoinFlow.isAccountCreationAvailable(Grid("x", "X", "https://login.example.com/")))
        check("u64 core: forgot-password shares the system-grid gate (JoinFlowTest)",
            JoinFlow.isForgotPasswordAvailable(Grid.AGNI) &&
                !JoinFlow.isForgotPasswordAvailable(Grid.OSGRID) &&
                !JoinFlow.isForgotPasswordAvailable(Grid.MOCK))
        check("u64: bridge gate calls core — create-account and forgot-password agree on every grid",
            Grid.ALL.all { isCreateAccountVisible(it) == isForgotPasswordVisible(it) } &&
                isCreateAccountVisible(Grid.AGNI) && !isCreateAccountVisible(Grid.OSGRID))

        // Scheme interceptor (spec §4.2/§12 T1–T16, now core's parse):
        // split first, then percent-decode each segment; join needs a
        // non-blank username and a non-empty password; unknown actions
        // are ignored. The bridge's cycle-20 divergences are corrected
        // here — see AccountCreation.kt D1–D5.
        check("u64 T1: close parses to Close",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/close") == FloaterJoinAction.Close)
        check("u64 T2: tos parses to Tos with the ToS URL",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/tos") == FloaterJoinAction.Tos &&
                sheetUrlFor(FloaterJoinAction.Tos) == JoinFlow.TERMS_OF_SERVICE_URL &&
                JoinFlow.TERMS_OF_SERVICE_URL == "https://lindenlab.com/tos")
        check("u64 T3: tc parses to Tc with the T&C URL",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/tc") == FloaterJoinAction.Tc &&
                sheetUrlFor(FloaterJoinAction.Tc) == JoinFlow.TERMS_AND_CONDITIONS_URL &&
                JoinFlow.TERMS_AND_CONDITIONS_URL == "https://lindenlab.com/legal/second-life-terms-and-conditions")
        check("u64 T4: privacy parses to Privacy with the Privacy URL",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/privacy") == FloaterJoinAction.Privacy &&
                sheetUrlFor(FloaterJoinAction.Privacy) == JoinFlow.PRIVACY_POLICY_URL &&
                JoinFlow.PRIVACY_POLICY_URL == "https://lindenlab.com/privacy")
        check("u64 T5: join decodes %20 in the username",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/Ruth%20Resident/hunter2") ==
                FloaterJoinAction.Join("Ruth Resident", "hunter2"))
        check("u64 T6: join decodes %2F AFTER the split — it does not create a third segment",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/a/b%2Fc") ==
                FloaterJoinAction.Join("a", "b/c"))
        check("u64 T7: join with one segment is rejected",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/onlyuser") == FloaterJoinAction.Rejected)
        check("u64 T8: join with zero segments is rejected",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/") == FloaterJoinAction.Rejected)
        check("u64 T9: unknown action is ignored, modal stays open",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/unknown") == FloaterJoinAction.Ignored)
        check("u64 T10: normal web navigation is never intercepted",
            parseFloaterJoinUrl("https://join.secondlife.com/") == FloaterJoinAction.NotIntercepted)
        check("u64 T11: other secondlife:///app paths are never intercepted",
            parseFloaterJoinUrl("secondlife:///app/other") == FloaterJoinAction.NotIntercepted)
        check("u64 T12: action match is case-sensitive",
            parseFloaterJoinUrl("secondlife:///app/FloaterJoin/close") == FloaterJoinAction.NotIntercepted)
        check("u64 T14: prefill keeps ruth.resident verbatim and decodes %40/%21 in the password",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/ruth.resident/p%40ss%21") ==
                FloaterJoinAction.Join("ruth.resident", "p@ss!"))
        check("u64 T15: join with extra segments acts on the first two (core ignores the rest)",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/a/b/c") ==
                FloaterJoinAction.Join("a", "b"))
        check("u64 T16: join with an empty username is rejected",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/join//pass") == FloaterJoinAction.Rejected)
        check("u64: a %2F inside the username stays inside it (G-U64-6 — login validation rejects it later)",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/user%2Fname/pass") ==
                FloaterJoinAction.Join("user/name", "pass"))
        check("u64: trailing slash after close is tolerated",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/close/") == FloaterJoinAction.Close)
        check("u64 D2: extra segments after close are ignored by the core parser — still Close",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/close/x") == FloaterJoinAction.Close)
        check("u64: empty remainder after the prefix is ignored",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/") == FloaterJoinAction.Ignored)
        check("u64: bare floaterjoin with no action word is ignored",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin") == FloaterJoinAction.Ignored)
        // Cycle-26 divergence pins (core D64.3 + the core parse rules
        // the cycle-20 transliteration got wrong — AccountCreation.kt
        // D1–D5). Each of these FAILED against the old bridge parser.
        check("u64 D1: the secondlife scheme matches case-insensitively",
            parseFloaterJoinUrl("SECONDlife:///app/floaterjoin/close") == FloaterJoinAction.Close &&
                parseFloaterJoinUrl("SecondLife:///app/floaterjoin/tos") == FloaterJoinAction.Tos)
        check("u64 D3: query and fragment suffixes are stripped before matching",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/close?x=1") == FloaterJoinAction.Close &&
                parseFloaterJoinUrl("secondlife:///app/floaterjoin/close#frag") == FloaterJoinAction.Close &&
                parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/jane/pass?x=1") ==
                    FloaterJoinAction.Join("jane", "pass"))
        check("u64 D5: an empty password is refused (core D64.3)",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/jane/") == FloaterJoinAction.Rejected)
        check("u64 D5: a blank (whitespace-only) username is refused (core D64.3)",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/%20/pass") == FloaterJoinAction.Rejected)
        check("u64 D4: a malformed % escape fails the whole join (core, not a literal %)",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/jane/p%zz") == FloaterJoinAction.Rejected &&
                parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/jane/p%2") == FloaterJoinAction.Rejected &&
                parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/ja%ne/pass") == FloaterJoinAction.Rejected)
        check("u64: + stays a literal plus in path segments (JoinFlowTest)",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/join/jane/a+b") ==
                FloaterJoinAction.Join("jane", "a+b"))
        check("u64: two slashes is not the empty-host SLapp form",
            parseFloaterJoinUrl("secondlife://app/floaterjoin/close") == FloaterJoinAction.NotIntercepted)
        check("u64: an uppercase action word is unknown, not acted on",
            parseFloaterJoinUrl("secondlife:///app/floaterjoin/CLOSE") == FloaterJoinAction.Ignored)
        check("u64: core Join.toString and CredentialPrefill.toString redact the password (D64.4)",
            !JoinFlow.JoinAction.Join("jane.resident", "s3cret-pass").toString().contains("s3cret-pass") &&
                JoinFlow.JoinAction.Join("jane.resident", "s3cret-pass").toString().contains("jane.resident") &&
                JoinFlow.JoinAction.Join("jane.resident", "s3cret-pass").actionName == "join" &&
                !JoinFlow.JoinAction.Join("jane.resident", "s3cret-pass").prefill().toString().contains("s3cret-pass"))
        check("u64: core prefill sets both remember flags true (setCredentialFields)",
            JoinFlow.JoinAction.Join("jane", "hunter2").prefill().let {
                it.username == "jane" && it.password == "hunter2" &&
                    it.rememberName && it.rememberPassword
            })

        // Effects (spec §4.1/§5): each action maps to exactly one effect.
        check("u64 effect: Close closes the modal",
            effectOf(FloaterJoinAction.Close) == FloaterJoinEffect.CloseModal)
        check("u64 effect: Tos opens the ToS sheet",
            effectOf(FloaterJoinAction.Tos) == FloaterJoinEffect.OpenSheet(JoinFlow.TERMS_OF_SERVICE_URL))
        check("u64 effect: Tc opens the T&C sheet",
            effectOf(FloaterJoinAction.Tc) == FloaterJoinEffect.OpenSheet(JoinFlow.TERMS_AND_CONDITIONS_URL))
        check("u64 effect: Privacy opens the Privacy sheet",
            effectOf(FloaterJoinAction.Privacy) == FloaterJoinEffect.OpenSheet(JoinFlow.PRIVACY_POLICY_URL))
        check("u64 effect: Join prefills the login form via core's CredentialPrefill",
            effectOf(FloaterJoinAction.Join("Ruth Resident", "hunter2")) ==
                FloaterJoinEffect.Prefill(CredentialPrefill("Ruth Resident", "hunter2")))
        check("u64 effect: Rejected shows the honest line",
            effectOf(FloaterJoinAction.Rejected) == FloaterJoinEffect.Reject)
        check("u64 effect: Ignored and NotIntercepted do nothing",
            effectOf(FloaterJoinAction.Ignored) == FloaterJoinEffect.Ignore &&
                effectOf(FloaterJoinAction.NotIntercepted) == FloaterJoinEffect.Ignore)
        check("u64: JoinURL is the single account-creation endpoint (core's constant)",
            JoinFlow.JOIN_URL == "https://join.secondlife.com/")
        check("u64: sheet actions have URLs, close/join do not",
            sheetUrlFor(FloaterJoinAction.Close) == null &&
                sheetUrlFor(FloaterJoinAction.Join("a", "b")) == null)

        // Prefill discipline (spec §6/T18): the password lives only in
        // the form field — the remember-name decision never touches
        // it, and the config store has no password key at all.
        val u64config = AppConfig(username = "Ruth Resident", gridKey = "agni")
        check("u64 T18: same name+grid needs no remember-name write",
            !shouldRememberName("Ruth Resident", "agni", u64config))
        check("u64 T18: a new name triggers the remember-name write",
            shouldRememberName("New Resident", "agni", u64config))
        check("u64 T18: the same name on another grid triggers the remember-name write",
            shouldRememberName("Ruth Resident", "osgrid", u64config))
        check("u64 T18: the config store carries no password key, ever",
            !u64config.toProperties().containsKey("password") &&
                !u64config.toProperties().containsKey("passwd"))
        val u64storeDir = java.nio.file.Files.createTempDirectory("linkpoint-u64-selftest").toFile()
        try {
            val u64saved = AppConfig(username = "Ruth Resident", gridKey = "agni")
            u64saved.save(File(u64storeDir, "linkpoint-pc.properties"))
            val u64reloaded = AppConfig.load(File(u64storeDir, "linkpoint-pc.properties"))
            check("u64 T18: a saved profile round-trips the name and still stores no password",
                u64reloaded.username == "Ruth Resident" &&
                    !u64reloaded.toProperties().containsKey("password"))
        } finally {
            u64storeDir.deleteRecursively()
        }

        // Bridge fallback (T19): no browser, honest line; browser
        // available, no line.
        check("u64 T19: no browser available shows the honest line",
            createAccountUnavailableLine(false) == CREATE_ACCOUNT_NO_BROWSER_LINE)
        check("u64 T19: browser available shows no line",
            createAccountUnavailableLine(true) == null)
        check("u64 forgot-password: no browser shows its own honest line, browser shows none",
            forgotPasswordUnavailableLine(false) == FORGOT_PASSWORD_NO_BROWSER_LINE &&
                forgotPasswordUnavailableLine(true) == null &&
                FORGOT_PASSWORD_NO_BROWSER_LINE != CREATE_ACCOUNT_NO_BROWSER_LINE)

        // ---- U-67: recording-consent privacy flag (bridge-app piece; no network) ----
        // Polarity (spec §2.1 D-U67-4/K-U67-3): the toggle is the
        // opt-out, the stored value is the consent. Default OFF in
        // toggle terms = consent TRUE. The mapping lives in exactly
        // these two functions — never an inline `!` at a call site.
        check("u67 T1/T3: toggle OFF is consent TRUE (the default)",
            consentFromToggle(false) == true && RECORDING_CONSENT_DEFAULT == true)
        check("u67 T2: toggle ON (opted out) is consent FALSE",
            consentFromToggle(true) == false)
        check("u67: the polarity round-trips both ways",
            toggleFromConsent(consentFromToggle(true)) == true &&
                toggleFromConsent(consentFromToggle(false)) == false &&
                toggleFromConsent(true) == false && toggleFromConsent(false) == true)
        check("u67: the stored key is recording_consent",
            RECORDING_CONSENT_KEY == "recording_consent")

        // Store (spec §2.1 D-U67-5/D-U67-6, T1–T5): per-account file,
        // missing/corrupt reads fail safe to the default TRUE, and a
        // load never creates a file.
        val u67storeDir = java.nio.file.Files.createTempDirectory("linkpoint-u67-selftest").toFile()
        try {
            check("u67 T1: fresh install — no key, consent TRUE, no file created by the load",
                RecordingConsentStore.loadConsent("agni", "Test Resident", u67storeDir) == true &&
                    !RecordingConsentStore.settingsFile("agni", "Test Resident", u67storeDir).exists())
            RecordingConsentStore.saveConsent(false, "agni", "Test Resident", u67storeDir)
            check("u67 T2: toggle ON persists consent FALSE",
                RecordingConsentStore.loadConsent("agni", "Test Resident", u67storeDir) == false)
            check("u67 T2: the stored file carries the v1 header and the key",
                RecordingConsentStore.settingsFile("agni", "Test Resident", u67storeDir).readText().contains(
                    "$RECORDING_CONSENT_KEY=false",
                ))
            RecordingConsentStore.saveConsent(true, "agni", "Test Resident", u67storeDir)
            check("u67 T3: toggle OFF persists consent TRUE",
                RecordingConsentStore.loadConsent("agni", "Test Resident", u67storeDir) == true)
            check("u67: the account slug folds the name to lowercase with dashes",
                recordingConsentSlug("agni", "Test Resident") == "agni-test-resident" &&
                    recordingConsentSlug("OSGRID", "  Ruth   Resident ") == "osgrid-ruth-resident" &&
                    recordingConsentSlug("agni", "") == "agni-unknown")
            check("u67: two accounts get two different files",
                RecordingConsentStore.settingsFile("agni", "Test Resident", u67storeDir).name !=
                    RecordingConsentStore.settingsFile("agni", "Other Resident", u67storeDir).name &&
                    RecordingConsentStore.settingsFile("agni", "Test Resident", u67storeDir).name !=
                    RecordingConsentStore.settingsFile("osgrid", "Test Resident", u67storeDir).name)
            File(u67storeDir, "linkpoint-recording-consent-agni-test-resident.txt")
                .writeText("garbage, no key at all\n")
            check("u67: a corrupt file fails safe to consent TRUE (never silently opts out)",
                RecordingConsentStore.loadConsent("agni", "Test Resident", u67storeDir) == true)
            File(u67storeDir, "linkpoint-recording-consent-agni-test-resident.txt")
                .writeText("# linkpoint-recording-consent v1\nrecording_consent=maybe\n")
            check("u67: an unreadable value fails safe to consent TRUE",
                RecordingConsentStore.loadConsent("agni", "Test Resident", u67storeDir) == true)
        } finally {
            u67storeDir.deleteRecursively()
        }

        // Session flag (spec §2.2, T4/T5/T17): pushed once at login
        // from the stored value, cleared on logout; the store key
        // persists. The bridge-side holder IS the session flag until
        // B8.17 lands the core one — no core push is faked.
        val u67session = RecordingConsentSession()
        check("u67 T1: a fresh session flag is consent TRUE",
            u67session.consent == true)
        u67session.apply(false)
        check("u67 T5: the login push applies stored FALSE",
            u67session.consent == false)
        u67session.apply(true)
        check("u67 T5: the login push applies stored TRUE, even when it is the default",
            u67session.consent == true)
        u67session.apply(false)
        u67session.clear()
        check("u67 T17: logout clears the session flag back to the default TRUE",
            u67session.consent == true)
        check("u67 T4: a pre-login flip writes the store only — the session flag is untouched until the push",
            run {
                val dir = java.nio.file.Files.createTempDirectory("linkpoint-u67-t4").toFile()
                try {
                    val holder = RecordingConsentSession()
                    RecordingConsentStore.saveConsent(false, "agni", "Test Resident", dir)
                    holder.consent == true &&
                        RecordingConsentStore.loadConsent("agni", "Test Resident", dir) == false
                } finally {
                    dir.deleteRecursively()
                }
            })

        // Nearby ride-home + count (spec §3/§4, T6/T7/T14/T15):
        // self row only on SL, absent = unknown, never fabricated.
        val u67self = Uuid.fromString("00000000-0000-0000-0000-000000000001")
        val u67strangerA = Uuid.fromString("00000000-0000-0000-0000-000000000002")
        val u67strangerB = Uuid.fromString("00000000-0000-0000-0000-000000000003")
        val u67friend = Uuid.fromString("00000000-0000-0000-0000-000000000004")
        val u67nearby = listOf(
            NearbyAvatar(u67self, "Test Resident", 128, 128, 25, 0.0),
            NearbyAvatar(u67strangerA, "Stranger A", 130, 128, 25, 2.0),
            NearbyAvatar(u67strangerB, null, 140, 140, 25, 17.0),
            NearbyAvatar(u67friend, "Friend", 129, 129, 25, 1.4),
        )
        val u67consents = nearbyRecordingConsents(u67nearby, u67self, false)
        check("u67 T6: the count vector — self opted out, two unknown, one consented — counts exactly 1",
            countOptedOut(u67consents) == 1)
        check("u67 T6/T7: the self row carries the flag, every other row stays unknown (null) — no distribution channel exists",
            u67consents[u67self] == false && u67consents[u67strangerA] == null &&
                u67consents[u67strangerB] == null && u67consents[u67friend] == null)
        check("u67 T7: an unknown row never counts as opted out or consented",
            countOptedOut(mapOf(u67strangerA to null, u67strangerB to null)) == 0)
        check("u67 T6: the self row consents, nobody opted out — the count is 0",
            countOptedOut(nearbyRecordingConsents(u67nearby, u67self, true)) == 0)
        check("u67: an empty nearby list maps to an empty consent map",
            nearbyRecordingConsents(emptyList(), u67self, false).isEmpty())
        check("u67 T15: the pill reads '3 opted out nearby' — a count, never names",
            optedOutCountLabel(3) == "3 opted out nearby" &&
                optedOutCountLabel(0) == "0 opted out nearby" &&
                optedOutCountLabel(1) == "1 opted out nearby")
        check("u67 T14: the count re-reads from the snapshot — a departure leaves it within one refresh",
            countOptedOut(nearbyRecordingConsents(u67nearby.drop(1), u67self, false)) == 0)

        // Grey-shape rule (spec §5 D-U67-12/13/15, T7/T8/T13): the
        // capture-mode override, ordered mute-HIDDEN first, never
        // self, unknown renders normally.
        check("u67 T13: capture mode, avatar opted out, live FULL — SILHOUETTE (the override beats the per-avatar setting)",
            captureRenderDecision(RenderDecision.FULL, isSelf = false, isMuted = false, consent = false) ==
                RenderDecision.SILHOUETTE)
        check("u67 T13: capture mode, avatar opted out AND on the mute list — HIDDEN (the mute list beats everything)",
            captureRenderDecision(RenderDecision.FULL, isSelf = false, isMuted = true, consent = false) ==
                RenderDecision.HIDDEN)
        check("u67 T13: capture mode, SELF opted out — the live decision, never SILHOUETTE",
            captureRenderDecision(RenderDecision.FULL, isSelf = true, isMuted = false, consent = false) ==
                RenderDecision.FULL)
        check("u67 T7: capture mode, avatar unknown — the live decision, never SILHOUETTE",
            captureRenderDecision(RenderDecision.IMPOSTER, isSelf = false, isMuted = false, consent = null) ==
                RenderDecision.IMPOSTER)
        check("u67 T13: capture mode, avatar consents — the live decision",
            captureRenderDecision(RenderDecision.FULL, isSelf = false, isMuted = false, consent = true) ==
                RenderDecision.FULL)
        check("u67 T13: a muted avatar stays HIDDEN even when it consents",
            captureRenderDecision(RenderDecision.FULL, isSelf = false, isMuted = true, consent = true) ==
                RenderDecision.HIDDEN)
        check("u67 T8: the name tag is hidden in the capture frame for an opted-out avatar",
            !captureNameTagVisible(isSelf = false, consent = false))
        check("u67 T8: the name tag stays in the capture frame for a consenting avatar, an unknown avatar, and self",
            captureNameTagVisible(isSelf = false, consent = true) &&
                captureNameTagVisible(isSelf = false, consent = null) &&
                captureNameTagVisible(isSelf = true, consent = false))
        check("u67 T12: the grey is the base's 0.3f jelly grey for MUTE_LIST and DO_NOT_RENDER (the grey the RECORDING_OPT_OUT reason returns when the base half lands)",
            jellyColor(u67self, JellyReason.MUTE_LIST).contentEquals(floatArrayOf(0.3f, 0.3f, 0.3f)) &&
                jellyColor(u67self, JellyReason.DO_NOT_RENDER).contentEquals(floatArrayOf(0.3f, 0.3f, 0.3f)))

        // Honest-limit sentence + scope line (spec §2/§4, T20):
        // verbatim, byte-identical — no paraphrase, no softening.
        check("u67 T20: the honest-limit sentence is verbatim",
            RECORDING_HONEST_LIMIT_SENTENCE == "Other screen-recording programs can't be stopped.")
        check("u67: the Settings scope line is verbatim",
            RECORDING_CONSENT_SCOPE_LINE ==
                "Other Linkpoint viewers that honour this show a grey shape instead of you in their recordings. " +
                "Screen-recording programs outside the viewer can't be stopped.")
        check("u67: the count pill shows only while a recorder is armed — the bridge has none yet, so it stays hidden",
            !isCountPillVisible(false) && isCountPillVisible(true))

        // ---- U-68: movement prediction + remote interpolation (bridge-app piece; no network) ----
        // Scripted vectors only (spec §10 T1–T20). No live interpolation
        // leg is claimed: there is no MotionState, no tick, and no core
        // surface yet — the predict functions below are the pure model
        // the core claim consumes. Goldens recomputed this cycle via
        // system python3 and matched to 1e-6.
        fun u68approx(a: Double, b: Double, eps: Double = 1e-6) = kotlin.math.abs(a - b) < eps
        fun u68vecApprox(a: MotionVec3, b: MotionVec3, eps: Double = 1e-6) =
            u68approx(a.x, b.x, eps) && u68approx(a.y, b.y, eps) && u68approx(a.z, b.z, eps)
        val u68defaults = MotionSettings.SHIPPED_DEFAULTS

        // Shipped defaults (spec §2): VelocityInterpolate ON,
        // PingInterpolate OFF, 3 / 1 / 1.
        check("u68: shipped defaults are VelocityInterpolate ON, PingInterpolate OFF, 3 / 1 / 1",
            u68defaults.velocityInterpolate && !u68defaults.pingInterpolate &&
                u68defaults.interpolationTime == 3.0 && u68defaults.phaseOut == 1.0 &&
                u68defaults.regionCrossingTime == 1.0)
        // Validation (spec §2): any finite non-negative number; no max invented (G-U68-1).
        check("u68: validation accepts 0, 3 and 30 but rejects negative, NaN and infinite",
            isValidMotionSeconds(0.0) && isValidMotionSeconds(3.0) && isValidMotionSeconds(30.0) &&
                !isValidMotionSeconds(-1.0) && !isValidMotionSeconds(Double.NaN) &&
                !isValidMotionSeconds(Double.POSITIVE_INFINITY))
        check("u68: an invalid value falls back to the shipped default, never to a guess",
            sanitisedMotionSeconds(-1.0, 3.0) == 3.0 && sanitisedMotionSeconds(Double.NaN, 1.0) == 1.0 &&
                sanitisedMotionSeconds(30.0, 3.0) == 30.0)

        // T1 — straight-line walk, no acceleration: displacement (1,0,0), velocity unchanged.
        check("u68 T1: straight-line walk, vel (2,0,0), dt 0.5 s — displacement (1.0, 0.0, 0.0), velocity (2.0, 0.0, 0.0)",
            u68vecApprox(
                predictPosition(MotionVec3.ZERO, MotionVec3(2.0, 0.0, 0.0), MotionVec3.ZERO, 0.5),
                MotionVec3(1.0, 0.0, 0.0),
            ) && u68vecApprox(
                predictVelocity(MotionVec3(2.0, 0.0, 0.0), MotionVec3.ZERO, 0.5),
                MotionVec3(2.0, 0.0, 0.0),
            ))
        // T2 — acceleration integration: the 0.5·(dt − 1/45) half-step
        // term is the discriminator — naive vel·dt + 0.5·accel·dt² gives 2.5, not 2.488889.
        check("u68 T2: vel (2,0,0), accel (1,0,0), dt 1.0 s — displacement 2.488889 m, velocity (3.0, 0.0, 0.0)",
            u68approx(
                predictPosition(MotionVec3.ZERO, MotionVec3(2.0, 0.0, 0.0), MotionVec3(1.0, 0.0, 0.0), 1.0).x,
                2.488889,
            ) && u68approx(
                predictVelocity(MotionVec3(2.0, 0.0, 0.0), MotionVec3(1.0, 0.0, 0.0), 1.0).x,
                3.0,
            ))
        // T3 — two-axis.
        check("u68 T3: vel (1,2,0), accel (0.5,0,0), dt 2.0 s — displacement (2.988889, 4.0, 0.0), velocity (2.0, 2.0, 0.0)",
            u68vecApprox(
                predictPosition(MotionVec3.ZERO, MotionVec3(1.0, 2.0, 0.0), MotionVec3(0.5, 0.0, 0.0), 2.0),
                MotionVec3(2.988889, 4.0, 0.0),
            ) && u68vecApprox(
                predictVelocity(MotionVec3(1.0, 2.0, 0.0), MotionVec3(0.5, 0.0, 0.0), 2.0),
                MotionVec3(2.0, 2.0, 0.0),
            ))
        // T4 — at rest: rest stays rest at any dt.
        check("u68 T4: at rest, dt 3.0 s — displacement (0.0, 0.0, 0.0)",
            u68vecApprox(
                predictPosition(MotionVec3.ZERO, MotionVec3.ZERO, MotionVec3.ZERO, 3.0),
                MotionVec3.ZERO,
            ))
        // T5 — deceleration.
        check("u68 T5: vel (3,0,0), accel (-1,0,0), dt 0.25 s — displacement 0.721528 m, velocity (2.75, 0.0, 0.0)",
            u68approx(
                predictPosition(MotionVec3.ZERO, MotionVec3(3.0, 0.0, 0.0), MotionVec3(-1.0, 0.0, 0.0), 0.25).x,
                0.721528,
            ) && u68approx(
                predictVelocity(MotionVec3(3.0, 0.0, 0.0), MotionVec3(-1.0, 0.0, 0.0), 0.25).x,
                2.75,
            ))
        // T6 — ping advance, defaults: delay 0.058333 s, advance 0.116667 m.
        check("u68 T6: ping advance, vel 2 m/s, ping 100 ms, dilation 1.0 — delay 0.058333 s, advance 0.116667 m",
            u68approx(pingAdvanceDelaySeconds(0.1, 1.0, 1.0 / 60.0), 0.058333) &&
                u68approx(pingAdvanceDistance(2.0, 0.1, 1.0, 1.0 / 60.0), 0.116667))
        // T7 — ping advance, slow sim: dilation shrinks the advance even though the ping is longer.
        check("u68 T7: ping advance, vel 2 m/s, ping 200 ms, dilation 0.5 — delay 0.054167 s, advance 0.108333 m",
            u68approx(pingAdvanceDelaySeconds(0.2, 0.5, 1.0 / 60.0), 0.054167) &&
                u68approx(pingAdvanceDistance(2.0, 0.2, 0.5, 1.0 / 60.0), 0.108333))
        // T8 — ping advance, stationary: ping interpolation never moves a stationary object.
        check("u68 T8: ping advance, vel 0 — delay 0.058333 s, advance 0.0 m",
            u68approx(pingAdvanceDelaySeconds(0.1, 1.0, 1.0 / 60.0), 0.058333) &&
                pingAdvanceDistance(0.0, 0.1, 1.0, 1.0 / 60.0) == 0.0)
        // T9 — omega wheel: rotation continues while translation stops.
        check("u68 T9: omega 1.0 rad/s x 2.0 s is 2.0 rad; omega 0.5 rad/s x 3.0 s is 1.5 rad",
            omegaRotationRadians(1.0, 2.0) == 2.0 && omegaRotationRadians(0.5, 3.0) == 1.5)
        // T10 — dilation-scaled frame dt.
        check("u68 T10: frame 1/60 s at dilation 0.5 is 0.008333 s; at dilation 1.0 is 0.016667 s",
            u68approx(effectiveFrameDt(1.0 / 60.0, 0.5), 0.008333) &&
                u68approx(effectiveFrameDt(1.0 / 60.0, 1.0), 0.016667))
        // T11 — phase boundaries (spec §3, D-U68-1): strength 1.0 for
        // t <= 1 s and 0.0 for t >= 3 s, strictly decreasing between.
        // The curve shape is O-U68-4 — the vector asserts the
        // boundaries only, never a curve: inside the taper zone the
        // strength is null, not a guessed value.
        check("u68 T11: phase is FULL at t <= 1 s and STOPPED at t >= 3 s, TAPERING between",
            extrapolationPhase(0.0) == ExtrapolationPhase.FULL &&
                extrapolationPhase(1.0) == ExtrapolationPhase.FULL &&
                extrapolationPhase(2.0) == ExtrapolationPhase.TAPERING &&
                extrapolationPhase(3.0) == ExtrapolationPhase.STOPPED &&
                extrapolationPhase(5.0) == ExtrapolationPhase.STOPPED)
        check("u68 T11: strength is 1.0 in FULL and 0.0 in STOPPED, and null inside the taper zone — no curve is invented",
            extrapolationStrength(0.5) == 1.0 && extrapolationStrength(3.0) == 0.0 &&
                extrapolationStrength(2.0) == null)
        check("u68 T11: a phaseOut larger than interpolationTime does not resurrect the swap — taper start clamps to min(), so the taper zone collapses and full strength runs right up to the 3 s stop",
            extrapolationPhase(2.0, MotionSettings(phaseOut = 5.0, interpolationTime = 3.0)) ==
                ExtrapolationPhase.FULL &&
                extrapolationStrength(2.0, MotionSettings(phaseOut = 5.0, interpolationTime = 3.0)) == 1.0 &&
                extrapolationPhase(3.0, MotionSettings(phaseOut = 5.0, interpolationTime = 3.0)) ==
                ExtrapolationPhase.STOPPED)
        // T12 — late turn update: the rendered avatar snaps back,
        // bounded inside the taper — the correction is visible but
        // small, never a teleport across the region. Scripted: at
        // t = 1.5 s the object is still TAPERING (correcting), not
        // stopped and not at full strength.
        check("u68 T12: at t = 1.5 s after a late turn update the object is still extrapolating (TAPERING), bounded by the phase table",
            extrapolationPhase(1.5) == ExtrapolationPhase.TAPERING &&
                mayExtrapolateObject(
                    selected = false, isStatic = false, circuitAlive = true,
                    secondsSinceUpdate = 1.5, regionCrossingSeconds = 0.0,
                ))
        // T13 — stop: a zero-velocity update halts extrapolation at once.
        check("u68 T13: a zero-velocity update halts extrapolation — predict with vel 0 and accel 0 displaces nothing",
            u68vecApprox(
                predictPosition(MotionVec3(10.0, 0.0, 0.0), MotionVec3.ZERO, MotionVec3.ZERO, 1.0),
                MotionVec3(10.0, 0.0, 0.0),
            ))
        // T14 — 3 s silence: hard stop, no runaway, no drift.
        check("u68 T14: no update for 3 s — hard stop, no extrapolation at or past the cap",
            !mayExtrapolateObject(
                selected = false, isStatic = false, circuitAlive = true,
                secondsSinceUpdate = 3.0, regionCrossingSeconds = 0.0,
            ) && extrapolationPhase(3.0) == ExtrapolationPhase.STOPPED)
        // T15 — region crossing: at most RegionCrossingInterpolationTime (1 s), even if InterpolationTime would allow 3 s.
        check("u68 T15: a region crossing extrapolates for at most 1 s — allowed at 0.5 s, stopped at 1.5 s",
            mayExtrapolateObject(
                selected = false, isStatic = false, circuitAlive = true,
                secondsSinceUpdate = 0.5, regionCrossingSeconds = 0.5,
            ) && !mayExtrapolateObject(
                selected = false, isStatic = false, circuitAlive = true,
                secondsSinceUpdate = 0.5, regionCrossingSeconds = 1.5,
            ))
        // T16 — omega wheel, translation stopped: disabling
        // VelocityInterpolate stops it (spec §2) — and the toggle help
        // line says so verbatim.
        check("u68 T16: the toggle help line is verbatim — \"Turning this off also stops llTargetOmega wheels and spinners.\"",
            MOTION_TOGGLE_HELP_LINE == "Turning this off also stops llTargetOmega wheels and spinners.")
        check("u68 T16: omega keeps rotating after translation phase-out — 0.5 rad/s x 3.0 s is still 1.5 rad",
            omegaRotationRadians(0.5, 3.0) == 1.5)
        // T17 — selected object: never extrapolated, at any t.
        check("u68 T17: a selected object is never extrapolated, even at t = 0.1 s",
            !mayExtrapolateObject(
                selected = true, isStatic = false, circuitAlive = true,
                secondsSinceUpdate = 0.1, regionCrossingSeconds = 0.0,
            ))
        // T18 — static object: never extrapolated.
        check("u68 T18: a static object is never extrapolated, even at t = 0.1 s",
            !mayExtrapolateObject(
                selected = false, isStatic = true, circuitAlive = true,
                secondsSinceUpdate = 0.1, regionCrossingSeconds = 0.0,
            ))
        // T19 — dead circuit: extrapolation stops dead at once.
        check("u68 T19: a dead or blocked circuit stops extrapolation dead at once",
            !mayExtrapolateObject(
                selected = false, isStatic = false, circuitAlive = false,
                secondsSinceUpdate = 0.1, regionCrossingSeconds = 0.0,
            ))
        // T20 — own avatar: the agent position moves only on the sim
        // echo; no client prediction, ever (D-U68-8). Attachments get
        // angular velocity only.
        check("u68 T20: own-avatar agent position is never client-predicted — mayPredictOwnAgentPosition() is false, unconditionally",
            !mayPredictOwnAgentPosition())
        check("u68 T20: attachments get angular velocity only — translation is never allowed for an attachment",
            !translationAllowedForAttachment(true) && translationAllowedForAttachment(false))
        // M2 ship shape (spec §4, D-U68-4/D-U68-5): the honest line is
        // verbatim, one capabilities key, false in M2; the settings
        // JSON carries the shipped defaults; the frame contract takes
        // no now argument and the bridge has no live tick.
        check("u68 M2: the honest line is verbatim — \"Motion smoothing arrives with the 3D view (M3).\"",
            MOTION_HONEST_LINE == "Motion smoothing arrives with the 3D view (M3).")
        check("u68 M2: one capabilities key motion_interpolation, false in M2",
            MOTION_CAPABILITIES_KEY == "motion_interpolation" &&
                motionCapabilitiesJson(false) == "{ \"motion_interpolation\": false }" &&
                motionCapabilitiesJson(true) == "{ \"motion_interpolation\": true }")
        check("u68 M2: the settings JSON carries the shipped defaults under the spec §8 snake_case keys",
            motionSettingsJson() ==
                "{ \"velocity_interpolate\": true, \"ping_interpolate\": false, " +
                "\"interpolation_time\": 3.0, \"phase_out\": 1.0, \"region_crossing_time\": 1.0 }")
        check("u68 M2: the frame contract is one lp_motion_tick() per rendered frame with no now argument — and the bridge has no live tick",
            MotionFrameContract.TICK_NAME == "lp_motion_tick" &&
                !MotionFrameContract.hasLiveTick() &&
                MotionFrameContract.contractLine().contains("no now argument"))
        // Z-clamp primitives (spec §3; height source unpinned G-U68-10/O-U68-7 — heights are caller inputs).
        check("u68: Z-clamp primitives hold a position at the supplied floor and ceiling",
            clampZToFloor(20.0, 25.0) == 25.0 && clampZToFloor(30.0, 25.0) == 30.0 &&
                clampZToCeiling(5000.0, 4096.0) == 4096.0 && clampZToCeiling(100.0, 4096.0) == 100.0)

        // ---- U-69: smooth asset streaming, priority + LOD — STREAMING/PRIORITY half only (bridge-app piece; no network) ----
        // Scripted vectors only (spec §10 T1–T20). No live streaming leg
        // is claimed: the base has no priority surface yet (0
        // updatePriority / virtualSize / BOOST_ hits in commonMain at
        // base 3062b74; TextureFetcher + SculptFetcher unwired,
        // K-U69-1), and the §8 C-ABI names are proposals only — the
        // functions below are the pure model the base claim consumes.
        // Goldens recomputed this cycle via system python3 and matched
        // exactly. The LOD half is NOT re-checked here — T15 calls the
        // landed MeshLod resolver (cycles 13/14) as a cross-check only.
        val u69texId = "00000000-0000-4000-8000-000000000001"
        val u69meshId = "00000000-0000-4000-8000-000000000002"
        // T1 — virtual-size ordering: B completes first; queue order
        // beats arrival order and beats asset size.
        check("u69 T1: virtual size is on-screen pixel area — 1024 drawn at 256 is 65,536 px, 512 drawn at 512 is 262,144 px",
            virtualSize(256, 256) == 65_536L && virtualSize(512, 512) == 262_144L)
        check("u69 T1: queue order beats arrival order — the 262,144 px texture outranks the 65,536 px one whatever arrived first",
            compareStreamingPriority(65_536L, StreamingBoost.WORLD, 262_144L, StreamingBoost.WORLD) == -1 &&
                compareStreamingPriority(262_144L, StreamingBoost.WORLD, 65_536L, StreamingBoost.WORLD) == 1)
        // T2 — distance scaling: twice the distance quarters the area.
        check("u69 T2: distance doubles — projected area quarters (1/d²); no separate distance priority exists",
            virtualSizeAtDistance(262_144L, 2.0) == 65_536L &&
                virtualSizeAtDistance(262_144L, 1.0) == 262_144L)
        // T3 — boost ordering: boost breaks ties, never overrides size.
        check("u69 T3: equal virtual size — ON_DEMAND > AVATAR > UI > WORLD; a world texture at 262,144 px still outranks an avatar texture at 65,536 px",
            compareStreamingPriority(65_536L, StreamingBoost.AVATAR, 65_536L, StreamingBoost.WORLD) == 1 &&
                compareStreamingPriority(65_536L, StreamingBoost.ON_DEMAND, 65_536L, StreamingBoost.AVATAR) == 1 &&
                compareStreamingPriority(65_536L, StreamingBoost.UI, 65_536L, StreamingBoost.WORLD) == 1 &&
                compareStreamingPriority(65_536L, StreamingBoost.AVATAR, 262_144L, StreamingBoost.WORLD) == -1 &&
                compareStreamingPriority(65_536L, StreamingBoost.AVATAR, 65_536L, StreamingBoost.AVATAR) == 0)
        // T4 — discard levels are halving counts, never pixel counts.
        check("u69 T4: discard levels — 1024→512 is 1, →256 is 2, →128 is 3; 2048→512 is 2; 512→512 is 0",
            discardLevel(1024, 512) == 1 && discardLevel(1024, 256) == 2 && discardLevel(1024, 128) == 3 &&
                discardLevel(2048, 512) == 2 && discardLevel(512, 512) == 0)
        // T5 — frame budget: 8 ms at 2 ms/request serves 4 per frame; a 200-texture burst needs ≥ 50 frames.
        check("u69 T5: frame budget — 8 ms at 2 ms/request serves 4 per pump; a 200-texture burst needs 50 frames to drain",
            frameBudgetRequests(8.0, 2.0) == 4 && framesToDrain(200, 4) == 50 &&
                frameBudgetRequests(0.0, 2.0) == 0 && framesToDrain(200, 0) == Int.MAX_VALUE)
        // T6 — on-demand cap: 1 of the texture gate's 2 slots; the scene queue always keeps ≥ 1 slot.
        check("u69 T6: on-demand cap is gate minus one — gate 2 gives cap 1, the scene queue always keeps a slot",
            onDemandCap(TEXTURE_GATE_SLOTS) == ON_DEMAND_CAP && onDemandCap(2) == 1 && onDemandCap(1) == 0)
        // T7 — mesh LOD bytes: header + lowest LOD only, 4,352 B of a 512 KiB asset = 0.83%.
        check("u69 T7: mesh LOD fetch — header 256 B + lowest LOD 4 KiB is 4,352 B of a 512 KiB asset, 0.83%",
            meshLodFetchBytes(256, 4096) == 4_352L && meshLodFetchPercent(4_352L, 512L * 1024L) == 0.83)
        // T8 — reprioritization: B overtakes A as the camera turns; A is demoted, not lost.
        check("u69 T8: reprioritization — A at 100,000 outranks B at 90,000; A fallen to 1,000 loses to B risen to 90,000",
            compareStreamingPriority(100_000L, StreamingBoost.WORLD, 90_000L, StreamingBoost.WORLD) == 1 &&
                compareStreamingPriority(1_000L, StreamingBoost.WORLD, 90_000L, StreamingBoost.WORLD) == -1)
        // T9 — demotion is delay: no priority fall ever drops a request.
        check("u69 T9: demotion is delay — a demoted request is never cancelled for falling in priority",
            !isStreamingCancellationAllowed(StreamingCancelReason.DEMOTION))
        // T10 — U-60 gate: fetching off shows the gate line, and on-demand returns the gate outcome.
        check("u69 T10: U-60 gate — the card shows the gate line, not zeros pretending to be a quiet queue",
            StreamingSnapshot(0, 0, 0, 0, 0L, null, null, 0, 0, ON_DEMAND_CAP, true, true).gateLine() == STREAMING_GATE_LINE &&
                StreamingSnapshot(0, 0, 0, 0, 0L, null, null, 0, 0, ON_DEMAND_CAP, false, true).gateLine() == null)
        check("u69 T10: U-60 gate — an on-demand call with noAssetFetch on returns the gate outcome",
            onDemandOutcome(u69texId, StreamingAssetKind.TEXTURE, emptySet(), ON_DEMAND_CAP, true, false) ==
                OnDemandOutcome.GATE_OFF)
        // T11 — off-screen: virtual size 0 is lowest priority, never dropped while the object is in the region.
        check("u69 T11: off-screen — virtual size 0 is lowest priority, and off-screen is never a cancellation",
            virtualSize(0, 0) == 0L &&
                compareStreamingPriority(0L, StreamingBoost.WORLD, 1_000L, StreamingBoost.WORLD) == -1 &&
                !isStreamingCancellationAllowed(StreamingCancelReason.OFF_SCREEN))
        // T12/T13 — cache-first + failure remembered: the pending count excludes cached and failed ids.
        check("u69 T12/T13: cache-first and failure remembered — pending excludes cached and failed ids",
            visiblePending(setOf("a", "b", "c"), setOf("b"), setOf("c")) == setOf("a") &&
                visiblePending(setOf("a", "b"), emptySet(), emptySet()) == setOf("a", "b"))
        // T14 — release after upload: release drops decoded pixels; a later request re-fetches.
        check("u69 T14: release after upload — the released id leaves the cache and is fetched again only if requested again",
            afterRelease(setOf("a", "b"), "a") == setOf("b") && afterRelease(setOf("a"), "a").isEmpty())
        // T15 — mesh upgrade on approach, resolver cross-check: the
        // d=29/d=28 flip pair matches lod-ui-spec §11 T5 exactly.
        check("u69 T15: resolver cross-check — radius 1, factor 1: d=100 → 0, d=29 → 0, d=28 → 1, d=12 → 2, d=4 → 3",
            MeshLod.selectDetail(100f, 1f) == 0 && MeshLod.selectDetail(29f, 1f) == 0 &&
                MeshLod.selectDetail(28f, 1f) == 1 && MeshLod.selectDetail(12f, 1f) == 2 &&
                MeshLod.selectDetail(4f, 1f) == 3)
        // T16 — region-leave is the only cancellation the design allows.
        check("u69 T16: region-leave is the only cancel — demotion, off-screen and user cancel are all refused",
            isStreamingCancellationAllowed(StreamingCancelReason.REGION_LEAVE) &&
                !isStreamingCancellationAllowed(StreamingCancelReason.DEMOTION) &&
                !isStreamingCancellationAllowed(StreamingCancelReason.OFF_SCREEN) &&
                !isStreamingCancellationAllowed(StreamingCancelReason.USER))
        // T17 — staleness: a snapshot older than 10 s shows "—" on every row with the card-level line.
        check("u69 T17: staleness — 10 s is fresh, past 10 s is stale, with the card-level stale line",
            !isStreamingSnapshotStale(10.0) && isStreamingSnapshotStale(10.5) &&
                streamingStaleLine(12) == "streaming data stale — last update 12s ago")
        // T18 — burst size: 200 textures × avg 256 KiB = 50.0 MiB (illustrative — the arithmetic that makes the queue necessary).
        check("u69 T18: burst size — 200 textures at 256 KiB average is 52,428,800 bytes, 50.0 MiB",
            burstBytes(200, 256L * 1024L) == 52_428_800L &&
                burstBytes(200, 256L * 1024L).toDouble() / (1024.0 * 1024.0) == 50.0)
        // T19 — requested vs decoded discard, separately: decoded coarser than requested is mid-refinement, not broken.
        check("u69 T19: requested vs decoded discard — decoded coarser than requested is mid-refinement, equal is arrived, missing is unknown",
            refinementState(StreamingTopWaiting(u69texId, StreamingAssetKind.TEXTURE, 65_536L, 2, 3)) ==
                RefinementState.MID_REFINEMENT &&
                refinementState(StreamingTopWaiting(u69texId, StreamingAssetKind.TEXTURE, 65_536L, 2, 2)) ==
                RefinementState.ARRIVED &&
                refinementState(StreamingTopWaiting(u69texId, StreamingAssetKind.TEXTURE, 65_536L, null, null)) ==
                RefinementState.UNKNOWN &&
                refinementState(null) == RefinementState.UNKNOWN)
        // T20 — pill count: 12 + 5 + 3 + 0 = 20.
        check("u69 T20: pill count — 12 textures + 5 meshes + 3 materials + 0 sculpts reads \"STREAMING 20 pending\"",
            StreamingSnapshot(12, 5, 3, 0, 0L, null, null, 0, 0, ON_DEMAND_CAP, false, true).pendingTotal() == 20 &&
                StreamingSnapshot(12, 5, 3, 0, 0L, null, null, 0, 0, ON_DEMAND_CAP, false, true).pillText() ==
                "STREAMING 20 pending" &&
                StreamingSnapshot(12, 5, 3, 0, 0L, null, null, 0, 0, ON_DEMAND_CAP, false, true).isPillVisible(true) &&
                !StreamingSnapshot(12, 5, 3, 0, 0L, null, null, 0, 0, ON_DEMAND_CAP, false, true).isPillVisible(false) &&
                StreamingSnapshot(0, 0, 0, 0, 0L, null, null, 0, 0, ON_DEMAND_CAP, false, true).pillText() == null)
        // Snapshot honesty (§3.2): "—" before the first real arrival, never a zero that means "measured zero".
        check("u69 honesty: before the first arrival every row is \"—\"; after arrival a zero is a real zero",
            StreamingSnapshot(0, 0, 0, 0, 0L, null, null, 0, 0, ON_DEMAND_CAP, false, false).displayCount(0) == "—" &&
                StreamingSnapshot(0, 0, 0, 0, 0L, null, null, 0, 0, ON_DEMAND_CAP, false, false).displayBytes() == "—" &&
                StreamingSnapshot(0, 0, 0, 0, 0L, null, null, 0, 0, ON_DEMAND_CAP, false, true).displayCount(0) == "0" &&
                StreamingSnapshot(5, 0, 0, 0, 1234L, null, null, 0, 0, ON_DEMAND_CAP, false, true).displayCount(5) == "5" &&
                StreamingSnapshot(5, 0, 0, 0, 1234L, null, null, 0, 0, ON_DEMAND_CAP, false, true).displayBytes() == "1234")
        check("u69 honesty: budget is \"—\" until the pump lands; top-waiting is \"—\" when the queue is empty, else short id · kind · size",
            StreamingSnapshot(0, 0, 0, 0, 0L, null, null, 0, 0, ON_DEMAND_CAP, false, true).displayBudgetMs() == "—" &&
                StreamingSnapshot(0, 0, 0, 0, 0L, null, 8, 0, 0, ON_DEMAND_CAP, false, true).displayBudgetMs() == "8" &&
                StreamingSnapshot(0, 0, 0, 0, 0L, null, null, 0, 0, ON_DEMAND_CAP, false, true).displayTopWaiting() == "—" &&
                StreamingSnapshot(1, 0, 0, 0, 0L, StreamingTopWaiting(u69texId, StreamingAssetKind.TEXTURE, 65_536L, null, null), null, 0, 0, ON_DEMAND_CAP, false, true).displayTopWaiting() == "00000000… · texture · 65536 px")
        // Verbatim lines (spec §3.1/§4/§9 — byte-identical, no paraphrase, no softening).
        check("u69 verbatim: the on-demand honest-limit sentence is verbatim",
            STREAMING_ON_DEMAND_HONEST_LIMIT == "On-demand fetch jumps the queue; it cannot make the grid serve faster.")
        check("u69 verbatim: the budget row's honest line is verbatim",
            STREAMING_BUDGET_NOT_CONNECTED_LINE == "Frame-budget pump arrives with the priority queue (U-69 base claim)")
        check("u69 verbatim: the NETWORK pointer sentence is verbatim",
            STREAMING_NETWORK_POINTER_LINE == "Maximum Bandwidth stays DISABLED — the streaming card on Diagnostics · 5020 shows the queue until the bandwidth-adaptation claim lands.")
        check("u69 verbatim: the Cache pointer sentence is verbatim",
            STREAMING_CACHE_POINTER_LINE == "Streaming priority for these rows is the U-69 surface; the rows themselves stay NOT CONNECTED until their fetchers are wired.")
        // Capabilities (§8.1): all eight keys false in M2 — the milestone-true rule, never true when only specced.
        check("u69 M2: all eight streaming capabilities are false — the settings key is \"streaming\"",
            StreamingCapabilities.m2().allFalse() && STREAMING_CAPABILITIES_KEY == "streaming" &&
                streamingCapabilitiesJson(StreamingCapabilities.m2()) ==
                "{ \"priority_queue\": false, \"live_reprioritization\": false, \"on_demand\": false, " +
                "\"discard_refinement\": false, \"frame_budget_pump\": false, \"persistent_cache\": false, " +
                "\"bandwidth_adaptation\": false, \"mesh_lod_fetch\": false }")
        // On-demand contract (§4/§8.3): one-shot, idempotent, textures only, M2 contract-only, cap-bound.
        check("u69 on-demand: malformed id, gate, M2, non-texture, in-flight, cap-full and clean cases each return their own outcome",
            onDemandOutcome("not-a-uuid", StreamingAssetKind.TEXTURE, emptySet(), ON_DEMAND_CAP, false, false) ==
                OnDemandOutcome.INVALID_ID &&
                onDemandOutcome(u69texId, StreamingAssetKind.TEXTURE, emptySet(), ON_DEMAND_CAP, false, true) ==
                OnDemandOutcome.UNSUPPORTED_M2 &&
                onDemandOutcome(u69meshId, StreamingAssetKind.MESH, emptySet(), ON_DEMAND_CAP, false, false) ==
                OnDemandOutcome.UNSUPPORTED_NON_TEXTURE &&
                onDemandOutcome(u69texId, StreamingAssetKind.TEXTURE, setOf(u69texId), ON_DEMAND_CAP, false, false) ==
                OnDemandOutcome.ALREADY_IN_FLIGHT &&
                onDemandOutcome(u69texId, StreamingAssetKind.TEXTURE, setOf(u69meshId), ON_DEMAND_CAP, false, false) ==
                OnDemandOutcome.BUSY_CAP_FULL &&
                onDemandOutcome(u69texId, StreamingAssetKind.TEXTURE, emptySet(), ON_DEMAND_CAP, false, false) ==
                OnDemandOutcome.QUEUED)
        // Frame contract (§5.1/§7): one lp_streaming_tick() per rendered frame, no now argument — the bridge has no live tick.
        check("u69 M2: the frame contract is one lp_streaming_tick() per rendered frame with no now argument — and the bridge has no live tick",
            StreamingFrameContract.TICK_NAME == "lp_streaming_tick" &&
                !StreamingFrameContract.hasLiveTick() &&
                StreamingFrameContract.contractLine().contains("no now argument"))

            // hs_err_pid18096.log (Nov 30, 2026): freeing a JAWT surface
            // that was never created segfaults natively — the dispose
            // gate is the decision table that prevents it.
            check(
                "teardown: a never-created GL surface is never freed",
                !shouldFreeGlSurface(surfaceCreated = false, displayable = false) &&
                    !shouldFreeGlSurface(surfaceCreated = false, displayable = true),
            )
            check(
                "teardown: a created surface is freed only while displayable",
                shouldFreeGlSurface(surfaceCreated = true, displayable = true) &&
                    !shouldFreeGlSurface(surfaceCreated = true, displayable = false),
            )

            check(
                "startup log line carries the version",
                startupLogLine().startsWith("Linkpoint PC starting") &&
                    startupLogLine().contains(LINKPOINT_PC_VERSION),
            )
        }

        // ---- U-63: i18n — English / French / Japanese UI (bridge-app piece; no network) ----
        // Scripted vectors only, against the landed core surface
        // (linkpoint-base b72d1104). No live leg is claimed: the
        // UpdateAgentLanguage POST is pinned as a body shape only —
        // OpenSim 0.9.3.0 does not offer the cap, and the WinUI .resw
        // files are verified by winui/generate_resw.py --check-only,
        // not by this selftest (they are repo files, not jar content).
        // The resolve-ladder vectors mirror the core's
        // LanguageResolverTest; the preference vectors mirror the
        // core's LanguagePreferenceTest — the bridge asserts the same
        // behaviour through the shell's own store + picker model.
        check("u63: the core inventory holds 346 keys and all three catalogues are complete",
            StringKeys.COUNT == 346 && StringsTable.coverage("en") == 346 &&
                StringsTable.coverage("fr") == 346 && StringsTable.coverage("ja") == 346 &&
                StringsTable.missing("fr").isEmpty() && StringsTable.missing("ja").isEmpty())
        check("u63: en text is word-for-word the old literals for the sampled keys",
            StringsTable.text(StringKeys.COMMON_ACCEPT, "en") == "Accept" &&
                StringsTable.text(StringKeys.CHAT_SEND_MESSAGE, "en") == "Send message")
        check("u63: a missing key falls back to the key itself, never to blank",
            StringsTable.text("no.such.key", "fr") == "no.such.key" &&
                StringsTable.text("no.such.key", "ja") == "no.such.key")
        check("u63: variables substitute in every language (fr/ja keep the {name} placeholder)",
            StringsTable.text(StringKeys.CAMERA_PRESET_NOT_FOUND, "en", mapOf("name" to "Rear View")) ==
                "No camera preset named \"Rear View\"" &&
                StringsTable.text(StringKeys.CAMERA_PRESET_NOT_FOUND, "fr", mapOf("name" to "Rear View"))
                    .contains("Rear View") &&
                StringsTable.text(StringKeys.CAMERA_PRESET_NOT_FOUND, "ja", mapOf("name" to "Rear View"))
                    .contains("Rear View"))

        // Resolve ladder (core LanguageResolverTest vectors, via the bridge's own call path).
        check("u63: default follows the system language — fr-FR resolves fr, ja-JP resolves ja, en-US resolves en",
            LanguageResolver.resolve("default", "fr-FR") == "fr" &&
                LanguageResolver.resolve("default", "ja-JP") == "ja" &&
                LanguageResolver.resolve("default", "en-US") == "en")
        check("u63: an unshipped system language falls back to English",
            LanguageResolver.resolve("default", "de-DE") == "en")
        check("u63: the saved choice wins over the system language",
            LanguageResolver.resolve("fr", "ja-JP") == "fr" &&
                LanguageResolver.resolve("ja", "fr-FR") == "ja" &&
                LanguageResolver.resolve("en", "fr-FR") == "en")
        check("u63: regional mappings never swap scripts — zh-CN reads zh-Hans, zh-TW reads zh-Hant",
            LanguageResolver.mapRegional("zh-CN") == "zh-Hans" &&
                LanguageResolver.mapRegional("zh-TW") == "zh-Hant" &&
                LanguageResolver.mapRegional("zh-HK") == "zh-Hant")
        check("u63: pt-PT reads pt-BR when its own catalogue is missing; no/nn read nb",
            LanguageResolver.resolve("pt-PT", "pt-PT", listOf("en", "fr", "ja", "pt-BR")) == "pt-BR" &&
                LanguageResolver.mapRegional("no") == "nb" &&
                LanguageResolver.mapRegional("nn") == "nb")
        check("u63: en-AU tries en-GB before en; en-CA selects en",
            LanguageResolver.resolve("default", "en-AU", listOf("en", "en-GB", "fr", "ja")) == "en-GB" &&
                LanguageResolver.resolve("default", "en-CA", listOf("en", "en-GB", "fr", "ja")) == "en")
        check("u63: the grid code is the first subtag — zh-Hans and zh-Hant both grid as zh, pt-BR as pt",
            LanguageResolver.gridCode("zh-Hans") == "zh" &&
                LanguageResolver.gridCode("zh-Hant") == "zh" &&
                LanguageResolver.gridCode("pt-BR") == "pt" &&
                LanguageResolver.gridCode("fr") == "fr")
        check("u63: native names follow Aurora's convention — Français, 日本語, English (US)",
            LanguageResolver.nativeName("fr") == "Français" &&
                LanguageResolver.nativeName("ja") == "日本語" &&
                LanguageResolver.nativeName("en") == "English (US)")

        // Preference round-trip through the core format (serialize/parse).
        val u63pref = LanguagePreference(language = "ja", languageIsPublic = false)
        check("u63: the preference serializes in the v1 format and parses back identically",
            u63pref.serialize().startsWith("# linkpoint-language-preference v1") &&
                LanguagePreference.parse(u63pref.serialize()) == u63pref)
        check("u63: a corrupt file fails safe to the defaults — system language, public, no purge",
            LanguagePreference.parse("language=\nlanguage_is_public=maybe\npurge_cache_on_next_startup=maybe\n") ==
                LanguagePreference.DEFAULT)
        check("u63: an unknown language code is kept verbatim by the parse and resolves to English",
            LanguagePreference.parse("language=de\n").language == "de" &&
                LanguageResolver.resolve("de", "fr-FR") == "en")
        check("u63: the purge flag is set only when the resolved language changes",
            languageChangeNeedsPurge("fr", "ja") &&
                !languageChangeNeedsPurge("fr", "fr") &&
                languageChangeNeedsPurge("en", "fr"))

        // Cap POST shape (the body the core's updateAgentLanguage() builds — pinned here, never POSTed here).
        check("u63: the agent-language POST body is {language, language_is_public} with the grid code",
            agentLanguagePostBody("fr", true) == mapOf("language" to "fr", "language_is_public" to true) &&
                agentLanguagePostBody("zh-Hans", false) == mapOf("language" to "zh", "language_is_public" to false) &&
                agentLanguagePostBody("ja", true)["language"] == "ja")
        check("u63: the POST body keys are exactly the two the core sends — no extra keys",
            agentLanguagePostBody("en", true).keys == setOf("language", "language_is_public"))

        // Picker model: rows, labels, code mapping.
        val u63options = languagePickerOptions("fr-FR")
        check("u63: the picker has four rows — System default first, then en/fr/ja",
            u63options.size == 4 && u63options[0].code == "default" &&
                u63options.map { it.code } == listOf("default", "en", "fr", "ja"))
        check("u63: the System default row names the resolved system language",
            u63options[0].label == "System default (Français)")
        check("u63: the catalogue rows carry Aurora's native names",
            u63options[1].label == "English (US)" && u63options[2].label == "Français" &&
                u63options[3].label == "日本語")
        check("u63: a label maps back to its stored code, never the label itself",
            languageCodeForPickerLabel(u63options, "日本語") == "ja" &&
                languageCodeForPickerLabel(u63options, "Français") == "fr" &&
                languageCodeForPickerLabel(u63options, "System default (Français)") == "default" &&
                languageCodeForPickerLabel(u63options, "not a row") == "default")
        check("u63: the picker index follows the stored code; an unknown code falls back to System default",
            pickerIndexForPreference(u63options, LanguagePreference(language = "ja")) == 3 &&
                pickerIndexForPreference(u63options, LanguagePreference(language = "default")) == 0 &&
                pickerIndexForPreference(u63options, LanguagePreference(language = "de")) == 0)

        // Per-account store round-trip through a scratch dir (removed afterwards).
        val u63storeDir = java.nio.file.Files.createTempDirectory("linkpoint-u63-selftest").toFile()
        try {
            check("u63: fresh install — no file, defaults, and the load creates no file",
                LanguagePreferenceStore.loadPreference("agni", "Test Resident", u63storeDir) ==
                    LanguagePreference.DEFAULT &&
                    !LanguagePreferenceStore.settingsFile("agni", "Test Resident", u63storeDir).exists())
            LanguagePreferenceStore.savePreference(
                LanguagePreference(language = "ja", languageIsPublic = false),
                "agni", "Test Resident", u63storeDir,
            )
            check("u63: the saved preference round-trips through the per-account file",
                LanguagePreferenceStore.loadPreference("agni", "Test Resident", u63storeDir) ==
                    LanguagePreference(language = "ja", languageIsPublic = false))
            check("u63: the stored file carries the v1 header and the core's keys",
                LanguagePreferenceStore.settingsFile("agni", "Test Resident", u63storeDir).readText().contains(
                    "# linkpoint-language-preference v1",
                ) && LanguagePreferenceStore.settingsFile("agni", "Test Resident", u63storeDir).readText().contains(
                    "language=ja",
                ) && LanguagePreferenceStore.settingsFile("agni", "Test Resident", u63storeDir).readText().contains(
                    "language_is_public=false",
                ))
            check("u63: the account slug folds the name to lowercase with dashes",
                languagePreferenceSlug("agni", "Test Resident") == "agni-test-resident")
            check("u63: two accounts get two different files",
                LanguagePreferenceStore.settingsFile("agni", "Test Resident", u63storeDir).name !=
                    LanguagePreferenceStore.settingsFile("agni", "Other Resident", u63storeDir).name)
            LanguagePreferenceStore.savePreference(
                LanguagePreference(language = "fr", languageIsPublic = true, purgeCacheOnNextStartup = true),
                "agni", "Test Resident", u63storeDir,
            )
            check("u63: the purge flag survives the store round-trip (the shell clears it only after purging)",
                LanguagePreferenceStore.loadPreference("agni", "Test Resident", u63storeDir)
                    .purgeCacheOnNextStartup)
        } finally {
            u63storeDir.deleteRecursively()
        }

        // .resw catalogue position (constants only — the files are verified by generate_resw.py --check-only).
        check("u63: the .resw catalogue position is winui/Strings/<lang>/Resources.resw, generated never hand-edited",
            RESW_DIR == "winui/Strings" && RESW_FILE_NAME == "Resources.resw" &&
                RESW_GENERATOR == "winui/generate_resw.py")
        check("u63: the honest line is verbatim — the bridge window stays in English",
            LANGUAGE_HONEST_LINE ==
                "Sets the interface language for the core and the future WinUI shell. " +
                "This bridge window stays in English — its own labels are not retranslated yet.")
        // Mirror cycle 27 (WinUI 3 LANGUAGE section spec): the re-POST
        // decision, the purge line, and the status grid line (T10–T12).
        check("u63: a public-only flip needs the shell re-POST (D-U63-C4) — the core alone would not POST",
            languageApplyNeedsRepost(
                LanguagePreference(language = "en", languageIsPublic = true),
                LanguagePreference(language = "en", languageIsPublic = false), "en-US",
            ) &&
                languageApplyNeedsRepost(
                    LanguagePreference(language = "default", languageIsPublic = true),
                    LanguagePreference(language = "fr", languageIsPublic = false), "fr-FR",
                ) &&
                !languageApplyNeedsRepost(
                    LanguagePreference(language = "en", languageIsPublic = true),
                    LanguagePreference(language = "fr", languageIsPublic = true), "en-US",
                ) &&
                !languageApplyNeedsRepost(
                    LanguagePreference(language = "en", languageIsPublic = true),
                    LanguagePreference(language = "en", languageIsPublic = true), "en-US",
                ))
        check("u63: the re-POST body carries the resolved language with the flipped public flag (T10)",
            agentLanguagePostBody("en", false) ==
                mapOf("language" to "en", "language_is_public" to false))
        check("u63: the purge line is verbatim and claims no purge — shown only while the flag reads 1 (D-LANG-6)",
            LANGUAGE_PURGE_LINE == "Names will re-translate on next start.")
        check("u63: the status grid line is 'told now' in-session, 'told when you connect' pre-login (K-LANG-5)",
            languageStatusGridLine(true) == "The grid is told now." &&
                languageStatusGridLine(false) == "The grid is told when you connect.")

        runMinimapChecks()
        runGlowChecks()
        runGlowFaceChecks()
        runU65Checks()
        runAssetBlacklistChecks()
        runAnimationOverrideChecks()
        runPoserChecks()
        runPhotoToolsChecks()
        runShAmbientChecks()
        runChatHistoryChecks()
        runGameControlChecks()
        runAmblitChecks()
        runMaterialEditorChecks()
        runViewerModeChecks()
        runRenderComplexityChecks()
        runObjectMediaChecks()
        runMediaPlaybackChecks()
        runBugReportChecks()
        runPersistenceChecks()

        println("================================")
        return if (failures == 0) {
            println("ALL CHECKS PASSED")
            0
        } else {
            println("SELFTEST FAILED: $failures check(s) failed")
            1
        }
    }
    /** The U-51 checks (mirror cycle 50) — the Asset Blacklist manager
     * + the Area Search blacklist/teleport actions + the Pass-1
     * isHidden enforcement hookup. Pure helpers + the per-account
     * store only (a temp dir, deleted after); the panels themselves
     * are compile-verified and their live behaviour is Joe-gated. */
    private fun runAssetBlacklistChecks() {
        val meshId = Uuid.fromString("dddddddd-dddd-dddd-dddd-dddddddddd01")
        val texId = Uuid.fromString("dddddddd-dddd-dddd-dddd-dddddddddd02")
        val matId = Uuid.fromString("dddddddd-dddd-dddd-dddd-dddddddddd03")
        val sndId = Uuid.fromString("dddddddd-dddd-dddd-dddd-dddddddddd04")
        val objId = Uuid.fromString("dddddddd-dddd-dddd-dddd-dddddddddd05")

        check("blacklist file: per-account name uses the shared slug",
            blacklistFileName("agni", "Lyra Sunspire") == "asset-blacklist-agni-lyra-sunspire.txt" &&
                blacklistFileName("agni", "") == "asset-blacklist-agni-unknown.txt")
        val meshObj = app.linkpoint.core.scene.SimObject(
            42, objId,
            sculpt = app.linkpoint.core.scene.SculptInfo(meshId, 5),
            textures = app.linkpoint.core.scene.TextureEntry(
                app.linkpoint.core.scene.FaceAppearance(texId, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                emptyMap(),
            ),
            materialIds = mapOf(0 to matId),
            sound = app.linkpoint.core.scene.ObjectSound(sndId, 1f, 0, 0f),
        )
        check("blacklist pick: sculpt/mesh first, ahead of texture, material and sound",
            firstBlacklistCandidate(meshObj) == meshId)
        val texOnlyObj = app.linkpoint.core.scene.SimObject(
            43, objId,
            textures = app.linkpoint.core.scene.TextureEntry(
                app.linkpoint.core.scene.FaceAppearance(texId, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                emptyMap(),
            ),
            sound = app.linkpoint.core.scene.ObjectSound(sndId, 1f, 0, 0f),
        )
        check("blacklist pick: texture next when there is no sculpt/mesh",
            firstBlacklistCandidate(texOnlyObj) == texId)
        val soundOnlyObj = app.linkpoint.core.scene.SimObject(
            44, objId, sound = app.linkpoint.core.scene.ObjectSound(sndId, 1f, 0, 0f),
        )
        check("blacklist pick: a sound asset is never a candidate — blacklisting hides, it does not mute",
            firstBlacklistCandidate(soundOnlyObj) == null)
        check("blacklist pick: an object with no assets has no candidate",
            firstBlacklistCandidate(app.linkpoint.core.scene.SimObject(45, objId)) == null)
        val hit = app.linkpoint.core.scene.AreaHit(meshObj, null, 12.34f, null)
        check("area line: blacklisted marker appended, derendered marker kept separate",
            areaHitLine(hit, derendered = false, blacklisted = true).endsWith("(blacklisted)") &&
                areaHitLine(hit, derendered = true, blacklisted = false).endsWith("(derendered)") &&
                areaHitLine(hit, derendered = false, blacklisted = false) == "Object 42 — 12.3 m")
        // The per-account file round-trip (temp dir, deleted after):
        // the core's line format survives a shell save + load, a
        // missing file reads null (first run), and a foreign
        // (Firestorm-XML-shaped) file yields an empty set, not an error.
        val dir = java.nio.file.Files.createTempDirectory("lp-u51-").toFile()
        try {
            val list = app.linkpoint.core.scene.AssetBlacklist()
            list.add(texId); list.add(meshId)
            val text = list.serialize()
            check("blacklist file: the core's serialised form carries the v1 header and sorted ids",
                text.startsWith("# linkpoint-asset-blacklist v1\n") &&
                    text.indexOf(meshId.toString()) < text.indexOf(texId.toString()))
            AssetBlacklistStore.blacklistFile("agni", "Lyra Sunspire", dir).writeText(text)
            val back = AssetBlacklistStore.readText("agni", "Lyra Sunspire", dir)
            val restored = app.linkpoint.core.scene.AssetBlacklist.deserialize(back ?: "")
            check("blacklist file: save + load round-trips the set",
                restored.snapshot().toSet() == setOf(meshId, texId))
            check("blacklist file: a missing file reads null — the normal first-run state",
                AssetBlacklistStore.readText("agni", "Nobody Here", dir) == null)
            check("blacklist file: a foreign file yields an empty set, never an error",
                app.linkpoint.core.scene.AssetBlacklist.deserialize("<llsd><map></map></llsd>").snapshot().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The U-52 checks (mirror cycle 52) — the Animation Override
     * shell wiring: the 26-state table + built-in UUID pins, the engine
     * verbs the bridge panel drives (enable / cycle / reassert /
     * update-state / disable), the core LLSD serial form, the
     * per-account store, and the Firestorm folder-name encodings.
     * Pure engine + serial-form checks only (a temp dir, deleted
     * after); the panel itself is compile-verified and its live
     * behaviour is Joe-gated (no grid leg in this sandbox). */
    private fun runAnimationOverrideChecks() {
        val stand1 = app.linkpoint.base.Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa1")
        val stand2 = app.linkpoint.base.Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa2")
        val stand3 = app.linkpoint.base.Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa3")
        val always1 = app.linkpoint.base.Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaab1")
        val always2 = app.linkpoint.base.Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaab2")
        val walk1 = app.linkpoint.base.Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaac1")
        val walkTrack1 = app.linkpoint.base.Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaac2")
        val walkTrack2 = app.linkpoint.base.Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaac3")
        val type1 = app.linkpoint.base.Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaad1")
        fun testSet(randomStand: Boolean = false): AoSet = AoSet(
            name = "Test Set",
            sitOverride = true,
            smart = true,
            states = mapOf(
                AoState.STANDING to AoStateConfig(
                    AoState.STANDING, cycle = true, random = randomStand, cycleTime = 5f,
                    steps = listOf(
                        AoStep("S1", members = listOf(AoAnimation("Stand One", stand1))),
                        AoStep("S2", members = listOf(AoAnimation("Stand Two", stand2))),
                    ),
                ),
                AoState.ALWAYS to AoStateConfig(
                    AoState.ALWAYS, cycle = true, cycleTime = 10f,
                    steps = listOf(
                        AoStep("A1", members = listOf(AoAnimation("Always One", always1))),
                        AoStep("A2", members = listOf(AoAnimation("Always Two", always2))),
                    ),
                ),
                AoState.WALKING to AoStateConfig(
                    AoState.WALKING,
                    steps = listOf(
                        AoStep("W1", members = listOf(AoAnimation("Walk One", walk1))),
                    ),
                    tracks = listOf(
                        AoTrack(
                            "Walk Track", cycle = true, cycleTime = 3f,
                            animations = listOf(
                                AoAnimation("Track One", walkTrack1),
                                AoAnimation("Track Two", walkTrack2),
                            ),
                        ),
                    ),
                ),
                AoState.TYPING to AoStateConfig(
                    AoState.TYPING,
                    steps = listOf(
                        AoStep("T1", members = listOf(AoAnimation("Type One", type1))),
                    ),
                ),
            ),
        )
        fun signal(vararg ids: Uuid): List<AoSignaled> =
            ids.map { AoSignaled(it, 1, null) }
        val stand = BuiltInAnimations.STAND
        val type = BuiltInAnimations.TYPE

        check("ao table: 26 states, Always last with a null remap id",
            AoState.entries.size == 26 &&
                AoState.entries.last() == AoState.ALWAYS &&
                AoState.ALWAYS.remapId == null &&
                AoState.STANDING.remapId == stand)
        check("ao table: built-in UUIDs pinned to the official viewer values",
            stand == Uuid.fromString("2408fe9e-df1d-1d7d-f4ff-1384fa7b350f") &&
                BuiltInAnimations.WALK == Uuid.fromString("6ed24bd8-91aa-4b12-ccc7-c97c857ab4e0") &&
                BuiltInAnimations.SIT == Uuid.fromString("1a5fe8ac-a804-8a5d-7cbd-56bd83184568") &&
                type == Uuid.fromString("c541c47f-e0c0-058b-ad1a-d6ae3a4584d9"))
        check("ao table: byRemapId maps SIT_GROUND to Sitting On Ground, zero and unknown ids to null",
            AoState.byRemapId(BuiltInAnimations.SIT_GROUND) == AoState.SITTING_ON_GROUND &&
                AoState.byRemapId(Uuid.ZERO) == null &&
                AoState.byRemapId(Uuid.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")) == null)
        check("ao table: byName resolves ZHAO-II alternates, unknown names to null",
            AoState.byName("Stand.1") == AoState.STANDING &&
                AoState.byName("Walk.N") == AoState.WALKING &&
                AoState.byName("Swim.U") == AoState.SWIMMING_UP &&
                AoState.byName("No Such State") == null)

        // The built-in is stopped ONLY on enable, never on the normal
        // override start path: enable with no motion signaled, then
        // signal STAND — the start toggles carry the replacement and
        // no STOP for STAND.
        val engine = AoEngine(clock = { 0.0 })
        engine.selectSet(testSet())
        val enableToggles = engine.enable()
        val startToggles = engine.onSignaled(signal(stand))
        check("ao engine: the normal start path never stops the built-in — only enable does",
            startToggles.none { it == AoToggle(stand, false) } &&
                startToggles.any { it == AoToggle(stand2, true) })
        check("ao engine: enable after a signal stops the overridden built-in exactly once",
            run {
                val e2 = AoEngine(clock = { 0.0 })
                e2.selectSet(testSet())
                e2.onSignaled(signal(stand))
                e2.enable().count { it == AoToggle(stand, false) } == 1
            })
        check("ao engine: cycling first play is step 1, not step 0 (the Firestorm off-by-one)",
            startToggles.any { it == AoToggle(stand2, true) } &&
                startToggles.none { it == AoToggle(stand1, true) })
        val nextToggles = engine.cycle(CycleMode.NEXT)
        val prevToggles = engine.cycle(CycleMode.PREVIOUS)
        check("ao engine: cycle next walks to step 0, cycle previous walks back to step 1",
            nextToggles.any { it == AoToggle(stand1, true) } &&
                nextToggles.any { it == AoToggle(stand2, false) } &&
                prevToggles.any { it == AoToggle(stand2, true) } &&
                prevToggles.any { it == AoToggle(stand1, false) })
        check("ao engine: Always starts ONE step, not all steps together",
            enableToggles.any { it == AoToggle(always2, true) } &&
                enableToggles.none { it == AoToggle(always1, true) })
        check("ao engine: the Always step cycles one step at a time on its timer",
            run {
                var now = 0.0
                val e3 = AoEngine(clock = { now })
                e3.selectSet(testSet())
                e3.enable()
                now = 10.0
                val ticked = e3.tick(now)
                ticked.any { it == AoToggle(always1, true) } &&
                    ticked.any { it == AoToggle(always2, false) }
            })
        check("ao engine: random picks are uniform with repeats allowed (seeded run varies, both steps appear)",
            run {
                val e4 = AoEngine(clock = { 0.0 }, random = kotlin.random.Random(1234))
                e4.selectSet(testSet(randomStand = true))
                e4.enable()
                val picks = mutableListOf<Uuid>()
                repeat(30) {
                    val t = e4.onSignaled(signal(stand))
                    t.firstOrNull { it.start && (it.animationId == stand1 || it.animationId == stand2) }
                        ?.let { picks += it.animationId }
                    e4.onSignaled(emptyList())
                }
                picks.size == 30 &&
                    picks.all { it == stand1 || it == stand2 } &&
                    picks.toSet() == setOf(stand1, stand2) &&
                    picks.zipWithNext().any { (a, b) -> a == b }
            })
        check("ao engine: disable stops the AO animations and restores the Linden one",
            run {
                val off = engine.disable()
                off.any { it == AoToggle(stand2, false) } &&
                    off.any { it == AoToggle(always2, false) } &&
                    off.any { it == AoToggle(stand, true) }
            })
        check("ao engine: updateAoState re-syncs a playing state from its current step",
            run {
                val e5 = AoEngine(clock = { 0.0 })
                e5.selectSet(testSet())
                e5.enable()
                e5.onSignaled(signal(stand))
                val synced = e5.updateAoState(
                    AoState.STANDING,
                    AoStateConfig(
                        AoState.STANDING,
                        steps = listOf(
                            AoStep("S3", members = listOf(AoAnimation("Stand Three", stand3))),
                        ),
                    ),
                )
                synced.any { it == AoToggle(stand2, false) } &&
                    synced.any { it == AoToggle(stand3, true) }
            })
        check("ao engine: reassertAlways re-sends missing Always animations only (full re-send when asked)",
            run {
                val e6 = AoEngine(clock = { 0.0 })
                e6.selectSet(testSet())
                e6.enable()
                e6.reassertAlways(emptySet(), onlyIfMissing = true) == listOf(AoToggle(always2, true)) &&
                    e6.reassertAlways(setOf(always2), onlyIfMissing = true).isEmpty() &&
                    e6.reassertAlways(setOf(always2), onlyIfMissing = false) == listOf(AoToggle(always2, true))
            })
        check("ao engine: TYPE is an overlay — it starts and stops without touching the posture step",
            run {
                val e7 = AoEngine(clock = { 0.0 })
                e7.selectSet(testSet())
                e7.enable()
                e7.onSignaled(signal(stand))
                val typed = e7.onSignaled(signal(stand, type))
                val untyped = e7.onSignaled(signal(stand))
                typed.any { it == AoToggle(type1, true) } &&
                    stand2 in e7.playing &&
                    untyped.any { it == AoToggle(type1, false) } &&
                    stand2 in e7.playing
            })

        // The core LLSD serial form: round-trip + tolerant read.
        val set = testSet()
        val xml = set.toLlsdXml()
        val back = AoSet.fromLlsdXml(xml)
        check("ao serial: the set round-trips through the core LLSD form",
            back.name == "Test Set" && back.sitOverride && back.smart &&
                back.states[AoState.STANDING]?.steps?.size == 2 &&
                back.states[AoState.STANDING]?.steps?.first()?.members?.first()?.name == "Stand One" &&
                back.states[AoState.STANDING]?.steps?.first()?.members?.first()?.assetId == stand1 &&
                back.states[AoState.WALKING]?.tracks?.first()?.cycle == true &&
                back.states[AoState.WALKING]?.tracks?.first()?.cycleTime == 3f &&
                back.states[AoState.WALKING]?.tracks?.first()?.animations?.size == 2 &&
                back.states[AoState.ALWAYS]?.steps?.size == 2)
        check("ao serial: unknown keys are ignored, missing keys default",
            run {
                val minimal = AoSet.fromLlsdXml(
                    "<llsd><map><key>name</key><string>Minimal</string>" +
                        "<key>future</key><string>ignored</string>" +
                        "<key>states</key><map></map></map></llsd>",
                )
                minimal.name == "Minimal" && minimal.states.isEmpty() && !minimal.sitOverride
            })
        check("ao serial: the XML carries the set name and the state names",
            xml.contains("<key>name</key>") && xml.contains("Test Set") &&
                xml.contains("Standing") && xml.contains("Always"))

        // The per-account file (temp dir, deleted after).
        check("ao file: per-account name uses the shared slug",
            animationOverrideFileName("agni", "Lyra Sunspire") == "animation-override-agni-lyra-sunspire.xml" &&
                animationOverrideFileName("agni", "") == "animation-override-agni-unknown.xml")
        val dir = java.nio.file.Files.createTempDirectory("lp-u52-").toFile()
        try {
            AnimationOverrideStore.aoFile("agni", "Lyra Sunspire", dir).writeText(xml)
            val readBack = AnimationOverrideStore.readText("agni", "Lyra Sunspire", dir)
            val restored = readBack?.let { AnimationOverrideStore.parseSet(it) }
            check("ao file: save + load round-trips the set",
                restored?.name == "Test Set" &&
                    restored.states[AoState.STANDING]?.steps?.size == 2)
            check("ao file: a missing file reads null — the normal first-run state",
                AnimationOverrideStore.readText("agni", "Nobody Here", dir) == null)
            check("ao file: a foreign file parses to null, never an error",
                AnimationOverrideStore.parseSet("<llsd><map></map></llsd>") == null &&
                    AnimationOverrideStore.parseSet("<garbage") == null &&
                    AnimationOverrideStore.parseSet("") == null)
        } finally {
            dir.deleteRecursively()
        }

        // The Firestorm folder-name encodings the follow-up inventory
        // reader must match.
        check("ao layout: set / state / track / group folder names carry the :SO :SM :CT :CY :RN :TR :OR encodings",
            AoInventoryLayout.setFolderName(set) == "Test Set:SO:SM" &&
                AoInventoryLayout.stateFolderName(
                    AoStateConfig(AoState.STANDING, cycle = true, cycleTime = 5f),
                ) == "Standing:CT5.00:CY" &&
                AoInventoryLayout.trackFolderName(
                    AoTrack("Walk Track", cycle = true, cycleTime = 3f),
                ) == "Walk Track:TR:CT3.00:CY" &&
                AoInventoryLayout.groupFolderName(AoStep("G1", sortOrder = 2)) == "G1:OR2" &&
                AoInventoryLayout.formatTwoDecimals(0.1f) == "0.10")
    }

    /**
     * The U-53 checks (mirror cycle 53) — the photo-studio poser, driven
     * through the core's [Poser] directly and through a real
     * [ViewerSession] on the stub Http (no network is touched). Vectors
     * P1–P46 from mirror53-u53-windows-parity-spec.md §5. The session
     * verbs are always called with an explicit subject id: agentId is
     * private and uninitialised on a never-logged-in session, so the
     * default subject must never be relied on here.
     */
    @Suppress("UNCHECKED_CAST")
    private fun runPoserChecks() {
        val subject = Uuid.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbb1")
        val motion1 = Uuid.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbb2")
        val poseAnim = Uuid.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbb3")
        fun quatNear(a: Quat, b: Quat, eps: Float = 1e-4f): Boolean =
            abs(a.x - b.x) < eps && abs(a.y - b.y) < eps && abs(a.z - b.z) < eps && abs(a.w - b.w) < eps
        fun restPoseMap(): Map<String, JointPose> =
            AvatarSkeleton.BONE_TABLE.associate { it.name to JointPose(Poser.restRotation(it.name), Poser.restPosition(it.name)) }
        val restMap = restPoseMap()

        // Degree -> delta (Maya XYZ order, via the core's own converter).
        check("poser: mayaQuatXyz identity at (0,0,0)",
            quatNear(mayaQuatXyz(Vec3(0f, 0f, 0f)), Quat.IDENTITY))
        check("poser: mayaQuatXyz 90 deg about X is (sin45,0,0,cos45)",
            quatNear(mayaQuatXyz(Vec3(90f, 0f, 0f)), Quat(0.70710678f, 0f, 0f, 0.70710678f)))
        check("poser: mayaQuatXyz 90 deg about Y is (0,sin45,0,cos45)",
            quatNear(mayaQuatXyz(Vec3(0f, 90f, 0f)), Quat(0f, 0.70710678f, 0f, 0.70710678f)))
        check("poser: mayaQuatXyz 90 deg about Z is (0,0,sin45,cos45)",
            quatNear(mayaQuatXyz(Vec3(0f, 0f, 90f)), Quat(0f, 0f, 0.70710678f, 0.70710678f)))
        check("poser: mayaQuatXyz order is X-then-Y-then-Z, not commutative",
            !quatNear(mayaQuatXyz(Vec3(90f, 90f, 0f)), mayaQuatXyz(Vec3(0f, 90f, 90f))))

        // The skeleton the picker drives.
        check("poser: the skeleton is the 133-bone Bento table with 30 hand bones",
            AvatarSkeleton.BONE_TABLE.size == 133 &&
                AvatarSkeleton.BONE_TABLE.count { it.group == "Hand" } == 30 &&
                AvatarSkeleton.isKnown("mPelvis") && !AvatarSkeleton.isKnown("mNotABone"))

        // The override map.
        val mapPoser = Poser()
        check("poser: an unknown joint is refused on all three channels",
            !mapPoser.setJointRotation(subject, "mNotABone", Quat.IDENTITY) &&
                !mapPoser.setJointPosition(subject, "mNotABone", Vec3.ZERO) &&
                !mapPoser.setJointScale(subject, "mNotABone", Vec3(1f, 1f, 1f)))
        check("poser: an identity rotation delta stores no override",
            mapPoser.setJointRotation(subject, "mPelvis", Quat.IDENTITY) &&
                mapPoser.sessionOrNull(subject)?.overrides?.containsKey("mPelvis") == false)
        mapPoser.setJointPosition(subject, "mHandThumb1Left", Vec3(0.01f, 0f, 0f))
        check("poser: a position delta is stored, and null clears it",
            mapPoser.sessionOrNull(subject)?.overrides?.get("mHandThumb1Left")?.positionDelta == Vec3(0.01f, 0f, 0f) &&
                run {
                    mapPoser.setJointPosition(subject, "mHandThumb1Left", null)
                    mapPoser.sessionOrNull(subject)?.overrides?.containsKey("mHandThumb1Left") == false
                })
        mapPoser.setJointScale(subject, "mPelvis", Vec3(1.1f, 1f, 1f))
        check("poser: a scale delta is stored (saved, not rendered)",
            mapPoser.sessionOrNull(subject)?.overrides?.get("mPelvis")?.scaleDelta == Vec3(1.1f, 1f, 1f))
        val emptyPoser = Poser()
        check("poser: clearJoint is false with no override",
            !emptyPoser.clearJoint(subject, "mPelvis"))
        check("poser: clearJoints on an empty map pushes no undo entry",
            run {
                // An identity set creates the session (and pushes one undo
                // entry for the no-op change) — consume it first, so the
                // only thing left to observe is what clearJoints pushes.
                emptyPoser.setJointRotation(subject, "mPelvis", Quat.IDENTITY)
                emptyPoser.sessionOrNull(subject)?.undo()
                emptyPoser.clearJoints(subject)
                emptyPoser.sessionOrNull(subject)?.undo() == false
            })

        // Mirror / clone / swap, against the rest map as the base.
        val pairPoser = Poser()
        pairPoser.setJointRotation(subject, "mShoulderLeft", mayaQuatXyz(Vec3(90f, 0f, 0f)))
        val sourceTarget = mayaQuatXyz(Vec3(90f, 0f, 0f)) * Poser.restRotation("mShoulderLeft")
        val mirrored = Quat(-sourceTarget.x, sourceTarget.y, -sourceTarget.z, sourceTarget.w)
        check("poser: mirror reflects the source target (x/z negated) onto the other side",
            pairPoser.mirrorJointTo(subject, "mShoulderLeft", "mShoulderRight", restMap) &&
                quatNear(pairPoser.posedPose(subject, restMap, 0.0)["mShoulderRight"]!!.rotation, mirrored) &&
                quatNear(pairPoser.posedPose(subject, restMap, 0.0)["mShoulderLeft"]!!.rotation, sourceTarget))
        val clonePoser = Poser()
        clonePoser.setJointRotation(subject, "mShoulderLeft", mayaQuatXyz(Vec3(90f, 0f, 0f)))
        check("poser: clone copies the source target onto the other side",
            clonePoser.cloneJointTo(subject, "mShoulderLeft", "mShoulderRight", restMap) &&
                quatNear(clonePoser.posedPose(subject, restMap, 0.0)["mShoulderRight"]!!.rotation, sourceTarget))
        val swapPoser = Poser()
        swapPoser.setJointRotation(subject, "mShoulderLeft", mayaQuatXyz(Vec3(90f, 0f, 0f)))
        swapPoser.setJointRotation(subject, "mShoulderRight", mayaQuatXyz(Vec3(0f, 90f, 0f)))
        val leftTarget = mayaQuatXyz(Vec3(90f, 0f, 0f)) * Poser.restRotation("mShoulderLeft")
        val rightTarget = mayaQuatXyz(Vec3(0f, 90f, 0f)) * Poser.restRotation("mShoulderRight")
        swapPoser.posedPose(subject, restMap, 0.0)
        check("poser: swap exchanges the two joints' posed rotations",
            swapPoser.swapJoints(subject, "mShoulderLeft", "mShoulderRight", restMap) &&
                quatNear(swapPoser.posedPose(subject, restMap, 10.0)["mShoulderLeft"]!!.rotation, rightTarget) &&
                quatNear(swapPoser.posedPose(subject, restMap, 10.0)["mShoulderRight"]!!.rotation, leftTarget))

        // Undo / redo / T-pose.
        val undoPoser = Poser()
        repeat(65) { i -> undoPoser.setJointRotation(subject, "mPelvis", mayaQuatXyz(Vec3(i.toFloat(), 0f, 0f))) }
        var undos = 0
        while (undoPoser.sessionOrNull(subject)?.undo() == true) undos++
        check("poser: undo is bounded to 64 whole-map snapshots",
            undos == 64 && undoPoser.sessionOrNull(subject)?.undo() == false)
        check("poser: redo re-applies after the bounded undos",
            undoPoser.sessionOrNull(subject)?.redo() == true)
        val restPoser = Poser()
        restPoser.setJointRotation(subject, "mShoulderLeft", mayaQuatXyz(Vec3(90f, 0f, 0f)))
        restPoser.setJointRotation(subject, "mChest", mayaQuatXyz(Vec3(0f, 45f, 0f)))
        restPoser.toRest(subject, restMap)
        val tposed = restPoser.posedPose(subject, restMap, 0.0)
        check("poser: T-pose returns the sampled bones to their rest rotations",
            quatNear(tposed["mShoulderLeft"]!!.rotation, Poser.restRotation("mShoulderLeft")) &&
                quatNear(tposed["mChest"]!!.rotation, Poser.restRotation("mChest")) &&
                quatNear(tposed["mPelvis"]!!.rotation, Poser.restRotation("mPelvis")) &&
                quatNear(tposed["mHandThumb1Left"]!!.rotation, Poser.restRotation("mHandThumb1Left")))
        check("poser: T-pose clears the undo history",
            restPoser.sessionOrNull(subject)?.undo() == false)

        // Interpolation: exponential, tau 0.25 s, snap below 1e-6.
        val interpPoser = Poser()
        interpPoser.setJointRotation(subject, "mPelvis", mayaQuatXyz(Vec3(90f, 0f, 0f)))
        check("poser: the first posedPose applies the target outright",
            quatNear(interpPoser.posedPose(subject, restMap, 0.0)["mPelvis"]!!.rotation, mayaQuatXyz(Vec3(90f, 0f, 0f))))
        interpPoser.setJointRotation(subject, "mPelvis", mayaQuatXyz(Vec3(0f, 90f, 0f)))
        val partial = interpPoser.posedPose(subject, restMap, 0.05)["mPelvis"]!!.rotation
        check("poser: 0.05 s later the joint is only part-way to the new target (tau 0.25 s)",
            partial.x > 0.5f && partial.x < 0.7072f && partial.y > 0f && partial.y < 0.3f,
            "partial=${formatQuat(partial)}")
        check("poser: after a 4 s gap the joint has snapped to the target (residual < 1e-6)",
            quatNear(interpPoser.posedPose(subject, restMap, 4.05)["mPelvis"]!!.rotation, mayaQuatXyz(Vec3(0f, 90f, 0f))))
        interpPoser.clearJoints(subject)
        val cleared = interpPoser.posedPose(subject, restMap, 100.0)
        check("poser: clearing all overrides settles back to the base map",
            cleared.keys == restMap.keys &&
                cleared.entries.all { (name, joint) -> quatNear(joint.rotation, restMap[name]!!.rotation) })

        // Save / load (linkpoint-pose v1, always a delta-save).
        val savePoser = Poser()
        savePoser.setJointRotation(subject, "mChest", mayaQuatXyz(Vec3(0f, 45f, 0f)))
        savePoser.setJointPosition(subject, "mHandThumb1Left", Vec3(0.01f, 0f, 0f))
        savePoser.setJointScale(subject, "mPelvis", Vec3(1.1f, 1f, 1f))
        val record = savePoser.savePose(subject)
        check("poser: the save record is linkpoint-pose v1, always a delta-save",
            record["format"] == "linkpoint-pose" && record["version"] == 1 && record["delta_save"] == true)
        val joints = record["joints"] as? List<*> ?: emptyList<Any?>()
        check("poser: save lists only the overridden joints, sorted by name",
            joints.map { (it as Map<*, *>)["name"] as? String } == listOf("mChest", "mHandThumb1Left", "mPelvis"))
        val savedScale = ((joints[2] as Map<*, *>)["scale"] as? List<*>)?.map { (it as Number).toDouble() }
        check("poser: save carries the scale delta even though it is not rendered",
            savedScale != null && abs(savedScale[0] - 1.1) < 1e-6 && savedScale[1] == 1.0 && savedScale[2] == 1.0)
        check("poser: save carries no motion states before any capture",
            (record["motion_states"] as? List<*>)?.isEmpty() == true)
        val xml = Llsd.toXml(record)
        val parsed = Llsd.parseXml(xml) as? Map<String, Any?>
        val loadPoser = Poser()
        check("poser: save -> LLSD-XML -> load round-trips the override map",
            parsed != null && loadPoser.loadPose(subject, parsed, restMap) &&
                loadPoser.sessionOrNull(subject)?.overrides == savePoser.sessionOrNull(subject)?.overrides)
        val refusePoser = Poser()
        refusePoser.setJointRotation(subject, "mChest", mayaQuatXyz(Vec3(0f, 45f, 0f)))
        val beforeRefuse = refusePoser.sessionOrNull(subject)?.overrides
        check("poser: load refuses a wrong format and applies nothing",
            !refusePoser.loadPose(subject, record + ("format" to "other-pose"), restMap) &&
                refusePoser.sessionOrNull(subject)?.overrides == beforeRefuse)
        check("poser: load refuses an unknown version and applies nothing",
            !refusePoser.loadPose(subject, record + ("version" to 2), restMap) &&
                refusePoser.sessionOrNull(subject)?.overrides == beforeRefuse)
        val malformed = mapOf<String, Any?>(
            "format" to "linkpoint-pose", "version" to 1, "delta_save" to true,
            "joints" to listOf(mapOf<String, Any?>("name" to "mChest", "rotation" to listOf(0.0, 0.0, 0.0), "zero_base" to false)),
            "motion_states" to emptyList<Any?>(),
        )
        check("poser: load refuses a malformed joint entry and applies nothing",
            !refusePoser.loadPose(subject, malformed, restMap) &&
                refusePoser.sessionOrNull(subject)?.overrides == beforeRefuse)
        val withUnknown = mapOf<String, Any?>(
            "format" to "linkpoint-pose", "version" to 1, "delta_save" to true,
            "joints" to listOf(
                mapOf<String, Any?>("name" to "mNotABone", "rotation" to listOf(0.0, 0.0, 0.0, 1.0), "zero_base" to false),
                mapOf<String, Any?>("name" to "mChest", "rotation" to listOf(0.0, 0.3826834323650898, 0.0, 0.9238795325112867), "zero_base" to false),
            ),
            "motion_states" to emptyList<Any?>(),
        )
        val unknownPoser = Poser()
        check("poser: load skips unknown joint names instead of failing",
            unknownPoser.loadPose(subject, withUnknown, restMap) &&
                unknownPoser.sessionOrNull(subject)?.overrides?.keys == setOf("mChest"))
        val absolute = mapOf<String, Any?>(
            "format" to "linkpoint-pose",
            "joints" to listOf(
                mapOf<String, Any?>("name" to "mChest", "rotation" to listOf(0.0, 0.3826834323650898, 0.0, 0.9238795325112867), "zero_base" to false),
            ),
            "motion_states" to emptyList<Any?>(),
        )
        val absolutePoser = Poser()
        check("poser: a record without a version loads as absolutes, not deltas",
            absolutePoser.loadPose(subject, absolute, restMap) &&
                quatNear(
                    absolutePoser.sessionOrNull(subject)?.overrides?.get("mChest")?.rotationDelta ?: Quat.IDENTITY,
                    mayaQuatXyz(Vec3(0f, 45f, 0f)),
                ))

        // Motion-state capture.
        val capturePoser = Poser()
        capturePoser.captureMotionStates(subject, mapOf(motion1 to 100.0), 110.0)
        val captured = capturePoser.sessionOrNull(subject)?.motionStates ?: emptyList()
        check("poser: capture records one motion state per playing animation, in start order",
            captured.size == 1 && captured[0].motionId == motion1 &&
                abs(captured[0].lastUpdateTime - 10.0) < 1e-9 &&
                captured[0].captureOrder == 0 && captured[0].inLayerOrder == 0)
        val savedStates = capturePoser.savePose(subject)["motion_states"] as? List<*>
        check("poser: save carries the captured motion states",
            savedStates?.size == 1 && ((savedStates[0] as Map<*, *>)["motion"] as? String) == motion1.toString())
        val restorePoser = Poser()
        check("poser: load restores the captured motion states",
            restorePoser.loadPose(subject, capturePoser.savePose(subject), restMap) &&
                restorePoser.sessionOrNull(subject)?.motionStates?.map { it.motionId } == listOf(motion1))

        // The per-account pose files (pure store shape — no session needed).
        val u53Scratch = java.nio.file.Files.createTempDirectory("linkpoint-u53-selftest").toFile()
        try {
            check("poser: the pose file name uses the per-account slug",
                poseFileName("agni", "Test Resident", "My Pose") == "pose-agni-test-resident-my-pose.xml")
            check("poser: preset names fold lowercase and filesystem-safe, blank folds to pose",
                sanitisePresetName("My Pose!") == "my-pose" && sanitisePresetName("   ") == "pose")
            val filePoser = Poser()
            filePoser.setJointRotation(subject, "mChest", mayaQuatXyz(Vec3(0f, 45f, 0f)))
            val fileXml = Llsd.toXml(filePoser.savePose(subject))
            PoseStore.poseFile("agni", "Test Resident", "My Pose", u53Scratch).writeText(fileXml)
            check("poser: the pose file round-trips through the per-account file",
                PoseStore.readText("agni", "Test Resident", "My Pose", u53Scratch) == fileXml &&
                    PoseStore.listNames("agni", "Test Resident", u53Scratch) == listOf("my-pose"))
            check("poser: a missing pose file reads null (first-run state)",
                PoseStore.readText("agni", "Test Resident", "No Such Pose", u53Scratch) == null)
        } finally {
            u53Scratch.deleteRecursively()
        }

        // Session verbs through the real ViewerSession (stub Http — no network is touched).
        val stubHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                throw UnsupportedOperationException("selftest stub — no network")
            override suspend fun post(
                url: String, body: ByteArray, contentType: String,
                headers: Map<String, String>, timeoutMs: Int,
            ): HttpResponse = throw UnsupportedOperationException("selftest stub — no network")
        }
        val poserScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val poserSession = ViewerSession(stubHttp, poserScope)
        check("poser: the session starts unposed, with no legacy pose animation and DEFAULT photo settings",
            !poserSession.isPosing(subject) && poserSession.legacyPoseAnimation() == null &&
                poserSession.photoSettings.value == PhotoSettings.DEFAULT)
        // Explicit `now` values throughout: the session's poser
        // interpolates exponentially (tau 0.25 s), so a T-pose asserted at
        // the same clock instant would still read the old pose. A 1000 s
        // gap snaps every joint to its target outright.
        val restBox = poserSession.avatarSpatialExtents(subject, now = 1000.0)
        poserSession.setPoserJointRotation(subjectId = subject, jointName = "mShoulderLeft", delta = mayaQuatXyz(Vec3(90f, 0f, 0f)))
        val posedBox = poserSession.avatarSpatialExtents(subject, now = 1000.0)
        check("poser: a 90-degree shoulder override moves the session's posed extents (live-leg-A shape)",
            poserSession.isPosing(subject) && posedBox.max.z > restBox.max.z + 0.1f,
            "rest max.z=${restBox.max.z} posed max.z=${posedBox.max.z}")
        poserSession.poserToRest(subject)
        val tposedBox = poserSession.avatarSpatialExtents(subject, now = 2000.0)
        check("poser: T-pose returns the session's extents to the rest values",
            abs(tposedBox.max.z - restBox.max.z) < 0.01f && abs(tposedBox.min.z - restBox.min.z) < 0.01f,
            "rest max.z=${restBox.max.z} tposed max.z=${tposedBox.max.z}")
        check("poser: the legacy pose animation sets, the same id is a no-op, and null clears it",
            run {
                poserSession.setLegacyPoseAnimation(poseAnim)
                poserSession.legacyPoseAnimation() == poseAnim
            } && run {
                poserSession.setLegacyPoseAnimation(poseAnim)
                poserSession.legacyPoseAnimation() == poseAnim
            } && run {
                poserSession.setLegacyPoseAnimation(null)
                poserSession.legacyPoseAnimation() == null
            })
        check("poser: blank preset names are refused",
            runCatching { poserSession.savePoserPreset("   ", subject) }.isFailure)
        poserSession.savePoserPreset("Test Pose", subject)
        check("poser: presets save, load and delete in-session",
            poserSession.poserPresets() == setOf("Test Pose") &&
                poserSession.loadPoserPreset("Test Pose", subject) &&
                poserSession.deletePoserPreset("Test Pose") &&
                poserSession.poserPresets().isEmpty() &&
                !poserSession.loadPoserPreset("Test Pose", subject))
        val sessionSettings = PhotoSettings(
            depthOfField = DepthOfFieldSettings(enabled = true, focusDistance = 3.5f),
            shadowDistance = ShadowDistanceSettings(shadowFar = 200f),
        )
        poserSession.setPhotoSettings(sessionSettings)
        check("poser: the session holds the applied photo settings (DoF focus 3.5 m, shadowFar 200 m)",
            poserSession.photoSettings.value == sessionSettings)
        poserScope.cancel()
    }

    /**
     * The U-53 photo-tools checks (mirror cycle 53) — the settings model
     * guards + the per-account properties store. No rendering is asserted
     * here: the bridge has no Filament engine, so the settings are
     * stored + session-applied only (the WinUI 3 shell applies them).
     */
    private fun runPhotoToolsChecks() {
        check("photo: DEFAULT is everything off and unset",
            PhotoSettings.DEFAULT == PhotoSettings() &&
                !PhotoSettings.DEFAULT.depthOfField.enabled &&
                PhotoSettings.DEFAULT.depthOfField.focusDistance == null &&
                PhotoSettings.DEFAULT.shadowDistance.shadowFar == null)
        check("photo: the data-class guards refuse out-of-range values",
            runCatching { DepthOfFieldSettings(focusDistance = -1f) }.isFailure &&
                runCatching { DepthOfFieldSettings(maxApertureDiameter = 0f) }.isFailure &&
                runCatching { DepthOfFieldSettings(ringCount = 0) }.isFailure &&
                runCatching { LensFlareSettings(haloThreshold = 1.5f) }.isFailure &&
                runCatching { VignetteSettings(midPoint = 1.5f) }.isFailure &&
                runCatching { VignetteSettings(roundness = 2f) }.isFailure &&
                runCatching { MotionBlurSettings(strength = 1.5f) }.isFailure &&
                runCatching { ShadowDistanceSettings(shadowFar = 0f) }.isFailure &&
                runCatching { ShadowDistanceSettings(cascadeSplitPositions = listOf(0.1f, 0.3f)) }.isFailure &&
                runCatching { ShadowDistanceSettings(cascadeSplitPositions = listOf(0.3f, 0.1f, 0.6f)) }.isFailure &&
                runCatching { ShadowDistanceSettings(cascadeSplitPositions = listOf(0f, 0.3f, 0.6f)) }.isFailure)
        val u53PhotoScratch = java.nio.file.Files.createTempDirectory("linkpoint-u53-photo-selftest").toFile()
        try {
            val full = PhotoSettings(
                depthOfField = DepthOfFieldSettings(enabled = true, focusDistance = 3.5f, cocScale = 1.5f, maxApertureDiameter = 8f, ringCount = 3, maxCoc = 2f),
                lensFlare = LensFlareSettings(enabled = true, starburst = true, ghostCount = 2, ghostSpacing = 0.5f, haloThickness = 0.25f, haloRadius = 0.5f, haloThreshold = 0.75f, chromaticAberration = 0.1f),
                vignette = VignetteSettings(enabled = true, midPoint = 0.5f, roundness = 0.25f, feather = 0.5f, color = Vec3(0.1f, 0.2f, 0.3f)),
                blackAndWhite = BlackAndWhiteSettings(enabled = true),
                motionBlur = MotionBlurSettings(enabled = true, strength = 0.5f),
                shadowDistance = ShadowDistanceSettings(shadowFar = 200f, cascadeSplitPositions = listOf(0.1f, 0.3f, 0.6f)),
            )
            check("photo: the store round-trips every field through the per-account file",
                PhotoSettingsStore.save(full, "agni", "Test Resident", u53PhotoScratch) &&
                    PhotoSettingsStore.load("agni", "Test Resident", u53PhotoScratch) == full)
            PhotoSettingsStore.settingsFile("agni", "Test Resident", u53PhotoScratch)
                .writeText("dof.enabled=true\ndof.focusDistance=3.5\nflare.enabled=true\nflare.haloThreshold=2\n")
            val partial = PhotoSettingsStore.load("agni", "Test Resident", u53PhotoScratch)
            check("photo: the store drops a bad effect to its default and keeps the valid ones",
                partial.depthOfField == DepthOfFieldSettings(enabled = true, focusDistance = 3.5f) &&
                    partial.lensFlare == LensFlareSettings())
            check("photo: the store loads a missing file as the defaults",
                PhotoSettingsStore.load("agni", "Nobody Here", u53PhotoScratch) == PhotoSettings.DEFAULT)
        } finally {
            u53PhotoScratch.deleteRecursively()
        }
    }

    /** The E-6 SH ambient checks (design §6, mirror cycle 54 — mirrors trunk
     * EnvTest.sceneAmbientIsRawAmbientUnderCloudShadow, session 259): the scene
     * ambient is the RAW sky ambient by day (moonAmbient by night) while the
     * water ambient keeps the raised sunAmbient. Pure ShAmbient helpers over
     * base Env/EnvSample values; the frame wiring (SceneRenderer passes the
     * scene value to terrain/objects/HUD and the water value to drawWater) is
     * compile-verified and its on-screen proof is Joe-gated. */
    private fun runShAmbientChecks() {
        fun near(expected: DoubleArray, actual: DoubleArray, eps: Double = 1e-9): Boolean {
            if (expected.size != actual.size) return false
            for (i in expected.indices) if (abs(expected[i] - actual[i]) > eps) return false
            return true
        }
        val up = doubleArrayOf(0.0, 0.0, 1.0); val down = doubleArrayOf(0.0, 0.0, -1.0)
        // The trunk golden sky (session 259): raw ambient 0.25, cloudShadow 0.5.
        val goldenSky = Env.normalizeSky(mapOf(
            "sunlight_color" to listOf(1.0, 1.0, 1.0), "ambient" to listOf(0.25, 0.25, 0.25),
            "blue_horizon" to listOf(0.5, 0.5, 0.5), "blue_density" to listOf(0.1, 0.1, 0.1),
            "haze_horizon" to 0.0, "haze_density" to 0.0, "density_multiplier" to 1.0,
            "distance_multiplier" to 1.0, "max_y" to 10.0, "glow" to listOf(5.0, 0.001, -0.4799),
            "cloud_shadow" to 0.5, "moon_brightness" to 0.5,
        ))
        val goldenState = Env.skyState(goldenSky, up, down)
        val golden = EnvSample(goldenSky, Env.DEFAULT_WATER, goldenState, false)
        val raised = doubleArrayOf(0.4375, 0.4375, 0.4375)
        val raw = doubleArrayOf(0.25, 0.25, 0.25)
        val moon = doubleArrayOf(0.66 * 0.0125, 0.66 * 0.0125, 1.2 * 0.0125)
        check("sh ambient: the C++ mSunAmbient raise survives in SkyState.sunAmbient (0.25 + 0.75*0.5*0.5 = 0.4375)",
            goldenState.sunUp && near(raised, goldenState.sunAmbient))
        check("sh ambient: the scene ambient is the raw sky ambient under cloud shadow (golden 0.25, not 0.4375)",
            near(raw, ShAmbient.sceneAmbient(golden)) &&
                ShAmbient.sceneAmbient(golden).contentEquals(goldenSky.ambient))
        check("sh ambient: the water ambient keeps the raised sunAmbient (golden 0.4375 — the flat amblit analogue)",
            near(raised, ShAmbient.waterAmbient(golden)))
        check("sh ambient: the raise does not leak into the scene/IBL path (scene != sunAmbient under cloud shadow)",
            !near(ShAmbient.sceneAmbient(golden), goldenState.sunAmbient, 1e-6))
        check("sh ambient: the base EnvSample.ambientColor is STILL the raised value (pre-E-6 core — tripwire: when the base lands E-6 this check fails and the bridge should switch to env.ambientColor)",
            near(raised, golden.ambientColor))
        val nightState = Env.skyState(goldenSky, down, up)
        val night = EnvSample(goldenSky, Env.DEFAULT_WATER, nightState, false)
        check("sh ambient: at night the scene ambient is the fixed moon ambient",
            !nightState.sunUp && nightState.moonUp && near(moon, ShAmbient.sceneAmbient(night)))
        check("sh ambient: at night the water ambient is the moon ambient too (no sun raise to keep)",
            near(moon, ShAmbient.waterAmbient(night)))
        val clearSky = Env.normalizeSky(mapOf("ambient" to listOf(0.25, 0.25, 0.25), "cloud_shadow" to 0.0))
        val clear = EnvSample(clearSky, Env.DEFAULT_WATER, Env.skyState(clearSky, up, down), false)
        check("sh ambient: with no cloud shadow the scene and water ambients agree at the raw ambient",
            near(raw, ShAmbient.sceneAmbient(clear)) && near(raw, ShAmbient.waterAmbient(clear)))
        val overcastSky = Env.normalizeSky(mapOf("ambient" to listOf(0.25, 0.25, 0.25), "cloud_shadow" to 1.0))
        val overcast = EnvSample(overcastSky, Env.DEFAULT_WATER, Env.skyState(overcastSky, up, down), false)
        check("sh ambient: at full cloud shadow the water ambient rises to 0.625 while the scene ambient stays raw 0.25",
            near(doubleArrayOf(0.625, 0.625, 0.625), ShAmbient.waterAmbient(overcast)) &&
                near(raw, ShAmbient.sceneAmbient(overcast)))
        val dflt = EnvSample(Env.DEFAULT_SKY, Env.DEFAULT_WATER, Env.skyState(Env.DEFAULT_SKY), true)
        check("sh ambient: the fallback sky splits too (ambient 0.25 raw, sunAmbient 0.3512125 raised at cloudShadow 0.2699)",
            near(raw, ShAmbient.sceneAmbient(dflt)) &&
                near(doubleArrayOf(0.3512125, 0.3512125, 0.3512125), ShAmbient.waterAmbient(dflt)))
        val sceneCopy = ShAmbient.sceneAmbient(golden); sceneCopy[0] = 9.9
        val waterCopy = ShAmbient.waterAmbient(golden); waterCopy[0] = 9.9
        check("sh ambient: the split returns copies — mutating a result never touches the sky",
            near(raw, ShAmbient.sceneAmbient(golden)) && near(raised, ShAmbient.waterAmbient(golden)))
    }

    /** The U-54 checks (mirror cycle 55) — cross-device chat history:
     * the core's conversation ids / UUIDv1 keys / CSV archive format /
     * dedup / merge / interleave / store as the shell consumes them,
     * the shell-owned archive files + state + consent in a temp dir
     * (deleted after), and the stitched-view UI helpers. Pure +
     * file-round-trip checks only; the panel itself is
     * compile-verified and its live behaviour is Joe-gated (the local
     * OpenSim grid offers neither history cap, so no fetch is ever
     * attempted here). UUIDv1 vectors are the core ChatHistoryTest's:
     * newest 2026-11-30T11:00:00Z, middle 10:59:59Z, older 10:59:58Z. */
    private fun runChatHistoryChecks() {
        val agent = Uuid(11L, 22L)
        val friend = Uuid(55L, 66L)
        val newestId = "b3062000-ebbf-11f1-8000-000000000001"
        val middleId = "b26d8980-ebbf-11f1-8000-000000000001"
        val olderId = "b1d4f300-ebbf-11f1-8000-000000000001"
        val newestAt = "2026-11-30T11:00:00Z"
        val middleAt = "2026-11-30T10:59:59Z"
        val olderAt = "2026-11-30T10:59:58Z"
        fun row(
            msgId: String = newestId,
            fromId: Uuid = friend,
            fromName: String = "Buddy Friend",
            message: String = "hello",
            dialog: Int = 0,
            createdAt: String = newestAt,
        ): ServiceChatRow {
            val key = parseTimeUuid(msgId)!!
            return ServiceChatRow(
                directConversationId(agent, friend), msgId, key, fromId, fromName,
                message, dialog, createdAt, createdAtUnix(createdAt)!!,
            )
        }
        check("history caps: the shell's empty-state check names the exact Linden caps",
            ChatHistoryProtocol.LIST_CAP == "PersistentChatConversationsRequest" &&
                ChatHistoryProtocol.HISTORY_CAP == "PersistentChatHistoryRequest")
        val (lo, hi) = listOf(agent.toString(), friend.toString()).sorted()
        check("history id: the conversation id is min-UUID + _ + max-UUID, either argument order",
            directConversationId(agent, friend) == "${lo}_$hi" &&
                directConversationId(friend, agent) == "${lo}_$hi")
        check("history keys: UUIDv1 ids parse, order by time, and round-trip through formatTimeUuid",
            parseTimeUuid(olderId)!! < parseTimeUuid(middleId)!! &&
                parseTimeUuid(middleId)!! < parseTimeUuid(newestId)!! &&
                app.linkpoint.core.im.formatTimeUuid(parseTimeUuid(newestId)!!) == newestId)
        check("history time: created_at parses to the pinned unix seconds (offset-less = UTC)",
            createdAtUnix(newestAt) == 1796036400L &&
                createdAtUnix(middleAt) == 1796036399L &&
                createdAtUnix(olderAt) == 1796036398L)
        val newest = row()
        val csvLine = ChatHistoryCsv.rowToCsv(newest)
        val csvRecords = ChatHistoryCsv.parseCsvRecords(csvLine + "\n")
        val csvBack = csvRecords.records.firstOrNull()
            ?.let { ChatHistoryCsv.rowFromFields(it, agent, friend) }
        check("history csv: one row round-trips through the core format",
            csvBack == newest && !csvRecords.tornTail)
        val quoted = row(message = "a, \"quoted\" line\nand more")
        val quotedBack = ChatHistoryCsv.parseCsvRecords(ChatHistoryCsv.rowToCsv(quoted) + "\n")
            .records.firstOrNull()?.let { ChatHistoryCsv.rowFromFields(it, agent, friend) }
        check("history csv: quoting survives commas, quotes and newlines in the message",
            quotedBack == quoted)
        val mixed = listOf(
            ChatHistoryCsv.rowToCsv(row()),
            ChatHistoryCsv.rowToCsv(row(middleId, message = "middle", createdAt = middleAt)),
            // A bad dialog (99 is not a persisted direct dialog) —
            // the record drops, the file continues.
            "bad,${middleId},${friend},Buddy Friend,never,99,$middleAt",
            ChatHistoryCsv.rowToCsv(row(olderId, message = "older", createdAt = olderAt)),
        ).joinToString("\n", prefix = ChatHistoryCsv.HEADER + "\n", postfix = "\n")
        val mixedRows = ChatHistoryCsv.parseCsvRecords(mixed).records
            .drop(1).mapNotNull { ChatHistoryCsv.rowFromFields(it, agent, friend) }
        check("history csv: a bad record is dropped and the file continues (3 of 4 rows survive)",
            mixedRows.size == 3 && mixedRows.map { it.msgId }.toSet() == setOf(newestId, middleId, olderId))
        val store = ChatHistoryStore()
        check("history store: history is allowed by default (consent on, nothing suppressed)",
            store.historyAllowed())
        store.transcriptConsent = false
        check("history store: consent off gates presentation",
            !store.historyAllowed())
        store.transcriptConsent = true
        store.historySuppressed = true
        check("history store: a suppression in flight gates presentation",
            !store.historyAllowed())
        store.historySuppressed = false
        val rowsNewestFirst = listOf(row(), row(middleId, message = "middle", createdAt = middleAt), row(olderId, message = "older", createdAt = olderAt))
        val added = store.applyPage(friend, rowsNewestFirst, terminal = true, advertisedAtPassStart = parseTimeUuid(newestId), nowMs = 1000L)
        check("history store: applyPage merges newest-first and a terminal page records coverage",
            added.size == 3 && store.rowsFor(friend) == rowsNewestFirst &&
                store.historyFor(friend)?.coveredToken == parseTimeUuid(newestId) &&
                !store.needsSync(friend))
        val liveReceipt = LiveOccurrence(
            text = "hello", originalText = "hello", fromId = friend, fromName = "Buddy Friend",
            timestampSec = 1796036400L, timeSource = LiveTimeSource.RECEIPT,
        )
        check("history dedup: a service row matching a live receipt is consumed once",
            filterDuplicates(listOf(newest), listOf(liveReceipt)).isEmpty())
        val liveOther = liveReceipt.copy(originalText = "something else")
        check("history dedup: a service row with no live match survives",
            filterDuplicates(listOf(newest), listOf(liveOther)) == listOf(newest))
        val loaded = row(message = "loaded text")
        val freshSameId = row(message = "fresh text")
        val freshOther = row(middleId, message = "middle", createdAt = middleAt)
        val merged = mergeHistoryRows(listOf(loaded), listOf(freshSameId, freshOther))
        check("history merge: union by service id, loaded rows win identity",
            merged.size == 2 && merged.first { it.msgId == newestId }.message == "loaded text")
        val liveEntry = ChatEntry(7L, ChatKind.IM, friend, "Buddy Friend", "live", 1, null, false, 1796036399000L)
        val liveLater = ChatEntry(8L, ChatKind.IM, friend, "Buddy Friend", "later", 1, null, false, 1796036401000L)
        val stitched = interleaveHistory(listOf(row(middleId, message = "middle", createdAt = middleAt)), listOf(liveEntry, liveLater)) { r ->
            ChatEntry(9L, ChatKind.IM, r.fromId, r.fromName, r.message, 1, null, false, r.createdAtUnix * 1000, history = true)
        }
        check("history interleave: service rows land by timestamp among live entries, service first on a tie",
            stitched.map { it.text } == listOf("middle", "live", "later") && stitched[0].history)
        check("history ui: a history line carries the [history] marker",
            formatHistoryLine(liveEntry.copy(history = true), "Me").startsWith("[history] "))
        check("history ui: stitched wins when known, live survives when the stitched view is empty",
            stitchedEntriesForRender(stitched, listOf(liveEntry)) == stitched &&
                stitchedEntriesForRender(emptyList(), listOf(liveEntry)) == listOf(liveEntry))
        check("history ui: empty states name the gate — consent, muted, caps-absent, plain",
            historyEmptyState(capsAvailable = true, muted = false, consent = false).contains("consent") &&
                historyEmptyState(capsAvailable = true, muted = true, consent = true).contains("muted") &&
                historyEmptyState(capsAvailable = false, muted = false, consent = true).contains("does not offer") &&
                historyEmptyState(capsAvailable = true, muted = false, consent = true) == "No messages yet — say hello.")
        // The shell-owned files (temp dir, deleted after): archive
        // round-trip + torn tail + cutoff + state + index + consent.
        val dir = java.nio.file.Files.createTempDirectory("lp-u54-").toFile()
        try {
            check("history archive: a missing file reads empty — the normal first-run state",
                ChatHistoryArchiveStore.readArchive(friend, agent, gridKey = "agni", username = "Lyra Sunspire", dir = dir).isEmpty())
            ChatHistoryArchiveStore.writeArchive(friend, rowsNewestFirst, "agni", "Lyra Sunspire", dir)
            val raw = ChatHistoryArchiveStore.archiveFile(friend, "agni", "Lyra Sunspire", dir).readText()
            check("history archive: the file carries the header and rows oldest-first on disk",
                raw.startsWith(ChatHistoryCsv.HEADER + "\n") &&
                    raw.indexOf(olderId) < raw.indexOf(middleId) && raw.indexOf(middleId) < raw.indexOf(newestId))
            val back = ChatHistoryArchiveStore.readArchive(friend, agent, gridKey = "agni", username = "Lyra Sunspire", dir = dir)
            check("history archive: write + read round-trips newest-first",
                back == rowsNewestFirst)
            ChatHistoryArchiveStore.archiveFile(friend, "agni", "Lyra Sunspire", dir).appendText("\n\"unterminated")
            val tornBack = ChatHistoryArchiveStore.readArchive(friend, agent, gridKey = "agni", username = "Lyra Sunspire", dir = dir)
            check("history archive: a torn tail is dropped, never half-read",
                tornBack == rowsNewestFirst)
            val cutBack = ChatHistoryArchiveStore.readArchive(
                friend, agent, cutoffTicks = parseTimeUuid(middleId)!!.ticks,
                gridKey = "agni", username = "Lyra Sunspire", dir = dir,
            )
            check("history archive: rows at or below the deletion cutoff are suppressed on load",
                cutBack.map { it.msgId } == listOf(newestId))
            check("history state: the cutoff parses from the state file, garbage reads 0",
                parseStateCutoff(stateXml(123UL)) == 123UL && parseStateCutoff("garbage") == 0UL)
            ChatHistoryArchiveStore.writeStateCutoff(456UL, "agni", "Lyra Sunspire", dir)
            check("history state: write + read round-trips the cutoff",
                ChatHistoryArchiveStore.readStateCutoff("agni", "Lyra Sunspire", dir) == 456UL)
            val index = indexText(agent, "Lyra Sunspire", listOf(friend to "Buddy, Friend"))
            check("history index: the header leads and a display name with a comma is quoted",
                index.startsWith(ChatHistoryCsv.INDEX_HEADER + "\n") &&
                    index.contains("\"Buddy, Friend\"") && index.contains("chat_service_$friend.csv"))
            check("history consent: a missing file reads true — the fail-safe default",
                ChatHistoryConsentStore.loadConsent("agni", "Lyra Sunspire", dir))
            ChatHistoryConsentStore.saveConsent(false, "agni", "Lyra Sunspire", dir)
            check("history consent: save + load round-trips false",
                !ChatHistoryConsentStore.loadConsent("agni", "Lyra Sunspire", dir))
            check("history consent: a corrupt value reads true, never silently opting the user out",
                ChatHistoryConsentStore.parseConsent("transcript_consent=maybe\n") &&
                    ChatHistoryConsentStore.parseConsent("no key here\n"))
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The U-55 checks (mirror cycle 56) — the XInput gamepad adapter
     * over the core input surface. Pure mapping/settings functions +
     * the engine + the session verbs through a real ViewerSession
     * (stub Http — no network is touched). No live controller exists
     * on this VM (XInputGamepadPoller.available is false without the
     * JNI DLL), so the poller is a scripted fake here and the live
     * controller leg is Joe-gated on his PC. */
    private fun runGameControlChecks() {
        fun closeTo(a: Float, b: Float) = kotlin.math.abs(a - b) < 0.001f

        // ---- XInput frame → canonical input (the button table + Y negation + triggers) ----
        val frame = XInputFrame(
            thumbLX = 16384, thumbLY = 16384, thumbRX = -16384, thumbRY = -16384,
            leftTrigger = 255, rightTrigger = 128,
            buttons = XInputButtons.A or XInputButtons.B or XInputButtons.X or XInputButtons.Y or
                XInputButtons.BACK or XInputButtons.GUIDE or XInputButtons.START or
                XInputButtons.DPAD_UP or XInputButtons.LEFT_SHOULDER,
        )
        val canonical = xinputFrameToCanonical(frame)
        check("gamepad: A/B/X/Y map to SOUTH/EAST/WEST/NORTH, BACK to SELECT, GUIDE to HOME",
            canonical.buttons.containsAll(
                setOf(
                    GameControlButton.SOUTH, GameControlButton.EAST, GameControlButton.WEST,
                    GameControlButton.NORTH, GameControlButton.SELECT, GameControlButton.HOME,
                    GameControlButton.START, GameControlButton.DPAD_UP,
                    GameControlButton.LEFT_SHOULDER,
                ),
            ) && canonical.buttons.size == 9)
        check("gamepad: stick-up is negative (SDL convention) — LEFT_Y −0.5, RIGHT_Y +0.5 for the mirrored frame",
            closeTo(canonical.axes[0], 0.5f) && closeTo(canonical.axes[1], -0.5f) &&
                closeTo(canonical.axes[2], -0.5f) && closeTo(canonical.axes[3], 0.5f))
        check("gamepad: triggers are one-sided [0, 1] — full left 1.0, half right ≈0.502",
            closeTo(canonical.axes[4], 1.0f) && closeTo(canonical.axes[5], 128f / 255f))
        check("gamepad: an empty button word maps to no buttons",
            xinputButtonsToCanonical(0).isEmpty())

        // ---- Sensitivity + dead zones + inversion (the settings shape) ----
        check("gamepad: sensitivity 2.0 clamps at full deflection, 0.5 halves it",
            applyGameControlSensitivity(listOf(0.5f, -0.5f, 0f, 0f, 0f, 1f), 2.0f) ==
                listOf(1f, -1f, 0f, 0f, 0f, 1f) &&
                applyGameControlSensitivity(listOf(0.5f, -0.5f, 0f, 0f, 0f, 1f), 0.5f) ==
                listOf(0.25f, -0.25f, 0f, 0f, 0f, 0.5f))
        check("gamepad: dead zones parse six values, clamp to 0..16384, pad short lists with the default",
            parseGameControlDeadZones("2048,2048,2048,2048,2048,2048") == List(6) { 2048 } &&
                parseGameControlDeadZones("100,abc,99999") ==
                listOf(100, 2048, 16384, 2048, 2048, 2048))
        check("gamepad: dead zones format + parse round-trips",
            formatGameControlDeadZones(parseGameControlDeadZones("100,200,300,400,500,600")) ==
                "100,200,300,400,500,600")
        val inverted = GameControlSettings(invertMask = (1 shl 1) or (1 shl 3)).axisOptions()
        check("gamepad: the invert mask flips the multiplier on axes 1 and 3 only",
            inverted[1].multiplier == -1 && inverted[3].multiplier == -1 &&
                inverted[0].multiplier == 1 && inverted[5].multiplier == 1)
        check("gamepad: calibration zeroes inside the dead zone and passes above it",
            GameControlAxisOptions(deadZone = 2048).calibrate(1000) == 0 &&
                GameControlAxisOptions(deadZone = 2048).calibrate(3000) == 3000 &&
                GameControlAxisOptions(multiplier = -1).calibrate(3000) == -3000)

        // ---- Mode names + misc-bit mode switches + sit toggle (pure decisions) ----
        check("gamepad: mode names resolve case-insensitively, unknown reads AVATAR",
            gameControlModeFromName("flycam") == GameControlMode.FLYCAM &&
                gameControlModeFromName("bogus") == GameControlMode.AVATAR)
        check("gamepad: mode toggles flip to the mode and back, ESC always lands on AVATAR",
            modeAfterMiscToggle(GameControlMode.AVATAR, GameControlMiscAction.TOGGLE_MOUSELOOK) == GameControlMode.MOUSELOOK &&
                modeAfterMiscToggle(GameControlMode.MOUSELOOK, GameControlMiscAction.TOGGLE_MOUSELOOK) == GameControlMode.AVATAR &&
                modeAfterMiscToggle(GameControlMode.AVATAR, GameControlMiscAction.TOGGLE_FLYCAM) == GameControlMode.FLYCAM &&
                modeAfterMiscToggle(GameControlMode.AVATAR, GameControlMiscAction.TOGGLE_MOUSE_CURSOR) == GameControlMode.CURSOR &&
                modeAfterMiscToggle(GameControlMode.MOUSELOOK, GameControlMiscAction.ESCAPE) == GameControlMode.AVATAR &&
                modeAfterMiscToggle(GameControlMode.AVATAR, 0) == GameControlMode.AVATAR)
        check("gamepad: the sit toggle sits when standing and stands when sitting",
            sitActionForToggle(false) == SitToggleAction.SIT_ON_GROUND &&
                sitActionForToggle(true) == SitToggleAction.STAND_UP)

        // ---- AppConfig round-trip (the per-account store) ----
        val stored = AppConfig().copy(
            gameControlSensitivity = 1.5f,
            gameControlDeadZones = "100,200,300,400,500,600",
            gameControlInvertMask = 6,
            gameControlMode = "FLYCAM",
            gameControlRumbleIm = false,
        )
        val back = AppConfig.fromProperties(stored.toProperties())
        check("gamepad: settings round-trip through AppConfig properties",
            back.gameControlSensitivity == 1.5f && back.gameControlDeadZones == "100,200,300,400,500,600" &&
                back.gameControlInvertMask == 6 && back.gameControlMode == "FLYCAM" &&
                !back.gameControlRumbleIm && back.gameControlOn && back.gameControlSendToServer)
        val backSettings = back.toGameControlSettings()
        check("gamepad: stored settings resolve to the engine shape (mode, dead zones, invert mask)",
            backSettings.mode == GameControlMode.FLYCAM &&
                backSettings.deadZones == listOf(100, 200, 300, 400, 500, 600) &&
                backSettings.axisOptions()[1].multiplier == -1 &&
                backSettings.axisOptions()[2].multiplier == -1 &&
                backSettings.axisOptions()[0].multiplier == 1)

        // ---- Session verbs through the real ViewerSession (stub Http — no network is touched) ----
        val stubHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                throw UnsupportedOperationException("selftest stub — no network")
            override suspend fun post(
                url: String, body: ByteArray, contentType: String,
                headers: Map<String, String>, timeoutMs: Int,
            ): HttpResponse = throw UnsupportedOperationException("selftest stub — no network")
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(stubHttp, scope)
        check("gamepad: the session starts with the gate closed, AVATAR mode, and no actions",
            !session.gameControlEnabled.value && session.gameControl.mode == GameControlMode.AVATAR &&
                session.gameControlActions.value.controlFlags == 0L)
        // Left stick full up (LEFT_Y −1) + SOUTH (Jump): forward + jump,
        // run hysteresis engaged at full deflection.
        session.feedGameControlInput(listOf(0f, -1f, 0f, 0f, 0f, 0f), setOf(GameControlButton.SOUTH))
        val actions = session.gameControlActions.value
        check("gamepad: stick-up + Jump feeds AT_POS + UP_POS with run engaged",
            actions.controlFlags and AgentControl.AT_POS != 0L &&
                actions.controlFlags and AgentControl.UP_POS != 0L && actions.isRunning)
        val serverState = session.gameControl.serverState
        check("gamepad: the wire state carries the raw axis and the inverted semantic slot",
            serverState.axes[1] == -GameControl.MAX_AXIS_VALUE &&
                serverState.semanticAxes[1] == GameControl.MAX_AXIS_VALUE)
        // A 0.03 deflection (≈983) sits inside the 2048 dead zone: no flags.
        session.feedGameControlInput(listOf(0f, 0.03f, 0f, 0f, 0f, 0f), emptySet())
        check("gamepad: a sub-dead-zone deflection feeds no control flags",
            session.gameControlActions.value.controlFlags == 0L)
        // Cursor mode: the shell's pointer position lands in the PX/PY/NX semantic slots.
        session.setGameControlMode(GameControlMode.CURSOR)
        session.setGameControlCursorPosition(100, 50, 200, 100)
        val cursorState = session.gameControl.serverState
        check("gamepad: cursor position feeds PX/PY/NX semantic slots (100/50/16384)",
            cursorState.semanticAxes[2] == 100 && cursorState.semanticAxes[3] == 50 &&
                cursorState.semanticAxes[4] == 16384)

        // ---- The bridge over a scripted fake poller (no XInput DLL on this VM) ----
        class FakePoller(var frame: XInputFrame? = null) : GamepadPoller {
            override val name = "Fake"
            override val available = true
            val rumbles = ArrayList<Pair<Int, Int>>()
            override fun poll(): XInputFrame? = frame
            override fun rumble(leftMotor: Int, rightMotor: Int) { rumbles += leftMotor to rightMotor }
            override fun close() {}
        }
        val fake = FakePoller()
        val bridge = GameControlBridge(session, scope, pollerFactory = { fake })
        check("gamepad: the bridge starts with the gate closed and the poll loop stopped",
            !bridge.isGateOpen && !bridge.isPolling)
        check("gamepad: the XInput poller is unavailable here (no JNI DLL on this VM)",
            !XInputGamepadPoller().available)
        bridge.applySettings(GameControlSettings.DEFAULT)
        check("gamepad: applySettings pushes the dead zones + send flag into the engine",
            session.gameControl.axisOptions.all { it.deadZone == GameControl.DEFAULT_DEAD_ZONE } &&
                session.gameControl.sendToServer)
        // START (TOGGLE_MOUSELOOK) flips AVATAR→MOUSELOOK; the held
        // button fires once (the core edge-detects); release + press
        // flips back.
        session.setGameControlMode(GameControlMode.AVATAR)
        bridge.feedFrame(XInputFrame(0, 0, 0, 0, 0, 0, XInputButtons.START))
        check("gamepad: START toggles AVATAR → MOUSELOOK through the bridge feed",
            session.gameControl.mode == GameControlMode.MOUSELOOK)
        bridge.feedFrame(XInputFrame(0, 0, 0, 0, 0, 0, XInputButtons.START))
        check("gamepad: holding START does not re-toggle (the core edge-detects the misc bit)",
            session.gameControl.mode == GameControlMode.MOUSELOOK)
        bridge.feedFrame(XInputFrame(0, 0, 0, 0, 0, 0, 0))
        bridge.feedFrame(XInputFrame(0, 0, 0, 0, 0, 0, XInputButtons.START))
        check("gamepad: release + START toggles MOUSELOOK → AVATAR",
            session.gameControl.mode == GameControlMode.AVATAR)
        // WEST (TOGGLE_SIT) while disconnected: the one-pulse verb
        // throws (requireConnected), the bridge swallows it, the sit
        // state does not flip, and nothing escapes the feed.
        bridge.feedFrame(XInputFrame(0, 0, 0, 0, 0, 0, XInputButtons.X))
        check("gamepad: a sit toggle while disconnected is swallowed and leaves the sit state standing",
            !bridge.isSitting)
        // Rumble: the pulse records, the zero clears, a disabled
        // toggle records nothing.
        bridge.rumbleTeleport()
        check("gamepad: a teleport rumble pulses both motors",
            fake.rumbles.lastOrNull() == (32768 to 32768))
        bridge.zeroRumble()
        check("gamepad: zeroing the rumble records (0, 0)",
            fake.rumbles.lastOrNull() == (0 to 0))
        bridge.applySettings(GameControlSettings.DEFAULT.copy(rumbleTeleport = false))
        val before = fake.rumbles.size
        bridge.rumbleTeleport()
        check("gamepad: a disabled teleport rumble records nothing",
            fake.rumbles.size == before)
        bridge.applySettings(GameControlSettings.DEFAULT)
        // IM arrival: one fresh IM entry rumbles, a repeat and a
        // local line do not.
        val im = ChatEntry(1L, ChatKind.IM, null, "Friend", "hello", timestampMs = 1L)
        bridge.noteChatEntries(listOf(im))
        check("gamepad: a fresh IM entry pulses the right motor",
            fake.rumbles.lastOrNull() == (0 to 16384))
        bridge.zeroRumble()
        bridge.noteChatEntries(listOf(im, ChatEntry(2L, ChatKind.LOCAL, null, "Me", "hi", timestampMs = 2L)))
        check("gamepad: a repeated IM and a local line rumble nothing",
            fake.rumbles.lastOrNull() == (0 to 0))
        bridge.stop()
        scope.cancel()
    }

    /** The E-6 amblit checks (mirror cycle 57) — the analytic `amblit` term
     * for lit materials. Pure resolver vectors ported 1:1 from the trunk's
     * `AmblitTest` (session 260, 13 tests, hand-computed, pinned cf58687),
     * plus the two bridge-input-rule checks at the end. The per-fragment
     * normal factor and the material bind are the wiring chunk (cycle 58
     * target) — NOT checked here. */
    private fun runAmblitChecks() {
        fun near(expected: DoubleArray, actual: DoubleArray, eps: Double = 1e-12): Boolean {
            if (expected.size != actual.size) return false
            for (i in expected.indices) if (abs(expected[i] - actual[i]) > eps) return false
            return true
        }
        fun closeToD(a: Double, b: Double, eps: Double = 1e-12) = abs(a - b) < eps
        val grey25 = doubleArrayOf(0.25, 0.25, 0.25)
        check("amblit: tmpAmbient at half cloud shadow raises 0.25 to 0.4375",
            near(doubleArrayOf(0.4375, 0.4375, 0.4375), Amblit.tmpAmbient(grey25, 0.5), 1e-9))
        check("amblit: tmpAmbient with no cloud shadow is the ambient itself",
            near(doubleArrayOf(0.1, 0.5, 0.9), Amblit.tmpAmbient(doubleArrayOf(0.1, 0.5, 0.9), 0.0), 1e-9))
        check("amblit: tmpAmbient at full cloud shadow raises 0.25 to 0.625",
            near(doubleArrayOf(0.625, 0.625, 0.625), Amblit.tmpAmbient(grey25, 1.0), 1e-9))
        check("amblit: tmpAmbient is per channel (0.1/0.5/0.9 at half shadow → 0.325/0.625/0.925)",
            near(doubleArrayOf(0.325, 0.625, 0.925), Amblit.tmpAmbient(doubleArrayOf(0.1, 0.5, 0.9), 0.5), 1e-9))
        check("amblit: amblitRaw pins pow(tmp, 0.9)*0.57 (0.4375 → 0.2708663822776884; 0.25 → 0.16368951558707745)",
            near(doubleArrayOf(0.2708663822776884, 0.2708663822776884, 0.2708663822776884),
                Amblit.amblitRaw(doubleArrayOf(0.4375, 0.4375, 0.4375))) &&
                near(doubleArrayOf(0.16368951558707745, 0.16368951558707745, 0.16368951558707745),
                    Amblit.amblitRaw(grey25)))
        check("amblit: ambientLightingFactor is 1.0 perpendicular, 0.75 parallel/anti-parallel, 0.9375 at |dot| 0.5",
            closeToD(1.0, Amblit.ambientLightingFactor(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0)), 1e-9) &&
                closeToD(0.75, Amblit.ambientLightingFactor(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, 1.0)), 1e-9) &&
                closeToD(0.75, Amblit.ambientLightingFactor(doubleArrayOf(0.0, 0.0, -1.0), doubleArrayOf(0.0, 0.0, 1.0)), 1e-9) &&
                closeToD(0.9375, Amblit.ambientLightingFactor(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.8660254037844386, 0.5)), 1e-9))
        check("amblit: per-frame grey, no cloud (0.25 ambient → 0.034345707433052874)",
            closeToD(0.034345707433052874, Amblit.amblitGreyPerFrame(grey25, 0.0)))
        check("amblit: per-frame grey, half cloud (0.25 ambient → 0.08944999032424292)",
            closeToD(0.08944999032424292, Amblit.amblitGreyPerFrame(grey25, 0.5)))
        check("amblit: per-frame grey, full cloud (0.25 ambient → 0.1724679879013701)",
            closeToD(0.1724679879013701, Amblit.amblitGreyPerFrame(grey25, 1.0)))
        check("amblit: classic per-frame keeps RGB — raw × 1.5, no decode, no greyscale (0.25 at half cloud → 0.4062995734165326)",
            near(doubleArrayOf(0.4062995734165326, 0.4062995734165326, 0.4062995734165326),
                Amblit.amblitClassicPerFrame(grey25, 0.5)))
        check("amblit: mix weights — s=1 pure probe, s=0 pure amblit, s=0.5 half amblit + quarter probe, s=1.5 probe 1.5, s<0 clamps to pure amblit",
            run {
                // Field-wise epsilon compare, as the trunk's AmblitTest does
                // (assertEquals per field): data-class == would fail on the
                // s<0 leg, whose probe weight is 0.0 * -0.5 = -0.0 — equal in
                // value, distinct under Double.equals.
                fun w(s: Double, a: Double, p: Double): Boolean {
                    val got = Amblit.probeMixWeights(s)
                    return closeToD(a, got.amblitWeight, 1e-9) && closeToD(p, got.probeWeight, 1e-9)
                }
                w(1.0, 0.0, 1.0) && w(0.0, 1.0, 0.0) && w(0.5, 0.5, 0.25) &&
                    w(1.5, 0.0, 1.5) && w(-0.5, 1.0, 0.0)
            })
        check("amblit: the mix itself — (0.1,0.2,0.3)+(0.4,0.5,0.6) at s=0.5 is (0.15,0.225,0.30); s=1 pure probe, s=0 pure amblit",
            near(doubleArrayOf(0.15, 0.225, 0.30),
                Amblit.mixAmblitProbe(doubleArrayOf(0.1, 0.2, 0.3), doubleArrayOf(0.4, 0.5, 0.6), 0.5), 1e-9) &&
                near(doubleArrayOf(0.4, 0.5, 0.6),
                    Amblit.mixAmblitProbe(doubleArrayOf(0.1, 0.2, 0.3), doubleArrayOf(0.4, 0.5, 0.6), 1.0), 1e-9) &&
                near(doubleArrayOf(0.1, 0.2, 0.3),
                    Amblit.mixAmblitProbe(doubleArrayOf(0.1, 0.2, 0.3), doubleArrayOf(0.4, 0.5, 0.6), 0.0), 1e-9))
        check("amblit: probe scale for an asset — absent key (legacy/auto-adjust) → 1.0, present key → the value",
            closeToD(1.0, Amblit.probeScaleForAsset(null), 1e-9) &&
                closeToD(0.75, Amblit.probeScaleForAsset(0.75), 1e-9))
        check("amblit: the default sky bind is pure probe (grey 0.06071076308473411, weights 0/1 — the additive vanishes)",
            run {
                val bind = Amblit.resolveBind(grey25, 0.2699, 1.0)
                closeToD(0.06071076308473411, bind.grey) &&
                    closeToD(0.0, bind.amblitWeight, 1e-9) && closeToD(1.0, bind.probeWeight, 1e-9)
            })
        check("amblit: bind weights follow the mix — s=0 (1,0), s=0.5 (0.5,0.25), s=2 (0,2), s<0 (1,0)",
            run {
                val zero = Amblit.resolveBind(grey25, 0.0, 0.0)
                val half = Amblit.resolveBind(grey25, 0.0, 0.5)
                val two = Amblit.resolveBind(grey25, 0.0, 2.0)
                val neg = Amblit.resolveBind(grey25, 0.0, -0.5)
                closeToD(1.0, zero.amblitWeight, 1e-9) && closeToD(0.0, zero.probeWeight, 1e-9) &&
                    closeToD(0.5, half.amblitWeight, 1e-9) && closeToD(0.25, half.probeWeight, 1e-9) &&
                    closeToD(0.0, two.amblitWeight, 1e-9) && closeToD(2.0, two.probeWeight, 1e-9) &&
                    closeToD(1.0, neg.amblitWeight, 1e-9) && closeToD(0.0, neg.probeWeight, 1e-9)
            })
        check("amblit: the bind grey is the composition, not a second formula — it equals amblitGreyPerFrame for the same ambient + cloud shadow",
            run {
                val ambient = doubleArrayOf(0.1, 0.5, 0.9)
                val bind = Amblit.resolveBind(ambient, 0.5, 0.5)
                closeToD(Amblit.amblitGreyPerFrame(ambient, 0.5), bind.grey)
            })
        // ---- Bridge input rule: the resolver takes the RAW ambient. ----
        val up = doubleArrayOf(0.0, 0.0, 1.0); val down = doubleArrayOf(0.0, 0.0, -1.0)
        val goldenSky = Env.normalizeSky(mapOf(
            "sunlight_color" to listOf(1.0, 1.0, 1.0), "ambient" to listOf(0.25, 0.25, 0.25),
            "blue_horizon" to listOf(0.5, 0.5, 0.5), "blue_density" to listOf(0.1, 0.1, 0.1),
            "haze_horizon" to 0.0, "haze_density" to 0.0, "density_multiplier" to 1.0,
            "distance_multiplier" to 1.0, "max_y" to 10.0, "glow" to listOf(5.0, 0.001, -0.4799),
            "cloud_shadow" to 0.5, "moon_brightness" to 0.5,
        ))
        val golden = EnvSample(goldenSky, Env.DEFAULT_WATER, Env.skyState(goldenSky, up, down), false)
        check("amblit: the bind from the bridge's raw scene ambient matches the pinned half-cloud grey (0.08944999032424292)",
            closeToD(0.08944999032424292,
                Amblit.resolveBind(ShAmbient.sceneAmbient(golden), goldenSky.cloudShadow, 1.0).grey))
        check("amblit: feeding the RAISED ambient (env.ambientColor, 0.4375) gives a different grey — the input rule is load-bearing, never feed the raised value",
            !closeToD(0.08944999032424292,
                Amblit.resolveBind(golden.ambientColor, goldenSky.cloudShadow, 1.0).grey, 1e-9))
        // ---- Wiring (mirror cycle 59): the uniforms + term in LIT_FRAGMENT,
        // the iblIntensity consequence, the -0.0 trap, the projector term. ----
        val amblitRenderer = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        check("amblit: the lit shader declares the three amblit uniforms (uAmblitGrey / uAmblitLightDir / uAmblitWeight — the precomputed 1−s, never uAmblitProbeScale)",
            amblitRenderer.litShaderHasAmblitUniforms())
        check("amblit: the term accumulates after the projector term and before the water fog (projector → amblit → water fog → haze), linearised-col additive, never emissive / ambientOcclusion",
            amblitRenderer.litShaderHasAmblitTerm())
        check("amblit: the projector term is preserved verbatim — the existing projector predicate (all uniforms, guards, samples, col += projDiffuse + projAmb;) still holds with the amblit block in place",
            amblitRenderer.litShaderHasProjectorTerm())
        check("amblit: iblIntensity is the Lumiya base × probe weight — s=1 reproduces the old pins (1.5147, black 0.05), s=0.5 quarters it, s=0 → 0.0 (the 0.05 floor is gone), s=2 doubles, s=3 clamps to 4.0, s<0 → 0.0",
            run {
                val ambient = doubleArrayOf(0.35, 0.38, 0.45)
                closeToD(1.5147, ShAmbient.iblIntensity(ambient, 1.0), 0.001) &&
                    closeToD(0.05, ShAmbient.iblIntensity(doubleArrayOf(0.0, 0.0, 0.0), 1.0), 1e-9) &&
                    closeToD(0.05, ShAmbient.iblIntensity(doubleArrayOf(0.01, 0.01, 0.01), 1.0), 1e-9) &&
                    closeToD(4.0, ShAmbient.iblIntensity(doubleArrayOf(1.0, 1.0, 1.0), 1.0), 1e-9) &&
                    closeToD(0.0887, ShAmbient.iblIntensity(doubleArrayOf(0.02, 0.02, 0.05), 1.0), 0.001) &&
                    closeToD(0.3787, ShAmbient.iblIntensity(ambient, 0.5), 0.001) &&
                    closeToD(0.0, ShAmbient.iblIntensity(ambient, 0.0), 1e-9) &&
                    closeToD(0.0, ShAmbient.iblIntensity(doubleArrayOf(0.0, 0.0, 0.0), 0.0), 1e-9) &&
                    closeToD(3.0294, ShAmbient.iblIntensity(ambient, 2.0), 0.001) &&
                    closeToD(4.0, ShAmbient.iblIntensity(ambient, 3.0), 1e-9) &&
                    closeToD(0.0, ShAmbient.iblIntensity(ambient, -0.5), 1e-9) &&
                    closeToD(0.0222, ShAmbient.iblIntensity(doubleArrayOf(0.02, 0.02, 0.05), 0.5), 0.001)
            })
        check("amblit: a tiny-negative probe scale yields probeWeight −0.0 — it compares equal under epsilon (never data-class == / Double.equals), and the intensity there is 0.0, not −0.0 leaking anywhere",
            run {
                // probeMixWeights(-1e-17): wMix clamps to 0.0, probeWeight is
                // 0.0 * -1e-17 = -0.0 — equal in value to 0.0, distinct under
                // Double.equals (the s262 trap). Field-wise epsilon compare
                // only, as the mix-weights check above already does.
                val bind = Amblit.resolveBind(grey25, 0.0, -1e-17)
                closeToD(1.0, bind.amblitWeight, 1e-9) && closeToD(0.0, bind.probeWeight, 1e-9) &&
                    closeToD(0.0, ShAmbient.iblIntensity(grey25, -1e-17), 1e-9)
            })
    }

    /** The U-79 checks (mirror cycle 44) — the live minimap + waypoint
     * slot in bridge form. Pure functions + the per-account waypoint
     * store only; the panel itself is compile-verified and its live
     * behaviour is Joe-gated (no display on this VM). Vectors T1–T16
     * from u79-shell-spec.md §14 (T5 is the core's CoarseLocation
     * decode, base-owned — not re-checked here). */
    /**
     * The live material editor state model (mirror cycle 60, Phase 4 shell):
     * a 1:1 port of the trunk's `MaterialEditorTest` 18/18 (Linkpoint-Android
     * remote main 80e6d7ed, sessions 263/264), re-expressed against the base
     * types (`Uuid` for `java.util.UUID`; the base's `ResolvedPbr.textures`
     * carries a null per empty slot, dropped by `toGltfMaterial`). The
     * editor shows the face's merged render material (override ?: base),
     * disables every control for a face with no material or the blank
     * sentinel, tracks one dirty bit per edited field, and builds the full
     * merged override document only when something changed; transparency is
     * baseColorFactor[3] (alpha = 1 − transparency/100); transforms are
     * never edited and survive the merge.
     */
    private fun runMaterialEditorChecks() {
        fun arrEq(a: FloatArray, b: FloatArray, eps: Float = 0.001f): Boolean {
            if (a.size != b.size) return false
            for (i in a.indices) if (kotlin.math.abs(a[i] - b[i]) > eps) return false
            return true
        }
        fun closeTo(a: Float, b: Float, eps: Float = 0.001f) = kotlin.math.abs(a - b) < eps
        val materialId = Uuid.fromString("11111111-2222-3333-4444-555555555555")
        val baseTex = Uuid.fromString("22222222-3333-4444-5555-666666666666")
        val emissiveTex = Uuid.fromString("33333333-4444-5555-6666-777777777777")
        fun baseMaterial() = GltfMaterial(
            baseColor = floatArrayOf(0.2f, 0.4f, 0.6f, 0.8f),
            metallicFactor = 0.3f,
            roughnessFactor = 0.7f,
            textures = mapOf(TextureSlot.BASE_COLOR to baseTex),
        )

        run {
            val state = resolveEditorState(null, null, null)
            check("material-editor: no material shows defaults and is not editable",
                state.faceState == MaterialFaceState.NO_MATERIAL && !state.editable &&
                    !state.hasOverride && !state.hasUnsavedChanges &&
                    arrEq(floatArrayOf(1f, 1f, 1f, 1f), state.material.baseColor) &&
                    buildOverrideDocument(state) == null)
        }
        run {
            val state = resolveEditorState(null, null, Llsd.NIL_UUID)
            check("material-editor: the nil UUID is no material",
                state.faceState == MaterialFaceState.NO_MATERIAL && !state.editable)
        }
        run {
            val state = resolveEditorState(null, null, BLANK_MATERIAL_ASSET_ID)
            check("material-editor: blank material shows defaults and is not editable",
                state.faceState == MaterialFaceState.BLANK && !state.editable &&
                    state.baseMaterialId == BLANK_MATERIAL_ASSET_ID &&
                    arrEq(floatArrayOf(1f, 1f, 1f, 1f), state.material.baseColor))
        }
        run {
            val state = resolveEditorState(baseMaterial(), null, materialId)
            check("material-editor: base-only shows base values and is editable",
                state.faceState == MaterialFaceState.BASE_ONLY && state.editable &&
                    !state.hasOverride && closeTo(0.3f, state.material.metallicFactor) &&
                    closeTo(0.7f, state.material.roughnessFactor) &&
                    arrEq(floatArrayOf(0.2f, 0.4f, 0.6f, 0.8f), state.material.baseColor) &&
                    closeTo(20f, state.transparency) &&
                    state.material.textures[TextureSlot.BASE_COLOR] == baseTex)
        }
        run {
            val override = MaterialOverride(
                baseColor = floatArrayOf(1f, 0f, 0f, 1f),
                metallicFactor = 0.9f,
            )
            val state = resolveEditorState(baseMaterial(), override, materialId)
            check("material-editor: override merges over base",
                state.faceState == MaterialFaceState.OVERRIDE && state.editable &&
                    state.hasOverride &&
                    arrEq(floatArrayOf(1f, 0f, 0f, 1f), state.material.baseColor) &&
                    closeTo(0.9f, state.material.metallicFactor) &&
                    closeTo(0.7f, state.material.roughnessFactor) &&
                    state.material.textures[TextureSlot.BASE_COLOR] == baseTex)
        }
        run {
            val override = MaterialOverride(metallicFactor = 0.4f)
            val state = resolveEditorState(null, override, materialId)
            check("material-editor: override with no base shows override values",
                state.faceState == MaterialFaceState.OVERRIDE && state.editable &&
                    closeTo(0.4f, state.material.metallicFactor) &&
                    closeTo(1f, state.material.roughnessFactor))
        }
        run {
            val state = resolveEditorState(baseMaterial(), null, materialId)
            val edited = applyEdit(state, MaterialEdit.MetallicFactor(0.5f))
            check("material-editor: edit sets the dirty bit and the value",
                edited.dirty == setOf(EditorField.METALLIC_FACTOR) &&
                    edited.hasUnsavedChanges &&
                    closeTo(0.5f, edited.material.metallicFactor) &&
                    closeTo(0.7f, edited.material.roughnessFactor) &&
                    closeTo(0.3f, state.material.metallicFactor))
        }
        run {
            val state = resolveEditorState(null, null, BLANK_MATERIAL_ASSET_ID)
            val edited = applyEdit(state, MaterialEdit.MetallicFactor(0.5f))
            check("material-editor: edit on a non-editable face is a no-op",
                edited == state && edited.dirty.isEmpty() && buildOverrideDocument(edited) == null)
        }
        run {
            val state = resolveEditorState(baseMaterial(), null, materialId)
            val edited = applyEdit(state, MaterialEdit.Transparency(25f))
            check("material-editor: transparency round-trips through alpha",
                closeTo(0.25f, alphaFromTransparency(75f)) &&
                    closeTo(75f, transparencyFromAlpha(0.25f)) &&
                    closeTo(1f, alphaFromTransparency(0f)) &&
                    closeTo(0f, alphaFromTransparency(100f)) &&
                    closeTo(0.75f, edited.material.baseColor[3]) &&
                    closeTo(25f, edited.transparency) &&
                    edited.dirty == setOf(EditorField.BASE_COLOR))
        }
        run {
            val state = resolveEditorState(baseMaterial(), null, materialId)
            val edited = applyEdit(state, MaterialEdit.BaseColor(floatArrayOf(1f, 0f, 0f)))
            check("material-editor: base-colour edit keeps alpha",
                arrEq(floatArrayOf(1f, 0f, 0f, 0.8f), edited.material.baseColor))
        }
        run {
            val state = resolveEditorState(baseMaterial(), null, materialId)
            check("material-editor: buildOverrideDocument returns null when clean",
                buildOverrideDocument(state) == null)
        }
        run {
            val override = MaterialOverride(metallicFactor = 0.9f)
            val state = resolveEditorState(baseMaterial(), override, materialId)
            val edited = applyEdit(state, MaterialEdit.RoughnessFactor(0.1f))
            val doc = buildOverrideDocument(edited)
            check("material-editor: buildOverrideDocument returns the merged doc when dirty",
                doc != null && closeTo(0.1f, doc.roughnessFactor) &&
                    closeTo(0.9f, doc.metallicFactor) &&
                    doc.textures[TextureSlot.BASE_COLOR] == baseTex)
        }
        run {
            val state = resolveEditorState(baseMaterial(), null, materialId)
            val edited = applyEdit(state, MaterialEdit.BaseColorTexture(null))
            check("material-editor: clearing a texture removes the slot",
                edited.material.textures[TextureSlot.BASE_COLOR] == null &&
                    edited.dirty == setOf(EditorField.BASE_COLOR_TEXTURE))
        }
        run {
            val state = resolveEditorState(baseMaterial(), null, materialId)
            val edited = applyEdit(state, MaterialEdit.EmissiveTexture(emissiveTex))
            check("material-editor: setting a texture adds the slot",
                edited.material.textures[TextureSlot.EMISSIVE] == emissiveTex &&
                    edited.dirty == setOf(EditorField.EMISSIVE_TEXTURE))
        }
        run {
            val state = resolveEditorState(baseMaterial(), null, materialId)
            var edited = applyEdit(state, MaterialEdit.DoubleSided(true))
            edited = applyEdit(edited, MaterialEdit.AlphaMode(AlphaMode.MASK))
            edited = applyEdit(edited, MaterialEdit.AlphaCutoff(0.3f))
            check("material-editor: double-sided + alpha-mode + alpha-cutoff edits",
                edited.material.doubleSided &&
                    edited.material.alphaMode == AlphaMode.MASK &&
                    closeTo(0.3f, edited.material.alphaCutoff) &&
                    edited.dirty == setOf(EditorField.DOUBLE_SIDED, EditorField.ALPHA_MODE, EditorField.ALPHA_CUTOFF))
        }
        run {
            val override = MaterialOverride(
                transforms = mapOf(TextureSlot.NORMAL to TextureTransform(scaleU = 2f, scaleV = 3f)),
            )
            val state = resolveEditorState(baseMaterial(), override, materialId)
            val edited = applyEdit(state, MaterialEdit.MetallicFactor(0.2f))
            val doc = buildOverrideDocument(edited)
            check("material-editor: transforms survive the merge",
                closeTo(2f, state.material.transforms[TextureSlot.NORMAL]?.scaleU ?: 0f) &&
                    doc != null &&
                    closeTo(2f, doc.transforms[TextureSlot.NORMAL]?.scaleU ?: 0f) &&
                    closeTo(3f, doc.transforms[TextureSlot.NORMAL]?.scaleV ?: 0f))
        }
        run {
            val state = resolveEditorState(baseMaterial(), null, materialId)
            var edited = applyEdit(state, MaterialEdit.MetallicFactor(2f))
            val metallicClamped = closeTo(1f, edited.material.metallicFactor)
            edited = applyEdit(edited, MaterialEdit.RoughnessFactor(-1f))
            val roughnessClamped = closeTo(0f, edited.material.roughnessFactor)
            edited = applyEdit(edited, MaterialEdit.AlphaCutoff(5f))
            check("material-editor: factors are clamped",
                metallicClamped && roughnessClamped && closeTo(1f, edited.material.alphaCutoff))
        }
        run {
            val state = resolveEditorState(baseMaterial(), null, materialId)
            var edited = applyEdit(state, MaterialEdit.MetallicFactor(0.5f))
            edited = applyEdit(edited, MaterialEdit.EmissiveColor(floatArrayOf(0.1f, 0.2f, 0.3f)))
            check("material-editor: multiple edits accumulate dirty bits",
                edited.dirty == setOf(EditorField.METALLIC_FACTOR, EditorField.EMISSIVE_COLOR) &&
                    arrEq(floatArrayOf(0.1f, 0.2f, 0.3f), edited.material.emissive))
        }
    }

    /** The U-56 checks (mirror cycle 61) — Simplified / onboarding
     * mode: the core parse + defaults + first-run rules (D56.1–D56.6,
     * ported from the base's ViewerModeTest 9 + ModeSessionTest 5 +
     * the first_login LoginTest vector), the bridge's per-account
     * store round-trip (temp dir, deleted after), the session verbs
     * through a real ViewerSession (stub Http — no network), the
     * draw-distance flips (the value sendAgentUpdate passes as the
     * far — ViewerSession.kt:6017), the first_login vs first-run
     * separation, and the Scenegate menu trim mapped onto the
     * bridge's tabs. No grid leg in this sandbox; the live leg is
     * Joe-gated. */
    private fun runViewerModeChecks() {
        // ---- Parse (D56.2 — fails OPEN to Extended) ----
        check("viewer-mode: parse simplified (exact)",
            ViewerMode.parse("simplified") == ViewerMode.Simplified)
        check("viewer-mode: parse is case-insensitive and trims whitespace",
            ViewerMode.parse("  SIMPLIFIED  ") == ViewerMode.Simplified &&
                ViewerMode.parse("Extended") == ViewerMode.Extended)
        check("viewer-mode: parse null / empty / unknown fails open to Extended",
            ViewerMode.parse(null) == ViewerMode.Extended &&
                ViewerMode.parse("") == ViewerMode.Extended &&
                ViewerMode.parse("banana") == ViewerMode.Extended &&
                ViewerMode.parse("simplifiedx") == ViewerMode.Extended)
        // ---- Fresh-install default (parse ≠ default, D56.2) ----
        check("viewer-mode: fresh-install default is Simplified (NOT the parse rule)",
            ViewerMode.DEFAULT_MODE == ViewerMode.Simplified &&
                ViewerModeState.fresh() == ViewerModeState(ViewerMode.Simplified, true))
        check("viewer-mode: parse of a missing mode line is Extended — the fresh default comes from loadViewerMode(null), never from parse",
            ViewerModeState.parse("# linkpoint-viewer-mode v1\nfirst_run=true\n").mode == ViewerMode.Extended)
        // ---- Defaults bundles (D56.1 + D56.4) ----
        val simp = ViewerMode.Simplified.defaults
        val ext = ViewerMode.Extended.defaults
        check("viewer-mode: Simplified draw distance is 64 m (chosen, not a Scenegate fact)",
            simp.drawDistanceMeters == 64f)
        check("viewer-mode: Extended draw distance is 128 m (today's agentUpdate far default, unchanged)",
            ext.drawDistanceMeters == 128f)
        check("viewer-mode: Simplified camera tuning is Scenegate-faithful (avatar visible, (-2, 0, -0.4), scale 1.3)",
            simp.firstPersonAvatarVisible &&
                simp.cameraOffsetRearView == CameraOffset(-2.0f, 0.0f, -0.4f) &&
                simp.cameraOffsetScale == 1.3f)
        check("viewer-mode: Extended camera tuning is the official values (avatar hidden, (-3, 0, 0.75), scale 1.0)",
            !ext.firstPersonAvatarVisible &&
                ext.cameraOffsetRearView == CameraOffset(-3.0f, 0.0f, 0.75f) &&
                ext.cameraOffsetScale == 1.0f)
        // ---- Serialize / parse round-trip + corrupt-file behaviour (D56.5) ----
        val freshText = ViewerModeState.fresh().serialize()
        check("viewer-mode: fresh state serializes to the v1 format",
            freshText == "# linkpoint-viewer-mode v1\nmode=simplified\nfirst_run=true\n")
        check("viewer-mode: serialize/parse round-trips both modes",
            ViewerModeState.parse(freshText) == ViewerModeState.fresh() &&
                ViewerModeState.parse(ViewerModeState(ViewerMode.Extended, false).serialize()) ==
                ViewerModeState(ViewerMode.Extended, false))
        check("viewer-mode: parse tolerates comments, blank lines and unknown keys",
            ViewerModeState.parse(
                "# linkpoint-viewer-mode v1\n\nmode=extended\n# a comment\nunknown_key=yes\nfirst_run=false\n",
            ) == ViewerModeState(ViewerMode.Extended, false))
        check("viewer-mode: corrupt mode fails open to Extended, corrupt first_run fails safe to true",
            ViewerModeState.parse("mode=banana\nfirst_run=maybe\n") ==
                ViewerModeState(ViewerMode.Extended, true))
        // ---- The bridge's per-account store (temp dir, deleted after) ----
        val dir = java.nio.file.Files.createTempDirectory("lp-u56-").toFile()
        try {
            check("viewer-mode: per-account name uses the shared slug",
                viewerModeFileName("agni", "Lyra Sunspire") == "viewer-mode-agni-lyra-sunspire.txt" &&
                    viewerModeFileName("agni", "") == "viewer-mode-agni-unknown.txt")
            check("viewer-mode: a missing file reads null — the normal first-run state",
                ViewerModeStore.readText("agni", "Nobody Here", dir) == null)
            // ---- Session verbs through the real ViewerSession (stub Http — no network is touched) ----
            val stubHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                    throw UnsupportedOperationException("selftest stub — no network")
                override suspend fun post(
                    url: String, body: ByteArray, contentType: String,
                    headers: Map<String, String>, timeoutMs: Int,
                ): HttpResponse = throw UnsupportedOperationException("selftest stub — no network")
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(stubHttp, scope)
            ViewerModeStore.loadInto(session, "agni", "Lyra Sunspire", dir)
            check("viewer-mode: loadInto with no file gives the fresh default (Simplified, first run, far 64 m)",
                session.viewerMode.value == ViewerModeState.fresh() &&
                    session.drawDistanceMeters() == 64f)
            check("viewer-mode: first_login starts null — separate from install first-run (D56.3)",
                session.loginFirstLogin.value == null && session.viewerMode.value.firstRun)
            ViewerModeStore.save(session, "agni", "Lyra Sunspire", dir)
            check("viewer-mode: store save + read round-trips the fresh state text",
                ViewerModeStore.readText("agni", "Lyra Sunspire", dir) == freshText)
            session.setViewerMode(ViewerMode.Extended)
            check("viewer-mode: setViewerMode flips to Extended — far 128 m (the agentUpdate value)",
                session.viewerMode.value.mode == ViewerMode.Extended &&
                    session.drawDistanceMeters() == 128f)
            check("viewer-mode: a mode flip never touches the first-run flag",
                session.viewerMode.value.firstRun)
            session.setViewerMode(ViewerMode.Simplified)
            check("viewer-mode: flip back to Simplified — far 64 m again",
                session.viewerMode.value.mode == ViewerMode.Simplified &&
                    session.drawDistanceMeters() == 64f)
            ViewerModeStore.save(session, "agni", "Lyra Sunspire", dir)
            val second = ViewerSession(stubHttp, scope)
            ViewerModeStore.loadInto(second, "agni", "Lyra Sunspire", dir)
            check("viewer-mode: a saved Extended state loads back as Extended on a new session",
                run {
                    second.setViewerMode(ViewerMode.Extended)
                    ViewerModeStore.save(second, "agni", "Lyra Sunspire", dir)
                    val third = ViewerSession(stubHttp, scope)
                    ViewerModeStore.loadInto(third, "agni", "Lyra Sunspire", dir)
                    third.viewerMode.value == ViewerModeState(ViewerMode.Extended, true)
                })
            check("viewer-mode: loadViewerMode with corrupt text fails open to Extended in-session",
                run {
                    val corrupt = ViewerSession(stubHttp, scope)
                    corrupt.loadViewerMode("mode=banana\nfirst_run=maybe\n")
                    corrupt.viewerMode.value == ViewerModeState(ViewerMode.Extended, true)
                })
            check("viewer-mode: viewerModeText serializes the live state for the file",
                run {
                    val probe = ViewerSession(stubHttp, scope)
                    probe.loadViewerMode("mode=extended\nfirst_run=false\n")
                    probe.viewerModeText() == "# linkpoint-viewer-mode v1\nmode=extended\nfirst_run=false\n"
                })
        } finally {
            dir.deleteRecursively()
        }
        // ---- The Scenegate menu trim, mapped onto the bridge's tabs (F297.2) ----
        check("viewer-mode: Simplified hides the Communicate tabs (Messages, Friends, Groups)",
            viewerModeHiddenTabs(ViewerMode.Simplified) == listOf("Messages", "Friends", "Groups"))
        check("viewer-mode: Extended hides nothing",
            viewerModeHiddenTabs(ViewerMode.Extended).isEmpty())
        // ---- Label helpers ----
        check("viewer-mode: defaults line carries the draw distance and the camera tuning",
            formatViewerModeDefaults(ViewerMode.Simplified).contains("64 m") &&
                formatViewerModeDefaults(ViewerMode.Simplified).contains("(-2.00, 0.00, -0.40)") &&
                formatViewerModeDefaults(ViewerMode.Extended).contains("128 m"))
        check("viewer-mode: first-run line welcomes on a first run and settles after",
            formatFirstRunLine(true).startsWith("First run — welcome") &&
                formatFirstRunLine(false).startsWith("First run done"))
        check("viewer-mode: first-login line keeps the grid flag separate from install first-run (null = not sent)",
            formatFirstLoginLine(true).contains("yes") &&
                formatFirstLoginLine(false).contains("no") &&
                formatFirstLoginLine(null).contains("not sent by this grid"))
    }

    /** The U-57 checks (mirror cycle 62) — render-others-as /
     * avatar-complexity management: the official defaults, the
     * bridge's settings file format, the core's exceptions format,
     * the decision machinery at the pure-function level, the jelly
     * colours, the update-period / region-notification helpers, the
     * session verbs through a stub session (no network), and the
     * bridge's label / warning-line / draw-action helpers. */
    private fun runRenderComplexityChecks() {
        val d = RenderSettings.DEFAULT
        // ---- Official defaults (official-settings-26.5.xml @ cf586871) ----
        check("u57: RenderSettings.DEFAULT carries the official defaults (mode 0, max complexity 0 = disabled, max non-impostors 12, max ART 4.699 ms, friends-only off)",
            d.complexityMode == RenderComplexityMode.LIMIT_BY_COMPLEXITY &&
                d.maxComplexity == 0 && d.maxNonImpostors == 12 && d.maxArtMs == 4.699f &&
                !d.friendsOnly)
        check("u57: Catznip defaults are the core's choices (friends always full ON, nearby exceptions OFF, nearby range 20 m, others mode EVERYONE)",
            d.friendsAlwaysFull && !d.nearbyExceptions && d.nearbyRangeMeters == 20.0f &&
                d.othersMode == RenderOthersMode.EVERYONE)
        check("u57: the remaining defaults (popup delay 300 s, own-complexity notice off, jelly not colourised, slider max 66 = unlimited)",
            d.complexityChangesPopUpDelay == 300 && d.showMyComplexityChanges == 0 &&
                !d.colorizeJellydolls && RenderSettings.NON_IMPOSTORS_MAX_SLIDER == 66)
        // ---- The bridge's settings file format (fail-open per key) ----
        val serialized = serializeRenderSettings(d)
        check("u57: settings serialize to the v1 format (header + max_non_impostors=12)",
            serialized.startsWith("# linkpoint-render-settings v1\n") &&
                serialized.contains("max_non_impostors=12\n"))
        check("u57: settings serialize/parse round-trips the defaults",
            parseRenderSettings(serialized) == d)
        check("u57: settings parse of a missing / blank text is the official defaults",
            parseRenderSettings(null) == d && parseRenderSettings("") == d &&
                parseRenderSettings("  \n# only a comment\n") == d)
        check("u57: settings parse fails open per key (bad mode / complexity / friends-only fall back, out-of-range non-impostors clamps to 66, bad others mode falls back)",
            parseRenderSettings(
                "complexity_mode=banana\nmax_complexity=abc\nmax_non_impostors=999\n" +
                    "friends_only=maybe\nothers_mode=NOPE\n",
            ) == d.copy(maxNonImpostors = 66))
        check("u57: settings parse keeps good keys and ignores unknown keys + comments",
            parseRenderSettings(
                "# linkpoint-render-settings v1\nmax_complexity=50000\nunknown_key=yes\n" +
                    "friends_only=true\n",
            ) == d.copy(maxComplexity = 50000, friendsOnly = true))
        // ---- The core's exceptions format (linkpoint-render-exceptions v1) ----
        val exId1 = Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa1")
        val exId2 = Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa2")
        val exId3 = Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa3")
        val exceptions = RenderExceptions(mapOf(exId1 to VisualMuteSettings.DO_NOT_RENDER, exId2 to VisualMuteSettings.ALWAYS_RENDER))
        check("u57: exceptions serialize to the core's v1 format (header, sorted by UUID, setting values 1 and 2)",
            exceptions.serialize() == "# linkpoint-render-exceptions v1\n" +
                "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa1 1\n" +
                "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa2 2\n")
        check("u57: exceptions serialize/parse round-trips",
            RenderExceptions.parse(exceptions.serialize()) == exceptions)
        check("u57: exceptions parse drops garbage lines, bad UUIDs and bad setting values, never fatal",
            RenderExceptions.parse(
                "garbage\n$exId1 1\n$exId2 9\nnot-a-uuid 1\n",
            ) == RenderExceptions(mapOf(exId1 to VisualMuteSettings.DO_NOT_RENDER)))
        check("u57: exceptions with(NORMALLY) removes the entry, without() removes it too",
            exceptions.with(exId1, VisualMuteSettings.NORMALLY) ==
                RenderExceptions(mapOf(exId2 to VisualMuteSettings.ALWAYS_RENDER)) &&
                exceptions.without(exId2) ==
                RenderExceptions(mapOf(exId1 to VisualMuteSettings.DO_NOT_RENDER)))
        // ---- The decision machinery (pure functions, RenderMode.kt) ----
        val plain = RenderDecisionInputs(isSelf = false)
        check("u57: decideRender — self is always FULL (even over the limit, even in ONLY_SELF)",
            decideRender(plain.copy(isSelf = true, complexity = 999999), d.copy(maxComplexity = 1), 2) == RenderDecision.FULL &&
                decideRender(plain.copy(isSelf = true), d.copy(othersMode = RenderOthersMode.ONLY_SELF), 2) == RenderDecision.FULL)
        check("u57: decideRender — the mute list beats everything (HIDDEN, never resurrected as an imposter by a mode switch, D57.1)",
            decideRender(plain.copy(isMuted = true), d.copy(othersMode = RenderOthersMode.IMPOSTERS), 2) == RenderDecision.HIDDEN)
        check("u57: decideRender — ALWAYS_RENDER still yields full in SILHOUETTES mode, DO_NOT_RENDER still yields a silhouette in IMPOSTERS mode (D57.1)",
            decideRender(plain.copy(setting = VisualMuteSettings.ALWAYS_RENDER), d.copy(othersMode = RenderOthersMode.SILHOUETTES), 2) == RenderDecision.FULL &&
                decideRender(plain.copy(setting = VisualMuteSettings.DO_NOT_RENDER), d.copy(othersMode = RenderOthersMode.IMPOSTERS), 2) == RenderDecision.SILHOUETTE)
        check("u57: decideRender — ONLY_SELF is absolute for non-self avatars but exempts control avatars (D57.2, the U-58 interaction)",
            decideRender(plain, d.copy(othersMode = RenderOthersMode.ONLY_SELF), 2) == RenderDecision.HIDDEN &&
                decideRender(plain.copy(isControlAvatar = true), d.copy(othersMode = RenderOthersMode.ONLY_SELF), 2) == RenderDecision.FULL)
        check("u57: decideRender — SELF_AND_EXCEPTIONS hides non-exceptions and renders exceptions; IMPOSTERS impostors non-exceptions; SILHOUETTES silhouettes non-exceptions",
            decideRender(plain, d.copy(othersMode = RenderOthersMode.SELF_AND_EXCEPTIONS), 2) == RenderDecision.HIDDEN &&
                decideRender(plain.copy(isException = true), d.copy(othersMode = RenderOthersMode.SELF_AND_EXCEPTIONS), 2) == RenderDecision.FULL &&
                decideRender(plain, d.copy(othersMode = RenderOthersMode.IMPOSTERS), 2) == RenderDecision.IMPOSTER &&
                decideRender(plain.copy(isException = true), d.copy(othersMode = RenderOthersMode.IMPOSTERS), 2) == RenderDecision.FULL &&
                decideRender(plain, d.copy(othersMode = RenderOthersMode.SILHOUETTES), 2) == RenderDecision.SILHOUETTE)
        check("u57: decideRender — over the complexity limit renders as a jelly; inside the non-impostor budget renders fully, past it as an imposter",
            decideRender(plain.copy(complexity = 200), d.copy(maxComplexity = 100), 2) == RenderDecision.SILHOUETTE &&
                decideRender(plain, d, 12) == RenderDecision.FULL &&
                decideRender(plain, d, 13) == RenderDecision.IMPOSTER)
        check("u57: isTooComplex — mode 2 mutes every non-friend outright (control avatars excepted); self and always-render are never too complex",
            isTooComplex(plain, d.copy(complexityMode = RenderComplexityMode.ONLY_SHOW_FRIENDS)) &&
                !isTooComplex(plain.copy(isControlAvatar = true), d.copy(complexityMode = RenderComplexityMode.ONLY_SHOW_FRIENDS)) &&
                !isTooComplex(plain.copy(isSelf = true, complexity = 999999), d.copy(maxComplexity = 1)) &&
                !isTooComplex(plain.copy(setting = VisualMuteSettings.ALWAYS_RENDER, complexity = 999999), d.copy(maxComplexity = 1)))
        check("u57: isTooComplex / isVisuallyMuted — a control avatar over the limit IS too complex (F57.13), but only the too-slow rule mutes it visually",
            isTooComplex(plain.copy(isControlAvatar = true, complexity = 200), d.copy(maxComplexity = 100)) &&
                !isVisuallyMuted(plain.copy(isControlAvatar = true, complexity = 200), d.copy(maxComplexity = 100)))
        check("u57: isTooSlow — mode 2 and friends-only make every non-friend too slow; friends in mode 1 and always-render avatars never are",
            isTooSlow(plain, d.copy(complexityMode = RenderComplexityMode.ONLY_SHOW_FRIENDS)) &&
                isTooSlow(plain, d.copy(friendsOnly = true)) &&
                !isTooSlow(plain.copy(isFriend = true), d.copy(complexityMode = RenderComplexityMode.ALWAYS_SHOW_FRIENDS)) &&
                !isTooSlow(plain.copy(setting = VisualMuteSettings.ALWAYS_RENDER, tooSlow = true), d))
        check("u57: computeTooSlow — at the ART limit both flags set; under it neither (the 2x shadow rule, D57.7)",
            computeTooSlow(5.0f, d, plain) == (true to true) &&
                computeTooSlow(1.0f, d, plain) == (false to false))
        check("u57: shouldImpostor — self never, visually muted always, otherwise the rank against the non-impostor budget",
            !shouldImpostor(plain.copy(isSelf = true), d, 99) &&
                shouldImpostor(plain.copy(setting = VisualMuteSettings.DO_NOT_RENDER), d, 2) &&
                shouldImpostor(plain, d, 13) && !shouldImpostor(plain, d, 12))
        check("u57: updateImpostorRendering — the slider at max (66) means unlimited, otherwise the budget",
            updateImpostorRendering(66) == (0 to false) &&
                updateImpostorRendering(12) == (12 to true) &&
                updateImpostorRendering(0) == (0 to true))
        check("u57: computeUpdatePeriod — a muted avatar updates every 64 frames, a normal one every frame",
            computeUpdatePeriod(plain.copy(setting = VisualMuteSettings.DO_NOT_RENDER), d, 2, 10.0f, 1.0f, 2) == 64 &&
                computeUpdatePeriod(plain, d, 2, 10.0f, 1.0f, 2) == 1)
        check("u57: shouldNotifyRegion — a drop to/from zero notifies, a >10% change notifies, a steady state does not (D57.10)",
            shouldNotifyRegion(0, 0, 5, 2) && shouldNotifyRegion(5, 2, 0, 0) &&
                shouldNotifyRegion(6, 2, 5, 2) && !shouldNotifyRegion(5, 2, 5, 2))
        // ---- Jelly colours (calcMutedAVColor, verbatim) ----
        check("u57: jellyColor — DO_NOT_RENDER, MUTE_LIST and non-colourised too-complex are the 0.3 grey; SIMPLE_IMPOSTER is white",
            jellyColor(exId1, JellyReason.DO_NOT_RENDER).contentEquals(floatArrayOf(0.3f, 0.3f, 0.3f)) &&
                jellyColor(exId1, JellyReason.MUTE_LIST).contentEquals(floatArrayOf(0.3f, 0.3f, 0.3f)) &&
                jellyColor(exId1, JellyReason.TOO_COMPLEX).contentEquals(floatArrayOf(0.3f, 0.3f, 0.3f)) &&
                jellyColor(exId1, JellyReason.SIMPLE_IMPOSTER).contentEquals(floatArrayOf(1f, 1f, 1f)))
        check("u57: jellyColor — the colourised path is deterministic per UUID and scaled (every component at most 0.28)",
            jellyColor(exId1, JellyReason.TOO_COMPLEX, true)
                .contentEquals(jellyColor(exId1, JellyReason.TOO_COMPLEX, true)) &&
                jellyColor(exId1, JellyReason.TOO_COMPLEX, true).all { it <= 0.28f } &&
                !jellyColor(exId1, JellyReason.TOO_SLOW, true)
                    .contentEquals(floatArrayOf(0.3f, 0.3f, 0.3f)))
        // ---- Session verbs through a stub session (no network is touched) ----
        val stubHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                throw UnsupportedOperationException("selftest stub — no network")
            override suspend fun post(
                url: String, body: ByteArray, contentType: String,
                headers: Map<String, String>, timeoutMs: Int,
            ): HttpResponse = throw UnsupportedOperationException("selftest stub — no network")
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = java.nio.file.Files.createTempDirectory("lp-u57-").toFile()
        try {
            val session = ViewerSession(stubHttp, scope)
            RenderComplexityStore.loadInto(session, "agni", "Lyra Sunspire", dir)
            check("u57: loadInto with no files gives the official defaults and empty exceptions",
                session.renderSettings.value == RenderSettings.DEFAULT &&
                    session.renderExceptions.value == RenderExceptions.EMPTY)
            check("u57: complexityFor an unknown avatar is null (not a zero-cost avatar)",
                session.complexityFor(exId1) == null)
            session.setRenderSettings(d.copy(othersMode = RenderOthersMode.IMPOSTERS))
            check("u57: setRenderSettings flips the mode in-session",
                session.renderSettings.value.othersMode == RenderOthersMode.IMPOSTERS)
            session.setAvatarRenderSetting(exId1, VisualMuteSettings.DO_NOT_RENDER)
            check("u57: a DO_NOT_RENDER exception renders as a silhouette even in IMPOSTERS mode (D57.1, session-level)",
                session.renderDecisionFor(exId1, 2) == RenderDecision.SILHOUETTE)
            session.clearAvatarRenderSetting(exId1)
            check("u57: clearing the exception renders fully again in IMPOSTERS mode (exceptions do not linger)",
                session.renderDecisionFor(exId1, 2) == RenderDecision.IMPOSTER)
            session.loadRenderExceptions(exceptions.serialize())
            check("u57: loadRenderExceptions loads the v1 text and renderExceptionsText re-serializes it canonically",
                session.renderExceptions.value == exceptions &&
                    session.renderExceptionsText() == exceptions.serialize())
            RenderComplexityStore.save(session, "agni", "Lyra Sunspire", dir)
            check("u57: store save + read round-trips the settings text and the exceptions text",
                RenderComplexityStore.readSettingsText("agni", "Lyra Sunspire", dir) ==
                    serializeRenderSettings(session.renderSettings.value) &&
                    RenderComplexityStore.readExceptionsText("agni", "Lyra Sunspire", dir) ==
                    exceptions.serialize())
            check("u57: per-account names use the shared slug",
                renderSettingsFileName("agni", "Lyra Sunspire") == "render-settings-agni-lyra-sunspire.txt" &&
                    renderExceptionsFileName("agni", "Lyra Sunspire") == "render-exceptions-agni-lyra-sunspire.txt")
            check("u57: jellyReasonFor — a DO_NOT_RENDER exception reads DO_NOT_RENDER; a plain avatar with no cost and no exception reads TOO_SLOW by elimination",
                jellyReasonFor(session, exId1) == JellyReason.DO_NOT_RENDER &&
                    jellyReasonFor(session, exId3) == JellyReason.TOO_SLOW)
            check("u57: avatarMarkerJellyColor — the plain avatar's jelly is the 0.3 grey (colourise off by default)",
                avatarMarkerJellyColor(session, exId3).contentEquals(floatArrayOf(0.3f, 0.3f, 0.3f)))
        } finally {
            dir.deleteRecursively()
        }
        // ---- Label / format helpers (shared by the panel and the selftest) ----
        check("u57: all five Catznip mode labels round-trip (pin all five from the file, do not guess the fifth)",
            RenderOthersMode.entries.all { renderOthersModeFromLabel(renderOthersModeLabel(it)) == it } &&
                RENDER_OTHERS_MODE_LABELS == listOf(
                    "Everyone", "Everyone as imposters", "Everyone as silhouettes",
                    "Only self + exceptions", "Only myself",
                ))
        check("u57: an unknown others-mode label fails open to EVERYONE",
            renderOthersModeFromLabel("banana") == RenderOthersMode.EVERYONE &&
                renderOthersModeFromLabel(null) == RenderOthersMode.EVERYONE)
        check("u57: all three complexity-mode labels round-trip",
            RenderComplexityMode.entries.all { renderComplexityModeFromLabel(renderComplexityModeLabel(it)) == it })
        check("u57: the warning-bar line is settled when no avatars are nearby, all-full when everyone renders fully",
            formatRenderWarningLine(emptyList(), null) == "No avatars nearby yet." &&
                formatRenderWarningLine(
                    listOf(AvatarRenderEntry("A", exId1, 10, RenderDecision.FULL, 2)),
                    null,
                ) == "Everyone nearby is rendered fully.")
        check("u57: the warning-bar line names each non-full avatar (complexity + decision + rank) and appends the region counts",
            formatRenderWarningLine(
                listOf(
                    AvatarRenderEntry("B", exId1, 200, RenderDecision.SILHOUETTE, 3),
                    AvatarRenderEntry("C", exId2, 0, RenderDecision.IMPOSTER, 4),
                    AvatarRenderEntry("D", exId1, 10, RenderDecision.FULL, 2),
                ),
                RenderInfoRegionReport(5, 2),
            ) == "Not everyone is rendered fully — B — complexity 200, jelly (silhouette) (rank 3); " +
                "C — complexity 0, imposter (rank 4). Region reports 5 avatars, 2 over the limit.")
        check("u57: the per-avatar line reports an uncomputed complexity honestly, never as zero",
            formatAvatarRenderLine(AvatarRenderEntry("E", exId1, null, RenderDecision.FULL, 2)) ==
                "E — complexity not computed yet, rendered fully (rank 2)")
        check("u57: the settings summary carries the mode, the limit, the non-impostor budget and the friends rule",
            formatRenderSettingsSummary(d).contains("Everyone") &&
                formatRenderSettingsSummary(d).contains("complexity unlimited") &&
                formatRenderSettingsSummary(d).contains("non-impostors 12") &&
                formatRenderSettingsSummary(d.copy(maxComplexity = 100, friendsOnly = true))
                    .contains("max complexity 100") &&
                formatRenderSettingsSummary(d.copy(maxComplexity = 100, friendsOnly = true))
                    .contains("friends only"))
        // ---- The renderer's draw actions + the download-suppression hook ----
        check("u57: drawActionForDecision — FULL draws, SILHOUETTE jellies, HIDDEN skips, IMPOSTER draws the full marker (no billboard path yet, never faked)",
            drawActionForDecision(RenderDecision.FULL) == AvatarMarkerDraw.FULL &&
                drawActionForDecision(RenderDecision.IMPOSTER) == AvatarMarkerDraw.FULL &&
                drawActionForDecision(RenderDecision.SILHOUETTE) == AvatarMarkerDraw.JELLY &&
                drawActionForDecision(RenderDecision.HIDDEN) == AvatarMarkerDraw.HIDDEN)
        check("u57: avatarTexturesSuppressed — silhouettes and hidden avatars suppress downloads, full and imposter avatars do not (the imposter's texture IS the billboard)",
            avatarTexturesSuppressed(RenderDecision.SILHOUETTE) &&
                avatarTexturesSuppressed(RenderDecision.HIDDEN) &&
                !avatarTexturesSuppressed(RenderDecision.FULL) &&
                !avatarTexturesSuppressed(RenderDecision.IMPOSTER))
    }

    /** The ObjectMedia checks (mirror cycle 63) — a port of the trunk's
     * `ObjectMediaTest` 13/13 (Android `c36b5ac6`, sessions 265/266), with
     * the trunk's `SceneStore` vectors re-expressed through the bridge's
     * [ObjectMediaTracker] and the trunk's session-fetch vectors covered
     * by the tracker's planner + stub-Http cap fetch. The trunk's
     * ObjectDecoder vector (full/compressed updates carry the version) has
     * no bridge equivalent — base owns the decoder and base `SimObject`
     * has no `mediaVersion` yet (O-M63-1) — so it is pinned here as the
     * tracker carrying the version string a Full update supplies. */
    private fun runObjectMediaChecks() {
        val updateId = Uuid.fromString("11111111-2222-3333-4444-555555555555")
        val version1 = "x-mv:0000000001/$updateId"
        val version2 = "x-mv:0000000002/$updateId"
        val version0 = "x-mv:0000000000/00000000-0000-0000-0000-000000000000"
        val objId = Uuid(5L, 77L)

        // ---- Trunk vector 1: parseMediaVersion reads version + update id ----
        check("om: parseMediaVersion reads the version and update id (v1, v0 + zero id)",
            ObjectMedia.parseMediaVersion(version1) == MediaVersion(1, updateId) &&
                ObjectMedia.parseMediaVersion(version0) == MediaVersion(0, Uuid.ZERO))
        // ---- Trunk vector 2: parseMediaVersion rejects garbage ----
        check("om: parseMediaVersion rejects null / empty / plain URL / missing slash / bad version / bad uuid / empty version",
            ObjectMedia.parseMediaVersion(null) == null &&
                ObjectMedia.parseMediaVersion("") == null &&
                ObjectMedia.parseMediaVersion("https://example.com/video.mp4") == null &&
                ObjectMedia.parseMediaVersion("x-mv:0000000001") == null &&
                ObjectMedia.parseMediaVersion("x-mv:abc/$updateId") == null &&
                ObjectMedia.parseMediaVersion("x-mv:0000000001/not-a-uuid") == null &&
                ObjectMedia.parseMediaVersion("x-mv:/$updateId") == null)
        // ---- Trunk vector 3: isNewerVersion is strictly greater ----
        check("om: isNewerVersion — any version beats none, greater beats lesser, equal is a re-delivery, lesser and null never apply",
            ObjectMedia.isNewerVersion(MediaVersion(1, updateId), null) &&
                ObjectMedia.isNewerVersion(MediaVersion(2, updateId), MediaVersion(1, updateId)) &&
                !ObjectMedia.isNewerVersion(MediaVersion(1, updateId), MediaVersion(1, updateId)) &&
                !ObjectMedia.isNewerVersion(MediaVersion(1, updateId), MediaVersion(2, updateId)) &&
                !ObjectMedia.isNewerVersion(null, null) &&
                !ObjectMedia.isNewerVersion(null, MediaVersion(1, updateId)))
        // ---- Trunk vector 4: parseEntry reads all fields, with defaults ----
        val fullEntry = ObjectMedia.parseEntry(
            mapOf(
                "home_url" to "https://example.com/home",
                "current_url" to "https://example.com/now",
                "auto_loop" to true, "auto_play" to true, "auto_scale" to false, "auto_zoom" to true,
                "controls" to 1, "width_pixels" to 1024, "height_pixels" to 512,
                "alt_image_enable" to true, "first_click_interact" to true,
                "whitelist_enable" to true, "whitelist" to listOf("https://example.com/"),
                "perms_interact" to 2, "perms_control" to 1,
            ),
        )
        check("om: parseEntry reads all fifteen LLMediaEntry fields",
            fullEntry == MediaEntry(
                homeUrl = "https://example.com/home", currentUrl = "https://example.com/now",
                autoLoop = true, autoPlay = true, autoScale = false, autoZoom = true,
                controls = 1, widthPx = 1024, heightPx = 512,
                altImageEnable = true, firstClickInteract = true,
                whitelistEnable = true, whitelist = listOf("https://example.com/"),
                permsInteract = 2, permsControl = 1,
            ))
        check("om: parseEntry defaults an empty map and ignores the non-existent media_type key (no MediaType field on LLMediaEntry)",
            ObjectMedia.parseEntry(emptyMap()) == MediaEntry() &&
                ObjectMedia.parseEntry(mapOf("media_type" to "text/html")) == MediaEntry())
        check("om: parseEntry coerces numbers and strings for bools/ints (cap values are not always typed)",
            ObjectMedia.parseEntry(mapOf("auto_loop" to 1, "auto_play" to "true", "width_pixels" to "256"))
                .let { it.autoLoop && it.autoPlay && it.widthPx == 256 } &&
                ObjectMedia.parseEntry(mapOf("auto_loop" to "0", "controls" to "x"))
                    .let { !it.autoLoop && it.controls == 0 })
        // ---- Trunk vector 5: parseResponse keeps face order with nulls ----
        val (respEntries, respVersion) = ObjectMedia.parseResponse(
            mapOf(
                "object_media_data" to listOf(
                    mapOf("home_url" to "https://example.com/a", "auto_loop" to true),
                    null,
                    mapOf("home_url" to "https://example.com/c", "width_pixels" to 256),
                    "not-a-map",
                ),
                "media_version" to version2,
            ),
        )
        check("om: parseResponse keeps face order — entry, null, entry, non-map-as-null — and reads the version",
            respEntries.size == 4 &&
                respEntries[0]?.homeUrl == "https://example.com/a" &&
                respEntries[0]?.autoLoop == true &&
                respEntries[1] == null &&
                respEntries[2]?.homeUrl == "https://example.com/c" &&
                respEntries[2]?.widthPx == 256 &&
                respEntries[3] == null &&
                respVersion == MediaVersion(2, updateId))
        // ---- Trunk vector 6: parseResponse with no data is empty ----
        check("om: parseResponse with no object_media_data is empty but still reads the version; an empty map reads neither",
            ObjectMedia.parseResponse(mapOf("media_version" to version1)).let { it.first.isEmpty() && it.second == MediaVersion(1, updateId) } &&
                ObjectMedia.parseResponse(emptyMap()).let { it.first.isEmpty() && it.second == null })
        // ---- Trunk vector 7: media texture ids are stable across re-fetch ----
        val faceEntries = listOf(MediaEntry(homeUrl = "https://example.com/a"), null, MediaEntry(homeUrl = "https://example.com/c"))
        val firstIds = ObjectMedia.mediaTextureIdsFor(faceEntries, emptyList())
        check("om: mediaTextureIdsFor mints viewer-local ids for media faces, the null id for the rest, distinct per face",
            firstIds.size == 3 && firstIds[0] != ObjectMedia.NULL_ID &&
                firstIds[1] == ObjectMedia.NULL_ID && firstIds[2] != ObjectMedia.NULL_ID &&
                firstIds[0] != firstIds[2])
        check("om: mediaTextureIdsFor keeps ids stable on re-fetch, drops a face that lost media, mints for a face that gained it",
            ObjectMedia.mediaTextureIdsFor(faceEntries, firstIds) == firstIds &&
                ObjectMedia.mediaTextureIdsFor(
                    listOf(null, MediaEntry(homeUrl = "https://example.com/b"), MediaEntry(homeUrl = "https://example.com/c")),
                    firstIds,
                ).let { it[0] == ObjectMedia.NULL_ID && it[1] != ObjectMedia.NULL_ID && it[2] == firstIds[2] })
        // ---- Trunk vector 8: requestPayload round-trips through LLSD XML ----
        val payloadXml = Llsd.toXml(ObjectMedia.requestPayload(Uuid(1L, 2L), version1))
        val payloadBack = Llsd.parseXml(payloadXml).asLlsdMap()
        check("om: requestPayload {object_id, media_version} round-trips through the base LLSD XML (uuid survives as a Uuid)",
            payloadBack?.get("object_id") == Uuid(1L, 2L) && payloadBack?.get("media_version") == version1)
        // ---- Trunk vector 9 (bridge form): the tracker carries the version a Full update supplies ----
        val tracker = ObjectMediaTracker()
        tracker.noteObject(objId, version1)
        check("om: noteObject records the version string the Full update carried; no version is null, not an empty string",
            tracker.tracked(objId)?.mediaVersion == version1 &&
                tracker.tracked(objId)?.mediaTextureIds?.isEmpty() == true &&
                run {
                    val t2 = ObjectMediaTracker()
                    t2.noteObject(objId, null)
                    t2.tracked(objId)?.mediaVersion == null
                })
        // ---- Trunk vector 10 (bridge form): applyResponse populates the face list ----
        tracker.applyResponse(objId, listOf(MediaEntry(homeUrl = "https://example.com/a"), null), version1)
        val applied = tracker.tracked(objId)!!
        check("om: applyResponse on a known object builds the per-face media texture ids and sets the version",
            applied.mediaTextureIds.size == 2 &&
                applied.mediaTextureIds[0] != ObjectMedia.NULL_ID &&
                applied.mediaTextureIds[1] == ObjectMedia.NULL_ID &&
                applied.mediaVersion == version1)
        check("om: a re-apply of the same entries keeps the ids stable (no texture churn)",
            run {
                tracker.applyResponse(objId, listOf(MediaEntry(homeUrl = "https://example.com/a"), null), version1)
                tracker.tracked(objId)?.mediaTextureIds == applied.mediaTextureIds
            })
        check("om: per-face accessors — hasMedia, mediaUrl, homeUrl — read the applied entries (null where the face has none)",
            tracker.hasMedia(objId, 0) && !tracker.hasMedia(objId, 1) &&
                tracker.mediaUrl(objId, 0) == null && // current_url was never set
                tracker.homeUrl(objId, 0) == "https://example.com/a" &&
                tracker.homeUrl(objId, 1) == null && tracker.mediaUrl(objId, 9) == null)
        // ---- Trunk vector 11: pending media applies when the object arrives ----
        val pendingTracker = ObjectMediaTracker()
        pendingTracker.applyResponse(objId, listOf(MediaEntry(homeUrl = "https://example.com/a")), version1)
        check("om: a cap response for an unknown object is cached pending, not applied",
            pendingTracker.tracked(objId) == null && pendingTracker.hasPending(objId))
        pendingTracker.noteObject(objId, version1)
        check("om: the pending entry lands when the Full update arrives carrying the SAME version",
            pendingTracker.tracked(objId)?.mediaTextureIds?.size == 1 &&
                pendingTracker.tracked(objId)?.mediaTextureIds?.get(0) != ObjectMedia.NULL_ID &&
                !pendingTracker.hasPending(objId))
        // ---- Mirror cycle 68 coherence: perms defaults hold on the pending path too ----
        check("om: a pending entry parsed with no perms keys still defaults permsInteract/permsControl to PERM_ALL when it lands",
            run {
                val p = ObjectMediaTracker()
                val parsed = ObjectMedia.parseEntry(mapOf("home_url" to "https://example.com/a", "current_url" to "https://example.com/now"))
                p.applyResponse(objId, listOf(parsed), version1)
                p.noteObject(objId, version1)
                val landed = p.entries(objId).getOrNull(0)
                landed?.permsInteract == MediaPlayback.PERM_ALL && landed.permsControl == MediaPlayback.PERM_ALL
            })
        // ---- Trunk vector 12: pending media is dropped on version mismatch ----
        val staleTracker = ObjectMediaTracker()
        staleTracker.applyResponse(objId, listOf(MediaEntry(homeUrl = "https://example.com/a")), version1)
        staleTracker.noteObject(objId, version2)
        check("om: the pending entry is dropped when the object arrives with a NEWER version (a newer fetch will come)",
            staleTracker.tracked(objId)?.mediaTextureIds?.isEmpty() == true &&
                staleTracker.tracked(objId)?.mediaVersion == version2 && !staleTracker.hasPending(objId))
        // ---- Trunk vector 13: pending media is dropped when the object has no version ----
        val noVersionTracker = ObjectMediaTracker()
        noVersionTracker.applyResponse(objId, listOf(MediaEntry(homeUrl = "https://example.com/a")), version1)
        noVersionTracker.noteObject(objId, null)
        check("om: the pending entry is dropped when the object arrives with NO media version",
            noVersionTracker.tracked(objId)?.mediaTextureIds?.isEmpty() == true && !noVersionTracker.hasPending(objId))
        // ---- Bridge planner: the trunk's checkObjectMedia, as a pure function ----
        val planTracker = ObjectMediaTracker()
        check("om: planFetches plans nothing without a cap URL",
            planTracker.planFetches(null, 0L).isEmpty())
        planTracker.noteObject(objId, version1)
        check("om: planFetches offers the object once its version is newer than nothing fetched",
            planTracker.planFetches("https://sim.test/ObjectMedia", 0L) == listOf(FetchRequest(objId, version1)))
        check("om: planFetches skips an in-flight object and one inside its failure cooldown, then offers it again after the 30 s cooldown",
            run {
                val cool = ObjectMediaTracker()
                cool.noteObject(objId, version1)
                cool.markFetchFailed(objId, 1_000L)
                cool.planFetches("https://sim.test/ObjectMedia", 2_000L).isEmpty() &&
                    cool.planFetches("https://sim.test/ObjectMedia", 1_000L + ObjectMediaTracker.FETCH_COOLDOWN_MS).size == 1 &&
                    cool.planFetches("https://sim.test/ObjectMedia", 2_000L, setOf(objId)).isEmpty()
            })
        check("om: planFetches caps at 8 per sync (the trunk's MAX_MEDIA_FETCHES_PER_SYNC) and the next sync picks up the rest",
            run {
                val many = ObjectMediaTracker()
                for (n in 0 until 10) many.noteObject(Uuid(9L, n.toLong()), version1)
                val first = many.planFetches("https://sim.test/ObjectMedia", 0L)
                first.size == 8 && many.planFetches("https://sim.test/ObjectMedia", 0L, first.map { it.fullId }.toSet()).size == 2
            })
        check("om: planFetches never offers an object whose version is not newer than the last fetched, and region change clears everything",
            run {
                val done = ObjectMediaTracker()
                done.noteObject(objId, version1)
                // A fetch recorded as applied at v1: nothing newer to offer.
                kotlinx.coroutines.runBlocking {
                    val stubOk = object : Http {
                        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                            throw UnsupportedOperationException("selftest stub — no network")
                        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                            HttpResponse(200, Llsd.toXml(mapOf("object_media_data" to listOf(mapOf("home_url" to "https://example.com/a")), "media_version" to version1)).toByteArray())
                    }
                    done.fetchObjectMedia(stubOk, "https://sim.test/ObjectMedia", objId, version1)
                }
                val nonePlanned = done.planFetches("https://sim.test/ObjectMedia", 0L).isEmpty()
                done.clearOnRegionChange()
                nonePlanned && done.trackedCount() == 0 && done.planFetches("https://sim.test/ObjectMedia", 0L).isEmpty()
            })
        // ---- Bridge fetch: the trunk's fetchObjectMedia against a stub Http ----
        check("om: fetchObjectMedia POSTs {object_id, media_version} to the cap and applies the per-face entries (stub Http, no network)",
            run {
                val t = ObjectMediaTracker()
                t.noteObject(objId, version1)
                var postedUrl = ""
                var postedBody = ""
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse {
                        postedUrl = url
                        postedBody = body.decodeToString()
                        return HttpResponse(200, Llsd.toXml(mapOf("object_media_data" to listOf(mapOf("home_url" to "https://example.com/a", "current_url" to "https://example.com/now"), null), "media_version" to version2)).toByteArray())
                    }
                }
                val ok = kotlinx.coroutines.runBlocking { t.fetchObjectMedia(stub, "https://sim.test/ObjectMedia", objId, version1) }
                val payload = Llsd.parseXml(postedBody).asLlsdMap()
                ok && postedUrl == "https://sim.test/ObjectMedia" &&
                    payload?.get("object_id") == objId && payload?.get("media_version") == version1 &&
                    t.tracked(objId)?.mediaTextureIds?.size == 2 &&
                    t.tracked(objId)?.mediaTextureIds?.get(0) != ObjectMedia.NULL_ID &&
                    t.mediaUrl(objId, 0) == "https://example.com/now" &&
                    t.planFetches("https://sim.test/ObjectMedia", 0L).isEmpty() // v2 already fetched
            })
        check("om: fetchObjectMedia on an HTTP 500 cools the object down for 30 s and applies nothing (soft failures do not cool down — see the next check)",
            run {
                val t = ObjectMediaTracker()
                t.noteObject(objId, version1)
                val stub500 = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        HttpResponse(500, ByteArray(0))
                }
                val ok = kotlinx.coroutines.runBlocking { t.fetchObjectMedia(stub500, "https://sim.test/ObjectMedia", objId, version1, nowMs = { 5_000L }) }
                !ok && t.tracked(objId)?.mediaTextureIds?.isEmpty() == true &&
                    t.planFetches("https://sim.test/ObjectMedia", 6_000L).isEmpty() &&
                    t.planFetches("https://sim.test/ObjectMedia", 5_000L + ObjectMediaTracker.FETCH_COOLDOWN_MS).size == 1
            })
        check("om: fetchObjectMedia with a stale response version applies nothing and sets no cooldown (the trunk's soft-failure rule)",
            run {
                val t = ObjectMediaTracker()
                val version3 = "x-mv:0000000003/$updateId"
                t.noteObject(objId, version2)
                val stubOkV2 = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        HttpResponse(200, Llsd.toXml(mapOf("object_media_data" to listOf(mapOf("home_url" to "https://example.com/a")), "media_version" to version2)).toByteArray())
                }
                val firstOk = kotlinx.coroutines.runBlocking { t.fetchObjectMedia(stubOkV2, "https://sim.test/ObjectMedia", objId, version2) }
                val idsAfterFirst = t.tracked(objId)?.mediaTextureIds
                val stubStale = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        HttpResponse(200, Llsd.toXml(mapOf("object_media_data" to listOf(mapOf("home_url" to "https://example.com/other")), "media_version" to version1)).toByteArray())
                }
                val staleOk = kotlinx.coroutines.runBlocking { t.fetchObjectMedia(stubStale, "https://sim.test/ObjectMedia", objId, version2) }
                // The v1 re-delivery changed nothing — and a genuinely newer
                // version is still offered immediately, proving no cooldown.
                t.noteObject(objId, version3)
                firstOk && !staleOk && t.tracked(objId)?.mediaTextureIds == idsAfterFirst &&
                    t.homeUrl(objId, 0) == "https://example.com/a" &&
                    t.planFetches("https://sim.test/ObjectMedia", 0L).size == 1
            })
    }

    private fun runMediaPlaybackChecks() {
        val objectId = Uuid.fromString("11111111-2222-3333-4444-555555555555")
        val textureId = Uuid.fromString("22222222-3333-4444-5555-666666666666")
        val entry = MediaEntry(
            homeUrl = "https://example.com/",
            currentUrl = "https://example.com/page",
            autoPlay = true,
            autoLoop = true,
            widthPx = 512,
            heightPx = 256,
        )
        val noAutoEntry = entry.copy(autoPlay = false)
        fun impl() = MediaPlayback.newImpl(objectId, 0, textureId, entry)
        fun frame(w: Int = 512, h: Int = 256, x: Int = 0, y: Int = 0, dw: Int = w, dh: Int = h, fill: Byte = 0x2A): MediaPlayback.MediaFrame =
            MediaPlayback.MediaFrame(w, h, x, y, dw, dh, ByteArray(dw * dh * 4) { fill })

        // ---- Trunk MediaPlaybackTest 1: autoPlayable needs all three ----
        check("mp: isAutoPlayable needs the entry's auto_play AND both parcel settings",
            MediaPlayback.isAutoPlayable(entry, true, true) &&
                !MediaPlayback.isAutoPlayable(noAutoEntry, true, true) &&
                !MediaPlayback.isAutoPlayable(entry, false, true) &&
                !MediaPlayback.isAutoPlayable(entry, true, false))
        // ---- Trunk test 2: a new impl navigates only when auto-playable ----
        check("mp: shouldNavigateOnEntry — a new impl navigates when auto-playable, never when updateFromSelf",
            MediaPlayback.shouldNavigateOnEntry(entry, "", wasLoaded = false, updateFromSelf = false, true, true) &&
                !MediaPlayback.shouldNavigateOnEntry(noAutoEntry, "", wasLoaded = false, updateFromSelf = false, true, true) &&
                !MediaPlayback.shouldNavigateOnEntry(entry, "", wasLoaded = false, updateFromSelf = true, true, true))
        // ---- Trunk test 3: a loaded impl navigates on URL change only ----
        check("mp: shouldNavigateOnEntry — a loaded impl navigates on URL change only, never on self-update or an empty URL",
            MediaPlayback.shouldNavigateOnEntry(entry, "https://example.com/other", wasLoaded = true, updateFromSelf = false, true, true) &&
                !MediaPlayback.shouldNavigateOnEntry(entry, "https://example.com/page", wasLoaded = true, updateFromSelf = false, true, true) &&
                !MediaPlayback.shouldNavigateOnEntry(entry, "https://example.com/other", wasLoaded = true, updateFromSelf = true, true, true) &&
                !MediaPlayback.shouldNavigateOnEntry(entry.copy(currentUrl = "", homeUrl = ""), "", wasLoaded = true, updateFromSelf = false, true, true))
        // ---- Trunk test 4: effectiveUrl falls back to home ----
        check("mp: effectiveUrl is the current URL, else the home URL",
            MediaPlayback.effectiveUrl(entry) == "https://example.com/page" &&
                MediaPlayback.effectiveUrl(entry.copy(currentUrl = "")) == "https://example.com/")
        // ---- Trunk test 5: texture size uses entry, then natural, then default ----
        check("mp: resolveTextureSize — entry size wins, then the decoder's natural size, then 1024",
            MediaPlayback.resolveTextureSize(512, 256, 0, 0, lowPriority = false) == (512 to 256) &&
                MediaPlayback.resolveTextureSize(0, 0, 512, 256, lowPriority = false) == (512 to 256) &&
                MediaPlayback.resolveTextureSize(0, 0, 0, 0, lowPriority = false) == (1024 to 1024))
        // ---- Trunk test 6: texture size is always power-of-two and clamped ----
        check("mp: resolveTextureSize is always power-of-two and clamped to 2048",
            MediaPlayback.resolveTextureSize(300, 300, 0, 0, lowPriority = false) == (512 to 512) &&
                MediaPlayback.resolveTextureSize(3000, 3000, 0, 0, lowPriority = false) == (2048 to 2048) &&
                MediaPlayback.resolveTextureSize(2048, 1000, 0, 0, lowPriority = false) == (2048 to 1024))
        // ---- Trunk test 7: low priority halves until 256 ----
        check("mp: resolveTextureSize halves LOW/SLIDESHOW priority until the larger side fits 256",
            MediaPlayback.resolveTextureSize(1024, 512, 0, 0, lowPriority = true) == (256 to 128) &&
                MediaPlayback.resolveTextureSize(256, 256, 0, 0, lowPriority = true) == (256 to 256))
        // ---- Trunk test 8: entry size over 2048 is invalid (rejection, not a clamp) ----
        check("mp: isValidEntrySize rejects anything over 2048 and accepts 0 (unset) and 2048",
            !MediaPlayback.isValidEntrySize(2049, 256) &&
                !MediaPlayback.isValidEntrySize(256, 2049) &&
                MediaPlayback.isValidEntrySize(2048, 2048) &&
                MediaPlayback.isValidEntrySize(0, 0))
        // ---- Trunk test 9: plugin from content type ----
        check("mp: resolvePlugin — text/html is WEB, video/audio is VIDEO, image is UNKNOWN",
            MediaPlayback.resolvePlugin("https://example.com/", "text/html") == MediaPlayback.MediaPlugin.WEB &&
                MediaPlayback.resolvePlugin("https://example.com/", "text/html; charset=utf-8") == MediaPlayback.MediaPlugin.WEB &&
                MediaPlayback.resolvePlugin("https://example.com/v.mp4", "video/mp4") == MediaPlayback.MediaPlugin.VIDEO &&
                MediaPlayback.resolvePlugin("https://example.com/a.mp3", "audio/mpeg") == MediaPlayback.MediaPlugin.VIDEO &&
                MediaPlayback.resolvePlugin("https://example.com/i.png", "image/png") == MediaPlayback.MediaPlugin.UNKNOWN)
        // ---- Trunk test 10: plugin from scheme without a type ----
        check("mp: resolvePlugin without a type — http(s) is UNKNOWN (HEAD-probe first), data/file/about are WEB, libvlc is VIDEO",
            MediaPlayback.resolvePlugin("https://example.com/", null) == MediaPlayback.MediaPlugin.UNKNOWN &&
                MediaPlayback.resolvePlugin("data:text/html,hi", null) == MediaPlayback.MediaPlugin.WEB &&
                MediaPlayback.resolvePlugin("file:///x.html", null) == MediaPlayback.MediaPlugin.WEB &&
                MediaPlayback.resolvePlugin("libvlc://x", null) == MediaPlayback.MediaPlugin.VIDEO &&
                MediaPlayback.resolvePlugin("rtsp://example.com/x", null) == MediaPlayback.MediaPlugin.UNKNOWN)
        // ---- Trunk test 11: the navigate payload has no verb ----
        check("mp: navigatePayload is exactly {object_id, current_url, texture_index} — NO verb field",
            run {
                val payload = MediaPlayback.navigatePayload(objectId, 2, "https://example.com/page")
                payload["object_id"] == objectId && payload["current_url"] == "https://example.com/page" &&
                    payload["texture_index"] == 2 && !payload.containsKey("verb")
            })
        check("mp: navigatePayload round-trips through the base LLSD XML (uuid survives as a Uuid, int survives as an int)",
            run {
                val xml = Llsd.toXml(MediaPlayback.navigatePayload(objectId, 2, "https://example.com/page"))
                val back = Llsd.parseXml(xml).asLlsdMap()
                back?.get("object_id") == objectId && back?.get("current_url") == "https://example.com/page" &&
                    back?.get("texture_index") == 2
            })
        // ---- Trunk test 12: permitsInteract follows the bits ----
        check("mp: permitsInteract — ALL allows anyone, OWNER/GROUP need the relation, 0 allows nobody",
            MediaPlayback.permitsInteract(MediaPlayback.PERM_ALL, isOwner = false, isGroupMember = false) &&
                MediaPlayback.permitsInteract(MediaPlayback.PERM_OWNER, isOwner = true, isGroupMember = false) &&
                !MediaPlayback.permitsInteract(MediaPlayback.PERM_OWNER, isOwner = false, isGroupMember = true) &&
                MediaPlayback.permitsInteract(MediaPlayback.PERM_GROUP, isOwner = false, isGroupMember = true) &&
                !MediaPlayback.permitsInteract(0, isOwner = true, isGroupMember = true))
        // ---- Trunk test 13: navigation needs whitelist AND perms ----
        check("mp: isNavigationAllowed needs the whitelist AND the perms; an absent whitelist entry blocks, PERM_ALL passes",
            run {
                val whitelisted = entry.copy(whitelistEnable = true, whitelist = listOf("https://example.com/"))
                MediaPlayback.isNavigationAllowed(whitelisted, "https://example.com/page", isOwner = false, isGroupMember = false) &&
                    !MediaPlayback.isNavigationAllowed(whitelisted, "https://evil.example/", isOwner = false, isGroupMember = false) &&
                    MediaPlayback.isNavigationAllowed(entry, "https://example.com/page", isOwner = false, isGroupMember = false) &&
                    !MediaPlayback.isNavigationAllowed(entry.copy(permsInteract = 0), "https://example.com/page", isOwner = true, isGroupMember = true) &&
                    MediaPlayback.isNavigationAllowed(entry.copy(permsInteract = MediaPlayback.PERM_OWNER), "https://example.com/page", isOwner = true, isGroupMember = false) &&
                    !MediaPlayback.isNavigationAllowed(entry.copy(permsInteract = MediaPlayback.PERM_OWNER), "https://example.com/page", isOwner = false, isGroupMember = false)
            })
        // ---- Trunk test 14: first click needs focus, or the flag plus the setting ----
        check("mp: firstClickShouldInteract — a focused face always interacts; an unfocused one needs first-click AND the setting",
            MediaPlayback.firstClickShouldInteract(focused = true, firstClickInteract = false, settingAllows = false) &&
                MediaPlayback.firstClickShouldInteract(focused = false, firstClickInteract = true, settingAllows = true) &&
                !MediaPlayback.firstClickShouldInteract(focused = false, firstClickInteract = true, settingAllows = false) &&
                !MediaPlayback.firstClickShouldInteract(focused = false, firstClickInteract = false, settingAllows = true))
        // ---- Trunk test 15: a new impl's defaults ----
        check("mp: newImpl — IDLE, empty current URL, home URL kept, resolved PoT size, needs a new texture, no source, white background",
            run {
                val s = impl()
                s.state == MediaPlayback.MediaPlaybackState.IDLE && s.currentUrl == "" &&
                    s.homeUrl == "https://example.com/" && s.textureWidth == 512 && s.textureHeight == 256 &&
                    s.needsNewTexture && !s.hasSource && s.backgroundColorArgb == 0xFFFFFFFF.toInt()
            })
        // ---- Trunk test 16: entry arrival starts an auto-playable impl ----
        check("mp: onEntryArrived — an auto-playable new entry loads and navigates to the effective URL",
            run {
                val next = MediaPlayback.onEntryArrived(impl(), entry, wasLoaded = false, updateFromSelf = false, true, true)
                next != null && next.state == MediaPlayback.MediaPlaybackState.LOADING && next.currentUrl == "https://example.com/page"
            })
        // ---- Trunk test 17: entry arrival without a URL unloads ----
        check("mp: onEntryArrived returns null when the entry has no URL at all (the impl unloads)",
            MediaPlayback.onEntryArrived(impl(), entry.copy(currentUrl = "", homeUrl = ""), wasLoaded = true, updateFromSelf = false, true, true) == null)
        // ---- Trunk test 18: entry arrival resolves a new size ----
        check("mp: onEntryArrived re-resolves the texture size and flags a new texture on a size change",
            run {
                val next = MediaPlayback.onEntryArrived(impl(), entry.copy(widthPx = 1024, heightPx = 1024), wasLoaded = true, updateFromSelf = false, true, true)
                next != null && next.textureWidth == 1024 && next.needsNewTexture
            })
        // ---- Trunk test 19: play / pause / stop ----
        check("mp: play starts with a source; pause pauses with one; stop stops (the source is kept)",
            run {
                val playing = MediaPlayback.play(impl())
                playing.state == MediaPlayback.MediaPlaybackState.PLAYING && playing.hasSource && playing.previousState == null &&
                    MediaPlayback.pause(playing).state == MediaPlayback.MediaPlaybackState.PAUSED &&
                    MediaPlayback.stop(playing).state == MediaPlayback.MediaPlaybackState.STOPPED
            })
        // ---- Trunk test 20: pause/start without a source only remember ----
        check("mp: pause/start without a source only remember the state (IDLE stays, previousState set)",
            run {
                val paused = MediaPlayback.pause(impl())
                paused.state == MediaPlayback.MediaPlaybackState.IDLE && paused.previousState == MediaPlayback.MediaPlaybackState.PAUSED &&
                    MediaPlayback.start(impl()).let { it.state == MediaPlayback.MediaPlaybackState.IDLE && it.previousState == MediaPlayback.MediaPlaybackState.PLAYING }
            })
        // ---- Trunk test 21: seek remembers the time without a source ----
        check("mp: seek remembers the time whether or not a source exists yet",
            MediaPlayback.seek(impl(), 42.5f).previousTime == 42.5f)
        // ---- Trunk test 22: navigateTo loads and flags a plugin change ----
        check("mp: navigateTo loads the URL, records the plugin, flags a new texture on a plugin change, resets the time",
            run {
                val loading = MediaPlayback.navigateTo(impl(), "https://example.com/v.mp4", MediaPlayback.MediaPlugin.VIDEO)
                loading.state == MediaPlayback.MediaPlaybackState.LOADING && loading.currentUrl == "https://example.com/v.mp4" &&
                    loading.plugin == MediaPlayback.MediaPlugin.VIDEO && loading.needsNewTexture && loading.previousTime == 0f
            })
        // ---- Trunk test 23: navigateTo with the same plugin keeps the texture ----
        check("mp: navigateTo with an UNKNOWN plugin (no change) keeps the texture after it was created",
            run {
                val cleared = MediaPlayback.onTextureCreated(impl())
                !cleared.needsNewTexture &&
                    !MediaPlayback.navigateTo(cleared, "https://example.com/other", MediaPlayback.MediaPlugin.UNKNOWN).needsNewTexture
            })
        // ---- Trunk test 24: the first frame starts a loading impl ----
        check("mp: onFrameArrived moves a LOADING impl to PLAYING and leaves a PAUSED one paused",
            run {
                val loading = MediaPlayback.navigateTo(impl(), "https://example.com/page", MediaPlayback.MediaPlugin.WEB)
                MediaPlayback.onFrameArrived(loading).state == MediaPlayback.MediaPlaybackState.PLAYING &&
                    MediaPlayback.onFrameArrived(MediaPlayback.pause(MediaPlayback.play(impl()))).state == MediaPlayback.MediaPlaybackState.PAUSED
            })
        // ---- Trunk test 25: unload and plugin exit ----
        check("mp: unload clears the URLs and the source; onPluginExited drops the source and flags a new texture",
            run {
                val unloaded = MediaPlayback.unload(MediaPlayback.play(impl()))
                unloaded.state == MediaPlayback.MediaPlaybackState.IDLE && unloaded.currentUrl == "" && !unloaded.hasSource &&
                    MediaPlayback.onPluginExited(MediaPlayback.play(impl())).let { !it.hasSource && it.needsNewTexture && it.state == MediaPlayback.MediaPlaybackState.IDLE }
            })
        // ---- Trunk test 26: bounce-back prefers current, then home, then fails ----
        check("mp: bounceBack prefers the current URL, then the home URL, then fails (IDLE + failed) with nothing to bounce to",
            run {
                val (toCurrent, url1) = MediaPlayback.bounceBack(impl().copy(currentUrl = "https://example.com/page"))
                val (toHome, url2) = MediaPlayback.bounceBack(impl())
                val (failed, url3) = MediaPlayback.bounceBack(impl().copy(homeUrl = ""))
                url1 == "https://example.com/page" && toCurrent.state == MediaPlayback.MediaPlaybackState.LOADING &&
                    url2 == "https://example.com/" && toHome.state == MediaPlayback.MediaPlaybackState.LOADING &&
                    url3 == null && failed.failed && failed.state == MediaPlayback.MediaPlaybackState.IDLE
            })
        // ---- Trunk test 27: frame validation ----
        check("mp: MediaFrame.isValid — a full frame and a dirty rect pass; an overflowing rect, a short buffer, or a zero size fail",
            run {
                val good = MediaPlayback.MediaFrame(512, 256, 0, 0, 512, 256, ByteArray(512 * 256 * 4))
                val rect = MediaPlayback.MediaFrame(512, 256, 10, 20, 64, 32, ByteArray(64 * 32 * 4))
                good.isValid && rect.isValid &&
                    !MediaPlayback.MediaFrame(512, 256, 500, 0, 64, 32, ByteArray(64 * 32 * 4)).isValid &&
                    !MediaPlayback.MediaFrame(512, 256, 0, 0, 64, 32, ByteArray(64 * 32 * 3)).isValid &&
                    !MediaPlayback.MediaFrame(0, 256, 0, 0, 64, 32, ByteArray(64 * 32 * 4)).isValid
            })
        // ---- Bridge: the session starts impls on entry arrival ----
        check("mp: session startObjectMedia creates a LOADING impl for an auto-playable face and none for a null face",
            run {
                val tracker = ObjectMediaTracker()
                val objId = Uuid(5L, 77L)
                tracker.noteObject(objId, "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                tracker.applyResponse(objId, listOf(entry, null), "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                }
                val playback = MediaPlaybackSession(tracker, http = stub, scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
                playback.startObjectMedia(objId, tracker.entries(objId))
                val impl0 = playback.mediaImplFor(objId, 0)
                impl0 != null && impl0.state == MediaPlayback.MediaPlaybackState.LOADING &&
                    impl0.currentUrl == "https://example.com/page" && playback.mediaImplFor(objId, 1) == null
            })
        check("mp: session startObjectMedia drops the impl when the entry goes null and keeps it when the URL only changes (loaded impl re-navigates)",
            run {
                val tracker = ObjectMediaTracker()
                val objId = Uuid(5L, 78L)
                tracker.noteObject(objId, "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                tracker.applyResponse(objId, listOf(entry), "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                }
                val playback = MediaPlaybackSession(tracker, http = stub, scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
                playback.startObjectMedia(objId, tracker.entries(objId))
                playback.startObjectMedia(objId, listOf(entry.copy(currentUrl = "https://example.com/other")))
                val moved = playback.mediaImplFor(objId, 0)
                val movedOk = moved != null && moved.currentUrl == "https://example.com/other" && moved.state == MediaPlayback.MediaPlaybackState.LOADING
                playback.startObjectMedia(objId, listOf(null))
                movedOk && playback.mediaImplFor(objId, 0) == null
            })
        // ---- Bridge: frame submit / drain / texture-created ----
        check("mp: session submitMediaFrame accepts a valid frame for a LOADING impl, moves it to PLAYING, and drains it once",
            run {
                val tracker = ObjectMediaTracker()
                val objId = Uuid(5L, 79L)
                tracker.noteObject(objId, "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                tracker.applyResponse(objId, listOf(entry), "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                }
                val playback = MediaPlaybackSession(tracker, http = stub, scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
                playback.startObjectMedia(objId, tracker.entries(objId))
                val accepted = playback.submitMediaFrame(objId, 0, frame())
                val playing = playback.mediaImplFor(objId, 0)?.state == MediaPlayback.MediaPlaybackState.PLAYING
                val drained = playback.drainMediaFrames()
                val emptyAfter = playback.drainMediaFrames().isEmpty()
                accepted && playing && drained.size == 1 && drained[0].objectId == objId && drained[0].faceIndex == 0 && emptyAfter
            })
        check("mp: session submitMediaFrame drops frames with no impl, an invalid frame, or a STOPPED impl; markMediaTextureCreated clears needsNewTexture",
            run {
                val tracker = ObjectMediaTracker()
                val objId = Uuid(5L, 80L)
                tracker.noteObject(objId, "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                tracker.applyResponse(objId, listOf(entry), "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                }
                val playback = MediaPlaybackSession(tracker, http = stub, scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
                playback.startObjectMedia(objId, tracker.entries(objId))
                val noImpl = !playback.submitMediaFrame(Uuid(9L, 9L), 0, frame())
                val invalid = !playback.submitMediaFrame(objId, 0, MediaPlayback.MediaFrame(512, 256, 500, 0, 64, 32, ByteArray(64 * 32 * 4)))
                playback.stopObjectMedia(objId, 0)
                val stopped = !playback.submitMediaFrame(objId, 0, frame())
                playback.playObjectMedia(objId, 0)
                val acceptedAfterPlay = playback.submitMediaFrame(objId, 0, frame())
                playback.markMediaTextureCreated(objId, 0)
                val cleared = playback.mediaImplFor(objId, 0)?.needsNewTexture == false
                noImpl && invalid && stopped && acceptedAfterPlay && cleared && playback.drainMediaFrames().size == 1
            })
        check("mp: session frame queue is bounded at 256, drop-oldest (the trunk's MAX_MEDIA_FRAMES_QUEUED)",
            run {
                val tracker = ObjectMediaTracker()
                val objId = Uuid(5L, 81L)
                tracker.noteObject(objId, "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                tracker.applyResponse(objId, listOf(entry), "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                }
                val playback = MediaPlaybackSession(tracker, http = stub, scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
                playback.startObjectMedia(objId, tracker.entries(objId))
                val small = MediaPlayback.MediaFrame(4, 4, 0, 0, 4, 4, ByteArray(4 * 4 * 4))
                repeat(257) { playback.submitMediaFrame(objId, 0, small) }
                playback.drainMediaFrames().size == 256
            })
        // ---- Bridge: play / pause / stop / seek / navigate verbs ----
        check("mp: session play/pause/stop/seek/navigate verbs drive the impl state (play needs no source to remember)",
            run {
                val tracker = ObjectMediaTracker()
                val objId = Uuid(5L, 82L)
                tracker.noteObject(objId, "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                tracker.applyResponse(objId, listOf(entry), "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                }
                val playback = MediaPlaybackSession(tracker, http = stub, scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
                playback.startObjectMedia(objId, tracker.entries(objId))
                playback.playObjectMedia(objId, 0)
                val playing = playback.mediaImplFor(objId, 0)?.state == MediaPlayback.MediaPlaybackState.PLAYING
                playback.pauseObjectMedia(objId, 0)
                val paused = playback.mediaImplFor(objId, 0)?.state == MediaPlayback.MediaPlaybackState.PAUSED
                playback.seekObjectMedia(objId, 0, 12.5f)
                val sought = playback.mediaImplFor(objId, 0)?.previousTime == 12.5f
                playback.navigateObjectMedia(objId, 0, "https://example.com/v.mp4", "video/mp4")
                val navigated = playback.mediaImplFor(objId, 0)?.let {
                    it.currentUrl == "https://example.com/v.mp4" && it.state == MediaPlayback.MediaPlaybackState.LOADING &&
                        it.plugin == MediaPlayback.MediaPlugin.VIDEO
                } == true
                playback.stopObjectMedia(objId, 0)
                val stopped = playback.mediaImplFor(objId, 0)?.state == MediaPlayback.MediaPlaybackState.STOPPED
                playing && paused && sought && navigated && stopped
            })
        // ---- Bridge: location change — Allowed without a cap posts nothing ----
        check("mp: session onMediaLocationChanged allows an unblocked navigation and posts NOTHING while the ObjectMediaNavigate cap is absent (D-M67-3)",
            run {
                val tracker = ObjectMediaTracker()
                val objId = Uuid(5L, 83L)
                tracker.noteObject(objId, "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                tracker.applyResponse(objId, listOf(entry), "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                var posts = 0
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse {
                        posts++
                        return HttpResponse(200, ByteArray(0))
                    }
                }
                val playback = MediaPlaybackSession(tracker, http = stub, scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
                playback.startObjectMedia(objId, tracker.entries(objId))
                val result = playback.onMediaLocationChanged(objId, 0, "https://example.com/other", isOwner = false, isGroupMember = false)
                result == MediaNavigateResult.Allowed && posts == 0 &&
                    playback.mediaImplFor(objId, 0)?.currentUrl == "https://example.com/other"
            })
        check("mp: session onMediaLocationChanged bounces back to the current URL on a blocked navigation, and fails with nothing to bounce to",
            run {
                val tracker = ObjectMediaTracker()
                val objId = Uuid(5L, 84L)
                tracker.noteObject(objId, "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                tracker.applyResponse(objId, listOf(entry.copy(whitelistEnable = true, whitelist = listOf("https://example.com/"))), "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                }
                val playback = MediaPlaybackSession(tracker, http = stub, scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
                playback.startObjectMedia(objId, tracker.entries(objId))
                val bounced = playback.onMediaLocationChanged(objId, 0, "https://evil.example/x", isOwner = false, isGroupMember = false)
                val bouncedOk = bounced is MediaNavigateResult.BounceBack && (bounced as MediaNavigateResult.BounceBack).url == "https://example.com/page"
                val noImpl = playback.onMediaLocationChanged(Uuid(9L, 9L), 0, "https://example.com/x", isOwner = false, isGroupMember = false) == MediaNavigateResult.Failed
                bouncedOk && noImpl
            })
        // ---- Bridge: location change — Allowed WITH a cap posts the exact payload and applies the returned entry ----
        check("mp: session postMediaNavigate POSTs {object_id, current_url, texture_index} to the cap and applies the returned entry (stub Http, no network)",
            run {
                val tracker = ObjectMediaTracker()
                val objId = Uuid(5L, 85L)
                val version1 = "x-mv:0000000001/11111111-2222-3333-4444-555555555555"
                val version2 = "x-mv:0000000002/11111111-2222-3333-4444-555555555555"
                tracker.noteObject(objId, version1)
                tracker.applyResponse(objId, listOf(entry), version1)
                var postedUrl = ""
                var postedBody = ""
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse {
                        postedUrl = url
                        postedBody = body.decodeToString()
                        return HttpResponse(200, Llsd.toXml(mapOf("object_media_data" to listOf(mapOf("home_url" to "https://example.com/", "current_url" to "https://example.com/new", "auto_play" to true)), "media_version" to version2)).toByteArray())
                    }
                }
                kotlinx.coroutines.runBlocking {
                    val playback = MediaPlaybackSession(
                        tracker, http = stub, scope = this,
                        navigateCap = { "https://sim.test/ObjectMediaNavigate" },
                    )
                    playback.startObjectMedia(objId, tracker.entries(objId))
                    playback.onMediaLocationChanged(objId, 0, "https://example.com/new", isOwner = false, isGroupMember = false)
                }
                val payload = Llsd.parseXml(postedBody).asLlsdMap()
                postedUrl == "https://sim.test/ObjectMediaNavigate" &&
                    payload?.get("object_id") == objId && payload?.get("current_url") == "https://example.com/new" &&
                    payload?.get("texture_index") == 0 && !payload.containsKey("verb") &&
                    tracker.mediaUrl(objId, 0) == "https://example.com/new"
            })
        // ---- Bridge: fetchObjectMedia wrapper starts the impls ----
        check("mp: session fetchObjectMedia applies the cap response AND starts the impls (stub Http, no network)",
            run {
                val tracker = ObjectMediaTracker()
                val objId = Uuid(5L, 86L)
                val version1 = "x-mv:0000000001/11111111-2222-3333-4444-555555555555"
                tracker.noteObject(objId, version1)
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        HttpResponse(200, Llsd.toXml(mapOf("object_media_data" to listOf(mapOf("home_url" to "https://example.com/", "current_url" to "https://example.com/page", "auto_play" to true)), "media_version" to version1)).toByteArray())
                }
                kotlinx.coroutines.runBlocking {
                    val playback = MediaPlaybackSession(tracker, http = stub, scope = this)
                    val ok = playback.fetchObjectMedia("https://sim.test/ObjectMedia", objId, version1)
                    ok && playback.mediaImplFor(objId, 0)?.state == MediaPlayback.MediaPlaybackState.LOADING
                }
            })
        // ---- Bridge: prune and clear ----
        check("mp: session pruneMediaImpls drops impls for objects that left the region; clear() empties impls and the frame queue",
            run {
                val tracker = ObjectMediaTracker()
                val objId = Uuid(5L, 87L)
                tracker.noteObject(objId, "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                tracker.applyResponse(objId, listOf(entry), "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                }
                val playback = MediaPlaybackSession(tracker, http = stub, scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
                playback.startObjectMedia(objId, tracker.entries(objId))
                playback.submitMediaFrame(objId, 0, frame())
                tracker.clearOnRegionChange()
                playback.pruneMediaImpls()
                val pruned = playback.mediaImplFor(objId, 0) == null
                val queuedBeforeClear = playback.drainMediaFrames().size == 1
                playback.submitMediaFrame(objId, 0, frame()) // no impl — dropped, queue stays empty
                playback.startObjectMedia(objId, tracker.entries(objId)) // nothing tracked — no impl
                playback.clear()
                pruned && queuedBeforeClear && playback.mediaImplsSnapshot().isEmpty() && playback.drainMediaFrames().isEmpty()
            })
        // ---- Bridge: the media-texture registry ----
        check("mp: registry first frame creates the texture filled with the background colour, then writes only the dirty rect",
            run {
                val registry = MediaTextureRegistry()
                val id = Uuid(7L, 1L)
                val bg = 0xFF112233.toInt()
                val created = registry.applyFrame(id, MediaPlayback.MediaFrame(8, 8, 2, 2, 4, 4, ByteArray(4 * 4 * 4) { 0xAA.toByte() }), bg, clearFirst = false, nowMs = 0L)
                val createdOk = created is MediaTextureUpdate.Created && created.width == 8 && created.height == 8 &&
                    created.pixels.size == 8 * 8 * 4 &&
                    created.pixels[0] == 0x11.toByte() && created.pixels[1] == 0x22.toByte() && created.pixels[2] == 0x33.toByte() && created.pixels[3] == 0xFF.toByte() &&
                    created.pixels[(2 * 8 + 2) * 4] == 0xAA.toByte()
                val dirty = registry.applyFrame(id, MediaPlayback.MediaFrame(8, 8, 0, 0, 2, 2, ByteArray(2 * 2 * 4) { 0xBB.toByte() }), bg, clearFirst = false, nowMs = 1_000L)
                val dirtyOk = dirty is MediaTextureUpdate.DirtyRect && dirty.x == 0 && dirty.y == 0 && dirty.width == 2 && dirty.height == 2 &&
                    dirty.pixels.all { it == 0xBB.toByte() }
                createdOk && dirtyOk && registry.count == 1 && registry.bytesUsed == 256L
            })
        check("mp: registry recreates on a size change or clearFirst, rejects an invalid frame, and accounts bytes",
            run {
                val registry = MediaTextureRegistry()
                val id = Uuid(7L, 2L)
                val bg = 0xFFFFFFFF.toInt()
                registry.applyFrame(id, MediaPlayback.MediaFrame(8, 8, 0, 0, 8, 8, ByteArray(8 * 8 * 4)), bg, clearFirst = false, nowMs = 0L)
                val resized = registry.applyFrame(id, MediaPlayback.MediaFrame(16, 16, 0, 0, 16, 16, ByteArray(16 * 16 * 4)), bg, clearFirst = false, nowMs = 1_000L)
                val resizedOk = resized is MediaTextureUpdate.Created && resized.width == 16 && registry.bytesUsed == 1024L
                val cleared = registry.applyFrame(id, MediaPlayback.MediaFrame(16, 16, 0, 0, 4, 4, ByteArray(4 * 4 * 4)), bg, clearFirst = true, nowMs = 2_000L)
                val clearedOk = cleared is MediaTextureUpdate.Created
                val invalid = registry.applyFrame(id, MediaPlayback.MediaFrame(16, 16, 15, 0, 4, 4, ByteArray(4 * 4 * 4)), bg, clearFirst = false, nowMs = 3_000L)
                resizedOk && clearedOk && invalid == MediaTextureUpdate.Invalid && registry.count == 1 && registry.bytesUsed == 1024L
            })
        check("mp: registry prunes textures idle past 30 s and keeps one used inside the window (get() marks used)",
            run {
                val registry = MediaTextureRegistry()
                val staleId = Uuid(7L, 3L)
                val freshId = Uuid(7L, 4L)
                val bg = 0xFFFFFFFF.toInt()
                registry.applyFrame(staleId, MediaPlayback.MediaFrame(4, 4, 0, 0, 4, 4, ByteArray(4 * 4 * 4)), bg, clearFirst = false, nowMs = 0L)
                registry.applyFrame(freshId, MediaPlayback.MediaFrame(4, 4, 0, 0, 4, 4, ByteArray(4 * 4 * 4)), bg, clearFirst = false, nowMs = 0L)
                registry.get(freshId, nowMs = 29_000L)
                val pruned = registry.prune(30_001L)
                pruned == listOf(staleId) && registry.count == 1 && registry.get(freshId, nowMs = 30_001L) != null &&
                    registry.get(staleId, nowMs = 30_001L) == null
            })
        // ---- Bridge: the auto-play prefs round-trip, defaulting true ----
        check("mp: AppConfig mediaAutoPlayEnable/mediaTentativeAutoPlay default true, persist false, and fail safe to true on a missing file",
            run {
                val tmp = java.io.File.createTempFile("linkpoint-media-prefs", ".properties")
                try {
                    val saved = AppConfig(mediaAutoPlayEnable = false, mediaTentativeAutoPlay = false)
                    saved.save(tmp)
                    val loaded = AppConfig.load(tmp)
                    val missing = AppConfig.load(java.io.File(tmp.path + ".missing"))
                    !loaded.mediaAutoPlayEnable && !loaded.mediaTentativeAutoPlay &&
                        missing.mediaAutoPlayEnable && missing.mediaTentativeAutoPlay &&
                        AppConfig().mediaAutoPlayEnable && AppConfig().mediaTentativeAutoPlay
                } finally {
                    tmp.delete()
                }
            })
        // ---- Bridge: PERM_ALL defaults (trunk session 267) ----
        check("mp: parseEntry defaults permsInteract/permsControl to PERM_ALL (0x07) when absent, and keeps an explicit 0",
            ObjectMedia.parseEntry(emptyMap()).let { it.permsInteract == MediaPlayback.PERM_ALL && it.permsControl == MediaPlayback.PERM_ALL } &&
                ObjectMedia.parseEntry(mapOf("perms_interact" to 0, "perms_control" to 0)).let { it.permsInteract == 0 && it.permsControl == 0 } &&
                MediaEntry().permsInteract == MediaPlayback.PERM_ALL)
        // ---- Mirror cycle 68 coherence: the three-way autoplay AND through the session ----
        check("mp: session startObjectMedia does NOT navigate a new auto-playable impl when either parcel pref is false (the AND, end to end)",
            run {
                val stub = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                    override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                        throw UnsupportedOperationException("selftest stub — no network")
                }
                fun sessionWith(parcel: Boolean, tentative: Boolean): MediaPlaybackSession {
                    val tracker = ObjectMediaTracker()
                    val id = Uuid(5L, 88L)
                    tracker.noteObject(id, "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                    tracker.applyResponse(id, listOf(entry), "x-mv:0000000001/11111111-2222-3333-4444-555555555555")
                    val s = MediaPlaybackSession(
                        tracker, parcelMediaAutoPlayEnabled = { parcel }, tentativeAutoPlay = { tentative },
                        http = stub, scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
                    )
                    s.startObjectMedia(id, tracker.entries(id))
                    return s
                }
                val parcelOff = sessionWith(parcel = false, tentative = true)
                val tentativeOff = sessionWith(parcel = true, tentative = false)
                val bothOn = sessionWith(parcel = true, tentative = true)
                parcelOff.mediaImplFor(Uuid(5L, 88L), 0)?.let { it.state == MediaPlayback.MediaPlaybackState.IDLE && it.currentUrl == "" } == true &&
                    tentativeOff.mediaImplFor(Uuid(5L, 88L), 0)?.let { it.state == MediaPlayback.MediaPlaybackState.IDLE && it.currentUrl == "" } == true &&
                    bothOn.mediaImplFor(Uuid(5L, 88L), 0)?.let { it.state == MediaPlayback.MediaPlaybackState.LOADING && it.currentUrl == "https://example.com/page" } == true
            })
        // ---- Mirror cycle 68 coherence: 2048 is a rejection bound on the entry, not a clamp ----
        check("mp: onEntryArrived keeps an oversize entry's widthPx unclamped (the entry is never clamped) while the GL texture size clamps to 2048",
            run {
                val next = MediaPlayback.onEntryArrived(impl(), entry.copy(widthPx = 3000, heightPx = 3000), wasLoaded = false, updateFromSelf = false, true, true)
                next != null && next.widthPx == 3000 && next.heightPx == 3000 && next.textureWidth == 2048 && next.textureHeight == 2048 &&
                    !MediaPlayback.isValidEntrySize(3000, 3000)
            })
    }

    private fun runMinimapChecks() {
        // T1 — north-up mapping (200 px canvas, span 256 m, self 128,128).
        val t1a = minimapPoint(128.0, 128.0, 192.0, 64.0, 256f, 200)
        check("minimap: T1 north-up maps (192,64) to (150,150)",
            abs(t1a.px - 150.0) < 0.001 && abs(t1a.py - 150.0) < 0.001 && !t1a.clamped)
        val t1b = minimapPoint(128.0, 128.0, 128.0, 192.0, 256f, 200)
        check("minimap: T1 south marker (128,192) lands at (100,50) — the y-flip",
            abs(t1b.px - 100.0) < 0.001 && abs(t1b.py - 50.0) < 0.001 && !t1b.clamped)
        val t1c = minimapPoint(128.0, 128.0, 128.0, 128.0, 256f, 200)
        check("minimap: T1 self is centred (100,100)",
            abs(t1c.px - 100.0) < 0.001 && abs(t1c.py - 100.0) < 0.001)

        // T2 — rotate-with-heading (M3 transform, recorded now).
        val (r90x, r90y) = rotateOffset(0.0, 64.0, 90.0)
        check("minimap: T2 heading 90° puts the north marker screen-right",
            abs(r90x - 64.0) < 0.001 && abs(r90y) < 0.001)
        val (r180x, r180y) = rotateOffset(0.0, 64.0, 180.0)
        check("minimap: T2 heading 180° puts the north marker screen-bottom",
            abs(r180x) < 0.001 && abs(r180y + 64.0) < 0.001)
        val (r0x, r0y) = rotateOffset(0.0, 64.0, 0.0)
        check("minimap: T2 heading 0° leaves the north marker unchanged",
            abs(r0x) < 0.001 && abs(r0y - 64.0) < 0.001)

        // T3 — zoom + edge clamp (span 64 m, canvas 200 px).
        val t3far = minimapPoint(128.0, 128.0, 228.0, 128.0, 64f, 200)
        check("minimap: T3 marker 100 m east clamps to the edge circle (200,100)",
            t3far.clamped && abs(t3far.px - 200.0) < 0.001 && abs(t3far.py - 100.0) < 0.001)
        val t3near = minimapPoint(128.0, 128.0, 148.0, 128.0, 64f, 200)
        check("minimap: T3 marker 20 m east stays unclamped at (162.5,100)",
            !t3near.clamped && abs(t3near.px - 162.5) < 0.001 && abs(t3near.py - 100.0) < 0.001)
        check("minimap: T3 edge label is whole metres (100 m)",
            formatEdgeLabel(100.0) == "100 m")

        // T4 — waypoint bearing/distance.
        check("minimap: T4 (128,128)->(200,200) is 101.82 m at 45° NE",
            abs(distanceMetres(72.0, 72.0) - 101.82) < 0.01 &&
                abs(bearingDegrees(72.0, 72.0) - 45.0) < 0.001 &&
                directionWord(45.0) == "NE")
        check("minimap: T4 due west is 270°",
            abs(bearingDegrees(-10.0, 0.0) - 270.0) < 0.001 && directionWord(270.0) == "W")
        check("minimap: T4 direction words cover all eight winds",
            directionWord(0.0) == "N" && directionWord(90.0) == "E" &&
                directionWord(135.0) == "SE" && directionWord(180.0) == "S" &&
                directionWord(225.0) == "SW" && directionWord(315.0) == "NW")

        // T6 — region handle math.
        check("minimap: T6 block (1000,1000) handles to 1099511628032000",
            regionHandle(1000, 1000) == 1099511628032000L)
        check("minimap: T6 block (0,0) handles to 0 and round-trips",
            regionHandle(0, 0) == 0L && regionGridCoords(1099511628032000L) == (1000L to 1000L))

        // T7 — waypoint arrival + altitude marks.
        check("minimap: T7 3.61 m is arrival, 5 m is not",
            waypointArrived(3.61) && !waypointArrived(5.0))
        check("minimap: T7 altitude marks are ^ above +10 m, v below −10 m, plain inside",
            altitudeMark(12) == "^" && altitudeMark(-15) == "v" && altitudeMark(5) == "" &&
                altitudeMark(10) == "^" && altitudeMark(-10) == "v")

        // Zoom spans (spec §4.2) + default MEDIUM.
        check("minimap: zoom spans are CLOSE 64 / MEDIUM 128 / FAR 256 m",
            MinimapZoom.CLOSE.spanMetres == 64f && MinimapZoom.MEDIUM.spanMetres == 128f &&
                MinimapZoom.FAR.spanMetres == 256f)

        // T8 — waypoint row states.
        val wp = Waypoint("Da Boom", regionHandle(1000, 1000), 200f, 200f, 25f, WaypointSource.MAP_TAP, 0L)
        check("minimap: T8 empty waypoint line is the honest empty state",
            MINIMAP_WAYPOINT_EMPTY_LINE.startsWith("No waypoint"))
        val rowSame = formatWaypointRow(wp, 128.0, 128.0, regionHandle(1000, 1000))
        check("minimap: T8 same-region row carries coords + distance + bearing",
            rowSame == "WAYPOINT · Da Boom 200, 200, 25 · 101.82 m · 45°", rowSame)
        check("minimap: T8 teleport-to-waypoint honest line names the claim gate",
            MINIMAP_TELEPORT_UNAVAILABLE_LINE.contains("direct-handle verb"))

        // T9 — map-tap set (inverse mapping) + out-of-circle refusal.
        val tap = minimapTapToRegion(150.0, 150.0, 128.0, 128.0, 256f, 200)
        check("minimap: T9 tap at (150,150) sets region-local (192,64)",
            tap != null && abs(tap.first - 192.0) < 0.001 && abs(tap.second - 64.0) < 0.001)
        check("minimap: T9 a tap outside the edge circle sets nothing",
            minimapTapToRegion(199.0, 199.0, 128.0, 128.0, 256f, 200) == null)

        // T10 — chat-link set (SLURL parse, teleport spec §4.1).
        val slurl = parseSlurlTarget("secondlife://Da%20Boom/200/200/25")
        check("minimap: T10 SLURL parses region + coords with %20 decoded",
            slurl == SlurlTarget("Da Boom", 200f, 200f, 25f))
        val slurlPlus = parseSlurlTarget("secondlife://Da+Boom/128/128/30")
        check("minimap: T10 + decodes to a space in the region name",
            slurlPlus?.regionName == "Da Boom")
        val slurlBare = parseSlurlTarget("secondlife://Hollywood")
        check("minimap: T10 a bare region SLURL defaults to 128/128/30",
            slurlBare == SlurlTarget("Hollywood", 128f, 128f, 30f))
        val slurlMaps = parseSlurlTarget("https://maps.secondlife.com/secondlife/Da%20Boom/200/200/25")
        check("minimap: T10 the maps.secondlife.com form parses",
            slurlMaps == SlurlTarget("Da Boom", 200f, 200f, 25f))
        check("minimap: T10 an empty region, bad coords and extra segments are refused",
            parseSlurlTarget("secondlife:///128/128/30") == null &&
                parseSlurlTarget("secondlife://Region/abc/128/30") == null &&
                parseSlurlTarget("secondlife://Region/128/128/30/extra") == null &&
                parseSlurlTarget("not a slurl") == null)

        // Cross-region waypoint rows (spec §6.3).
        val crossHandle = regionHandle(1001, 1000)
        val rowCross = formatWaypointRow(wp, 128.0, 128.0, crossHandle)
        check("minimap: cross-region row shows region-to-region distance + bearing, never a dot",
            rowCross == "WAYPOINT · Da Boom · 256.00 m · 270°", rowCross)
        val nameOnly = Waypoint("Elsewhere", WAYPOINT_UNKNOWN_HANDLE, 200f, 200f, 25f, WaypointSource.CHAT_LINK, 0L)
        check("minimap: name-only waypoint row says the lookup is pending, invents no distance",
            formatWaypointRow(nameOnly, 128.0, 128.0, crossHandle).contains("region lookup pending"))

        // T12/T13 — marker kinds + party gating (U-78 §9).
        val selfId = Uuid.fromString("11111111-1111-1111-1111-111111111111")
        val friendId = Uuid.fromString("22222222-2222-2222-2222-222222222222")
        val strangerId = Uuid.fromString("33333333-3333-3333-3333-333333333333")
        check("minimap: T12/T13 kind resolution is self, then party, then friend, then other",
            markerKindFor(selfId, selfId, setOf(friendId), emptySet()) == MarkerKind.SELF &&
                markerKindFor(friendId, selfId, setOf(friendId), setOf(friendId)) == MarkerKind.PARTY &&
                markerKindFor(friendId, selfId, setOf(friendId), emptySet()) == MarkerKind.FRIEND &&
                markerKindFor(strangerId, selfId, setOf(friendId), emptySet()) == MarkerKind.OTHER)
        check("minimap: T13 party located only with rightsHas 3 (online + see-on-map)",
            partyMemberLocated(3) && !partyMemberLocated(1) && !partyMemberLocated(2) &&
                !partyMemberLocated(0) && !partyMemberLocated(7 - 3))

        // T14 — muted dots (proposed default dim; claim decides — the
        // bridge renders normally in M2 and says so).
        check("minimap: T14 muted-avatar dots carry the honest U-79-core line",
            MINIMAP_MUTED_DOT_LINE == "Muted-avatar dots arrive with the U-79 core.")

        // T15 — text-mode MARKERS rows.
        check("minimap: T15 marker row is name — distance · bearing direction · kind",
            formatMarkerRow("Some Resident", MarkerKind.FRIEND, 42.0, 45.0, 0) ==
                "Some Resident — 42.00 m away · 45° NE · FRIEND")
        check("minimap: T15 altitude marks ride the marker row",
            formatMarkerRow("High Resident", MarkerKind.OTHER, 10.0, 0.0, 12).startsWith("High Resident^"))

        // T16 — rotate disabled in M2.
        check("minimap: T16 rotate honest line names the missing heading source",
            MINIMAP_ROTATE_UNAVAILABLE_LINE.contains("no heading source yet"))

        // Waypoint store: round-trip + fail-safe parse (temp dir only).
        val storeDir = java.nio.file.Files.createTempDirectory("linkpoint-waypoint-selftest").toFile()
        try {
            WaypointStore.save(wp, "agni", "Selftest Resident", storeDir)
            val loaded = WaypointStore.load("agni", "Selftest Resident", storeDir)
            check("minimap: waypoint store round-trips through the per-account file",
                loaded == wp)
            check("minimap: waypoint file carries the v1 header",
                WaypointStore.waypointFile("agni", "Selftest Resident", storeDir).readText()
                    .startsWith(WaypointStore.FILE_HEADER))
            WaypointStore.save(null, "agni", "Selftest Resident", storeDir)
            check("minimap: clearing a waypoint deletes its file",
                !WaypointStore.waypointFile("agni", "Selftest Resident", storeDir).exists() &&
                    WaypointStore.load("agni", "Selftest Resident", storeDir) == null)
            check("minimap: corrupt waypoint text fails safe to no waypoint",
                WaypointStore.parse("not a waypoint file") == null &&
                    WaypointStore.parse("# linkpoint-waypoint v1\nregion_handle=nope\nx=1\ny=2\nz=3\nsource=MAP_TAP\n") == null &&
                    WaypointStore.parse("# linkpoint-waypoint v1\nregion_handle=1\nx=1\ny=2\nz=3\nsource=NOPE\n") == null &&
                    WaypointStore.parse(null) == null)
            check("minimap: a missing waypoint file loads as no waypoint",
                WaypointStore.load("agni", "Nobody Here", storeDir) == null)
        } finally {
            storeDir.deleteRecursively()
        }
    }

    /** The E-5 glow/bloom checks (mirror cycle 45) — the twelve viewer
     * `RenderGlow*` defaults, the pure resolvers, the extract vectors,
     * the Filament mapping pins, the applied-options gate, and the
     * per-account setting round-trip + corrupt fail-safe. Every golden
     * is computed here from the formulas in Glow.kt — no trunk test
     * result is cited (the trunk's `GlowTest` verification is unknown;
     * see Glow.kt). The WinUI 3 bloom application is spec-only
     * (K-M45-1) and is not asserted — only the resolved model is. */
    private fun runGlowChecks() {
        fun gClose(a: Float, b: Float, eps: Float = 1e-6f) = abs(a - b) <= eps
        val defaults = GlowSettings()
        check("glow: defaults are the twelve viewer RenderGlow* values",
            defaults.enabled == true &&
                defaults.iterations == 2 &&
                defaults.lumWeights == Vec3(1f, 0f, 0f) &&
                gClose(defaults.maxExtractAlpha, 0.25f) &&
                gClose(defaults.minLuminance, 9999f) &&
                defaults.resolutionPow == 9 &&
                defaults.hdr == false &&
                gClose(defaults.strength, 0.325f) &&
                gClose(defaults.warmthAmount, 0f) &&
                defaults.warmthWeights == Vec3(1f, 0.5f, 0.7f) &&
                gClose(defaults.width, 1.3f) &&
                defaults.noise == true)
        check("glow: default settings resolve to strength 0.325 / 512 / 4 levels / ADD / threshold",
            resolveGlowBloom(true) == GlowBloomOptions(
                enabled = true, strength = 0.325f, resolution = 512,
                levels = 4, threshold = true, blendAdditive = true,
            ))
        check("glow: resolveGlowBloom(false) keeps the numbers, only the gate flips",
            resolveGlowBloom(false) == GlowBloomOptions(
                enabled = false, strength = 0.325f, resolution = 512,
                levels = 4, threshold = true, blendAdditive = true,
            ))
        check("glow: buffer resolution clamps to 512 above pow 9 and to 1 at pow 0",
            glowBufferResolution(9) == 512 && glowBufferResolution(10) == 512 &&
                glowBufferResolution(30) == 512 && glowBufferResolution(0) == 1 &&
                glowBufferResolution(-1) == 1)
        check("glow: buffer resolution pow 8 is 256, pow 4 is 16",
            glowBufferResolution(8) == 256 && glowBufferResolution(4) == 16)
        check("glow: blur pass count is iterations x 2 (2 -> 4, 0 -> 0, 3 -> 6)",
            glowBlurPassCount(2) == 4 && glowBlurPassCount(0) == 0 && glowBlurPassCount(3) == 6)
        check("glow: blur delta at pow 9 is 1.3/512",
            gClose(glowBlurDelta(1.3f, 9), 1.3f / 512f))
        check("glow: blur delta halves below pow 9 — pow 8 equals pow 9",
            gClose(glowBlurDelta(1.3f, 8), 1.3f / 512f) &&
                gClose(glowBlurDelta(1.3f, 8), glowBlurDelta(1.3f, 9)))
        check("glow: blur delta at pow 10 is 1.3/1024 (the 1024 clamp feeds the delta)",
            gClose(glowBlurDelta(1.3f, 10), 1.3f / 1024f))
        check("glow: extract luminance is 0 at the inert minLuminance 9999, for white",
            gClose(glowExtractLuminance(Vec3(1f, 1f, 1f), GLOW_LUM_WEIGHTS_DEFAULT, GLOW_MIN_LUMINANCE_DEFAULT), 0f) &&
                gClose(glowExtractWarmth(Vec3(1f, 1f, 1f), GLOW_WARMTH_WEIGHTS_DEFAULT, GLOW_MIN_LUMINANCE_DEFAULT), 0f))
        check("glow: extract luminance smoothsteps to 0.5 at the midpoint (minLuminance 0.5, red 1.0)",
            gClose(glowExtractLuminance(Vec3(1f, 0f, 0f), Vec3(1f, 0f, 0f), 0.5f), 0.5f))
        check("glow: extract warmth reads the max weighted channel (green 1.0 x 0.5 is 0.5, at the edge)",
            gClose(glowExtractWarmth(Vec3(0f, 1f, 0f), Vec3(1f, 0.5f, 0.7f), 0.5f), 0f) &&
                gClose(glowExtractWarmth(Vec3(1f, 0f, 0f), Vec3(1f, 0.5f, 0.7f), 0.5f), 0.5f))
        check("glow: extract alpha keeps the image alpha when the mix is smaller",
            gClose(glowExtractAlpha(0.3f, 0.5f, 0.5f, 0.25f, 0f), 0.3f))
        check("glow: extract alpha takes the mixed term when it exceeds the image alpha",
            gClose(glowExtractAlpha(0.1f, 1f, 0f, 0.25f, 0f), 0.25f))
        check("glow: warmthAmount 1 selects warmth, 0 selects luminance",
            gClose(glowExtractAlpha(0.1f, 0f, 1f, 0.25f, 1f), 0.25f) &&
                gClose(glowExtractAlpha(0.1f, 0f, 1f, 0.25f, 0f), 0.1f))
        check("glow: levels clamp into Filament 3-12 (0 iterations -> 3, 10 iterations -> 12)",
            resolveGlowBloom(true, GlowSettings(iterations = 0)).levels == 3 &&
                resolveGlowBloom(true, GlowSettings(iterations = 10)).levels == 12)
        check("glow: strength clamps into Filament 0-1 (2.0 -> 1.0, -0.5 -> 0.0)",
            gClose(resolveGlowBloom(true, GlowSettings(strength = 2f)).strength, 1f) &&
                gClose(resolveGlowBloom(true, GlowSettings(strength = -0.5f)).strength, 0f))
        check("glow: resolution follows resolutionPow (pow 4 -> 16) through the resolver",
            resolveGlowBloom(true, GlowSettings(resolutionPow = 4)).resolution == 16)
        val sync = GlowSync()
        val onOptions = resolveGlowBloom(true)
        val first = sync.sync(onOptions)
        check("glow: GlowSync applies on the first sync and reports post-processing on + LINEAR tone mapping",
            first.applied && first.appliedOptions == onOptions &&
                first.postProcessingOn && first.toneMappingLinear)
        val second = sync.sync(onOptions)
        check("glow: GlowSync no-ops on identical options (the applied-options gate)",
            !second.applied && second.appliedOptions == onOptions && second.postProcessingOn)
        val offOptions = resolveGlowBloom(false)
        val flipped = sync.sync(offOptions)
        check("glow: GlowSync re-applies on the enable flip and reports post-processing off",
            flipped.applied && flipped.appliedOptions == offOptions &&
                !flipped.postProcessingOn && !flipped.toneMappingLinear)
        val stillOff = sync.sync(offOptions)
        check("glow: GlowSync no-ops again on the unchanged off options",
            !stillOff.applied && stillOff.appliedOptions == offOptions)
        check("glow: AppConfig defaults glow on (the viewer default)",
            AppConfig().glowOn == GLOW_DEFAULT && AppConfig().glowOn)
        val glowRoundTrip = AppConfig(glowOn = false)
        val glowBack = AppConfig.fromProperties(glowRoundTrip.toProperties())
        check("glow: AppConfig glow round-trips off through the properties store",
            !glowBack.glowOn)
        val glowCorrupt = Properties().apply { setProperty("glowOn", "maybe") }
        check("glow: corrupt glow value fails safe to on (the viewer default)",
            AppConfig.fromProperties(glowCorrupt).glowOn)
        val glowMissing = Properties()
        check("glow: a missing glow key loads as on (the viewer default)",
            AppConfig.fromProperties(glowMissing).glowOn)
        check("glow: minLuminance is carried inert at 9999 — never 'fixed' into doing something",
            GLOW_MIN_LUMINANCE_DEFAULT == 9999f &&
                gClose(glowExtractLuminance(Vec3(2f, 2f, 2f), GLOW_LUM_WEIGHTS_DEFAULT, GLOW_MIN_LUMINANCE_DEFAULT), 0f))
        check("glow: width has no Filament analogue — 1.3 recorded, the delta kept for the record only",
            gClose(GLOW_WIDTH_DEFAULT, 1.3f) &&
                gClose(glowBlurDelta(GLOW_WIDTH_DEFAULT, GLOW_RESOLUTION_POW_DEFAULT), 1.3f / 512f))
        check("glow: noise has no Filament analogue — dropped, default true recorded",
            GLOW_NOISE_DEFAULT)
        check("glow: the Filament mismatch line is verbatim (blooms any pixel over 1.0)",
            GLOW_MISMATCH_LINE == "Filament blooms any pixel over 1.0, not only glow faces — the viewer blooms only the glow alpha; on-device tuning is owed.")
    }

    /** The E-5 remainder checks (mirror cycle 51) — the PASS_GLOW
     * registration rule, the TYPE_EMISSIVE alpha byte, the canRenderAsMask
     * glow leg, the bridge's per-face emissive additive, the pass routing,
     * and the lit shader's both-passes shape. Every golden is computed
     * here from the formulas in Glow.kt — no trunk test result is cited
     * (the trunk's `GlowTest`/`LitMaterialTest` verification is unknown;
     * see Glow.kt). The MASK leg is pinned only as far as the bridge can
     * route it (see [glowFaceDrawPass]) — the viewer-to-alpha-list half
     * for masks waits on a base alpha-mode surface and is not asserted. */
    private fun runGlowFaceChecks() {
        fun gClose(a: Float, b: Float, eps: Float = 1e-6f) = abs(a - b) <= eps
        check("glow-face: PASS_GLOW registers a non-alpha face with glow on and positive glow",
            isGlowFace(isAlpha = false, glowOn = true, glow = 0.5f) &&
                isGlowFace(isAlpha = false, glowOn = true, glow = 1.0f))
        check("glow-face: each leg of the registration rule independently gates it (alpha / off / zero / negative)",
            !isGlowFace(isAlpha = true, glowOn = true, glow = 0.5f) &&
                !isGlowFace(isAlpha = false, glowOn = false, glow = 0.5f) &&
                !isGlowFace(isAlpha = false, glowOn = true, glow = 0f) &&
                !isGlowFace(isAlpha = false, glowOn = true, glow = -0.5f))
        check("glow-face: glow alpha byte encodes 0..255 (0 -> 0, 1.0 -> 255, over/under clamp)",
            glowAlphaByte(0f) == 0 && glowAlphaByte(1.0f) == 255 &&
                glowAlphaByte(1.5f) == 255 && glowAlphaByte(-0.1f) == 0)
        check("glow-face: the (S32) cast truncates toward zero — 0.5 encodes as 127, not 128; 0.999 as 254",
            glowAlphaByte(0.5f) == 127 && glowAlphaByte(0.999f) == 254)
        check("glow-face: canRenderAsMask glow leg — zero glow masks, any positive glow does not",
            canRenderAsMask(0f) && !canRenderAsMask(0.001f) && !canRenderAsMask(0.5f))
        val additive = glowEmissiveAdditive(floatArrayOf(0.5f, 0.25f, 1.0f), 0.5f)
        check("glow-face: the per-face emissive additive is colour times glow",
            gClose(additive[0], 0.25f) && gClose(additive[1], 0.125f) && gClose(additive[2], 0.5f))
        val additiveZero = glowEmissiveAdditive(floatArrayOf(0.5f, 0.25f, 1.0f), 0f)
        val additiveFull = glowEmissiveAdditive(floatArrayOf(0.5f, 0.25f, 1.0f), 1.0f)
        check("glow-face: zero glow adds nothing, full glow adds the whole colour",
            additiveZero.all { it == 0f } &&
                gClose(additiveFull[0], 0.5f) && gClose(additiveFull[1], 0.25f) && gClose(additiveFull[2], 1.0f))
        check("glow-face: the draw pass is decided by alpha alone — glow never moves a face between passes",
            glowFaceDrawPass(isTransparent = false) == GlowFaceDrawPass.OPAQUE &&
                glowFaceDrawPass(isTransparent = true) == GlowFaceDrawPass.ALPHA)
        val glowRenderer = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        check("glow-face: the lit shader carries the uGlow additive after the BRDF (both-passes shape)",
            glowRenderer.litShaderHasGlowAdditive())
    }

    /** The U-65 checks (mirror cycle 30) — a separate function because run() hit the JVM 64 KB method limit. */
    private fun runU65Checks() {
        // ---- U-65 Omnifilter + CmdLine (mirror cycle 30) ----
        // The spec §10 vectors T1–T20, run against the landed core
        // (remote 679aebeb) through the bridge's own surface, plus
        // the settings / notecard / store round-trips and the M2
        // honest lines. The core suite is the matcher oracle; these
        // checks pin the bridge's wiring to it — no shell session
        // asserts matcher behaviour the core suite has not pinned.
        val u65owner = Uuid.fromString("11111111-2222-3333-4444-555555555555")
        fun u65rule(
            sender: String = "",
            senderMatch: FieldMatchKind = FieldMatchKind.SUBSTRING,
            senderCi: Boolean = true,
            content: String = "",
            contentMatch: FieldMatchKind = FieldMatchKind.SUBSTRING,
            contentCi: Boolean = true,
            region: String = "",
            ownerId: Uuid? = null,
            types: Set<MessageSourceType> = emptySet(),
            chatReplace: String = "",
            buttonReply: String = "",
            textBoxReply: String = "",
            enabled: Boolean = true,
            order: Int = 0,
        ) = MessageRule(
            name = "t", enabled = enabled, order = order, sender = sender, senderMatch = senderMatch,
            senderCaseInsensitive = senderCi, content = content, contentMatch = contentMatch,
            contentCaseInsensitive = contentCi, region = region, ownerId = ownerId, types = types,
            chatReplace = chatReplace, buttonReply = buttonReply, textBoxReply = textBoxReply,
        )
        fun u65haystack(
            sender: String = "Bob",
            content: String = "hello",
            region: String? = null,
            ownerId: Uuid? = null,
            type: MessageSourceType = MessageSourceType.LOCAL_CHAT,
        ) = MessageHaystack(sender, content, region, ownerId, type)

        check("u65 T1: sender exact matches Bob, not Bobby, not bob",
            MessageRuleEngine.matchStrings("Bob", "Bob", FieldMatchKind.EXACT, false) &&
                !MessageRuleEngine.matchStrings("Bob", "Bobby", FieldMatchKind.EXACT, false) &&
                !MessageRuleEngine.matchStrings("Bob", "bob", FieldMatchKind.EXACT, false))
        check("u65 T2: sender substring case-insensitive matches Bobby, bobby, xxBobxx; sensitive matches Bobby only",
            MessageRuleEngine.matchStrings("Bob", "Bobby", FieldMatchKind.SUBSTRING, true) &&
                MessageRuleEngine.matchStrings("Bob", "bobby", FieldMatchKind.SUBSTRING, true) &&
                MessageRuleEngine.matchStrings("Bob", "xxBobxx", FieldMatchKind.SUBSTRING, true) &&
                MessageRuleEngine.matchStrings("Bob", "Bobby", FieldMatchKind.SUBSTRING, false) &&
                !MessageRuleEngine.matchStrings("Bob", "bobby", FieldMatchKind.SUBSTRING, false))
        check("u65 T3: sender regex is a FULL match — Bob does not match Bobby, Bo.* does",
            !MessageRuleEngine.matchStrings("Bob", "Bobby", FieldMatchKind.REGEX, false) &&
                MessageRuleEngine.matchStrings("Bob", "Bob", FieldMatchKind.REGEX, false) &&
                MessageRuleEngine.matchStrings("Bo.*", "Bobby", FieldMatchKind.REGEX, false))
        check("u65 T4: content regex is a SEARCH match — free matches 'free money here', ^free does not match 'a free lunch'",
            MessageRuleEngine.searchStrings("free", "free money here", FieldMatchKind.REGEX, false) &&
                !MessageRuleEngine.searchStrings("^free", "a free lunch", FieldMatchKind.REGEX, false))
        check("u65 T5: empty content matches anything, including an empty message",
            MessageRuleEngine.matches(u65rule(content = ""), u65haystack(content = "anything")) &&
                MessageRuleEngine.matches(u65rule(content = ""), u65haystack(content = "")))
        check("u65 T6: new rules default to case-insensitive substring — bob in bobby, BOB not in bobby when sensitive",
            MessageRuleEngine.searchStrings("bob", "bobby", FieldMatchKind.SUBSTRING, true) &&
                !MessageRuleEngine.searchStrings("BOB", "bobby", FieldMatchKind.SUBSTRING, false))
        check("u65 T7: first enabled rule wins; disabling R1 lets R2 fire",
            MessageRuleEngine.match(
                listOf(u65rule(content = "hello", order = 0), u65rule(content = "hello", order = 1)),
                u65haystack(),
            )?.order == 0 &&
                MessageRuleEngine.match(
                    listOf(u65rule(content = "hello", order = 0, enabled = false), u65rule(content = "hello", order = 1)),
                    u65haystack(),
                )?.order == 1)
        check("u65 T8: region exact — Haven matches, Havenwood and haven do not",
            MessageRuleEngine.matches(u65rule(region = "Haven"), u65haystack(region = "Haven")) &&
                !MessageRuleEngine.matches(u65rule(region = "Haven"), u65haystack(region = "Havenwood")) &&
                !MessageRuleEngine.matches(u65rule(region = "Haven"), u65haystack(region = "haven")))
        check("u65 T9: owner UUID exact — matches the dialog ownerId, not a different owner",
            MessageRuleEngine.matches(u65rule(ownerId = u65owner), u65haystack(ownerId = u65owner)) &&
                !MessageRuleEngine.matches(
                    u65rule(ownerId = u65owner),
                    u65haystack(ownerId = Uuid.fromString("99999999-8888-7777-6666-555555555555")),
                ))
        check("u65 T10: source types — a Local Chat rule never fires on IM; a Dialog rule never fires on chat",
            MessageRuleEngine.matches(u65rule(types = setOf(MessageSourceType.LOCAL_CHAT)), u65haystack(type = MessageSourceType.LOCAL_CHAT)) &&
                !MessageRuleEngine.matches(u65rule(types = setOf(MessageSourceType.LOCAL_CHAT)), u65haystack(type = MessageSourceType.INSTANT_MESSAGE)) &&
                MessageRuleEngine.matches(
                    u65rule(types = setOf(MessageSourceType.DIALOG)),
                    MessageHaystack.forDialog("Obj", "Pay?", listOf("Pay", "Ignore"), null, null),
                ) &&
                !MessageRuleEngine.matches(u65rule(types = setOf(MessageSourceType.DIALOG)), u65haystack()))
        check("u65 T11: chat replace format is verbatim — 'Omnifilter Replacement: hello'",
            omnifilterReplacementLine("hello") == "Omnifilter Replacement: [hello]")
        check("u65 T12: button reply by label — 'Ignore' is index 1, never button 0 by default",
            MessageHaystack.forDialog("Obj", "Pay?", listOf("Pay", "Ignore"), null, null)
                .content.contains("\nbutton_name=Ignore") &&
                listOf("Pay", "Ignore").indexOf("Ignore") == 1 &&
                MessageRuleEngine.matches(
                    u65rule(content = "Ignore", types = setOf(MessageSourceType.DIALOG)),
                    MessageHaystack.forDialog("Obj", "Pay?", listOf("Pay", "Ignore"), null, null),
                ))
        check("u65 T13: empty text-box reply submits boolean true — submitted-blank differs from ignored",
            omnifilterTextboxSubmitValue(u65rule(textBoxReply = "")) == "true" &&
                omnifilterTextboxSubmitValue(u65rule(textBoxReply = "yes")) == "yes")
        check("u65 T14: reply delay is 31 values 0.0–3.0 in 0.1 s steps; 3.0 is 3000 ms",
            omnifilterDelaySteps().size == 31 && omnifilterDelaySteps().first() == 0.0 &&
                omnifilterDelaySteps().last() == 3.0 && omnifilterDelayMs(3.0) == 3000)
        check("u65 T15: empty replace drops, non-empty replaces — the drop is never a surprise",
            omnifilterChatPathAction(u65rule(chatReplace = "")) == ChatPathAction.DROP &&
                omnifilterChatPathAction(u65rule(chatReplace = "hello")) == ChatPathAction.REPLACE)
        check("u65 T16: dialog haystack carries one button_name line per button",
            MessageHaystack.forDialog("Obj", "Pay L\$100 to enter", listOf("Pay", "Ignore"), null, null).content ==
                "Pay L\$100 to enter\nbutton_name=Pay\nbutton_name=Ignore")
        check("u65 T17: offer region parse — full SL description and OpenSim 'located at' both parse; a bare SLURL is UnknownRegion (core oracle, not the spec shorthand)",
            MessageHaystack.parseOfferRegion("'Vendor Box'  ( http://slurl.com/secondlife/Region%20Name/128/128/30 )") == "Region Name" &&
                MessageHaystack.parseOfferRegion("An item located at My Region <128, 128, 30>") == "My Region" &&
                MessageHaystack.parseOfferRegion("secondlife://Haven/128/128/30") == "UnknownRegion" &&
                MessageHaystack.parseOfferRegion("just a name") == null)
        check("u65 T18: CmdLine gtp — 'gtp 128 128 30' parses to (128, 128, 30); 'gtp 128' has no position",
            CmdLineSettings.DEFAULT.commandForWord("gtp") == CmdLine.Command.TELEPORT_POSITION &&
                CmdLine.parsePosition("128 128 30") == Triple(128f, 128f, 30f) &&
                CmdLine.parsePosition("128") == null)
        check("u65 T19: an unknown word is not a command — 'frobnicate x' is sent as chat verbatim",
            CmdLineSettings.DEFAULT.commandForWord("frobnicate") == null && CmdLine.firstWord("frobnicate x") == "frobnicate")
        check("u65 T20: /lua precedence — a macro line never reaches CmdLine, never goes on the wire",
            isMacroChatLine("/lua say(\"hi\")", "/lua") && CmdLineSettings.DEFAULT.commandForWord("/lua") == null)
        check("u65: an invalid regex never matches, on either side",
            !MessageRuleEngine.matchStrings("[", "x", FieldMatchKind.REGEX, false) &&
                !MessageRuleEngine.searchStrings("[", "x", FieldMatchKind.REGEX, false))
        check("u65: an empty type set means ANY type, and a disabled rule never matches",
            MessageRuleEngine.matches(u65rule(types = emptySet()), u65haystack(type = MessageSourceType.INSTANT_MESSAGE)) &&
                !MessageRuleEngine.matches(u65rule(enabled = false), u65haystack()))
        check("u65: the editor renders 13 source types — the survey's 14th name 'error' is never a source string (D-U65-8)",
            OMNIFILTER_SOURCE_TYPES.size == 13 &&
                OMNIFILTER_SOURCE_TYPES.map { omnifilterSourceSnakeCase(it.first) }.none { it == "error" } &&
                omnifilterSourceSnakeCase(MessageSourceType.LOCAL_CHAT) == "local_chat" &&
                omnifilterSourceSnakeCase(MessageSourceType.TP_LURE) == "tp_lure")
        check("u65: the 20 v1 words are the core's table, in dispatch order; the deferred words fall through to chat",
            CMDLINE_V1_WORDS.size == 20 && CMDLINE_V1_WORDS.first() == "gtp" &&
                CMDLINE_V1_WORDS.containsAll(listOf("bw", "cao", "clrchat", "tp2", "/touch", "/standup")) &&
                CMDLINE_DEFERRED_WORDS.map { it.first }.containsAll(listOf("rezplat", "/media", "/music", "trkpos")))
        check("u65: dd clamps 16..1024 m and bw clamps 50..3000 KBPS — the core enforces both, the bridge mirrors the bounds",
            clampDrawDistanceMeters(8f) == 16f && clampDrawDistanceMeters(2000f) == 1024f &&
                clampDrawDistanceMeters(128f) == 128f && clampBandwidthKbps(10) == 50 &&
                clampBandwidthKbps(9000) == 3000 && clampBandwidthKbps(1500) == 1500)
        check("u65: rolld defaults to 1d6; dice 1..100, faces 2..1000; out of range is no command",
            CmdLine.parseDice("") == (1 to 6) && CmdLine.parseDice("2 20") == (2 to 20) &&
                CmdLine.parseDice("0 6") == null && CmdLine.parseDice("1 1") == null &&
                CmdLine.parseDice("1 2 3") == null)
        check("u65: calc evaluates with precedence and parentheses; division by zero and empty are no result",
            CmdLine.evaluateCalc("2+3*4") == 14.0 && CmdLine.evaluateCalc("(2+3)*4") == 20.0 &&
                CmdLine.evaluateCalc("1/0") == null && CmdLine.evaluateCalc("") == null &&
                CmdLine.formatNumber(14.0) == "14" && CmdLine.formatNumber(2.5) == "2.5")
        check("u65: camera spec round-trips pos|focus|roll, and the first word / args split is the dispatch shape",
            CmdLine.parseCameraSpec(
                CmdLine.formatCameraSpec(Triple(1f, 2f, 3f), Triple(4f, 5f, 6f)),
            )?.position == Triple(1f, 2f, 3f) &&
                CmdLine.firstWord("  gtp 128 128 30") == "gtp" &&
                CmdLine.argsAfter("gtp 128 128 30") == "128 128 30" &&
                CmdLine.parseCameraSpec("1,2|3,4,5|0") == null)
        check("u65: Omnifilter settings round-trip — enabled, selected set, and every needle field survive the file",
            run {
                val settings = OmnifilterSettings(
                    enabled = true,
                    selectedRuleSet = "Spam",
                    ruleSets = listOf(
                        OmnifilterRuleSet(
                            "Spam",
                            listOf(
                                u65rule(
                                    sender = "Bob", content = "free", region = "Haven", ownerId = u65owner,
                                    types = setOf(MessageSourceType.LOCAL_CHAT, MessageSourceType.DIALOG),
                                    chatReplace = "hello", buttonReply = "", textBoxReply = "",
                                ).copy(name = "block-bob", replyDelayMs = 1500),
                            ),
                        ),
                        OmnifilterRuleSet("Default", emptyList()),
                    ),
                )
                val back = OmnifilterSettings.parse(settings.serialize())
                back.enabled && back.selectedRuleSet == "Spam" && back.ruleSets.size == 2 &&
                    back.selectedRules().single().let {
                        it.name == "block-bob" && it.sender == "Bob" && it.content == "free" &&
                            it.region == "Haven" && it.ownerId == u65owner &&
                            it.types == setOf(MessageSourceType.LOCAL_CHAT, MessageSourceType.DIALOG) &&
                            it.chatReplace == "hello" && it.replyDelayMs == 1500
                    }
            })
        check("u65: a corrupt file fails safe to OFF with the Default set, and the file is left alone — never deleted, never repaired",
            OmnifilterSettings.parse("not xml at all") == OmnifilterSettings.DEFAULT &&
                OmnifilterSettings.parse("<?xml version=\"1.0\"?><llsd><map><key>header</key><string>other</string></map></llsd>") == OmnifilterSettings.DEFAULT &&
                OmnifilterSettings.DEFAULT.enabled == false &&
                OmnifilterSettings.DEFAULT.selectedRuleSet == "Default")
        check("u65: 'Default' always exists and cannot be removed or renamed away; deleting the selected set falls back to it",
            run {
                val only = OmnifilterSettings(enabled = false, selectedRuleSet = "Spam", ruleSets = listOf(OmnifilterRuleSet("Spam", emptyList())))
                val parsed = OmnifilterSettings.parse(only.serialize())
                val kept = parsed.ruleSets.any { it.name == "Default" }
                val noDelete = deleteOmnifilterRuleSet(parsed, "Default") == parsed
                val noRename = renameOmnifilterRuleSet(parsed, "Default", "Other") == parsed
                val fallback = deleteOmnifilterRuleSet(parsed.copy(selectedRuleSet = "Spam"), "Spam").selectedRuleSet == "Default"
                kept && noDelete && noRename && fallback
            })
        check("u65: adding a rule set replaces one of the same name; import duplicates are rejected by name",
            run {
                val base = OmnifilterSettings.DEFAULT
                val withSpam = addOmnifilterRuleSet(base, OmnifilterRuleSet("Spam", emptyList()))
                val replaced = addOmnifilterRuleSet(withSpam, OmnifilterRuleSet("Spam", listOf(u65rule().copy(name = "r"))))
                withSpam.ruleSets.size == 2 && replaced.ruleSets.size == 2 &&
                    replaced.ruleSets.first { it.name == "Spam" }.rules.size == 1 &&
                    omnifilterImportWouldDuplicate(replaced, "Spam") &&
                    !omnifilterImportWouldDuplicate(replaced, "Other")
            })
        check("u65: notecard round-trip — header + version 4, name and rules survive; version 5 is rejected",
            run {
                val set = OmnifilterRuleSet("Spam", listOf(u65rule().copy(name = "r", order = 0)))
                val body = OmnifilterNotecard.serialize(set)
                val back = OmnifilterNotecard.parse(body)
                val v5 = OmnifilterNotecard.parse(body.replace("<integer>4</integer>", "<integer>5</integer>"))
                back?.name == "Spam" && back.rules.single().name == "r" &&
                    OmnifilterNotecard.HEADER == "omnifilter_rule_set" &&
                    OmnifilterNotecard.VERSION == 4 && v5 == null &&
                    omnifilterNotecardName("Spam") == "[Omnifilter] Spam"
            })
        check("u65: CmdLine settings round-trip — ON by default, words fall back to the shipped defaults, an empty word disables that command",
            run {
                val back = CmdLineSettings.parse(CmdLineSettings.DEFAULT.serialize())
                val renamed = CmdLineSettings.parse("# linkpoint-cmdline v1\nenabled=true\nword.TELEPORT_POSITION=jump\nword.CALC=\n")
                back == CmdLineSettings.DEFAULT && back.enabled &&
                    renamed.word(CmdLine.Command.TELEPORT_POSITION) == "jump" &&
                    renamed.commandForWord("jump") == CmdLine.Command.TELEPORT_POSITION &&
                    renamed.word(CmdLine.Command.CALC) == "" &&
                    renamed.commandForWord("calc") == null &&
                    renamed.word(CmdLine.Command.DICE) == "rolld"
            })
        check("u65: the editor refuses a bad owner UUID and an empty type set, and accepts a valid rule",
            validateOmnifilterRule("not-a-uuid", setOf(MessageSourceType.LOCAL_CHAT)) == "Owner must be a UUID or empty." &&
                validateOmnifilterRule("", emptySet()) == "Pick at least one message type." &&
                validateOmnifilterRule("", setOf(MessageSourceType.LOCAL_CHAT)) == null &&
                validateOmnifilterRule("11111111-2222-3333-4444-555555555555", setOf(MessageSourceType.LOCAL_CHAT)) == null)
        check("u65: the editor warns on match-everything, on a drop, and on a rule that can teleport you",
            omnifilterRuleWarnings(u65rule()).contains(OMNIFILTER_MATCHES_EVERYTHING_LINE) &&
                omnifilterRuleWarnings(u65rule(chatReplace = "")).contains(OMNIFILTER_EMPTY_REPLACEMENT_LINE) &&
                omnifilterRuleWarnings(u65rule(buttonReply = "Accept", types = setOf(MessageSourceType.TP_LURE)))
                    .contains(OMNIFILTER_TELEPORT_WARNING))
        check("u65: the filter log shows the core's sentence verbatim, at most 200 rows, newest last",
            run {
                val entries = (1..250).map { FilterLogEntry(it.toLong(), "r$it", "Dropped LOCAL_CHAT from Bob") }
                val view = filterLogView(entries)
                view.size == 200 && view.first().ruleName == "r51" && view.last().ruleName == "r250" &&
                    formatFilterLogEntry(FilterLogEntry(0L, "block-bob", "Dropped LOCAL_CHAT from Bob"))
                        .contains("block-bob  Dropped LOCAL_CHAT from Bob")
            })
        check("u65: the rule summary truncates the needle at 48 chars and never renders a blank row",
            omnifilterRuleSummary(u65rule().copy(name = "")) .startsWith("Untitled rule") &&
                omnifilterRuleSummary(u65rule(sender = "A".repeat(60), content = "B".repeat(60))).length <=
                    "Untitled rule — ".length + 48 + " [TEXT REPLY]".length + 10)
        check("u65: new rules are created enabled, case-insensitive substring on both fields",
            newOmnifilterRule().let {
                it.enabled && it.senderMatch == FieldMatchKind.SUBSTRING && it.senderCaseInsensitive &&
                    it.contentMatch == FieldMatchKind.SUBSTRING && it.contentCaseInsensitive
            })
        check("u65: the M2 honest lines are verbatim, and the capabilities JSON is one key per toggle — false in M2, true live",
            OMNIFILTER_M2_HONEST_LINE == "Message rules arrive with the U-65 core." &&
                CMDLINE_M2_HONEST_LINE == "Chat commands arrive with the U-65 core." &&
                u65CapabilitiesJson() == "{ \"omnifilter\": false, \"cmdline\": false }" &&
                u65CapabilitiesJson(true, true) == "{ \"omnifilter\": true, \"cmdline\": true }")
        check("u65: the C-ABI position is 5 getters + 3 actions, 0 events — freeze 152→160 standalone, 166→174 standing order",
            U65_CABI_GETTERS.size == 5 && U65_CABI_ACTIONS.size == 3 &&
                U65_CABI_GETTERS.contains("lp_omnifilter_json") &&
                U65_CABI_ACTIONS.contains("lp_omnifilter_set_rules") &&
                U65_CABI_FREEZE_STANDALONE_FROM == 152 && U65_CABI_FREEZE_STANDALONE_TO == 160 &&
                U65_CABI_FREEZE_STANDING_FROM == 166 && U65_CABI_FREEZE_STANDING_TO == 174)
        check("u65: the stores are per-account files next to the app — omnifilter.xml, cmdline.txt (O-U65-6 stays open)",
            OmnifilterStore.settingsFile("agni", "Some One").name == "omnifilter-agni-some-one.xml" &&
                CmdLineStore.settingsFile("agni", "Some One").name == "cmdline-agni-some-one.txt" &&
                OmnifilterStore.settingsFile("agni", "Some One").name != CmdLineStore.settingsFile("agni", "Some One").name)
        check("u65: the WinUI position is spec-only — the bridge dialog is the parity reference, the native shell is not compiled here",
            WINUI_U65_POSITION.contains("UNVERIFIED-ON-WINDOWS") &&
                WINUI_U65_POSITION.contains("MESSAGE RULES · OMNIFILTER"))

    }

    /**
     * The E-3 material-pass checks (mirror cycle 31) — a separate function
     * because run() hit the JVM 64 KB method limit (same as the U-65
     * extraction). Fixtures are the cycle-29 spot-projector block's values,
     * recreated here so the function is self-contained.
     */
    private fun runMaterialPassChecks() {
        fun closeTo(a: Float, b: Float) = abs(a - b) < 0.001f
        val e3dt = 1f / 60f
        val e3tex = Uuid.fromString("11111111-2222-3333-4444-555555555555")
        val pjTex = e3tex
        val pjTexB = Uuid.fromString("22222222-3333-4444-5555-666666666666")
        val pjImage = LightImageParams(pjTex, (PI / 2).toFloat(), 2f, 0.25f)
        fun pjSpotSpec() = resolveFilamentLights(listOf(
            NearbyLight(7L, Vec3(0f, 0f, 0f),
                LightParams(1f, 1f, 1f, 0.5f, 10f, 0.75f, 0f), 0f,
                LightImageParams(pjTex, (PI / 2).toFloat(), 2f, 0.25f)),
        )).single()
        val pjRenderer = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        val ssCam = Vec3.ZERO
        val ssCamAt = Vec3(0f, 0f, -1f)
        fun ssSpot(
            localId: Long, position: Vec3, radius: Float = 5f,
            rotation: Quat = Quat.IDENTITY,
        ) = resolveFilamentLights(listOf(
            NearbyLight(localId, position, LightParams(1f, 1f, 1f, 1f, radius, 0.75f, 0f), 0f,
                LightImageParams(e3tex, 1.2f, 0f, 0f), rotation),
        )).single()
        // E-3 material pass (design §6, mirror cycle 31): the width
        // memory, the scale-carrying store, the bound-projector
        // selection remainder, the lit shader term, and the
        // sync suppression. The first three vectors (first-resident
        // wins, non-resident skipped, none resident → null) are
        // covered above in the cycle-29 selection block.
        val widthTex = Uuid.fromString("88888888-0000-0000-0000-000000000001")
        val widthStore = GpuTextureStore()
        widthStore.record(widthTex, 42, 12345L, width = 64)
        check("material pass: the texture store remembers the fetched width at upload",
            widthStore.width(widthTex) == 64)
        widthStore.get(widthTex)
        check("material pass: reading the width marks the texture used-this-frame like get",
            widthStore.width(widthTex) == 64)
        val widthStore2 = GpuTextureStore()
        widthStore2.record(widthTex, 42, 12345L)
        check("material pass: a record without a width has no width (not resident)",
            widthStore2.width(widthTex) == null)
        val widthStore3 = GpuTextureStore(budgetBytes = 100L)
        widthStore3.record(widthTex, 42, 12345L, width = 32)
        widthStore3.beginFrame()
        widthStore3.evictFor(1L)
        check("material pass: eviction drops the remembered width with the texture",
            widthStore3.width(widthTex) == null)
        val widthStore4 = GpuTextureStore()
        widthStore4.record(widthTex, 42, 12345L, width = 32)
        widthStore4.clear()
        check("material pass: clear drops the remembered widths with the textures",
            widthStore4.width(widthTex) == null)
        val scaleStore = PunctualLightStore()
        scaleStore.ingest(21L, Vec3(0f, 0f, 0f),
            LightParams(1f, 1f, 1f, 1f, 10f, 0.75f, 0f).encode(),
            LightImageParams(pjTex, (PI / 2).toFloat(), 2f, 0.25f).encode(),
            scale = Vec3(2f, 4f, 6f))
        check("material pass: the scale-carrying store keeps the prim scale at ingest",
            scaleStore.candidates().singleOrNull()?.scale == Vec3(2f, 4f, 6f))
        val scaleStore2 = PunctualLightStore()
        scaleStore2.ingest(22L, Vec3(0f, 0f, 0f),
            LightParams(1f, 1f, 1f, 1f, 10f, 0.75f, 0f).encode())
        check("material pass: ingest without a scale keeps the unit scale",
            scaleStore2.candidates().singleOrNull()?.scale == Vec3(1f, 1f, 1f))
        val scaleCand = LightCandidate(23L, Vec3(0f, 0f, 10f),
            LightParams(1f, 1f, 1f, 1f, 10f, 0.75f, 0f),
            image = LightImageParams(pjTex, (PI / 2).toFloat(), 2f, 0.25f),
            rotation = Quat.IDENTITY, scale = Vec3(2f, 4f, 6f))
        check("material pass: the selector carries the prim scale into the nearby light",
            selectNearbyLights(listOf(scaleCand), Vec3.ZERO, farClip = 512f, deferred = true)
                .singleOrNull()?.scale == Vec3(2f, 4f, 6f))
        val scaleFader = NearbyLightFader()
        scaleFader.update(listOf(scaleCand), Vec3.ZERO, farClip = 512f, deferred = true, e3dt)
        check("material pass: the fader carries the prim scale into the faded light",
            scaleFader.update(listOf(scaleCand), Vec3.ZERO, farClip = 512f, deferred = true, e3dt)
                .singleOrNull()?.scale == Vec3(2f, 4f, 6f))
        val pjTex3 = Uuid.fromString("33333333-0000-0000-0000-000000000003")
        val pjMixed = listOf(
            ProjectorCandidate(pjSpotSpec(), pjImage, Quat.IDENTITY, Vec3(1f, 1f, 1f)),
            ProjectorCandidate(pjSpotSpec().copy(localId = 2L, projectionTexture = pjTexB),
                pjImage, Quat.IDENTITY, Vec3(1f, 1f, 1f)),
            ProjectorCandidate(pjSpotSpec().copy(localId = 3L, projectionTexture = pjTex3),
                pjImage, Quat.IDENTITY, Vec3(1f, 1f, 1f)),
        )
        check("material pass: a mixed selection skips the non-resident textures to the third spot, projLod 6 for width 64",
            selectBoundProjector(pjMixed) { if (it == pjTex3) 64 else null }
                ?.let { it.localId == 3L && closeTo(it.projLod, 6f) } == true)
        check("material pass: an empty candidate list binds no projector",
            selectBoundProjector(emptyList()) { 64 } == null)
        // Near is dist = scaleY/2 / tanHalfFov = 0.5 at unit scale — NOT the
        // Android Filament term's fixed 0.1 plane. The cycle-29 pin (near 2.0
        // at scaleY 4) is the same formula; do not "correct" this to 0.1.
        val pjFrustum = resolveSpotProjector(pjSpotSpec(), pjImage, Quat.IDENTITY, Vec3(1f, 1f, 1f), 64)
        check("material pass: the bound projector's frustum is the viewer spot frustum (tanHalfFov 1.0, aspect 1.0, near 0.5)",
            pjFrustum?.let { closeTo(it.tanHalfFov, 1f) && closeTo(it.aspect, 1f) && closeTo(it.near, 0.5f) } == true)
        check("material pass: the lit shader declares the projector uniforms",
            pjRenderer.litShaderHasProjectorUniforms())
        check("material pass: the lit shader carries the postLighting term (gate, focus ramp, edge fade, x3.25, col +=)",
            pjRenderer.litShaderHasProjectorTerm())
        val syncModel = FilamentLightSync()
        val syncVis = mapOf(7L to 1f, 8L to 1f)
        syncModel.sync(listOf(pjSpotSpec().copy(localId = 7L, projectionTexture = pjTex),
            pjSpotSpec().copy(localId = 8L, projectionTexture = pjTexB)), syncVis)
        val syncAfter = syncModel.sync(listOf(pjSpotSpec().copy(localId = 8L, projectionTexture = pjTexB)), syncVis)
        check("material pass: excluding the bound projector from the entity sync destroys its entity (stale sweep)",
            syncAfter.destroyed == 1 && syncAfter.held == 1)
        val shadowAll = listOf(ssSpot(1, Vec3(0f, 0f, 10f)), ssSpot(2, Vec3(0f, 0f, 50f)))
        check("material pass: the bound projector is excluded from the spot shadow slots (the next spots still win)",
            selectSpotShadowLights(shadowAll, ssCam, ssCamAt, 2) == setOf(1L, 2L) &&
                selectSpotShadowLights(shadowAll.filter { it.localId != 1L }, ssCam, ssCamAt, 2) == setOf(2L))
        check("material pass: the bound projector is null before the base E-3 port lands (store empty)",
            pjRenderer.lastBoundProjector == null)
    }

    /**
     * The E-4 water-fog checks (mirror cycle 32) — a separate function
     * because run() hit the JVM 64 KB method limit (same as the U-65 /
     * material-pass extractions). The pure-function vectors are the trunk's
     * `WaterFogTest` pins (Linkpoint-Android d137723), hand-computed from
     * the viewer formula, so a wrong constant or a swapped branch moves a
     * pinned value, not just a property.
     */
    private fun runWaterFogChecks() {
        fun closeToD(a: Double, b: Double, eps: Double = 0.002) = abs(a - b) < eps
        val fogColor = doubleArrayOf(0.0156, 0.149, 0.2509)
        val h = 20.0
        check("water fog: camera-under-water is strictly below the plane",
            WaterFog.cameraUnderWater(19.9, h) && !WaterFog.cameraUnderWater(20.0, h) &&
                !WaterFog.cameraUnderWater(20.1, h) && WaterFog.DEFAULT_WATER_HEIGHT == 20.0)
        check("water fog: sRGB→linear matches the trunk's srgbToLinear formula (DynamicSH.kt:104 — identical EOTF); the trunk doc's hand-computed triple (0.019419 / 0.051265) is off by ~4e-5, corrected here to the formula's true values",
            closeToD(WaterFog.srgbToLinear(0.0156), 0.001207, 1e-6) &&
                closeToD(WaterFog.srgbToLinear(0.149), 0.019378, 1e-6) &&
                closeToD(WaterFog.srgbToLinear(0.2509), 0.051237, 1e-6))
        check("water fog: modified density is unchanged above water or with fogMod ≤ 0",
            WaterFog.modifiedWaterFogDensity(2.0, 0.25, false) == 2.0 &&
                WaterFog.modifiedWaterFogDensity(2.0, 0.0, true) == 2.0 &&
                WaterFog.modifiedWaterFogDensity(2.0, -1.0, true) == 2.0)
        check("water fog: modified density is pow underwater (default fogMod 0.25)",
            WaterFog.modifiedWaterFogDensity(2.0, 0.25, true) == 2.0.pow(0.25))
        check("water fog: modified density clamps the modifier to 10",
            WaterFog.modifiedWaterFogDensity(2.0, 25.0, true) == 2.0.pow(10.0))
        check("water fog: negative density with a non-integer modifier becomes 1.0 (BUG-233797/233798)",
            WaterFog.modifiedWaterFogDensity(-1.0, 0.5, true) == 1.0)
        check("water fog: negative density with an integer modifier pows",
            WaterFog.modifiedWaterFogDensity(-2.0, 2.0, true) == 4.0)
        check("water fog: KS is 1 / max(lightDir.z, 0.3)",
            WaterFog.waterFogKS(0.85) == 1.0 / 0.85 && WaterFog.waterFogKS(0.1) == 1.0 / 0.3 &&
                WaterFog.waterFogKS(-0.5) == 1.0 / 0.3 && WaterFog.WATER_FOG_LIGHT_CLAMP == 0.3)
        val fogAbove = WaterFog.waterFogViewNoClip(
            doubleArrayOf(0.0, 0.0, 10.0), doubleArrayOf(0.0, 0.0, 30.0), h, 2.0, 1.0, fogColor,
        )
        check("water fog: eye above, fragment 10 m below — D 0.667608, linear fog rgb pinned",
            closeToD(fogAbove.alpha, 0.667608) && closeToD(fogAbove.rgb[0], 0.000598) &&
                closeToD(fogAbove.rgb[1], 0.009622) && closeToD(fogAbove.rgb[2], 0.025401))
        val fogBelow = WaterFog.waterFogViewNoClip(
            doubleArrayOf(0.0, 0.0, 10.0), doubleArrayOf(0.0, 0.0, 15.0), h, 2.0, 1.0, fogColor,
        )
        check("water fog: eye below, fragment 5 m below — D 0.817073, linear fog rgb pinned",
            closeToD(fogBelow.alpha, 0.817073) && closeToD(fogBelow.rgb[0], 0.000407) &&
                closeToD(fogBelow.rgb[1], 0.006550) && closeToD(fogBelow.rgb[2], 0.017292))
        val fogNear = WaterFog.waterFogViewNoClip(
            doubleArrayOf(0.0, 0.0, 19.95), doubleArrayOf(0.0, 0.0, 30.0), h, 2.0, 1.0, fogColor,
        )
        check("water fog: path length clamps at 0.1 (D 0.995967, L 0.038985)",
            closeToD(fogNear.alpha, 0.995967) && closeToD(fogNear.rgb[2], 0.001999))
        val fogThick = WaterFog.waterFogViewNoClip(
            doubleArrayOf(0.0, 0.0, 10.0), doubleArrayOf(0.0, 0.0, 30.0), h, 4.0, 1.0, fogColor,
        )
        check("water fog: denser fog attenuates more (D 0.98^40)",
            fogThick.alpha < fogAbove.alpha && fogThick.alpha == 0.98.pow(40.0))
        val color = doubleArrayOf(0.5, 0.25, 0.75)
        check("water fog: apply leaves above-water fragments alone",
            WaterFog.applyWaterFog(
                color, doubleArrayOf(0.0, 0.0, 25.0), doubleArrayOf(0.0, 0.0, 30.0), h, 2.0, 1.0, fogColor,
            ).contentEquals(color))
        val whiteBelow = WaterFog.applyWaterFog(
            doubleArrayOf(1.0, 1.0, 1.0), doubleArrayOf(0.0, 0.0, 10.0),
            doubleArrayOf(0.0, 0.0, 30.0), h, 2.0, 1.0, fogColor,
        )
        check("water fog: apply multiplies by D and adds the fog below water (white fragment)",
            closeToD(whiteBelow[0], 0.668206) && closeToD(whiteBelow[1], 0.677230) &&
                closeToD(whiteBelow[2], 0.693009))
        val atPlane = WaterFog.applyWaterFog(
            doubleArrayOf(1.0, 1.0, 1.0), doubleArrayOf(0.0, 0.0, 20.0),
            doubleArrayOf(0.0, 0.0, 30.0), h, 2.0, 1.0, fogColor,
        )
        check("water fog: apply fogs exactly at the plane (z == waterHeight is not above)",
            closeToD(atPlane[0], 0.996014))
        val opaqueParams = resolveWaterFog(Env.DEFAULT_WATER, 20f, 0.85, 30.0, transparent = false)
        check("water fog: the opaque pass never takes the term (gate 0, density raw above water)",
            opaqueParams.useWaterFog == 0f && opaqueParams.density == 2.0f &&
                opaqueParams.ks == (1.0 / 0.85).toFloat() && opaqueParams.waterHeight == 20f &&
                opaqueParams.fogColor.contentEquals(doubleArrayOf(0.0156, 0.149, 0.2509)))
        val underParams = resolveWaterFog(Env.DEFAULT_WATER, 20f, 0.85, 15.0, transparent = true)
        check("water fog: the transparent pass underwater takes the term with the modified density",
            underParams.useWaterFog == 1f && underParams.density == 2.0.pow(0.25).toFloat() &&
                underParams.ks == (1.0 / 0.85).toFloat() && underParams.waterHeight == 20f)
        val fogRenderer = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        check("water fog: the lit shader declares the fog uniforms",
            fogRenderer.litShaderHasWaterFogUniforms())
        check("water fog: the lit shader carries the fog term (gate, plane return, D/L math, 2.2 pair, one srgbToLinear on the fog colour)",
            fogRenderer.litShaderHasWaterFogTerm())
    }

    /**
     * The U-66 Director checks (mirror cycle 33) — a separate function
     * because run() hit the JVM 64 KB method limit (same as the U-65 /
     * material-pass / water-fog extractions). The core vectors are the
     * trunk's `DirectorTest` / `DirectorPlaybackTest` pins (the core
     * landing's own 85/85), re-pinned here so the bridge's drive of
     * the same core fails loudly if the core or the bridge drift:
     * sampler goldens incl. the canonical (5, 11.25, 0), the playback
     * state machine on a fake clock, lock smoothing, the D66.23 pace
     * invariant, the D66.24 addKeyframe rule, the
     * `linkpoint-director` v1 round-trip + corrupt fail-safe, the
     * per-account store isolation, and the RLVa gate points (allow-all
     * today — the hook is wired, the restriction data is U-42's).
     */
    private fun runDirectorChecks() {
        fun closeToD(a: Double, b: Double, eps: Double = 0.002) = abs(a - b) < eps
        fun closeToF(a: Float, b: Float, eps: Float = 0.001f) = abs(a - b) < eps
        fun vecClose(a: Vec3, b: Vec3, eps: Float = 0.001f) =
            closeToF(a.x, b.x, eps) && closeToF(a.y, b.y, eps) && closeToF(a.z, b.z, eps)

        // The core test track: (0,0,0) → (0,10,0) → (10,10,0) →
        // (10,0,0), facing +X, 3 s apart (DirectorTest.track()).
        fun kf(time: Double, x: Float, y: Float, duration: Double = 3.0, stop: Boolean = false, lock: DirectorLockTarget? = null): DirectorKeyframe {
            val pos = Vec3(x, y, 0f)
            return DirectorKeyframe(
                timeSeconds = time,
                position = pos,
                rotation = CameraState.lookAt(pos, pos + Vec3(1f, 0f, 0f)),
                fovRadians = CameraPreset.DEFAULT_FOV_RADIANS,
                durationSeconds = duration,
                stop = stop,
                lock = lock,
            )
        }
        fun track(
            curve: DirectorCurve = DirectorCurve.CATMULL_ROM,
            stopAt1: Boolean = false,
            name: String = "Test",
        ) = DirectorTrack(
            name = name,
            keyframes = listOf(kf(0.0, 0f, 0f), kf(3.0, 0f, 10f, stop = stopAt1), kf(6.0, 10f, 10f), kf(9.0, 10f, 0f, duration = 0.0)),
            curve = curve,
        )
        val avatarId = Uuid.fromString("11111111-2222-3333-4444-555555555555")

        // ---- Sampler goldens ----
        check("u66 director: Catmull-Rom canonical vector (5, 11.25, 0)",
            vecClose(
                DirectorSampler.catmullRom(Vec3(0f, 0f, 0f), Vec3(0f, 10f, 0f), Vec3(10f, 10f, 0f), Vec3(10f, 0f, 0f), 0.5f),
                Vec3(5f, 11.25f, 0f),
            ))
        check("u66 director: sampleAt 4.5 s publishes (5, 11.25, 0)",
            vecClose(DirectorSampler.sampleAt(track(), 4.5)!!.position, Vec3(5f, 11.25f, 0f)))
        check("u66 director: straight-line midpoint at 4.5 s is (5, 10, 0)",
            vecClose(DirectorSampler.sampleAt(track(curve = DirectorCurve.STRAIGHT), 4.5)!!.position, Vec3(5f, 10f, 0f)))
        check("u66 director: sampler clamps to the ends",
            vecClose(DirectorSampler.sampleAt(track(), -1.0)!!.position, Vec3(0f, 0f, 0f)) &&
                vecClose(DirectorSampler.sampleAt(track(), 99.0)!!.position, Vec3(10f, 0f, 0f)))
        check("u66 director: T1 uniform knots 0/10/20/30 — midpoint 15.0, u=0.25 → 12.5, u=0.75 → 17.5",
            closeToF(DirectorSampler.catmullRom(Vec3(0f, 0f, 0f), Vec3(10f, 0f, 0f), Vec3(20f, 0f, 0f), Vec3(30f, 0f, 0f), 0.5f).x, 15f) &&
                closeToF(DirectorSampler.catmullRom(Vec3(0f, 0f, 0f), Vec3(10f, 0f, 0f), Vec3(20f, 0f, 0f), Vec3(30f, 0f, 0f), 0.25f).x, 12.5f) &&
                closeToF(DirectorSampler.catmullRom(Vec3(0f, 0f, 0f), Vec3(10f, 0f, 0f), Vec3(20f, 0f, 0f), Vec3(30f, 0f, 0f), 0.75f).x, 17.5f))
        check("u66 director: sampled frames ride mode Flycam (D66.21)",
            DirectorSampler.sampleAt(track(), 4.5)!!.cameraState.mode == CameraMode.Flycam)

        // ---- Pace model (D66.23) + T3/T4/T5/T18/T20 ----
        val stretched = track().withTotalDuration(18.0)
        check("u66 director: T3 total stretch 9 s → 18 s makes each 3 s segment 6 s",
            stretched.keyframes.map { it.timeSeconds } == listOf(0.0, 6.0, 12.0, 18.0) && stretched.isValid())
        val edited = track().withSegmentDuration(1, 5.0)
        check("u66 director: T4 duration edit moves later keyframes ([0,3,6,9] → [0,3,8,11])",
            edited.keyframes.map { it.timeSeconds } == listOf(0.0, 3.0, 8.0, 11.0) && edited.isValid())
        val even = DirectorTrack(
            name = "Uneven",
            keyframes = listOf(kf(0.0, 0f, 0f), kf(3.0, 0f, 30f), kf(6.0, 10f, 10f), kf(9.0, 10f, 0f, duration = 0.0)),
        ).withEvenSpeed(true)
        check("u66 director: T5 even speed — genuinely different lengths (30 m, ~22.36 m, 10 m) end at one speed, total still 9 s",
            run {
                val speeds = (0 until 3).map { even.meanSpeed(it) }
                closeToD(even.totalDuration(), 9.0, 1e-9) &&
                    abs(speeds[0] - speeds[1]) < 1e-6 && abs(speeds[1] - speeds[2]) < 1e-6 &&
                    even.keyframes[0].durationSeconds > even.keyframes[2].durationSeconds && even.isValid()
            })
        val moved = track().withKeyframeTime(2, 7.0)
        check("u66 director: D66.20 time edit moves only that keyframe ([0,3,6,9] → [0,3,7,9], neighbours stay)",
            moved.keyframes.map { it.timeSeconds } == listOf(0.0, 3.0, 7.0, 9.0) && moved.isValid())
        val placed = track().addKeyframe(kf(4.5, 5f, 11.25f))
        check("u66 director: D66.24 addKeyframe places at the keyframe's own time (capture at 4.5 s, not the end)",
            placed.keyframes.map { it.timeSeconds } == listOf(0.0, 3.0, 4.5, 6.0, 9.0) && placed.isValid())
        var rowAdd = DirectorTrack(name = "Row", keyframes = listOf(kf(0.0, 0f, 0f)))
        for (i in 1..4) rowAdd = rowAdd.addKeyframe(kf(0.0, i.toFloat(), 0f))
        check("u66 director: T18 row-add spacing — 5 keyframes at [0, 3, 6, 9, 12]",
            rowAdd.keyframes.map { it.timeSeconds } == listOf(0.0, 3.0, 6.0, 9.0, 12.0) && rowAdd.isValid())
        // One track instance: DirectorKeyframe ids are random per
        // construction, so two track() calls never share an id — the
        // delete must reference the same instance it deletes from.
        val deleteSource = track()
        val deletedFirst = deleteSource.withoutKeyframe(deleteSource.keyframes[0].id)
        check("u66 director: deleting the first keyframe re-zeros times ([0,3,6,9] → [0,3,6])",
            deletedFirst.keyframes.map { it.timeSeconds } == listOf(0.0, 3.0, 6.0) && deletedFirst.isValid())
        check("u66 director: a stop keyframe's hold adds nothing to the total (T14)",
            track(stopAt1 = true).totalDuration() == 9.0 && track(stopAt1 = true).isStopSegment(1))
        check("u66 director: mean speed is the sampled segment length ÷ duration (the CR bow makes seg 0 longer than its 10 m chord)",
            run {
                val len = track().segmentLength(0)
                len > 10.0 && closeToD(track().meanSpeed(0), len / 3.0, 1e-9)
            })
        check("u66 director: validation refuses a bad duration/time pair (D66.23)",
            !track().copy(keyframes = listOf(kf(0.0, 0f, 0f), kf(3.0, 0f, 10f, duration = 5.0), kf(6.0, 10f, 10f), kf(9.0, 10f, 0f, duration = 0.0))).isValid())

        // ---- Playback machine (spec §9, T7) ----
        val prePlay = CameraState(Vec3(128f, 128f, 30f), Quat.IDENTITY, Vec3(129f, 128f, 30f), 1.0471975f, CameraMode.Flycam)
        fun machine(
            clock: FakeDirectorClock,
            enforcement: MacroEnforcement = AllowAllMacroEnforcement,
            resolver: DirectorLockResolver = object : DirectorLockResolver {
                override fun resolveTarget(target: DirectorLockTarget): Vec3? = null
            },
        ) = DirectorPlaybackMachine(clock, { enforcement }, resolver)
        check("u66 director: playback refuses an empty track and an unnamed track",
            run {
                val clock = FakeDirectorClock()
                val m1 = machine(clock)
                m1.setTrack(DirectorTrack(name = "Empty"))
                val emptyRefused = !m1.play(prePlay)
                val m2 = machine(clock)
                m2.setTrack(track(name = ""))
                val unnamedRefused = !m2.play(prePlay)
                emptyRefused && unnamedRefused
            })
        check("u66 director: T7 wall clock — 2 s delay + 9 s track + 1 s hold = 12 s",
            directorWallClockMs(9.0) == 12_000L)
        check("u66 director: idle → delay (first view held) → playing → end hold → idle, returning the pre-play view",
            run {
                val clock = FakeDirectorClock()
                val m = machine(clock)
                m.setTrack(track())
                if (!m.play(prePlay)) return@run false
                if (m.state != DirectorPlaybackState.DELAY) return@run false
                clock.advance(1999)
                val held = m.tick(prePlay)
                if (m.state != DirectorPlaybackState.DELAY || held == null || !vecClose(held.position, Vec3(0f, 0f, 0f))) return@run false
                clock.advance(1)
                m.tick(prePlay)
                if (m.state != DirectorPlaybackState.PLAYING) return@run false
                clock.advance(9000)
                val last = m.tick(prePlay)
                if (m.state != DirectorPlaybackState.END_HOLD || last == null || !vecClose(last.position, Vec3(10f, 0f, 0f))) return@run false
                clock.advance(999)
                m.tick(prePlay)
                if (m.state != DirectorPlaybackState.END_HOLD) return@run false
                clock.advance(1)
                val ret = m.tick(prePlay)
                m.state == DirectorPlaybackState.IDLE && ret != null && vecClose(ret.position, prePlay.position)
            })
        check("u66 director: Escape/stop ends playback and returns the pre-play view",
            run {
                val clock = FakeDirectorClock()
                val m = machine(clock)
                m.setTrack(track())
                m.play(prePlay)
                clock.advance(5000)
                m.tick(prePlay)
                val ret = m.stop()
                m.state == DirectorPlaybackState.IDLE && ret != null && vecClose(ret.position, prePlay.position)
            })
        check("u66 director: Loop restarts with the delay on each loop",
            run {
                val clock = FakeDirectorClock()
                val m = machine(clock)
                m.setTrack(track())
                m.play(prePlay, loop = true)
                clock.advance(2000)
                m.tick(prePlay)
                clock.advance(9000)
                m.tick(prePlay)
                clock.advance(1000)
                m.tick(prePlay)
                m.state == DirectorPlaybackState.DELAY
            })
        check("u66 director: a stop keyframe holds until RESUME, then plays on",
            run {
                val clock = FakeDirectorClock()
                val m = machine(clock)
                m.setTrack(track(stopAt1 = true))
                m.play(prePlay)
                clock.advance(2000)
                m.tick(prePlay)
                clock.advance(3000)
                m.tick(prePlay)
                if (m.state != DirectorPlaybackState.STOP_HOLD) return@run false
                if (!m.resume()) return@run false
                if (m.state != DirectorPlaybackState.PLAYING) return@run false
                clock.advance(6000)
                m.tick(prePlay)
                m.state == DirectorPlaybackState.END_HOLD
            })
        check("u66 director: scrub publishes the sampled view (4.5 s → (5, 11.25, 0)) and clamps to [0, total]",
            run {
                val clock = FakeDirectorClock()
                val m = machine(clock)
                m.setTrack(track())
                val mid = m.scrubTo(4.5, prePlay)
                val pastEnd = m.scrubTo(99.0, prePlay)
                val beforeStart = m.scrubTo(-1.0, prePlay)
                mid != null && vecClose(mid.position, Vec3(5f, 11.25f, 0f)) &&
                    pastEnd != null && vecClose(pastEnd.position, Vec3(10f, 0f, 0f)) &&
                    beforeStart != null && vecClose(beforeStart.position, Vec3(0f, 0f, 0f))
            })
        check("u66 director: teleport / region crossing ends playback and returns the pre-play view",
            run {
                val clock = FakeDirectorClock()
                val m = machine(clock)
                m.setTrack(track())
                m.play(prePlay)
                clock.advance(5000)
                m.tick(prePlay)
                val ret = m.endForTeleport()
                m.state == DirectorPlaybackState.IDLE && ret != null && vecClose(ret.position, prePlay.position)
            })
        check("u66 director: the recorder seam — frame index -1 when idle, T17 12 s at 30 fps = 360 frames (720 at 60)",
            run {
                val clock = FakeDirectorClock()
                val m = machine(clock)
                val idleIndex = m.frameIndexAt(0L, 30)
                m.setTrack(track())
                m.play(prePlay)
                val playing = m.frameIndexAt(6000L, 30)
                idleIndex == -1L && playing == 180L &&
                    DirectorFrameClock.frameIndexAt(12000L, 30) == 360L &&
                    DirectorFrameClock.frameIndexAt(12000L, 60) == 720L &&
                    DirectorFrameClock.presentationTimeMs(360L, 30) == 12000L
            })

        // ---- RLVa gate points (D66.8 — hook, allow-all until U-42) ----
        val denying = object : MacroEnforcement {
            override fun check(action: String): EnforcementDecision =
                if (action.startsWith("director-")) EnforcementDecision.Deny("RLVa restricts the camera") else EnforcementDecision.Allow
        }
        check("u66 director: the gate is checked at play — a denial refuses playback and records the reason",
            run {
                val clock = FakeDirectorClock()
                val m = machine(clock, enforcement = denying)
                m.setTrack(track())
                val refused = !m.play(prePlay)
                refused && m.lastDenial == "RLVa restricts the camera" && m.state == DirectorPlaybackState.IDLE
            })
        check("u66 director: the gate is checked at scrub and lock — denials refuse both",
            run {
                val clock = FakeDirectorClock()
                val m = machine(clock, enforcement = denying)
                m.setTrack(track())
                val scrubRefused = m.scrubTo(4.5, prePlay) == null
                val lockRefused = !m.setLiveLock(DirectorLockTarget(DirectorLockTarget.Kind.AVATAR, avatarId, DirectorJoint.HEAD))
                scrubRefused && lockRefused
            })
        check("u66 director: allow-all today — play/scrub/lock all pass through the hook",
            run {
                val clock = FakeDirectorClock()
                val m = machine(clock)
                m.setTrack(track())
                m.play(prePlay) && m.scrubTo(4.5, prePlay) != null &&
                    m.setLiveLock(DirectorLockTarget(DirectorLockTarget.Kind.AVATAR, avatarId, DirectorJoint.HEAD))
            })

        // ---- Lock (spec §6, T9, D66.4/D66.14) ----
        check("u66 director: T9 lock smoothing — per-frame factor at 60 fps is 0.105160683",
            closeToD(lockSmoothingFactor(1.0 / 60.0), 0.105160683, 1e-9))
        check("u66 director: the lock steers rotation only — the camera never translates with its target (D66.5/D66.4)",
            run {
                val clock = FakeDirectorClock()
                val target = Vec3(0f, 10f, 0f)
                val resolver = object : DirectorLockResolver {
                    override fun resolveTarget(t: DirectorLockTarget): Vec3? = target
                }
                val m = machine(clock, resolver = resolver)
                val locked = track().copy(keyframes = track().keyframes.mapIndexed { i, kf ->
                    if (i == 0) kf.copy(lock = DirectorLockTarget(DirectorLockTarget.Kind.AVATAR, avatarId, DirectorJoint.HEAD)) else kf
                })
                m.setTrack(locked)
                m.play(prePlay)
                clock.advance(2000)
                m.tick(prePlay)
                clock.advance(1000)
                val frame = m.tick(prePlay)
                // At 1 s into segment 0 the path is where the sampler
                // puts it — the lock must not have moved it, only turned
                // it (rotation-only, D66.4): compare against the sampler.
                val sampled = DirectorSampler.sampleAt(locked, 1.0, { target })!!
                frame != null && vecClose(frame.position, sampled.position) &&
                    frame.rotation.rotate(Vec3(1f, 0f, 0f)).y > 0f
            })
        check("u66 director: a missing lock target plays free, never aborts (spec §6.3)",
            run {
                val clock = FakeDirectorClock()
                val m = machine(clock) // the null resolver: every target is gone
                val locked = track().copy(keyframes = track().keyframes.mapIndexed { i, kf ->
                    if (i == 0) kf.copy(lock = DirectorLockTarget(DirectorLockTarget.Kind.AVATAR, avatarId, DirectorJoint.HEAD)) else kf
                })
                m.setTrack(locked)
                m.play(prePlay)
                clock.advance(2000)
                m.tick(prePlay)
                clock.advance(1000)
                val frame = m.tick(prePlay)
                // tick() returns a CameraState, which carries no lock —
                // the observable "plays free" is the frame sitting on
                // the free sampler position (no lock deflection) while
                // the machine keeps PLAYING (spec §6.3).
                val free = DirectorSampler.sampleAt(locked, 1.0)!!
                frame != null && vecClose(frame.position, free.position) && m.state == DirectorPlaybackState.PLAYING
            })
        check("u66 director: lock well-formedness — an avatar needs a joint, an object carries none",
            DirectorLockTarget(DirectorLockTarget.Kind.AVATAR, avatarId, DirectorJoint.HEAD).isWellFormed() &&
                !DirectorLockTarget(DirectorLockTarget.Kind.AVATAR, avatarId, null).isWellFormed() &&
                DirectorLockTarget(DirectorLockTarget.Kind.OBJECT, avatarId, null).isWellFormed() &&
                !DirectorLockTarget(DirectorLockTarget.Kind.OBJECT, avatarId, DirectorJoint.HEAD).isWellFormed())

        // ---- Roll (D66.15, T12) + capture spec (D66.16) ----
        check("u66 director: T12 roll 15° about the view axis — quaternion (x, w) = (0.130526192, 0.991444861)",
            run {
                val q = rollQuaternion((15.0 * PI / 180.0).toFloat())
                closeToD(q.x.toDouble(), 0.130526192, 1e-6) && closeToD(q.y.toDouble(), 0.0, 1e-6) &&
                    closeToD(q.z.toDouble(), 0.0, 1e-6) && closeToD(q.w.toDouble(), 0.991444861, 1e-6)
            })
        check("u66 director: lookAt with roll keeps the forward direction and round-trips the roll",
            run {
                val eye = Vec3(0f, 0f, 0f)
                val target = Vec3(10f, 0f, 0f)
                val q = CameraState.lookAt(eye, target, (15.0 * PI / 180.0).toFloat())
                val forward = q.rotate(Vec3(1f, 0f, 0f))
                vecClose(forward, Vec3(1f, 0f, 0f)) && closeToD(rollOf(q).toDouble(), 15.0 * PI / 180.0, 1e-6)
            })
        check("u66 director: capture shares the U-65 CmdLine pos|focus|roll spec and parses back",
            run {
                val state = CameraState(Vec3(0f, 0f, 30f), CameraState.lookAt(Vec3(0f, 0f, 30f), Vec3(10f, 0f, 30f)), Vec3(10f, 0f, 30f), 1.0471975f, CameraMode.Flycam)
                val spec = captureCameraSpec(state, 10f)
                val parsed = CmdLine.parseCameraSpec(spec)
                val rebuilt = parsed?.let { DirectorKeyframe.fromCameraSpec(it, 0.0) }
                parsed != null && vecClose(Vec3(parsed.position.first, parsed.position.second, parsed.position.third), Vec3(0f, 0f, 30f)) &&
                    rebuilt != null && vecClose(rebuilt.position, Vec3(0f, 0f, 30f)) &&
                    vecClose(rebuilt.rotation.rotate(Vec3(1f, 0f, 0f)), Vec3(1f, 0f, 0f))
            })

        // ---- Orbit (pure core math) ----
        check("u66 director: orbit/dolly/pan — azimuth moves, distance clamps at 0.1 m, pan moves the focus, mode Orbit",
            run {
                val c = OrbitController(OrbitState(Vec3(0f, 0f, 0f), 0f, 0f, 10f))
                c.orbit((PI / 2).toFloat(), 0f)
                c.dolly(-20f)
                val dollyClamped = closeToF(c.state.distanceMeters, 0.1f)
                val azimuthMoved = closeToF(c.state.azimuthRadians, (PI / 2).toFloat())
                val before = c.state.focus
                c.pan(1f, 0f)
                val panned = !vecClose(c.state.focus, before)
                val st = c.cameraState()
                dollyClamped && azimuthMoved && panned && st.mode == CameraMode.Orbit && vecClose(st.focus, c.state.focus)
            })
        check("u66 director: orbit fromCameraState round-trips focus + distance",
            run {
                val st = CameraState(Vec3(10f, 0f, 0f), CameraState.lookAt(Vec3(10f, 0f, 0f), Vec3(0f, 0f, 0f)), Vec3(0f, 0f, 0f), 1.0471975f, CameraMode.Orbit)
                val orbit = OrbitController.fromCameraState(st)
                vecClose(orbit.focus, Vec3(0f, 0f, 0f)) && closeToF(orbit.distanceMeters, 10f) && closeToF(orbit.azimuthRadians, 0f)
            })

        // ---- Persistence (D66.5) + per-account store (spec §11) ----
        val lockedTrack = track().copy(
            name = "Test Track",
            keyframes = track().keyframes.mapIndexed { i, kf ->
                if (i == 1) kf.copy(lock = DirectorLockTarget(DirectorLockTarget.Kind.AVATAR, avatarId, DirectorJoint.HEAD)) else kf
            },
        )
        check("u66 director: persistence round-trips through LLSD XML (name, keyframes, lock, format, lens, isolation)",
            run {
                val xml = Llsd.toXml(DirectorPersistence.saveTrack(lockedTrack))
                val record = Llsd.parseXml(xml) as? Map<String, Any?>
                val loaded = record?.let { DirectorPersistence.loadTrack(it) }
                loaded != null && loaded.name == "Test Track" && loaded.keyframes.size == 4 &&
                    loaded.keyframes[1].lock?.joint == DirectorJoint.HEAD &&
                    loaded.format == DirectorFormat.SIXTEEN_NINE && loaded.isolation.keyColor == "#00FF00" &&
                    vecClose(loaded.keyframes[2].position, Vec3(10f, 10f, 0f))
            })
        check("u66 director: corrupt records fail safe to null — wrong format, version 2, bad lock, unknown enum",
            run {
                val base = DirectorPersistence.saveTrack(lockedTrack).toMutableMap()
                val wrongFormat = DirectorPersistence.loadTrack(base + ("format" to "linkpoint-pose")) == null
                val version2 = DirectorPersistence.loadTrack(base + ("version" to 2)) == null
                val badLock = run {
                    val kf0 = (base["keyframes"] as List<Map<String, Any?>>)[0].toMutableMap()
                    kf0["lock"] = mapOf("kind" to "avatar", "id" to avatarId.toString())
                    val kfs = (base["keyframes"] as List<Map<String, Any?>>).toMutableList()
                    kfs[0] = kf0
                    DirectorPersistence.loadTrack(base + ("keyframes" to kfs)) == null
                }
                val badEnum = DirectorPersistence.loadTrack(base + ("curve" to "bezier")) == null
                wrongFormat && version2 && badLock && badEnum
            })
        check("u66 director: per-account isolation — blank username folds to agni-unknown; two accounts get different files",
            run {
                val slugBlank = languagePreferenceSlug("agni", "")
                val dir = File(System.getProperty("java.io.tmpdir"), "director-selftest-${System.nanoTime()}")
                dir.mkdirs()
                try {
                    val ok1 = DirectorTrackStore.saveTrack(lockedTrack, "agni", "Test Resident", dir)
                    val ok2 = DirectorTrackStore.saveTrack(lockedTrack.copy(name = "Other"), "agni", "Second Resident", dir)
                    val listed = DirectorTrackStore.listTracks("agni", "Test Resident", dir)
                    val loaded = DirectorTrackStore.loadTrack("Test Track", "agni", "Test Resident", dir)
                    val otherListed = DirectorTrackStore.listTracks("agni", "Second Resident", dir)
                    val deleted = DirectorTrackStore.deleteTrack("Test Track", "agni", "Test Resident", dir)
                    val afterDelete = DirectorTrackStore.listTracks("agni", "Test Resident", dir)
                    slugBlank == "agni-unknown" && ok1 && ok2 && listed == listOf("Test Track") &&
                        loaded?.name == "Test Track" && otherListed == listOf("Other") &&
                        deleted && afterDelete.isEmpty()
                } finally {
                    dir.deleteRecursively()
                }
            })
        check("u66 director: a corrupt track file fails safe to null and is left alone (never deleted, never repaired)",
            run {
                val dir = File(System.getProperty("java.io.tmpdir"), "director-selftest-corrupt-${System.nanoTime()}")
                dir.mkdirs()
                try {
                    val file = DirectorTrackStore.trackFile("Broken", "agni", "Test Resident", dir)
                    file.parentFile.mkdirs()
                    file.writeText("this is not LLSD at all {{{")
                    val loaded = DirectorTrackStore.loadTrack("Broken", "agni", "Test Resident", dir)
                    loaded == null && file.exists()
                } finally {
                    dir.deleteRecursively()
                }
            })
        check("u66 director: saving refuses a blank name and an invalid track — nothing is written",
            run {
                val dir = File(System.getProperty("java.io.tmpdir"), "director-selftest-refuse-${System.nanoTime()}")
                dir.mkdirs()
                try {
                    val blankRefused = !DirectorTrackStore.saveTrack(track(name = ""), "agni", "Test Resident", dir)
                    // The bad duration must sit on a NON-last keyframe:
                    // validate() never checks the last keyframe's duration
                    // (no following segment), so a 2-keyframe track with
                    // the bad duration last is valid and saves fine.
                    val invalid = track().copy(keyframes = listOf(kf(0.0, 0f, 0f), kf(3.0, 0f, 10f, duration = 5.0), kf(6.0, 10f, 10f)))
                    val invalidRefused = !DirectorTrackStore.saveTrack(invalid, "agni", "Test Resident", dir)
                    blankRefused && invalidRefused && DirectorTrackStore.listTracks("agni", "Test Resident", dir).isEmpty()
                } finally {
                    dir.deleteRecursively()
                }
            })

        // ---- Format bars (spec §7, T6) ----
        check("u66 director: T6 format bars at 1920×1080 — 16:9 none; 1.85:1 21.1; 2:1 60.0; 2.39:1 138.3; 4:3 240; 1:1 420; 9:16 656.25",
            run {
                fun bars(f: DirectorFormat) = formatBars(f, 1920.0, 1080.0).barPx
                closeToD(bars(DirectorFormat.SIXTEEN_NINE), 0.0, 0.05) &&
                    closeToD(bars(DirectorFormat.ONE_EIGHT_FIVE), 21.1, 0.05) &&
                    closeToD(bars(DirectorFormat.TWO_ONE), 60.0, 0.05) &&
                    closeToD(bars(DirectorFormat.TWO_THREE_NINE), 138.3, 0.05) &&
                    closeToD(bars(DirectorFormat.FOUR_THREE), 240.0, 0.05) &&
                    closeToD(bars(DirectorFormat.ONE_ONE), 420.0, 0.05) &&
                    closeToD(bars(DirectorFormat.NINE_SIXTEEN), 656.25, 0.05)
            })
        check("u66 director: the M2 format label is computed text, never a drawn overlay",
            formatBarsLabel(DirectorFormat.TWO_THREE_NINE, 1920, 1080) == "2.39:1 — BARS 138 px TOP/BOTTOM AT 1920×1080")

        // ---- Undo/redo (spec §11, T13) ----
        check("u66 director: T13 undo cap 100 — after 101 edits the stack holds edits 2..101 (pre-edit states E1..E100)",
            run {
                val h = DirectorHistory()
                var current = track(name = "E0")
                for (i in 1..101) {
                    h.push(current)
                    current = track(name = "E$i")
                }
                val capped = h.undoSize == 100
                val undone = h.undo(current)
                capped && undone?.name == "E100" && h.undoSize == 99 && h.redoSize == 1
            })
        check("u66 director: redo restores the undone edit; a new edit clears the redo stack",
            run {
                val h = DirectorHistory()
                val a = track(name = "A")
                val b = track(name = "B")
                h.push(a)
                val undone = h.undo(b)
                val redone = h.redo(a)
                h.push(a)
                undone?.name == "A" && redone?.name == "B" && h.redoSize == 0
            })

        // ---- Recorder seam (spec §10) ----
        check("u66 director: ffmpeg resolution — a configured file that exists resolves; a missing one does not (never executed)",
            run {
                val dir = File(System.getProperty("java.io.tmpdir"), "director-selftest-ffmpeg-${System.nanoTime()}")
                dir.mkdirs()
                try {
                    val fake = File(dir, ffmpegBinaryName())
                    fake.writeText("not a real ffmpeg")
                    resolveFfmpeg(fake.path) == fake && resolveFfmpeg(File(dir, "nope").path) == null
                } finally {
                    dir.deleteRecursively()
                }
            })
        check("u66 director: the record destination is the proposed <Videos>/Linkpoint Viewer (O-U66-1, not decided)",
            directorRecordDestination().path.endsWith("Linkpoint Viewer"))
    }

    /**
     * HUD attachment checks (HUD contract §§1–7; HUD-PC-SPEC §6).
     * Everything here is pure: point decode, display state, bounds +
     * fit math, touch conversion, the separation filter, and the
     * settings toggle round-trip. The overlay pass itself needs a GL
     * context and the picker is stubbed (HudPicker returns null), so
     * neither is exercised — and no touch is ever sent from a test.
     */
    private fun runHudChecks() {
        fun closeToF(a: Float, b: Float, eps: Float = 0.001f) = abs(a - b) < eps
        fun vecClose(a: Vec3, b: Vec3, eps: Float = 0.001f) =
            closeToF(a.x, b.x, eps) && closeToF(a.y, b.y, eps) && closeToF(a.z, b.z, eps)

        // ---- §1: nibble-swap decode + classification ----
        check("hud: state byte decode pairs 31<->0xF1, 35<->0x32, 38<->0x62, 55<->0x73, 0<->0",
            Hud.decodeAttachPoint(0xF1) == 31 && Hud.decodeAttachPoint(0x32) == 35 &&
                Hud.decodeAttachPoint(0x62) == 38 && Hud.decodeAttachPoint(0x73) == 55 &&
                Hud.decodeAttachPoint(0) == 0)
        check("hud: decoded points 31..38 are HUD points, 30/39 are not",
            (31..38).all { Hud.pointFromState(Hud.decodeAttachPoint(it))?.isHud == true } &&
                Hud.pointFromState(Hud.decodeAttachPoint(30))?.isHud == false &&
                Hud.pointFromState(Hud.decodeAttachPoint(39))?.isHud == false &&
                AttachmentPoint.HudCenter.isHud && !AttachmentPoint.Chest.isHud)
        check("hud: point default positions — 32 Top Right (0,-0.5,+0.5), 35 Center origin",
            vecClose(Hud.hudPointPosition(AttachmentPoint.HudTopRight), Vec3(0f, -0.5f, 0.5f)) &&
                vecClose(Hud.hudPointPosition(AttachmentPoint.HudCenter), Vec3.ZERO) &&
                vecClose(Hud.hudPointPosition(AttachmentPoint.HudBottomLeft), Vec3(0f, 0.5f, -0.5f)))

        // ---- §3: display state ----
        val display = HudDisplayState()
        display.offsetX = 0.3f; display.offsetY = -0.2f; display.setScale(1.5f)
        display.select(42L)
        check("hud: select() resets pan offsets to 0 and scale to 1.0",
            display.selectedRootLocalId == 42L && display.offsetX == 0f && display.offsetY == 0f && display.scale == 1f)
        check("hud: zoom clamp pins scale to [0.4, 1.9]",
            HudDisplayState.clampScale(0.1f) == 0.4f && HudDisplayState.clampScale(3f) == 1.9f &&
                HudDisplayState.clampScale(1.2f) == 1.2f)
        display.setScale(99f)
        check("hud: setScale applies the clamp", display.scale == 1.9f)
        display.clear()
        check("hud: clear() drops the selection and resets pan/zoom",
            display.selectedRootLocalId == null && display.offsetX == 0f && display.scale == 1f)
        check("hud: '#'-prefixed names are hidden from the selectable list",
            Hud.selectableHuds(
                listOf(Hud.HudCandidate(1L, "#hidden"), Hud.HudCandidate(2L, "Shown"), Hud.HudCandidate(3L, "")),
            ).map { it.rootLocalId } == listOf(2L, 3L))
        check("hud: one selectable candidate auto-selects; several or only-hidden do not",
            Hud.autoSelect(listOf(Hud.HudCandidate(7L, "Only"))) == 7L &&
                Hud.autoSelect(listOf(Hud.HudCandidate(7L, "A"), Hud.HudCandidate(8L, "B"))) == null &&
                Hud.autoSelect(listOf(Hud.HudCandidate(7L, "#only"))) == null)

        // ---- §5: bounds + fit ----
        // One prim at the origin, scale (0.5, 0.5, 1.0): bounds
        // y in [-0.25, 0.25], z in [-0.5, 0.5] — the contract vector.
        val rootPrim = SimObject(localId = 10L, parentId = 0L, scale = Vec3(0.5f, 0.5f, 1.0f))
        val bounds = Hud.linksetBounds(listOf(rootPrim))!!
        check("hud: linkset bounds of the contract prim are y [-0.25,0.25], z [-0.5,0.5]",
            vecClose(bounds.min, Vec3(-0.25f, -0.25f, -0.5f)) && vecClose(bounds.max, Vec3(0.25f, 0.25f, 0.5f)))
        check("hud: fit size = max(extentY, extentZ) = 1.0", closeToF(bounds.size, 1.0f))
        val fitState = HudDisplayState().apply { select(10L) }
        val fit = Hud.fit(bounds, fitState)
        check("hud: at scale 1 and zero offsets the bounds centre lands at screen (0, 0)",
            vecClose(fit.toScreen(Vec3(bounds.min.x, bounds.centreY, bounds.centreZ)), Vec3(0f, 0f, 0f)) &&
                run {
                    val c = fit.toScreen(Vec3(0f, bounds.centreY, bounds.centreZ))
                    closeToF(c.x, 0f) && closeToF(c.y, 0f)
                })
        // At userScale 1 the largest dimension spans exactly 1.0 view
        // units — half the visible height of the ±1 ortho view. (The
        // HUD contract §5's test-vector sentence says the z-extent
        // "spans the full NDC height [-1, +1]"; that sentence conflicts
        // with the contract's own formula — s = userScale / size over
        // FULL extents — and with the landed Android reference
        // implementation, whose HudLayout KDoc + HudTest pin "half the
        // visible height". The formula and the reference win.)
        check("hud: z-extent spans 1.0 view units ([-0.5, +0.5] on screen) at scale 1",
            closeToF(fit.toScreen(Vec3(0f, 0f, -0.5f)).y, -0.5f) && closeToF(fit.toScreen(Vec3(0f, 0f, 0.5f)).y, 0.5f))
        // x (depth) is NOT scaled: at a higher userScale the screen
        // depth of a point depends only on (x - min.x), never on s,
        // while y/z scale by s (translate-then-scale, Lumiya's order).
        val fit2State = HudDisplayState().apply { select(10L); setScale(1.5f) }
        val fit2 = Hud.fit(bounds, fit2State)
        check("hud: fit scales y/z only — x extent is unchanged at userScale 1.5",
            closeToF(fit2.scaleYZ, 1.5f) &&
                closeToF(fit2.toScreen(Vec3(0.25f, 0f, 0f)).z, fit.toScreen(Vec3(0.25f, 0f, 0f)).z) &&
                closeToF(fit2.toScreen(Vec3(0f, 0.25f, 0f)).x, -0.375f))
        check("hud: model matrix agrees with the fit's point mapping",
            vecClose(
                fit.modelMatrix().transform(Vec3(0f, 0f, 0.5f)),
                fit.toScreen(Vec3(0f, 0f, 0.5f)),
            ) && vecClose(
                fit2.modelMatrix().transform(Vec3(0.1f, -0.2f, 0.3f)),
                fit2.toScreen(Vec3(0.1f, -0.2f, 0.3f)),
            ))
        check("hud: pan offsets feed the translate — offsetX moves local Y, offsetY moves local Z",
            run {
                val st = HudDisplayState().apply { select(10L); offsetX = 0.1f; offsetY = -0.05f }
                val f = Hud.fit(bounds, st)
                closeToF(f.translate.y, -bounds.centreY + 0.1f) && closeToF(f.translate.z, -bounds.centreZ - 0.05f)
            })
        // Bounds walk: a child offset under the root extends the bounds
        // (root transform included, child chain composed).
        val childPrim = SimObject(localId = 11L, parentId = 10L, position = Vec3(0f, 1f, 0f), scale = Vec3(0.5f, 0.5f, 0.5f))
        val bounds2 = Hud.linksetBounds(listOf(rootPrim, childPrim))!!
        check("hud: bounds walk composes the child chain (child at y+1 extends max.y to 1.25)",
            closeToF(bounds2.max.y, 1.25f) && closeToF(bounds2.min.y, -0.25f))

        // ---- §6: touch conversion (contract worked examples) ----
        val (hx1, hy1) = Hud.hudTouch(AttachmentPoint.HudCenter, 1080, 540, 960)
        check("hud: touch — point 35, viewport 1080x1920, centre tap (540,960) -> hx=0, hy=-0.3889",
            closeToF(hx1, 0f, 1e-4f) && closeToF(hy1, -0.3889f, 1e-4f))
        val (hx2, hy2) = Hud.hudTouch(AttachmentPoint.HudTopRight, 1080, 0, 0)
        check("hud: touch — point 32, tap (0,0) -> hx=0.0, hy=1.0 (WIDTH normalizes both axes)",
            closeToF(hx2, 0f, 1e-4f) && closeToF(hy2, 1f, 1e-4f))
        check("hud: picker is stubbed — pick() returns null, so no touch can be fabricated",
            HudPicker.pick(listOf(rootPrim), bounds, fit, 1080, 1920, 540, 960) == null)

        // ---- §7: toggle ----
        check("hud: 'Show HUD Attachments' defaults ON in a fresh AppConfig",
            AppConfig().showHudAttachments)
        check("hud: toggle round-trips through properties (false stays false, absent stays ON)",
            !AppConfig.fromProperties(AppConfig(showHudAttachments = false).toProperties()).showHudAttachments &&
                AppConfig.fromProperties(AppConfig(showHudAttachments = true).toProperties()).showHudAttachments &&
                AppConfig.fromProperties(Properties()).showHudAttachments)

        // ---- §2: separation filter ----
        val avatar = SimObject(localId = 1L, parentId = 0L, pcode = PCode.AVATAR)
        val hudRoot = SimObject(localId = 2L, parentId = 1L)
        val hudChild = SimObject(localId = 3L, parentId = 2L)
        val worldRoot = SimObject(localId = 4L, parentId = 0L)
        val worldChild = SimObject(localId = 5L, parentId = 4L)
        val (world, hud) = Hud.separate(listOf(avatar, hudRoot, hudChild, worldRoot, worldChild), setOf(2L))
        check("hud: separation — HUD root + child leave the world list, world linkset stays",
            world.map { it.localId } == listOf(1L, 4L, 5L) && hud.map { it.localId } == listOf(2L, 3L))
        check("hud: separation with no HUD roots is the identity split",
            Hud.separate(listOf(worldRoot, worldChild), emptySet()).let { (w, h) -> w.size == 2 && h.isEmpty() })
        check("hud: linkset members of root 2 are exactly {2, 3}",
            Hud.linksetMembers(listOf(avatar, hudRoot, hudChild, worldRoot), 2L).map { it.localId } == listOf(2L, 3L))
    }

    /**
     * Script-dialog checks (mirror cycle 37): the wire numbers, the decode
     * + reply builder against the core this bridge actually builds on, and
     * the bridge-side llTextBox semantics (marker, 254-byte cap, answer
     * path). The numbers check is the load-bearing one: the Android trunk
     * landing da6e1b062 used Low 430/431, but the official template says
     * ScriptDialog is Low 190 and ScriptDialogReply Low 191 (430 is
     * LargeGenericMessage, 431 ObjectBypassModUpdate) — these checks pin
     * the bridge's core to the right numbers so that error can never land
     * here. Session-level queue/answer behaviour is the core's (offers
     * list, respondToScriptDialog) and is covered by the core's own
     * OfferSessionTest; the bridge pins only what it owns + what it
     * depends on. No live-socket tests: the wire vectors are built +
     * parsed in-process, exactly like the core's OfferCodecTest.
     */
    private fun runScriptDialogChecks() {
        val obj = Uuid(4000L, 1L)
        val owner = Uuid(4000L, 2L)
        val agent = Uuid(4000L, 3L)
        val sessionId = Uuid(4000L, 4L)
        fun dialogBody(buttons: List<String>, channel: Int = -1234, withOwner: Boolean = false): ByteArray {
            val w = WireWriter().uuid(obj).str1("Object").str1("Owner").str1("Vendor Door")
                .str2("Pick one").s32(channel).uuid(Uuid.ZERO).u8(buttons.size)
            buttons.forEach { w.str1(it) }
            if (withOwner) w.u8(1).uuid(owner)
            return w.toByteArray()
        }
        check("script dialog: the numbers are Low 190 / Low 191 per message_template.msg — NOT the trunk's 430/431 (LargeGenericMessage / ObjectBypassModUpdate)",
            Msg.ScriptDialog == (0xFFFF0000L or 190L).toInt() &&
                Msg.ScriptDialogReply == (0xFFFF0000L or 191L).toInt())
        check("script dialog: a body at Low 430 does NOT decode as a dialog (the trunk's wrong number)",
            Messages.parse((0xFFFF0000L or 430L).toInt(), dialogBody(listOf("Open", "Close"))) !is Incoming.ScriptDialog)
        val parsed = Messages.parse(Msg.ScriptDialog, dialogBody(listOf("Open", "Close"), withOwner = true)) as? Incoming.ScriptDialog
        check("script dialog: decodes Data + Buttons + OwnerData blocks in template order",
            parsed != null && parsed.objectId == obj && parsed.firstName == "Object" &&
                parsed.lastName == "Owner" && parsed.objectName == "Vendor Door" &&
                parsed.message == "Pick one" && parsed.chatChannel == -1234 &&
                parsed.imageId == Uuid.ZERO && parsed.buttons == listOf("Open", "Close") &&
                parsed.ownerId == owner)
        val noOwner = Messages.parse(Msg.ScriptDialog, dialogBody(listOf("OK"))) as? Incoming.ScriptDialog
        check("script dialog: the OwnerData block is optional (older simulators end after the buttons)",
            noOwner != null && noOwner.ownerId == null && noOwner.buttons == listOf("OK"))
        check("script dialog: a truncated body is Unhandled, not a crash",
            Messages.parse(Msg.ScriptDialog, ByteArray(10)) is Incoming.Unhandled)
        val reply = Messages.scriptDialogReply(agent, sessionId, obj, -1234, 1, "Close")
        check("script dialog: the reply builder carries object, channel, index and label, reliable, nothing trailing",
            reply.id == Msg.ScriptDialogReply && reply.reliable && run {
                val r = WireReader(reply.body)
                r.uuid() == agent && r.uuid() == sessionId && r.uuid() == obj &&
                    r.s32() == -1234 && r.s32() == 1 && r.str1() == "Close" && r.remaining == 0
            })
        check("script dialog: the marker makes it a text box and is not a choice",
            ScriptDialogs.isTextBox(listOf(ScriptDialogs.TEXT_BOX_MARKER)) &&
                ScriptDialogs.textBoxIndex(listOf(ScriptDialogs.TEXT_BOX_MARKER)) == 0 &&
                ScriptDialogs.visibleButtons(listOf(ScriptDialogs.TEXT_BOX_MARKER)).isEmpty())
        check("script dialog: a plain dialog is not a text box and keeps its buttons in wire order",
            !ScriptDialogs.isTextBox(listOf("A", "B")) &&
                ScriptDialogs.textBoxIndex(listOf("A", "B")) == -1 &&
                ScriptDialogs.visibleButtons(listOf("A", "B")) == listOf("A", "B"))
        check("script dialog: a marker among buttons hides only the marker (index 1) and keeps the rest",
            ScriptDialogs.textBoxIndex(listOf("A", ScriptDialogs.TEXT_BOX_MARKER, "B")) == 1 &&
                ScriptDialogs.visibleButtons(listOf("A", ScriptDialogs.TEXT_BOX_MARKER, "B")) == listOf("A", "B"))
        check("script dialog: a visible choice maps back to its wire index across the marker",
            ScriptDialogs.wireIndex(listOf("A", ScriptDialogs.TEXT_BOX_MARKER, "B"), 0) == 0 &&
                ScriptDialogs.wireIndex(listOf("A", ScriptDialogs.TEXT_BOX_MARKER, "B"), 1) == 2 &&
                ScriptDialogs.wireIndex(listOf("A", "B"), 1) == 1 &&
                ScriptDialogs.wireIndex(listOf("A", "B"), 2) == -1)
        check("script dialog: empty text is not an answer; 254 UTF-8 bytes pass, 255 fail",
            ScriptDialogs.validateTextReply("") is ScriptDialogs.TextReplyValidation.Empty &&
                ScriptDialogs.validateTextReply("x".repeat(254)) is ScriptDialogs.TextReplyValidation.Valid &&
                (ScriptDialogs.validateTextReply("x".repeat(255)) as? ScriptDialogs.TextReplyValidation.TooLong)?.bytes == 255)
        check("script dialog: the cap counts UTF-8 bytes, not characters (127 × 'é' = 254 bytes passes, 128 × 'é' = 256 fails)",
            ScriptDialogs.validateTextReply("é".repeat(127)) is ScriptDialogs.TextReplyValidation.Valid &&
                (ScriptDialogs.validateTextReply("é".repeat(128)) as? ScriptDialogs.TextReplyValidation.TooLong)?.bytes == 256)
        val offer = PendingOffer.ScriptDialog(
            Uuid(4000L, 9L), owner, "Vendor Door", "Sign it", obj, owner, -9,
            listOf(ScriptDialogs.TEXT_BOX_MARKER),
        )
        val textOffer = ScriptDialogs.textReplyOffer(offer, "Kilroy was here")
        check("script dialog: the text-box answer offer keeps the dialog's identity and carries the typed text as its only button",
            textOffer.id == offer.id && textOffer.objectId == obj && textOffer.chatChannel == -9 &&
                textOffer.buttons == listOf("Kilroy was here"))
    }

    /**
     * PBR water-glint checks (mirror cycle 37, E-4 remainder): the CPU
     * side of the GGX `pbrPunctual` port, re-pinned from the trunk's
     * `WaterGlintTest` (its expected values are hand-computed and
     * cross-checked against an independent Python implementation of the
     * same formulas), plus the shader-side hooks for the glint term and
     * the underwater surface variant in `SceneRenderer.LIT_FRAGMENT`.
     * The probe-lod vector uses the trunk's 7-level cubemap; the bridge
     * has no reflection cubemap yet, so the lod is computed but has no
     * sampler to feed — see WaterGlint.kt.
     */
    private fun runWaterGlintChecks() {
        fun closeToD(a: Double, b: Double, eps: Double = 0.002) = abs(a - b) < eps
        fun closeArr(a: DoubleArray, b: DoubleArray, eps: Double = 0.002) =
            a.size == b.size && a.indices.all { closeToD(a[it], b[it], eps) }
        check("water glint: roughness is twice the blurMultiplier (default water 0.04 → 0.08)",
            WaterGlint.glintRoughness(0.04) == 0.08 && WaterGlint.glintRoughness(0.0) == 0.0 &&
                WaterGlint.glintRoughness(0.5) == 1.0)
        check("water glint: roughness clamps negative and above-one settings into [0, 1]",
            WaterGlint.glintRoughness(-1.0) == 0.0 && WaterGlint.glintRoughness(0.6) == 1.0 &&
                WaterGlint.glintRoughness(2.0) == 1.0)
        check("water glint: probe lod is roughness × (levels − 1) (0.08 × 6 = 0.48 on the trunk's 7-level cubemap)",
            closeToD(WaterGlint.probeLod(0.08, 7), 0.48, 1e-12) && WaterGlint.probeLod(0.0, 7) == 0.0 &&
                WaterGlint.probeLod(1.0, 7) == 6.0 && WaterGlint.probeLod(0.5, 1) == 0.0)
        val sun = doubleArrayOf(0.7342, 0.7815, 0.8999)
        check("water glint: WATER_SPECULAR is the scaled light colour — 1.5× overhead, 7.5× at the horizon",
            closeArr(WaterGlint.waterSpecular(sun, doubleArrayOf(0.0, 0.0, 1.0)), doubleArrayOf(0.78672, 0.83740, 0.96427), 1e-4) &&
                closeArr(WaterGlint.waterSpecular(sun, doubleArrayOf(1.0, 0.0, 0.0)), doubleArrayOf(3.93360, 4.18702, 4.82137), 1e-4))
        check("water glint: zero light stays zero (no normalisation of a zero colour)",
            WaterGlint.waterSpecular(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0)).contentEquals(doubleArrayOf(0.0, 0.0, 0.0)))
        check("water glint: the punctual normal flattens with distance at grazing (factor 2 at 64 m)",
            closeArr(WaterGlint.punctualNormal(doubleArrayOf(0.6, 0.0, 0.8), 64.0, 0.0), doubleArrayOf(0.20953, 0.0, 0.97780), 1e-4))
        check("water glint: the punctual normal is unchanged overhead (vdu = 1, no flattening)",
            WaterGlint.punctualNormal(doubleArrayOf(0.6, 0.0, 0.8), 10.0, 1.0).contentEquals(doubleArrayOf(0.6, 0.0, 0.8)))
        val smooth = WaterGlint.pbrPunctualSpec(
            doubleArrayOf(1.0, 1.0, 1.0), 0.08,
            doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, 1.0))
        check("water glint: GGX overhead, smooth white — the peak (spec 1942.8094, nl 1.0)",
            smooth.nl == 1.0 && closeArr(smooth.spec, doubleArrayOf(1942.8094, 1942.8094, 1942.8094), 0.01))
        val rough = WaterGlint.pbrPunctualSpec(
            doubleArrayOf(0.5, 0.5, 0.5), 1.0,
            doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, 1.0))
        check("water glint: GGX overhead, fully rough mid-grey (D = 1/pi, F = 0.5, G = 1)",
            rough.nl == 1.0 && closeArr(rough.spec, doubleArrayOf(0.039789, 0.039789, 0.039789), 1e-6))
        val angled = WaterGlint.pbrPunctualSpec(
            doubleArrayOf(0.8, 0.7, 0.6), 0.08,
            doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.5, 0.0, 0.8660254), doubleArrayOf(0.0, 0.0, 1.0))
        check("water glint: GGX 30° off-normal — far off-peak, lobe pinned",
            angled.nl == 1.0 && closeArr(angled.spec, doubleArrayOf(0.000670, 0.000586, 0.000503), 1e-6))
        val floored = WaterGlint.pbrPunctualSpec(
            doubleArrayOf(1.0, 1.0, 1.0), 0.0,
            doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, 1.0))
        val atFloor = WaterGlint.pbrPunctualSpec(
            doubleArrayOf(1.0, 1.0, 1.0), 8.0 / 255.0,
            doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, 1.0))
        check("water glint: the 8/255 roughness floor applies (roughness 0.0 == roughness 8/255)",
            floored.spec.contentEquals(atFloor.spec))
        val glintRenderer = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        check("water glint: the lit shader declares the glint / underwater-variant uniforms",
            glintRenderer.litShaderHasWaterGlintUniforms())
        check("water glint: the lit shader carries the GGX term (one definition, one gated call, punctual clamped to 10; no Blinn-Phong pow-220)",
            glintRenderer.litShaderHasWaterGlintTerm())
        check("water glint: the lit shader carries the underwater surface variant (refracted fog colour + water fog + fog-density opacity + fragAlpha)",
            glintRenderer.litShaderHasWaterUnderwaterVariant())
    }

    /**
     * Killer Frost water prims — render decision (mirror cycle 85, Android
     * WaterPrimRenderTest + WaterPrimTest). Fixture (Android parity): scale
     * (2, 4, 1), position (10, 20, 30), identity rotation, PrimParams()
     * defaults, mesh = PrimVolume.build(params) detail 24; idA as below;
     * EEP = Env.DEFAULT_WATER. Tolerance 1e-4 unless stated. Feed detail
     * is 16 (SceneRenderer's own prim-mesh detail); the V5 goldens are
     * verified at 24, 8 and 16 (D-W5).
     */
    private fun runWaterPrimRenderChecks() {
        fun closeF(a: Float, b: Float, eps: Float = 1e-4f) = abs(a - b) < eps
        fun closeArrF(a: FloatArray, b: FloatArray, eps: Float = 1e-4f) =
            a.size == b.size && a.indices.all { closeF(a[it], b[it], eps) }
        val idA = Uuid.fromString("11111111-2222-3333-4444-555555555555")
        val idB = Uuid.fromString("22222222-3333-4444-5555-666666666666")
        val eep = Env.DEFAULT_WATER
        fun boxObj(
            scale: Vec3 = Vec3(2f, 4f, 1f),
            rotation: Quat = Quat.IDENTITY,
            params: PrimParams = PrimParams(),
        ) = SimObject(
            localId = 1, fullId = idA, scale = scale,
            position = Vec3(10f, 20f, 30f), rotation = rotation, params = params,
        )
        val mesh24 = PrimVolume.build(PrimParams())
        val obj = boxObj()

        // ---- render decision (V1–V13) ----
        check("water prim V1: default PrimParams() is an untortured box",
            WaterPrimRender.isUntorturedBox(PrimParams()))
        check("water prim V2: twist / taper / hollow / round profile / circle path are all tortured",
            !WaterPrimRender.isUntorturedBox(PrimParams(twist = 0.5f)) &&
                !WaterPrimRender.isUntorturedBox(PrimParams(taperX = 0.5f)) &&
                !WaterPrimRender.isUntorturedBox(PrimParams(profileHollow = 0.5f)) &&
                !WaterPrimRender.isUntorturedBox(PrimParams(profileCurve = 0)) &&
                !WaterPrimRender.isUntorturedBox(PrimParams(pathCurve = 0x20)))
        check("water prim V3: identity and 45° yaw are yaw-only; x/y-tilted quats are not",
            WaterPrimRender.isYawOnly(Quat.IDENTITY) &&
                WaterPrimRender.isYawOnly(Quat.aroundZ((kotlin.math.PI / 4).toFloat())) &&
                !WaterPrimRender.isYawOnly(Quat(0.1f, 0f, 0f, 0.995f)) &&
                !WaterPrimRender.isYawOnly(Quat(0f, 0.1f, 0f, 0.995f)))
        check("water prim V4: the box surface is the top face only",
            WaterPrimRender.surfaceFaceIndices(mesh24, obj.scale) == listOf(0))
        val plan5 = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh24, eep)
        check("water prim V5: empty description → Water, surface [0], level 30.5, finite box [9, 18, 29.5, 11, 22, 30.5], not flexible",
            plan5 is WaterPrimRender.Plan.Water && plan5.surfaceFaceIndices == listOf(0) &&
                closeF(plan5.waterLevel, 30.5f) && plan5.isFiniteBox &&
                plan5.boxBounds?.let { closeArrF(it, floatArrayOf(9f, 18f, 29.5f, 11f, 22f, 30.5f)) } == true &&
                !plan5.isFlexible)
        val yawObj = boxObj(rotation = Quat.aroundZ((kotlin.math.PI / 4).toFloat()))
        val plan6 = WaterPrimRender.planFor(yawObj, WaterPrim.parseDescription(""), mesh24, eep)
        val diag = (3.0 / kotlin.math.sqrt(2.0)).toFloat()
        check("water prim V6: 45° yaw stays finite with the same level; bounds widen to 10 ± 3/√2",
            plan6 is WaterPrimRender.Plan.Water && closeF(plan6.waterLevel, 30.5f) && plan6.isFiniteBox &&
                plan6.boxBounds?.let {
                    closeF(it[0], 10f - diag) && closeF(it[3], 10f + diag) &&
                        closeF(it[1], 20f - diag) && closeF(it[4], 20f + diag) &&
                        closeF(it[2], 29.5f) && closeF(it[5], 30.5f)
                } == true)
        val pitchObj = boxObj(rotation = Quat(0.25881905f, 0f, 0f, 0.9659258f))
        val plan7 = WaterPrimRender.planFor(pitchObj, WaterPrim.parseDescription(""), mesh24, eep)
        check("water prim V7: 30° pitch about X is still water with surface [0], but not finite (no box bounds)",
            plan7 is WaterPrimRender.Plan.Water && plan7.surfaceFaceIndices == listOf(0) &&
                !plan7.isFiniteBox && plan7.boxBounds == null)
        val cylObj = boxObj(params = PrimParams(profileCurve = 0))
        val cylMesh = PrimVolume.build(PrimParams(profileCurve = 0))
        val plan8 = WaterPrimRender.planFor(cylObj, WaterPrim.parseDescription(""), cylMesh, eep)
        check("water prim V8: cylinder surface is the top face only, level 30.5, not a finite box",
            WaterPrimRender.surfaceFaceIndices(cylMesh, cylObj.scale) == listOf(0) &&
                plan8 is WaterPrimRender.Plan.Water && closeF(plan8.waterLevel, 30.5f) && !plan8.isFiniteBox)
        val flatObj = boxObj(scale = Vec3(20f, 20f, 0.1f))
        val plan9 = WaterPrimRender.planFor(flatObj, WaterPrim.parseDescription(""), mesh24, eep)
        check("water prim V9: flat wide box keeps the top face (inverse-transpose), level 30.05",
            WaterPrimRender.surfaceFaceIndices(mesh24, flatObj.scale) == listOf(0) &&
                plan9 is WaterPrimRender.Plan.Water && closeF(plan9.waterLevel, 30.05f))
        check("water prim V10: \"d xp k2.5\" → Displacer(PRIMS, 2.5)",
            WaterPrimRender.planFor(obj, WaterPrim.parseDescription("d xp k2.5"), mesh24, eep) ==
                WaterPrimRender.Plan.Displacer(DisplacerCut.PRIMS, 2.5f))
        check("water prim V11: bare \"d\" → Displacer(BOTH, null)",
            WaterPrimRender.planFor(obj, WaterPrim.parseDescription("d"), mesh24, eep) ==
                WaterPrimRender.Plan.Displacer(DisplacerCut.BOTH, null))
        val plan12 = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh24, eep)
        check("water prim V12: empty description falls back to EEP (white, clarity 0.05, default normal map)",
            plan12 is WaterPrimRender.Plan.Water &&
                plan12.params.colour == WaterRgb(1f, 1f, 1f) &&
                plan12.params.clarity == 0.05f &&
                closeF(plan12.params.fogModifier, eep.fogMod.toFloat()) &&
                closeF(plan12.params.fresnelScale, eep.fresnelScale.toFloat()) &&
                closeF(plan12.params.fresnelOffset, eep.fresnelOffset.toFloat()) &&
                closeF(plan12.params.refractionAbove, eep.scaleAbove.toFloat()) &&
                closeF(plan12.params.refractionBelow, eep.scaleBelow.toFloat()) &&
                closeF(plan12.params.blurMultiplier, eep.blurMultiplier.toFloat()) &&
                plan12.params.normalMapId == WaterPrim.DEFAULT_NORMAL_MAP &&
                closeF(plan12.params.waveletNormalScale[0], eep.normalScale[0].toFloat()) &&
                closeF(plan12.params.largeWaveDirection[0], eep.wave1Direction[0].toFloat()) &&
                closeF(plan12.params.smallWaveDirection[0], eep.wave2Direction[0].toFloat()) &&
                plan12.params.refractionMode == null && plan12.params.windSpeed == null)
        val plan13 = WaterPrimRender.planFor(
            obj, WaterPrim.parseDescription("w0.5,-0.3 v1.2,0.8 a0.04 b0.2 C1.5 Ri D2.5"), mesh24, eep,
        )
        check("water prim V13: description overrides EEP (waves, refraction, caustics, IOR, depth)",
            plan13 is WaterPrimRender.Plan.Water &&
                closeArrF(plan13.params.largeWaveDirection, floatArrayOf(0.5f, -0.3f)) &&
                closeArrF(plan13.params.smallWaveDirection, floatArrayOf(1.2f, 0.8f)) &&
                closeF(plan13.params.refractionAbove, 0.04f) &&
                closeF(plan13.params.refractionBelow, 0.2f) &&
                plan13.params.caustics == 1.5f &&
                plan13.params.refractionMode == RefractionMode.IOR &&
                plan13.params.refractionDepth == 2.5f)
        // D-W5: the V5 goldens hold at the feed detail (16) and the detail-8 precedent too.
        val mesh8 = PrimVolume.build(PrimParams(), 8)
        val mesh16 = PrimVolume.build(PrimParams(), 16)
        check("water prim D-W5: V5 goldens hold at detail 8 and at the feed detail 16",
            WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh8, eep).let {
                it is WaterPrimRender.Plan.Water && it.surfaceFaceIndices == listOf(0) &&
                    closeF(it.waterLevel, 30.5f) && it.isFiniteBox
            } && WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh16, eep).let {
                it is WaterPrimRender.Plan.Water && it.surfaceFaceIndices == listOf(0) &&
                    closeF(it.waterLevel, 30.5f) && it.isFiniteBox
            })

        // ---- parser (P1–P12) ----
        check("water prim P1: exactly one U+2800 (trimmed) is the marker; null / empty / two / marker+text / other text are not",
            WaterPrim.isWaterMarker("\u2800") && WaterPrim.isWaterMarker("  \u2800  ") &&
                !WaterPrim.isWaterMarker(null) && !WaterPrim.isWaterMarker("") &&
                !WaterPrim.isWaterMarker("\u2800\u2800") && !WaterPrim.isWaterMarker("\u2800 water") &&
                !WaterPrim.isWaterMarker("water"))
        check("water prim P2: the spec example parses (waves, refraction, caustics)",
            WaterPrim.parseDescription("w0.5,-0.3 v1.2,0.8 a0.04 b0.2 C1.5") ==
                WaterPrimSettings(
                    largeWaveDirection = floatArrayOf(0.5f, -0.3f),
                    smallWaveDirection = floatArrayOf(1.2f, 0.8f),
                    refractionAbove = 0.04f, refractionBelow = 0.2f, caustics = 1.5f,
                ))
        check("water prim P3: empty description is plain water (defaults, all nulls)",
            WaterPrim.parseDescription("") == WaterPrimSettings() &&
                WaterPrim.parseDescription("   ") == WaterPrimSettings())
        check("water prim P4: all keys parse (wind rotation 370 wraps to 10)",
            WaterPrim.parseDescription(
                "d xr k2.5 u3.5 n1,2,3 w-4,5 v6,-7 r0.25,0.75 a1.5 b2.5 l-0.25 " +
                    "m11111111-2222-3333-4444-555555555555 Ri D12.5 P0.5 W25 O370 T0.75 S2 C8 V1 Y0 U1",
            ) == WaterPrimSettings(
                isDisplacer = true, displacerCut = DisplacerCut.REGION, wakeStrength = 2.5f,
                underwaterFogModifier = 3.5f, waveletNormalScale = floatArrayOf(1f, 2f, 3f),
                largeWaveDirection = floatArrayOf(-4f, 5f), smallWaveDirection = floatArrayOf(6f, -7f),
                fresnel = floatArrayOf(0.25f, 0.75f), refractionAbove = 1.5f, refractionBelow = 2.5f,
                blurMultiplier = -0.25f, normalMapId = idA, refractionMode = RefractionMode.IOR,
                refractionDepth = 12.5f, dispersion = 0.5f, windSpeed = 25f, windRotation = 10f,
                turbulence = 0.75f, timeScale = 2f, caustics = 8f, volumetricLighting = true,
                dynamicWaves = false, underwaterEffect = true,
            ))
        check("water prim P5: displacer cut variants (xr / xp / xrp / x0; bad x ignored)",
            WaterPrim.parseDescription("xr").displacerCut == DisplacerCut.REGION &&
                WaterPrim.parseDescription("xp").displacerCut == DisplacerCut.PRIMS &&
                WaterPrim.parseDescription("xrp").displacerCut == DisplacerCut.BOTH &&
                WaterPrim.parseDescription("x0").displacerCut == DisplacerCut.NONE &&
                WaterPrim.parseDescription("xq").displacerCut == DisplacerCut.BOTH)
        check("water prim P6: unknown keys, bad floats, bad vectors, bad UUID, bad booleans and empty values leave settings unchanged",
            WaterPrim.parseDescription("z9 kabc w1 v1,2,3 mnope V2 Yx u a b k") == WaterPrimSettings())
        check("water prim P7: the removed old keys c / f / t / q change nothing",
            WaterPrim.parseDescription("c1 f2 t3 q4") == WaterPrimSettings())
        check("water prim P8: out-of-range values clamp to the spec boundaries",
            WaterPrim.parseDescription("k99").wakeStrength == 10f &&
                WaterPrim.parseDescription("k-5").wakeStrength == 0f &&
                WaterPrim.parseDescription("u99").underwaterFogModifier == 20f &&
                WaterPrim.parseDescription("u-1").underwaterFogModifier == 0f &&
                WaterPrim.parseDescription("n99,99,99").waveletNormalScale?.contentEquals(floatArrayOf(10f, 10f, 10f)) == true &&
                WaterPrim.parseDescription("n-1,-2,-3").waveletNormalScale?.contentEquals(floatArrayOf(0f, 0f, 0f)) == true &&
                WaterPrim.parseDescription("w99,-99").largeWaveDirection?.contentEquals(floatArrayOf(20f, -20f)) == true &&
                WaterPrim.parseDescription("v-99,99").smallWaveDirection?.contentEquals(floatArrayOf(-20f, 20f)) == true &&
                WaterPrim.parseDescription("r2,3").fresnel?.contentEquals(floatArrayOf(1f, 1f)) == true &&
                WaterPrim.parseDescription("r-1,-2").fresnel?.contentEquals(floatArrayOf(0f, 0f)) == true &&
                WaterPrim.parseDescription("a99").refractionAbove == 3f &&
                WaterPrim.parseDescription("b-1").refractionBelow == 0f &&
                WaterPrim.parseDescription("l99").blurMultiplier == 0.5f &&
                WaterPrim.parseDescription("l-99").blurMultiplier == -0.5f &&
                WaterPrim.parseDescription("D0").refractionDepth == 0.1f &&
                WaterPrim.parseDescription("D99").refractionDepth == 50f &&
                WaterPrim.parseDescription("P9").dispersion == 1f &&
                WaterPrim.parseDescription("T-1").turbulence == 0f &&
                WaterPrim.parseDescription("W0").windSpeed == 0.1f &&
                WaterPrim.parseDescription("W99").windSpeed == 50f &&
                WaterPrim.parseDescription("S99").timeScale == 4f &&
                WaterPrim.parseDescription("C99").caustics == 10f)
        check("water prim P9: wind rotation wraps to 0–360",
            WaterPrim.parseDescription("O-10").windRotation == 350f &&
                WaterPrim.parseDescription("O720").windRotation == 0f &&
                WaterPrim.parseDescription("O360").windRotation == 0f)
        check("water prim P10: the last token wins for a key; token order does not matter",
            WaterPrim.parseDescription("k1 k5").wakeStrength == 5f &&
                WaterPrim.parseDescription("k5 w1,2") == WaterPrim.parseDescription("w1,2 k5"))
        check("water prim P11: R modes (Ri / Rs); a displacer needs the bare d token",
            WaterPrim.parseDescription("Ri").refractionMode == RefractionMode.IOR &&
                WaterPrim.parseDescription("Rs").refractionMode == RefractionMode.SIMPLE &&
                !WaterPrim.parseDescription("dx").isDisplacer)
        check("water prim P12: clarity/fog formulas and the 0.5 surface-face boundary",
            WaterPrim.clarityFromFaceAlpha(1f) == 0.05f &&
                WaterPrim.clarityFromFaceAlpha(0f) == 12.5f &&
                closeF(
                    WaterPrim.fogDensityFromClarity(12.5f),
                    (-1.0 / (12.5 * kotlin.math.ln(0.98))).toFloat(),
                ) &&
                !WaterPrim.isSurfaceFace(0.5f) && WaterPrim.isSurfaceFace(0.5001f))

        // ---- tracker (T1–T6) ----
        check("water prim T1: fetch once per appearance (markFetched, then None)",
            run {
                val t = WaterPrimTracker()
                val first = t.note(idA, true, true) == WaterPrimTracker.Event.Fetch(idA)
                t.markFetched(idA)
                val second = t.note(idA, true, true) == WaterPrimTracker.Event.None
                val third = t.note(idA, true, true) == WaterPrimTracker.Event.None
                first && second && third
            })
        check("water prim T2: refetch after the marker clears",
            run {
                val t = WaterPrimTracker()
                val first = t.note(idA, true, true) == WaterPrimTracker.Event.Fetch(idA)
                t.markFetched(idA)
                val cleared = t.note(idA, false, true) == WaterPrimTracker.Event.Clear(idA)
                val again = t.note(idA, true, true) == WaterPrimTracker.Event.Fetch(idA)
                first && cleared && again
            })
        check("water prim T3: attachments / avatars / null ids never fetch",
            run {
                val t = WaterPrimTracker()
                t.note(idA, true, false) == WaterPrimTracker.Event.None &&
                    t.note(idA, false, false) == WaterPrimTracker.Event.None &&
                    t.note(null, true, true) == WaterPrimTracker.Event.None
            })
        check("water prim T4: Clear only fires for a marked id",
            WaterPrimTracker().note(idA, false, true) == WaterPrimTracker.Event.None)
        check("water prim T5: an unlaunched fetch stays pending (re-offered)",
            run {
                val t = WaterPrimTracker()
                t.note(idA, true, true) == WaterPrimTracker.Event.Fetch(idA) &&
                    t.note(idA, true, true) == WaterPrimTracker.Event.Fetch(idA)
            })
        check("water prim T6: prune drops departed objects; markedCount follows",
            run {
                val t = WaterPrimTracker()
                t.note(idA, true, true)
                t.markFetched(idA)
                t.note(idB, true, true)
                t.markFetched(idB)
                val before = t.markedCount == 2
                t.prune(setOf(idA))
                before && t.markedCount == 1 && t.isMarked(idA) && !t.isMarked(idB)
            })
        // ---- surface footprint + any-sculpt gate (F1–F5 — draw half, 7e523fd1) ----
        val planF = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh24, eep)
            as WaterPrimRender.Plan.Water
        val geoF = WaterPrimRender.surfaceFootprint(planF, mesh24, obj.position, obj.rotation, obj.scale)
        check("water prim F1: box footprint is the top face at z = 0, x 9..11, y 18..22",
            geoF.indexCount > 0 && geoF.indexCount % 3 == 0 && geoF.indexCount * 3 == geoF.positions.size &&
                (0 until geoF.indexCount).all { closeF(geoF.positions[it * 3 + 2], 0f) } &&
                closeF((0 until geoF.indexCount).minOf { geoF.positions[it * 3] }, 9f) &&
                closeF((0 until geoF.indexCount).maxOf { geoF.positions[it * 3] }, 11f) &&
                closeF((0 until geoF.indexCount).minOf { geoF.positions[it * 3 + 1] }, 18f) &&
                closeF((0 until geoF.indexCount).maxOf { geoF.positions[it * 3 + 1] }, 22f))
        val yawObjF = boxObj(rotation = Quat.aroundZ((kotlin.math.PI / 2).toFloat()))
        val planF2 = WaterPrimRender.planFor(yawObjF, WaterPrim.parseDescription(""), mesh24, eep)
            as WaterPrimRender.Plan.Water
        val geoF2 = WaterPrimRender.surfaceFootprint(planF2, mesh24, yawObjF.position, yawObjF.rotation, yawObjF.scale)
        check("water prim F2: 90° yaw swaps the 2×4 footprint (x 8..12, y 19..21)",
            closeF((0 until geoF2.indexCount).minOf { geoF2.positions[it * 3] }, 8f) &&
                closeF((0 until geoF2.indexCount).maxOf { geoF2.positions[it * 3] }, 12f) &&
                closeF((0 until geoF2.indexCount).minOf { geoF2.positions[it * 3 + 1] }, 19f) &&
                closeF((0 until geoF2.indexCount).maxOf { geoF2.positions[it * 3 + 1] }, 21f))
        val mesh16F = PrimVolume.build(PrimParams(), 16)
        val planF3 = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh16F, eep)
            as WaterPrimRender.Plan.Water
        val geoF3 = WaterPrimRender.surfaceFootprint(planF3, mesh16F, obj.position, obj.rotation, obj.scale)
        check("water prim F3: footprint bounds hold at the feed detail 16 (x 9..11, y 18..22, z = 0)",
            geoF3.indexCount > 0 && geoF3.indexCount % 3 == 0 &&
                (0 until geoF3.indexCount).all { closeF(geoF3.positions[it * 3 + 2], 0f) } &&
                closeF((0 until geoF3.indexCount).minOf { geoF3.positions[it * 3] }, 9f) &&
                closeF((0 until geoF3.indexCount).maxOf { geoF3.positions[it * 3] }, 11f) &&
                closeF((0 until geoF3.indexCount).minOf { geoF3.positions[it * 3 + 1] }, 18f) &&
                closeF((0 until geoF3.indexCount).maxOf { geoF3.positions[it * 3 + 1] }, 22f))
        check("water prim F4: any sculpt is NotWater — type-1 sculpt map (was Water under the MESH-only gate)",
            WaterPrimRender.planFor(
                boxObj().copy(sculpt = SculptInfo(idB, 1)), WaterPrim.parseDescription(""), mesh24, eep,
            ) == WaterPrimRender.Plan.NotWater)
        check("water prim F5: any sculpt is NotWater — type-5 mesh (was already NotWater)",
            WaterPrimRender.planFor(
                boxObj().copy(sculpt = SculptInfo(idB, 5)), WaterPrim.parseDescription(""), mesh24, eep,
            ) == WaterPrimRender.Plan.NotWater)
        // ---- finite-box side walls (G1–G7 — side walls, b8e4fb27) ----
        val planG = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh24, eep)
            as WaterPrimRender.Plan.Water
        val wallsG = WaterPrimRender.wallGeometry(planG, mesh24, obj.position, obj.rotation, obj.scale)
        check("water prim G1: box walls span bottom to level (24 verts, z 29.5..30.5, x 9..11, y 18..22, outward unit normals -Y/+Y/+X/-X, UVs 0..1)",
            wallsG.indexCount == 24 && wallsG.positions.size == 72 && wallsG.normals.size == 72 && wallsG.uvs.size == 48 &&
                closeF((0 until wallsG.indexCount).minOf { wallsG.positions[it * 3 + 2] }, 29.5f) &&
                closeF((0 until wallsG.indexCount).maxOf { wallsG.positions[it * 3 + 2] }, 30.5f) &&
                closeF((0 until wallsG.indexCount).maxOf { wallsG.positions[it * 3 + 2] }, planG.waterLevel) &&
                closeF((0 until wallsG.indexCount).minOf { wallsG.positions[it * 3] }, 9f) &&
                closeF((0 until wallsG.indexCount).maxOf { wallsG.positions[it * 3] }, 11f) &&
                closeF((0 until wallsG.indexCount).minOf { wallsG.positions[it * 3 + 1] }, 18f) &&
                closeF((0 until wallsG.indexCount).maxOf { wallsG.positions[it * 3 + 1] }, 22f) &&
                (0 until wallsG.indexCount).all {
                    closeF(wallsG.normals[it * 3 + 2], 0f) &&
                        closeF(sqrt(wallsG.normals[it * 3] * wallsG.normals[it * 3] + wallsG.normals[it * 3 + 1] * wallsG.normals[it * 3 + 1]), 1f)
                } &&
                (0 until 4).all { w ->
                    (1 until 6).all {
                        closeF(wallsG.normals[(w * 6 + it) * 3], wallsG.normals[w * 18]) &&
                            closeF(wallsG.normals[(w * 6 + it) * 3 + 1], wallsG.normals[w * 18 + 1])
                    }
                } &&
                (0 until 4).map { w -> wallsG.normals[w * 18] to wallsG.normals[w * 18 + 1] } ==
                listOf(0f to -1f, 0f to 1f, 1f to 0f, -1f to 0f) &&
                wallsG.uvs.all { it in 0f..1f } &&
                (0 until 4).all { w ->
                    closeF(wallsG.uvs[w * 12], 0f) && closeF(wallsG.uvs[w * 12 + 2], 1f) &&
                        closeF(wallsG.uvs[w * 12 + 1], 0f) && closeF(wallsG.uvs[w * 12 + 5], 1f)
                })
        val yawObjG = boxObj(rotation = Quat.aroundZ((kotlin.math.PI / 4).toFloat()))
        val planG2 = WaterPrimRender.planFor(yawObjG, WaterPrim.parseDescription(""), mesh24, eep)
            as WaterPrimRender.Plan.Water
        val wallsG2 = WaterPrimRender.wallGeometry(planG2, mesh24, yawObjG.position, yawObjG.rotation, yawObjG.scale)
        val backG2 = Quat.aroundZ((-kotlin.math.PI / 4).toFloat())
        check("water prim G2: 45° yaw walls follow the box, not the AABB (24 verts, every vertex on local x = ±1 or y = ±2)",
            wallsG2.indexCount == 24 &&
                (0 until wallsG2.indexCount).all {
                    val local = backG2.rotate(Vec3(wallsG2.positions[it * 3] - 10f, wallsG2.positions[it * 3 + 1] - 20f, 0f))
                    abs(abs(local.x) - 1f) < 1e-4f || abs(abs(local.y) - 2f) < 1e-4f
                } &&
                closeF((0 until wallsG2.indexCount).minOf { wallsG2.positions[it * 3 + 2] }, 29.5f) &&
                closeF((0 until wallsG2.indexCount).maxOf { wallsG2.positions[it * 3 + 2] }, 30.5f))
        val pitchObjG = boxObj(rotation = Quat(0.25881905f, 0f, 0f, 0.9659258f))
        val planG3 = WaterPrimRender.planFor(pitchObjG, WaterPrim.parseDescription(""), mesh24, eep)
            as WaterPrimRender.Plan.Water
        check("water prim G3: pitched box is still Water but has no walls",
            WaterPrimRender.wallGeometry(planG3, mesh24, pitchObjG.position, pitchObjG.rotation, pitchObjG.scale).indexCount == 0)
        val cylObjG = boxObj(params = PrimParams(profileCurve = 0))
        val cylMeshG = PrimVolume.build(PrimParams(profileCurve = 0))
        val planG4 = WaterPrimRender.planFor(cylObjG, WaterPrim.parseDescription(""), cylMeshG, eep)
            as WaterPrimRender.Plan.Water
        check("water prim G4: cylinder has no walls",
            WaterPrimRender.wallGeometry(planG4, cylMeshG, cylObjG.position, cylObjG.rotation, cylObjG.scale).indexCount == 0)
        val teG = app.linkpoint.core.scene.TextureEntry(
            app.linkpoint.core.scene.FaceAppearance(
                app.linkpoint.core.scene.FaceAppearance.NULL_ID, floatArrayOf(0.2f, 0.4f, 0.6f, 0.5f), 1f, 1f, 0f,
            ),
            emptyMap(),
        )
        val objG5 = boxObj().copy(textures = teG)
        val planG5 = WaterPrimRender.planFor(objG5, WaterPrim.parseDescription(""), mesh24, eep)
            as WaterPrimRender.Plan.Water
        check("water prim G5: wallAlpha comes from face 0 (colour 0.2/0.4/0.6, alpha 0.5, clarity matches)",
            closeF(planG5.params.colour.r, 0.2f) && closeF(planG5.params.colour.g, 0.4f) &&
                closeF(planG5.params.colour.b, 0.6f) && closeF(planG5.params.wallAlpha, 0.5f) &&
                closeF(planG5.params.clarity, WaterPrim.clarityFromFaceAlpha(0.5f)))
        val mesh16G = PrimVolume.build(PrimParams(), 16)
        val planG6 = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh16G, eep)
            as WaterPrimRender.Plan.Water
        val wallsG6 = WaterPrimRender.wallGeometry(planG6, mesh16G, obj.position, obj.rotation, obj.scale)
        check("water prim G6: walls hold at the feed detail 16 (24 verts, x 9..11, y 18..22, z 29.5..30.5)",
            wallsG6.indexCount == 24 &&
                closeF((0 until wallsG6.indexCount).minOf { wallsG6.positions[it * 3] }, 9f) &&
                closeF((0 until wallsG6.indexCount).maxOf { wallsG6.positions[it * 3] }, 11f) &&
                closeF((0 until wallsG6.indexCount).minOf { wallsG6.positions[it * 3 + 1] }, 18f) &&
                closeF((0 until wallsG6.indexCount).maxOf { wallsG6.positions[it * 3 + 1] }, 22f) &&
                closeF((0 until wallsG6.indexCount).minOf { wallsG6.positions[it * 3 + 2] }, 29.5f) &&
                closeF((0 until wallsG6.indexCount).maxOf { wallsG6.positions[it * 3 + 2] }, 30.5f))
        val mirrorObjG = boxObj(scale = Vec3(2f, 4f, -1f))
        val planG7a = WaterPrimRender.planFor(mirrorObjG, WaterPrim.parseDescription(""), mesh24, eep)
            as WaterPrimRender.Plan.Water
        val collapsedObjG = boxObj(scale = Vec3(0f, 4f, 1f))
        val planG7b = WaterPrimRender.planFor(collapsedObjG, WaterPrim.parseDescription(""), mesh24, eep)
            as WaterPrimRender.Plan.Water
        check("water prim G7: degenerate cases have no walls — mirrored box (bottom at level) and collapsed box (zero-width walls)",
            WaterPrimRender.wallGeometry(planG7a, mesh24, mirrorObjG.position, mirrorObjG.rotation, mirrorObjG.scale).indexCount == 0 &&
                WaterPrimRender.wallGeometry(planG7b, mesh24, collapsedObjG.position, collapsedObjG.rotation, collapsedObjG.scale).indexCount == 0)
        // ---- displacer cuts (H1–H9 — displacer cuts, dedb0723) ----
        fun cutAt(
            rect: FloatArray = floatArrayOf(0f, 0f, 2f, 2f),
            zMin: Float = 29.5f, zMax: Float = 30.5f,
            cut: DisplacerCut = DisplacerCut.BOTH, wake: Float = 0f,
        ) = WaterPrimRender.DisplacerCutGeometry(rect, zMin, zMax, cut, wake)
        val cutH1 = WaterPrimRender.displacerCut(obj, WaterPrim.parseDescription("d xr k2.5"), mesh24)!!
        check("water prim H1: displacer cut is the world AABB (d xr k2.5 → REGION, wake 2.5, rect 9/18/11/22, z 29.5..30.5)",
            cutH1.cut == DisplacerCut.REGION && closeF(cutH1.wakeStrength, 2.5f) &&
                closeArrF(cutH1.rect, floatArrayOf(9f, 18f, 11f, 22f)) &&
                closeF(cutH1.zMin, 29.5f) && closeF(cutH1.zMax, 30.5f))
        val cutH2 = WaterPrimRender.displacerCut(obj, WaterPrim.parseDescription("d"), mesh24)!!
        check("water prim H2: bare d → BOTH, wake 0",
            cutH2.cut == DisplacerCut.BOTH && closeF(cutH2.wakeStrength, 0f))
        val yawObjH = boxObj(rotation = Quat.aroundZ((kotlin.math.PI / 4).toFloat()))
        val cutH3 = WaterPrimRender.displacerCut(yawObjH, WaterPrim.parseDescription("d"), mesh24)!!
        val diagH = (3.0 / kotlin.math.sqrt(2.0)).toFloat()
        check("water prim H3: 45° yaw widens the cut rect to 10 ± 3/√2, 20 ± 3/√2 (AABB, not the true corners)",
            closeF(cutH3.rect[0], 10f - diagH) && closeF(cutH3.rect[1], 20f - diagH) &&
                closeF(cutH3.rect[2], 10f + diagH) && closeF(cutH3.rect[3], 20f + diagH) &&
                closeF(cutH3.zMin, 29.5f) && closeF(cutH3.zMax, 30.5f))
        check("water prim H4: no usable bounds → no cut",
            WaterPrimRender.displacerCut(obj, WaterPrim.parseDescription("d"), PrimMesh(emptyList())) == null)
        check("water prim H5: cutsForLevel needs a straddling Z (30 → 1; 31 / 29 / exactly 30.5 / exactly 29.5 → 0)",
            WaterPrimRender.cutsForLevel(listOf(cutAt()), 30f, DisplacerCut.REGION).size == 1 &&
                WaterPrimRender.cutsForLevel(listOf(cutAt()), 31f, DisplacerCut.REGION).isEmpty() &&
                WaterPrimRender.cutsForLevel(listOf(cutAt()), 29f, DisplacerCut.REGION).isEmpty() &&
                WaterPrimRender.cutsForLevel(listOf(cutAt()), 30.5f, DisplacerCut.REGION).isEmpty() &&
                WaterPrimRender.cutsForLevel(listOf(cutAt()), 29.5f, DisplacerCut.REGION).isEmpty())
        val cutsH6 = listOf(
            cutAt(cut = DisplacerCut.REGION),
            cutAt(cut = DisplacerCut.PRIMS),
            cutAt(cut = DisplacerCut.BOTH),
            cutAt(cut = DisplacerCut.NONE),
        )
        check("water prim H6: cutsForLevel filters by kind (REGION → REGION+BOTH, PRIMS → PRIMS+BOTH; NONE matches neither)",
            WaterPrimRender.cutsForLevel(cutsH6, 30f, DisplacerCut.REGION).map { it.cut } ==
                listOf(DisplacerCut.REGION, DisplacerCut.BOTH) &&
                WaterPrimRender.cutsForLevel(cutsH6, 30f, DisplacerCut.PRIMS).map { it.cut } ==
                listOf(DisplacerCut.PRIMS, DisplacerCut.BOTH) &&
                WaterPrimRender.cutsForLevel(cutsH6, 30f, DisplacerCut.BOTH).isEmpty() &&
                WaterPrimRender.cutsForLevel(cutsH6, 30f, DisplacerCut.NONE).isEmpty())
        val cutsH7 = (1..6).map { n -> cutAt(rect = floatArrayOf(0f, 0f, n.toFloat(), n.toFloat())) }
        val pickedH7 = WaterPrimRender.cutsForLevel(cutsH7, 30f, DisplacerCut.REGION)
        check("water prim H7: cutsForLevel takes the 4 largest first (areas 36, 25, 16, 9 of 1/4/9/16/25/36)",
            pickedH7.size == 4 &&
                pickedH7.map { (it.rect[2] - it.rect[0]) * (it.rect[3] - it.rect[1]) } ==
                listOf(36f, 25f, 16f, 9f))
        val cutRenderer = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        check("water prim H8: the lit shader declares the displacer uniforms (uTime, uDisplacerCount, 4 rects, 4 wakes)",
            cutRenderer.litShaderHasDisplacerCutUniforms())
        check("water prim H9: the lit shader carries the cut term (helper, 1 m wake band, k/10 slope to 0.15, 4 gated discards before the normal, wake on the one normal, no Z range)",
            cutRenderer.litShaderHasDisplacerCutTerm())
    }


    /**
     * Mesh LOD policy checks (design §6; mirror of Android MeshLodTest +
     * MeshFetcherTest, sessions 234/235) — extracted verbatim from run()
     * when run() hit the JVM 64 KB method limit (mirror cycle 37). The
     * resolver is a pure port (MeshLod.kt); the fetcher checks run the
     * bridge MeshLodFetcher against a two-LOD fixture asset built with a
     * minimal binary-LLSD writer (same shape as the Android test's MeshB).
     * No network: the fake Http answers from memory. Radius 1, lodFactor
     * 1: tan = 1/distance.
     */

    /**
     * Sun shadows (design §6, E-7; mirror of Android SunShadowTest,
     * sessions 251/252/253, mirror cycle 39) — extracted from run()
     * because run() hit the JVM 64 KiB method limit once this block
     * landed (MethodTooLargeException on SelfTest.run, Dec 1 2026).
     * Same 21 checks, same vectors; run() calls this in place.
     */
    /**
     * Mirror cycle 42 — linkpointMainScope() adoption: the Windows bridge
     * does NOT need the base helper (linkpoint-base f251ca87, ShellScope.kt
     * — for shells that cannot construct a CoroutineScope themselves; the
     * Apple shell from Swift). The bridge builds its scope directly in
     * Kotlin (Main.kt:98 — CoroutineScope(SupervisorJob() +
     * Dispatchers.Default); NOT literally MainScope(), which needs a Main
     * dispatcher the Swing/JVM bridge does not have). These checks pin the
     * rule on scopes built the same way, since appScope itself is
     * file-private to Main.kt:
     * (1) two ViewerSessions share one scope — the bridge's re-login shape
     * (a fresh SessionWindow per login on the same appScope);
     * (2) logout() leaves the shared scope active — teardown cancels the
     * session's own tracked jobs, never the scope;
     * (3) a failing child does not kill a SupervisorJob scope;
     * (4) cancelling a panel-style scope leaves the session scope alone.
     * Honest limit: logout() on a never-connected session returns early
     * (ViewerSession.kt:5087), so check (2) pins the API contract only —
     * the full teardown (tracked-job cancellation) runs only on a live
     * session and is Joe-gated live proof. No network is touched here.
     */
    /**
     * Appearance checks (design §7, Android parity): the PC theme system
     * must carry the same 24 colour packs × 6 layout packs as Android,
     * with the same keys/tokens, the LCARS void rule, WCAG contrast
     * floors after resolution, family grouping, and AppConfig
     * persistence under Android's key names. Token values below are
     * spot-pinned from Android Palettes.kt (ink + lcars + paper), not
     * copied from a run of this code.
     */
    private fun runThemeChecks() {
        check("theme: 24 colour packs at Android parity", PcPalettes.ALL.size == 24)
        check("theme: palette keys match Android exactly",
            PcPalettes.ALL.map { it.key } == listOf(
                "ink", "lcars", "metro", "aero", "navy", "paper", "deco", "noir",
                "emerald", "amber", "crimson", "nouveau", "aurora", "burgundy",
                "calm", "charcoal", "deep", "forest", "rose", "royalb", "royals",
                "slatec", "slateg", "solarpunk",
            ))
        check("theme: every palette carries all 25 Android tokens",
            PcPalettes.ALL.all { pal ->
                setOf("bg", "surf", "surf2", "ink", "ink2", "pri", "onpri", "priC", "onpriC",
                    "sec", "onsec", "sec2", "bdg", "onbdg", "info", "outv", "ok", "err",
                    "warn", "sky1", "sky2", "gnd", "gnd2").all { it in pal.c }
            })
        check("theme: ink palette tokens match Android values",
            PcPalettes.byKey("ink").raw("bg") == 0xFF0A1112 && PcPalettes.byKey("ink").raw("pri") == 0xFF6CFF9A &&
                PcPalettes.byKey("ink").raw("err") == 0xFFCF6679)
        check("theme: lcars + paper palette tokens match Android values",
            PcPalettes.byKey("lcars").raw("pri") == 0xFFF2A65A && PcPalettes.byKey("lcars").raw("bg") == 0xFF120C1C &&
                PcPalettes.byKey("paper").light && PcPalettes.byKey("paper").raw("bg") == 0xFFF0F0EB)
        check("theme: unknown palette falls back to ink (Android byKey rule)",
            PcPalettes.byKey("no-such-pack").key == "ink" && PcPalettes.byKey(null).key == "ink")
        check("theme: 6 layout packs at Android parity",
            PcLayoutPacks.ALL.map { it.key } == listOf("polished", "terminal", "lcars", "metro", "rule_rail", "press"))
        check("theme: layout geometry matches Android (corners / void / case)",
            PcLayoutPacks.LCARS.cornerLarge == 28 && PcLayoutPacks.LCARS.useVoidBackground &&
                PcLayoutPacks.LCARS.uppercaseHeaders && PcLayoutPacks.METRO.cornerMedium == 0 &&
                PcLayoutPacks.TERMINAL.displayFontFamily == java.awt.Font.MONOSPACED &&
                PcLayoutPacks.PRESS.displayFontFamily == java.awt.Font.SERIF &&
                PcLayoutPacks.DEFAULT.key == "polished")
        check("theme: nav chrome kinds match Android",
            PcLayoutPacks.POLISHED.navChrome == PcNavChrome.BOTTOM_DOCK &&
                PcLayoutPacks.LCARS.navChrome == PcNavChrome.LCARS_SPLIT_FRAME &&
                PcLayoutPacks.METRO.navChrome == PcNavChrome.TOP_PIVOT &&
                PcLayoutPacks.RULE_RAIL.navChrome == PcNavChrome.LEFT_RAIL &&
                PcLayoutPacks.PRESS.navChrome == PcNavChrome.BOTTOM_EDITORIAL &&
                PcLayoutPacks.TERMINAL.navChrome == PcNavChrome.BOTTOM_TERMINAL)
        check("theme: palette families match Android grouping",
            PcPalettes.byKey("ink").family() == PcPaletteFamily.TERMINAL_NEON &&
                PcPalettes.byKey("lcars").family() == PcPaletteFamily.CONSOLE_AMBER &&
                PcPalettes.byKey("paper").family() == PcPaletteFamily.DAYLIGHT &&
                PcPalettes.byKey("navy").family() == PcPaletteFamily.METAL_JEWEL)
        check("theme: contrast math — black/white ratio is 21, same colour is 1",
            kotlin.math.abs(PcColorContrast.contrastRatio(java.awt.Color.BLACK, java.awt.Color.WHITE) - 21.0) < 0.01 &&
                kotlin.math.abs(PcColorContrast.contrastRatio(java.awt.Color.WHITE, java.awt.Color.WHITE) - 1.0) < 0.001)
        check("theme: every resolved palette × layout meets WCAG text floor for ink",
            PcPalettes.ALL.all { pal ->
                PcLayoutPacks.ALL.all { lay ->
                    val resolved = PcTheme.resolve(pal, lay)
                    PcColorContrast.contrastRatio(resolved.ink, resolved.bg) >= PcColorContrast.WCAG_AA_TEXT &&
                        PcColorContrast.contrastRatio(resolved.ink, resolved.surf) >= PcColorContrast.WCAG_AA_TEXT
                }
            })
        // C1 (Android 1440e2c4 parity — decFeatureChromePairingsMeetContrastAcrossMatrix):
        // the pairings the main matrix test does not cover: accent slots as
        // text, status tokens on elevated panel containers (surf2), the
        // matched on-colour rule at 90% alpha, chat body text, text over
        // translucent surfaces, and LCARS void accents. Floors mirror
        // Android's (2.95 chrome / 4.45 text, a hair under 3.0 / 4.5 to
        // absorb rounding). The buy-drawer (secondaryContainer 60%) and
        // incident-strip (errorContainer 35%) pairings have no PC token
        // analogue — the bridge has no secondary/error container tokens —
        // and a probe of the nearest blends does NOT hold the text floor
        // (ink vs blend(surf, sec2, 0.60) worst 2.58, vs blend(surf, err,
        // 0.35) worst 4.42 across the matrix), so they are not asserted.
        check("theme: Dec-feature chrome pairings meet contrast across the 24×6 matrix",
            PcPalettes.ALL.all { pal ->
                PcLayoutPacks.ALL.all { lay ->
                    val c = PcTheme.resolve(pal, lay)
                    fun ratio(a: java.awt.Color, b: java.awt.Color) = PcColorContrast.contrastRatio(a, b)
                    // Secondary / secondary-2 serve as accent text in tool panels and sheets
                    ratio(c.sec, c.bg) >= 2.95 && ratio(c.sec, c.surf) >= 2.95 &&
                        ratio(c.sec2, c.bg) >= 2.95 && ratio(c.sec2, c.surf) >= 2.95 &&
                        // Status tokens are drawn on elevated panel containers, not only bg/surf (G-T1 proof)
                        ratio(c.ok, c.surf2) >= 2.95 && ratio(c.warn, c.surf2) >= 2.95 &&
                        ratio(c.info, c.surf2) >= 2.95 && ratio(c.bdg, c.surf2) >= 2.95 &&
                        // Matched on-colour (G-T2): active chip labels / panel titles at 90% alpha over surf2
                        ratio(c.onSec, PcColorContrast.blend(c.surf2, c.sec, 0.90f)) >= 2.95 &&
                        ratio(c.onSec2, PcColorContrast.blend(c.surf2, c.sec2, 0.90f)) >= 2.95 &&
                        ratio(c.onErr, PcColorContrast.blend(c.surf2, c.err, 0.90f)) >= 2.95 &&
                        ratio(c.onOk, PcColorContrast.blend(c.surf2, c.ok, 0.90f)) >= 2.95 &&
                        ratio(c.onWarn, PcColorContrast.blend(c.surf2, c.warn, 0.90f)) >= 2.95 &&
                        ratio(c.onInfo, PcColorContrast.blend(c.surf2, c.info, 0.90f)) >= 2.95 &&
                        ratio(c.onBdg, PcColorContrast.blend(c.surf2, c.bdg, 0.90f)) >= 2.95 &&
                        // Chat styles (G-T2): message-body text meets the text floor on both pane surfaces
                        ratio(PcTheme.chatTextColor(c.info, c), c.bg) >= PcColorContrast.WCAG_AA_TEXT &&
                        ratio(PcTheme.chatTextColor(c.info, c), c.surf) >= PcColorContrast.WCAG_AA_TEXT &&
                        ratio(PcTheme.chatTextColor(c.ok, c), c.bg) >= PcColorContrast.WCAG_AA_TEXT &&
                        ratio(PcTheme.chatTextColor(c.ok, c), c.surf) >= PcColorContrast.WCAG_AA_TEXT &&
                        // Text over translucent surfaces (worst-case opaque backdrop):
                        // session status strip (surf at 78% over bg) and picker selected tile (priC at 35% over surf)
                        ratio(c.ink, PcColorContrast.blend(c.bg, c.surf, 0.78f)) >= 4.45 &&
                        ratio(c.ink, PcColorContrast.blend(c.surf, c.priC, 0.35f)) >= 4.45 &&
                        // LCARS: accent labels sit directly on the pure-black void
                        (!lay.useVoidBackground ||
                            (ratio(c.pri, java.awt.Color.BLACK) >= 2.95 &&
                                ratio(c.sec, java.awt.Color.BLACK) >= 2.95 &&
                                ratio(c.sec2, java.awt.Color.BLACK) >= 2.95 &&
                                ratio(c.err, java.awt.Color.BLACK) >= 2.95))
                }
            })
        check("theme: LCARS void rule — pure-black bg for every palette, light ink swap",
            PcPalettes.ALL.all { pal ->
                val resolved = PcTheme.resolve(pal, PcLayoutPacks.LCARS)
                resolved.bg == java.awt.Color.BLACK && !resolved.isLight
            } && PcTheme.resolve(PcPalettes.byKey("paper"), PcLayoutPacks.LCARS).ink ==
                PcColorContrast.ensureMinContrastAgainstBoth(
                    java.awt.Color(0xF4, 0xF6, 0xFA), java.awt.Color.BLACK, java.awt.Color(0x0E, 0x0E, 0x14),
                    PcColorContrast.WCAG_AA_TEXT,
                ))
        check("theme: non-void light palettes stay light, dark stay dark",
            PcTheme.resolve(PcPalettes.byKey("paper"), PcLayoutPacks.POLISHED).isLight &&
                !PcTheme.resolve(PcPalettes.byKey("ink"), PcLayoutPacks.POLISHED).isLight)
        check("theme: header case follows the layout pack",
            PcLayoutPacks.LCARS.uppercaseHeaders && !PcLayoutPacks.POLISHED.uppercaseHeaders)
        val roundTrip = AppConfig(paletteKey = "lcars", layoutKey = "metro")
        val restored = AppConfig.fromProperties(roundTrip.toProperties())
        check("theme: AppConfig persists palette/layout under Android key names",
            restored.paletteKey == "lcars" && restored.layoutKey == "metro" &&
                roundTrip.toProperties().getProperty("palette") == "lcars" &&
                roundTrip.toProperties().getProperty("layout") == "metro")
        check("theme: AppConfig defaults match Android (ink / polished)",
            AppConfig().paletteKey == "ink" && AppConfig().layoutKey == "polished")
        check("theme: AppConfig rejects unknown packs to Android defaults",
            AppConfig.fromProperties(java.util.Properties().apply {
                setProperty("palette", "bogus"); setProperty("layout", "bogus")
            }).let { it.paletteKey == "ink" && it.layoutKey == "polished" })
    }

    private fun runGroupNoticesChecks() {
        val groupId = Uuid.fromString("11111111-1111-1111-1111-111111111111")
        val otherGroupId = Uuid.fromString("99999999-9999-9999-9999-999999999999")
        val listedNewerId = Uuid.fromString("22222222-2222-2222-2222-222222222222")
        val listedOlderId = Uuid.fromString("33333333-3333-3333-3333-333333333333")
        val pushedId = Uuid.fromString("44444444-4444-4444-4444-444444444444")
        val lists = mapOf(groupId to listOf(
            GroupNoticeSummary(listedNewerId, 1760000000, "Ada", "Newer notice", false, 0),
            GroupNoticeSummary(listedOlderId, 1750000000, "Bo", "Older notice", true, 3),
        ))
        val full = mapOf(
            // A pushed notice the list reply did not carry: joins the list.
            pushedId to GroupNotice(
                pushedId, groupId, "Cy", "Pushed notice", "Fresh push body.", 1765000000,
                GroupNoticeAttachment(3, "Landmark.lsl"),
            ),
            // The same notice the list already carries: must NOT duplicate.
            listedNewerId to GroupNotice(
                listedNewerId, groupId, "Ada", "Newer notice", "Listed body.", 1760000000, null,
            ),
            // Another group's notice: never leaks into this group's list.
            Uuid.fromString("55555555-5555-5555-5555-555555555555") to GroupNotice(
                Uuid.fromString("55555555-5555-5555-5555-555555555555"), otherGroupId,
                "Dee", "Elsewhere", "Other group.", 1766000000, null,
            ),
        )
        val merged = mergedNoticeSummaries(groupId, lists, full)
        check("notices: merged list has the pushed notice plus the two listed, no duplicates",
            merged.size == 3 && merged.map { it.id }.toSet().size == 3)
        check("notices: merged list is newest first",
            merged.map { it.id } == listOf(pushedId, listedNewerId, listedOlderId))
        check("notices: synthetic summary carries the pushed notice's attachment flag",
            merged.first().hasAttachment && merged.first().assetType == 3)
        check("notices: empty group shows an empty list",
            mergedNoticeSummaries(otherGroupId, lists, emptyMap()).isEmpty())
        check("notices: summary line carries subject, sender and the attachment marker",
            noticeSummaryLine(GroupNoticeSummary(listedOlderId, 1750000000, "Bo", "Older notice", true, 3))
                .let { it.contains("Older notice") && it.contains("Bo") && it.contains("[attachment]") })
        check("notices: summary line omits the attachment marker when there is none",
            !noticeSummaryLine(GroupNoticeSummary(listedNewerId, 1760000000, "Ada", "Newer notice", false, 0))
                .contains("[attachment]"))
        check("notices: summary line names a blank subject instead of showing nothing",
            noticeSummaryLine(GroupNoticeSummary(listedNewerId, 0, "Ada", "", false, 0)).contains("(no subject)"))
        val detail = noticeDetailText(full.getValue(pushedId))
        check("notices: detail text carries from, subject, body and the attachment name",
            detail.contains("From: Cy") && detail.contains("Subject: Pushed notice") &&
                detail.contains("Fresh push body.") && detail.contains("Landmark.lsl"))
        check("notices: detail text names an empty body instead of showing nothing",
            noticeDetailText(GroupNotice(pushedId, groupId, "Cy", "Pushed notice", "", 1765000000, null))
                .contains("(no body)"))
        check("notices: detail text says 'Attachment: none' without one",
            noticeDetailText(GroupNotice(pushedId, groupId, "Cy", "Pushed notice", "Body.", 1765000000, null))
                .contains("Attachment: none"))
        check("notices: zero timestamp renders as an unknown date",
            noticeDateText(0) == "unknown date")
        check("notices: known timestamp renders as an ISO date",
            noticeDateText(1760000000).startsWith("2025-10-09"))
    }

    private fun runStreamingCacheChecks() {
        // c75-1 LRU evict + persist (Android diskByteCachePersistsAndEvictsLru).
        val dir1 = java.nio.file.Files.createTempDirectory("pc-cache-c75-1").toFile()
        try {
            val cache = PcDiskByteCache(dir1, 100L)
            cache.put("k1", ByteArray(40) { 1 })
            cache.put("k2", ByteArray(40) { 2 })
            check("cache c75-1: first byte of k1 reads back",
                cache.get("k1")?.get(0) == 1.toByte())
            cache.put("k3", ByteArray(40) { 3 })
            check("cache c75-1: untouched k2 is evicted, k1 and k3 survive",
                cache.get("k2") == null && cache.get("k1")?.get(0) == 1.toByte() &&
                    cache.get("k3")?.get(0) == 3.toByte())
            check("cache c75-1: bytes used stay within the 100-byte cap",
                cache.bytesUsed <= 100)
            val reopened = PcDiskByteCache(dir1, 100L)
            check("cache c75-1: reopened cache still holds k1 and k3, two entries",
                reopened.get("k1")?.get(0) == 1.toByte() &&
                    reopened.get("k3")?.get(0) == 3.toByte() && reopened.entryCount == 2)
        } finally {
            dir1.deleteRecursively()
        }

        // c75-2 100 GiB scale without overflow
        // (Android assetCacheManagerScalesUpTo100GiBWithoutOverflow).
        val dir2 = java.nio.file.Files.createTempDirectory("pc-cache-c75-2").toFile()
        try {
            val manager = PcAssetCacheManager(dir2, 102400L * 1024L * 1024L)
            val overview = manager.overview()
            check("cache c75-2: 100 GiB total is 107374182400 bytes",
                manager.totalLimitBytes() == 107374182400L)
            check("cache c75-2: every bucket limit exceeds Int.MAX_VALUE",
                overview.buckets.all { it.limitBytes > Int.MAX_VALUE })
            val sum = overview.buckets.sumOf { it.limitBytes }
            check("cache c75-2: bucket limits sum to the total within 1024 bytes",
                kotlin.math.abs(sum - manager.totalLimitBytes()) <= 1024)
            check("cache c75-2: formatMbBudget(102400) is \"100 GB\"",
                PcAssetCacheManager.formatMbBudget(102400) == "100 GB")
        } finally {
            dir2.deleteRecursively()
        }

        // c75-3 Disable reallocates + clear resets
        // (Android disablingBucketReallocatesBudgetAndClearResetsStats).
        val dir3 = java.nio.file.Files.createTempDirectory("pc-cache-c75-3").toFile()
        try {
            val manager = PcAssetCacheManager(dir3, 1000L * 1024L * 1024L)
            manager.sounds.put("sound_x", ByteArray(4096) { 7 })
            check("cache c75-3: sounds bucket holds the 4096-byte entry",
                manager.sounds.bytesUsed > 0)
            val texturesBefore = manager.bucketLimit(PcCacheBucket.TEXTURES)
            manager.setBucketEnabled(PcCacheBucket.STREAMING, false)
            check("cache c75-3: disabling streaming zeroes its limit and grows textures",
                manager.bucketLimit(PcCacheBucket.STREAMING) == 0L &&
                    manager.bucketLimit(PcCacheBucket.TEXTURES) > texturesBefore)
            manager.clearBucket(PcCacheBucket.SOUNDS)
            check("cache c75-3: clearing sounds leaves 0 bytes and 0 entries",
                manager.sounds.bytesUsed == 0L && manager.sounds.entryCount == 0)
        } finally {
            dir3.deleteRecursively()
        }

        // c75-4 CachingHttp persist + bypass (Android
        // animFetcherAndCachingHttpPersistAndBypassVolatileEndpoints, HTTP
        // half only — the AnimFetcher half is base-blocked, §8).
        val dir4 = java.nio.file.Files.createTempDirectory("pc-cache-c75-4").toFile()
        try {
            var upstreamCalls = 0
            val fake = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse {
                    upstreamCalls++
                    return if (url.contains("big")) HttpResponse(200, ByteArray(40 * 1024 * 1024) { 9 })
                    else HttpResponse(200, "body-for-$url".encodeToByteArray())
                }

                override suspend fun post(
                    url: String, body: ByteArray, contentType: String,
                    headers: Map<String, String>, timeoutMs: Int,
                ): HttpResponse {
                    upstreamCalls++
                    return HttpResponse(200, ByteArray(0))
                }
            }
            val caching = PcCachingHttp(
                fake,
                PcDiskByteCache(java.io.File(dir4, "downloads"), 64L * 1024L * 1024L),
            )
            kotlinx.coroutines.runBlocking {
                val tile = "https://map.secondlife.com/map-1-1000-1000-objects.jpg"
                val first = caching.get(tile)
                val second = caching.get(tile)
                check("cache c75-4: map tile GET served twice from one upstream call",
                    upstreamCalls == 1 && first.body.contentEquals(second.body))
                val env = "https://sim.test/cap/ExtEnvironment"
                caching.get(env)
                caching.get(env)
                check("cache c75-4: ExtEnvironment GET bypasses the cache (two upstream calls)",
                    upstreamCalls == 3)
                caching.post("https://sim.test/cap/seed", ByteArray(0), "application/octet-stream")
                caching.post("https://sim.test/cap/seed", ByteArray(0), "application/octet-stream")
                check("cache c75-4: POST is never cached (two upstream calls)",
                    upstreamCalls == 5)
                caching.get(tile, mapOf("Cache-Control" to "no-store"))
                caching.get(tile, mapOf("Cache-Control" to "no-store"))
                check("cache c75-4: request-side no-store GET bypasses the cache (response no-store is unobservable — HttpResponse carries no headers, see PcCachingHttp)",
                    upstreamCalls == 7)
                caching.get("https://sim.test/big-asset")
                caching.get("https://sim.test/big-asset")
                check("cache c75-4: 40 MiB body over the 32 MiB cap is never stored",
                    upstreamCalls == 9)
            }
        } finally {
            dir4.deleteRecursively()
        }

        // c75-5 Cache-key + format rules (bridge-pinned, no Android test).
        check("cache c75-5: file name is 64 lowercase hex chars plus .dat",
            pcCacheFileName("sound_abc").matches(Regex("[0-9a-f]{64}\\.dat")))
        check("cache c75-5: same key maps to the same file name, different keys differ",
            pcCacheFileName("k1") == pcCacheFileName("k1") && pcCacheFileName("k1") != pcCacheFileName("k2"))
        check("cache c75-5: formatBytes pins hold",
            PcAssetCacheManager.formatBytes(0) == "0 B" &&
                PcAssetCacheManager.formatBytes(1023) == "1023 B" &&
                PcAssetCacheManager.formatBytes(1024) == "1 KB" &&
                PcAssetCacheManager.formatBytes(1024L * 1024L) == "1.0 MB" &&
                PcAssetCacheManager.formatBytes(2L * 1024L * 1024L * 1024L) == "2.00 GB")
        check("cache c75-5: bucket weights sum to 1.0",
            kotlin.math.abs(PcCacheBucket.entries.sumOf { it.weight } - 1.0) < 1e-9)
        check("cache c75-5: default total limit is 2048 MiB",
            PcAssetCacheManager.DEFAULT_TOTAL_LIMIT_MB == 2048)

        // c75-6 Bypass-list pins (bridge-pinned).
        val bypasses = listOf(
            "https://sim.test/cap/eventqueue?ack=1",
            "https://sim.test/cap/ExtEnvironment",
            "https://sim.test/cap/parcel?parcel_id=abc&environment=1",
            "https://sim.test/get_grid_info",
            "https://sim.test/voice/provision",
            "https://sim.test/voice/signal",
            "https://sim.test/voice/moderation",
        )
        check("cache c75-6: bypass-list URLs are not cacheable",
            bypasses.all { !PcCachingHttp.isCacheableGet(it) })
        check("cache c75-6: plain texture GET is cacheable, non-http(s) is not",
            PcCachingHttp.isCacheableGet("https://asset.test/texture") &&
                !PcCachingHttp.isCacheableGet("ftp://asset.test/texture"))
    }

    private fun runMirrorCycle76UpdateChecks() {
        // c76-1 Dotted-compare pins (bridge isNewerVersion, Android run-comparison analogue).
        // Android's runFromVersion vectors (v2.0.0.15→15, 007→7, null/empty/v/garbage→null)
        // are NOT ported: the bridge has no run scheme (O-C76-1) — the omission is a decision.
        check("update c76-1: 6.0.6 is newer than 6.0.5", isNewerVersion("6.0.6", "6.0.5"))
        check("update c76-1: equal versions are not newer", !isNewerVersion("6.0.5", "6.0.5"))
        check("update c76-1: older versions are not newer", !isNewerVersion("6.0.4", "6.0.5"))
        check("update c76-1: v-prefix is tolerated", isNewerVersion("v6.0.6", "6.0.5"))
        check("update c76-1: comparison is numeric, not lexicographic (10 > 9)", isNewerVersion("6.0.10", "6.0.9"))
        check("update c76-1: a longer version with an extra component is newer", isNewerVersion("6.0.5.1", "6.0.5"))

        // c76-2 parseReleaseJson, PC payload (Android realistic-payload test, re-shaped).
        val digestHex = "8dde7177" + "0123456789abcdef".repeat(3) + "01234567"
        val payload = """{"tag_name":"v6.0.5","name":"Linkpoint PC v6.0.5","assets":[
            {"name":"checksums.txt","browser_download_url":"https://github.com/Kaleaon/linkpoint-pc/releases/download/v6.0.5/checksums.txt","size":1234},
            {"name":"linkpoint-pc-app-6.0.5.zip","browser_download_url":"https://github.com/Kaleaon/linkpoint-pc/releases/download/v6.0.5/linkpoint-pc-app-6.0.5.zip","size":45927654,"digest":"sha256:$digestHex"},
            {"name":"linkpoint-pc-app-6.0.5.apk","browser_download_url":"https://example.invalid/x.apk","size":999}
        ]}"""
        val parsed = parsePcReleaseJson(payload)
        check("update c76-2: PC payload parses with tag + name",
            parsed?.tag == "v6.0.5" && parsed?.name == "Linkpoint PC v6.0.5")
        check("update c76-2: the zip asset is selected with size + lowercased sha",
            parsed?.zip?.name == "linkpoint-pc-app-6.0.5.zip" &&
                parsed?.zip?.sizeBytes == 45927654L && parsed?.zip?.sha256 == digestHex)
        check("update c76-2: no .apk asset is ever selected",
            parsed?.zip?.name?.endsWith(".apk") != true)
        check("update c76-2: the release converts to a verifiable manifest shape",
            parsed?.toUpdateInfo() == UpdateInfo(
                "6.0.5",
                "https://github.com/Kaleaon/linkpoint-pc/releases/download/v6.0.5/linkpoint-pc-app-6.0.5.zip",
                digestHex,
            ))

        // c76-3 selectZipAsset (Android selectApkAsset analogue).
        val assets = listOf(
            PcReleaseAsset("checksums.txt", "https://example.invalid/c.txt", 1, null),
            PcReleaseAsset("linkpoint-pc-app-6.0.5.zip", "https://example.invalid/a.zip", 2, null),
            PcReleaseAsset("mapping.zip", "https://example.invalid/m.zip", 3, null),
        )
        check("update c76-3: first .zip wins among checksums/app/mapping",
            selectZipAsset(assets)?.name == "linkpoint-pc-app-6.0.5.zip")
        check("update c76-3: .ZIP matches case-insensitively and first wins",
            selectZipAsset(
                listOf(
                    PcReleaseAsset("A.ZIP", "https://example.invalid/a", 1, null),
                    PcReleaseAsset("b.zip", "https://example.invalid/b", 2, null),
                ),
            )?.name == "A.ZIP")
        check("update c76-3: no zip → null",
            selectZipAsset(listOf(PcReleaseAsset("x.apk", "https://example.invalid/x", 1, null))) == null)
        check("update c76-3: empty list → null", selectZipAsset(emptyList()) == null)

        // c76-4 Availability rule (Android isUpdateAvailable analogue, dotted scheme).
        val rel605 = PcReleaseInfo("v6.0.5", null, PcReleaseAsset("a.zip", "https://example.invalid/a.zip", 1, digestHex))
        val rel606 = PcReleaseInfo("v6.0.6", null, PcReleaseAsset("a.zip", "https://example.invalid/a.zip", 1, digestHex))
        val rel604 = PcReleaseInfo("v6.0.4", null, PcReleaseAsset("a.zip", "https://example.invalid/a.zip", 1, digestHex))
        val rel606NoZip = PcReleaseInfo("v6.0.6", null, null)
        check("update c76-4: newer tag + zip + not skipped → available",
            isPcUpdateAvailable(rel606, "6.0.5", ""))
        check("update c76-4: equal tag → not available",
            !isPcUpdateAvailable(rel605, "6.0.5", ""))
        check("update c76-4: older tag → not available",
            !isPcUpdateAvailable(rel604, "6.0.5", ""))
        check("update c76-4: skipped tag → not available, but a newer tag → available",
            !isPcUpdateAvailable(rel606, "6.0.5", "v6.0.6") &&
                isPcUpdateAvailable(
                    PcReleaseInfo("v6.0.7", null, PcReleaseAsset("a.zip", "https://example.invalid/a.zip", 1, digestHex)),
                    "6.0.5", "v6.0.6",
                ))
        check("update c76-4: newer tag with no zip → not available",
            !isPcUpdateAvailable(rel606NoZip, "6.0.5", ""))
        check("update c76-4: null release → not available",
            !isPcUpdateAvailable(null, "6.0.5", ""))

        // c76-5 Malformed payloads → null (never a crash).
        check("update c76-5: \"not json\" → null", parsePcReleaseJson("not json") == null)
        check("update c76-5: empty string → null", parsePcReleaseJson("") == null)
        check("update c76-5: \"{}\" → null", parsePcReleaseJson("{}") == null)
        check("update c76-5: no tag_name → null",
            parsePcReleaseJson("""{"name":"no tag here","assets":[]}""") == null)
        check("update c76-5: non-object JSON → null", parsePcReleaseJson("[]") == null)

        // c76-6 Digest + size rules. The strictness note: the trunk only
        // accepts a lowercase `sha256:` prefix, and this bridge adopts
        // the same rule (an uppercase prefix yields a null sha, not a
        // lowercased one) — the hex itself is lowercased.
        check("update c76-6: sha256: prefix is stripped and the hex lowercased",
            pcDigestToSha256("sha256:" + digestHex.uppercase()) == digestHex)
        check("update c76-6: an uppercase SHA256: prefix is NOT accepted",
            pcDigestToSha256("SHA256:$digestHex") == null)
        check("update c76-6: a non-sha256 digest → null sha",
            pcDigestToSha256("md5:abc123") == null)
        check("update c76-6: a missing digest → null sha", pcDigestToSha256(null) == null)
        check("update c76-6: a short sha256 hex → null sha", pcDigestToSha256("sha256:abcd") == null)
        check("update c76-6: a missing size → −1, a zero size stays 0",
            parsePcReleaseJson(
                """{"tag_name":"v6.0.6","assets":[{"name":"a.zip","browser_download_url":"https://example.invalid/a.zip"}]}""",
            )?.zip?.sizeBytes == -1L &&
                parsePcReleaseJson(
                    """{"tag_name":"v6.0.6","assets":[{"name":"a.zip","browser_download_url":"https://example.invalid/a.zip","size":0}]}""",
                )?.zip?.sizeBytes == 0L)

        // c76-7 Throttle + skip persistence (bridge-pinned, no Android test).
        var cfg = AppConfig()
        val ctl = PcUpdateController({ cfg }, { cfg = it })
        val now = 1_700_000_000_000L
        check("update c76-7: AUTO_CHECK_INTERVAL_MS is six hours",
            AUTO_CHECK_INTERVAL_MS == 21_600_000L)
        check("update c76-7: never checked → an auto-check is due", ctl.shouldAutoCheck(now))
        cfg = cfg.copy(updateLastCheckMs = now - 1_000)
        check("update c76-7: a check one second ago suppresses the auto-check",
            !ctl.shouldAutoCheck(now))
        cfg = cfg.copy(updateLastCheckMs = now - AUTO_CHECK_INTERVAL_MS)
        check("update c76-7: a check exactly six hours ago allows the auto-check",
            ctl.shouldAutoCheck(now))
        cfg = cfg.copy(updateSkippedTag = "v6.0.6")
        val roundTripped = AppConfig.fromProperties(cfg.toProperties())
        check("update c76-7: throttle + skip-tag survive an AppConfig round-trip",
            roundTripped.updateLastCheckMs == now - AUTO_CHECK_INTERVAL_MS &&
                roundTripped.updateSkippedTag == "v6.0.6")
        check("update c76-7: a negative stored updateLastCheckMs loads as 0",
            AppConfig.fromProperties(
                java.util.Properties().apply { setProperty("updateLastCheckMs", "-5") },
            ).updateLastCheckMs == 0L)

        // c76-8 Download-state fraction/percent (Android Downloading-state test, ported to the bridge's progress math).
        check("update c76-8: 25/200 → 0.125 / 12%",
            pcDownloadFraction(25, 200) == 0.125 && pcDownloadPercent(25, 200) == 12)
        check("update c76-8: unknown total (−1) → fraction 0 / 0%",
            pcDownloadFraction(25, -1) == 0.0 && pcDownloadPercent(25, -1) == 0)
        check("update c76-8: 0/0 → 0 / 0% (no divide-by-zero)",
            pcDownloadFraction(0, 0) == 0.0 && pcDownloadPercent(0, 0) == 0)

        // c76-9 Per-platform URL pins (bridge-pinned).
        check("update c76-9: the releases URL is linkpoint-pc, never Android",
            PC_LATEST_RELEASE_URL.contains("Kaleaon/linkpoint-pc") &&
                !PC_LATEST_RELEASE_URL.contains("Linkpoint-Android"))
        check("update c76-9: the manifest fallback URL is unchanged",
            UPDATE_MANIFEST_URL == "https://raw.githubusercontent.com/Kaleaon/linkpoint-pc/main/update.json")

        // c76-10 Status-line text (spec §5.4 — the trunk's UpdateSettingsRow line, bridge-shaped).
        check("update c76-10: status text pins",
            pcUpdateStatusText(PcUpdateState.Checking) == "Checking for updates…" &&
                pcUpdateStatusText(PcUpdateState.UpToDate("6.0.5")) == "You're on the latest version — v6.0.5" &&
                pcUpdateStatusText(PcUpdateState.Available(rel606, "6.0.5")) == "Linkpoint v6.0.6 available" &&
                pcUpdateStatusText(PcUpdateState.Downloading(rel606, 25, 200)) == "Downloading v6.0.6 — 12%" &&
                pcUpdateStatusText(PcUpdateState.Failed("boom", rel606)) == "Update check failed — click to retry")
    }

    private fun runGroupChatSessionChecks() {
        val groupA = Uuid.fromString("11111111-1111-1111-1111-111111111111")
        val groupB = Uuid.fromString("22222222-2222-2222-2222-222222222222")
        val groupC = Uuid.fromString("66666666-6666-6666-6666-666666666666")
        val selfId = Uuid.fromString("33333333-3333-3333-3333-333333333333")
        val otherId = Uuid.fromString("44444444-4444-4444-4444-444444444444")
        val strangerSession = Uuid.fromString("55555555-5555-5555-5555-555555555555")
        val groups = listOf(
            GroupInfo(groupA, "Builders", acceptNotices = true),
            GroupInfo(groupB, "Dancers", acceptNotices = true),
        )
        val entries = listOf(
            ChatEntry(1, ChatKind.IM, otherId, "Ada", "hello", sessionId = groupA, timestampMs = 1000),
            ChatEntry(2, ChatKind.IM, selfId, "Me", "hi back", sessionId = groupA, outgoing = true, timestampMs = 2000),
            // The simulator's echo of our own line, 500 ms later: dedup drops it.
            ChatEntry(3, ChatKind.IM, selfId, "Me", "hi back", sessionId = groupA, timestampMs = 2500),
            ChatEntry(4, ChatKind.IM, otherId, "Bo", "later", sessionId = groupA, timestampMs = 3000),
            // A 1-to-1 IM session id: never a group conversation.
            ChatEntry(5, ChatKind.IM, otherId, "Ada", "private", sessionId = strangerSession, timestampMs = 4000),
        )
        val noticeId = Uuid.fromString("77777777-7777-7777-7777-777777777777")
        val notices = mapOf(
            noticeId to GroupNotice(noticeId, groupA, "Cy", "Party", "Fresh push body.", 1765000000, null),
        )
        val invites = listOf(
            GroupChatInvite(groupC, otherId, "Dee", "Join us"),
        )
        val rows = mergeGroupConversations(groups, entries, setOf(groupA), notices, invites)
        check("group-chat c82g-1: merge lists membership groups first, then the invite-only group",
            rows.map { it.groupId } == listOf(groupA, groupB, groupC))
        check("group-chat c82g-2: unknown group falls back to the em-dash name (D1)",
            rows.last().name == "—")
        check("group-chat c82g-3: preview is the last line, else the tap-to-join line",
            rows[0].preview == "Bo: later" && rows[1].preview == "Tap to join group chat on demand")
        check("group-chat c82g-4: Live means we opened it this session (D2)",
            rows[0].isActive && !rows[1].isActive && !rows[2].isActive)
        check("group-chat c82g-5: notice count counts pushed full notices per group",
            rows[0].noticeCount == 1 && rows[1].noticeCount == 0)
        check("group-chat c82g-6: preview rule pins the active / tap-to-join lines",
            groupConversationPreview(null, true) == "Session active — tap to send a message" &&
                groupConversationPreview(null, false) == "Tap to join group chat on demand")
        check("group-chat c82g-7: session header pins active / starting / not-open",
            groupSessionStatusText(true, true) == "Group session active" &&
                groupSessionStatusText(true, false) == "Starting group session…" &&
                groupSessionStatusText(false, false) == "Chat not open — use Open chat to join it.")
        check("group-chat c82g-8: transcript is isolated per group; 1-to-1 traffic never leaks in",
            groupChatEntries(entries, groupA).map { it.id } == listOf(1L, 2L, 3L, 4L) &&
                groupChatEntries(entries, groupB).isEmpty())
        check("group-chat c82g-9: echo dedup drops the simulator echo inside 10 s (B11)",
            dedupedGroupChatEntries(entries, groupA, selfId).map { it.id } == listOf(1L, 2L, 4L))
        check("group-chat c82g-10: an own line 11 s after the outgoing is kept, as is another resident's repeat",
            dedupedGroupChatEntries(
                entries + listOf(
                    ChatEntry(6, ChatKind.IM, selfId, "Me", "hi back", sessionId = groupA, timestampMs = 13000),
                    ChatEntry(7, ChatKind.IM, otherId, "Ada", "hi back", sessionId = groupA, timestampMs = 2600),
                ),
                groupA, selfId,
            ).map { it.id } == listOf(1L, 2L, 7L, 4L, 6L))
        check("group-chat c82g-11: with no self id nothing is dropped",
            dedupedGroupChatEntries(entries, groupA, null).map { it.id } == listOf(1L, 2L, 3L, 4L))
        check("group-chat c82g-12: live notices are the group's pushed full notices, newest first",
            liveNoticesForGroup(notices, groupA).map { it.id } == listOf(noticeId) &&
                liveNoticesForGroup(notices, groupB).isEmpty())
        check("group-chat c82g-13: invite line names the inviter and the kind, voice included",
            groupInviteLine(invites[0]).contains("Dee") && groupInviteLine(invites[0]).contains("chat invitation") &&
                groupInviteLine(GroupChatInvite(groupC, otherId, "Dee", "", voice = true)).contains("voice chat invitation"))
    }

    private fun runOfferCardsChecks() {
        val selfId = Uuid.fromString("33333333-3333-3333-3333-333333333333")
        val otherId = Uuid.fromString("44444444-4444-4444-4444-444444444444")
        val groupId = Uuid.fromString("11111111-1111-1111-1111-111111111111")
        val offerId = Uuid.fromString("22222222-2222-2222-2222-222222222222")
        val friend = PendingOffer.Friend(offerId, otherId, "Ada", "Let's be friends")
        val lure = PendingOffer.Lure(offerId, otherId, "Bo", "Come here")
        val invAgent = PendingOffer.Inventory(offerId, otherId, "Cy", "A texture", 0, null, fromTask = false)
        val invTask = PendingOffer.Inventory(offerId, otherId, "Obj", "A mesh", 49, null, fromTask = true)
        val inviteFree = PendingOffer.GroupInvite(offerId, groupId, "Dee", "", 0, Uuid.ZERO, offerId, offline = false)
        val invitePaid = PendingOffer.GroupInvite(offerId, groupId, "Dee", "", 250, Uuid.ZERO, offerId, offline = false)
        val groups = listOf(GroupInfo(groupId, "Builders", acceptNotices = true))

        check("offer-cards c82o-1: asset-type labels pin the trunk table, unknown → Item",
            assetTypeLabelFor(0) == "Texture" && assetTypeLabelFor(6) == "Object" &&
                assetTypeLabelFor(49) == "Mesh" && assetTypeLabelFor(57) == "Material" &&
                assetTypeLabelFor(99) == "Item" && assetTypeLabelFor(-1) == "Item")
        check("offer-cards c82o-2: card titles pin the trunk badge titles",
            offerCardTitle(lure) == "Teleport Offer" && offerCardTitle(friend) == "Friendship Offer" &&
                offerCardTitle(invTask) == "Object Inventory Offer" &&
                offerCardTitle(invAgent) == "Inventory Offer" &&
                offerCardTitle(invitePaid) == "Group Invitation")
        check("offer-cards c82o-3: accept label discloses a paid invite's fee up front",
            offerAcceptLabel(invitePaid) == "Pay L$250 & Join" &&
                offerAcceptLabel(inviteFree) == "Join Group" &&
                offerAcceptLabel(friend) == "Accept")
        check("offer-cards c82o-4: fee badge pins the paid / free lines",
            offerFeeBadgeText(250) == "Enrollment fee: L$250 (charged upon joining)" &&
                offerFeeBadgeText(0) == "Enrollment fee: L$0 (Free to join)")
        check("offer-cards c82o-5: invite name resolves from membership, else the invite text, else em-dash (D1)",
            offerGroupName(invitePaid, groups) == "Builders" &&
                offerGroupName(invitePaid, emptyList()) == "—" &&
                offerGroupName(
                    PendingOffer.GroupInvite(offerId, groupId, "Dee", "Dee invited you to join group:\nThe Builders", 0, Uuid.ZERO, offerId, offline = false),
                    emptyList(),
                ) == "The Builders")
        check("offer-cards c82o-6: invite-name regexes cover both standard templates and nothing else",
            extractGroupNameFromInvitationText("Dee invited you to join the group \"Rooftop Club\"") == "Rooftop Club" &&
                extractGroupNameFromInvitationText("hello there") == null)
        check("offer-cards c82o-7: Block is null for group invites, the zero UUID, and ourselves",
            offerBlockableSenderId(friend, selfId) == otherId &&
                offerBlockableSenderId(invitePaid, selfId) == null &&
                offerBlockableSenderId(PendingOffer.Friend(offerId, Uuid.ZERO, "Nobody", ""), selfId) == null &&
                offerBlockableSenderId(PendingOffer.Friend(offerId, selfId, "Me", ""), selfId) == null)
        check("offer-cards c82o-8: Block files task offers as objects, agents as residents (D3)",
            offerBlockMuteType(invTask) == MuteType.OBJECT &&
                offerBlockMuteType(invAgent) == MuteType.RESIDENT &&
                offerBlockMuteType(friend) == MuteType.RESIDENT)
        check("offer-cards c82o-9: counter shows 1 of N only past one offer",
            offerCounterText(0, 3) == "1 of 3" && offerCounterText(2, 3) == "3 of 3" &&
                offerCounterText(0, 1) == "")
        check("offer-cards c82o-10: inventory body labels the type and never claims a Trash move (D2)",
            offerInventoryBody(invTask).contains("Type: Mesh") &&
                offerInventoryBody(invTask).contains("saves this mesh to your inventory") &&
                offerInventoryBody(invAgent).contains("Type: Texture") &&
                !offerInventoryBody(invAgent).contains("Trash") &&
                !offerDetailText(invAgent, groups).contains("Trash"))
        check("offer-cards c82o-11: invite detail carries the resolved name and the fee badge",
            offerDetailText(invitePaid, groups).contains("Builders") &&
                offerDetailText(invitePaid, groups).contains("Enrollment fee: L$250 (charged upon joining)") &&
                offerDetailText(invTask, groups).contains("Type: Mesh"))
        check("offer-cards c82o-12: .ics gating fires on event hints and SLurls, not on plain notices",
            looksLikeEventNotice("DJ night", "party at 8pm SLT") &&
                looksLikeEventNotice("Meetup", "secondlife://Aditi/secondlife/Region/1/2/3") &&
                !looksLikeEventNotice("Minutes", "regular business, nothing scheduled"))
        // Fixed now: 2026-12-02T12:00:00Z (epoch 1796212800).
        val nowMs = 1796212800_000L
        val eventNotice = GroupNotice(
            Uuid.fromString("77777777-7777-7777-7777-777777777777"), groupId, "Cy",
            "Rooftop Set", "DJ set Friday 8pm SLT", 1765000000, null,
        )
        val icsSlt = buildNoticeIcs(eventNotice, "Builders", nowMs)
        check("offer-cards c82o-13: .ics SLT time parses to UTC (8pm PST = 04:00Z next day), 60 min, 15 min reminder",
            icsSlt.contains("DTSTART:20261203T040000Z") && icsSlt.contains("DTEND:20261203T050000Z") &&
                icsSlt.contains("TRIGGER:-PT15M") && icsSlt.contains("SUMMARY:Rooftop Set") &&
                icsSlt.contains("BEGIN:VCALENDAR"))
        val icsIso = buildNoticeIcs(
            GroupNotice(
                Uuid.fromString("88888888-8888-8888-8888-888888888888"), groupId, "Cy",
                "Class", "Class 2026-12-05 20:00", 1765000000, null,
            ),
            "Builders", nowMs,
        )
        check("offer-cards c82o-14: .ics ISO date parses verbatim in UTC",
            icsIso.contains("DTSTART:20261205T200000Z") && icsIso.contains("DTEND:20261205T210000Z"))
        val icsDefault = buildNoticeIcs(
            GroupNotice(
                Uuid.fromString("99999999-9999-9999-9999-999999999999"), groupId, "Cy",
                "Party", "come by sometime", 1765000000, null,
            ),
            "Builders", nowMs,
        )
        check("offer-cards c82o-15: .ics with no date defaults to the next upcoming hour",
            icsDefault.contains("DTSTART:20261202T130000Z") && icsDefault.contains("DTEND:20261202T140000Z"))
        check("offer-cards c82o-16: answered attachment state renders in the detail text (B5)",
            noticeDetailText(
                GroupNotice(
                    Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"), groupId, "Cy",
                    "With item", "Body.", 1765000000, GroupNoticeAttachment(6, "Chair.lsl"),
                ),
                answered = true,
            ).contains("accepted (this session)") &&
                noticeDetailText(
                    GroupNotice(
                        Uuid.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"), groupId, "Cy",
                        "With item", "Body.", 1765000000, GroupNoticeAttachment(6, "Chair.lsl"),
                    ),
                    answered = false,
                ).contains("declined (this session)"))
    }

    private fun runMirrorCycle81A11yChecks() {
        // Map description (PR #7 §5 — PC form, never Android's "5 by 5").
        check("map-radar-logo c81-1: minimap description names the region",
            formatMinimapDescription("Ahern", 997, 1002) == "Minimap centered on current region Ahern")
        check("map-radar-logo c81-2: minimap description falls back to grid coords on null/blank name",
            formatMinimapDescription(null, 1000, 1001) == "Minimap centered on current region 1000, 1001" &&
                formatMinimapDescription("   ", 1000, 1001) == "Minimap centered on current region 1000, 1001")

        // Radar bearings — full words, 8 sectors (PR #7 §5).
        val bearings = listOf(
            Triple(0.0, 20.0, "North"), Triple(15.0, 15.0, "North-East"),
            Triple(20.0, 0.0, "East"), Triple(15.0, -15.0, "South-East"),
            Triple(0.0, -20.0, "South"), Triple(-15.0, -15.0, "South-West"),
            Triple(-20.0, 0.0, "West"), Triple(-15.0, 15.0, "North-West"),
        )
        check("map-radar-logo c81-3: radar bearings cover all 8 sectors",
            bearings.all { (dx, dy, word) -> directionWordFull(bearingDegrees(dx, dy)) == word })
        check("map-radar-logo c81-4: radar bearings hold the North boundaries (19.3/26.6/340.7/333.4 deg)",
            directionWordFull(bearingDegrees(3.5, 10.0)) == "North" &&
                directionWordFull(bearingDegrees(5.0, 10.0)) == "North-East" &&
                directionWordFull(bearingDegrees(-3.5, 10.0)) == "North" &&
                directionWordFull(bearingDegrees(-5.0, 10.0)) == "North-West")

        // Radar summary (PR #7 §5 — self 128,128,25).
        val self = Triple(128f, 128f, 25f)
        val idA = Uuid.fromString("11111111-1111-1111-1111-111111111111")
        val idB = Uuid.fromString("22222222-2222-2222-2222-222222222222")
        val idC = Uuid.fromString("33333333-3333-3333-3333-333333333333")
        val three = listOf(
            NearbyAvatar(idA, "Ada", 200, 128, 25, 72.0),
            NearbyAvatar(idB, "Bo", 140, 140, 25, 12.1),
            NearbyAvatar(idC, "Cy", 128, 200, 25, 39.6),
        )
        check("map-radar-logo c81-5: radar summary is empty-state honest with no one nearby",
            summarizeNearby(emptyList(), self) == "Region radar: 0 other avatars nearby")
        check("map-radar-logo c81-6: radar summary names count + nearest distance + bearing",
            summarizeNearby(three, self) == "Region radar: 3 avatars nearby, nearest 12 meters North-East")
        check("map-radar-logo c81-7: radar summary falls back to positions when the distance is null",
            summarizeNearby(listOf(NearbyAvatar(idA, "Ada", 128, 127, 25, null)), self) ==
                "Region radar: 1 avatar nearby, nearest 1 meter South")
        check("map-radar-logo c81-8: radar summary reads 'at current position' for dx = dy = 0",
            summarizeNearby(listOf(NearbyAvatar(idA, "Ada", 128, 128, 45, 20.0)), self) ==
                "Region radar: 1 avatar nearby, nearest 20 meters at current position")
        check("map-radar-logo c81-9: radar summary never invents a bearing when the self position is unknown",
            summarizeNearby(three, null) == "Region radar: 3 avatars nearby, nearest 12 meters" &&
                summarizeNearby(listOf(NearbyAvatar(idA, "Ada", 128, 127, 25, null)), null) ==
                "Region radar: 1 avatar nearby")

        // Logo lockup vectors (PR #7 §5).
        val (titleSp, subtitleSp) = lockupFontSizesSp(240f)
        check("map-radar-logo c81-10: logo lockup sizes hold the floor at 240 dp, double 100% to 200%, fall back on degenerate widths",
            titleSp >= 14f && subtitleSp >= 11f && subtitleSp == 11f &&
                lockupFontSizesSp(0f) == lockupFontSizesSp(256f) &&
                lockupFontSizesSp(Float.NaN) == lockupFontSizesSp(256f) &&
                kotlin.math.abs(scaledTextPx(titleSp, 2.75f, 2.0f) - 2f * scaledTextPx(titleSp, 2.75f, 1.0f)) < 0.001f &&
                kotlin.math.abs(scaledTextPx(subtitleSp, 2.75f, 2.0f) - 2f * scaledTextPx(subtitleSp, 2.75f, 1.0f)) < 0.001f)
        check("map-radar-logo c81-11: logo lockup colours hold 4.45 vs bg AND surf across the 24x6 matrix",
            PcPalettes.ALL.all { pal ->
                PcLayoutPacks.ALL.all { lay ->
                    val c = PcTheme.resolve(pal, lay)
                    val (title, subtitle) = resolveLockupTextColours(c.ink, c.ink2, c.bg, c.surf)
                    PcColorContrast.contrastRatio(title, c.bg) >= 4.45 &&
                        PcColorContrast.contrastRatio(title, c.surf) >= 4.45 &&
                        PcColorContrast.contrastRatio(subtitle, c.bg) >= 4.45 &&
                        PcColorContrast.contrastRatio(subtitle, c.surf) >= 4.45
                }
            })
        check("map-radar-logo c81-12: reduced-motion truth table (isReducedMotion / shouldAnimate)",
            isReducedMotion(0f) && !isReducedMotion(1f) &&
                !shouldAnimate(true, 0f) && !shouldAnimate(false, 1f) && shouldAnimate(true, 1f))
        check("map-radar-logo c81-13: logo content description — null stays null, Full upgrades, custom kept",
            resolveContentDescription(null, true) == null &&
                resolveContentDescription(LINKPOINT_LOGO_DESCRIPTION, true) == LINKPOINT_LOGO_FULL_DESCRIPTION &&
                resolveContentDescription(LINKPOINT_LOGO_DESCRIPTION, false) == LINKPOINT_LOGO_DESCRIPTION &&
                resolveContentDescription("Custom", true) == "Custom")
        check("map-radar-logo c81-14: minimap canvas carries its accessible name + live description",
            try {
                val panel = MinimapPanel("agni", "selftest")
                fun canvas(): javax.swing.JPanel? =
                    panel.components.filterIsInstance<javax.swing.JPanel>().firstOrNull {
                        it.accessibleContext.accessibleName == "Minimap"
                    }
                val named = canvas() != null
                panel.updateRegion(
                    RegionInfo("Ahern", null, regionHandle(1000, 1001), floatArrayOf(128f, 128f, 25f)),
                )
                named && canvas()?.accessibleContext?.accessibleDescription ==
                    "Minimap centered on current region Ahern"
            } catch (e: Exception) {
                false
            })
        check("map-radar-logo c81-15: directionWord keeps its abbreviated contract (not widened)",
            directionWord(0.0) == "N" && directionWord(45.0) == "NE" &&
                directionWord(180.0) == "S" && directionWord(315.0) == "NW")
        check("map-radar-logo c81-16: crystal / loader / hero image descriptions match the PR #7 defaults",
            CRYSTAL_LOADER_DESCRIPTION == "Loading" &&
                CRYSTAL_LOGO_DESCRIPTION == "Linkpoint crystal logo" &&
                TELEPORT_HERO_DESCRIPTION == "Teleport transition progress")
    }

    private fun runSessionScopeChecks() {
        val stubHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
                throw UnsupportedOperationException("selftest stub — no network")
            override suspend fun post(
                url: String, body: ByteArray, contentType: String,
                headers: Map<String, String>, timeoutMs: Int,
            ): HttpResponse = throw UnsupportedOperationException("selftest stub — no network")
        }
        // (1) One scope, two sessions — the bridge's re-login shape.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val first = ViewerSession(stubHttp, scope)
        val second = ViewerSession(stubHttp, scope)
        check("session scope: two sessions share one scope",
            first.state.value == ConnectionState.DISCONNECTED &&
                second.state.value == ConnectionState.DISCONNECTED && scope.isActive)
        // (2) logout() leaves the shared scope active for the next login.
        kotlinx.coroutines.runBlocking { first.logout() }
        check("session scope: logout leaves the shared scope active",
            scope.isActive && second.state.value == ConnectionState.DISCONNECTED)
        // (3) A failing child must not kill a SupervisorJob scope.
        val probe = scope.launch { throw RuntimeException("selftest probe") }
        kotlinx.coroutines.runBlocking { probe.join() }
        check("session scope: supervisor survives a failing child", scope.isActive)
        // (4) A panel-style scope is independent: cancelling it leaves the
        // session scope alone (mirrors Inventory/Search/VoicePanel stop()).
        val panelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        panelScope.cancel()
        check("session scope: cancelling a panel scope leaves the session scope active",
            scope.isActive && !panelScope.isActive)
        scope.cancel()
        check("session scope: scope cancels cleanly at shutdown", !scope.isActive)
    }

    private fun runSunShadowChecks() {
        fun closeTo(a: Float, b: Float) = abs(a - b) < 0.001f
        // ---- Sun shadows (design §6, E-7 sun shadows; mirror of
        // Android SunShadowTest, sessions 251/252/253, mirror cycle 39) ----
        // The viewer's power-law split formula (pipeline.cpp:10102–
        // 10134, first plane ×1.25), the BlurHappySize map size
        // (:969–979), the detail ≥ 1 gate (:9915), and the
        // RenderShadowSplits cap (:10196–10197). All expected values
        // below are hand-computed from the formula, not copied from a
        // run — the same vectors as the Android test. Float arithmetic:
        // 0.1f and the 255.9f range are not exact, so the hand-computed
        // (double) value differs from the Float result by up to ~5e-4
        // at plane 2; the local closeTo (1e-3) still pins the formula
        // to ~1e-5 relative.
        val sunUp = Vec3(0f, 0f, 1f)
        val sunLeft = Vec3(0f, 1f, 0f)
        /** Sun straight overhead: the light travels down −Z. */
        val sunDown = Vec3(0f, 0f, -1f)
        /** Sun on the horizon to the east: the light travels +X. */
        val sunEast = Vec3(1f, 0f, 0f)
        check("sun shadows: constants (4 cascades, gate at 1, splits default 3, scale 1.0, exponent 3/3/2, padding 1.25, epsilon 0.02)",
            SUN_CASCADES == 4 && SUN_SHADOW_DETAIL_MIN == 1 && SHADOW_SPLITS_DEFAULT == 3 &&
                closeTo(SHADOW_RESOLUTION_SCALE_DEFAULT, 1.0f) &&
                SHADOW_SPLIT_EXPONENT_DEFAULT == Vec3(3f, 3f, 2f) &&
                closeTo(SUN_FIRST_SPLIT_PADDING, 1.25f) && closeTo(SUN_SPLIT_APPLY_EPSILON, 0.02f))
        check("sun shadows: noon splits use the default exponent (hand-computed planes 5.123/32.0875/108.058/256)",
            run {
                val s = resolveSunShadowSplits(
                    0.1f, 256f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, sunDown, sunUp, sunLeft)
                closeTo(s.near, 0.1f) && closeTo(s.far, 256f) &&
                    closeTo(s.clipPlanes[0], 5.123046875f) && closeTo(s.clipPlanes[1], 32.0875f) &&
                    closeTo(s.clipPlanes[2], 108.05828125f) && closeTo(s.clipPlanes[3], 256f) &&
                    closeTo(s.fractions[1], 0.125f) && closeTo(s.fractions[2], 0.421875f) &&
                    closeTo(s.fractions[0], 0.019629f)
            })
        check("sun shadows: the exponent follows the light direction (overhead sxp 2, horizon sxp 1)",
            run {
                val overhead = resolveSunShadowSplits(
                    0.1f, 256f, 1100f, Vec3(1f, 2f, 1f), sunDown, sunUp, sunLeft)
                val horizon = resolveSunShadowSplits(
                    0.1f, 256f, 1100f, Vec3(1f, 2f, 1f), sunEast, sunUp, sunLeft)
                closeTo(overhead.clipPlanes[0], 20.1171875f) &&
                    closeTo(overhead.clipPlanes[1], 64.075f) &&
                    closeTo(overhead.clipPlanes[2], 144.04375f) &&
                    closeTo(overhead.clipPlanes[3], 256f) &&
                    closeTo(horizon.clipPlanes[0], 80.09375f) &&
                    closeTo(horizon.clipPlanes[1], 128.05f) &&
                    closeTo(horizon.clipPlanes[2], 192.025f) &&
                    closeTo(horizon.clipPlanes[3], 256f)
            })
        check("sun shadows: the default exponent is direction-inert (overhead == horizon planes)",
            run {
                val overhead = resolveSunShadowSplits(
                    0.1f, 256f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, sunDown, sunUp, sunLeft)
                val horizon = resolveSunShadowSplits(
                    0.1f, 256f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, sunEast, sunUp, sunLeft)
                overhead.clipPlanes.contentEquals(horizon.clipPlanes)
            })
        check("sun shadows: near/far clamps apply (0.001→0.01, 5→16; 10→4, 1000→512)",
            run {
                val s = resolveSunShadowSplits(
                    0.001f, 5f, 100f, SHADOW_SPLIT_EXPONENT_DEFAULT, sunDown, sunUp, sunLeft)
                val far = resolveSunShadowSplits(
                    10f, 1000f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, sunDown, sunUp, sunLeft)
                closeTo(s.near, 0.01f) && closeTo(s.far, 16f) && closeTo(s.clipPlanes[3], 16f) &&
                    closeTo(far.near, 4f) && closeTo(far.far, 512f)
            })
        check("sun shadows: planes are strictly increasing, fractions in [0,1] and increasing",
            run {
                val s = resolveSunShadowSplits(
                    0.1f, 256f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, sunDown, sunUp, sunLeft)
                s.clipPlanes.size == SUN_CASCADES && s.fractions.size == SUN_CASCADES - 1 &&
                    (0 until s.clipPlanes.size - 1).all { i ->
                        s.clipPlanes[i] < s.clipPlanes[i + 1] && s.fractions[i] in 0f..1f
                    } && s.fractions[0] < s.fractions[1] && s.fractions[1] < s.fractions[2]
            })
        check("sun shadows: BlurHappySize rounds down to 16 (1920→1936, 1080→1088, 1366→1376, 0→16, half scale)",
            blurHappySize(1920, 1.0f) == 1936 && blurHappySize(1080, 1.0f) == 1088 &&
                blurHappySize(1366, 1.0f) == 1376 && blurHappySize(100, 0.5f) == 64 &&
                blurHappySize(1920, 0.5f) == 976 && blurHappySize(0, 1.0f) == 16 &&
                blurHappySize(1920, SHADOW_RESOLUTION_SCALE_DEFAULT) == 1936)
        check("sun shadows: resolveOptions takes the max dimension for the square map (1920×1080→1936, 800×600→816)",
            run {
                val o = resolveSunShadowOptions(
                    1920, 1080, 0.1f, 256f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, sunDown, sunUp, sunLeft)
                val small = resolveSunShadowOptions(
                    800, 600, 0.1f, 256f, 1100f, SHADOW_SPLIT_EXPONENT_DEFAULT, sunDown, sunUp, sunLeft)
                o.mapSize == 1936 && o.splitFractions.size == 3 &&
                    closeTo(o.splitFractions[1], 0.125f) && small.mapSize == 816
            })
        check("sun shadows: the gate is off at 0, on at 1 and 2",
            !sunShadowsEnabled(0) && sunShadowsEnabled(1) && sunShadowsEnabled(2))
        check("sun shadows: the split cap follows j > splits (3→4, 2→3, 1→2, 0→1, clamped)",
            sunSplitCount(3) == 4 && sunSplitCount(2) == 3 && sunSplitCount(1) == 2 &&
                sunSplitCount(0) == 1 && sunSplitCount(10) == 4 && sunSplitCount(-1) == 1)
        check("sun shadows: the pinned viewer defaults (detail 2, splits 3, exponent 3/3/2, scale 1.0, bias −0.002, offset 0.01, bias error −0.007, noise −0.0001, error cutoff 5.0, FOV cutoff 0.8, gaussian 3/2/0, blur 1.4/4, far clip 256.0)",
            SUN_SHADOW_DEFAULTS.detail == 2 && SUN_SHADOW_DEFAULTS.splits == 3 &&
                SUN_SHADOW_DEFAULTS.splitExponent == Vec3(3f, 3f, 2f) &&
                closeTo(SUN_SHADOW_DEFAULTS.resolutionScale, 1.0f) &&
                closeTo(SUN_SHADOW_DEFAULTS.bias, -0.002f) &&
                closeTo(SUN_SHADOW_DEFAULTS.offset, 0.01f) &&
                closeTo(SUN_SHADOW_DEFAULTS.biasError, -0.007f) &&
                closeTo(SUN_SHADOW_DEFAULTS.offsetError, 0.0f) &&
                closeTo(SUN_SHADOW_DEFAULTS.noise, -0.0001f) &&
                closeTo(SUN_SHADOW_DEFAULTS.errorCutoff, 5.0f) &&
                closeTo(SUN_SHADOW_DEFAULTS.fovCutoff, 0.8f) &&
                SUN_SHADOW_DEFAULTS.gaussian == Vec3(3f, 2f, 0f) &&
                closeTo(SUN_SHADOW_DEFAULTS.blurSize, 1.4f) &&
                SUN_SHADOW_DEFAULTS.blurSamples == 4 &&
                SUN_SHADOW_DEFAULTS.blurDistFactor == 0 &&
                closeTo(SUN_SHADOW_DEFAULTS.projOffset, 0.0f) &&
                closeTo(SUN_SHADOW_DEFAULTS.projExponent, 0.5f) &&
                closeTo(SUN_SHADOW_DEFAULTS.farClip, 256.0f))
        // The apply state: first sync applies both, the same options do
        // not re-apply (hysteresis), a fraction move past epsilon does,
        // a map-size change does, and a detail flip toggles the caster
        // only — the trunk's in-place setShadowOptions / setShadowCaster
        // model, with no entity rebuild.
        val sunBase = SunShadowOptions(1936, floatArrayOf(0.019629f, 0.125f, 0.421875f))
        val sunSync = SunShadowSync()
        val sunR1 = sunSync.sync(sunBase, true)
        check("sun shadows: the sync applies options + caster on the first sync",
            sunR1.optionsApplied && sunR1.casterChanged &&
                sunR1.appliedOptions == sunBase && sunR1.appliedCaster)
        val sunR2 = sunSync.sync(sunBase, true)
        check("sun shadows: the same options do not re-apply (hysteresis) and the caster does not flip",
            !sunR2.optionsApplied && !sunR2.casterChanged)
        val sunSmall = SunShadowOptions(1936, floatArrayOf(0.02f, 0.125f, 0.421875f))
        val sunR3 = sunSync.sync(sunSmall, true)
        check("sun shadows: a fraction move inside epsilon does not re-apply (0.019629→0.02)",
            !sunR3.optionsApplied && !sunR3.casterChanged)
        val sunMoved = SunShadowOptions(1936, floatArrayOf(0.05f, 0.125f, 0.421875f))
        val sunR4 = sunSync.sync(sunMoved, true)
        check("sun shadows: a fraction move past epsilon re-applies (0.02→0.05)",
            sunR4.optionsApplied && !sunR4.casterChanged &&
                sunR4.appliedOptions == sunMoved)
        val sunResized = SunShadowOptions(1088, floatArrayOf(0.05f, 0.125f, 0.421875f))
        val sunR5 = sunSync.sync(sunResized, true)
        check("sun shadows: a map-size change re-applies (1936→1088)",
            sunR5.optionsApplied && sunR5.appliedOptions.mapSize == 1088)
        val sunR6 = sunSync.sync(sunResized, false)
        check("sun shadows: a detail flip toggles the caster only (no options re-apply)",
            !sunR6.optionsApplied && sunR6.casterChanged && !sunR6.appliedCaster)
        // The caster/receiver audit (design §6, E-7; trunk session 251):
        // prims + terrain + avatars + trees + grass cast and receive,
        // water neither casts nor receives as the trunk landed it
        // (buildWater() sets both flags false — the viewer DOES receive
        // on water; recorded trunk-vs-viewer deviation, corrected here
        // in mirror cycle 40), sky / clouds / stars / discs /
        // particles neither cast nor receive.
        check("sun shadows: the caster/receiver matrix (prims+terrain+avatar+tree+grass cast+receive, water neither casts nor receives, sky/clouds/stars/discs/particles neither)",
            SunShadowSubject.entries.all { subject ->
                val p = sunShadowParticipation(subject)
                when (subject) {
                    SunShadowSubject.PRIM, SunShadowSubject.TERRAIN, SunShadowSubject.AVATAR,
                    SunShadowSubject.TREE, SunShadowSubject.GRASS -> p.casts && p.receives
                    SunShadowSubject.WATER -> !p.casts && !p.receives
                    SunShadowSubject.SKY, SunShadowSubject.CLOUDS, SunShadowSubject.STARS,
                    SunShadowSubject.SUN_MOON_DISC, SunShadowSubject.PARTICLES -> !p.casts && !p.receives
                }
            })
        // The camera basis the formula needs is a real orthonormal basis
        // — at the default orbit pose and at a near-vertical pose (where
        // the up reference flips from world +Z to world +Y).
        check("sun shadows: the camera basis is orthonormal (default orbit + near-vertical poses)",
            run {
                fun basisOk(camera: OrbitCamera): Boolean {
                    val (up, left) = sunShadowCameraBasis(camera)
                    val at = (camera.target - camera.eye()).normalized()
                    return closeTo(up.length(), 1f) && closeTo(left.length(), 1f) &&
                        closeTo(up.dot(left), 0f) && closeTo(up.dot(at), 0f) &&
                        closeTo(left.dot(at), 0f)
                }
                val flat = OrbitCamera()
                val steep = OrbitCamera().apply { pitch = 1.52f }
                basisOk(flat) && basisOk(steep)
            })
        // Renderer wiring: construction is GL-free; no sun-shadow
        // options and no caster before the first sync; the level
        // defaults to 2 and is settable (Settings writes it).
        val sunRenderer = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        check("sun shadows: the renderer starts with no sun-shadow options and no caster",
            sunRenderer.lastSunShadowOptions == null && !sunRenderer.lastSunShadowCaster &&
                sunRenderer.shadowDetail == SHADOW_DETAIL_DEFAULT)
        sunRenderer.shadowDetail = 1
        check("sun shadows: the renderer shadow detail is settable to the sun-only level",
            sunRenderer.shadowDetail == 1)
    }
    private fun runMeshLodChecks() {
    // ---- Mesh LOD policy (design §6; mirror of Android MeshLodTest + MeshFetcherTest, sessions 234/235) ----
    // The resolver is a pure port (MeshLod.kt); the fetcher checks run
    // the bridge MeshLodFetcher against a two-LOD fixture asset built
    // with a minimal binary-LLSD writer (same shape as the Android
    // test's MeshB). No network: the fake Http answers from memory.
    // Radius 1, lodFactor 1: tan = 1/distance.
    check("lod: closest is highest detail",
        MeshLod.selectDetail(1f, 1f) == 3 && MeshLod.selectDetail(4f, 1f) == 3 &&
            MeshLod.selectLodName(4f, 1f) == "high_lod")
    check("lod: detail steps down with distance",
        MeshLod.selectDetail(4.2f, 1f) == 2 && MeshLod.selectDetail(15f, 1f) == 2 &&
            MeshLod.selectDetail(16f, 1f) == 1 && MeshLod.selectDetail(16.7f, 1f) == 1 &&
            MeshLod.selectDetail(100f, 1f) == 0 && MeshLod.selectLodName(100f, 1f) == "lowest_lod")
    check("lod: rounding to hundredths moves the boundary",
        MeshLod.selectDetail(29f, 1f) == 0 && MeshLod.selectDetail(28f, 1f) == 1 &&
            MeshLod.selectDetail(16f, 1f) == 1)
    check("lod: lodFactor scales the apparent angle",
        MeshLod.selectDetail(8f, 1f, 1f) == 2 && MeshLod.selectDetail(8f, 1f, 2f) == 3 &&
            MeshLod.selectDetail(8f, 1f, 0.1f) == 0)
    check("lod: radius scales the apparent angle",
        MeshLod.selectDetail(40f, 10f) == 3 && MeshLod.selectDetail(40f, 1f) == 0)
    check("lod: degenerate inputs are safe",
        MeshLod.selectDetail(0f, 1f) == 3 && MeshLod.selectDetail(-5f, 1f) == 3 &&
            MeshLod.selectDetail(Float.NaN, 1f) == 3 &&
            MeshLod.selectDetail(10f, 0f) == 0 && MeshLod.selectDetail(10f, -1f) == 0 &&
            MeshLod.selectDetail(1f, 1f, 0f) == 0 && MeshLod.selectDetail(1f, 1f, -3f) == 0)
    check("lod: names map detail to header keys",
        MeshLod.lodName(0) == "lowest_lod" && MeshLod.lodName(1) == "low_lod" &&
            MeshLod.lodName(2) == "medium_lod" && MeshLod.lodName(3) == "high_lod" &&
            MeshLod.lodName(-1) == "lowest_lod" && MeshLod.lodName(99) == "high_lod")
    check("lod: defaults match the viewer",
        MeshLod.DEFAULT_LOD_FACTOR == 1.0f &&
            MeshLod.DETAIL_THRESHOLDS.contentEquals(floatArrayOf(0.03f, 0.06f, 0.24f, 3.0f)))
    // Radius rule (trunk choice): radius is 0.5·|scale| — a 2 m scale
    // subtends like radius 1, a zero scale subtends nothing.
    check("lod: meshLodFor uses half the scale length as the radius",
        meshLodFor(4f, Vec3(2f, 0f, 0f)) == "high_lod" &&
            meshLodFor(100f, Vec3(2f, 0f, 0f)) == "lowest_lod" &&
            meshLodFor(1f, Vec3(0f, 0f, 0f)) == "lowest_lod")
    // MeshLodFetcher: download-once / decode-per-LOD (Android
    // MeshFetcherTest vectors, ported). The fixture asset carries two
    // LODs: high = 2 triangles, lowest = 1.
    class MeshB {
        val out = java.io.ByteArrayOutputStream()
        fun raw(vararg b: Int) = apply { b.forEach { out.write(it) } }
        fun i32(v: Int) = apply { out.write(java.nio.ByteBuffer.allocate(4).putInt(v).array()) }
        fun key(k: String) = apply { raw('k'.code).i32(k.length); out.write(k.toByteArray()) }
        fun int(v: Int) = apply { raw('i'.code).i32(v) }
        fun real(v: Double) = apply { raw('r'.code); out.write(java.nio.ByteBuffer.allocate(8).putDouble(v).array()) }
        fun bin(b: ByteArray) = apply { raw('b'.code).i32(b.size); out.write(b) }
        fun map(n: Int) = raw('{'.code).i32(n)
        fun endMap() = raw('}'.code)
        fun arr(n: Int) = raw('['.code).i32(n)
        fun endArr() = raw(']'.code)
        fun bytes() = out.toByteArray()
    }
    fun lodU16s(vararg v: Int): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        for (x in v) { o.write(x and 0xFF); o.write(x ushr 8) }
        return o.toByteArray()
    }
    fun lodDeflate(b: ByteArray): ByteArray {
        val d = java.util.zip.Deflater(); d.setInput(b); d.finish()
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end(); return out.toByteArray()
    }
    fun lodSubmesh(tris: IntArray): ByteArray {
        val verts = intArrayOf(0, 0, 0, 65535, 0, 0, 0, 65535, 0, 65535, 65535, 0)
        return MeshB().arr(1).map(5)
            .key("Position").bin(lodU16s(*verts))
            .key("Normal").bin(lodU16s(32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535))
            .key("TexCoord0").bin(lodU16s(0, 0, 65535, 0, 0, 65535, 65535, 65535))
            .key("TriangleList").bin(lodU16s(*tris))
            .key("PositionDomain").map(2)
            .key("Min").arr(3).real(-0.5).real(-0.5).real(-0.5).endArr()
            .key("Max").arr(3).real(0.5).real(0.5).real(0.5).endArr()
            .endMap().endMap().endArr().bytes()
    }
    fun lodTwoLodAsset(): ByteArray {
        val high = lodDeflate(lodSubmesh(intArrayOf(0, 1, 2, 1, 3, 2)))
        val low = lodDeflate(lodSubmesh(intArrayOf(0, 1, 2)))
        val header = MeshB().map(2)
            .key("high_lod").map(2).key("offset").int(0).key("size").int(high.size).endMap()
            .key("lowest_lod").map(2).key("offset").int(high.size).key("size").int(low.size).endMap()
            .endMap().bytes()
        return header + high + low
    }
    fun lodHttp(asset: ByteArray, gets: IntArray, status: Int = 200): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse {
            if (url.contains("mesh_id=")) { gets[0]++; return HttpResponse(status, asset) }
            return HttpResponse(404, ByteArray(0))
        }
        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int): HttpResponse =
            HttpResponse(404, ByteArray(0))
    }
    val lodId = Uuid(0L, 42L)
    run {
        val gets = intArrayOf(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val f = MeshLodFetcher(lodHttp(lodTwoLodAsset(), gets), scope, { "http://sim.test/GetMesh2" })
            val d = kotlinx.coroutines.runBlocking { f.request(lodId)!!.await().getOrThrow() }
            check("lod fetcher: request decodes highest by default, one download",
                d.lod == "high_lod" && d.faces.single().indices.size / 3 == 2 &&
                    f.peek(lodId) === d && gets[0] == 1)
            val low = f.peek(lodId, "lowest_lod")
            check("lod fetcher: peek decodes the requested LOD from the same download",
                low != null && low.lod == "lowest_lod" &&
                    low.faces.single().indices.size / 3 == 1 &&
                    f.peek(lodId, "lowest_lod") === low && gets[0] == 1)
            check("lod fetcher: a missing LOD falls back to the highest available",
                f.peek(lodId, "medium_lod")?.lod == "high_lod" && gets[0] == 1)
        } finally { scope.cancel() }
    }
    run {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val f = MeshLodFetcher(lodHttp(lodTwoLodAsset(), intArrayOf(0)), scope, { "http://sim.test/GetMesh2" })
            check("lod fetcher: peek before any request is null",
                f.peek(lodId) == null && f.peek(lodId, "lowest_lod") == null)
        } finally { scope.cancel() }
    }
    run {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val f = MeshLodFetcher(lodHttp(ByteArray(0), intArrayOf(0), 404), scope, { "http://sim.test/GetMesh2" })
            val failed = kotlinx.coroutines.runBlocking { f.request(lodId)!!.await().isFailure }
            check("lod fetcher: failed download reports failure",
                failed && f.peek(lodId) == null && f.failure(lodId) != null)
        } finally { scope.cancel() }
    }
    }

    private fun runAccessibilityChecks() {
        // ---- U-74 Accessibility pack (design §14; mirror cycle 43) ----
        // The WinUI 3 shell spec (u74-accessibility-spec.md, §§0–15) is
        // the reference; the vectors below are its §10 T1–T20 in bridge
        // form, plus the §2 row states, the §3 cue table, the §4 remap
        // rules and the §8 capability keys. No live leg: the base half
        // has not landed, so nothing here contacts a session.
        fun closeTo(a: Float, b: Float) = kotlin.math.abs(a - b) < 0.001f

        // T1 — fresh-install defaults: no file exists, nothing is created by a load.
        val tmpDir = java.io.File(System.getProperty("java.io.tmpdir"), "lp-a11y-selftest-${System.currentTimeMillis()}")
        tmpDir.mkdirs()
        try {
            val missing = AccessibilityStore.loadSettings("agni", "Selftest Resident", tmpDir)
            check("accessibility: fresh install defaults are system/off/false/false/unavailable",
                missing == AccessibilitySettings.DEFAULT &&
                    missing.textScale == TextScale.SYSTEM &&
                    missing.colourblind == ColourblindPreset.OFF &&
                    !missing.highContrast && !missing.reduceMotion &&
                    missing.captionsMode == AccessibilitySettings.CAPTIONS_UNAVAILABLE)
            check("accessibility: a load creates no file (T1)",
                !AccessibilityStore.settingsFile("agni", "Selftest Resident", tmpDir).exists())

            // T2/T3 — text-scale math, computed from the spec's §10 fixtures.
            check("accessibility: text scale Large is 1.25x (16pt -> 20.0, 14pt -> 17.5, 12pt -> 15.0)",
                closeTo(TextScale.LARGE.scaled(16f), 20.0f) &&
                    closeTo(TextScale.LARGE.scaled(14f), 17.5f) &&
                    closeTo(TextScale.LARGE.scaled(12f), 15.0f))
            check("accessibility: text scale Extra Large is 1.50x (16pt -> 24.0, 14pt -> 21.0, 12pt -> 18.0)",
                closeTo(TextScale.EXTRA_LARGE.scaled(16f), 24.0f) &&
                    closeTo(TextScale.EXTRA_LARGE.scaled(14f), 21.0f) &&
                    closeTo(TextScale.EXTRA_LARGE.scaled(12f), 18.0f))
            check("accessibility: text scale System is 1.0x (identity)",
                closeTo(TextScale.SYSTEM.scaled(16f), 16f))

            // T13 — migration: the bridge never had the `largeType`
            // checkbox (zero hits in pc-seed), so there is nothing to
            // migrate here; an unknown `largeType` key in a foreign file
            // is ignored by the fail-safe parse and never re-asserts.
            val foreign = AccessibilitySettings.parse(
                "# linkpoint-accessibility-settings v1\nlargeType=true\ntext_scale=large\n",
            )
            check("accessibility: a foreign largeType key is ignored, the scale still parses (T13)",
                foreign.textScale == TextScale.LARGE && foreign == AccessibilitySettings.DEFAULT.copy(textScale = TextScale.LARGE))

            // T14 — file round-trip + fail-safe parse.
            val stored = AccessibilitySettings(
                colourblind = ColourblindPreset.DEUTAN,
                textScale = TextScale.EXTRA_LARGE,
                reduceMotion = true,
            )
            check("accessibility: serialise -> parse round-trips (T14)",
                AccessibilitySettings.parse(stored.serialize()) == stored)
            AccessibilityStore.saveSettings(stored, "agni", "Selftest Resident", tmpDir)
            check("accessibility: store round-trips through the per-account file (T14)",
                AccessibilityStore.loadSettings("agni", "Selftest Resident", tmpDir) == stored)
            val corrupt = AccessibilitySettings.parse(
                "# linkpoint-accessibility-settings v1\ncolourblind=banana\ntext_scale=nope\nreduce_motion=maybe\nunknown_key=zzz\n",
            )
            check("accessibility: corrupt values fail safe to the defaults, unknown keys ignored (T14)",
                corrupt == AccessibilitySettings.DEFAULT)
            val captionsForced = AccessibilitySettings.parse(
                "# linkpoint-accessibility-settings v1\ncaptions_mode=on\n",
            )
            check("accessibility: captions_mode never stores another value in v1 (T12/D-U74-S5)",
                captionsForced.captionsMode == AccessibilitySettings.CAPTIONS_UNAVAILABLE)
            val hcForced = AccessibilitySettings.parse(
                "# linkpoint-accessibility-settings v1\nhigh_contrast=true\n",
            )
            check("accessibility: a stored high_contrast=true parses (the file holds the field) but the toggle never writes it",
                hcForced.highContrast)

            // §2 row states — the M2 shape, pinned so a later edit does
            // not silently flip a row live.
            check("accessibility: the seven capability keys match spec §8 (4 live, high contrast + captions false)",
                ACCESSIBILITY_CAPABILITIES.size == 7 &&
                    ACCESSIBILITY_CAPABILITIES["accessibility_text_scale"] == true &&
                    ACCESSIBILITY_CAPABILITIES["accessibility_colourblind"] == true &&
                    ACCESSIBILITY_CAPABILITIES["accessibility_high_contrast"] == false &&
                    ACCESSIBILITY_CAPABILITIES["accessibility_reduce_motion"] == true &&
                    ACCESSIBILITY_CAPABILITIES["accessibility_remap"] == true &&
                    ACCESSIBILITY_CAPABILITIES["accessibility_comfort_fov"] == true &&
                    ACCESSIBILITY_CAPABILITIES["accessibility_captions"] == false &&
                    !ACCESSIBILITY_CAPABILITIES.containsKey("large_type"))
            check("accessibility: comfort FOV Standard is the official CameraAngle, 60 degrees",
                closeTo(COMFORT_FOV_STANDARD_RADIANS, 1.047197551f) &&
                    closeTo(fovDegrees(COMFORT_FOV_STANDARD_RADIANS), 60f))

            // T10 — Director smoothing gate: 0.15 s at 60 fps is 0.1052; reduce motion ON snaps it to 0.
            check("accessibility: Director smoothing factor is 0.1052 at 60 fps with reduce motion OFF (T10)",
                closeTo(directorLockSmoothingFactor(false), 0.1052f))
            check("accessibility: Director smoothing factor is 0 with reduce motion ON (T10)",
                directorLockSmoothingFactor(true) == 0f)

            // §3 — the M2 chat cue table (one Okabe-Ito mapping, D-U74-3).
            check("accessibility: cue table — preset recolours other/self/object to #0072B2/#009E73/#E69F00",
                AccessibilityCues.chatNameColor(ChatCueKind.OTHER_AVATAR, ColourblindPreset.PROTAN) == AccessibilityCues.PRESET_OTHER_AVATAR &&
                    AccessibilityCues.chatNameColor(ChatCueKind.SELF, ColourblindPreset.DEUTAN) == AccessibilityCues.PRESET_SELF &&
                    AccessibilityCues.chatNameColor(ChatCueKind.OBJECT, ColourblindPreset.TRITAN) == AccessibilityCues.PRESET_OBJECT)
            check("accessibility: cue table — all three presets share the one mapping (D-U74-3)",
                AccessibilityCues.chatNameColor(ChatCueKind.OTHER_AVATAR, ColourblindPreset.PROTAN) ==
                    AccessibilityCues.chatNameColor(ChatCueKind.OTHER_AVATAR, ColourblindPreset.TRITAN))
            check("accessibility: cue table — defaults are the bridge's outgoing green / object blue, system never recoloured",
                AccessibilityCues.chatNameColor(ChatCueKind.SELF, ColourblindPreset.OFF) == AccessibilityCues.DEFAULT_SELF &&
                    AccessibilityCues.chatNameColor(ChatCueKind.OBJECT, ColourblindPreset.OFF) == AccessibilityCues.DEFAULT_OBJECT &&
                    AccessibilityCues.chatNameColor(ChatCueKind.SYSTEM, ColourblindPreset.PROTAN) == null &&
                    AccessibilityCues.chatNameColor(ChatCueKind.OTHER_AVATAR, ColourblindPreset.OFF) == null)
            val split = AccessibilityCues.splitChatLine("[12:34:56] Some Resident: hello there")
            check("accessibility: chat line splits into timestamp + name + body spans",
                split != null && split.timestamp == "[12:34:56] " && split.name == "Some Resident" && split.body == ": hello there")
            val splitObject = AccessibilityCues.splitChatLine("[12:34:56] Box (object): beep")
            check("accessibility: object lines keep the (object) suffix in the name span",
                splitObject != null && splitObject.name == "Box (object)")
            check("accessibility: system lines have no name span to recolour",
                AccessibilityCues.splitChatLine("[12:34:56] * grid restarts in 5 minutes") == null)

            // §4 — keyboard remap: defaults, hold/toggle, conflicts, persistence.
            val remap = KeyboardRemap.DEFAULT
            check("accessibility: remap defaults are WASD + QE and nothing else (T7 fixture)",
                remap.keyFor("Walk forward") == "KeyW" &&
                    remap.keyFor("Walk back") == "KeyS" &&
                    remap.keyFor("Strafe left") == "KeyA" &&
                    remap.keyFor("Strafe right") == "KeyD" &&
                    remap.keyFor("Turn left") == "KeyQ" &&
                    remap.keyFor("Turn right") == "KeyE" &&
                    remap.keyFor("Jump") == null &&
                    remap.keyFor("Push to talk") == null)
            check("accessibility: remap defaults are all HOLD",
                REMAP_AVATAR_ACTIONS.all { remap.modeFor(it.label) == RemapHoldMode.HOLD })
            check("accessibility: exactly the toggleable actions take a toggle (Walk, fly, run, mouselook, orbit, PTT)",
                REMAP_AVATAR_ACTIONS.filter { it.toggleable }.map { it.label }.toSet() == setOf(
                    "Walk forward", "Walk back", "Fly up", "Fly down", "Run",
                    "Mouselook", "Camera orbit", "Push to talk",
                ) && REMAP_AVATAR_ACTIONS.first { it.label == "Jump" }.toggleable == false)
            check("accessibility: no CmdLine keybinding exists anywhere in the remap table (T18/K-U74-7)",
                REMAP_AVATAR_ACTIONS.none { it.label.startsWith("/") || it.label.startsWith("CmdLine") })
            val conflicted = remap.conflictingAction("KeyS", "Walk forward")
            check("accessibility: rebind to a taken key names the other action (T7)",
                conflicted == "Walk back")
            val swapped = remap.applyRebind("Walk forward", "KeyS", RemapConflictResolution.SWAP)
            check("accessibility: Swap exchanges the two bindings (T7)",
                swapped.keyFor("Walk forward") == "KeyS" && swapped.keyFor("Walk back") == "KeyW")
            val replaced = remap.applyRebind("Walk forward", "KeyS", RemapConflictResolution.REPLACE)
            check("accessibility: Replace steals the key and unbinds the other action (T7)",
                replaced.keyFor("Walk forward") == "KeyS" && replaced.keyFor("Walk back") == null)
            val cancelled = remap.applyRebind("Walk forward", "KeyS", RemapConflictResolution.CANCEL)
            check("accessibility: Cancel keeps the old binding (T7)",
                cancelled == remap)
            val unbound = remap.applyRebind("Walk forward", null, RemapConflictResolution.REPLACE)
            check("accessibility: unbinding shows Unbound, and a diff-only file drops back to the default",
                unbound.keyFor("Walk forward") == null && unbound.withBinding("Walk forward", "KeyW") == remap)
            val toggled = remap.withMode("Walk forward", RemapHoldMode.TOGGLE)
            check("accessibility: a toggle choice persists; HOLD is the default and is not stored",
                toggled.modeFor("Walk forward") == RemapHoldMode.TOGGLE &&
                    toggled.withMode("Walk forward", RemapHoldMode.HOLD) == remap)
            val pttShared = remap.withBinding("Push to talk", "KeyW")
            check("accessibility: push-to-talk sharing a key with a movement action warns (spec §4.4c)",
                pttShared.pushToTalkWarning() ==
                    "Push-to-talk shares a key with Walk forward — both will fire.")
            check("accessibility: no PTT warning when its key is free",
                remap.pushToTalkWarning() == null)
            val serialized = KeyboardRemap.serializeSections(toggled)
            val (roundTripped, dropped) = KeyboardRemap.parseSections(serialized)
            check("accessibility: remap sections round-trip through LLSD-XML (T14 shape)",
                roundTripped == toggled && dropped.isEmpty())
            ControllerMappingsStore.saveRemap(toggled, "agni", "Selftest Resident", tmpDir)
            check("accessibility: remap store round-trips through the per-account file",
                ControllerMappingsStore.loadRemap("agni", "Selftest Resident", tmpDir) == toggled)
            val unboundStored = remap.withBinding("Walk forward", null)
            ControllerMappingsStore.saveRemap(unboundStored, "agni", "Selftest Resident", tmpDir)
            check("accessibility: an explicitly unbound defaulted row round-trips through the file (sentinel on disk)",
                ControllerMappingsStore.loadRemap("agni", "Selftest Resident", tmpDir) == unboundStored)
            val (staleParsed, staleDropped) = KeyboardRemap.parseSections(
                "<key>keyboard</key><map><key>AVATAR</key><map>" +
                    "<key>Walk forward</key><string>KeyI</string>" +
                    "<key>Deleted action</key><string>KeyZ</string>" +
                    "<key>Jump</key><string>NotAKey</string>" +
                    "</map></map>",
            )
            check("accessibility: unknown labels and unknown key names are dropped, the good row survives",
                staleParsed.keyFor("Walk forward") == "KeyI" && staleDropped.size == 2)
            check("accessibility: VirtualKey names follow the spec's convention (KeyW, Space, ShiftLeft)",
                isValidVirtualKeyName("KeyW") && isValidVirtualKeyName("Space") &&
                    isValidVirtualKeyName("ShiftLeft") && !isValidVirtualKeyName("NotAKey") &&
                    !isValidVirtualKeyName("W"))
            check("accessibility: KeyEvent codes map to VirtualKey names (W -> KeyW, Space -> Space)",
                keyEventToVirtualKeyName(java.awt.event.KeyEvent.VK_W, java.awt.event.KeyEvent.KEY_LOCATION_STANDARD) == "KeyW" &&
                    keyEventToVirtualKeyName(java.awt.event.KeyEvent.VK_SPACE, java.awt.event.KeyEvent.KEY_LOCATION_STANDARD) == "Space" &&
                    keyEventToVirtualKeyName(java.awt.event.KeyEvent.VK_F13, java.awt.event.KeyEvent.KEY_LOCATION_STANDARD) == null)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    /** A recording stub Http for the bug-report checks: answers [status] to every POST and keeps the bodies. */
    private class StubBugReportHttp(var status: Int = 200) : Http {
        val posts = ArrayList<Pair<String, ByteArray>>()
        var throwOnPost: Boolean = false

        override suspend fun get(
            url: String, headers: Map<String, String>, timeoutMs: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int,
        ): HttpResponse {
            if (throwOnPost) throw RuntimeException("no route")
            posts.add(url to body)
            return HttpResponse(status, ByteArray(0))
        }
    }

    /**
     * The bug-report checks (mirror cycle 64 — Joe's order Dec 1,
     * 2026). Two halves: the core reporter exercised directly
     * (capture / flush / restore, porting the core DiagnosticsTest
     * vectors), and the bridge [BugReports] object against a temp
     * dir + stub Http (capture lands a file, flush prunes it, a 500
     * keeps it queued, restore reloads it, the toggle gates the send
     * but never the capture, MANUAL sends with the toggle off, the
     * handler installs). No network, no live endpoint — the stub
     * stands in for the not-yet-deployed Vercel ingest.
     */
    private fun runBugReportChecks() {
        // ---- Config: the two new fields round-trip; fresh defaults are ON + blank endpoint ----
        val cfg = AppConfig(bugReportsOn = false, bugReportEndpoint = "http://collector.test/report")
        val back = AppConfig.fromProperties(cfg.toProperties())
        check("br: bug-report settings round-trip (toggle off + endpoint override)", back == cfg)
        val fresh = AppConfig.fromProperties(Properties())
        check("br: fresh config defaults to automatic reports ON with a blank endpoint (the core default URL)",
            fresh.bugReportsOn && fresh.bugReportEndpoint.isEmpty())
        check("br: blank endpoint resolves to the core default; a non-blank override wins",
            BugReports.endpointFor(AppConfig()) == DiagnosticsReporter.DEFAULT_ENDPOINT &&
                BugReports.endpointFor(cfg) == "http://collector.test/report")

        // ---- Redactor: the core vectors (DiagnosticsTest) ----
        val dirty = "login failed password=hunter2 token: abc123 Authorization: Bearer xyz.session " +
            "session-id=deadbeef secure-session-id = cafef00d api_key \"k-1\" normal=visible"
        val clean = ReportRedactor.redact(dirty)
        check("br: redactor strips password/token/auth/session-id/api_key but keeps ordinary text",
            !clean.contains("hunter2") && !clean.contains("abc123") && !clean.contains("xyz.session") &&
                !clean.contains("deadbeef") && !clean.contains("cafef00d") && !clean.contains("k-1") &&
                clean.contains("normal=visible") && clean.contains("login failed"))
        val ordinary = "E/render: missing windlight preset A-12AM (region Ahern, agent 3 fps)"
        check("br: redactor leaves an ordinary render line untouched",
            ReportRedactor.redact(ordinary) == ordinary)

        // ---- Core reporter, direct: capture / flush / restore ----
        val stub = StubBugReportHttp()
        val buffer = LogBuffer()
        buffer.add("W/net: circuit dropped")
        val reporter = DiagnosticsReporter(stub, "http://collector.test/report", "windows", LINKPOINT_PC_VERSION, buffer)
        reporter.setContext("grid", "Second Life")
        reporter.setContext("region", "Ahern")
        reporter.setContext("session_id", "should-never-ship")
        val id = reporter.capture(BugReportKind.CRASH, "boom", throwable = IllegalStateException("bad state password=pw1"))
        check("br: capture queues one report", reporter.pendingCount == 1)
        val report = BugReportJson.decode(reporter.pendingJson().single())
        check("br: report carries its id, platform windows, the bridge version, kind CRASH, and the session context",
            report.id == id && report.platform == "windows" && report.appVersion == LINKPOINT_PC_VERSION &&
                report.kind == BugReportKind.CRASH && report.context["region"] == "Ahern")
        check("br: a secret-keyed context value is redacted, never shipped",
            report.context["session_id"] == "REDACTED")
        check("br: detail keeps the message but strips the password",
            report.detail.contains("bad state") && !report.detail.contains("pw1"))
        check("br: log tail carries the buffer line", report.logTail == listOf("W/net: circuit dropped"))
        val second = reporter.capture(BugReportKind.ERROR, "second")
        check("br: flush sends oldest first and drops on 2xx",
            kotlinx.coroutines.runBlocking { reporter.flush() } == 2 && reporter.pendingCount == 0 &&
                stub.posts.size == 2 && stub.posts[0].first == "http://collector.test/report" &&
                BugReportJson.decode(stub.posts[0].second.decodeToString()).id == id &&
                BugReportJson.decode(stub.posts[1].second.decodeToString()).id == second)
        val failing = DiagnosticsReporter(StubBugReportHttp(500), "http://collector.test/report", "windows", LINKPOINT_PC_VERSION)
        failing.capture(BugReportKind.CRASH, "boom")
        check("br: flush keeps the report queued on a 500",
            kotlinx.coroutines.runBlocking { failing.flush() } == 0 && failing.pendingCount == 1)
        val throwingHttp = StubBugReportHttp().apply { throwOnPost = true }
        val throwing = DiagnosticsReporter(throwingHttp, "http://collector.test/report", "windows", LINKPOINT_PC_VERSION)
        throwing.capture(BugReportKind.CRASH, "boom")
        check("br: flush keeps the report queued when the POST throws",
            kotlinx.coroutines.runBlocking { throwing.flush() } == 0 && throwing.pendingCount == 1)
        val source = DiagnosticsReporter(StubBugReportHttp(), "http://collector.test/report", "windows", LINKPOINT_PC_VERSION)
        val savedId = source.capture(BugReportKind.MANUAL, "from a crashed run")
        val saved = source.pendingJson()
        val restoredStub = StubBugReportHttp()
        val restored = DiagnosticsReporter(restoredStub, "http://collector.test/report", "windows", LINKPOINT_PC_VERSION)
        restored.restorePending(saved)
        restored.restorePending(saved)
        check("br: restore round-trips and dedupes by id", restored.pendingCount == 1)
        check("br: the restored report flushes with its original id",
            kotlinx.coroutines.runBlocking { restored.flush() } == 1 &&
                BugReportJson.decode(restoredStub.posts.single().second.decodeToString()).id == savedId)
        val garbage = DiagnosticsReporter(StubBugReportHttp(), "http://collector.test/report", "windows", LINKPOINT_PC_VERSION)
        garbage.restorePending(listOf("not json", "{}"))
        check("br: restore skips garbage", garbage.pendingCount == 0)

        // ---- Bridge object: files, toggle, manual, handler (temp dir, stub Http) ----
        val tmpDir = java.nio.file.Files.createTempDirectory("bug-reports-selftest").toFile()
        val savedDir = BugReports.reportsDir
        val savedLogFile = AppLog.file
        try {
            BugReports.reportsDir = File(tmpDir, "bug-reports")
            val stub2 = StubBugReportHttp(500) // 500 first, so the async post-capture flush cannot prune the file under the check
            val onConfig = AppConfig(bugReportsOn = true, bugReportEndpoint = "http://collector.test/report")
            BugReports.configure(stub2, onConfig)
            check("br: configure builds a windows reporter on the override endpoint",
                BugReports.reporterForTest()?.endpoint == "http://collector.test/report")
            AppLog.file = File(tmpDir, "linkpoint-pc.log")
            LpLog.buffer.clear()
            AppLog.info("selftest log line")
            check("br: AppLog.info writes the file AND the LpLog buffer",
                AppLog.file.readText().contains("selftest log line") &&
                    LpLog.buffer.tail().any { it == "I/pc: selftest log line" })
            // A file line from an earlier run (older than the buffer window) still reaches a report via the tail fold.
            LpLog.buffer.clear()
            AppLog.file.appendText("2026-12-02 06:00:00 [ERROR] old render failure\n")
            val crashId = BugReports.capture(BugReportKind.CRASH, "test crash", IllegalStateException("test crash password=hunter2"))
            // The capture fired a background flush on the 500 stub — wait
            // for that attempt to land BEFORE flipping the stub to 200,
            // or the background flush (not flushNow) would send + prune
            // the report and the check below would race it.
            check("br: the background flush attempted once on the 500 stub before the file checks",
                waitUntil(5000) { stub2.posts.size >= 1 })
            check("br: capture returns an id and lands one file in bug-reports/",
                crashId != null && BugReports.reportsDir.listFiles()?.size == 1)
            val filed = BugReportJson.decode(File(BugReports.reportsDir, "$crashId.json").readText())
            check("br: the filed report is redacted, carries the log-file tail line, platform windows, and the bridge version",
                !filed.detail.contains("hunter2") && filed.logTail.any { it.contains("old render failure") } &&
                    filed.platform == "windows" && filed.appVersion == LINKPOINT_PC_VERSION)
            stub2.status = 200
            check("br: flushNow posts to the stub and prunes the sent file",
                kotlinx.coroutines.runBlocking { BugReports.flushNow() } == 1 &&
                    BugReports.pendingCount() == 0 && BugReports.reportsDir.listFiles()?.isEmpty() == true &&
                    BugReportJson.decode(stub2.posts.last().second.decodeToString()).id == crashId)
            stub2.status = 500
            BugReports.capture(BugReportKind.ERROR, "kept on 500")
            check("br: a 500 keeps the report queued AND on disk",
                kotlinx.coroutines.runBlocking { BugReports.flushNow() } == 0 && BugReports.pendingCount() == 1 &&
                    BugReports.reportsDir.listFiles()?.size == 1)
            stub2.status = 200
            BugReports.configure(stub2, onConfig) // a fresh reporter: an empty memory queue
            check("br: a fresh reporter starts empty", BugReports.pendingCount() == 0)
            BugReports.restorePendingFromDisk()
            check("br: restore reloads the on-disk queue", BugReports.pendingCount() == 1)
            check("br: restore + flush sends the reloaded report and prunes it",
                kotlinx.coroutines.runBlocking { BugReports.flushNow() } == 1 && BugReports.pendingCount() == 0 &&
                    BugReports.reportsDir.listFiles()?.isEmpty() == true)
            val offConfig = AppConfig(bugReportsOn = false, bugReportEndpoint = "http://collector.test/report")
            BugReports.configure(stub2, offConfig)
            val offId = BugReports.capture(BugReportKind.ERROR, "toggle off")
            check("br: toggle OFF still captures + files the report",
                offId != null && BugReports.pendingCount() == 1)
            check("br: toggle OFF blocks the automatic flush",
                kotlinx.coroutines.runBlocking { BugReports.flushNow() } == 0 && BugReports.pendingCount() == 1)
            check("br: a forced flush still sends with the toggle OFF",
                kotlinx.coroutines.runBlocking { BugReports.flushNow(force = true) } == 1 && BugReports.pendingCount() == 0)
            val postsBeforeManual = stub2.posts.size
            val manualId = BugReports.manualReport("the 3D view went black")
            val manualSent = waitUntil(5000) { BugReports.pendingCount() == 0 }
            val manualPosted = if (stub2.posts.size > postsBeforeManual) {
                BugReportJson.decode(stub2.posts.last().second.decodeToString())
            } else {
                null
            }
            check("br: manual report is MANUAL kind with the user note, and sends even with the toggle OFF",
                manualId != null && manualSent && manualPosted != null &&
                    manualPosted.id == manualId && manualPosted.kind == BugReportKind.MANUAL &&
                    manualPosted.detail.contains("the 3D view went black"))
            BugReports.install(stub2, onConfig)
            check("br: install() registers a default uncaught-exception handler and marks the bridge installed",
                Thread.getDefaultUncaughtExceptionHandler() != null && BugReports.installed)
        } finally {
            BugReports.reportsDir = savedDir
            AppLog.file = savedLogFile
            LpLog.buffer.clear()
            tmpDir.deleteRecursively()
        }
    }

    /**
     * The post-crash popup checks (mirror cycle 84, PR #20 — spec
     * §7 vectors V2–V20, 59 checks). V1 is landing-time API
     * verification (compare endpoint: ahead 7 / behind 0, merge_base
     * == first parent d24b2cb3, all 9 blob SHAs match spec §1) —
     * recorded in STATE.md session 290 + docs/BUG-REPORTING-WINDOWS.md,
     * not faked as a runnable check: no GitHub API call runs from a
     * SelfTest. Everything below runs headless: the prompt gate, the
     * crash-path marker, dismiss/reopen/send through a stubbed
     * browser + clipboard, and the builder + sanitizer vectors ported
     * from the trunk's BugReportAndMatParserTest (V20 maps the six
     * trunk @Test names to the c84 checks). No network, no real
     * browser, no live endpoint — the stub Http answers 500, the
     * stub opener records the URL and returns true.
     */
    private fun runMirrorCycle84CrashPopupChecks() {
        // Local counter: every c84 check goes through this wrapper so
        // the V20 mapping check can prove the whole vector set ran.
        var c84Run = 0
        fun c84(name: String, ok: Boolean, detail: String = "") {
            c84Run++
            check("crash-popup c84-$c84Run: $name", ok, detail)
        }

        // ---- V2: the prompt gate (pure function) ----
        val crash = BugReport(
            id = "crash-1", epochMs = 1_700_000_000_000, platform = "windows",
            appVersion = LINKPOINT_PC_VERSION, kind = BugReportKind.CRASH, title = "boom",
        )
        val error = crash.copy(id = "err-1", kind = BugReportKind.ERROR)
        val manual = crash.copy(id = "man-1", kind = BugReportKind.MANUAL)
        c84("gate (V2): null pending crash never shows",
            !PcCrashPromptLogic.shouldShowPostCrashPopup(null, emptySet(), emptySet()))
        c84("gate (V2): ERROR-kind report never shows",
            !PcCrashPromptLogic.shouldShowPostCrashPopup(error, emptySet(), emptySet()))
        c84("gate (V2): MANUAL-kind report never shows",
            !PcCrashPromptLogic.shouldShowPostCrashPopup(manual, emptySet(), emptySet()))
        c84("gate (V2): unacknowledged CRASH shows",
            PcCrashPromptLogic.shouldShowPostCrashPopup(crash, emptySet(), emptySet()))
        c84("gate (V2): acknowledged id never shows",
            !PcCrashPromptLogic.shouldShowPostCrashPopup(crash, setOf("crash-1"), emptySet()))
        c84("gate (V2): GitHub-sent id never shows",
            !PcCrashPromptLogic.shouldShowPostCrashPopup(crash, emptySet(), setOf("crash-1")))
        c84("gate (V2): login in flight never shows",
            !PcCrashPromptLogic.shouldShowPostCrashPopup(crash, emptySet(), emptySet(), isLoginWorking = true))

        // ---- V3/V4/V5/V6/V7/V8: the crash path + popup state, in a temp dir ----
        val tmpDir = kotlin.io.path.createTempDirectory("lp-crash-popup").toFile()
        val savedDir = BugReports.reportsDir
        val savedLogFile = AppLog.file
        val savedStore = BugReports.promptConfigStore
        val savedOpener = BugReports.urlOpener
        val savedClipboard = BugReports.clipboardWriter
        val savedHandler = Thread.getDefaultUncaughtExceptionHandler()
        try {
            BugReports.reportsDir = File(tmpDir, "bug-reports")
            var promptConfig = AppConfig()
            BugReports.promptConfigStore = object : BugReports.PromptConfigStore {
                override fun load(): AppConfig = promptConfig
                override fun save(config: AppConfig): Boolean {
                    promptConfig = config
                    return true
                }
            }
            val stub = StubBugReportHttp(500)
            val onConfig = AppConfig(bugReportsOn = true, bugReportEndpoint = "http://collector.test/report")
            AppLog.file = File(tmpDir, "linkpoint-pc.log")
            LpLog.buffer.clear()

            // V3: the uncaught handler writes the marker + JSON before chaining.
            var previousSaw: Throwable? = null
            val recordingHandler = Thread.UncaughtExceptionHandler { _, t -> previousSaw = t }
            Thread.setDefaultUncaughtExceptionHandler(recordingHandler)
            BugReports.install(stub, onConfig)
            val boom = IllegalStateException(
                "boom password=MyTopSecretPassword! Authorization: Bearer abc123.token",
            )
            val t = Thread { throw boom }
            t.name = "selftest-crash-thread"
            t.start()
            t.join(5_000)
            val marker = BugReports.readUnacknowledgedCrashId()
            // A missing marker must fail checks, never abort the run.
            val markerId = marker ?: "missing-marker-id"
            val filed = marker?.let { File(BugReports.reportsDir, "$it.json") }
            c84("crash path (V3): the uncaught handler writes the M1 marker before chaining",
                marker != null)
            c84("crash path (V3): the crash report JSON exists on disk and is non-empty",
                filed != null && filed.isFile && filed.length() > 0)
            c84("crash path (V3): the previous handler is invoked with the same throwable",
                previousSaw === boom)
            val rawDisk = filed?.readText().orEmpty()
            c84("crash path (V3): the on-disk JSON carries no password or bearer token from the thrown message",
                !rawDisk.contains("MyTopSecretPassword!") && !rawDisk.contains("abc123.token"))
            // NOTE (B84-2, recorded not hidden): a bare capability URL
            // inside a thrown exception's message still reaches the
            // on-disk JSON — the core builds the trace from the
            // throwable and no bridge hook exists there. The bridge
            // scrub covers only strings it passes itself.
            val pending = BugReports.pendingCrashReport()
            c84("crash path (V3): the fresh reporter returns the crashed report and the gate is true",
                pending?.id == marker && pending != null &&
                    PcCrashPromptLogic.shouldShowPostCrashPopup(
                        pending, BugReports.promptAcknowledgedIds(), BugReports.promptGitHubSentIds(),
                    ))

            // V4: marker durability — AtomicFiles fsyncs before rename,
            // so no .tmp leftovers may remain after the handler's write.
            c84("marker durability (V4): the marker file holds exactly the crash id and no .tmp files remain",
                BugReports.readUnacknowledgedCrashId() == marker &&
                    (BugReports.reportsDir.listFiles()?.none { it.name.endsWith(".tmp") } == true))

            // V5: dismiss — popup state only, never a delete (T84-3).
            BugReports.dismissCrashPrompt(marker)
            c84("dismiss (V5): the prompt is gone after dismiss",
                BugReports.pendingCrashReport() == null)
            c84("dismiss (V5): the M1 marker file is gone",
                BugReports.readUnacknowledgedCrashId() == null)
            c84("dismiss (V5): the id is in the acknowledged set",
                marker != null && marker in BugReports.promptAcknowledgedIds())
            c84("dismiss (V5): the report JSON file STILL exists on disk",
                filed?.isFile == true)
            c84("dismiss (V5): the collector queue still holds the report",
                BugReports.pendingCount() == 1)

            // V6: dismiss-all (trunk behaviour) — a second crash, then no id.
            val secondId = BugReports.capture(BugReportKind.CRASH, "second crash")
            c84("dismiss-all (V6): no prompt remains after dismissing with no id",
                secondId != null && run {
                    BugReports.dismissCrashPrompt()
                    BugReports.pendingCrashReport() == null
                })
            c84("dismiss-all (V6): both crash ids are acknowledged",
                marker != null && secondId != null &&
                    marker in BugReports.promptAcknowledgedIds() &&
                    secondId in BugReports.promptAcknowledgedIds())

            // V7: reopen — the id leaves the set, the marker returns.
            BugReports.reopenCrashPrompt(markerId)
            c84("reopen (V7): the prompt returns for the reopened id",
                BugReports.pendingCrashReport()?.id == marker)
            c84("reopen (V7): the M1 marker is re-written with the id",
                BugReports.readUnacknowledgedCrashId() == marker)
            c84("reopen (V7): the id leaves the acknowledged set",
                marker !in BugReports.promptAcknowledgedIds())

            // V8: send — stubbed browser + clipboard; others acknowledged-only (T84-9).
            val thirdId = BugReports.capture(BugReportKind.CRASH, "third crash")
            var openedUrl: String? = null
            var clipboardText: String? = null
            BugReports.urlOpener = { url -> openedUrl = url; true }
            BugReports.clipboardWriter = { text -> clipboardText = text }
            val toSend = BugReports.pendingCrashReport()
            val result = toSend?.let { BugReports.sendCrashReportToGitHub(it, "repro: login then crash") }
            c84("send (V8): the browser opener receives the linkpoint-pc issues/new URL",
                result != null && result.launched &&
                    openedUrl?.startsWith("https://github.com/Kaleaon/linkpoint-pc/issues/new?title=") == true)
            c84("send (V8): the full Markdown is copied to the clipboard",
                clipboardText != null && clipboardText!!.contains("Linkpoint Bug Report (Windows)"))
            c84("send (V8): the sent id is in BOTH the sent and acknowledged sets",
                marker != null && marker in BugReports.promptGitHubSentIds() &&
                    marker in BugReports.promptAcknowledgedIds())
            c84("send (V8): the M1 marker is cleared",
                BugReports.readUnacknowledgedCrashId() == null)
            c84("send (V8): the OTHER pending crashes are acknowledged only, never GitHub-sent",
                secondId != null && thirdId != null &&
                    secondId in BugReports.promptAcknowledgedIds() &&
                    thirdId in BugReports.promptAcknowledgedIds() &&
                    secondId !in BugReports.promptGitHubSentIds() &&
                    thirdId !in BugReports.promptGitHubSentIds())
            c84("send (V8): no prompt remains after the send",
                BugReports.pendingCrashReport() == null)

            // ---- V9: popup copy honesty (source-asserted via the dialog's public constants) ----
            c84("popup copy (V9): the redaction line claims full sanitization for the GitHub payload only",
                PcCrashPromptDialog.REDACTION_LINE.contains("GitHub report is fully sanitized") &&
                    PcCrashPromptDialog.REDACTION_LINE.contains("capability URLs"))
            c84("popup copy (V9): the redaction line does NOT claim the collector copy is fully sanitized",
                PcCrashPromptDialog.REDACTION_LINE.contains("collector") &&
                    PcCrashPromptDialog.REDACTION_LINE.contains("not stripped"))

            // ---- V10/V11/V12/V13/V14/V15: builder + sanitizer (trunk vectors ported) ----
            val shortReport = BugReport(
                id = "20261202-windows-1-abcdef",
                epochMs = 1_700_000_000_000,
                platform = "windows",
                appVersion = LINKPOINT_PC_VERSION,
                kind = BugReportKind.CRASH,
                title = "Fatal crash on main: NullPointerException & <special> #chars?",
                detail = "Attempt to read field on https://sim.agni.lindenlab.com:12043/cap/secret-cap-token with session_id=mySecretSession\n" +
                    "java.lang.NullPointerException: password=superSecretPassword\n" +
                    "    at app.linkpoint.viewer.ui.LoginScreenKt.LoginScreen(LoginScreen.kt:120)\n" +
                    "    at app.linkpoint.viewer.MainActivity.onCreate(MainActivity.kt:42)",
                logTail = listOf("I/auth: Tried cap https://sim.example.com/cap/hidden-cap-999"),
                context = mapOf("grid" to "agni", "region" to "Ahern", "avatar" to "Test Resident"),
            )
            val payload = PcGitHubBugReportBuilder.build(
                shortReport,
                additionalNotes = "Tapped Log in with password=userNoteSecret & special=100%!",
                themeLabel = "polished/ink",
            )
            c84("builder (V10): short report URL targets Kaleaon/linkpoint-pc/issues/new",
                payload.issueUrl.startsWith("https://github.com/Kaleaon/linkpoint-pc/issues/new?title="))
            c84("builder (V10): short report is not truncated",
                !payload.isTruncated)
            val parsed = java.net.URI(payload.issueUrl)
            c84("builder (V10): the URL parses as a valid URI on the linkpoint-pc repo",
                parsed.host == "github.com" && parsed.path == "/Kaleaon/linkpoint-pc/issues/new" &&
                    !parsed.rawQuery.contains(" "))
            val params = parsed.rawQuery.split("&").associate { part ->
                val idx = part.indexOf('=')
                part.substring(0, idx) to java.net.URLDecoder.decode(
                    part.substring(idx + 1).replace("+", "%2B"), Charsets.UTF_8.name(),
                )
            }
            val decodedTitle = params["title"].orEmpty()
            val decodedBody = params["body"].orEmpty()
            c84("builder (V10): decoded title starts with [Fatal Crash] and round-trips the special chars",
                decodedTitle.startsWith("[Fatal Crash]") && decodedTitle.contains("& <special> #chars?"))
            c84("builder (V10): decoded body carries version, device, session, theme, and the stack frame — and no secret",
                decodedBody.contains(LINKPOINT_PC_VERSION) && decodedBody.contains(System.getProperty("os.name")) &&
                    decodedBody.contains("Ahern") && decodedBody.contains("polished/ink") &&
                    decodedBody.contains("LoginScreen.kt:120") &&
                    !decodedBody.contains("secret-cap-token") && !decodedBody.contains("mySecretSession") &&
                    !decodedBody.contains("superSecretPassword") && !decodedBody.contains("hidden-cap-999") &&
                    !decodedBody.contains("userNoteSecret"))

            val hugeFrames = buildString {
                appendLine("java.lang.RuntimeException: Deep recursion crash 🔥")
                repeat(350) { idx ->
                    appendLine("    at app.linkpoint.viewer.world.WorldRenderer.renderFrame_${idx}_🌍(WorldRenderer.kt:${100 + idx})")
                }
            }
            val truncatedPayload = PcGitHubBugReportBuilder.build(
                shortReport.copy(detail = hugeFrames),
                additionalNotes = "Reproduced on region crossing",
                maxEncodedUrlLength = 3_500,
            )
            c84("builder (V11): a 350-frame stack sets isTruncated and the URL stays within the 3,500 budget",
                truncatedPayload.isTruncated && truncatedPayload.issueUrl.length <= 3_500)
            val truncParams = java.net.URI(truncatedPayload.issueUrl).rawQuery.split("&").associate { part ->
                val idx = part.indexOf('=')
                part.substring(0, idx) to java.net.URLDecoder.decode(
                    part.substring(idx + 1).replace("+", "%2B"), Charsets.UTF_8.name(),
                )
            }
            val truncBody = truncParams["body"].orEmpty()
            c84("builder (V11): the truncated body names the stack truncation and keeps its fences balanced",
                truncBody.contains("Stack trace truncated") && Regex("```").findAll(truncBody).count() % 2 == 0)
            c84("builder (V11): the full Markdown keeps the last frame even when the URL body is truncated",
                truncatedPayload.fullMarkdown.contains("renderFrame_349"))

            val tailHeavy = shortReport.copy(
                logTail = List(10) {
                    "I/net: filler log line number $it with enough text to push the body over a tight budget 0123456789abcdef"
                },
                detail = "short stack\n    at app.linkpoint.viewer.MainActivity.onCreate(MainActivity.kt:42)",
            )
            val tailPayload = PcGitHubBugReportBuilder.build(tailHeavy, maxEncodedUrlLength = 1_500)
            c84("builder ladder (V12): over budget with the tail, fitting without it → truncated ONLY by the dropped tail, full stack kept",
                tailPayload.isTruncated && tailPayload.issueUrl.length <= 1_500 &&
                    tailPayload.body.contains("MainActivity.kt:42") &&
                    !tailPayload.body.contains("Recent Log Tail"))
            c84("builder ladder (V12): a report fitting with the tail is not truncated",
                !PcGitHubBugReportBuilder.build(shortReport).isTruncated)

            val longTitlePayload = PcGitHubBugReportBuilder.build(shortReport.copy(title = "x".repeat(200)))
            c84("builder title (V13): a 200-char title is sliced to ≤ 110 chars",
                longTitlePayload.title.length <= 110 && longTitlePayload.title.startsWith("[Fatal Crash]"))
            val surrogatePayload = PcGitHubBugReportBuilder.build(
                shortReport.copy(title = "💥".repeat(60) + " tail"),
            )
            c84("builder title (V13): the slice never splits a surrogate pair",
                !hasUnpairedSurrogate(surrogatePayload.title))

            // V14: the trunk's two sanitizer tests, inputs verbatim.
            val capUrl1 = "https://simhost-01.agni.lindenlab.com:12043/cap/9a8b7c6d-1111-2222-3333-444455556666/EventQueueGet"
            val capUrl2 = "http://grid.opensim.example.org:9000/CAPS/secret-seed-token-998877/"
            val rawSecrets = "POST $capUrl1 failed; fallback seed=$capUrl2\n" +
                "query=https://login.agni.lindenlab.com/cgi-bin/login.cgi?session_id=sec_sess_999&auth_token=tok_xyz_777\n" +
                "json={\"password\": \"JsonSecretPassword!\", \"secure_session_id\": \"deadbeef-cafe-1234\", \"agent_access_token\": \"agt_secret_42\"}\n" +
                "xml=<member><name>passwd</name><value><string>\$1\$md5secretvalue</string></value></member>\n" +
                "llsd=<key>session_id</key><string>llsd-secret-session-uuid</string>"
            val cleanSecrets = PcGitHubSanitizer.sanitize(rawSecrets)
            c84("sanitizer (V14): cap URLs (agni + OpenSim CAPS) are redacted",
                !cleanSecrets.contains("9a8b7c6d-1111-2222-3333-444455556666") &&
                    !cleanSecrets.contains("secret-seed-token-998877") &&
                    cleanSecrets.contains("[REDACTED_CAP_URL]"))
            c84("sanitizer (V14): query secrets, JSON secrets, XML-RPC and LLSD secrets are redacted",
                !cleanSecrets.contains("sec_sess_999") && !cleanSecrets.contains("tok_xyz_777") &&
                    !cleanSecrets.contains("JsonSecretPassword!") && !cleanSecrets.contains("deadbeef-cafe-1234") &&
                    !cleanSecrets.contains("agt_secret_42") && !cleanSecrets.contains("md5secretvalue") &&
                    !cleanSecrets.contains("llsd-secret-session-uuid"))
            val cleanLogin = PcGitHubSanitizer.sanitize(
                "Login failed for alice@example.com at https://user:supersecret@grid.example.com " +
                    "with password=myPass123 token=abcdef123456 Bearer eyJhbGciOiJIUzI1NiJ9.payload " +
                    "from 203.0.113.42 (local 127.0.0.1)",
            )
            c84("sanitizer (V14): Bearer token, password, token, email, userinfo and public IP are redacted; loopback survives",
                !cleanLogin.contains("alice@example.com") && !cleanLogin.contains("supersecret") &&
                    !cleanLogin.contains("myPass123") && !cleanLogin.contains("abcdef123456") &&
                    !cleanLogin.contains("eyJhbGciOiJIUzI1NiJ9") && !cleanLogin.contains("203.0.113.42") &&
                    cleanLogin.contains("[REDACTED]") && cleanLogin.contains("[REDACTED_EMAIL]") &&
                    cleanLogin.contains("[REDACTED_IP]") && cleanLogin.contains("127.0.0.1"))

            // V15: the bridge fingerprint rule (kind|title|detail, first 12 hex of SHA-256).
            val fp1 = PcGitHubBugReportBuilder.fingerprint(BugReportKind.CRASH, shortReport.title, shortReport.detail)
            val fp2 = PcGitHubBugReportBuilder.fingerprint(BugReportKind.CRASH, shortReport.title, "different detail")
            val fp3 = PcGitHubBugReportBuilder.fingerprint(BugReportKind.CRASH, "different title", shortReport.detail)
            c84("fingerprint (V15): 12 lowercase hex chars",
                fp1.length == 12 && fp1.all { it in '0'..'9' || it in 'a'..'f' })
            c84("fingerprint (V15): same kind+title+detail → same fingerprint",
                fp1 == PcGitHubBugReportBuilder.fingerprint(BugReportKind.CRASH, shortReport.title, shortReport.detail))
            c84("fingerprint (V15): different detail or title → different fingerprint",
                fp1 != fp2 && fp1 != fp3)

            // ---- V16: the manual report ----
            val sentBefore = BugReports.promptGitHubSentIds().size
            val manualResult = BugReports.createAndSendManualBugReportToGitHub(
                "Login window flickers", "It flickers when I resize", themeLabel = "polished/ink",
            )
            c84("manual report (V16): the manual GitHub send launches with a title derived from the summary",
                manualResult != null && manualResult.launched &&
                    manualResult.payload.title.contains("Login window flickers"))
            c84("manual report (V16): the manual report is marked GitHub-sent",
                BugReports.promptGitHubSentIds().size == sentBefore + 1)
            val blankResult = BugReports.createAndSendManualBugReportToGitHub("   ", "notes only")
            c84("manual report (V16): a blank summary falls back to 'Bug report from Linkpoint PC v<version>'",
                blankResult != null && blankResult.payload.title.contains("Bug report from Linkpoint PC v$LINKPOINT_PC_VERSION"))

            // ---- V17: Upload honesty — the collector is not deployed (T84-10) ----
            val flushed = kotlinx.coroutines.runBlocking { BugReports.flushNow() }
            c84("upload honesty (V17): flushNow() against the not-yet-deployed collector returns 0 sent",
                flushed == 0)
            c84("upload honesty (V17): the queue still holds every report (nothing silently dropped)",
                BugReports.pendingCount() == 5)

            // ---- V18: no wrong repo ----
            c84("no wrong repo (V18): the builder defaults to Kaleaon/linkpoint-pc and the issue URL is on that repo",
                PcGitHubBugReportBuilder.DEFAULT_OWNER_REPO == "Kaleaon/linkpoint-pc" &&
                    payload.issueUrl.startsWith("https://github.com/Kaleaon/linkpoint-pc/issues/new"))
            c84("no wrong repo (V18): no payload field names Linkpoint-Android",
                !payload.issueUrl.contains("Linkpoint-Android") && !payload.body.contains("Linkpoint-Android") &&
                    !payload.fullMarkdown.contains("Linkpoint-Android") && !payload.title.contains("Linkpoint-Android"))

            // ---- V19: no schema-v1 break ----
            val decodedCrash = runCatching { filed?.readText()?.let { BugReportJson.decode(it) } }.getOrNull()
            c84("schema v1 (V19): the queued crash JSON decodes as bug-report schema v1 with its id/title/kind intact",
                decodedCrash != null && decodedCrash.schema == 1 && decodedCrash.id == marker &&
                    decodedCrash.kind == BugReportKind.CRASH &&
                    decodedCrash.title.startsWith("Uncaught exception"))
            c84("schema v1 (V19): the M1 marker lives as unacknowledged-crash-id.txt, never as JSON in the queue (T84-2)",
                BugReports.unacknowledgedCrashMarkerFile().name == "unacknowledged-crash-id.txt" &&
                    (BugReports.reportsDir.listFiles()?.none { it.name == "unacknowledged-crash-id.json" } == true))

            // ---- V20: the six trunk @Test names, mirrored or excluded-with-reason ----
            // sanitizerRedactsSecretsTokensEmailsAndPublicIps → c84-46;
            // sanitizerRedactsCapabilityUrlsSessionIdsJsonSecretsAndXmlRpcCredentials → c84-44/45;
            // githubBugReportBuilderGeneratesValidUrlEncodedIssueAndTruncatesHugeStackTracesSafely → c84-32..43;
            // crashPromptShowsOnlyForUnacknowledgedCrash → c84-1..7 + c84-12;
            // crashPromptDismissesAndReopens → c84-14..23;
            // manualReportSendsToGitHub → c84-50..52.
            // This check proves the whole vector set ran: it is the 59th
            // c84 call, so 58 must already have run when it evaluates.
            c84("trunk mapping (V20): all six trunk @Test names are mirrored above (58 checks before this one)",
                c84Run == 58)
        } finally {
            BugReports.reportsDir = savedDir
            AppLog.file = savedLogFile
            BugReports.promptConfigStore = savedStore
            BugReports.urlOpener = savedOpener
            BugReports.clipboardWriter = savedClipboard
            Thread.setDefaultUncaughtExceptionHandler(savedHandler)
            tmpDir.deleteRecursively()
        }
    }

    /** True when [s] holds an unpaired surrogate (a slice split a pair). Used by the c84 title checks. */
    private fun hasUnpairedSurrogate(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= s.length || !s[i + 1].isLowSurrogate()) return true
                i += 2
            } else if (c.isLowSurrogate()) {
                return true
            } else {
                i++
            }
        }
        return false
    }

    private fun runMirrorCycle86PaymentGroupOwnedChecks() {
        // Local counter: every c86 check goes through this wrapper so the
        // final check can prove the whole vector set ran (c84 V20 pattern).
        var c86Run = 0
        fun c86(name: String, ok: Boolean, detail: String = "") {
            c86Run++
            check("payment c86-$c86Run: $name", ok, detail)
        }

        // ---- Group-owned payment owner resolution vs Android PR #18 (merge 15ea10ce) ----
        // Fixture ids (distinct from the c77 ids): vendor object 3333…,
        // group 4444… ("Creators Guild"), owner 5555… ("Ada Owner"),
        // unknown group 6666…. Mirrors trunk LindenPaymentTest
        // groupOwnedObjectResolvesGroupOwnerNameForPaymentConfirmation
        // (ObjectPropertiesFamily OwnerID nil + GroupID set → "Group-owned",
        // then UUIDGroupNameReply → "Creators Guild (Group)").
        val vendor = Uuid(3333L, 1L)
        val group = Uuid(4444L, 1L)
        val owner = Uuid(5555L, 1L)
        val unknownGroup = Uuid(6666L, 1L)
        val agentNames = mapOf(owner to "Ada Owner")
        val groupNames = mapOf(group to "Creators Guild")
        val nameOf: (Uuid) -> String? = { agentNames[it] }
        val groupNameOf: (Uuid) -> String? = { groupNames[it] }
        val noNames: (Uuid) -> String? = { null }

        // V1 (trunk test, first half): nil owner + group set + group name
        // unknown → the "Group-owned" fallback label.
        c86("nil owner + group, unknown group name resolves to Group-owned",
            PcObjectOwnerName.resolve(null, group, nameOf, noNames) == "Group-owned")
        // V2 (trunk test, second half): nil owner + group set + group name
        // known → "<Group Name> (Group)".
        c86("nil owner + group, known group name resolves to Creators Guild (Group)",
            PcObjectOwnerName.resolve(null, group, nameOf, groupNameOf) == "Creators Guild (Group)")
        // V3: nil owner + nil group → null (no group claimed the object).
        c86("nil owner + nil group resolves to null, not Group-owned",
            PcObjectOwnerName.resolve(null, null, nameOf, groupNameOf) == null &&
                PcObjectOwnerName.resolve(Uuid.ZERO, Uuid.ZERO, nameOf, groupNameOf) == null)
        // V4: a real owner wins over a group id (the trunk removes the
        // object from _groupOwnedObjects when a valid owner appears).
        c86("real owner wins over a group id",
            PcObjectOwnerName.resolve(owner, group, nameOf, groupNameOf) == "Ada Owner")
        // V5: real owner, unknown name → null from the resolver (the
        // dialog shows the raw id — pinned in V10).
        c86("real owner with unknown name resolves to null",
            PcObjectOwnerName.resolve(owner, group, noNames, groupNameOf) == null)
        // V6/V7: blank or exactly-"—" group names count as unknown
        // (trunk resolveGroupNameOrNull rule).
        c86("blank group name counts as unknown → Group-owned",
            PcObjectOwnerName.resolve(null, group, nameOf) { "   " } == "Group-owned")
        c86("em-dash group name counts as unknown → Group-owned",
            PcObjectOwnerName.resolve(null, group, nameOf) { "—" } == "Group-owned")
        // V8: sanitizeOwnerId drops ONLY the zero UUID.
        c86("sanitizeOwnerId drops zero UUID only",
            PcObjectOwnerName.sanitizeOwnerId(Uuid.ZERO) == null &&
                PcObjectOwnerName.sanitizeOwnerId(null) == null &&
                PcObjectOwnerName.sanitizeOwnerId(owner) == owner)
        // V9: isGroupOwned over the four (owner, group) combinations.
        c86("isGroupOwned is true only for nil owner + real group",
            PcObjectOwnerName.isGroupOwned(null, group) &&
                PcObjectOwnerName.isGroupOwned(Uuid.ZERO, group) &&
                !PcObjectOwnerName.isGroupOwned(null, null) &&
                !PcObjectOwnerName.isGroupOwned(null, Uuid.ZERO) &&
                !PcObjectOwnerName.isGroupOwned(owner, group))
        // V10 (dialog rule, pure): the owner line shows the raw id for a
        // real unnamed owner, the resolver label for a group-owned object,
        // and "—" for a fully unknown owner.
        c86("owner line shows raw id for real unnamed owner, label for group-owned, dash for unknown",
            PcObjectOwnerName.ownerLineText(owner, group, noNames, groupNameOf) == owner.toString() &&
                PcObjectOwnerName.ownerLineText(null, group, nameOf, groupNameOf) == "Creators Guild (Group)" &&
                PcObjectOwnerName.ownerLineText(null, group, nameOf, noNames) == "Group-owned" &&
                PcObjectOwnerName.ownerLineText(null, null, noNames, noNames) == "—")
        // V11 (dialog rule, pure): the nil UUID never renders as owner
        // text in any (owner, group) combination.
        c86("owner line never contains the nil UUID",
            listOf(
                PcObjectOwnerName.ownerLineText(null, group, nameOf, groupNameOf),
                PcObjectOwnerName.ownerLineText(Uuid.ZERO, group, nameOf, groupNameOf),
                PcObjectOwnerName.ownerLineText(Uuid.ZERO, Uuid.ZERO, nameOf, groupNameOf),
                PcObjectOwnerName.ownerLineText(null, null, noNames, noNames),
            ).none { it.contains("00000000") })
        // V12 (honest limit): a group NOT in the membership list resolves
        // to "Group-owned" even though the name exists on the grid — the
        // bridge has no group-name request verb until BF-86-0 lands.
        c86("unlisted group stays Group-owned (no base group-name request verb yet)",
            PcObjectOwnerName.resolve(null, unknownGroup, nameOf, groupNameOf) == "Group-owned")
        // V13 (target construction, Main.kt:1665 shape): properties with a
        // nil owner + a real group build a target with ownerId null and
        // groupId set — the zero-drop + pass-through.
        val propsOwner: Uuid? = Uuid.ZERO
        val propsGroup: Uuid? = group
        val built = PcPaymentTarget.InWorldObject(
            vendor, "Guild Donation Box", localId = 7,
            ownerId = propsOwner?.takeIf { it != Uuid.ZERO },
            groupId = propsGroup?.takeIf { it != Uuid.ZERO },
        )
        c86("pay target built from nil-owner properties drops the owner and keeps the group",
            built.ownerId == null && built.groupId == group &&
                PcObjectOwnerName.resolve(built.ownerId, built.groupId, nameOf, groupNameOf) == "Creators Guild (Group)")
        // V14 (wire pins): UUIDNameRequest Low 235 and
        // ObjectPropertiesFamily Medium 10 agree with base — the PR #18
        // doc fix (Medium 9 → Medium 10) matches the base decode. The
        // group-name messages have NO base symbols yet (BF-86-0): there
        // is nothing to reference until they land, so the absence is
        // recorded in the spec, not asserted by a compile reference.
        c86("UUIDNameRequest is Low 235 and ObjectPropertiesFamily is Medium 10",
            Msg.UUIDNameRequest == (0xFFFF0000L or 235L).toInt() &&
                Msg.ObjectPropertiesFamily == (0xFF00 or 10))
        // V15: the whole vector set ran (c84 V20 pattern).
        c86("all 14 group-owned vectors ran", c86Run == 14)
    }

    private fun runMirrorCycle90A11yChecks() {
        // Local counter: every A90 check goes through this wrapper so the
        // final check can prove the whole vector set ran (c84 V20 pattern).
        var a90Run = 0
        fun a90(name: String, ok: Boolean, detail: String = "") {
            a90Run++
            check("a11y c90-$a90Run: $name", ok, detail)
        }

        // ---- Accessible form controls + live regions vs Android PR #12 (merge 6f17fea9) ----
        val d = PcAccessibleControlsDefaults

        // A90-1: slider value formatting — trunk-identical vectors.
        a90("slider formatting exposes domain units (%, °, MB, mm, m, x, integer)",
            d.formatSliderValue(0.75f, PcSliderValueUnit.PERCENT) == "75%" &&
                d.formatSliderValue(0f, PcSliderValueUnit.PERCENT) == "0%" &&
                d.formatSliderValue(1f, PcSliderValueUnit.PERCENT) == "100%" &&
                d.formatSliderValue(15.2f, PcSliderValueUnit.DEGREES) == "15°" &&
                d.formatSliderValue(-28.1f, PcSliderValueUnit.DEGREES) == "-28°" &&
                d.formatSliderValue(256f, PcSliderValueUnit.MEGABYTES) == "256 MB" &&
                d.formatSliderValue(64f, PcSliderValueUnit.MILLIMETERS) == "64.0 mm" &&
                d.formatSliderValue(4.5f, PcSliderValueUnit.METERS) == "4.5 m" &&
                d.formatSliderValue(1.25f, PcSliderValueUnit.MULTIPLIER) == "1.25x" &&
                d.formatSliderValue(120_000f, PcSliderValueUnit.INTEGER) == "120000")

        // A90-2: slider semantics pair — name is the label, description is the formatted value.
        val sliderSemantics = d.buildSliderSemantics(
            "Master volume",
            d.formatSliderValue(0.75f, PcSliderValueUnit.PERCENT),
        )
        a90("slider semantics pair is label + formatted state",
            sliderSemantics.accessibleName == "Master volume" &&
                sliderSemantics.accessibleDescription == "75%")

        // A90-3: the Windows floor is 44px, NOT Android's 48dp (translation, recorded in the spec).
        a90("control-row floor is 44px (Windows) with the trunk 48dp kept for audit",
            PcAccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT_PX == 44 &&
                PcAccessibleControlsDefaults.TRUNK_MIN_CONTROL_ROW_HEIGHT_DP == 48)

        // A90-4: live region polite vs assertive — a property-change
        // listener observes the announcement; assertive makes the target
        // focusable (the only interrupt Swing has). Focus itself cannot
        // be observed headless, so only the focusable flag is asserted.
        // (JLabel.isFocusable defaults to TRUE on this JDK, so the flag
        // is forced false first — otherwise the polite half is vacuous.)
        val heard = ArrayList<String>()
        val statusLabel = javax.swing.JLabel(" ")
        statusLabel.isFocusable = false
        statusLabel.accessibleContext.addPropertyChangeListener { e ->
            if (e.propertyName == javax.accessibility.AccessibleContext.ACCESSIBLE_TEXT_PROPERTY) {
                heard += (e.newValue as? String ?: "")
            }
        }
        val liveRegion = PcLiveRegion(statusLabel)
        liveRegion.announce("3 results found", assertive = false)
        a90("polite live region announces via ACCESSIBLE_TEXT_PROPERTY without taking focus",
            heard == listOf("3 results found") &&
                statusLabel.accessibleContext.accessibleName == "3 results found" &&
                !statusLabel.isFocusable)
        liveRegion.announce("Login failed", assertive = true)
        a90("assertive live region announces the same way AND makes the target focusable",
            heard == listOf("3 results found", "Login failed") &&
                statusLabel.isFocusable)
        val currentLabel = javax.swing.JLabel("Sending the multi-factor code…")
        val currentRegion = PcLiveRegion(currentLabel)
        currentRegion.announceCurrent(assertive = false)
        a90("announceCurrent re-fires the label's current text",
            currentLabel.accessibleContext.accessibleName == "Sending the multi-factor code…")

        // A90-5: determinate progress — percent maps to a 0..1 fraction, clamped.
        a90("determinate progress fraction is percent/100, clamped to 0..1",
            d.buildDeterminateProgressFraction(50) == 0.5f &&
                d.buildDeterminateProgressFraction(-5) == 0f &&
                d.buildDeterminateProgressFraction(140) == 1f &&
                d.buildDeterminateProgressDescription(50) == "Teleport progress: 50%")

        // A90-6..8: teleport milestone state table — trunk vectors.
        val thresholds = listOf(10, 45, 75, 100)
        a90("milestone states at 0% (initiating): first In progress, rest Pending",
            d.resolveTeleportMilestoneState(0, thresholds, 0, isFailed = false) == "In progress" &&
                d.resolveTeleportMilestoneState(1, thresholds, 0, isFailed = false) == "Pending")
        a90("milestone states at 50%: Connecting done, Transferring in progress, later Pending",
            d.resolveTeleportMilestoneState(0, thresholds, 50, isFailed = false) == "Completed" &&
                d.resolveTeleportMilestoneState(1, thresholds, 50, isFailed = false) == "In progress" &&
                d.resolveTeleportMilestoneState(2, thresholds, 50, isFailed = false) == "Pending" &&
                d.resolveTeleportMilestoneState(3, thresholds, 50, isFailed = false) == "Pending")
        a90("milestone states at 50% failed: active Failed, earlier Completed, later Pending; 100% all Completed",
            d.resolveTeleportMilestoneState(0, thresholds, 50, isFailed = true) == "Completed" &&
                d.resolveTeleportMilestoneState(1, thresholds, 50, isFailed = true) == "Failed" &&
                d.resolveTeleportMilestoneState(2, thresholds, 50, isFailed = true) == "Pending" &&
                thresholds.indices.all { d.resolveTeleportMilestoneState(it, thresholds, 100, isFailed = false) == "Completed" } &&
                d.resolveTeleportMilestoneState(9, thresholds, 50, isFailed = false) == "Pending" &&
                d.resolveTeleportMilestoneState(9, emptyList(), 50, isFailed = true) == "Failed")

        // A90-9: milestone colors RE-MEASURED on the bridge matrix —
        // 24 palettes x 6 layout packs = 144 combos (NOT the trunk's
        // 240). Same tolerances as the trunk test (text >= 4.45,
        // icon/border >= 2.95 vs both surfaces).
        a90("milestone colors meet WCAG across all 24x6=144 bridge palette x layout combos",
            PcPalettes.ALL.size == 24 && PcLayoutPacks.ALL.size == 6 &&
                PcPalettes.ALL.all { pal ->
                    PcLayoutPacks.ALL.all { lay ->
                        val c = PcTheme.resolve(pal, lay)
                        listOf(false to false, true to false, true to true).all { (reached, failed) ->
                            val colors = d.resolveTeleportMilestoneColors(
                                reached = reached,
                                isFailed = failed,
                                surface = c.surf,
                                surfaceVariant = c.surf2,
                                onSurface = c.ink,
                                onSurfaceVariant = c.ink2,
                                primary = c.pri,
                                error = c.err,
                                outlineVariant = c.outv,
                            )
                            PcColorContrast.contrastRatio(colors.textTint, colors.effectiveBackground) >= 4.45 &&
                                PcColorContrast.contrastRatio(colors.iconTint, colors.effectiveBackground) >= 2.95 &&
                                PcColorContrast.contrastRatio(colors.borderColor, c.surf) >= 2.95 &&
                                PcColorContrast.contrastRatio(colors.borderColor, colors.effectiveBackground) >= 2.95
                        }
                    }
                })

        // A90-10: chat authorship + transcript merging — never colour alone (trunk vectors).
        val aliceId = Uuid.fromString("11111111-1111-1111-1111-111111111111")
        val bobId = Uuid.fromString("22222222-2222-2222-2222-222222222222")
        val outgoing = ChatEntry(
            id = 1L, kind = ChatKind.LOCAL, fromName = "Alex Resident", fromId = aliceId,
            text = "Hello world", outgoing = true, timestampMs = 1_700_000_000_000L,
        )
        val incoming = ChatEntry(
            id = 2L, kind = ChatKind.LOCAL, fromName = "Sam Builder", fromId = bobId,
            text = "Welcome!", chatType = 2, outgoing = false, timestampMs = 1_700_000_001_000L,
        )
        a90("chat header/body/row formatting carries You/Incoming prefixes + shout marker",
            d.formatChatSenderHeader(outgoing) == "You · Alex Resident" &&
                d.formatChatSenderHeader(incoming) == "Incoming · Sam Builder" &&
                d.formatChatBodyText(incoming) == "(shouts) Welcome!" &&
                d.formatChatRowAnnouncement(incoming, "12:30 PM") ==
                "Incoming · Sam Builder, 12:30 PM: (shouts) Welcome!")

        // A90-11: coalescer — scrollback suppressed, outgoing + muted
        // ignored, first flush immediate, burst coalesced (trunk scenario).
        val mutedSender = Uuid.fromString("33333333-3333-3333-3333-333333333333")
        val initialScrollback = listOf(
            ChatEntry(id = 10L, kind = ChatKind.LOCAL, fromName = "History", fromId = aliceId, text = "Old chat", timestampMs = 1_000L),
        )
        val coalescer = PcChatAnnouncementCoalescer(throttleMs = 1_500L)
        val scrollbackSuppressed = !coalescer.ingest(initialScrollback) &&
            coalescer.flush(nowMs = 1_000L) == null
        val withIgnored = initialScrollback + listOf(
            ChatEntry(id = 11L, kind = ChatKind.LOCAL, fromName = "Me", fromId = Uuid.fromString("44444444-4444-4444-4444-444444444444"), text = "My own message", outgoing = true, timestampMs = 1_100L),
            ChatEntry(id = 12L, kind = ChatKind.LOCAL, fromName = "Spammer", fromId = mutedSender, text = "Blocked spam", outgoing = false, timestampMs = 1_150L),
        )
        val ignoredFiltered = !coalescer.ingest(withIgnored, mutedIds = setOf(mutedSender)) &&
            coalescer.flush(nowMs = 1_200L) == null
        val firstIncoming = withIgnored + ChatEntry(
            id = 13L, kind = ChatKind.IM, fromName = "Alice", fromId = aliceId,
            text = "Want to TP?", outgoing = false, timestampMs = 2_000L,
        )
        val firstFlush = coalescer.ingest(firstIncoming, mutedIds = setOf(mutedSender)) &&
            coalescer.flush(nowMs = 2_000L) == "Incoming message from Alice: Want to TP?"
        val burst = firstIncoming + listOf(
            ChatEntry(id = 14L, kind = ChatKind.LOCAL, fromName = "Bob", fromId = bobId, text = "First line", outgoing = false, timestampMs = 2_400L),
            ChatEntry(id = 15L, kind = ChatKind.LOCAL, fromName = "Bob", fromId = bobId, text = "Second line", outgoing = false, timestampMs = 2_550L),
        )
        val burstCoalesced = coalescer.ingest(burst, mutedIds = setOf(mutedSender)) &&
            coalescer.flush(nowMs = 2_600L) == null &&
            coalescer.remainingDelayMs(nowMs = 2_600L) == 900L &&
            coalescer.flush(nowMs = 3_500L) == "2 new messages. Latest from Bob: Second line"
        a90("coalescer suppresses scrollback, filters outgoing + muted, coalesces bursts",
            scrollbackSuppressed && ignoredFiltered && firstFlush && burstCoalesced)

        // A90-12: checkbox helper — one stop, full name, 44px floor.
        val checkBox = PcAccessibleControls.accessibleCheckBox(
            "Text mode (no 3D view)", checked = false, summary = "Runs without the 3D view",
        )
        a90("checkbox helper carries title + summary in the name and a 44px row",
            checkBox.accessibleContext.accessibleName == "Text mode (no 3D view). Runs without the 3D view" &&
                checkBox.accessibleContext.accessibleDescription == "Runs without the 3D view" &&
                checkBox.preferredSize.height >= 44 && checkBox.minimumSize.height == 44)

        // A90-13: slider helper — name + formatted value, refreshed on change.
        val slider = PcAccessibleControls.accessibleSlider("Master volume", 0.75f, 0, 100, PcSliderValueUnit.PERCENT)
        PcAccessibleControls.updateSliderAnnouncement(slider, "Master volume", 0.8f, PcSliderValueUnit.PERCENT)
        a90("slider helper announces label + domain value, refreshed on change",
            slider.accessibleContext.accessibleName == "Master volume" &&
                slider.accessibleContext.accessibleDescription == "80%")

        // A90-14: labelFor helper — the label names the field (one focus stop).
        val nameField = javax.swing.JTextField()
        val nameLabel = javax.swing.JLabel("Avatar name")
        PcAccessibleControls.applyLabelFor(nameLabel, nameField)
        a90("labelFor binds the label to its field",
            nameLabel.labelFor === nameField)

        // A90-15: composer focus helper — synthetic focus events flip the flag both ways.
        var composerFocused = false
        val composerField = javax.swing.JTextField()
        val focusListener = PcWorldTextInputFocus.attach(composerField) { composerFocused = it }
        focusListener.focusGained(java.awt.event.FocusEvent(composerField, java.awt.event.FocusEvent.FOCUS_GAINED))
        val gained = composerFocused
        focusListener.focusLost(java.awt.event.FocusEvent(composerField, java.awt.event.FocusEvent.FOCUS_LOST))
        a90("composer focus helper sets the flag on gain and clears it on loss",
            gained && !composerFocused)

        // A90-16: teleport view carries milestone states (50% / 100% / FAILED).
        val tracker = TeleportSessionTracker()
        tracker.startTeleportSession("Home")
        tracker.updateTeleportProgress(PcTeleportPhase.PREPARING, 50, "Transferring…")
        val midFlight = TeleportPanel.viewFor(tracker.current, connected = true, restartAvailable = true, now = 0L)
        tracker.failTeleportSession("timeout")
        val failedView = TeleportPanel.viewFor(tracker.current, connected = true, restartAvailable = true, now = 0L)
        tracker.startTeleportSession("Home")
        tracker.completeTeleportSession("Home")
        val doneView = TeleportPanel.viewFor(tracker.current, connected = true, restartAvailable = true, now = 0L)
        a90("teleport view milestone states: shipped thresholds/labels pinned (D6), 50% Completed/In progress/Pending/Pending, 100% all Completed, failed marks the active stage",
            d.TELEPORT_MILESTONE_THRESHOLDS == listOf(15, 40, 65, 90) &&
                d.TELEPORT_MILESTONE_LABELS == listOf("Resolve", "Contact", "Prepare", "Arrive") &&
                midFlight?.milestoneStates == listOf("Completed", "In progress", "Pending", "Pending") &&
                doneView?.milestoneStates == listOf("Completed", "Completed", "Completed", "Completed") &&
                failedView?.milestoneStates?.get(1) == "Failed")

        // A90-19: the whole vector set ran (c84 V20 pattern).
        a90("all 18 a11y vectors ran", a90Run == 18)
    }

    private fun runMirrorCycle91EnvMapBindChecks() {
        // Local counter: every C91 check goes through this wrapper so the
        // final check can prove the whole vector set ran (c84 V20 pattern).
        var c91Run = 0
        fun c91(name: String, ok: Boolean, detail: String = "") {
            c91Run++
            check("water prim c91-$c91Run: $name", ok, detail)
        }

        // ---- Reflections cubemap bind for prim water vs Android 0985e441 ----
        // C91-1..7: the 7 trunk EnvironmentMapBindTest vectors, ported
        // 1:1 — stand-in strings, as the trunk test does (the resolver
        // is generic so :core stays Filament-free; the bridge handle is
        // a GL texture id, see D91-1).
        c91("same identity is no change",
            !resolvePcEnvironmentMapBind("cubemap-A", "cubemap-A").changed)
        c91("null-to-null is no change",
            !resolvePcEnvironmentMapBind<String>(null, null).changed)
        val firstBind = resolvePcEnvironmentMapBind("cubemap-A", null)
        c91("null-to-texture binds and enables (flag 1)",
            firstBind.changed && firstBind.texture == "cubemap-A" && firstBind.useEnvironmentMap)
        val rebind = resolvePcEnvironmentMapBind("cubemap-B", "cubemap-A")
        c91("texture-to-other-texture rebinds",
            rebind.changed && rebind.texture == "cubemap-B" && rebind.useEnvironmentMap)
        val unbind = resolvePcEnvironmentMapBind<String>(null, "cubemap-A")
        c91("texture-to-null unbinds to the placeholder and disables (flag 0)",
            unbind.changed && unbind.texture == null && !unbind.useEnvironmentMap)
        val freshBound = resolvePcEnvironmentMapBind("cubemap-A", null)
        c91("fresh instance takes an already-bound cubemap at once",
            freshBound.changed && freshBound.texture == "cubemap-A" && freshBound.useEnvironmentMap)
        c91("fresh instance with no cubemap stays analytic",
            !resolvePcEnvironmentMapBind<String>(null, null).changed)

        // C91-8..15: the bind-state holder (PcPrimWaterEnvBind) — the
        // bridge analogue of WaterPrimRenderer's appliedEnvironmentMap +
        // bindEnvironmentMap(). GL texture ids are Ints here.
        val holder = PcPrimWaterEnvBind()
        c91("holder starts unbound, and a prim created now stays analytic",
            holder.appliedTextureId == null && !holder.isBound &&
                !holder.bindForNewPrim().changed)
        val bind7 = holder.bind(7)
        c91("first bind changes, records the id, and enables",
            bind7.changed && bind7.texture == 7 && bind7.useEnvironmentMap &&
                holder.appliedTextureId == 7 && holder.isBound)
        c91("same-id rebind is a no-change (never a re-set)",
            !holder.bind(7).changed && holder.appliedTextureId == 7)
        val bind9 = holder.bind(9)
        c91("other-id rebind changes to the new texture",
            bind9.changed && bind9.texture == 9 && bind9.useEnvironmentMap &&
                holder.appliedTextureId == 9)
        val freshAfterBind = holder.bindForNewPrim()
        c91("a prim created after the cubemap landed starts in the bound state",
            freshAfterBind.changed && freshAfterBind.texture == 9 && freshAfterBind.useEnvironmentMap)
        val unbindHolder = holder.bind(null)
        c91("null bind unbinds to the placeholder and disables",
            unbindHolder.changed && unbindHolder.texture == null && !unbindHolder.useEnvironmentMap &&
                holder.appliedTextureId == null && !holder.isBound)
        c91("null-to-null bind is a no-change",
            !holder.bind(null).changed)
        c91("a prim created with no cubemap stays analytic",
            !holder.bindForNewPrim().changed)

        // C91-16: the whole vector set ran (c84 V20 pattern).
        c91("all 15 env-map-bind vectors ran", c91Run == 15)
    }

    private fun runMirrorCycle92UnderwaterChecks() {
        // Local counter: every C92 check goes through this wrapper so the
        // final check can prove the whole vector set ran (c84 V20 pattern).
        var c92Run = 0
        fun c92(name: String, ok: Boolean, detail: String = "") {
            c92Run++
            check("water prim c92-$c92Run: $name", ok, detail)
        }

        // ---- Underwater variant for prim water vs Android 84017d51 ----
        // Fixture (Android parity, same as runWaterPrimRenderChecks):
        // scale (2, 4, 1), position (10, 20, 30), identity rotation,
        // PrimParams() defaults, mesh = PrimVolume.build(params) detail
        // 24; EEP = Env.DEFAULT_WATER; water level 30.5.
        val idA = Uuid.fromString("11111111-2222-3333-4444-555555555555")
        val eep = Env.DEFAULT_WATER
        fun boxObj(
            scale: Vec3 = Vec3(2f, 4f, 1f),
            rotation: Quat = Quat.IDENTITY,
            params: PrimParams = PrimParams(),
        ) = SimObject(
            localId = 1, fullId = idA, scale = scale,
            position = Vec3(10f, 20f, 30f), rotation = rotation, params = params,
        )
        fun eyeInside(obj: SimObject, eye: Vec3): Boolean {
            val mesh = PrimVolume.build(obj.params)
            val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, eep)
                as WaterPrimRender.Plan.Water
            return WaterPrimRender.isEyeInsideVolume(mesh, eye, plan.waterLevel, obj.position, obj.rotation, obj.scale)
        }

        // C92-1..6: the 6 trunk WaterPrimRenderTest vectors, ported 1:1.
        c92("eye inside the box below the level",
            eyeInside(boxObj(), Vec3(10f, 20f, 30f)))
        c92("eye above the level is not inside",
            !eyeInside(boxObj(), Vec3(10f, 20f, 31f)))
        c92("eye outside the footprint below the level is not inside",
            !eyeInside(boxObj(), Vec3(13f, 20f, 30f)))
        run {
            val obj = boxObj(rotation = Quat.aroundZ((kotlin.math.PI / 4).toFloat()))
            c92("eye inside a 45° yawed box, but not its AABB corner (parity, not AABB)",
                eyeInside(obj, Vec3(10f, 20f, 30f)) &&
                    !eyeInside(obj, Vec3(11.5f, 21.5f, 30f)))
        }
        c92("eye in a hollow core is not inside (even parity)",
            !eyeInside(boxObj(params = PrimParams(profileHollow = 0.5f)), Vec3(10f, 20f, 30f)))
        c92("eye inside a box pitched 30° about X",
            eyeInside(boxObj(rotation = Quat(0.25881905f, 0f, 0f, 0.9659258f)), Vec3(10f, 20f, 30f)))

        // C92-7: the eye exactly at the level is never inside.
        c92("eye exactly at the water level is not inside",
            !eyeInside(boxObj(), Vec3(10f, 20f, 30.5f)))

        // C92-8: the `U0` opt-out — the effect gate, not the parity test.
        run {
            val mesh = PrimVolume.build(PrimParams())
            val obj = boxObj()
            val planU0 = WaterPrimRender.planFor(obj, WaterPrim.parseDescription("U0"), mesh, eep)
                as WaterPrimRender.Plan.Water
            val planBare = WaterPrimRender.planFor(obj, WaterPrim.parseDescription(""), mesh, eep)
                as WaterPrimRender.Plan.Water
            val planU1 = WaterPrimRender.planFor(obj, WaterPrim.parseDescription("U1"), mesh, eep)
                as WaterPrimRender.Plan.Water
            c92("U0 disables the effect with the eye inside; absent U and U1 leave it on",
                planU0.params.underwaterEffect == false &&
                    !WaterPrimRender.isUnderwaterEffect(planU0, true) &&
                    planBare.params.underwaterEffect == null &&
                    WaterPrimRender.isUnderwaterEffect(planBare, true) &&
                    planU1.params.underwaterEffect == true &&
                    WaterPrimRender.isUnderwaterEffect(planU1, true) &&
                    !WaterPrimRender.isUnderwaterEffect(planBare, false))
        }

        // C92-9: the wall fog density — the `u` modifier applies while
        // underwater only (the trunk's updateWallUniforms change).
        c92("modified fog density applies the u modifier underwater and returns raw above water",
            WaterFog.modifiedWaterFogDensity(0.5, 2.0, true) == 0.25 &&
                WaterFog.modifiedWaterFogDensity(0.5, 2.0, false) == 0.5 &&
                WaterFog.modifiedWaterFogDensity(0.5, 0.0, true) == 0.5)

        // C92-10: the eye below the volume is not inside — the tilted ray
        // never meets the mesh, so the parity is even (0 crossings).
        c92("eye below the box is not inside",
            !eyeInside(boxObj(), Vec3(10f, 20f, 0f)))

        // C92-11: the whole vector set ran (c84 V20 pattern).
        c92("all 10 underwater vectors ran", c92Run == 10)
    }

    private fun runMirrorCycle93ReflectionsChecks() {
        // Local counter: every C93 check goes through this wrapper so the
        // final check can prove the whole vector set ran (c84 V20 pattern).
        var c93Run = 0
        fun c93(name: String, ok: Boolean, detail: String = "") {
            c93Run++
            check("reflections c93-$c93Run: $name", ok, detail)
        }

        // ---- Reflections cubemap source vs Android tree 993924d9 ----
        // Fixtures: noon = the default sky at its rotation-derived sun;
        // night = a genuinely dark sky (dimmed colours, sun below the
        // horizon, moon up) — the trunk DynamicCubemapTest nightSky(),
        // adapted to the base Sky's 19 fields.
        fun noonSample() = EnvSample(Env.DEFAULT_SKY, Env.DEFAULT_WATER, Env.skyState(Env.DEFAULT_SKY), false)
        fun nightSample(): EnvSample {
            val d = Env.DEFAULT_SKY
            val sky = Sky(
                doubleArrayOf(0.1, 0.1, 0.15), doubleArrayOf(0.02, 0.02, 0.05),
                doubleArrayOf(0.05, 0.06, 0.12), doubleArrayOf(0.02, 0.03, 0.08),
                d.hazeHorizon, d.hazeDensity, d.densityMultiplier, d.distanceMultiplier, d.maxY,
                d.glow, d.cloudShadow, d.gamma,
                doubleArrayOf(0.0, 0.7071, 0.0, 0.7071), doubleArrayOf(0.0, -0.7071, 0.0, 0.7071),
                d.moonBrightness, d.starBrightness, d.sunScale, d.moonScale, d.cloudColor,
            )
            return EnvSample(sky, Env.DEFAULT_WATER, Env.skyState(sky, doubleArrayOf(0.0, 0.0, -1.0), doubleArrayOf(0.0, 0.0, 1.0)), false)
        }
        fun assertDirEquals(expected: DoubleArray, actual: DoubleArray, eps: Double = 1e-9): Boolean {
            for (i in 0 until 3) if (abs(expected[i] - actual[i]) > eps) return false
            return true
        }

        // C93-1..6: the trunk faceCenterDirections vectors — size 1: the
        // single texel of each face is exactly its axis. A constant
        // radiance function is enough: the directions are pure geometry.
        run {
            val cube = PcDynamicCubemap.generate(noonSample().sky, noonSample().state, 1) { doubleArrayOf(0.5, 0.5, 0.5) }
            c93("face +X center is its axis",
                assertDirEquals(doubleArrayOf(1.0, 0.0, 0.0), cube.texelDirection(PcDynamicCubemap.FACE_POS_X, 0, 0)))
            c93("face -X center is its axis",
                assertDirEquals(doubleArrayOf(-1.0, 0.0, 0.0), cube.texelDirection(PcDynamicCubemap.FACE_NEG_X, 0, 0)))
            c93("face +Y center is its axis",
                assertDirEquals(doubleArrayOf(0.0, 1.0, 0.0), cube.texelDirection(PcDynamicCubemap.FACE_POS_Y, 0, 0)))
            c93("face -Y center is its axis",
                assertDirEquals(doubleArrayOf(0.0, -1.0, 0.0), cube.texelDirection(PcDynamicCubemap.FACE_NEG_Y, 0, 0)))
            c93("face +Z center is its axis",
                assertDirEquals(doubleArrayOf(0.0, 0.0, 1.0), cube.texelDirection(PcDynamicCubemap.FACE_POS_Z, 0, 0)))
            c93("face -Z center is its axis",
                assertDirEquals(doubleArrayOf(0.0, 0.0, -1.0), cube.texelDirection(PcDynamicCubemap.FACE_NEG_Z, 0, 0)))
        }

        // C93-7: cornerDirectionDocumentsMapping — +Z face, texel (0, 0) of
        // a 2x2 face: u = v = 0.25, so sc = tc = -0.5 and the direction is
        // (-0.5, 0.5, 1) normalised. The mapping a device check confirms
        // or flips (see PcDynamicCubemap header); pin it as written.
        run {
            val cube = PcDynamicCubemap.generate(noonSample().sky, noonSample().state, 2) { doubleArrayOf(0.5, 0.5, 0.5) }
            val d = cube.texelDirection(PcDynamicCubemap.FACE_POS_Z, 0, 0)
            val len = sqrt(0.25 + 0.25 + 1.0)
            c93("corner direction documents the mapping",
                assertDirEquals(doubleArrayOf(-0.5 / len, 0.5 / len, 1.0 / len), d))
        }

        // C93-8: packingRoundTrip — 6-bit mantissa quantizes to ~0.8%,
        // 5-bit to ~1.6%: 2% relative covers both.
        run {
            var ok = true
            for (v in floatArrayOf(0.25f, 0.5f, 1.0f, 2.0f, 10.0f, 100.0f)) {
                val r = PcDynamicCubemap.unpackChannel(PcDynamicCubemap.packChannel(v, 6), 6)
                if (abs(v - r) > v * 0.02f) ok = false
                val b = PcDynamicCubemap.unpackChannel(PcDynamicCubemap.packChannel(v, 5), 5)
                if (abs(v - b) > v * 0.02f) ok = false
            }
            ok = ok && PcDynamicCubemap.packChannel(0f, 6) == 0 &&
                PcDynamicCubemap.packChannel(-1f, 6) == 0 &&
                PcDynamicCubemap.packChannel(Float.NaN, 6) == 0 &&
                PcDynamicCubemap.packPixel(0f, 0f, 0f) == 0
            // Powers of two are exact.
            ok = ok && abs(PcDynamicCubemap.unpackChannel(PcDynamicCubemap.packChannel(1f, 6), 6) - 1.0f) < 1e-9f &&
                abs(PcDynamicCubemap.unpackChannel(PcDynamicCubemap.packChannel(0.5f, 5), 5) - 0.5f) < 1e-9f
            // The largest finite field unpacks to the format maximum (~65024 for R11).
            val max = PcDynamicCubemap.unpackChannel(PcDynamicCubemap.maxField(6), 6)
            ok = ok && max > 60000f && max < 66000f &&
                PcDynamicCubemap.packChannel(Float.POSITIVE_INFINITY, 6) == PcDynamicCubemap.maxField(6)
            c93("packing round-trips within tolerance, with the edge cases", ok)
        }

        // C93-9: sizesAndAccounting.
        run {
            val cube = PcDynamicCubemap.generate(noonSample().sky, noonSample().state)
            var ok = cube.size == 64 && cube.levels == 7 &&
                cube.levelSize(0) == 64 && cube.levelSize(1) == 32 && cube.levelSize(6) == 1 &&
                cube.faceBytes(0) == 64 * 64 * 4 && cube.faceBytes(6) == 4 &&
                // 6 faces x (16384 + 4096 + 1024 + 256 + 64 + 16 + 4).
                cube.totalBytes() == 6 * 21844
            for (level in 0 until cube.levels) {
                for (face in 0 until PcDynamicCubemap.FACE_COUNT) {
                    val buf = cube.faceBuffer(level, face)
                    ok = ok && buf.remaining() == cube.faceBytes(level) && buf.order() == ByteOrder.nativeOrder()
                }
            }
            ok = ok && PcDynamicCubemap.generate(noonSample().sky, noonSample().state, 1).levels == 1 &&
                PcDynamicCubemap.generate(noonSample().sky, noonSample().state, 2).levels == 2
            c93("sizes and accounting (64/7 levels, byte counts, buffer order)", ok)
        }

        // C93-10: determinism.
        run {
            val a = PcDynamicCubemap.generate(noonSample().sky, noonSample().state, 8)
            val b = PcDynamicCubemap.generate(noonSample().sky, noonSample().state, 8)
            var ok = true
            for (level in 0 until a.levels) {
                for (face in 0 until PcDynamicCubemap.FACE_COUNT) {
                    if (a.faceBuffer(level, face) != b.faceBuffer(level, face)) ok = false
                }
            }
            c93("two generates of the same sky are identical", ok)
        }

        // C93-11: dayNightDifference.
        run {
            val noon = PcDynamicCubemap.generate(noonSample().sky, noonSample().state, 8)
            val night = PcDynamicCubemap.generate(nightSample().sky, nightSample().state, 8)
            var differs = false
            var noonSum = 0.0
            var nightSum = 0.0
            for (face in 0 until PcDynamicCubemap.FACE_COUNT) {
                val nb = noon.faceBuffer(0, face)
                val gb = night.faceBuffer(0, face)
                if (nb != gb) differs = true
                for (i in 0 until 8 * 8) {
                    val n = PcDynamicCubemap.unpackPixel(nb.getInt(i * 4))
                    val g = PcDynamicCubemap.unpackPixel(gb.getInt(i * 4))
                    noonSum += n[0] + n[1] + n[2]
                    nightSum += g[0] + g[1] + g[2]
                }
            }
            c93("noon and midnight cubemaps differ, and night is dimmer",
                differs && nightSum < noonSum)
        }

        // C93-12: texelAgreesWithSkyFunction (D93-2's pin) — the cubemap
        // is the same sky function the lit program tone-maps: a texel's
        // unpacked value must equal the bridge sky radiance
        // (Env.atmosphereColor, no srgbToLinear step) in that texel's own
        // direction, within packing tolerance (2% relative).
        run {
            val sample = noonSample()
            val cube = PcDynamicCubemap.generate(sample.sky, sample.state, 64)
            var ok = true
            val checks = listOf(
                Triple(PcDynamicCubemap.FACE_POS_Z, 32, 32),
                Triple(PcDynamicCubemap.FACE_POS_X, 32, 32),
                Triple(PcDynamicCubemap.FACE_NEG_Z, 32, 32),
                Triple(PcDynamicCubemap.FACE_NEG_Y, 10, 20),
                Triple(PcDynamicCubemap.FACE_POS_Y, 40, 5),
            )
            for ((face, x, y) in checks) {
                val dir = cube.texelDirection(face, x, y)
                val expected = Env.atmosphereColor(sample.sky, sample.state, dir)
                val actual = cube.unpackTexel(0, face, x, y)
                for (ch in 0 until 3) {
                    val tol = maxOf(expected[ch] * 0.02, 0.004)
                    if (abs(expected[ch] - actual[ch].toDouble()) > tol) ok = false
                }
            }
            c93("a texel equals the bridge sky radiance in its own direction", ok)
        }

        // C93-13: mipChainAveragesParent — level 1 is the 2x2 box average
        // of level 0, in linear space (3% tolerance).
        run {
            val sample = noonSample()
            val cube = PcDynamicCubemap.generate(sample.sky, sample.state, 4)
            var ok = true
            for (face in 0 until PcDynamicCubemap.FACE_COUNT) {
                for (y in 0 until 2) {
                    for (x in 0 until 2) {
                        val expected = DoubleArray(3)
                        for (dy in 0 until 2) {
                            for (dx in 0 until 2) {
                                val t = cube.unpackTexel(0, face, 2 * x + dx, 2 * y + dy)
                                for (ch in 0 until 3) expected[ch] += t[ch] / 4.0
                            }
                        }
                        val actual = cube.unpackTexel(1, face, x, y)
                        for (ch in 0 until 3) {
                            val tol = maxOf(expected[ch] * 0.03, 0.004)
                            if (abs(expected[ch] - actual[ch].toDouble()) > tol) ok = false
                        }
                    }
                }
            }
            c93("level 1 is the 2x2 box average of level 0", ok)
        }

        // C93-14: brightestTexelNearSun — a controlled near-overhead sun:
        // the brightest texel must look at the sun.
        run {
            val sky = Env.DEFAULT_SKY
            val sun = doubleArrayOf(0.2, 0.1, 0.97)
            val state = Env.skyState(sky, sun, doubleArrayOf(-sun[0], -sun[1], -sun[2]))
            var ok = state.sunUp
            val cube = PcDynamicCubemap.generate(sky, state, 16)
            var best = -1.0
            var bestDir = doubleArrayOf(0.0, 0.0, 0.0)
            for (face in 0 until PcDynamicCubemap.FACE_COUNT) {
                for (y in 0 until 16) {
                    for (x in 0 until 16) {
                        val t = cube.unpackTexel(0, face, x, y)
                        val lum = 0.2126 * t[0] + 0.7152 * t[1] + 0.0722 * t[2]
                        if (lum > best) {
                            best = lum.toDouble()
                            bestDir = cube.texelDirection(face, x, y)
                        }
                    }
                }
            }
            val sunLen = sqrt(sun.sumOf { it * it })
            val sunNorm = DoubleArray(3) { sun[it] / sunLen }
            val cosAng = bestDir.zip(sunNorm).sumOf { (a, b) -> a * b }
            val angleDeg = Math.toDegrees(acos(cosAng.coerceIn(-1.0, 1.0)))
            ok = ok && angleDeg < 15.0
            c93("brightest texel is within 15 deg of the sun (was %.1f deg)".format(angleDeg), ok)
        }

        // C93-15: rejectsBadSize.
        run {
            val sample = noonSample()
            var ok = false
            try {
                PcDynamicCubemap.generate(sample.sky, sample.state, 3)
            } catch (e: IllegalArgumentException) {
                ok = true
            }
            try {
                PcDynamicCubemap.generate(sample.sky, sample.state, 0)
                ok = false
            } catch (e: IllegalArgumentException) {
                // Expected.
            }
            try {
                PcDynamicCubemap.levelsFor(3)
                ok = false
            } catch (e: IllegalArgumentException) {
                // Expected.
            }
            c93("sizes 3 and 0 are rejected", ok)
        }

        // C93-16: packedBuffersAreLittleEndianWords — pure 1.0 red packs R
        // field 15<<6 = 960 in the low 11 bits; the stored word round-trips.
        run {
            val packed = PcDynamicCubemap.packPixel(1f, 0f, 0f)
            val cube = PcDynamicCubemap.generate(noonSample().sky, noonSample().state, 1)
            val buf = cube.faceBuffer(0, PcDynamicCubemap.FACE_POS_Z)
            val word = buf.int
            val back = PcDynamicCubemap.unpackPixel(word)
            val direct = cube.unpackTexel(0, PcDynamicCubemap.FACE_POS_Z, 0, 0)
            c93("packed buffers are little-endian words (1.0 red = 960)",
                packed == 960 && buf.remaining() == 0 &&
                    back.contentEquals(direct))
        }

        // C93-17: levelBufferMatchesFacesAndOffsets.
        run {
            val cube = PcDynamicCubemap.generate(noonSample().sky, noonSample().state)
            var ok = cube.size == 64 && cube.levels == 7
            for (level in 0 until cube.levels) {
                val faceSize = cube.faceBytes(level)
                val offsets = cube.faceOffsets(level)
                ok = ok && offsets.size == PcDynamicCubemap.FACE_COUNT
                val levelBuf = cube.levelBuffer(level)
                ok = ok && levelBuf.isDirect &&
                    levelBuf.remaining() == PcDynamicCubemap.FACE_COUNT * faceSize
                for (face in 0 until PcDynamicCubemap.FACE_COUNT) {
                    ok = ok && offsets[face] == face * faceSize
                    val expected = cube.faceBuffer(level, face)
                    val actual = ByteArray(faceSize)
                    val expectedBytes = ByteArray(faceSize)
                    levelBuf.position(offsets[face])
                    levelBuf.get(actual)
                    expected.get(expectedBytes)
                    ok = ok && actual.contentEquals(expectedBytes)
                }
            }
            c93("level buffer matches faces and offsets", ok)
        }

        // C93-18: the injected radiance function is honoured — the seam
        // the tests use to pin generation against a controlled sky.
        run {
            val cube = PcDynamicCubemap.generate(noonSample().sky, noonSample().state, 4) { doubleArrayOf(1.0, 0.5, 0.25) }
            var ok = true
            for (face in 0 until PcDynamicCubemap.FACE_COUNT) {
                val t = cube.unpackTexel(0, face, 1, 2)
                if (abs(t[0] - 1.0f) > 0.02f || abs(t[1] - 0.5f) > 0.02f || abs(t[2] - 0.25f) > 0.02f) ok = false
            }
            c93("a constant radiance function fills every texel with it", ok)
        }

        // ---- ReflectionsManager lifecycle (fake GL backend) ----
        // Ids minted from 100 upward so a fresh id is unmistakable; the
        // live set is the fake's record of which ids still exist.
        class FakeCubemapGl(
            var supported: Boolean = true,
            var failCreate: Boolean = false,
        ) : PcCubemapGl {
            private var nextId = 100
            val liveIds = HashSet<Int>()
            var creates = 0
            val uploadedTo = ArrayList<Int>()
            val deleted = ArrayList<Int>()
            override fun supportsR11F_G11F_B10F(): Boolean = supported
            override fun createCubemap(cubemap: PcDynamicCubemap.Cubemap): Int? {
                if (failCreate) return null
                val id = nextId++
                creates++
                liveIds.add(id)
                // The upload touches only the fresh id, never an old one
                // (T91-2 — pinned by C93-23 below via this log).
                uploadedTo.add(id)
                return id
            }
            override fun deleteTexture(id: Int) {
                liveIds.remove(id)
                deleted.add(id)
            }
        }

        // C93-19: fingerprint — same sample → same; noon vs night → different.
        c93("fingerprint is stable for one sky and moves when the sky moves",
            PcReflectionsManager.fingerprint(noonSample()) == PcReflectionsManager.fingerprint(noonSample()) &&
                PcReflectionsManager.fingerprint(noonSample()) != PcReflectionsManager.fingerprint(nightSample()))

        // C93-20: first update builds.
        run {
            val gl = FakeCubemapGl()
            val mgr = PcReflectionsManager()
            val built = mgr.update(noonSample(), 0L, gl)
            c93("first update builds the cubemap",
                built && mgr.reflections != null && mgr.installed && mgr.rebuilds == 1 &&
                    gl.creates == 1 && gl.liveIds.contains(mgr.reflections))
        }

        // C93-21: same-sky update is a no-change (after the throttle window).
        run {
            val gl = FakeCubemapGl()
            val mgr = PcReflectionsManager()
            mgr.update(noonSample(), 0L, gl)
            val again = mgr.update(noonSample(), 2_000_000_000L, gl)
            c93("same-sky update rebuilds nothing",
                !again && mgr.rebuilds == 1 && gl.creates == 1)
        }

        // C93-22: throttle — a changed sky within 1 s waits; after 1 s it rebuilds.
        run {
            val gl = FakeCubemapGl()
            val mgr = PcReflectionsManager()
            mgr.update(noonSample(), 0L, gl)
            val early = mgr.update(nightSample(), 500_000_000L, gl)
            val late = mgr.update(nightSample(), 1_000_000_000L, gl)
            c93("a changed sky waits out the 1 s sync throttle, then rebuilds",
                !early && late && mgr.rebuilds == 2 && gl.creates == 2)
        }

        // C93-23: rebuild mints a FRESH id (T91-2 / D93-1) — the old id is
        // retired, never re-uploaded; the identity gate depends on it.
        run {
            val gl = FakeCubemapGl()
            val mgr = PcReflectionsManager()
            mgr.update(noonSample(), 0L, gl)
            val firstId = mgr.reflections
            mgr.update(nightSample(), 1_000_000_000L, gl)
            val secondId = mgr.reflections
            c93("a fingerprint change rebuilds as a fresh texture id",
                firstId != null && secondId != null && firstId != secondId &&
                    gl.uploadedTo == listOf(firstId, secondId) &&
                    gl.liveIds.contains(firstId) && gl.liveIds.contains(secondId))
        }

        // C93-24: destroyRetired deletes the retired id and only then.
        run {
            val gl = FakeCubemapGl()
            val mgr = PcReflectionsManager()
            mgr.update(noonSample(), 0L, gl)
            val firstId = mgr.reflections!!
            mgr.update(nightSample(), 1_000_000_000L, gl)
            val retiredAliveBefore = gl.liveIds.contains(firstId)
            mgr.destroyRetired(gl)
            val retiredGoneAfter = !gl.liveIds.contains(firstId) && gl.deleted.contains(firstId)
            mgr.destroyRetired(gl) // second call is a no-op
            c93("destroyRetired frees the retired id once, and only then",
                retiredAliveBefore && retiredGoneAfter && gl.liveIds.contains(mgr.reflections))
        }

        // C93-25: destroy() tears down and resets the fingerprint.
        run {
            val gl = FakeCubemapGl()
            val mgr = PcReflectionsManager()
            mgr.update(noonSample(), 0L, gl)
            val firstId = mgr.reflections!!
            mgr.update(nightSample(), 1_000_000_000L, gl)
            val secondId = mgr.reflections!!
            mgr.destroy(gl)
            val rebuilt = mgr.update(noonSample(), 2_000_000_000L, gl)
            c93("destroy tears the cubemap down and the next update rebuilds from scratch",
                mgr.reflections != null && rebuilt && mgr.rebuilds == 3 &&
                    !gl.liveIds.contains(firstId) && !gl.liveIds.contains(secondId))
        }

        // C93-26: uninstall() tears down and resets the fingerprint (flag-off path).
        run {
            val gl = FakeCubemapGl()
            val mgr = PcReflectionsManager()
            mgr.update(noonSample(), 0L, gl)
            val firstId = mgr.reflections!!
            mgr.uninstall(gl)
            val rebuilt = mgr.update(noonSample(), 1_000_000_000L, gl)
            c93("uninstall tears down and the next update rebuilds",
                !gl.liveIds.contains(firstId) && rebuilt && mgr.rebuilds == 2 &&
                    mgr.reflections != null && mgr.reflections != firstId)
        }

        // C93-27: format unsupported → false, null, 0 rebuilds, cached (D93-4).
        run {
            val gl = FakeCubemapGl(supported = false)
            val mgr = PcReflectionsManager()
            val first = mgr.update(noonSample(), 0L, gl)
            val second = mgr.update(nightSample(), 1_000_000_000L, gl)
            c93("unsupported format never builds, and the verdict is cached",
                !first && !second && mgr.reflections == null && !mgr.installed &&
                    mgr.rebuilds == 0 && gl.creates == 0)
        }

        // C93-28: build failure → false, previous cubemap stays, never throws.
        run {
            val gl = FakeCubemapGl()
            val mgr = PcReflectionsManager()
            mgr.update(noonSample(), 0L, gl)
            val firstId = mgr.reflections
            gl.failCreate = true
            val failed = mgr.update(nightSample(), 1_000_000_000L, gl)
            val stayedPut = mgr.reflections == firstId && mgr.rebuilds == 1
            gl.failCreate = false
            val recovered = mgr.update(nightSample(), 2_000_000_000L, gl)
            c93("a failed build keeps the previous cubemap and retries on the next sync",
                !failed && stayedPut && recovered && mgr.rebuilds == 2)
        }

        // C93-29: region-water holder (C91-4) — a second PcPrimWaterEnvBind
        // carries the region-water decision: bind 7 (changed), same-id
        // rebind is a no-change, null unbinds to the placeholder, and a
        // surface created after the cubemap landed starts bound.
        run {
            val region = PcPrimWaterEnvBind()
            val bind7 = region.bind(7)
            val bind7Ok = bind7.changed && bind7.texture == 7 && bind7.useEnvironmentMap
            val same = region.bind(7)
            // Capture the applied id NOW: the unbind below moves it to null.
            val stillSevenAfterSame = !same.changed && region.appliedTextureId == 7
            val fresh = region.bindForNewPrim()
            val freshOk = fresh.changed && fresh.texture == 7 && fresh.useEnvironmentMap
            val unbind = region.bind(null)
            val unbindOk = unbind.changed && unbind.texture == null && !unbind.useEnvironmentMap
            c93("region-water bind follows the same resolver rules as prim water",
                bind7Ok && stillSevenAfterSame && freshOk && unbindOk &&
                    region.appliedTextureId == null && !region.isBound)
        }

        // C93-30: the whole vector set ran (c84 V20 pattern).
        c93("all 29 reflections vectors ran", c93Run == 29)
    }

    private fun runMirrorCycle94WindChecks() {
        // Local counter: every C94 check goes through this wrapper so the
        // final check can prove the whole vector set ran (c84 V20 pattern).
        var c94Run = 0
        fun c94(name: String, ok: Boolean, detail: String = "") {
            c94Run++
            check("water prim c94-$c94Run: $name", ok, detail)
        }

        // ---- S/W/O renderer keys for prim water vs Android 1e424b26 ----
        // The trunk's 10 WaterPrimWindTest functions, transliterated 1:1,
        // plus the description → params → resolver integration and the
        // run counter. Same 64 KB reason for a separate function.
        val identity = Quat.IDENTITY
        val yaw90 = Quat.aroundZ((kotlin.math.PI / 2).toFloat())
        fun dirsEqual(a: FloatArray, b: FloatArray, eps: Float = 1e-6f): Boolean {
            if (a.size != b.size) return false
            for (i in a.indices) if (kotlin.math.abs(a[i] - b[i]) > eps) return false
            return true
        }
        fun approx(a: Float, b: Float, eps: Float = 1e-6f) = kotlin.math.abs(a - b) <= eps

        // C94-1: defaults — no keys, no change (trunk defaultsPassThrough).
        run {
            val r = PcWaterPrimWind.resolve(floatArrayOf(1f, 0.3f), floatArrayOf(0.4f, 0.75f), identity, null, null, null)
            c94("defaults pass through unchanged, scaledTime is identity",
                dirsEqual(r.largeDirection, floatArrayOf(1f, 0.3f)) &&
                    dirsEqual(r.smallDirection, floatArrayOf(0.4f, 0.75f)) &&
                    approx(r.timeScale, 1f) &&
                    approx(PcWaterPrimWind.scaledTime(10f, null), 10f))
        }

        // C94-2: S scales time (trunk timeScaleScalesTime).
        c94("time scale S scales uTime: 2x, 0 freezes, 4x, 0.5x",
            approx(PcWaterPrimWind.scaledTime(10f, 2f), 20f) &&
                approx(PcWaterPrimWind.scaledTime(10f, 0f), 0f) &&
                approx(PcWaterPrimWind.scaledTime(10f, 4f), 40f) &&
                approx(PcWaterPrimWind.scaledTime(10f, 0.5f), 5f))

        // C94-3: S clamps to the spec range (trunk timeScaleClampedToSpecRange).
        run {
            val r = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, null, null, 9f)
            c94("time scale clamps to 0..4 in scaledTime and in resolve",
                approx(PcWaterPrimWind.scaledTime(10f, 9f), 40f) &&
                    approx(PcWaterPrimWind.scaledTime(10f, -1f), 0f) &&
                    approx(r.timeScale, 4f))
        }

        // C94-4: O turns directions CCW in XY (trunk windRotationTurnsDirections).
        run {
            val r = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, null, 90f, null)
            c94("wind rotation 90 turns (1,0) into (0,1) and (0,1) into (-1,0)",
                dirsEqual(r.largeDirection, floatArrayOf(0f, 1f)) &&
                    dirsEqual(r.smallDirection, floatArrayOf(-1f, 0f)))
        }

        // C94-5: O 360 is identity (trunk windRotationFullTurnIsIdentity).
        run {
            val r = PcWaterPrimWind.resolve(floatArrayOf(1f, 0.3f), floatArrayOf(0.4f, 0.75f), identity, null, 360f, null)
            c94("wind rotation 360 is identity",
                dirsEqual(r.largeDirection, floatArrayOf(1f, 0.3f)) &&
                    dirsEqual(r.smallDirection, floatArrayOf(0.4f, 0.75f)))
        }

        // C94-6: O 180 flips (trunk windRotationHalfTurnFlips).
        run {
            val r = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, null, 180f, null)
            c94("wind rotation 180 flips both directions",
                dirsEqual(r.largeDirection, floatArrayOf(-1f, 0f)) &&
                    dirsEqual(r.smallDirection, floatArrayOf(0f, -1f)))
        }

        // C94-7: W scales magnitude (trunk windSpeedScalesMagnitude).
        run {
            val r = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, 2f, null, null)
            val half = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, 0.5f, null, null)
            c94("wind speed scales the scroll rate: 2x doubles, 0.5x halves",
                dirsEqual(r.largeDirection, floatArrayOf(2f, 0f)) &&
                    dirsEqual(r.smallDirection, floatArrayOf(0f, 2f)) &&
                    dirsEqual(half.largeDirection, floatArrayOf(0.5f, 0f)))
        }

        // C94-8: W clamps to the spec range (trunk windSpeedClampedToSpecRange).
        run {
            val fast = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, 100f, null, null)
            val slow = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, 0f, null, null)
            c94("wind speed clamps to 0.1..50",
                dirsEqual(fast.largeDirection, floatArrayOf(50f, 0f)) &&
                    dirsEqual(slow.largeDirection, floatArrayOf(0.1f, 0f)))
        }

        // C94-9: yaw first, then wind, then speed (trunk yawThenWindComposes).
        run {
            // Local (1, 0), yaw 90 -> world (0, 1); wind 90 -> (-1, 0); W 2 -> (-2, 0).
            val r = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f), yaw90, 2f, 90f, null)
            c94("yaw-then-wind composes: (1,0) yaw90 wind90 W2 is (-2,0)",
                dirsEqual(r.largeDirection, floatArrayOf(-2f, 0f)) &&
                    dirsEqual(r.smallDirection, floatArrayOf(-2f, 0f)))
        }

        // C94-10: yaw alone still rotates (trunk yawAloneStillRotates).
        run {
            val r = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), yaw90, null, null, null)
            c94("yaw alone rotates the directions into world frame",
                dirsEqual(r.largeDirection, floatArrayOf(0f, 1f)) &&
                    dirsEqual(r.smallDirection, floatArrayOf(-1f, 0f)))
        }

        // C94-11: the description keys flow into the resolver — planFor
        // with "S2 W2 O90 w1,0 v0,1" under a 90° yaw resolves exactly like
        // C94-9, and the time scale rides in the params.
        run {
            val id = Uuid.fromString("11111111-2222-3333-4444-555555555555")
            val obj = SimObject(
                localId = 1, fullId = id, scale = Vec3(2f, 4f, 1f),
                position = Vec3(10f, 20f, 30f), rotation = yaw90, params = PrimParams(),
            )
            val mesh = PrimVolume.build(obj.params)
            val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription("S2 W2 O90 w1,0 v0,1"), mesh, Env.DEFAULT_WATER)
                as WaterPrimRender.Plan.Water
            val p = plan.params
            val r = PcWaterPrimWind.resolve(p.largeWaveDirection, p.smallWaveDirection, obj.rotation, p.windSpeed, p.windRotation, p.timeScale)
            c94("description S2 W2 O90 w1,0 v0,1 under yaw90 resolves to (-2,0)/(0,-2) with timeScale 2",
                approx(p.timeScale ?: -1f, 2f) &&
                    approx(p.windSpeed ?: -1f, 2f) &&
                    approx(p.windRotation ?: -1f, 90f) &&
                    dirsEqual(r.largeDirection, floatArrayOf(-2f, 0f)) &&
                    dirsEqual(r.smallDirection, floatArrayOf(0f, -2f)) &&
                    approx(PcWaterPrimWind.scaledTime(10f, p.timeScale), 20f))
        }

        // C94-12: the whole vector set ran (c84 V20 pattern).
        c94("all 11 wind vectors ran", c94Run == 11)
    }

    private fun runMirrorCycle95ScrollChecks() {
        // Local counter: every C95 check goes through this wrapper so the
        // final check can prove the whole vector set ran (c84 V20 pattern).
        var c95Run = 0
        fun c95(name: String, ok: Boolean, detail: String = "") {
            c95Run++
            check("water prim c95-$c95Run: $name", ok, detail)
        }

        // ---- uWaveDir uniforms + normal-map scroll vs Android 1e424b26 ----
        // The trunk consumer vectors (the cycle-94 resolver is already
        // transliterated as C94-1..C94-10 — this cycle pins the CONSUMER:
        // the scroll offsets from PcWaterPrimScroll, the S/W/O keys
        // carried into them, and the lit-program shader text). Same 64 KB
        // reason for a separate function.
        val identity = Quat.IDENTITY
        val yaw90 = Quat.aroundZ((kotlin.math.PI / 2).toFloat())
        fun dirsEqual(a: FloatArray, b: FloatArray, eps: Float = 1e-6f): Boolean {
            if (a.size != b.size) return false
            for (i in a.indices) if (kotlin.math.abs(a[i] - b[i]) > eps) return false
            return true
        }
        fun approx(a: Float, b: Float, eps: Float = 1e-6f) = kotlin.math.abs(a - b) <= eps

        // C95-1: scroll rate doubles at W=2 (trunk consumer vector).
        run {
            val w1 = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, 1f, null, null)
            val w2 = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, 2f, null, null)
            val s1 = PcWaterPrimScroll.scrollOffsets(0f, 0f, 10f, w1.largeDirection, w1.smallDirection)
            val s2 = PcWaterPrimScroll.scrollOffsets(0f, 0f, 10f, w2.largeDirection, w2.smallDirection)
            c95("wind speed doubles the scroll rate: W=2 offsets are 2x W=1 (bigWave 0.55 vs 0.275, littleA 1.3 vs 0.65, littleB 1.0 vs 0.5)",
                approx(s2.bigWave[0], 2f * s1.bigWave[0]) && approx(s2.bigWave[0], 0.55f) &&
                    approx(s2.littleA[1], 2f * s1.littleA[1]) && approx(s2.littleA[1], 1.3f) &&
                    approx(s2.littleB[0], 2f * s1.littleB[0]) && approx(s2.littleB[0], 1f))
        }

        // C95-2: O rotates the scroll direction (trunk consumer vector).
        run {
            val flat = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, null, null, null)
            val turned = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, null, 90f, null)
            val s0 = PcWaterPrimScroll.scrollOffsets(0f, 0f, 10f, flat.largeDirection, flat.smallDirection)
            val s90 = PcWaterPrimScroll.scrollOffsets(0f, 0f, 10f, turned.largeDirection, turned.smallDirection)
            c95("wind rotation 90 turns the scroll direction 90 CCW: bigWave (0.275,0) -> (0,0.275), littleA (0,0.65) -> (-0.65,0)",
                dirsEqual(s0.bigWave, floatArrayOf(0.275f, 0f)) &&
                    dirsEqual(s90.bigWave, floatArrayOf(0f, 0.275f)) &&
                    dirsEqual(s0.littleA, floatArrayOf(0f, 0.65f)) &&
                    dirsEqual(s90.littleA, floatArrayOf(-0.65f, 0f)))
        }

        // C95-3: S=0 freezes the scroll (trunk consumer vector).
        run {
            val frozen = PcWaterPrimScroll.scrollOffsets(10f, 20f, PcWaterPrimWind.scaledTime(10f, 0f), floatArrayOf(1f, 0f), floatArrayOf(0f, 1f))
            c95("time scale 0 freezes the scroll: offsets equal the unscrolled base coords",
                approx(PcWaterPrimWind.scaledTime(10f, 0f), 0f) &&
                    dirsEqual(frozen.bigWave, floatArrayOf(0.4f, 0.8f)) &&
                    dirsEqual(frozen.littleA, floatArrayOf(4.5f, 18f)) &&
                    dirsEqual(frozen.littleB, floatArrayOf(1f, 4f)))
        }

        // C95-4: missing keys reproduce today's values (trunk consumer vector).
        run {
            val missing = PcWaterPrimWind.resolve(floatArrayOf(1f, 0.3f), floatArrayOf(0.4f, 0.75f), identity, null, null, null)
            val explicit = PcWaterPrimWind.resolve(floatArrayOf(1f, 0.3f), floatArrayOf(0.4f, 0.75f), identity, 1f, 0f, 1f)
            val tMissing = PcWaterPrimWind.scaledTime(10f, null)
            val sMissing = PcWaterPrimScroll.scrollOffsets(100f, 50f, tMissing, missing.largeDirection, missing.smallDirection)
            val sExplicit = PcWaterPrimScroll.scrollOffsets(100f, 50f, 10f, explicit.largeDirection, explicit.smallDirection)
            c95("missing keys reproduce today's values: no-key scroll equals explicit-defaults scroll, uTime is the raw frame time",
                approx(tMissing, 10f) &&
                    dirsEqual(sMissing.bigWave, sExplicit.bigWave) &&
                    dirsEqual(sMissing.littleA, sExplicit.littleA) &&
                    dirsEqual(sMissing.littleB, sExplicit.littleB) &&
                    dirsEqual(sMissing.bigWave, floatArrayOf(4.275f, 2.0825f)) &&
                    dirsEqual(sMissing.littleA, floatArrayOf(45.26f, 45.4875f)) &&
                    dirsEqual(sMissing.littleB, floatArrayOf(10.5f, 10.15f)))
        }

        // C95-5: analytic fallback untouched (trunk consumer vector).
        run {
            c95("analytic fallback untouched: gate off keeps the flat normal + wake slope, displacer hook still pins the shape",
                SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
                    .litShaderHasDisplacerCutTerm())
        }

        // C95-6: uTime still S-scaled in the scroll (trunk consumer vector).
        run {
            val dirs = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), identity, null, null, null)
            val s1 = PcWaterPrimScroll.scrollOffsets(0f, 0f, PcWaterPrimWind.scaledTime(10f, 1f), dirs.largeDirection, dirs.smallDirection)
            val s2 = PcWaterPrimScroll.scrollOffsets(0f, 0f, PcWaterPrimWind.scaledTime(10f, 2f), dirs.largeDirection, dirs.smallDirection)
            val sh = PcWaterPrimScroll.scrollOffsets(0f, 0f, PcWaterPrimWind.scaledTime(10f, 0.5f), dirs.largeDirection, dirs.smallDirection)
            c95("uTime stays S-scaled in the scroll: S=2 doubles the scroll delta, S=0.5 halves it",
                approx(s2.bigWave[0], 2f * s1.bigWave[0]) && approx(s2.bigWave[0], 0.55f) &&
                    approx(sh.bigWave[0], 0.5f * s1.bigWave[0]) && approx(sh.bigWave[0], 0.1375f))
        }

        // C95-7: scroll coefficients pinned against the trunk .mat (D95-1).
        run {
            val s = PcWaterPrimScroll.scrollOffsets(10f, 20f, 4f, floatArrayOf(1f, 0f), floatArrayOf(0f, 1f))
            c95("scroll coefficients are the trunk .mat's: t=uTime*0.5, bigWave (0.51,0.8), littleA (4.5,18.26), littleB (1.2,4.0)",
                dirsEqual(s.bigWave, floatArrayOf(0.51f, 0.8f)) &&
                    dirsEqual(s.littleA, floatArrayOf(4.5f, 18.26f)) &&
                    dirsEqual(s.littleB, floatArrayOf(1.2f, 4f)))
        }

        // C95-8: composition order end-to-end (D95-4, the C94-9 chain into the scroll).
        run {
            // Local (1, 0), yaw 90 -> world (0, 1); wind 90 -> (-1, 0); W 2 -> (-2, 0).
            val r = PcWaterPrimWind.resolve(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f), yaw90, 2f, 90f, null)
            val s = PcWaterPrimScroll.scrollOffsets(0f, 0f, 10f, r.largeDirection, r.smallDirection)
            c95("yaw-then-wind composes into the scroll: (-2,0) scrolls bigWave (-0.55,0), littleA (-1.3,0), littleB (-1,0)",
                dirsEqual(s.bigWave, floatArrayOf(-0.55f, 0f)) &&
                    dirsEqual(s.littleA, floatArrayOf(-1.3f, 0f)) &&
                    dirsEqual(s.littleB, floatArrayOf(-1f, 0f)))
        }

        // C95-9: per-sync resolve with the live item rotation (D95-4, the C94-11 integration into the scroll).
        run {
            val id = Uuid.fromString("11111111-2222-3333-4444-555555555555")
            val obj = SimObject(
                localId = 1, fullId = id, scale = Vec3(2f, 4f, 1f),
                position = Vec3(10f, 20f, 30f), rotation = yaw90, params = PrimParams(),
            )
            val mesh = PrimVolume.build(obj.params)
            val plan = WaterPrimRender.planFor(obj, WaterPrim.parseDescription("S2 W2 O90 w1,0 v0,1"), mesh, Env.DEFAULT_WATER)
                as WaterPrimRender.Plan.Water
            val p = plan.params
            val r = PcWaterPrimWind.resolve(p.largeWaveDirection, p.smallWaveDirection, obj.rotation, p.windSpeed, p.windRotation, p.timeScale)
            val s = PcWaterPrimScroll.scrollOffsets(0f, 0f, PcWaterPrimWind.scaledTime(10f, p.timeScale), r.largeDirection, r.smallDirection)
            c95("description S2 W2 O90 w1,0 v0,1 under yaw90 scrolls bigWave (-1.1,0), littleA (0,-2.6), littleB (-2,0) at S-scaled time",
                approx(p.timeScale ?: -1f, 2f) &&
                    dirsEqual(s.bigWave, floatArrayOf(-1.1f, 0f)) &&
                    dirsEqual(s.littleA, floatArrayOf(0f, -2.6f)) &&
                    dirsEqual(s.littleB, floatArrayOf(-2f, 0f)))
        }

        // C95-10: shader declarations (the lit program hook pins the whole scroll).
        c95("lit shader declares the scroll uniforms and carries the three trunk scroll lines, gated, in order",
            SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
                .litShaderHasWaterPrimNormalMapScroll())

        // C95-11: single-map deviation (D95-2 — the trunk's blend-0 collapse).
        c95("single map only: one normal-map sampler, no second map, no blend uniform, sampled exactly 3 times",
            SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
                .litShaderHasSingleNormalMap())

        // C95-12: the whole vector set ran (c84 V20 pattern).
        c95("all 11 scroll vectors ran", c95Run == 11)
    }

    private fun runMirrorCycle96TurbulenceChecks() {
        // Local counter: every C96 check goes through this wrapper so the
        // final check can prove the whole vector set ran (c84 V20 pattern).
        var c96Run = 0
        fun c96(name: String, ok: Boolean, detail: String = "") {
            c96Run++
            check("water prim c96-$c96Run: $name", ok, detail)
        }

        // ---- T turbulence on prim water vs Android 20ed5243 ----
        // The trunk's 4 WaterTurbulenceMaterialTest methods are all
        // shader-text pins, so they land as one conjunction in
        // litShaderHasWaterTurbulence (the C95-10 pattern); the numeric
        // vectors pin the mirror (PcWaterTurbulence) and the feed chain.
        // Same 64 KB reason for a separate function.
        fun approx(a: Float, b: Float, eps: Float = 1e-6f) = kotlin.math.abs(a - b) <= eps
        fun vecEqual(a: FloatArray, b: FloatArray, eps: Float = 1e-6f): Boolean {
            if (a.size != b.size) return false
            for (i in a.indices) if (!approx(a[i], b[i], eps)) return false
            return true
        }
        fun renderer() = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        val w1 = floatArrayOf(1f, 2f, 3f)
        val w2 = floatArrayOf(0.5f, 0.25f, 0.125f)
        val w3 = floatArrayOf(2f, 1f, 0.5f)

        // C96-1: the turbulence hook — the four trunk tests as one shader
        // contract (declaration, boosted line + old line gone, exactly 3
        // reads inside the gated branch, fallback boundary).
        c96("lit shader carries the T boost: uTurbulence declared, boosted wavef line, old line gone, exactly 3 reads in the gated branch, no slope scale",
            renderer().litShaderHasWaterTurbulence())

        // C96-2: the scroll hook still passes with the boosted combine line.
        c96("scroll hook still passes with the boosted combine line",
            renderer().litShaderHasWaterPrimNormalMapScroll())

        // C96-3: the single-map hook still passes.
        c96("single-map hook still passes",
            renderer().litShaderHasSingleNormalMap())

        // C96-4: the displacer-cut hook still passes (C95-5 pattern:
        // the flat initialiser + wake slope are intact — the gate-off
        // water-prim normal is now the analytic branch, cycle 97,
        // D97-11 — so the label says initialiser, not fallback).
        c96("displacer-cut hook still passes: flat initialiser + wake slope intact",
            renderer().litShaderHasDisplacerCutTerm())

        // C96-5: T=0 identity — null and 0 both give today's un-boosted
        // combine (trunk: T=0 reproduces today's surface exactly).
        run {
            val atZero = PcWaterTurbulence.combineWaves(w1, w2, w3, 0f)
            val atNull = PcWaterTurbulence.combineWaves(w1, w2, w3, null)
            c96("T=0 identity: combine at 0 and at null both equal today's (1.2, 1.35, 1.675)",
                vecEqual(atZero, floatArrayOf(1.2f, 1.35f, 1.675f)) &&
                    vecEqual(atNull, floatArrayOf(1.2f, 1.35f, 1.675f)) &&
                    vecEqual(atZero, atNull))
        }

        // C96-6: T=1 doubles the small waves (trunk: the small waves
        // count double at T=1).
        run {
            val atOne = PcWaterTurbulence.combineWaves(w1, w2, w3, 1f)
            c96("T=1 doubles the small waves: combine equals (1.9, 1.7, 1.85)",
                vecEqual(atOne, floatArrayOf(1.9f, 1.7f, 1.85f)))
        }

        // C96-7: T=0.5 mid golden — the boost is relative, not a uniform
        // scale; the big wave alone is untouched by T at any value.
        run {
            val atHalf = PcWaterTurbulence.combineWaves(w1, w2, w3, 0.5f)
            val bigOnly = PcWaterTurbulence.combineWaves(w1, floatArrayOf(0f, 0f, 0f), floatArrayOf(0f, 0f, 0f), 1f)
            c96("T=0.5 mid golden (1.55, 1.525, 1.7625); big wave alone is untouched by T",
                vecEqual(atHalf, floatArrayOf(1.55f, 1.525f, 1.7625f)) &&
                    vecEqual(bigOnly, floatArrayOf(0.5f, 1f, 1.5f)))
        }

        // C96-8: factor clamps — null = 0 = 1.0, 1 = 2.0, out-of-range
        // values clamp (the parser coerces too; the factor is safe on
        // raw floats).
        run {
            c96("factor clamps: null->1, 0->1, 0.5->1.5, 1->2, 2->2, -0.5->1",
                approx(PcWaterTurbulence.turbulenceFactor(null), 1f) &&
                    approx(PcWaterTurbulence.turbulenceFactor(0f), 1f) &&
                    approx(PcWaterTurbulence.turbulenceFactor(0.5f), 1.5f) &&
                    approx(PcWaterTurbulence.turbulenceFactor(1f), 2f) &&
                    approx(PcWaterTurbulence.turbulenceFactor(2f), 2f) &&
                    approx(PcWaterTurbulence.turbulenceFactor(-0.5f), 1f))
        }

        // C96-9: end-to-end feed + region water 0 — description T0.5
        // parses, resolves into the params, and combines boosted; an
        // empty description (region water: no description) carries no T
        // and combines as today; the parser clamps T2/T-1.
        run {
            val settings = WaterPrim.parseDescription("T0.5")
            val params = WaterPrimRender.resolveParams(settings, Env.DEFAULT_WATER, null)
            val boosted = PcWaterTurbulence.combineWaves(
                floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 1f),
                params.turbulence,
            )
            val plain = WaterPrimRender.resolveParams(WaterPrim.parseDescription(""), Env.DEFAULT_WATER, null)
            val unboosted = PcWaterTurbulence.combineWaves(
                floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 1f),
                plain.turbulence,
            )
            c96("feed chain T0.5 parses, resolves, combines (0.5, 0.3, 0.45); empty description is today's (0.5, 0.2, 0.3); T2 clamps to 1, T-1 to 0",
                approx(settings.turbulence ?: -1f, 0.5f) &&
                    approx(params.turbulence ?: -1f, 0.5f) &&
                    approx(PcWaterTurbulence.turbulenceFactor(params.turbulence), 1.5f) &&
                    vecEqual(boosted, floatArrayOf(0.5f, 0.3f, 0.45f)) &&
                    plain.turbulence == null &&
                    vecEqual(unboosted, floatArrayOf(0.5f, 0.2f, 0.3f)) &&
                    approx(WaterPrim.parseDescription("T2").turbulence ?: -1f, 1f) &&
                    approx(WaterPrim.parseDescription("T-1").turbulence ?: -1f, 0f))
        }

        // C96-10: the whole vector set ran (c84 V20 pattern).
        c96("all 9 turbulence vectors ran", c96Run == 9)
    }

    private fun runMirrorCycle97AnalyticChecks() {
        // Local counter: every C97 check goes through this wrapper so the
        // final check can prove the whole vector set ran (c84 V20 pattern).
        var c97Run = 0
        fun c97(name: String, ok: Boolean, detail: String = "") {
            c97Run++
            check("water prim c97-$c97Run: $name", ok, detail)
        }

        // ---- Analytic four-wave fallback on prim water vs Android 20ed5243 ----
        // The trunk's analytic branch (water.mat :220-254) has no
        // trunk-side unit test — the vectors below are computed from
        // the trunk lines with float32 arithmetic (goldens in the
        // cycle-97 spec, §5); the shader text is pinned separately by
        // litShaderHasWaterAnalyticFallback. Same 64 KB reason for a
        // separate function.
        fun approx(a: Float, b: Float, eps: Float = 1e-6f) = kotlin.math.abs(a - b) <= eps
        fun vecEqual(a: FloatArray, b: FloatArray, eps: Float = 1e-6f): Boolean {
            if (a.size != b.size) return false
            for (i in a.indices) if (!approx(a[i], b[i], eps)) return false
            return true
        }
        fun renderer() = SceneRenderer({ }, { null }, { }, { }, { _, _ -> null }, { }, { null }, { })
        // The worked fragment: world (10, 20), 25 m from the eye,
        // looking straight down (viewDir.z = 1), S-scaled time 2.5.
        val px = PcWaterAnalytic.pixelAngle(1.05f, 720)
        fun slopeAt(dist: Float, viewDirZ: Float, turbulence: Float?) =
            PcWaterAnalytic.analyticSlope(10f, 20f, dist, px, viewDirZ, 2.5f, turbulence)
        fun normalAt(dist: Float, viewDirZ: Float, turbulence: Float?) =
            PcWaterAnalytic.analyticNormal(10f, 20f, dist, px, viewDirZ, 2.5f, turbulence)

        // C97-1: the analytic hook — the trunk branch in bridge
        // spelling (uniforms, else-if branch, direction unpack,
        // footprint, four-wave loop, slope scale, slope normal,
        // ordering, wake after and unscaled, fresnel absent).
        c97("lit shader carries the analytic four-wave fallback: wave tables + pixel angle + normal scale + gate, trunk-verbatim branch, wake after and unscaled, no fresnel",
            renderer().litShaderHasWaterAnalyticFallback())

        // C97-2: the scroll hook still passes with the else-if branch
        // after it (ordering gate < bigWave < littleB < n-line).
        c97("scroll hook still passes with the analytic branch after it",
            renderer().litShaderHasWaterPrimNormalMapScroll())

        // C97-3: the turbulence hook still passes, updated for the
        // fourth uTurbulence occurrence (the analytic slope scale).
        c97("turbulence hook still passes with the analytic slope scale as the fourth read",
            renderer().litShaderHasWaterTurbulence())

        // C97-4: the displacer-cut hook still passes (flat initialiser
        // + wake slope intact).
        c97("displacer-cut hook still passes: flat initialiser + wake slope intact",
            renderer().litShaderHasDisplacerCutTerm())

        // C97-5: the wave tables are the trunk WATER_WAVES (sky.ts),
        // unpacked the trunk's way, with the 0.06 normal scale.
        c97("wave tables equal the trunk WATER_WAVES; direction unpack matches uDirection01/uDirection23; normal scale 0.06",
            vecEqual(PcWaterAnalytic.FREQUENCY, floatArrayOf(17.951958f, 12.566371f, 8.975979f, 15.707963f)) &&
                vecEqual(PcWaterAnalytic.PHASE, floatArrayOf(1.73f, 0.64f, 1.27f, 0.9f)) &&
                vecEqual(PcWaterAnalytic.AMPLITUDE, floatArrayOf(0.5f, 0.5f, 0.3f, 0.4f)) &&
                vecEqual(PcWaterAnalytic.DIRECTION01, floatArrayOf(1f, 0.3f, 0.4f, 0.75f)) &&
                vecEqual(PcWaterAnalytic.DIRECTION23, floatArrayOf(-0.5f, 0.7f, 0.63f, -0.3f)) &&
                approx(PcWaterAnalytic.NORMAL_SCALE, 0.06f) &&
                vecEqual(PcWaterAnalytic.direction(0), floatArrayOf(1f, 0.3f)) &&
                vecEqual(PcWaterAnalytic.direction(1), floatArrayOf(0.4f, 0.75f)) &&
                vecEqual(PcWaterAnalytic.direction(2), floatArrayOf(-0.5f, 0.7f)) &&
                vecEqual(PcWaterAnalytic.direction(3), floatArrayOf(0.63f, -0.3f)))

        // C97-6: T=0 identity + (1+T) scale — the slope at T=0 is the
        // unscaled four-wave golden; T=1 doubles it exactly, T=0.5
        // scales it by 1.5; null (key absent) is T=0; the normals
        // follow the scaled slopes.
        run {
            val s0 = slopeAt(25f, 1f, 0f)
            val sNull = slopeAt(25f, 1f, null)
            val sHalf = slopeAt(25f, 1f, 0.5f)
            val sOne = slopeAt(25f, 1f, 1f)
            c97("T=0 identity: slope (-2.4864552, -4.0680633), normal (0.14343384, 0.2346706, 0.9614346); T=1 doubles the slope, T=0.5 scales it 1.5x, null is T=0",
                vecEqual(s0, floatArrayOf(-2.4864552f, -4.0680633f), 1e-4f) &&
                    vecEqual(sNull, s0, 1e-4f) &&
                    vecEqual(sHalf, floatArrayOf(s0[0] * 1.5f, s0[1] * 1.5f), 1e-4f) &&
                    vecEqual(sOne, floatArrayOf(s0[0] * 2f, s0[1] * 2f), 1e-4f) &&
                    vecEqual(normalAt(25f, 1f, 0f), floatArrayOf(0.14343384f, 0.2346706f, 0.9614346f), 1e-4f) &&
                    vecEqual(normalAt(25f, 1f, 0.5f), floatArrayOf(0.20564786f, 0.33645833f, 0.9189694f), 1e-4f) &&
                    vecEqual(normalAt(25f, 1f, 1f), floatArrayOf(0.25898322f, 0.42371973f, 0.86798006f), 1e-4f))
        }

        // C97-7: footprint fade — at 200 m only the longest wave
        // survives (weight 0.080602); at 500 m every weight is 0, so
        // the slope is (0, 0) and the normal is flat (0, 0, 1); at a
        // grazing view (viewDir.z 0.02, clamped to 0.1) the footprint
        // stretches past every wave and the slope is 0 too.
        run {
            val far = slopeAt(200f, 1f, 0f)
            val gone = slopeAt(500f, 1f, 0f)
            val grazing = slopeAt(25f, 0.02f, 0f)
            c97("footprint fade: at 200 m only wave 2 survives (0.07045946, -0.09864325); at 500 m and at grazing view the slope is 0 and the normal is flat",
                vecEqual(far, floatArrayOf(0.07045946f, -0.09864325f), 1e-4f) &&
                    vecEqual(normalAt(200f, 1f, 0f), floatArrayOf(-0.0042274557f, 0.0059184385f, 0.99997354f), 1e-4f) &&
                    vecEqual(gone, floatArrayOf(0f, 0f)) &&
                    vecEqual(normalAt(500f, 1f, 0f), floatArrayOf(0f, 0f, 1f)) &&
                    vecEqual(grazing, floatArrayOf(0f, 0f)) &&
                    kotlin.math.abs(far[0]) < kotlin.math.abs(slopeAt(25f, 1f, 0f)[0]))
        }

        // C97-8: analytic fresnel — overhead 0, grazing 1, mid 0.64,
        // both clamps.
        run {
            val flat = floatArrayOf(0f, 0f, 1f)
            c97("analytic fresnel: overhead 0, grazing 1, mid 0.64, low clamp 0, high clamp 1",
                approx(PcWaterAnalytic.analyticFresnel(flat, floatArrayOf(0f, 0f, 1f), 0.5f, 0.5f), 0f, 1e-5f) &&
                    approx(PcWaterAnalytic.analyticFresnel(flat, floatArrayOf(1f, 0f, 0f), 0.5f, 0.5f), 1f, 1e-5f) &&
                    approx(PcWaterAnalytic.analyticFresnel(flat, floatArrayOf(0f, 0.8660254f, 0.5f), 0.6f, 0.4f), 0.64f, 1e-5f) &&
                    approx(PcWaterAnalytic.analyticFresnel(flat, floatArrayOf(0f, 0f, 1f), 0.2f, 0.9f), 0f, 1e-5f) &&
                    approx(PcWaterAnalytic.analyticFresnel(flat, floatArrayOf(1f, 0f, 0f), 2.0f, 0.5f), 1f, 1e-5f))
        }

        // C97-9: pixel angle — the web renderer's formula, the 720
        // default, and the 1080 = 2/3 of 720 scaling.
        run {
            c97("pixel angle: 2*tan(fov/2)/height; 720 default on bad height; 1080 is 2/3 of 720",
                approx(px, 0.0016089446f) &&
                    approx(PcWaterAnalytic.pixelAngle(1.05f, 0), px) &&
                    approx(PcWaterAnalytic.pixelAngle(1.05f, -3), px) &&
                    approx(PcWaterAnalytic.pixelAngle(1.05f, 1080), px * (2f / 3f)))
        }

        // C97-10: end-to-end feed — description T0.5 parses, resolves
        // into the params, and scales the analytic slope 1.5x; the
        // resolved default fresnel pair (offset 0.5, scale 0.3999)
        // gives the overhead fresnel 0.04008.
        run {
            val settings = WaterPrim.parseDescription("T0.5")
            val params = WaterPrimRender.resolveParams(settings, Env.DEFAULT_WATER, null)
            val sFed = PcWaterAnalytic.analyticSlope(10f, 20f, 25f, px, 1f, 2.5f, params.turbulence)
            val sPlain = slopeAt(25f, 1f, 0f)
            val fres = PcWaterAnalytic.analyticFresnel(
                floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, 1f),
                params.fresnelOffset, params.fresnelScale,
            )
            c97("feed chain T0.5 parses, resolves, scales the analytic slope 1.5x; default fresnel pair gives overhead 0.04008",
                approx(settings.turbulence ?: -1f, 0.5f) &&
                    approx(params.turbulence ?: -1f, 0.5f) &&
                    vecEqual(sFed, floatArrayOf(sPlain[0] * 1.5f, sPlain[1] * 1.5f), 1e-4f) &&
                    approx(params.fresnelOffset, 0.5f) &&
                    approx(params.fresnelScale, 0.3999f) &&
                    approx(fres, 0.04008f, 1e-5f))
        }

        // C97-11: the single-map hook still passes (the analytic
        // branch adds no second map, no blend uniform).
        c97("single-map hook still passes",
            renderer().litShaderHasSingleNormalMap())

        // C97-12: the whole vector set ran (c84 V20 pattern).
        c97("all 11 analytic vectors ran", c97Run == 11)
    }

    /** The persistence checks (hardening pass) — atomic settings writes,
     * the app settings round-trip through them, and log rotation. Every
     * check works in a temp dir and restores the globals it touches. */
    private fun runPersistenceChecks() {
        val dir = kotlin.io.path.createTempDirectory("lp-persist").toFile()
        try {
            // AtomicFiles.writeText: create, replace, and directory creation.
            val fresh = File(dir, "sub/dir/fresh.txt")
            check("persist: atomic write creates missing parent directories",
                AtomicFiles.writeText(fresh, "hello") && fresh.readText() == "hello")
            check("persist: atomic write replaces the whole file (no tail of the longer old content)",
                AtomicFiles.writeText(fresh, "hi") && fresh.readText() == "hi")
            check("persist: atomic write is UTF-8 and round-trips non-ASCII",
                AtomicFiles.writeText(fresh, "café — 日本語") && fresh.readText() == "café — 日本語")

            // A failure mid-write must leave the previous content untouched.
            val kept = File(dir, "kept.txt")
            AtomicFiles.writeText(kept, "previous settings")
            val failed = AtomicFiles.write(kept) { out ->
                out.write("half-writ".toByteArray())
                throw java.io.IOException("disk full")
            }
            check("persist: a failing write returns false and keeps the old file intact",
                !failed && kept.readText() == "previous settings")

            val leftovers = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".tmp") }.toList()
            check("persist: no temporary files are left behind after success or failure",
                leftovers.isEmpty())

            // The app settings file goes through the same path, and an
            // interrupted save must not cost the install its device id.
            val settings = File(dir, "linkpoint-pc.properties")
            val config = AppConfig(deviceId = "device-id-under-test", username = "Tester Resident", soundVolume = 35)
            check("persist: AppConfig.save writes atomically and reports success", config.save(settings))
            val reloaded = AppConfig.load(settings)
            check("persist: AppConfig round-trip keeps the device id, user name and volume",
                reloaded.deviceId == "device-id-under-test" &&
                    reloaded.username == "Tester Resident" && reloaded.soundVolume == 35)
            settings.writeText("")
            check("persist: an emptied settings file loads as defaults instead of throwing",
                AppConfig.load(settings).soundVolume == AppConfig().soundVolume)

            // Log rotation: one bounded window plus a single backup.
            val savedFile = AppLog.file
            val savedMax = AppLog.maxBytes
            try {
                val log = File(dir, "linkpoint-pc.log")
                AppLog.file = log
                AppLog.maxBytes = 60
                AppLog.info("first line")
                AppLog.info("second line")
                AppLog.info("third line that pushes the file past the bound for sure")
                val backup = File(dir, "linkpoint-pc.log.1")
                check("persist: the log rotates at maxBytes into a single .1 backup",
                    backup.isFile && backup.readText().contains("first line"))
                check("persist: the current log holds the newest line after rotation",
                    log.readText().contains("third line"))
                AppLog.maxBytes = 1024L * 1024L
                val sizeBefore = log.length()
                AppLog.info("still under the bound now")
                check("persist: no rotation happens while the log is under maxBytes",
                    log.length() > sizeBefore && log.readText().contains("still under the bound now"))
            } finally {
                AppLog.file = savedFile
                AppLog.maxBytes = savedMax
                LpLog.buffer.clear()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
