package com.phoneagent.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneagent.data.RunRecord
import com.phoneagent.data.RunStatus
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import com.phoneagent.R
import com.phoneagent.data.Settings
import com.phoneagent.voice.VoiceInput
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Everything the home screen shows and can do, so the composable stays stateless. */
data class HomeState(
    val serviceOn: Boolean,
    val running: Boolean,
    val savedKey: String,
    val model: String,
    val effort: String,
    val askBeforeSocial: Boolean = false,
    val answerSystemPrompts: Boolean = true,
    val suggestions: List<String>,
    val runs: List<RunRecord>,
    val log: List<String>,
    val debug: Boolean,
)

class HomeActions(
    val openAccessibility: () -> Unit,
    val openAppInfo: () -> Unit = {},
    val run: (String) -> Unit,
    val stop: () -> Unit,
    val save: (key: String, model: String, effort: String) -> Unit,
    val setAskBeforeSocial: (Boolean) -> Unit = {},
    val setAnswerSystemPrompts: (Boolean) -> Unit = {},
    val test: suspend (key: String, model: String) -> String,
    val dumpScreen: () -> Unit,
    val clearLog: () -> Unit,
)

val MODELS = listOf(
    Triple("claude-haiku-5-5", "Haiku 5.5", "Fast & cheap"),
    Triple("claude-sonnet-5-5", "Sonnet 5.5", "Balanced"),
    Triple("claude-opus-5-5", "Opus 5.5", "Most capable"),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(s: HomeState, a: HomeActions) {
    val hasKey = s.savedKey.isNotBlank()
    val ready = s.serviceOn && hasKey
    var settingsOpen by rememberSaveable(hasKey) { mutableStateOf(!hasKey) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Header(ready = ready, running = s.running)

            if (!ready) SetupCard(s.serviceOn, hasKey, a.openAccessibility, a.openAppInfo) { settingsOpen = true }

            val current = s.runs.firstOrNull()?.takeIf { it.status == RunStatus.RUNNING }
            if (s.running && current != null) RunningCard(current, a.stop)
            else Composer(enabled = ready, suggestions = s.suggestions, hint = when {
                !s.serviceOn -> "Turn on the accessibility service to run tasks."
                !hasKey -> "Add your API key in Settings to run tasks."
                else -> "You can also tap the ✦ bubble from any app."
            }, run = a.run)

            SectionTitle("Recent runs")
            if (s.runs.isEmpty()) {
                Text("No runs yet. Pick a suggestion above to try it out.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                s.runs.filter { it.status != RunStatus.RUNNING || !s.running }.take(8).forEach { RunCard(it) }
            }

            SettingsCard(s, open = settingsOpen, toggle = { settingsOpen = !settingsOpen }, a = a)
            if (s.debug) DeveloperCard(s.log, a)
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ---- header & status ------------------------------------------------------------------------

@Composable
private fun Header(ready: Boolean, running: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) { Text("✦", color = Color.White, fontSize = 22.sp) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Phone Agent", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text("Tell Claude what to do on your phone.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val (label, color) = when {
            running -> "Running" to MaterialTheme.colorScheme.primary
            ready -> "Ready" to Success
            else -> "Setup" to Warning
        }
        StatusBadge(label, color)
    }
}

@Composable
private fun StatusBadge(label: String, color: Color) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun AppCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) { Box(Modifier.padding(18.dp)) { content() } }
}

// ---- setup ----------------------------------------------------------------------------------

@Composable
private fun SetupCard(
    serviceOn: Boolean,
    hasKey: Boolean,
    openAccessibility: () -> Unit,
    openAppInfo: () -> Unit,
    openSettings: () -> Unit,
) {
    AppCard {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionTitle("Get started")
            if (serviceOn) {
                SetupStep(1, true, "Accessibility service is on", "Phone Agent can read the screen and tap for you.", null)
            } else {
                // Android blocks accessibility for apps installed outside the Play Store until
                // "restricted settings" are allowed, so that comes first.
                SetupStep(1, false, "Allow restricted settings",
                    "Opens Phone Agent's App info. Tap ⋮ at the top right, then Allow restricted settings, and confirm.",
                    "Open App info" to openAppInfo)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SetupStep(2, false, "Turn on Phone Agent",
                    "Opens Phone Agent's accessibility page. Switch it on and tap Allow. Lets it read the screen and tap for you.",
                    "Turn on" to openAccessibility)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SetupStep(if (serviceOn) 2 else 3, hasKey, "Add your Anthropic API key",
                "Stored encrypted on this device. Screen contents are sent to Claude while a task runs.",
                if (hasKey) null else "Add key" to openSettings)
        }
    }
}

@Composable
private fun SetupStep(n: Int, done: Boolean, title: String, body: String, action: Pair<String, () -> Unit>?) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(28.dp).clip(CircleShape)
                .background(if (done) Success else MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (done) "✓" else "$n", color = if (done) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            action?.let { (label, onClick) ->
                Spacer(Modifier.height(4.dp))
                Button(onClick = onClick) { Text(label) }
            }
        }
    }
}

