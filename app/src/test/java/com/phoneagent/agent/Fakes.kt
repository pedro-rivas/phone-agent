package com.phoneagent.agent

import com.phoneagent.device.AppInfo
import com.phoneagent.device.Bounds
import com.phoneagent.device.DeviceController
import com.phoneagent.device.GlobalKey
import com.phoneagent.device.RawNode
import com.phoneagent.device.ScreenSnapshot
import com.phoneagent.device.Screenshot
import com.phoneagent.device.ScrollDirection
import com.phoneagent.device.SnapshotBuilder
import com.phoneagent.device.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A chat screen with a text field and a Send button. */
val chatScreen = RawNode(
    bounds = Bounds(0, 0, 1080, 2400),
    children = listOf(
        RawNode(className = "android.widget.TextView", text = "Ana", bounds = Bounds(0, 100, 1080, 200)),
        RawNode(className = "android.widget.TextView", text = "See you soon", bounds = Bounds(0, 300, 1080, 400)),
        RawNode(className = "android.widget.EditText", editable = true, hint = "Message", bounds = Bounds(0, 2200, 900, 2300)),
        RawNode(className = "android.widget.ImageButton", contentDescription = "Send", clickable = true, bounds = Bounds(900, 2200, 1080, 2300)),
        RawNode(className = "android.widget.EditText", editable = true, password = true, bounds = Bounds(0, 2300, 900, 2390)),
    ),
)

/** A YouTube watch page: [1] like, [2] subscribe, [3] comment input, [4] Send comment, [5] Install ad. */
val youtubeScreen = RawNode(
    bounds = Bounds(0, 0, 1080, 2400),
    children = listOf(
        RawNode(className = "android.widget.Button", contentDescription = "like this video along with 9,617 other people",
            clickable = true, checkable = true, bounds = Bounds(400, 950, 480, 1000)),
        RawNode(className = "android.widget.Button", contentDescription = "Subscribe to TUDN México.",
            clickable = true, bounds = Bounds(200, 950, 300, 1000)),
        RawNode(className = "android.widget.EditText", editable = true, text = "Great video!", bounds = Bounds(0, 1960, 900, 2010)),
        RawNode(className = "android.widget.Button", contentDescription = "Send comment", clickable = true, bounds = Bounds(960, 1960, 1040, 2010)),
        RawNode(className = "android.widget.Button", text = "Install", clickable = true, bounds = Bounds(700, 2230, 900, 2290)),
    ),
)

class FakeDevice(private var root: RawNode? = chatScreen) : DeviceController {
    val actions = mutableListOf<String>()
    var screenshotsTaken = 0

    override suspend fun snapshot(): ScreenSnapshot = SnapshotBuilder.build(root, "com.chat", 1080, 2400)
    override suspend fun waitForIdle() {}
    override suspend fun tapNode(id: Int): String { actions += "tap $id"; return "Tapped [$id]." }
    override suspend fun longPressNode(id: Int): String { actions += "long $id"; return "Long-pressed [$id]." }
    override suspend fun typeText(id: Int?, text: String, pressEnter: Boolean): String {
        actions += "type ${id ?: "focused"} $text"; return "Typed."
    }
    override suspend fun scroll(id: Int?, direction: ScrollDirection): String { actions += "scroll $direction"; return "Scrolled." }
    override suspend fun setValue(id: Int, value: Float): String { actions += "set $id $value"; return "Set." }
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): String { actions += "swipe"; return "Swiped." }
    override suspend fun tapXY(x: Int, y: Int): String { actions += "tapxy $x $y"; return "Tapped." }
    override suspend fun pressKey(key: GlobalKey): String { actions += "key $key"; return "Pressed." }
    override fun listApps() = listOf(AppInfo("Messages", "com.chat"))
    override suspend fun openApp(query: String): String {
        if (query == "Nope") throw ToolException("No installed app matches \"Nope\".")
        actions += "open $query"; return "Opened $query."
    }
    override suspend fun screenshot(): Screenshot {
        screenshotsTaken++
        return Screenshot(byteArrayOf(1, 2, 3), 540, 1200, 1080, 2400)
    }
}

class FakeUi(var approve: Boolean = true, var answer: String? = "Ana") : AgentUi {
    val steps = mutableListOf<String>()
    val confirmations = mutableListOf<String>()
    override fun onStep(step: Int, description: String) { steps += "$step $description" }
    override suspend fun confirm(description: String): Boolean { confirmations += description; return approve }
    override suspend fun ask(question: String): String? = answer
    val spoken = mutableListOf<String>()
    override suspend fun speak(text: String, language: String?): String? { spoken += "$language|$text"; return null }
}

fun call(name: String, vararg args: Pair<String, Any>, id: String = "t_$name") = ToolCall(
    id, name,
    JsonObject(args.associate { (k, v) ->
        k to when (v) {
            is Int -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            else -> JsonPrimitive(v.toString())
        }
    }),
)

/** Plays back a fixed list of turns and records what it was sent. */
class ScriptedModel(private val turns: List<ModelTurn>) : AgentModel {
    val inputs = mutableListOf<ModelInput>()
    override suspend fun next(input: ModelInput): ModelTurn {
        inputs += input
        return turns.getOrElse(inputs.size - 1) { ModelTurn("", listOf(call("wait")), StopKind.TOOL_USE) }
    }
}

fun toolTurn(c: ToolCall, text: String = "") = ModelTurn(text, listOf(c), StopKind.TOOL_USE)
