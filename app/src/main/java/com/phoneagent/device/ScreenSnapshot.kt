package com.phoneagent.device

data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val area: Long get() = width.toLong() * height.toLong()
    fun isEmpty(): Boolean = width <= 0 || height <= 0
    fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom
}

private fun num(f: Float): String =
    if (f == f.toLong().toFloat()) f.toLong().toString() else "%.1f".format(f)

/** A slider or seek bar's position, in the control's own units (e.g. seconds for a video). */
data class Range(val min: Float, val max: Float, val current: Float)

/**
 * Platform-independent copy of an accessibility node. The Android layer converts
 * AccessibilityNodeInfo trees into this so the serializer can be unit-tested on the JVM.
 */
data class RawNode(
    val className: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val hint: String? = null,
    val viewId: String? = null,
    val bounds: Bounds = Bounds(0, 0, 0, 0),
    val visible: Boolean = true,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val selected: Boolean = false,
    val focused: Boolean = false,
    val enabled: Boolean = true,
    val password: Boolean = false,
    val range: Range? = null,
    /** The node supports setting its value directly (accessibility SET_PROGRESS). */
    val settable: Boolean = false,
    val children: List<RawNode> = emptyList(),
    /** Opaque platform handle (an AccessibilityNodeInfo on device). */
    val handle: Any? = null,
)

data class UiElement(
    val id: Int,
    val role: String,
    val label: String,
    val bounds: Bounds,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val selected: Boolean,
    val focused: Boolean,
    val enabled: Boolean,
    val password: Boolean,
    val handle: Any?,
    val range: Range? = null,
    val settable: Boolean = false,
)

data class ScreenSnapshot(
    val packageName: String?,
    val screenWidth: Int,
    val screenHeight: Int,
    val elements: List<UiElement>,
    val truncated: Boolean = false,
    /** Something the agent must know that isn't in the element list (e.g. a protected prompt). */
    val notice: String? = null,
) {
    fun element(id: Int): UiElement? = elements.firstOrNull { it.id == id }

    /** Too little structure for the text view to be useful: attach a screenshot. */
    val isSparse: Boolean get() = elements.count { it.label.isNotBlank() } < 3

    /** Smallest element containing the point, used to label coordinate taps. */
    fun elementAt(x: Int, y: Int): UiElement? =
        elements.filter { it.bounds.contains(x, y) }.minByOrNull { it.bounds.area }

    fun render(): String = buildString {
        append("App: ").append(packageName ?: "unknown")
        append(" | screen ").append(screenWidth).append('x').append(screenHeight)
        append(" | ").append(elements.size).append(" elements")
        if (truncated) append(" (truncated)")
        append('\n')
        notice?.let { append("NOTICE: ").append(it).append('\n') }
        if (elements.isEmpty()) {
            append("(no accessible elements on screen; use take_screenshot and tap_xy)")
            return@buildString
        }
        for (e in elements) {
            append('[').append(e.id).append("] ").append(e.role)
            if (e.label.isNotBlank()) append(" \"").append(e.label).append('"')
            append(" (").append(e.bounds.centerX).append(',').append(e.bounds.centerY).append(')')
            val flags = buildList {
                if (e.clickable) add("click")
                if (e.longClickable) add("long")
                if (e.editable) add("input")
                if (e.scrollable) add("scroll")
                if (e.checkable) add(if (e.checked) "on" else "off")
                if (e.selected) add("selected")
                if (e.focused) add("focused")
                if (!e.enabled) add("disabled")
                if (e.password) add("password")
                e.range?.let { add("value ${num(it.current)} of ${num(it.min)}-${num(it.max)}") }
                // Seek bars without a settable value: show their extent so a drag can be aimed.
                if (e.role == "SeekBar" && !e.settable) add("spans x ${e.bounds.left}-${e.bounds.right}")
                if (e.settable) add("settable")
            }
            if (flags.isNotEmpty()) append(' ').append(flags.joinToString(" "))
            append('\n')
        }
    }.trimEnd()
}

