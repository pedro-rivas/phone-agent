package com.phoneagent.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import com.phoneagent.service.AgentAccessibilityService
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

class A11yDeviceController(private val service: AgentAccessibilityService) : DeviceController {

    private var last: ScreenSnapshot? = null

    // ---- observing -------------------------------------------------------------------------

    /** Never act on Phone Agent's own screen: if the user opened it mid-task, send it back. */
    private suspend fun ensureTargetInFront() {
        if (com.phoneagent.MainActivity.stepAside()) delay(500)
    }

    override suspend fun snapshot(): ScreenSnapshot {
        ensureTargetInFront()
        val (w, h) = screenSize()
        protectedPromptTitle()?.let { title ->
            // Android hides permission/installer prompts' content from accessibility services.
            val snap = ScreenSnapshot(SystemPrompts.PROTECTED, w, h, emptyList(),
                notice = "a protected Android prompt is on screen: \"$title\". Its buttons are hidden from you.")
            last = snap
            return snap
        }
        val root = targetRoot()
        val raw = root?.let { toRaw(it, 0) }
        val snap = SnapshotBuilder.build(raw, root?.packageName?.toString(), w, h)
        last = snap
        return snap
    }

    override suspend fun waitForIdle() {
        delay(250)
        val start = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - start < SETTLE_CAP_MS) {
            if (SystemClock.uptimeMillis() - service.lastEventAt >= QUIET_MS) return
            delay(100)
        }
    }

    /** Title of the active app window if Android hides its content from us (a protected prompt). */
    fun protectedPromptTitle(): String? = runCatching {
        service.windows.firstOrNull {
            it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root == null
        }?.let { it.title?.toString() ?: "" }
    }.getOrNull()

    /** The window the agent should act on: the active app window, never our own UI. */
    private fun targetRoot(): AccessibilityNodeInfo? {
        val ours = service.packageName
        val active = service.rootInActiveWindow
        if (active != null && active.packageName?.toString() != ours) return active
        return service.windows
            .filter {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                    it.type == AccessibilityWindowInfo.TYPE_SYSTEM
            }
            .mapNotNull { it.root }
            .firstOrNull { it.packageName?.toString() != ours }
    }

    private fun toRaw(n: AccessibilityNodeInfo, depth: Int): RawNode {
        val r = Rect().also { n.getBoundsInScreen(it) }
        val children = if (depth >= MAX_DEPTH) emptyList() else
            (0 until n.childCount).mapNotNull { i -> n.getChild(i)?.let { toRaw(it, depth + 1) } }
        @Suppress("DEPRECATION")
        return RawNode(
            className = n.className?.toString(),
            text = n.text?.toString(),
            contentDescription = n.contentDescription?.toString(),
            hint = n.hintText?.toString(),
            viewId = n.viewIdResourceName,
            bounds = Bounds(r.left, r.top, r.right, r.bottom),
            visible = n.isVisibleToUser,
            clickable = n.isClickable,
            longClickable = n.isLongClickable,
            editable = n.isEditable,
            scrollable = n.isScrollable,
            checkable = n.isCheckable,
            checked = n.isChecked,
            selected = n.isSelected,
            focused = n.isFocused,
            enabled = n.isEnabled,
            password = n.isPassword,
            range = n.rangeInfo?.let { Range(it.min, it.max, it.current) },
            settable = n.actionList.any { it.id == AccessibilityAction.ACTION_SET_PROGRESS.id },
            children = children,
            handle = n,
        )
    }

    private fun screenSize(): Pair<Int, Int> {
        val b = service.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        return b.width() to b.height()
    }

    private fun element(id: Int): UiElement {
        val snap = last ?: throw ToolException("No screen has been read yet.")
        return snap.element(id)
            ?: throw ToolException("Unknown node_id $id. Use an id from the latest screen.")
    }

    private fun nodeOf(e: UiElement): AccessibilityNodeInfo? =
        (e.handle as? AccessibilityNodeInfo)?.takeIf { it.refresh() }

    // ---- acting ----------------------------------------------------------------------------

    override suspend fun tapNode(id: Int): String {
        ensureTargetInFront()
        val e = element(id)
        val node = nodeOf(e)
        // Some controls (e.g. a video player's Pause) accept a click without being marked clickable,
        // and work even while hidden; a screen tap there would only toggle the controls.
        if (node != null && !node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return "Tapped [$id] ${describe(e)}."
        }
        var target = node
        while (target != null && !target.isClickable) target = target.parent
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
            return "Tapped [$id] ${describe(e)}."
        }
        gestureTap(e.bounds.centerX, e.bounds.centerY, TAP_MS)
        return "Tapped [$id] ${describe(e)} at its center."
    }

    override suspend fun longPressNode(id: Int): String {
        ensureTargetInFront()
        val e = element(id)
        var target = nodeOf(e)
        while (target != null && !target.isLongClickable) target = target.parent
        if (target?.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) == true) {
            return "Long-pressed [$id] ${describe(e)}."
        }
        gestureTap(e.bounds.centerX, e.bounds.centerY, LONG_PRESS_MS)
        return "Long-pressed [$id] ${describe(e)} at its center."
    }

    override suspend fun typeText(id: Int?, text: String, pressEnter: Boolean): String {
        ensureTargetInFront()
        if (id == null) {
            // Type into whatever field has focus (e.g. one tapped with tap_xy).
            val focused = service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: throw ToolException("No text field has focus. Tap a field first, or pass node_id.")
            if (focused.isPassword) throw ToolException("Refused: the focused field is a password field.")
            return setText(focused, text, pressEnter, "the focused field")
        }
        val e = element(id)
        if (e.password) throw ToolException("Refused: [$id] is a password field. Ask the user to type it.")
        var node = nodeOf(e)
        if (node == null || !node.isEditable) {
            // Tap the element and use whatever input it focuses.
            tapNode(id)
            delay(400)
            node = service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: throw ToolException("[$id] is not a text field and tapping it did not focus one.")
            if (node.isPassword) throw ToolException("Refused: the focused field is a password field.")
        }
        return setText(node, text, pressEnter, "[$id]")
    }

    private suspend fun setText(node: AccessibilityNodeInfo, text: String, pressEnter: Boolean, name: String): String {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            throw ToolException("Could not set text in $name.")
        }
        if (pressEnter) {
            delay(150)
            node.refresh()
            node.performAction(AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return "Typed \"${text.take(60)}\" into $name" + if (pressEnter) " and pressed enter." else "."
    }

    override suspend fun scroll(id: Int?, direction: ScrollDirection): String {
        ensureTargetInFront()
        if (id != null) {
            val e = element(id)
            var target = nodeOf(e)
            while (target != null && !target.isScrollable) target = target.parent
            if (target != null) {
                val directional = when (direction) {
                    ScrollDirection.UP -> AccessibilityAction.ACTION_SCROLL_UP
                    ScrollDirection.DOWN -> AccessibilityAction.ACTION_SCROLL_DOWN
                    ScrollDirection.LEFT -> AccessibilityAction.ACTION_SCROLL_LEFT
                    ScrollDirection.RIGHT -> AccessibilityAction.ACTION_SCROLL_RIGHT
                }
                val fallback = when (direction) {
                    ScrollDirection.DOWN, ScrollDirection.RIGHT -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                }
                if (target.performAction(directional.id) || target.performAction(fallback)) {
                    return "Scrolled [$id] ${direction.name.lowercase()}."
                }
            }
        }
        // No scrollable node: swipe across the middle of the screen.
        val (w, h) = screenSize()
        val (x1, y1, x2, y2) = when (direction) {
            ScrollDirection.DOWN -> listOf(w / 2, h * 7 / 10, w / 2, h * 3 / 10)
            ScrollDirection.UP -> listOf(w / 2, h * 3 / 10, w / 2, h * 7 / 10)
            ScrollDirection.RIGHT -> listOf(w * 8 / 10, h / 2, w * 2 / 10, h / 2)
            ScrollDirection.LEFT -> listOf(w * 2 / 10, h / 2, w * 8 / 10, h / 2)
        }
        gesture(x1, y1, x2, y2, 350)
        return "Swiped to scroll ${direction.name.lowercase()}."
    }

    override suspend fun setValue(id: Int, value: Float): String {
        ensureTargetInFront()
        val e = element(id)
        val node = nodeOf(e) ?: throw ToolException("[$id] is no longer on screen.")
        val range = node.rangeInfo ?: throw ToolException("[$id] is not a slider.")
        val v = value.coerceIn(range.min, range.max)
        val args = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, v) }
        if (!node.performAction(AccessibilityAction.ACTION_SET_PROGRESS.id, args)) {
            throw ToolException("[$id] doesn't accept a value. Drag it with swipe instead.")
        }
        return "Set [$id] to $v (range ${range.min}-${range.max})."
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): String {
        ensureTargetInFront()
        gesture(x1, y1, x2, y2, durationMs.coerceIn(50, 3000))
        return "Swiped from ($x1,$y1) to ($x2,$y2)."
    }

    override suspend fun tapXY(x: Int, y: Int): String {
        ensureTargetInFront()
        gestureTap(x, y, TAP_MS)
        return "Tapped at ($x,$y)."
    }

    override suspend fun pressKey(key: GlobalKey): String {
        ensureTargetInFront()
        val ok = when (key) {
            GlobalKey.BACK -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            GlobalKey.HOME -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            GlobalKey.RECENTS -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            GlobalKey.NOTIFICATIONS -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            // The headset button: plays/pauses whatever media is playing, controls visible or not.
            GlobalKey.PLAY_PAUSE -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_KEYCODE_HEADSETHOOK)
            GlobalKey.ENTER -> service.rootInActiveWindow
                ?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.performAction(AccessibilityAction.ACTION_IME_ENTER.id) == true
        }
        if (!ok) throw ToolException("Pressing ${key.name.lowercase()} had no effect" +
            if (key == GlobalKey.ENTER) " (no focused text field)." else ".")
        return "Pressed ${key.name.lowercase()}."
    }

    override fun listApps(): List<AppInfo> {
        val pm = service.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { AppInfo(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .filter { it.packageName != service.packageName }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    override suspend fun openApp(query: String): String {
        val apps = listApps()
        val app = AppMatcher.find(query, apps)
            ?: throw ToolException("No installed app matches \"$query\". Installed apps: " +
                apps.joinToString(", ") { it.label })
        val launch = service.packageManager.getLaunchIntentForPackage(app.packageName)
            ?: throw ToolException("${app.label} cannot be launched.")
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        service.startActivity(launch)
        return "Opened ${app.label} (${app.packageName})."
    }

    override suspend fun screenshot(): Screenshot? {
        // Hide the working frame for a moment so the screenshot shows only the app.
        service.overlay.setHiddenForCapture(true)
        try {
            delay(120)
            return capture()
        } finally {
            service.overlay.setHiddenForCapture(false)
        }
    }

    private suspend fun capture(): Screenshot? = suspendCancellableCoroutine { cont ->
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            service.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val shot = runCatching {
                        val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                            ?: return@runCatching null
                        val bmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                        result.hardwareBuffer.close()
                        val scale = minOf(1f, MAX_SHOT_SIDE.toFloat() / max(bmp.width, bmp.height))
                        val w = (bmp.width * scale).roundToInt()
                        val h = (bmp.height * scale).roundToInt()
                        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, w, h, true) else bmp
                        val out = ByteArrayOutputStream()
                        scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
                        Screenshot(out.toByteArray(), w, h, bmp.width, bmp.height)
                    }.getOrNull()
                    if (cont.isActive) cont.resume(shot)
                }

                override fun onFailure(errorCode: Int) {
                    if (cont.isActive) cont.resume(null)
                }
            },
        )
    }

    // ---- gestures --------------------------------------------------------------------------

    private suspend fun gestureTap(x: Int, y: Int, durationMs: Long) = gesture(x, y, x, y, durationMs)

    private suspend fun gesture(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) {
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            if (x1 != x2 || y1 != y2) lineTo(x2.toFloat(), y2.toFloat())
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        // Our overlay windows would swallow the touch; let it pass through while dispatching.
        service.overlay.setTouchable(false)
        try {
            val done = suspendCancellableCoroutine { cont ->
                val dispatched = service.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(d: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                    override fun onCancelled(d: GestureDescription?) { if (cont.isActive) cont.resume(false) }
                }, null)
                if (!dispatched && cont.isActive) cont.resume(false)
            }
            if (!done) throw ToolException("The gesture was cancelled by the system.")
        } finally {
            service.overlay.setTouchable(true)
        }
    }

    private fun describe(e: UiElement) = if (e.label.isNotBlank()) "${e.role} \"${e.label}\"" else e.role

    companion object {
        private const val MAX_DEPTH = 60
        private const val QUIET_MS = 500L
        private const val SETTLE_CAP_MS = 3000L
        private const val TAP_MS = 60L
        private const val LONG_PRESS_MS = 800L
        private const val MAX_SHOT_SIDE = 1200
    }
}
