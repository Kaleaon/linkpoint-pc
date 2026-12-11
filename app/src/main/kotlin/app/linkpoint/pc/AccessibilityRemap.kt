package app.linkpoint.pc

import java.awt.event.KeyEvent
import java.io.File

/**
 * U-74 Accessibility pack — keyboard remapping (mirror cycle 43, spec §4).
 *
 * Reference: the WinUI 3 shell spec
 * `u74-accessibility-spec.md` §§4–4.5 + `game-controller-ui-spec.md`
 * §§6/9/11 + the base core's `GameControl.kt` (`GameControlAction`,
 * `defaultGameControlMappings` — the viewer's ModeMappings tables).
 *
 * What this file owns: the Avatar-mode keyboard table (the §4.2 rows),
 * the hold↔toggle column (§4.3), the conflict rules (§4.4), and the
 * `keyboard` + `hold_toggle` sections of the shell-owned controller
 * mappings file (§4.5, LLSD-XML, diffs only). The controller tables
 * themselves already exist in the spec; the bridge has no controller
 * UI yet, so this file is the model + persistence the editor drives —
 * the editor lives in `RemapEditor.kt`.
 *
 * Honest limits:
 * - The bridge has NO keyboard movement at all (game-controller spec
 *   §9, correction K4: `Main.kt` contains no `setMovement`, no WASD,
 *   no `KeyEvent` handling). The remap editor is LIVE as an editor
 *   (it writes the §11 file); the EFFECT is gated on the movement path
 *   landing (the B8.5 `lp_set_movement` export / the WinUI keyboard
 *   handler). Nothing here claims an avatar moves on a remapped key
 *   today — T8 (the on-device latch proof) is Joe-gated on his PC.
 * - Row labels: the file keys follow the spec §4.5 file-format example
 *   verbatim ("Walk forward"). The viewer's ModeMappings button labels
 *   are "Advance forward" / "Advance back" (`GameControlAction`, base
 *   `GameControl.kt:269-270`) — the keyboard table is a SEPARATE shell
 *   table, not the ModeMappings table, so no ModeMappings key is
 *   renamed; the U-74 base claim may unify the labels if it wants the
 *   file keys to be the ModeMappings labels instead (open item O-U74-11
 *   in this file's KDoc — carried, not decided here).
 * - Defaults: the spec pins WASD + QE only (§4.2: "the defaults are
 *   the existing behaviour, written down"). The other rows have NO
 *   pinned default anywhere in the spec or the survey, so they default
 *   to Unbound — this file does not invent Space/Shift defaults the
 *   spec never wrote. The claim pins the rest.
 * - The mappings file holds ONLY the two new sections in this bridge
 *   (no `mappings` / `devices` / `haptics` sections exist here yet).
 *   When the controller tables land, the writer must merge-preserve
 *   the other sections instead of rewriting the whole file (open item
 *   O-U74-12 — the save below writes the full file today because the
 *   two sections are all it contains).
 * - No CmdLine keybinding surface exists (K-U74-7): CmdLine matches
 *   TYPED WORDS, not keys, so the remap UI shows no phantom "CmdLine
 *   bindings" list and no phantom conflict.
 * Shell code is UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** Hold or Toggle for one action row (spec §4.3). Default HOLD for every action. */
enum class RemapHoldMode(val key: String, val label: String) {
    HOLD("hold", "Hold"),
    TOGGLE("toggle", "Toggle");

    companion object {
        fun fromKey(key: String?): RemapHoldMode =
            entries.firstOrNull { it.key == key } ?: HOLD
    }
}

/** One keyboard-table row: the action label + whether a toggle is meaningful for it (spec §4.3). */
data class RemapAction(val label: String, val toggleable: Boolean)

/**
 * The Avatar-mode keyboard table (spec §4.2 rows, in the spec's order).
 * Toggleable: Walk, fly, mouselook, camera orbit, push-to-talk + run
 * (the Indy Jones Toggle Sprint template). Every other action shows
 * the control disabled with "Hold only" — a toggle on Jump would latch
 * the avatar into the air.
 */