object SnapshotBuilder {
    const val MAX_ELEMENTS = 150
    private const val MAX_LABEL = 100

    fun build(root: RawNode?, packageName: String?, screenWidth: Int, screenHeight: Int): ScreenSnapshot {
        val out = ArrayList<UiElement>()
        var truncated = false
        val screen = Bounds(0, 0, screenWidth, screenHeight)

        fun onScreen(b: Bounds): Boolean =
            !b.isEmpty() && b.right > screen.left && b.left < screen.right &&
                b.bottom > screen.top && b.top < screen.bottom

        fun visit(node: RawNode, ancestorLabel: String?) {
            if (out.size >= MAX_ELEMENTS) { truncated = true; return }
            // Some apps (e.g. Contacts) mark a container "not visible to user" while its children
            // are on screen. Skip the node itself, but still judge each child on its own.
            if (!node.visible) {
                for (child in node.children) visit(child, ancestorLabel)
                return
            }

            val interactive = node.clickable || node.longClickable || node.editable ||
                node.scrollable || node.checkable || node.range != null
            val own = clean(node.text) ?: clean(node.contentDescription)
            var labelForChildren = ancestorLabel

            if (onScreen(node.bounds)) {
                if (interactive) {
                    // A pure scroll container is labelled only by itself: borrowing its children's
                    // text would duplicate the whole list and hide the items below.
                    val containerOnly = node.scrollable && !node.clickable && !node.longClickable &&
                        !node.editable && !node.checkable
                    val label = when {
                        own != null -> own
                        node.editable -> clean(node.hint)?.let { "hint: $it" } ?: ""
                        containerOnly -> ""
                        else -> descendantText(node) ?: clean(node.hint) ?: ""
                    }
                    out += element(out.size + 1, node, label)
                    if (label.isNotEmpty()) labelForChildren = label
                } else if (own != null && (ancestorLabel == null || !ancestorLabel.contains(own))) {
                    out += element(out.size + 1, node, own)
                }
            }
            for (child in node.children) visit(child, labelForChildren)
        }

        if (root != null) visit(root, null)
        return ScreenSnapshot(packageName, screenWidth, screenHeight, out, truncated)
    }

    private fun element(id: Int, n: RawNode, label: String) = UiElement(
        id = id,
        role = shortRole(n),
        label = label.take(MAX_LABEL),
        bounds = n.bounds,
        clickable = n.clickable,
        longClickable = n.longClickable,
        editable = n.editable,
        scrollable = n.scrollable,
        checkable = n.checkable,
        checked = n.checked,
        selected = n.selected,
        focused = n.focused,
        enabled = n.enabled,
        password = n.password,
        range = n.range,
        settable = n.settable,
        handle = n.handle,
    )

    /** Text of non-interactive descendants, used to label rows/buttons that have none. */
    private fun descendantText(node: RawNode): String? {
        val parts = ArrayList<String>()
        fun walk(n: RawNode) {
            if (parts.sumOf { it.length } > MAX_LABEL) return
            for (c in n.children) {
                if (!c.visible) continue
                val t = clean(c.text) ?: clean(c.contentDescription)
                if (t != null && t !in parts) parts += t
                walk(c)
            }
        }
        walk(node)
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private fun shortRole(n: RawNode): String {
        val simple = n.className?.substringAfterLast('.')?.takeIf { it.isNotBlank() } ?: "View"
        return when {
            n.editable -> "Input"
            n.checkable && simple.contains("Switch") -> "Switch"
            n.checkable && simple.contains("CheckBox") -> "CheckBox"
            simple.contains("Button") -> "Button"
            simple.contains("Image") -> "Image"
            simple.contains("RecyclerView") || simple.contains("ListView") -> "List"
            simple.contains("ScrollView") -> "Scroll"
            simple == "TextView" || simple == "Text" -> "Text"
            else -> simple
        }
    }

    private fun clean(s: CharSequence?): String? =
        s?.toString()?.replace(Regex("\\s+"), " ")?.trim()?.replace("\"", "'")?.takeIf { it.isNotEmpty() }
}
