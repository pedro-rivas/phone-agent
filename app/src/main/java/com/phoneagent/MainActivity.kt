package com.phoneagent

import android.Manifest
import android.content.Intent
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.phoneagent.voice.VoiceInput
import android.os.Bundle
import android.provider.Settings as SystemSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.lifecycleScope
import com.phoneagent.agent.AgentTools
import com.phoneagent.agent.ClaudeAgentModel
import com.phoneagent.agent.ToolCall
import com.phoneagent.data.RecentTasks
import com.phoneagent.data.RunHistory
import com.phoneagent.data.RunLog
import com.phoneagent.data.Settings
import com.phoneagent.service.AgentAccessibilityService
import com.phoneagent.ui.HomeActions
import com.phoneagent.ui.HomeScreen
import com.phoneagent.ui.HomeState
import com.phoneagent.ui.PhoneAgentTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class MainActivity : ComponentActivity() {

    private lateinit var settings: Settings
    /** Bumped after saving settings so the screen re-reads them. */
    private val settingsVersion = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        if (BuildConfig.DEBUG && settings.apiKey.isBlank() && BuildConfig.DEBUG_API_KEY.isNotBlank()) {
            settings.apiKey = BuildConfig.DEBUG_API_KEY
            RunLog.add("Debug build: API key loaded from local.properties")
        }
        val actions = HomeActions(
            openAccessibility = ::openAccessibilityPage,
            openAppInfo = {
                startActivity(Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", packageName, null)))
            },
            run = ::runTask,
            stop = { AgentAccessibilityService.instance?.stopTask() },
            save = { key, model, effort ->
                settings.apiKey = key; settings.model = model; settings.effort = effort
                settingsVersion.intValue++
                RunLog.add("Settings saved")
            },
            setAskBeforeSocial = { on ->
                settings.askBeforeSocial = on
                settingsVersion.intValue++
                RunLog.add("Ask before social actions: $on")
            },
            setAnswerSystemPrompts = { on ->
                settings.answerSystemPrompts = on
                settingsVersion.intValue++
                RunLog.add("Answer permission prompts: $on")
            },
            test = { key, model ->
                runCatching { ClaudeAgentModel.ping(key, model) }
                    .getOrElse { "Failed: ${it.message ?: it.javaClass.simpleName}" }
                    .also { RunLog.add("Test API: $it") }
            },
            dumpScreen = ::dumpScreen,
            clearLog = RunLog::clear,
        )
        RunHistory.init(this)
        setContent {
            val connected by AgentAccessibilityService.connected.collectAsState()
            val running by AgentAccessibilityService.running.collectAsState()
            val runs by RunHistory.runs.collectAsState()
            val log by RunLog.lines.collectAsState()
            val version = settingsVersion.intValue
            val stored = remember(version) { Triple(settings.apiKey, settings.model, settings.effort) }
            val suggestions = remember(runs.size) {
                (RecentTasks.get(this) + RecentTasks.EXAMPLES).distinctBy { it.lowercase() }.take(6)
            }
            PhoneAgentTheme {
                HomeScreen(
                    HomeState(
                        serviceOn = connected, running = running,
                        savedKey = stored.first, model = stored.second, effort = stored.third,
                        askBeforeSocial = remember(version) { settings.askBeforeSocial },
                        answerSystemPrompts = remember(version) { settings.answerSystemPrompts },
                        suggestions = suggestions, runs = runs, log = log, debug = BuildConfig.DEBUG,
                    ),
                    actions,
                )
            }
        }
        if (savedInstanceState == null) handleMicRequest(intent)
        handleDebugIntent(intent, restored = savedInstanceState != null)
    }

    /**
     * Opens Phone Agent's own page in Accessibility settings, where the switch is. Falls back to
     * the Accessibility list with Phone Agent highlighted, then to the plain list.
     */
    private fun openAccessibilityPage() {
        val component = android.content.ComponentName(this, AgentAccessibilityService::class.java).flattenToString()
        val direct = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
            .putExtra(Intent.EXTRA_COMPONENT_NAME, component)
        val highlighted = Intent(SystemSettings.ACTION_ACCESSIBILITY_SETTINGS)
            .putExtra(":settings:fragment_args_key", component)
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", component) })
        for (intent in listOf(direct, highlighted, Intent(SystemSettings.ACTION_ACCESSIBILITY_SETTINGS))) {
            if (runCatching { startActivity(intent) }.isSuccess) return
        }
    }

    override fun onResume() {
        super.onResume()
        hostResumed = true
        current = java.lang.ref.WeakReference(this)
        AgentAccessibilityService.instance?.overlay?.setHostVisible(true)
    }

    override fun onPause() {
        hostResumed = false
        AgentAccessibilityService.instance?.overlay?.setHostVisible(false)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleMicRequest(intent)
        handleDebugIntent(intent)
    }

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        Toast.makeText(
            this,
            if (granted) "Microphone allowed. Tap the mic, or long-press the ✦ bubble, to speak a task."
            else "Without microphone access you can still type tasks.",
            Toast.LENGTH_LONG,
        ).show()
    }

    /** The overlay can't ask for permissions, so it opens the app with this extra. */
    private fun handleMicRequest(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_REQUEST_MIC, false) != true) return
        intent.removeExtra(EXTRA_REQUEST_MIC)
        if (!VoiceInput.hasPermission(this)) micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    /**
     * Debug-only hooks for testing over adb:
     *   adb shell am start -n com.phoneagent/.MainActivity --es task "open the Clock app"
     *   adb shell am start -n com.phoneagent/.MainActivity --ez dump true
     *   adb shell am start -n com.phoneagent/.MainActivity --es tool tap --es args '{"node_id":3}'
     */
    private fun handleDebugIntent(intent: Intent?, restored: Boolean = false) {
        if (!BuildConfig.DEBUG || intent == null) return
        // Android can replay the last launch intent (activity recreated, or relaunched from
        // Recents after a reboot). Never re-run a debug command because of that.
        if (restored || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        intent.getStringExtra("nonce")?.let { nonce ->
            val prefs = getSharedPreferences("debug", MODE_PRIVATE)
            if (prefs.getString("last_nonce", null) == nonce) return
            prefs.edit().putString("last_nonce", nonce).apply()
        }
        // Eval hooks: --es confirm approve|deny answers approvals automatically; --ez stop true stops.
        // approve | deny | approve_if:<regex> (approve only when the request matches, else deny)
        val confirmSpec = intent.getStringExtra("confirm")
        val autoConfirm: ((String) -> Boolean)? = when {
            confirmSpec == "approve" -> { _ -> true }
            confirmSpec == "deny" -> { _ -> false }
            confirmSpec?.startsWith("approve_if:") == true -> {
                val re = Regex(confirmSpec.removePrefix("approve_if:"));
                { d: String -> re.containsMatchIn(d) }
            }
            else -> null
        }
        intent.removeExtra("confirm")
        intent.getStringExtra("task")?.let { task ->
            intent.removeExtra("task")
            runTask(task, autoConfirm)
        }
        if (intent.getBooleanExtra("stop", false)) {
            intent.removeExtra("stop")
            AgentAccessibilityService.instance?.stopTask()
            moveTaskToBack(true)
        }
        if (intent.getBooleanExtra("dump", false)) {
            intent.removeExtra("dump")
            dumpScreen()
        }
        intent.getStringExtra("tool")?.let { name ->
            val args = intent.getStringExtra("args") ?: "{}"
            intent.removeExtra("tool"); intent.removeExtra("args")
            runTool(name, args)
        }
    }

    private fun runTask(task: String, autoConfirm: ((String) -> Boolean)? = null) {
        val service = AgentAccessibilityService.instance
        if (service == null) { RunLog.add("Enable the accessibility service first"); return }
        moveTaskToBack(true)
        lifecycleScope.launch {
            delay(800) // let the previous app come to the front
            service.startTask(task, autoConfirm)
        }
    }

    private fun dumpScreen() {
        val service = AgentAccessibilityService.instance
        if (service == null) { RunLog.add("Enable the accessibility service first"); return }
        moveTaskToBack(true)
        lifecycleScope.launch {
            delay(3000)
            val snap = service.controller.snapshot()
            RunLog.add("Screen dump:\n" + snap.render())
        }
    }

    private var debugTools: AgentTools? = null
    private var debugStep = 1

    private fun runTool(name: String, argsJson: String) {
        val service = AgentAccessibilityService.instance
        if (service == null) { RunLog.add("Enable the accessibility service first"); return }
        moveTaskToBack(true)
        lifecycleScope.launch {
            delay(800)
            val tools = debugTools ?: AgentTools(service.controller, service.overlay).also { debugTools = it }
            if (tools.lastSnapshot == null) tools.initialScreen()
            val input = runCatching { Json.parseToJsonElement(argsJson).jsonObject }.getOrElse { JsonObject(emptyMap()) }
            val out = tools.execute(ToolCall("debug", name, input), step = debugStep++)
            RunLog.add("Tool $name $argsJson -> ${if (out.isError) "ERROR " else ""}${out.text}" +
                if (out.imageJpeg != null) "\n[screenshot ${out.imageJpeg.size} bytes]" else "")
        }
    }

    companion object {
        const val EXTRA_REQUEST_MIC = "request_mic"

        /** Read by the service when it connects, so the bubble starts hidden if we're in front. */
        @Volatile var hostResumed = false
            private set
        private var current: java.lang.ref.WeakReference<MainActivity>? = null

        /**
         * If Phone Agent's own screen is in front while a task runs, step aside so the agent
         * acts on the app it was working in. Returns true if it moved.
         */
        fun stepAside(): Boolean {
            val activity = current?.get()?.takeIf { hostResumed } ?: return false
            return activity.moveTaskToBack(true)
        }
    }
}
