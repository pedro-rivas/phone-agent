package com.phoneagent.service

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.phoneagent.agent.AgentLoop
import com.phoneagent.agent.AgentUi
import com.phoneagent.voice.Speaker
import com.phoneagent.data.RecentTasks
import com.phoneagent.data.RunEntry
import com.phoneagent.data.RunHistory
import com.phoneagent.data.RunStatus
import com.phoneagent.agent.AgentTools
import com.phoneagent.agent.ClaudeAgentModel
import com.phoneagent.agent.RunResult
import com.phoneagent.agent.SystemPrompt
import com.phoneagent.agent.THINKING
import com.phoneagent.data.RunLog
import com.phoneagent.data.Settings
import com.phoneagent.device.A11yDeviceController
import com.phoneagent.overlay.OverlayManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one long-lived component: the system keeps an enabled accessibility service alive,
 * so it owns the overlay and runs agent tasks in its own coroutine scope.
 */
class AgentAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var runJob: Job? = null
    @Volatile private var destroying = false

    /** Last time another app's UI changed; used to wait for the screen to settle. */
    @Volatile var lastEventAt: Long = 0L
        private set

    lateinit var controller: A11yDeviceController
        private set
    lateinit var overlay: OverlayManager
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        controller = A11yDeviceController(this)
        overlay = OverlayManager(this, onRun = ::startTask, onStop = ::stopTask, onTakeOver = { stopTask(takeOver = true) })
        overlay.setHostVisible(com.phoneagent.MainActivity.hostResumed)
        overlay.showBubble()
        instance = this
        _connected.value = true
        if (com.phoneagent.BuildConfig.DEBUG) registerDebugDump()
        RunLog.add("Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName?.toString() != packageName) lastEventAt = SystemClock.uptimeMillis()
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            checkSystemPrompt()
        }
    }

    /** Step the frame aside while an Android permission/installer prompt is on screen. */
    private fun checkSystemPrompt() {
        if (!::overlay.isInitialized) return
        val showing = runCatching {
            windows.any { com.phoneagent.device.SystemPrompts.isSystemPrompt(it.root?.packageName?.toString()) } ||
                (::controller.isInitialized && controller.protectedPromptTitle() != null)
        }.getOrDefault(false)
        overlay.setSystemPrompt(showing)
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        tearDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        tearDown()
        super.onDestroy()
    }

    /**
     * Runs on unbind and destroy. When the service is switched off and on quickly, the old
     * instance can be torn down after the new one connected, so only clear shared state
     * that still belongs to this instance.
     */
    private val speaker by lazy { Speaker(this) }
    private var debugDump: android.content.BroadcastReceiver? = null

    /**
     * Debug builds only: `adb shell am broadcast -a com.phoneagent.debug.DUMP` logs the screen as
     * the agent sees it, without bringing Phone Agent to the front (which would pause videos).
     * Requires the DUMP permission, which only the shell and system hold.
     */
    private fun registerDebugDump() {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                val pending = goAsync()
                scope.launch {
                    try {
                        val wins = windows.joinToString("\n") {
                            "  window type=${it.type} title=${it.title} active=${it.isActive} root=${it.root?.packageName}"
                        }
                        RunLog.add("Screen dump:\n" + controller.snapshot().render() + "\nWindows:\n" + wins)
                    } finally { pending.finish() }
                }
            }
        }
        registerReceiver(
            receiver,
            android.content.IntentFilter(DEBUG_DUMP_ACTION),
            android.Manifest.permission.DUMP,
            null,
            RECEIVER_EXPORTED,
        )
        debugDump = receiver
    }

    private fun tearDown() {
        if (destroying) return
        debugDump?.let { runCatching { unregisterReceiver(it) } }
        debugDump = null
        destroying = true
        scope.cancel()
        if (::overlay.isInitialized) overlay.removeAll()
        speaker.shutdown()
        if (instance === this) {
            instance = null
            _connected.value = false
            _running.value = false
        }
    }

    /**
     * Starts a task unless one is already running. [autoConfirm] (debug/eval only) answers
     * every confirm_action without showing the dialog: it returns true to approve, false to deny.
     */
    fun startTask(task: String, autoConfirm: ((String) -> Boolean)? = null): Boolean {
        if (runJob?.isActive == true) { RunLog.add("A task is already running"); return false }
        val settings = Settings(this)
        val key = settings.apiKey
        if (key.isBlank()) {
            RunLog.add("No API key set. Open Phone Agent and add your Anthropic API key.")
            overlay.showResult(RunResult(false, "No API key set. Open Phone Agent and add it.", 0))
            return false
        }
        RunLog.add("Task: $task (model ${settings.model}, effort ${settings.effort})")
        if (autoConfirm == null) RecentTasks.add(this, task) // eval runs (autoConfirm set) aren't suggestions
        RunHistory.init(this)
        val runId = RunHistory.start(task, settings.model, settings.effort)
        // Mirrors overlay updates into the run history shown in the app.
        val ui = object : AgentUi {
            override fun onStep(step: Int, description: String) {
                overlay.onStep(step, description)
                // Approvals and questions are recorded with their outcome below, not as "waiting".
                val transient = description == THINKING || description == "Waiting for your approval" ||
                    description == "Asking you a question" || description == "Finishing" ||
                    description.startsWith("Speaking:")
                RunHistory.step(runId, description, record = !transient)
            }
            override suspend fun confirm(description: String) = (autoConfirm?.invoke(description)?.also {
                RunLog.add("Eval auto-" + (if (it) "approved" else "denied") + ": $description")
            } ?: overlay.confirm(description)).also {
                RunHistory.add(runId, RunEntry.Kind.USER, (if (it) "You approved: " else "You denied: ") + description)
            }
            override suspend fun ask(question: String) = (if (autoConfirm != null) {
                RunLog.add("Eval: question left unanswered: $question"); null
            } else overlay.ask(question)).also {
                RunHistory.add(runId, RunEntry.Kind.USER, "Asked you: $question" +
                    (if (it.isNullOrBlank()) " (no answer)" else "\nYou answered: $it"))
            }
            override suspend fun speak(text: String, language: String?): String? {
                RunLog.add("Speaking (${language ?: "default"}): $text")
                RunHistory.add(runId, RunEntry.Kind.SAID, text)
                return speaker.speak(text, language)
            }
            override fun onUsage(usage: com.phoneagent.agent.Usage) = RunHistory.usage(runId, usage)
            override fun onNote(text: String) = RunHistory.add(runId, RunEntry.Kind.CLAUDE, text)
        }
        tookOver = false
        runJob = scope.launch {
            _running.value = true
            overlay.dismissCard()
            overlay.startRun(task)
            try {
                val ask = settings.askBeforeSocial
                val answer = settings.answerSystemPrompts
                overlay.agentAnswersPrompts = answer
                val tools = AgentTools(controller, ui, askBeforeSocial = ask, answerSystemPrompts = answer)
                val model = ClaudeAgentModel(key, settings.model, settings.effort, AgentTools.DEFINITIONS, SystemPrompt.text(ask, answer))
                val result = AgentLoop(model, tools, ui, log = RunLog::add, logObservations = autoConfirm != null).run(task, tools.initialScreen())
                RunLog.add((if (result.success) "Done" else "Failed") + " after ${result.steps} steps: ${result.summary}")
                RunHistory.finish(runId, if (result.success) RunStatus.DONE else RunStatus.FAILED, result.summary)
                overlay.showResult(result)
            } catch (e: CancellationException) {
                if (destroying) {
                    // The system unbound the service (turned off, or another tool took over accessibility).
                    RunLog.add("Stopped: the accessibility service was turned off")
                    RunHistory.finish(runId, RunStatus.STOPPED, "Stopped because the accessibility service was turned off.")
                } else {
                    val msg = if (tookOver) "You took over. The phone is yours." else "You stopped this task."
                    RunLog.add(if (tookOver) "User took over" else "Stopped by user")
                    RunHistory.finish(runId, RunStatus.STOPPED, msg)
                    withContext(NonCancellable) { overlay.showResult(RunResult(false, msg, 0)) }
                }
                throw e
            } catch (e: Exception) {
                RunLog.add("Error: ${e.javaClass.simpleName}: ${e.message}")
                val msg = friendlyError(e)
                RunHistory.finish(runId, RunStatus.FAILED, msg)
                overlay.showResult(RunResult(false, msg, 0))
            } finally {
                _running.value = false
            }
        }
        return true
    }

    private fun friendlyError(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            "401" in m || "authentication" in m.lowercase() -> "Your API key was rejected. Check it in Phone Agent settings."
            "429" in m || "rate" in m.lowercase() -> "Claude is rate-limiting requests. Try again in a minute."
            e is java.io.IOException || "Unable to resolve host" in m -> "No internet connection."
            else -> "Something went wrong: ${m.ifBlank { e.javaClass.simpleName }.take(160)}"
        }
    }

    @Volatile private var tookOver = false

    fun stopTask(takeOver: Boolean = false) {
        tookOver = takeOver
        runJob?.cancel()
    }

    companion object {
        const val DEBUG_DUMP_ACTION = "com.phoneagent.debug.DUMP"
        @Volatile var instance: AgentAccessibilityService? = null
            private set
        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected
        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running
    }
}