val REMAP_AVATAR_ACTIONS: List<RemapAction> = listOf(
    RemapAction("Walk forward", toggleable = true),
    RemapAction("Walk back", toggleable = true),
    RemapAction("Strafe left", toggleable = false),
    RemapAction("Strafe right", toggleable = false),
    RemapAction("Turn left", toggleable = false),
    RemapAction("Turn right", toggleable = false),
    RemapAction("Jump", toggleable = false),
    RemapAction("Fly up", toggleable = true),
    RemapAction("Fly down", toggleable = true),
    RemapAction("Run", toggleable = true),
    RemapAction("Mouselook", toggleable = true),
    RemapAction("Camera orbit", toggleable = true),
    RemapAction("Push to talk", toggleable = true),
    RemapAction("Sit/Stand", toggleable = false),
)

/** The pinned defaults (spec §4.2/§9 fixture: WASD + QE). Every other row defaults to Unbound. */
val REMAP_DEFAULT_KEYS: Map<String, String> = mapOf(
    "Walk forward" to "KeyW",
    "Walk back" to "KeyS",
    "Strafe left" to "KeyA",
    "Strafe right" to "KeyD",
    "Turn left" to "KeyQ",
    "Turn right" to "KeyE",
)

/** The display text for an unbound row — never blank (spec §4.2). */
const val REMAP_UNBOUND_LABEL: String = "Unbound"

/** The push-to-talk collision warning (spec §4.4c). */
const val REMAP_PTT_SHARES_KEY_PREFIX: String = "Push-to-talk shares a key with "

/**
 * The keyboard remap state: label → VirtualKey name (diffs only; an
 * absent label is the default key, or Unbound when the spec pins no
 * default), and label → hold/toggle choice (diffs only; absent = HOLD).
 */
