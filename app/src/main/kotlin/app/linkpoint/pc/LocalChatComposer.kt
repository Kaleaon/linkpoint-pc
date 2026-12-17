package app.linkpoint.pc

/**
 * Local chat range matching Second Life's `ChatFromViewer` `Type` byte:
 * 0 = Whisper (10 m), 1 = Normal / Say (20 m), 2 = Shout (100 m).
 */
enum class LocalChatRange(val label: String, val chatType: Int) {
    WHISPER("Whisper", 0),
    SAY("Say", 1),
    SHOUT("Shout", 2),
}

/**
 * Result of parsing a single line submitted from the local chat composer.
 *
 * Precedence:
 * 1. Blank lines -> [Ignore]
 * 2. Macro prefix (default `/lua`) -> [Macro] (highest priority, before channel or CmdLine)
 * 3. Explicit `/N <message>` integer channel (positive, zero, or negative) -> [DirectChat]
 *    (a bare `/N` with no body returns [Ignore] so it is never echoed on channel 0)
 * 4. Plain channel-0 Say -> [PlainSay] (routed through `ViewerSession.sendChatLine` so U-65 CmdLine works unchanged)
 * 5. Plain channel-0 Whisper or Shout -> [DirectChat] (routed through `ViewerSession.sendChat(text, chatType, 0)`)
 */
sealed interface LocalChatDispatch {
    data object Ignore : LocalChatDispatch
    data class Macro(val rawText: String) : LocalChatDispatch
    data class PlainSay(val text: String) : LocalChatDispatch
    data class DirectChat(val channel: Int, val text: String, val range: LocalChatRange) : LocalChatDispatch
}

/**
 * Pure parser and dispatch selector for the local chat composer.
 *
 * No UI, session, or network dependencies — exercised directly by `--selftest`.
 */
object LocalChatComposer {
    private val CHANNEL_PREFIX_REGEX = Regex("""^/(-?\d+)(?:\s+(.*))?$""", RegexOption.DOT_MATCHES_ALL)

    fun parse(
        rawText: String,
        range: LocalChatRange = LocalChatRange.SAY,
        macroPrefix: String = "/lua",
    ): LocalChatDispatch {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return LocalChatDispatch.Ignore

        // Highest priority: macro interception (U-59, default /lua) always runs
        // before channel prefix or CmdLine parsing.
        if (isMacroChatLine(rawText, macroPrefix)) {
            return LocalChatDispatch.Macro(rawText)
        }

        val channelMatch = CHANNEL_PREFIX_REGEX.matchEntire(trimmed)
        if (channelMatch != null) {
            val channel = channelMatch.groupValues[1].toIntOrNull()
            if (channel != null) {
                val body = channelMatch.groupValues[2].trim()
                if (body.isEmpty()) return LocalChatDispatch.Ignore
                return LocalChatDispatch.DirectChat(
                    channel = channel,
                    text = body,
                    range = range,
                )
            }
        }

        // Plain channel-0 Say routes through ViewerSession.sendChatLine so U-65
        // CmdLine commands continue working unchanged. Whisper and Shout route
        // directly through the channel-and-range ViewerSession.sendChat verb.
        return if (range == LocalChatRange.SAY) {
            LocalChatDispatch.PlainSay(trimmed)
        } else {
            LocalChatDispatch.DirectChat(
                channel = 0,
                text = trimmed,
                range = range,
            )
        }
    }
}
