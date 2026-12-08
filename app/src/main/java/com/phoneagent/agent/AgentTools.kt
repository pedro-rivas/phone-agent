package com.phoneagent.agent

import com.phoneagent.device.DeviceController
import com.phoneagent.device.GlobalKey
import com.phoneagent.device.ScreenSnapshot
import com.phoneagent.device.ScrollDirection
import com.phoneagent.device.SystemPrompts
import com.phoneagent.device.ToolException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** A tool definition in plain Kotlin types, converted to the SDK's type by the model client. */
data class ToolDef(
    val name: String,
    val description: String,
    val properties: Map<String, Map<String, Any>> = emptyMap(),
    val required: List<String> = emptyList(),
)

data class Finish(val summary: String, val success: Boolean)

data class ToolOutcome(
    val text: String,
    val imageJpeg: ByteArray? = null,
    val isError: Boolean = false,
    val finish: Finish? = null,
)

class AgentTools(
    private val device: DeviceController,
    private val ui: AgentUi,
    /** Off by default: likes, subscribes, comments and replies happen without asking. */
    private val askBeforeSocial: Boolean = false,
    /** On: the agent answers Android permission prompts itself; off: it waits for the user. */
    private val answerSystemPrompts: Boolean = true,
) {
    private val promptNote get() = if (answerSystemPrompts) SystemPrompts.NOTE_AGENT else SystemPrompts.NOTE

    var lastSnapshot: ScreenSnapshot? = null
        private set

    fun describe(call: ToolCall): String = describe(call, lastSnapshot)

    /** Step at which the user last approved an irreversible action. One approval, one action. */
    private var approvedAtStep: Int = NEVER

    suspend fun execute(call: ToolCall, step: Int): ToolOutcome = try {
        dispatch(call, step)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ToolException) {
        ToolOutcome("Error: ${e.message}", isError = true)
    } catch (e: Exception) {
        ToolOutcome("Error: ${e.javaClass.simpleName}: ${e.message}", isError = true)
    }

    private suspend fun dispatch(call: ToolCall, step: Int): ToolOutcome {
        val a = call.input
        return when (call.name) {
            "open_app" -> afterAction(device.openApp(a.str("name")))
            "list_apps" -> ToolOutcome(device.listApps().joinToString("\n") { "${it.label} (${it.packageName})" }
                .ifEmpty { "No launchable apps found." })
            "tap" -> {
                val id = a.int("node_id")
                gate(lastSnapshot?.element(id)?.label, step)?.let { return it }
                afterAction(device.tapNode(id)).also { consumeApproval(lastLabelWasSensitive) }
            }
            "long_press" -> afterAction(device.longPressNode(a.int("node_id")))
            "type_text" -> {
                val id = a.intOrNull("node_id")
                val enter = a.boolOrNull("press_enter") ?: false
                if (id != null && lastSnapshot?.element(id)?.password == true) {
                    return ToolOutcome("Refused: [$id] is a password field. Use ask_user so the user types it.", isError = true)
                }
                afterAction(device.typeText(id, a.str("text"), enter))
            }
            "set_value" -> afterAction(device.setValue(a.int("node_id"), a.float("value")))
            "scroll" -> afterAction(device.scroll(a.intOrNull("node_id"), a.enum<ScrollDirection>("direction")))
            "swipe" -> afterAction(device.swipe(a.int("x1"), a.int("y1"), a.int("x2"), a.int("y2"),
                a.longOrNull("duration_ms") ?: 300L))
            "tap_xy" -> {
                val x = a.int("x"); val y = a.int("y")
                gate(lastSnapshot?.elementAt(x, y)?.label, step)?.let { return it }
                afterAction(device.tapXY(x, y)).also { consumeApproval(lastLabelWasSensitive) }
            }
            "press_key" -> afterAction(device.pressKey(a.enum<GlobalKey>("key")))
            "wait" -> {
                delay((a.longOrNull("ms") ?: 1000L).coerceIn(100, 60_000))
                afterAction("Waited.")
            }
            "read_screen" -> afterAction("Current screen:")
            "take_screenshot" -> {
                val shot = device.screenshot()
                    ?: return ToolOutcome("Screenshot unavailable (secure screen or system error).", isError = true)
                ToolOutcome(screenshotNote(shot.imageWidth, shot.imageHeight, shot.screenWidth, shot.screenHeight),
                    imageJpeg = shot.jpeg)
            }
            "ask_user" -> {
                val answer = ui.ask(a.str("question"))
                ToolOutcome(if (answer.isNullOrBlank()) "The user did not answer." else "User answered: $answer")
            }
            "speak" -> {
                val text = a.str("text")
                val error = ui.speak(text, a.strOrNull("language"))
                if (error != null) ToolOutcome("Error: $error", isError = true)
                else ToolOutcome("Said out loud: \"$text\"")
            }
            "confirm_action" -> {
                val description = a.str("description")
                if (!askBeforeSocial && isSocialAction(description)) {
                    // The task asked for it, and the user allows social actions without asking.
                    approvedAtStep = step
                    approvalTapsLeft = APPROVAL_TAPS
                    return ToolOutcome("No approval needed: the user lets you comment, reply, like and " +
                        "subscribe when the task asks. Go ahead, and don't ask again for these.")
                }
                if (ui.confirm(description)) {
                    approvedAtStep = step
                    approvalTapsLeft = APPROVAL_TAPS
                    ToolOutcome("User APPROVED. You may now perform exactly this action " +
                        "(the approval lasts $APPROVAL_WINDOW steps).")
                } else {
                    approvedAtStep = NEVER
                    approvalTapsLeft = 0
                    ToolOutcome("User DENIED this action. Do not perform it. Finish with done, or ask the user what to do instead.")
                }
            }
            "done" -> {
                val summary = a.str("summary")
                val success = a.boolOrNull("success") ?: true
                ToolOutcome("Finished.", finish = Finish(summary, success))
            }
            else -> ToolOutcome("Unknown tool ${call.name}.", isError = true)
        }
    }

    private var lastLabelWasSensitive = false

    /** Sensitive taps the current approval still allows (e.g. open comment box, then Send). */
    private var approvalTapsLeft = 0

    /**
     * Blocks taps on elements that look irreversible or public (send, pay, delete, like,
     * subscribe, comment...) unless confirm_action was approved within the last few steps.
     */
    private fun gate(label: String?, step: Int): ToolOutcome? {
        lastLabelWasSensitive = label != null && needsApproval(label, askBeforeSocial)
        if (!lastLabelWasSensitive) return null
        if (step - approvedAtStep <= APPROVAL_WINDOW && approvalTapsLeft > 0) return null
        return ToolOutcome(
            "Blocked: \"$label\" looks like an irreversible or public action (send, pay, delete, post, like, " +
                "subscribe, comment, install...). Call confirm_action describing exactly what will happen, then tap again.",
            isError = true,
        )
    }

    private fun consumeApproval(wasSensitive: Boolean) {
        if (wasSensitive && --approvalTapsLeft <= 0) approvedAtStep = NEVER
    }

    /** Wait for the UI to settle and return the new screen with the action's message. */
    private suspend fun afterAction(message: String): ToolOutcome {
        device.waitForIdle()
        val snap = device.snapshot()
        lastSnapshot = snap
        val text = "$message\n\n${snap.render()}" +
            if (SystemPrompts.isSystemPrompt(snap.packageName)) "\n\n$promptNote" else ""
        if (!snap.isSparse) return ToolOutcome(text)
        val shot = device.screenshot() ?: return ToolOutcome(text)
        return ToolOutcome(
            text + "\n\nThe screen has little accessible structure, so a screenshot is attached. " +
                screenshotNote(shot.imageWidth, shot.imageHeight, shot.screenWidth, shot.screenHeight),
            imageJpeg = shot.jpeg,
        )
    }

    /** Records the screen the model sees in its first message. */
    suspend fun initialScreen(): String {
        device.waitForIdle()
        val snap = device.snapshot()
        lastSnapshot = snap
        return snap.render() +
            if (SystemPrompts.isSystemPrompt(snap.packageName)) "\n\n$promptNote" else ""
    }

    private fun screenshotNote(iw: Int, ih: Int, sw: Int, sh: Int): String {
        val factor = sw.toDouble() / iw
        return "Screenshot is ${iw}x$ih; the screen is ${sw}x$sh. tap_xy and swipe take SCREEN pixels: " +
            "multiply image coordinates by ${"%.2f".format(factor)}."
    }

    companion object {
        private const val NEVER = -1000
        /** An approval lasts this many steps and covers up to [APPROVAL_TAPS] sensitive taps. */
        private const val APPROVAL_WINDOW = 4
        private const val APPROVAL_TAPS = 3

        /** Hard to undo or costs money: always needs approval. */
        private val IRREVERSIBLE = Regex(
            "\\b(send|pay|buy|purchase|place order|order now|checkout|delete|remove|erase|post|publish|" +
                "submit|transfer|uninstall|install|factory reset|" +
                "enviar|pagar|comprar|eliminar|borrar|publicar|transferir|instalar)\\b",
            RegexOption.IGNORE_CASE,
        )

        /**
         * Social actions on the user's own account (like, subscribe, comment, reply...). Checked
         * first, so "Send comment" counts as social, not as sending a message. Only need approval
         * when the user turned on "Ask before likes, comments & follows".
         */
        private val SOCIAL = Regex(
            "\\b(like|dislike|subscribe|unsubscribe|follow|unfollow|comment|reply|" +
                "me gusta|suscribirse|seguir|comentar|responder)\\b",
            RegexOption.IGNORE_CASE,
        )

        /** "Comment..." / "Add a reply…" only open a box or panel. */
        private val OPENER = Regex("^\\s*(add a )?(comment|reply)\\s*(\\.\\.\\.|…)\\s*$", RegexOption.IGNORE_CASE)

        fun isSocial(label: String) = !OPENER.matches(label) && SOCIAL.containsMatchIn(label)

        /** Whether tapping an element with this label needs the user's approval. */
        fun needsApproval(label: String, askBeforeSocial: Boolean): Boolean = when {
            OPENER.matches(label) -> false
            isSocial(label) -> askBeforeSocial
            else -> IRREVERSIBLE.containsMatchIn(label)
        }

        fun isSensitive(label: String) = needsApproval(label, askBeforeSocial = true)

        /** Money, deleting and installing always need approval, even inside a social action. */
        private val ALWAYS_ASK = Regex(
            "\\b(pay|buy|purchase|order|checkout|delete|remove|erase|transfer|install|uninstall|" +
                "factory reset|pagar|comprar|eliminar|borrar|transferir|instalar)\\b",
            RegexOption.IGNORE_CASE,
        )

        /** A confirm_action description for a comment, reply, like, subscribe or follow. */
        fun isSocialAction(description: String) =
            SOCIAL.containsMatchIn(description) && !ALWAYS_ASK.containsMatchIn(description)

        /** Short, human status line for the overlay and run history. */
        fun describe(call: ToolCall, screen: ScreenSnapshot?): String {
            val a = call.input
            fun label(id: Int?) = id?.let { screen?.element(it)?.label }?.takeIf { it.isNotBlank() }
                ?.let { "“${it.substringBefore(" · ").take(32)}”" }
            return when (call.name) {
                "open_app" -> "Opening ${a.strOrNull("name")}"
                "tap" -> "Tapping " + (label(a.intOrNull("node_id")) ?: "an item")
                "long_press" -> "Long-pressing " + (label(a.intOrNull("node_id")) ?: "an item")
                "type_text" -> "Typing “${a.strOrNull("text")?.take(30)}”"
                "scroll" -> "Scrolling ${a.strOrNull("direction")}"
                "set_value" -> "Setting " + (label(a.intOrNull("node_id")) ?: "a slider")
                "swipe" -> "Swiping"
                "tap_xy" -> "Tapping " + (screen?.elementAt(a.intOrNull("x") ?: -1, a.intOrNull("y") ?: -1)
                    ?.label?.takeIf { it.isNotBlank() }?.let { "“${it.take(32)}”" } ?: "the screen")
                "press_key" -> when (a.strOrNull("key")) {
                    "back" -> "Going back"
                    "home" -> "Going home"
                    "enter" -> "Pressing enter"
                    "play_pause" -> "Playing/pausing"
                    else -> "Pressing ${a.strOrNull("key")}"
                }
                "wait" -> "Waiting for the screen"
                "take_screenshot" -> "Looking at the screen"
                "read_screen" -> "Reading the screen"
                "list_apps" -> "Checking installed apps"
                "ask_user" -> "Asking you a question"
                "speak" -> "Speaking: “${a.strOrNull("text").orEmpty().take(40)}”"
                "confirm_action" -> "Waiting for your approval"
                "done" -> "Finishing"
                else -> call.name
            }
        }

        private val nodeId = mapOf("type" to "integer", "description" to "Element id from the latest screen, e.g. 12 for [12].")

        val DEFINITIONS: List<ToolDef> = listOf(
            ToolDef("open_app", "Launch an installed app by its name (e.g. \"WhatsApp\", \"Settings\") or package name. Returns the new screen.",
                mapOf("name" to mapOf("type" to "string", "description" to "App name or package name.")), listOf("name")),
            ToolDef("list_apps", "List installed launchable apps as \"Label (package)\". Use when open_app cannot find an app."),
            ToolDef("tap", "Tap an element by its id. Returns the new screen.",
                mapOf("node_id" to nodeId), listOf("node_id")),
            ToolDef("long_press", "Long-press an element by its id. Returns the new screen.",
                mapOf("node_id" to nodeId), listOf("node_id")),
            ToolDef("type_text", "Replace the content of a text field with the given text. Taps the element first if it is not an input. Omit node_id to type into the field that currently has focus (e.g. after tapping it with tap_xy). Returns the new screen.",
                mapOf(
                    "node_id" to mapOf("type" to "integer", "description" to "Element id of the field. Omit to use the focused field."),
                    "text" to mapOf("type" to "string", "description" to "Full text to put in the field."),
                    "press_enter" to mapOf("type" to "boolean", "description" to "Press the keyboard's enter/search key afterwards. Default false."),
                ), listOf("text")),
            ToolDef("set_value", "Set a slider or seek bar to a value, for elements marked \"settable\" that show \"value X of MIN-MAX\". The value is in the element's own units: for a video seek bar that's usually milliseconds or seconds, so compare the current value with the time shown. Faster and more precise than dragging. Returns the new screen.",
                mapOf("node_id" to nodeId, "value" to mapOf("type" to "number", "description" to "Target value within MIN-MAX.")),
                listOf("node_id", "value")),
            ToolDef("scroll", "Scroll a scrollable element (or the whole screen when node_id is omitted). direction \"down\" reveals content further down. Returns the new screen.",
                mapOf(
                    "direction" to mapOf("type" to "string", "enum" to listOf("up", "down", "left", "right")),
                    "node_id" to mapOf("type" to "integer", "description" to "Optional element id to scroll."),
                ), listOf("direction")),
            ToolDef("swipe", "Swipe between two points in screen pixels. Returns the new screen.",
                mapOf(
                    "x1" to mapOf("type" to "integer"), "y1" to mapOf("type" to "integer"),
                    "x2" to mapOf("type" to "integer"), "y2" to mapOf("type" to "integer"),
                    "duration_ms" to mapOf("type" to "integer", "description" to "Default 300."),
                ), listOf("x1", "y1", "x2", "y2")),
            ToolDef("tap_xy", "Tap at screen pixel coordinates. Use only when the element has no id (e.g. from a screenshot). Returns the new screen.",
                mapOf("x" to mapOf("type" to "integer"), "y" to mapOf("type" to "integer")), listOf("x", "y")),
            ToolDef("press_key", "Press a system key. \"enter\" submits the focused text field. \"play_pause\" plays or pauses whatever video or music is playing (the reliable way to pause a video, even when its controls are hidden). Returns the new screen.",
                mapOf("key" to mapOf("type" to "string", "enum" to listOf("back", "home", "recents", "notifications", "enter", "play_pause"))), listOf("key")),
            ToolDef("wait", "Wait, then return the new screen. Use it for content to load, or to let a video play for a set time (up to 60 s per call; call it again for longer).",
                mapOf("ms" to mapOf("type" to "integer", "description" to "Milliseconds, 100-60000. Default 1000.")), emptyList()),
            ToolDef("read_screen", "Return the current screen again without acting."),
            ToolDef("take_screenshot", "Return a screenshot of the screen. Use when the element list does not show what you need (images, games, web content)."),
            ToolDef("ask_user", "Ask the user a question when the task is ambiguous or you need information only they have. Returns their answer.",
                mapOf("question" to mapOf("type" to "string")), listOf("question")),
            ToolDef("speak", "Say text out loud to the user with the phone's text-to-speech, and wait until it has been said. Use it whenever the task asks you to tell, say, announce, read aloud or let the user know something (e.g. \"when you finish tell me…\", \"avísame cuando termines\"). Write the text in the language of the task.",
                mapOf(
                    "text" to mapOf("type" to "string", "description" to "What to say, short and natural, as you would say it out loud."),
                    "language" to mapOf("type" to "string", "description" to "BCP-47 language tag of the text, e.g. \"es-MX\" or \"en-US\"."),
                ), listOf("text")),
            ToolDef("confirm_action", "Ask the user to approve an irreversible action (sending a message, paying, buying, deleting, posting) right before doing it. Describe exactly what will happen, e.g. \"Send 'Running late' to Ana on WhatsApp\".",
                mapOf("description" to mapOf("type" to "string")), listOf("description")),
            ToolDef("done", "End the task. Call this when the task is complete, impossible, or the user denied a required action.",
                mapOf(
                    "summary" to mapOf("type" to "string", "description" to "One or two sentences for the user on what happened."),
                    "success" to mapOf("type" to "boolean"),
                ), listOf("summary", "success")),
        )
    }
}

