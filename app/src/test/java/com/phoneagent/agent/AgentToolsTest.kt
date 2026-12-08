package com.phoneagent.agent

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentToolsTest {

    // chatScreen ids: [1] Ana, [2] See you soon, [3] Message input, [4] Send, [5] password input
    private val sendId = 4

    @Test
    fun `action results include the new screen`() = runTest {
        val tools = AgentTools(FakeDevice(), FakeUi())
        val out = tools.execute(call("open_app", "name" to "Messages"), 1)
        assertFalse(out.isError)
        assertTrue(out.text, out.text.startsWith("Opened Messages."))
        assertTrue(out.text, out.text.contains("[4] Button \"Send\""))
    }

    @Test
    fun `device errors come back as tool errors`() = runTest {
        val out = AgentTools(FakeDevice(), FakeUi()).execute(call("open_app", "name" to "Nope"), 1)
        assertTrue(out.isError)
        assertTrue(out.text.contains("No installed app"))
    }

    @Test
    fun `missing arguments are tool errors`() = runTest {
        val out = AgentTools(FakeDevice(), FakeUi()).execute(call("tap"), 1)
        assertTrue(out.isError)
        assertTrue(out.text.contains("node_id"))
    }

    @Test
    fun `tapping Send without approval is blocked`() = runTest {
        val device = FakeDevice()
        val tools = AgentTools(device, FakeUi())
        tools.initialScreen()
        val out = tools.execute(call("tap", "node_id" to sendId), 2)
        assertTrue(out.isError)
        assertTrue(out.text.contains("confirm_action"))
        assertTrue(device.actions.isEmpty())
    }

    @Test
    fun `one approval covers at most three sensitive taps`() = runTest {
        val device = FakeDevice()
        val ui = FakeUi(approve = true)
        val tools = AgentTools(device, ui)
        tools.initialScreen()
        val c = tools.execute(call("confirm_action", "description" to "Send 'hi' to Ana"), 2)
        assertTrue(c.text.contains("APPROVED"))
        // e.g. open the comment box, then Send: both covered by one approval.
        assertFalse(tools.execute(call("tap", "node_id" to sendId), 3).isError)
        assertFalse(tools.execute(call("tap", "node_id" to sendId), 4).isError)
        assertFalse(tools.execute(call("tap", "node_id" to sendId), 5).isError)
        // A fourth sensitive tap needs a new approval.
        assertTrue(tools.execute(call("tap", "node_id" to sendId), 6).isError)
        assertEquals(listOf("tap 4", "tap 4", "tap 4"), device.actions)
        assertEquals(listOf("Send 'hi' to Ana"), ui.confirmations)
    }

    @Test
    fun `by default likes, subscribes and comments happen without asking`() = runTest {
        val device = FakeDevice(youtubeScreen)
        val ui = FakeUi()
        val tools = AgentTools(device, ui) // default: askBeforeSocial = false
        tools.initialScreen()
        assertFalse(tools.execute(call("tap", "node_id" to 1), 2).isError) // like
        assertFalse(tools.execute(call("tap", "node_id" to 2), 3).isError) // subscribe
        assertFalse(tools.execute(call("tap", "node_id" to 4), 4).isError) // Send comment
        assertEquals(listOf("tap 1", "tap 2", "tap 4"), device.actions)
        assertTrue(ui.confirmations.isEmpty())
    }

    @Test
    fun `installing and sending messages still need approval by default`() = runTest {
        val device = FakeDevice(youtubeScreen)
        val tools = AgentTools(device, FakeUi())
        tools.initialScreen()
        assertTrue(tools.execute(call("tap", "node_id" to 5), 2).isError) // Install
        val chat = AgentTools(FakeDevice(), FakeUi())
        chat.initialScreen()
        assertTrue(chat.execute(call("tap", "node_id" to sendId), 2).isError) // plain "Send"
    }

    @Test
    fun `with the setting on, social actions need approval`() = runTest {
        val device = FakeDevice(youtubeScreen)
        val tools = AgentTools(device, FakeUi(), askBeforeSocial = true)
        tools.initialScreen()
        assertTrue(tools.execute(call("tap", "node_id" to 1), 2).isError)
        assertTrue(tools.execute(call("tap", "node_id" to 2), 3).isError)
        assertTrue(tools.execute(call("tap", "node_id" to 4), 4).isError)
        assertTrue(device.actions.isEmpty())
    }

    @Test
    fun `asking to post a comment is approved without showing a dialog`() = runTest {
        val device = FakeDevice(youtubeScreen)
        val ui = FakeUi(approve = false) // would deny if it were asked
        val tools = AgentTools(device, ui)
        tools.initialScreen()
        val out = tools.execute(call("confirm_action", "description" to
            "Post the comment \"¡Qué hermoso video!\" on the latest Mi Querido Zacatecas video on YouTube"), 2)
        assertTrue(out.text, out.text.startsWith("No approval needed"))
        assertTrue(ui.confirmations.isEmpty())
        assertFalse(tools.execute(call("tap", "node_id" to 4), 3).isError) // Send comment
    }

    @Test
    fun `money, deleting and installing still show the dialog`() = runTest {
        val ui = FakeUi(approve = true)
        val tools = AgentTools(FakeDevice(), ui)
        tools.initialScreen()
        tools.execute(call("confirm_action", "description" to "Delete the comment on the video"), 2)
        tools.execute(call("confirm_action", "description" to "Pay $5 to join the channel"), 3)
        tools.execute(call("confirm_action", "description" to "Send 'hi' to Ana on WhatsApp"), 4)
        assertEquals(3, ui.confirmations.size)
    }

    @Test
    fun `with the social setting on, comments ask again`() = runTest {
        val ui = FakeUi(approve = true)
        val tools = AgentTools(FakeDevice(), ui, askBeforeSocial = true)
        tools.initialScreen()
        tools.execute(call("confirm_action", "description" to "Post the comment 'Nice' on the video"), 2)
        assertEquals(1, ui.confirmations.size)
    }

    @Test
    fun `approval rules by label`() {
        assertFalse(AgentTools.needsApproval("Send comment", askBeforeSocial = false))
        assertTrue(AgentTools.needsApproval("Send comment", askBeforeSocial = true))
        assertTrue(AgentTools.needsApproval("Send", askBeforeSocial = false))
        assertTrue(AgentTools.needsApproval("Pay now", askBeforeSocial = false))
        assertTrue(AgentTools.needsApproval("Install", askBeforeSocial = false))
        assertFalse(AgentTools.needsApproval("Subscribe to Kurzgesagt", askBeforeSocial = false))
        assertFalse(AgentTools.needsApproval("Comment...", askBeforeSocial = true))
    }

    @Test
    fun `denial keeps the action blocked`() = runTest {
        val device = FakeDevice()
        val tools = AgentTools(device, FakeUi(approve = false))
        tools.initialScreen()
        val c = tools.execute(call("confirm_action", "description" to "Send"), 2)
        assertTrue(c.text.contains("DENIED"))
        assertTrue(tools.execute(call("tap", "node_id" to sendId), 3).isError)
        assertTrue(device.actions.isEmpty())
    }

    @Test
    fun `approval expires after a few steps`() = runTest {
        val tools = AgentTools(FakeDevice(), FakeUi())
        tools.initialScreen()
        tools.execute(call("confirm_action", "description" to "Send"), 2)
        assertTrue(tools.execute(call("tap", "node_id" to sendId), 10).isError)
    }

    @Test
    fun `tap_xy on a Send button is gated too`() = runTest {
        val tools = AgentTools(FakeDevice(), FakeUi())
        tools.initialScreen()
        assertTrue(tools.execute(call("tap_xy", "x" to 990, "y" to 2250), 2).isError)
        assertFalse(tools.execute(call("tap_xy", "x" to 400, "y" to 2250), 2).isError)
    }

    @Test
    fun `ordinary taps and typing are not gated`() = runTest {
        val device = FakeDevice()
        val tools = AgentTools(device, FakeUi())
        tools.initialScreen()
        assertFalse(tools.execute(call("tap", "node_id" to 3), 2).isError)
        assertFalse(tools.execute(call("type_text", "node_id" to 3, "text" to "Running late"), 3).isError)
        assertEquals(listOf("tap 3", "type 3 Running late"), device.actions)
    }

    @Test
    fun `type_text without node_id types into the focused field`() = runTest {
        val device = FakeDevice()
        val tools = AgentTools(device, FakeUi())
        tools.initialScreen()
        assertFalse(tools.execute(call("type_text", "text" to "Eval"), 2).isError)
        assertEquals(listOf("type focused Eval"), device.actions)
    }

    @Test
    fun `typing into a password field is refused`() = runTest {
        val device = FakeDevice()
        val tools = AgentTools(device, FakeUi())
        tools.initialScreen()
        val out = tools.execute(call("type_text", "node_id" to 5, "text" to "hunter2"), 2)
        assertTrue(out.isError)
        assertTrue(device.actions.isEmpty())
    }

    @Test
    fun `sparse screens attach a screenshot`() = runTest {
        val device = FakeDevice(root = null)
        val out = AgentTools(device, FakeUi()).execute(call("press_key", "key" to "back"), 1)
        assertNotNull(out.imageJpeg)
        assertTrue(out.text.contains("multiply image coordinates by 2.00"))
    }

    @Test
    fun `invalid enum values are explained`() = runTest {
        val out = AgentTools(FakeDevice(), FakeUi()).execute(call("scroll", "direction" to "sideways"), 1)
        assertTrue(out.isError)
        assertTrue(out.text, out.text.contains("up, down, left, right"))
    }

    @Test
    fun `speak says the text out loud without asking`() = runTest {
        val ui = FakeUi(approve = false)
        val tools = AgentTools(FakeDevice(), ui)
        val out = tools.execute(call("speak", "text" to "Listo, ya terminé", "language" to "es-MX"), 1)
        assertFalse(out.isError)
        assertTrue(out.text, out.text.contains("Listo, ya terminé"))
        assertEquals(listOf("es-MX|Listo, ya terminé"), ui.spoken)
        assertTrue(ui.confirmations.isEmpty())
        assertEquals("Speaking: “Done”", tools.describe(call("speak", "text" to "Done")))
    }

    @Test
    fun `done finishes with the summary`() = runTest {
        val out = AgentTools(FakeDevice(), FakeUi()).execute(call("done", "summary" to "Dark mode on", "success" to true), 3)
        assertEquals(Finish("Dark mode on", true), out.finish)
    }

    @Test
    fun `ask_user returns the answer`() = runTest {
        val out = AgentTools(FakeDevice(), FakeUi(answer = null)).execute(call("ask_user", "question" to "Who?"), 1)
        assertEquals("The user did not answer.", out.text)
        assertNull(out.finish)
    }

    @Test
    fun `step descriptions use element labels`() = runTest {
        val tools = AgentTools(FakeDevice(), FakeUi())
        tools.initialScreen()
        assertEquals("Tapping “Send”", tools.describe(call("tap", "node_id" to sendId)))
        assertEquals("Tapping an item", tools.describe(call("tap", "node_id" to 99)))
        assertEquals("Going back", tools.describe(call("press_key", "key" to "back")))
    }

    @Test
    fun `sensitive label detection`() {
        assertTrue(AgentTools.isSensitive("Send"))
        assertTrue(AgentTools.isSensitive("Place order"))
        assertTrue(AgentTools.isSensitive("Enviar mensaje"))
        assertFalse(AgentTools.isSensitive("Sender name"))
        assertFalse(AgentTools.isSensitive("Settings"))
        // YouTube and other public actions.
        assertTrue(AgentTools.isSensitive("like this video along with 9,617 other people"))
        assertTrue(AgentTools.isSensitive("Dislike this video"))
        assertTrue(AgentTools.isSensitive("Subscribe to TUDN México."))
        assertTrue(AgentTools.isSensitive("Comment"))
        assertTrue(AgentTools.isSensitive("Reply"))
        assertTrue(AgentTools.isSensitive("Send comment"))
        // Openers that only show a box or panel don't need approval.
        assertFalse(AgentTools.isSensitive("Comment..."))
        assertFalse(AgentTools.isSensitive("Add a reply…"))
        assertTrue(AgentTools.isSensitive("Install"))
        assertFalse(AgentTools.isSensitive("Comments · 1.2K"))
        assertFalse(AgentTools.isSensitive("Likes"))
        assertFalse(AgentTools.isSensitive("Subscriptions"))
    }

    @Test
    fun `every tool definition has a unique name and declared required fields`() {
        val names = AgentTools.DEFINITIONS.map { it.name }
        assertEquals(names.size, names.toSet().size)
        AgentTools.DEFINITIONS.forEach { d -> d.required.forEach { assertTrue("${d.name}.$it", it in d.properties) } }
    }
}