data class KeyboardRemap(
    val bindings: Map<String, String> = emptyMap(),
    val holdToggle: Map<String, RemapHoldMode> = emptyMap(),
) {
    /** The VirtualKey name bound to [label], or null when Unbound (an explicitly unbound row stores the sentinel). */
    fun keyFor(label: String): String? {
        val stored = bindings[label]
        if (stored == UNBOUND_SENTINEL) return null
        return stored ?: REMAP_DEFAULT_KEYS[label]
    }

    /** The hold/toggle choice for [label] (HOLD when absent). */
    fun modeFor(label: String): RemapHoldMode = holdToggle[label] ?: RemapHoldMode.HOLD

    /** The action (other than [label]) currently bound to [key], or null when the key is free. */
    fun conflictingAction(key: String, label: String): String? =
        REMAP_AVATAR_ACTIONS.firstOrNull { it.label != label && keyFor(it.label) == key }?.label

    /**
     * Applies a rebind of [label] to [key] under [resolution] when a
     * conflict exists. Swap exchanges the two bindings; Replace steals
     * the key and unbinds the other action (the other row shows
     * "Unbound"); Cancel keeps the old binding. Never a silent steal
     * (spec §4.4a). Binding to null unbinds the action.
     */
    fun applyRebind(label: String, key: String?, resolution: RemapConflictResolution): KeyboardRemap {
        val other = key?.let { conflictingAction(it, label) }
        if (other == null || resolution == RemapConflictResolution.CANCEL) {
            if (resolution == RemapConflictResolution.CANCEL) return this
            return withBinding(label, key)
        }
        return when (resolution) {
            RemapConflictResolution.SWAP -> {
                val oldKey = keyFor(label)
                withBinding(label, key).withBinding(other, oldKey)
            }
            RemapConflictResolution.REPLACE -> withBinding(label, key).withBinding(other, null)
            RemapConflictResolution.CANCEL -> this
        }
    }

    /** Stores [key] for [label] (null unbinds), keeping diffs-only form. */
    fun withBinding(label: String, key: String?): KeyboardRemap {
        val default = REMAP_DEFAULT_KEYS[label]
        val next = bindings.toMutableMap()
        if (key == default) next.remove(label) else if (key == null) next[label] = UNBOUND_SENTINEL else next[label] = key
        return copy(bindings = next)
    }

    /** Stores [mode] for [label] (HOLD is the default and is not stored). */
    fun withMode(label: String, mode: RemapHoldMode): KeyboardRemap {
        val next = holdToggle.toMutableMap()
        if (mode == RemapHoldMode.HOLD) next.remove(label) else next[label] = mode
        return copy(holdToggle = next)
    }

    /** Restores the defaults: WASD + QE, all HOLD. */
    fun reset(): KeyboardRemap = DEFAULT

    /**
     * The §4.4c warning: push-to-talk shares a key with a movement
     * action — both will fire. Null when no sharing exists.
     */
    fun pushToTalkWarning(): String? {
        val pttKey = keyFor("Push to talk") ?: return null
        val other = REMAP_AVATAR_ACTIONS.firstOrNull {
            it.label != "Push to talk" && keyFor(it.label) == pttKey
        } ?: return null
        return "$REMAP_PTT_SHARES_KEY_PREFIX${other.label} — both will fire."
    }

    companion object {
        /** The sentinel stored for an explicitly unbound action (diffs-only: a row the user unbound). */
        const val UNBOUND_SENTINEL: String = "<unbound>"

        val DEFAULT = KeyboardRemap()

        /**
         * Parses the two sections out of a mappings-file text. Unknown
         * labels and unknown key names are DROPPED (the §11 rule — a
         * stale label must not resurrect a dead binding); the dropped
         * names are returned so the caller can log them.
         */
        fun parseSections(text: String): Pair<KeyboardRemap, List<String>> {
            val dropped = mutableListOf<String>()
            fun sectionMap(section: String): Map<String, String> {
                val out = mutableMapOf<String, String>()
                val start = text.indexOf("<key>$section</key>")
                if (start < 0) return out
                val mapStart = text.indexOf("<map>", start)
                if (mapStart < 0) return out
                // The section's close is the MATCHING </map> — the AVATAR
                // sub-map closes first, so the first </map> in the text
                // is the inner close, not the section's (a first-</map>
                // scan truncated every section to an empty body).
                val mapEnd = matchingMapEnd(text, mapStart) ?: return out
                val body = text.substring(mapStart, mapEnd)
                // The AVATAR sub-map: <key>AVATAR</key><map> ... </map>.
                val avatarStart = body.indexOf("<key>AVATAR</key>")
                val inner = if (avatarStart < 0) body else {
                    val innerStart = body.indexOf("<map>", avatarStart)
                    if (innerStart < 0) return out
                    val innerEnd = matchingMapEnd(body, innerStart) ?: return out
                    body.substring(innerStart, innerEnd)
                }
                var i = 0
                while (true) {
                    val k0 = inner.indexOf("<key>", i)
                    if (k0 < 0) break
                    val k1 = inner.indexOf("</key>", k0)
                    if (k1 < 0) break
                    // The <string> must belong to this <key>: it has to
                    // come before the next <key> (otherwise this key has
                    // no value — e.g. a bare section key — and the pair
                    // must not swallow the next entry's value).
                    val kNext = inner.indexOf("<key>", k1)
                    val s0 = inner.indexOf("<string>", k1)
                    if (s0 < 0 || (kNext >= 0 && s0 > kNext)) break
                    val s1 = inner.indexOf("</string>", s0)
                    if (s1 < 0) break
                    val label = xmlUnescape(inner.substring(k0 + 5, k1))
                    val value = xmlUnescape(inner.substring(s0 + 8, s1))
                    out[label] = value
                    i = s1 + 9
                }
                return out
            }
            val bindings = mutableMapOf<String, String>()
            for ((label, key) in sectionMap("keyboard")) {
                if (REMAP_AVATAR_ACTIONS.none { it.label == label }) {
                    dropped.add("unknown label in keyboard section: $label")
                    continue
                }
                if (key == UNBOUND_SENTINEL) {
                    bindings[label] = UNBOUND_SENTINEL
                } else if (isValidVirtualKeyName(key)) {
                    bindings[label] = key
                } else {
                    dropped.add("unknown key name for $label: $key")
                }
            }
            val holdToggle = mutableMapOf<String, RemapHoldMode>()
            for ((label, mode) in sectionMap("hold_toggle")) {
                val action = REMAP_AVATAR_ACTIONS.firstOrNull { it.label == label }
                if (action == null) {
                    dropped.add("unknown label in hold_toggle section: $label")
                    continue
                }
                if (!action.toggleable) {
                    dropped.add("toggle choice for hold-only action $label ignored")
                    continue
                }
                holdToggle[label] = RemapHoldMode.fromKey(mode)
            }
            return KeyboardRemap(bindings, holdToggle) to dropped
        }

        /**
         * The index of the `</map>` matching the `<map>` at [mapStart]
         * (nesting-aware: `<map>` opens count, `</map>` closes count),
         * or null when the text is unbalanced.
         */
        private fun matchingMapEnd(text: String, mapStart: Int): Int? {
            var depth = 0
            var i = mapStart
            while (true) {
                val open = text.indexOf("<map>", i)
                val close = text.indexOf("</map>", i)
                if (close < 0) return null
                if (open >= 0 && open < close) {
                    depth++
                    i = open + 5
                } else {
                    depth--
                    if (depth == 0) return close
                    i = close + 6
                }
            }
        }

        /** Serialises the two sections as LLSD-XML (spec §4.5, diffs only). */
        fun serializeSections(remap: KeyboardRemap): String = buildString {
            appendLine("<key>keyboard</key>")
            appendLine("<map>")
            appendLine("  <key>AVATAR</key>")
            appendLine("  <map>")
            for ((label, key) in remap.bindings) {
                appendLine("    <key>${PcXmlSupport.escapeXml(label)}</key><string>${PcXmlSupport.escapeXml(key)}</string>")
            }
            appendLine("  </map>")
            appendLine("</map>")
            appendLine("<key>hold_toggle</key>")
            appendLine("<map>")
            appendLine("  <key>AVATAR</key>")
            appendLine("  <map>")
            for ((label, mode) in remap.holdToggle) {
                appendLine("    <key>${PcXmlSupport.escapeXml(label)}</key><string>${mode.key}</string>")
            }
            appendLine("  </map>")
            appendLine("</map>")
        }

        // Escaping is PcXmlSupport.escapeXml (mirror cycle 453,
        // Android PR #90); xmlUnescape stays local — PR #90 has no
        // unescape, and this hand-rolled section parser never
        // expands entities, so DOCTYPE/XXE cannot reach it.
        private fun xmlUnescape(s: String): String =
            s.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
    }
}