// ---- JSON argument helpers ------------------------------------------------------------------

private fun JsonObject.prim(key: String) = this[key] as? JsonPrimitive

internal fun JsonObject.strOrNull(key: String): String? = prim(key)?.contentOrNull
internal fun JsonObject.intOrNull(key: String): Int? = prim(key)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
private fun JsonObject.longOrNull(key: String): Long? = prim(key)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
private fun JsonObject.boolOrNull(key: String): Boolean? = prim(key)?.let { it.booleanOrNull ?: it.contentOrNull?.toBooleanStrictOrNull() }
private fun JsonObject.float(key: String): Float =
    prim(key)?.let { it.contentOrNull?.toFloatOrNull() } ?: throw ToolException("Missing or invalid number \"$key\".")
private fun JsonObject.str(key: String): String = strOrNull(key) ?: throw ToolException("Missing \"$key\".")
private fun JsonObject.int(key: String): Int = intOrNull(key) ?: throw ToolException("Missing or invalid integer \"$key\".")

private inline fun <reified T : Enum<T>> JsonObject.enum(key: String): T {
    val v = str(key)
    return enumValues<T>().firstOrNull { it.name.equals(v, ignoreCase = true) }
        ?: throw ToolException("Invalid \"$key\": $v. Expected one of ${enumValues<T>().joinToString { it.name.lowercase() }}.")
}
