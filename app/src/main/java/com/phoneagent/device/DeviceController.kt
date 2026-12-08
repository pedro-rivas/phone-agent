package com.phoneagent.device

/** Thrown by device actions with a message meant for the model. */
class ToolException(message: String) : Exception(message)

data class AppInfo(val label: String, val packageName: String)

data class Screenshot(
    val jpeg: ByteArray,
    val imageWidth: Int,
    val imageHeight: Int,
    val screenWidth: Int,
    val screenHeight: Int,
)

enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

enum class GlobalKey { BACK, HOME, RECENTS, NOTIFICATIONS, ENTER, PLAY_PAUSE }

/**
 * Everything the agent can do to the phone. Node ids always refer to the most recent
 * [snapshot]. Methods return a short human-readable confirmation or throw [ToolException].
 */
interface DeviceController {
    suspend fun snapshot(): ScreenSnapshot
    suspend fun waitForIdle()

    suspend fun tapNode(id: Int): String
    suspend fun longPressNode(id: Int): String
    /** [id] null types into the currently focused field. */
    suspend fun typeText(id: Int?, text: String, pressEnter: Boolean): String
    suspend fun scroll(id: Int?, direction: ScrollDirection): String
    /** Set a slider or seek bar to [value] in its own units. */
    suspend fun setValue(id: Int, value: Float): String
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): String
    suspend fun tapXY(x: Int, y: Int): String
    suspend fun pressKey(key: GlobalKey): String

    fun listApps(): List<AppInfo>
    suspend fun openApp(query: String): String

    /** Null when screenshots are unavailable (e.g. a secure window). */
    suspend fun screenshot(): Screenshot?
}

object AppMatcher {
    /** Best launcher match for a free-form app name or package. */
    fun find(query: String, apps: List<AppInfo>): AppInfo? {
        val q = normalize(query)
        if (q.isEmpty()) return null
        apps.firstOrNull { it.packageName.equals(query.trim(), ignoreCase = true) }?.let { return it }
        apps.firstOrNull { normalize(it.label) == q }?.let { return it }
        apps.filter { normalize(it.label).startsWith(q) }.minByOrNull { it.label.length }?.let { return it }
        apps.filter { normalize(it.label).contains(q) }.minByOrNull { it.label.length }?.let { return it }
        // "the clock app" -> "Clock": longest label contained in the query.
        apps.filter { normalize(it.label).length >= 3 && q.contains(normalize(it.label)) }
            .maxByOrNull { it.label.length }?.let { return it }
        // Apps whose label differs from their brand: "campfire" -> "CF Creators" (com.campfiremobile).
        val compact = q.replace(" ", "")
        if (compact.length >= 4) {
            apps.filter { it.packageName.lowercase().replace(".", "").contains(compact) }
                .minByOrNull { it.packageName.length }?.let { return it }
        }
        return null
    }

    private fun normalize(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), "").trim()
}

/**
 * Android's own prompts (runtime permissions, app installer). They ignore taps while another
 * app's window covers them (tap-jacking protection), and they're the user's decision by default.
 */
object SystemPrompts {
    val PACKAGES = setOf(
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
    )

    /** Package name the snapshot uses when Android hides a prompt's content from accessibility. */
    const val PROTECTED = "android.protected-prompt"

    fun isSystemPrompt(packageName: String?) =
        packageName != null && (packageName in PACKAGES || packageName == PROTECTED)

    const val NOTE_AGENT = "Note: an Android system prompt (a permission request or app installer) is on screen. " +
        "Its buttons are not in the element list, so call take_screenshot, read the buttons, and tap the " +
        "right one with tap_xy (screen pixels). For a permission the task needs, choose \"While using " +
        "the app\" (or \"Only this time\" if that's the only allow option); if the task doesn't need it, " +
        "choose \"Don't allow\". Only allow installing an app if the task asks for it. Then continue."

    const val NOTE = "Note: an Android system prompt (a permission request or app installer) is on screen. " +
        "Android hides it from you, and it is the user's decision. Call wait (e.g. 15000 ms) until it " +
        "disappears, then continue the task; the user has been asked to answer it. If it is still " +
        "there after about a minute, finish with done and say the prompt needs their answer."
}