// ---- composer & running ---------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Composer(enabled: Boolean, suggestions: List<String>, hint: String, run: (String) -> Unit) {
    val taskState = rememberSaveable { mutableStateOf("") }
    var task by taskState
    val context = LocalContext.current
    var listening by remember { mutableStateOf(false) }
    val micLevel = remember { mutableFloatStateOf(0f) }
    var heard by remember { mutableStateOf("") }
    var voiceMsg by remember { mutableStateOf<String?>(null) }
    var voiceLang by remember { mutableStateOf(Settings(context).voiceLanguage) }
    val voice = remember {
        VoiceInput(context, object : VoiceInput.Listener {
            override fun onListening() { heard = "Listening…" }
            override fun onLevel(level: Float) { micLevel.floatValue = level }
            override fun onPartial(text: String) { heard = text; taskState.value = text }
            override fun onResult(text: String) {
                listening = false; micLevel.floatValue = 0f; taskState.value = text
                voiceMsg = "Check the task, then tap Run task."
            }
            override fun onError(message: String) { listening = false; micLevel.floatValue = 0f; voiceMsg = message }
        })
    }
    DisposableEffect(Unit) { onDispose { voice.cancel() } }
    fun startVoice() { voiceMsg = null; heard = "Starting…"; listening = true; voice.start() }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoice() else voiceMsg = "Without microphone access you can still type tasks."
    }
    fun toggleVoice() = when {
        listening -> voice.stop()
        VoiceInput.hasPermission(context) -> startVoice()
        else -> askMic.launch(Manifest.permission.RECORD_AUDIO)
    }

    AppCard(Modifier.animateContentSize()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionTitle("What should I do?")
            OutlinedTextField(
                value = task, onValueChange = { task = it },
                modifier = Modifier.fillMaxWidth(), minLines = 2,
                placeholder = { Text("Type a task, or tap the mic and speak") },
                shape = RoundedCornerShape(14.dp),
                trailingIcon = {
                    FilledIconButton(
                        onClick = { toggleVoice() },
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = if (listening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary),
                    ) {
                        Icon(painterResource(R.drawable.ic_mic), contentDescription = if (listening) "Stop listening" else "Speak a task")
                    }
                },
            )
            voiceMsg?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AnimatedVisibility(listening) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ListeningOrb(micLevel.floatValue, Modifier.clickable { voice.stop() }, size = 168.dp)
                    Text(heard, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                    Text("Tap the mic to stop", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!listening) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Mic language: tap to cycle Auto → Español → English.
                SuggestionChip(
                    onClick = {
                        val next = VoiceInput.next(voiceLang)
                        Settings(context).voiceLanguage = next
                        voiceLang = next
                    },
                    label = { Text("🌐 " + VoiceInput.label(voiceLang)) },
                    shape = RoundedCornerShape(50),
                    colors = SuggestionChipDefaults.suggestionChipColors(containerColor = MaterialTheme.colorScheme.surface),
                )
                suggestions.forEach { sug ->
                    SuggestionChip(
                        onClick = { task = sug },
                        label = { Text(sug, Modifier.widthIn(max = 220.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        shape = RoundedCornerShape(50),
                        colors = SuggestionChipDefaults.suggestionChipColors(containerColor = MaterialTheme.colorScheme.surface),
                    )
                }
            }
            Button(
                onClick = { run(task.trim()); task = "" },
                enabled = enabled && task.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(50),
            ) { Text("Run task", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally))
        }
    }
}

@Composable
private fun RunningCard(run: RunRecord, stop: () -> Unit) {
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        1f, 0.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "alpha")
    AppCard(Modifier.animateContentSize()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).alpha(pulse).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                Spacer(Modifier.width(10.dp))
                Text("Working on it", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Text(run.task, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(run.current.ifBlank { "Starting…" }, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            run.steps.takeLast(3).forEach {
                Text("•  $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(
                onClick = stop, modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text("Stop", fontWeight = FontWeight.SemiBold) }
        }
    }
}

// ---- history --------------------------------------------------------------------------------

@Composable
private fun RunCard(run: RunRecord) {
    var expanded by remember(run.id) { mutableStateOf(false) }
    val (label, color) = when (run.status) {
        RunStatus.DONE -> "Done" to Success
        RunStatus.FAILED -> "Not completed" to MaterialTheme.colorScheme.error
        RunStatus.STOPPED -> "Stopped" to MaterialTheme.colorScheme.onSurfaceVariant
        RunStatus.RUNNING -> "Running" to MaterialTheme.colorScheme.primary
    }
    AppCard(Modifier.animateContentSize().clickable(enabled = run.steps.isNotEmpty()) { expanded = !expanded }) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusBadge(label, color)
                Spacer(Modifier.weight(1f))
                Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(run.startedAt)),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(run.task, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (run.summary.isNotBlank()) Text(run.summary, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (run.steps.isNotEmpty()) {
                Text(
                    (if (expanded) "Hide steps" else "Show ${run.steps.size} step" + if (run.steps.size == 1) "" else "s") +
                        if (expanded) "  ▴" else "  ▾",
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                )
            }
            AnimatedVisibility(expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    run.steps.forEachIndexed { i, st ->
                        Row {
                            Text("${i + 1}.", Modifier.width(26.dp), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(st, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

// ---- settings -------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsCard(s: HomeState, open: Boolean, toggle: () -> Unit, a: HomeActions) {
    var key by remember(s.savedKey) { mutableStateOf(s.savedKey) }
    var showKey by remember { mutableStateOf(false) }
    var model by remember(s.model) { mutableStateOf(s.model) }
    var effort by remember(s.effort) { mutableStateOf(s.effort) }
    var test by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    val dirty = key != s.savedKey || model != s.model || effort != s.effort
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    AppCard(Modifier.animateContentSize()) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth().clickable(onClick = toggle), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    SectionTitle("Settings")
                    if (!open) Text(
                        (MODELS.firstOrNull { it.first == s.model }?.second ?: s.model) + " · effort ${s.effort}" +
                            if (s.savedKey.isBlank()) " · no API key" else "",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(if (open) "▴" else "▾", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 18.sp)
            }
            if (open) {
                OutlinedTextField(
                    value = key, onValueChange = { key = it; saved = false },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Anthropic API key") },
                    placeholder = { Text("sk-ant-…") },
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") } },
                    supportingText = { Text("Encrypted with the Android Keystore. Never leaves this device except to call Claude.") },
                    shape = RoundedCornerShape(14.dp),
                )
                Label("Model")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MODELS.forEach { (id, name, note) ->
                        ChoiceChip(model == id, "$name · $note") { model = id; saved = false }
                    }
                }
                Label("Effort")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("low" to "Low", "medium" to "Medium", "high" to "High").forEach { (id, name) ->
                        ChoiceChip(effort == id, name) { effort = id; saved = false }
                    }
                }
                Text("High (default) thinks more before each tap. Lower it for speed on simple tasks.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Ask before likes, comments & follows", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (s.askBeforeSocial) "Phone Agent asks before liking, subscribing, commenting or replying."
                            else "Likes, subscribes, comments and replies happen without asking. Sending messages, " +
                                "paying, deleting and installing apps always ask.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = s.askBeforeSocial, onCheckedChange = a.setAskBeforeSocial)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Answer permission prompts for me", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (s.answerSystemPrompts) "Phone Agent allows what a task needs (e.g. the microphone) and denies the rest."
                            else "Phone Agent pauses and waits for you to answer Android's permission prompts.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = s.answerSystemPrompts, onCheckedChange = a.setAnswerSystemPrompts)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { a.save(key, model, effort); saved = true }, enabled = dirty,
                        shape = RoundedCornerShape(50)) { Text("Save") }
                    OutlinedButton(
                        onClick = {
                            testing = true; test = null
                            scope.launch { test = a.test(key.trim(), model); testing = false }
                        },
                        enabled = key.isNotBlank() && !testing, shape = RoundedCornerShape(50),
                    ) { Text(if (testing) "Testing…" else "Test connection") }
                    if (saved && !dirty) Text("Saved ✓", color = Success, style = MaterialTheme.typography.labelLarge)
                }
                test?.let {
                    val ok = !it.startsWith("Failed")
                    Text((if (ok) "✓ " else "✕ ") + it, style = MaterialTheme.typography.bodySmall,
                        color = if (ok) Success else MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ChoiceChip(selected: Boolean, label: String, onClick: () -> Unit) {
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(label) },
        shape = RoundedCornerShape(50),
        leadingIcon = if (selected) ({ Text("✓", fontWeight = FontWeight.Bold) }) else null,
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    )
}

// ---- developer ------------------------------------------------------------------------------

@Composable
private fun DeveloperCard(log: List<String>, a: HomeActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    AppCard(Modifier.animateContentSize()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    SectionTitle("Developer")
                    Text("Raw log and screen dump (debug builds only)", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(if (open) "▴" else "▾", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 18.sp)
            }
            if (open) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = a.dumpScreen, shape = RoundedCornerShape(50)) { Text("Dump screen in 3 s") }
                    TextButton(onClick = a.clearLog) { Text("Clear log") }
                }
                SelectionContainer {
                    Text(
                        log.takeLast(80).joinToString("\n").ifEmpty { "Log is empty." },
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp),
                        fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp,
                    )
                }
            }
        }
    }
}