/** How a conflicted rebind is resolved (spec §4.4a). */
enum class RemapConflictResolution { SWAP, REPLACE, CANCEL }

/**
 * A VirtualKey name is valid when it matches the `KeyboardEvent.code`
 * convention the spec's examples use (`KeyW`, `Space`, `ShiftLeft`):
 * `Key<A-Z>`, `Digit<0-9>`, `Space`, `ShiftLeft`/`ShiftRight`,
 * `ControlLeft`/`ControlRight`, `AltLeft`/`AltRight`, `Arrow<Left|Right|Up|Down>`,
 * `PageUp`/`PageDown`/`Home`/`End`/`Insert`/`Delete`, `F<1-12>`,
 * `Numpad<0-9>`/`NumpadAdd`/`NumpadSubtract`/`NumpadMultiply`/`NumpadDivide`/
 * `NumpadDecimal`/`NumpadEnter`, or the punctuation codes below.
 */
fun isValidVirtualKeyName(name: String): Boolean {
    if (name.length == 4 && name.startsWith("Key") && name[3] in 'A'..'Z') return true
    if (name.length == 6 && name.startsWith("Digit") && name[5] in '0'..'9') return true
    if (name.length in 2..3 && name.startsWith("F")) {
        val n = name.substring(1).toIntOrNull()
        if (n != null && n in 1..12) return true
    }
    return name in setOf(
        "Space", "ShiftLeft", "ShiftRight", "Shift", "ControlLeft", "ControlRight", "Control",
        "AltLeft", "AltRight", "Alt", "ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown",
        "PageUp", "PageDown", "Home", "End", "Insert", "Delete", "Escape", "Tab", "CapsLock",
        "Backspace", "Enter", "Numpad0", "Numpad1", "Numpad2", "Numpad3", "Numpad4",
        "Numpad5", "Numpad6", "Numpad7", "Numpad8", "Numpad9", "NumpadAdd",
        "NumpadSubtract", "NumpadMultiply", "NumpadDivide", "NumpadDecimal", "NumpadEnter",
        "Comma", "Period", "Slash", "Semicolon", "Quote", "BracketLeft", "BracketRight",
        "Backslash", "Minus", "Equal", "Backquote",
    )
}

