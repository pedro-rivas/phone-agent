package com.phoneagent.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotBuilderTest {

    private fun b(l: Int, t: Int, r: Int, bt: Int) = Bounds(l, t, r, bt)

    private val settingsScreen = RawNode(
        className = "android.widget.FrameLayout", bounds = b(0, 0, 1080, 2400),
        children = listOf(
            RawNode(className = "android.widget.TextView", text = "Settings", bounds = b(40, 100, 400, 180)),
            RawNode(
                className = "androidx.recyclerview.widget.RecyclerView", scrollable = true, bounds = b(0, 200, 1080, 2400),
                children = listOf(
                    // Clickable row without its own text: label comes from its children.
                    RawNode(
                        className = "android.widget.LinearLayout", clickable = true, bounds = b(0, 200, 1080, 360),
                        children = listOf(
                            RawNode(className = "android.widget.TextView", text = "Network & internet", bounds = b(120, 220, 800, 280)),
                            RawNode(className = "android.widget.TextView", text = "Wi-Fi, mobile", bounds = b(120, 290, 800, 340)),
                        ),
                    ),
                    RawNode(
                        className = "android.widget.Switch", checkable = true, checked = true, clickable = true,
                        text = "Dark theme", bounds = b(0, 360, 1080, 520),
                    ),
                    RawNode(className = "android.widget.TextView", text = "Hidden", visible = false, bounds = b(0, 520, 1080, 600)),
                    RawNode(className = "android.widget.TextView", text = "Off screen", bounds = b(0, 2500, 1080, 2600)),
                ),
            ),
            RawNode(className = "android.widget.EditText", editable = true, hint = "Search settings", bounds = b(40, 2200, 1040, 2300)),
            RawNode(className = "android.widget.EditText", editable = true, password = true, bounds = b(40, 2300, 1040, 2380)),
        ),
    )

    @Test
    fun `clickable row borrows child text and children are not repeated`() {
        val s = SnapshotBuilder.build(settingsScreen, "com.android.settings", 1080, 2400)
        val labels = s.elements.map { it.label }
        assertTrue(labels.contains("Network & internet · Wi-Fi, mobile"))
        assertFalse(labels.contains("Network & internet"))
        assertFalse(labels.contains("Wi-Fi, mobile"))
    }

    @Test
    fun `visible children of an invisible container are kept`() {
        val form = RawNode(
            bounds = b(0, 0, 1080, 2400),
            children = listOf(
                RawNode(
                    visible = false, bounds = b(0, 1000, 1080, 1500),
                    children = listOf(
                        RawNode(className = "android.widget.EditText", editable = true, hint = "First name", bounds = b(100, 1080, 980, 1230)),
                        RawNode(className = "android.widget.EditText", editable = true, visible = false, hint = "Hidden", bounds = b(100, 1260, 980, 1410)),
                    ),
                ),
            ),
        )
        val labels = SnapshotBuilder.build(form, "x", 1080, 2400).elements.map { it.label }
        assertEquals(listOf("hint: First name"), labels)
    }

    @Test
    fun `sliders show their value and seek bars their extent`() {
        val screen = RawNode(
            bounds = b(0, 0, 1080, 2400),
            children = listOf(
                RawNode(className = "android.widget.SeekBar", contentDescription = "Brightness",
                    range = Range(0f, 255f, 22f), settable = true, bounds = b(40, 500, 1040, 560)),
                RawNode(className = "android.widget.SeekBar", contentDescription = "0 minutes 10 seconds of 10 minutes 34 seconds",
                    clickable = true, bounds = b(0, 700, 1080, 750)),
            ),
        )
        val text = SnapshotBuilder.build(screen, "x", 1080, 2400).render()
        assertTrue(text, text.contains("SeekBar \"Brightness\" (540,530) value 22 of 0-255 settable"))
        assertTrue(text, text.contains("spans x 0-1080"))
    }

    @Test
    fun `plain text inside a scroll list is still listed`() {
        val list = RawNode(
            className = "android.widget.ScrollView", scrollable = true, bounds = b(0, 0, 1080, 2400),
            children = listOf(
                RawNode(className = "android.widget.TextView", text = "First message", bounds = b(0, 0, 1080, 100)),
                RawNode(className = "android.widget.TextView", text = "Second message", bounds = b(0, 100, 1080, 200)),
            ),
        )
        val s = SnapshotBuilder.build(list, "x", 1080, 2400)
        assertEquals(listOf("", "First message", "Second message"), s.elements.map { it.label })
    }

    @Test
    fun `invisible and off-screen nodes are skipped`() {
        val s = SnapshotBuilder.build(settingsScreen, "com.android.settings", 1080, 2400)
        val labels = s.elements.map { it.label }
        assertFalse(labels.contains("Hidden"))
        assertFalse(labels.contains("Off screen"))
    }

    @Test
    fun `ids are sequential and render shows roles and flags`() {
        val s = SnapshotBuilder.build(settingsScreen, "com.android.settings", 1080, 2400)
        assertEquals((1..s.elements.size).toList(), s.elements.map { it.id })
        val text = s.render()
        assertTrue(text, text.startsWith("App: com.android.settings | screen 1080x2400"))
        assertTrue(text, text.contains("Switch \"Dark theme\" (540,440) click on"))
        assertTrue(text, text.contains("Input \"hint: Search settings\""))
        assertTrue(text, text.contains("password"))
        assertTrue(text, text.contains("List (540,1300) scroll"))
    }

    @Test
    fun `elementAt picks the smallest element containing the point`() {
        val s = SnapshotBuilder.build(settingsScreen, "x", 1080, 2400)
        assertEquals("Dark theme", s.elementAt(500, 400)?.label)
        assertNull(s.elementAt(5000, 5000))
    }

    @Test
    fun `empty or text-poor screens are sparse`() {
        val empty = SnapshotBuilder.build(null, null, 1080, 2400)
        assertTrue(empty.isSparse)
        assertTrue(empty.render().contains("take_screenshot"))
        val game = RawNode(className = "android.view.SurfaceView", bounds = b(0, 0, 1080, 2400), clickable = true)
        assertTrue(SnapshotBuilder.build(game, "com.game", 1080, 2400).isSparse)
        assertFalse(SnapshotBuilder.build(settingsScreen, "x", 1080, 2400).isSparse)
    }

    @Test
    fun `element count is capped`() {
        val many = RawNode(
            bounds = b(0, 0, 1080, 2400),
            children = (0 until 400).map { RawNode(text = "Item $it", bounds = b(0, it * 5, 1080, it * 5 + 5)) },
        )
        val s = SnapshotBuilder.build(many, "x", 1080, 2400)
        assertEquals(SnapshotBuilder.MAX_ELEMENTS, s.elements.size)
        assertTrue(s.truncated)
    }
}