/**
 * Maps a Swing `KeyEvent` key code (+ location) to the VirtualKey name
 * the mappings file stores, or null when the key has no file name
 * (the capture ignores it — only named keys can be bound).
 */
fun keyEventToVirtualKeyName(keyCode: Int, keyLocation: Int): String? = when (keyCode) {
    KeyEvent.VK_A -> "KeyA"
    KeyEvent.VK_B -> "KeyB"
    KeyEvent.VK_C -> "KeyC"
    KeyEvent.VK_D -> "KeyD"
    KeyEvent.VK_E -> "KeyE"
    KeyEvent.VK_F -> "KeyF"
    KeyEvent.VK_G -> "KeyG"
    KeyEvent.VK_H -> "KeyH"
    KeyEvent.VK_I -> "KeyI"
    KeyEvent.VK_J -> "KeyJ"
    KeyEvent.VK_K -> "KeyK"
    KeyEvent.VK_L -> "KeyL"
    KeyEvent.VK_M -> "KeyM"
    KeyEvent.VK_N -> "KeyN"
    KeyEvent.VK_O -> "KeyO"
    KeyEvent.VK_P -> "KeyP"
    KeyEvent.VK_Q -> "KeyQ"
    KeyEvent.VK_R -> "KeyR"
    KeyEvent.VK_S -> "KeyS"
    KeyEvent.VK_T -> "KeyT"
    KeyEvent.VK_U -> "KeyU"
    KeyEvent.VK_V -> "KeyV"
    KeyEvent.VK_W -> "KeyW"
    KeyEvent.VK_X -> "KeyX"
    KeyEvent.VK_Y -> "KeyY"
    KeyEvent.VK_Z -> "KeyZ"
    KeyEvent.VK_0 -> "Digit0"
    KeyEvent.VK_1 -> "Digit1"
    KeyEvent.VK_2 -> "Digit2"
    KeyEvent.VK_3 -> "Digit3"
    KeyEvent.VK_4 -> "Digit4"
    KeyEvent.VK_5 -> "Digit5"
    KeyEvent.VK_6 -> "Digit6"
    KeyEvent.VK_7 -> "Digit7"
    KeyEvent.VK_8 -> "Digit8"
    KeyEvent.VK_9 -> "Digit9"
    KeyEvent.VK_SPACE -> "Space"
    KeyEvent.VK_SHIFT -> when (keyLocation) {
        KeyEvent.KEY_LOCATION_LEFT -> "ShiftLeft"
        KeyEvent.KEY_LOCATION_RIGHT -> "ShiftRight"
        else -> "Shift"
    }
    KeyEvent.VK_CONTROL -> when (keyLocation) {
        KeyEvent.KEY_LOCATION_LEFT -> "ControlLeft"
        KeyEvent.KEY_LOCATION_RIGHT -> "ControlRight"
        else -> "Control"
    }
    KeyEvent.VK_ALT -> when (keyLocation) {
        KeyEvent.KEY_LOCATION_LEFT -> "AltLeft"
        KeyEvent.KEY_LOCATION_RIGHT -> "AltRight"
        else -> "Alt"
    }
    KeyEvent.VK_LEFT -> "ArrowLeft"
    KeyEvent.VK_RIGHT -> "ArrowRight"
    KeyEvent.VK_UP -> "ArrowUp"
    KeyEvent.VK_DOWN -> "ArrowDown"
    KeyEvent.VK_PAGE_UP -> "PageUp"
    KeyEvent.VK_PAGE_DOWN -> "PageDown"
    KeyEvent.VK_HOME -> "Home"
    KeyEvent.VK_END -> "End"
    KeyEvent.VK_INSERT -> "Insert"
    KeyEvent.VK_DELETE -> "Delete"
    KeyEvent.VK_ESCAPE -> "Escape"
    KeyEvent.VK_TAB -> "Tab"
    KeyEvent.VK_CAPS_LOCK -> "CapsLock"
    KeyEvent.VK_BACK_SPACE -> "Backspace"
    KeyEvent.VK_ENTER -> "Enter"
    KeyEvent.VK_F1 -> "F1"
    KeyEvent.VK_F2 -> "F2"
    KeyEvent.VK_F3 -> "F3"
    KeyEvent.VK_F4 -> "F4"
    KeyEvent.VK_F5 -> "F5"
    KeyEvent.VK_F6 -> "F6"
    KeyEvent.VK_F7 -> "F7"
    KeyEvent.VK_F8 -> "F8"
    KeyEvent.VK_F9 -> "F9"
    KeyEvent.VK_F10 -> "F10"
    KeyEvent.VK_F11 -> "F11"
    KeyEvent.VK_F12 -> "F12"
    KeyEvent.VK_NUMPAD0 -> "Numpad0"
    KeyEvent.VK_NUMPAD1 -> "Numpad1"
    KeyEvent.VK_NUMPAD2 -> "Numpad2"
    KeyEvent.VK_NUMPAD3 -> "Numpad3"
    KeyEvent.VK_NUMPAD4 -> "Numpad4"
    KeyEvent.VK_NUMPAD5 -> "Numpad5"
    KeyEvent.VK_NUMPAD6 -> "Numpad6"
    KeyEvent.VK_NUMPAD7 -> "Numpad7"
    KeyEvent.VK_NUMPAD8 -> "Numpad8"
    KeyEvent.VK_NUMPAD9 -> "Numpad9"
    KeyEvent.VK_ADD -> "NumpadAdd"
    KeyEvent.VK_SUBTRACT -> "NumpadSubtract"
    KeyEvent.VK_MULTIPLY -> "NumpadMultiply"
    KeyEvent.VK_DIVIDE -> "NumpadDivide"
    KeyEvent.VK_DECIMAL -> "NumpadDecimal"
    KeyEvent.VK_COMMA -> "Comma"
    KeyEvent.VK_PERIOD -> "Period"
    KeyEvent.VK_SLASH -> "Slash"
    KeyEvent.VK_SEMICOLON -> "Semicolon"
    KeyEvent.VK_QUOTE -> "Quote"
    KeyEvent.VK_OPEN_BRACKET -> "BracketLeft"
    KeyEvent.VK_CLOSE_BRACKET -> "BracketRight"
    KeyEvent.VK_BACK_SLASH -> "Backslash"
    KeyEvent.VK_MINUS -> "Minus"
    KeyEvent.VK_EQUALS -> "Equal"
    KeyEvent.VK_BACK_QUOTE -> "Backquote"
    else -> null
}

/**
 * The shell-owned controller mappings file (game-controller spec §11).
 * The bridge's file holds ONLY the two U-74 sections until the
 * controller tables land (see the file KDoc — the writer then gains
 * merge-preserve). Fail-open parse (the §11 rule): a corrupt file is
 * renamed to `<name>.controller.corrupt-<timestamp>.xml` beside the
 * original and the defaults apply.
 */
object ControllerMappingsStore {
    const val FILE_PREFIX = "controller-"
    const val FILE_SUFFIX = ".xml"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun settingsFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, FILE_PREFIX + languagePreferenceSlug(gridKey, username) + FILE_SUFFIX)

    /** Missing or unreadable file → the defaults (WASD + QE, all HOLD). No file is created by a load. */
    fun loadRemap(gridKey: String, username: String, dir: File = appDir()): KeyboardRemap {
        val file = settingsFile(gridKey, username, dir)
        val text = runCatching { file.readText() }.getOrNull() ?: return KeyboardRemap.DEFAULT
        return runCatching {
            val (remap, dropped) = KeyboardRemap.parseSections(text)
            dropped.forEach { AppLog.info("U-74 remap: dropped $it") }
            remap
        }.getOrElse {
            // Corrupt file: rename it aside (the §11 rule) and run on the defaults.
            runCatching {
                file.renameTo(File(dir, "${file.nameWithoutExtension}.controller.corrupt-${System.currentTimeMillis()}.xml"))
            }
            AppLog.info("U-74 remap: corrupt mappings file renamed aside, defaults apply")
            KeyboardRemap.DEFAULT
        }
    }

    fun saveRemap(remap: KeyboardRemap, gridKey: String, username: String, dir: File = appDir()) {
        runCatching {
            AtomicFiles.writeText(settingsFile(gridKey, username, dir), KeyboardRemap.serializeSections(remap))
        }
    }
}
