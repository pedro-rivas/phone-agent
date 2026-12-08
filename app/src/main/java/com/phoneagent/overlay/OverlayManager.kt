package com.phoneagent.overlay

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.content.Intent
import com.phoneagent.MainActivity
import com.phoneagent.R
import com.phoneagent.data.Settings
import com.phoneagent.voice.VoiceInput
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.phoneagent.agent.THINKING
import android.widget.TextView
import com.phoneagent.agent.AgentUi
import com.phoneagent.agent.RunResult
import com.phoneagent.data.RecentTasks
import com.phoneagent.data.RunLog
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Floating UI drawn with TYPE_ACCESSIBILITY_OVERLAY windows (no "draw over other apps"
 * permission needed): a bubble to start tasks, a status pill with Stop while running, a
 * dialog for approvals and questions, and a result toast. All methods run on the main thread.
 */
class OverlayManager(
    private val context: Context,
    private val onRun: (String) -> Boolean,
    private val onStop: () -> Unit,
    private val onTakeOver: () -> Unit = onStop,
) : AgentUi {

    private val wm = context.getSystemService(WindowManager::class.java)
    private val prefs = context.getSharedPreferences("overlay", Context.MODE_PRIVATE)
    private val attached = LinkedHashMap<View, WindowManager.LayoutParams>()

    private var bubble: View? = null
    private var bubbleWanted = true
    private var hostVisible = false
    private var input: View? = null
    private var status: View? = null
    private var statusText: TextView? = null
    private var statusPulse: ObjectAnimator? = null
    private var card: View? = null
    private var toast: View? = null

    private val c get() = Palette.of(context)

    // ---- bubble ----------------------------------------------------------------------------

    fun showBubble() {
        bubbleWanted = true
        // Dragged onto the ✕: stays hidden until Phone Agent is opened again.
        if (prefs.getBoolean("bubble_hidden", false)) return
        if (bubble != null || hostVisible || status != null) return
        val size = dp(52)
        val v = TextView(context).apply {
            text = "✦"
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
            elevation = dp(6).toFloat()
            alpha = 0.94f
            contentDescription = "Phone Agent. Tap to give a task, long-press to speak it."
        }
        val onLeft = prefs.getBoolean("bubble_left", false)
        val lp = params(size, size, focusable = false).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (onLeft) dp(EDGE_GAP) else screenWidth() - size - dp(EDGE_GAP)
            y = prefs.getInt("bubble_y", dp(360))
        }
        makeDraggable(v, lp, onLongPress = { showInput(listen = true) }, onDrag = { dragging, over ->
            if (dragging) showDismissTarget(over) else hideDismissTarget()
        }, isOverDismiss = { overDismissTarget(lp, size) }, onDismiss = { dismissBubble() }) { showInput() }
        add(v, lp)
        bubble = v
    }

    private fun hideBubble() { hide(bubble); bubble = null; hideDismissTarget() }

    /** The user dropped the bubble on the ✕. Opening the app brings it back. */
    private fun dismissBubble() {
        prefs.edit().putBoolean("bubble_hidden", true).apply()
        hideBubble()
    }

    // ---- drag-to-dismiss target ----------------------------------------------------------------

    private var dismissTarget: View? = null
    private var dismissCircle: View? = null
    private val dismissSize get() = dp(64)
    private val dismissBottom get() = dp(56)

    private fun showDismissTarget(over: Boolean) {
        if (dismissTarget == null) {
            val circle = TextView(context).apply {
                text = "✕"; textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xCC202124.toInt()) }
                elevation = dp(8).toFloat()
            }
            val label = TextView(context).apply {
                text = "Drop to hide · open the app to bring it back"
                textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                setShadowLayer(dp(3).toFloat(), 0f, 0f, Color.BLACK)
            }
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                addView(circle, LinearLayout.LayoutParams(dismissSize, dismissSize))
                addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(8) })
            }
            val lp = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, focusable = false).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                // Circle bottom sits dismissBottom above the screen edge; the label hangs below it.
                y = dismissBottom - dp(8) - dp(18)
                flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            add(box, lp)
            box.alpha = 0f; box.translationY = dp(24).toFloat()
            box.animate().alpha(1f).translationY(0f).setDuration(160).start()
            dismissTarget = box; dismissCircle = circle
        }
        dismissCircle?.let { c ->
            val scale = if (over) 1.25f else 1f
            if (c.scaleX != scale) {
                c.animate().scaleX(scale).scaleY(scale).setDuration(100).start()
                (c.background as GradientDrawable).setColor(if (over) DANGER else 0xCC202124.toInt())
                if (over) c.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            }
        }
    }

    private fun hideDismissTarget() { hide(dismissTarget); dismissTarget = null; dismissCircle = null }

    /** Whether the bubble's center is within reach of the ✕ at the bottom center. */
    private fun overDismissTarget(lp: WindowManager.LayoutParams, size: Int): Boolean {
        val bounds = wm.currentWindowMetrics.bounds
        val cx = lp.x + size / 2f; val cy = lp.y + size / 2f
        val tx = bounds.width() / 2f; val ty = bounds.height() - dismissBottom - dismissSize / 2f
        return kotlin.math.hypot(cx - tx, cy - ty) < dp(90)
    }

    /** Hide the bubble while Phone Agent's own screen is in front. */
    fun setHostVisible(visible: Boolean) {
        hostVisible = visible
        if (visible) prefs.edit().putBoolean("bubble_hidden", false).apply()
        // The app shows its own running card with Stop, so the frame would only cover it.
        setFrameShown(!visible)
        if (visible) hideBubble() else if (bubbleWanted && status == null) showBubble()
    }

    // ---- task input ------------------------------------------------------------------------

    /** Opens the task panel. With [listen] it starts voice input right away (bubble long-press). */
    @SuppressLint("ClickableViewAccessibility")
    private fun showInput(listen: Boolean = false) {
        if (input != null) return
        hideBubble()
        val field = editText("Type or tap the mic and speak")
        fun submit() {
            val task = field.text.toString().trim()
            if (task.isEmpty()) return
            hideKeyboard(field)
            closeInput()
            onRun(task)
        }
        field.imeOptions = EditorInfo.IME_ACTION_GO
        field.setOnEditorActionListener { _, id, e ->
            if (id == EditorInfo.IME_ACTION_GO || e?.keyCode == KeyEvent.KEYCODE_ENTER) { submit(); true } else false
        }

        // Voice: mic button, listening orb, live transcript.
        val micButton = ImageView(context).apply {
            setImageResource(R.drawable.ic_mic)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER
            background = ripple(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) })
            contentDescription = "Speak a task"
        }
        val orb = ListeningView(context, ACCENT)
        val heard = TextView(context).apply {
            textSize = 16f; setTextColor(c.onSurface); gravity = Gravity.CENTER
            setLineSpacing(0f, 1.1f)
        }
        val listeningBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            addView(orb, LinearLayout.LayoutParams(dp(168), dp(168)))
            addView(heard, matchWrap(top = 4))
            addView(TextView(context).apply {
                text = "Tap the mic to stop"; textSize = 12f; setTextColor(c.muted); gravity = Gravity.CENTER
            }, matchWrap(top = 4))
        }
        val hint = TextView(context).apply { textSize = 13f; setTextColor(c.muted); visibility = View.GONE }
        val chipsScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }

        fun showListening(on: Boolean) {
            listeningBox.visibility = if (on) View.VISIBLE else View.GONE
            chipsScroll.visibility = if (on) View.GONE else View.VISIBLE
            (micButton.background as RippleDrawable).getDrawable(0).let {
                (it as GradientDrawable).setColor(if (on) DANGER else ACCENT)
            }
            micButton.contentDescription = if (on) "Stop listening" else "Speak a task"
            if (on) orb.start() else orb.stop()
        }
        lateinit var voice: VoiceInput
        voice = VoiceInput(context, object : VoiceInput.Listener {
            override fun onListening() { heard.text = "Listening…"; heard.setTextColor(c.muted) }
            override fun onLevel(level: Float) = orb.setLevel(level)
            override fun onPartial(text: String) {
                heard.text = text; heard.setTextColor(c.onSurface)
                field.setText(text); field.setSelection(text.length)
            }
            override fun onResult(text: String) {
                showListening(false)
                field.setText(text); field.setSelection(text.length)
                hint.text = "Check the task, then tap Run."
                hint.visibility = View.VISIBLE
            }
            override fun onError(message: String) {
                showListening(false)
                if (message == VoiceInput.NEED_PERMISSION) {
                    // Overlays can't ask for permissions; the app asks, then the user comes back.
                    closeInput()
                    context.startActivity(Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.EXTRA_REQUEST_MIC, true))
                    return
                }
                hint.text = message
                hint.visibility = View.VISIBLE
            }
        })
        fun toggleVoice() {
            if (voice.isListening || listeningBox.visibility == View.VISIBLE) { voice.stop(); return }
            hideKeyboard(field)
            hint.visibility = View.GONE
            heard.text = "Starting…"; heard.setTextColor(c.muted)
            showListening(true)
            voice.start()
        }
        micButton.setOnClickListener { toggleVoice() }
        orb.setOnClickListener { voice.stop() }

        val suggestions = (RecentTasks.get(context) + RecentTasks.EXAMPLES).distinctBy { it.lowercase() }.take(6)
        val chips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            // Mic language: tap to cycle Auto → Español → English.
            val settings = Settings(context)
            lateinit var langChip: TextView
            langChip = chip("🌐 " + VoiceInput.label(settings.voiceLanguage)) {
                settings.voiceLanguage = VoiceInput.next(settings.voiceLanguage)
                langChip.text = "🌐 " + VoiceInput.label(settings.voiceLanguage)
            }.apply { contentDescription = "Voice language: " + VoiceInput.label(settings.voiceLanguage) }
            addView(langChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = dp(8) })
            suggestions.forEach { s ->
                addView(chip(s) { field.setText(s); field.setSelection(s.length) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { marginEnd = dp(8) })
            }
        }
        chipsScroll.addView(chips)
        val fieldRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(micButton, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(10) })
        }
        val panel = sheet().apply {
            addView(header("What should I do?"))
            addView(fieldRow, matchWrap(top = 12))
            addView(hint, matchWrap(top = 8))
            addView(listeningBox, matchWrap(top = 12))
            addView(chipsScroll, matchWrap(top = 12))
            addView(actions(secondary = "Cancel" to { closeInput() }, primary = "Run" to { submit() }), matchWrap(top = 16))
            setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE && !voice.isListening) { closeInput(); true } else false }
        }
        val lp = params(panelWidth(), WindowManager.LayoutParams.WRAP_CONTENT, focusable = true).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = statusBarHeight() + dp(12)
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            softInputMode = if (listen) WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
            else WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }
        add(panel, lp)
        input = panel
        inputVoice = voice
        if (listen) toggleVoice() else {
            field.requestFocus()
            field.postDelayed({ showKeyboard(field) }, 150)
        }
    }

    private var inputVoice: VoiceInput? = null

    private fun closeInput() {
        inputVoice?.cancel(); inputVoice = null
        input?.let { hideKeyboardFrom(it) }
        hide(input); input = null
        if (status == null) showBubble()
    }

    // ---- working frame + control sheet ----------------------------------------------------

    private var statusTitle: TextView? = null
    private var statusTask: TextView? = null
    private var statusSteps: LinearLayout? = null
    private var statusSheet: View? = null
    private var taskText: String = ""
    private val recentSteps = ArrayDeque<String>()
    private var currentStep: String = "Starting…"

    /** Call when a task starts: shows the frame, blocks touches, and shows the control sheet. */
    fun startRun(task: String) {
        taskText = task
        recentSteps.clear()
        currentStep = "Starting…"
        showStatus(0, currentStep)
    }

    fun showStatus(step: Int, text: String) {
        hideBubble()
        if (input != null) closeInput().also { hideBubble() }
        dismissToast()
        if (status == null) buildFrame()
        if (text != currentStep && step > 0) {
            // Keep the last couple of finished steps for context; "Thinking…" isn't a step.
            if (currentStep != THINKING && currentStep != "Starting…" && currentStep != WAITING) {
                recentSteps.addLast(currentStep)
                while (recentSteps.size > 2) recentSteps.removeFirst()
            }
        }
        currentStep = text
        statusTitle?.text = if (step > 0) "Working · step $step" else "Phone Agent is working"
        renderSteps()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildFrame() {
        val bounds = wm.currentWindowMetrics.bounds
        val frame = GlowFrameView(context, ACCENT, dp(40).toFloat())

        val title = TextView(context).apply {
            textSize = 16f; setTextColor(c.onSurface); setTypeface(typeface, Typeface.BOLD)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        val task = TextView(context).apply {
            textSize = 13f; setTextColor(c.muted); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            text = taskText
        }
        val lockBadge = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.parseColor("#F6E3DC"), dp(12))
            setPadding(dp(8), dp(4), dp(9), dp(4))
            addView(TextView(context).apply {
                text = "🔒︎"; textSize = 10f; setTextColor(Color.parseColor("#8A3F27"))
            })
            addView(TextView(context).apply {
                text = " Locked"; textSize = 12f; setTextColor(Color.parseColor("#8A3F27")); setTypeface(typeface, Typeface.BOLD)
            })
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = "✦"; textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
            }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(title)
                addView(task)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
            addView(lockBadge)
        }
        val steps = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(ACCENT)
        }
        val sheet = sheet().apply {
            addView(header)
            addView(steps, matchWrap(top = 14))
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(10) })
            addView(actions(
                secondary = "Take over" to { RunLog.add("Take over pressed"); onTakeOver() },
                primary = "Stop" to { RunLog.add("Stop pressed"); onStop() },
                equal = true,
                primaryColor = DANGER,
            ), matchWrap(top = 14))
            isClickable = true // touches on the sheet stay on the sheet
        }
        val root = FrameLayout(context).apply {
            addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(sheet, FrameLayout.LayoutParams(panelWidth(), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = navBarHeight() + dp(12) })
            // Any touch outside the sheet is blocked; nudge the sheet so it's clear why.
            setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) nudge(sheet)
                true
            }
        }
        val lp = params(bounds.width(), bounds.height(), focusable = false).apply {
            gravity = Gravity.TOP or Gravity.START
            flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }
        add(root, lp)
        status = root
        statusTitle = title
        statusTask = task
        statusSteps = steps
        statusSheet = sheet
        if (hostVisible || systemPrompt) setFrameShown(false)
        if (systemPrompt) showPromptPill()
        root.alpha = 0f
        root.animate().alpha(1f).setDuration(200).start()
    }

    private fun renderSteps() {
        val box = statusSteps ?: return
        statusTask?.text = taskText
        box.removeAllViews()
        recentSteps.forEach { s ->
            box.addView(stepRow("✓", s, current = false), matchWrap(top = 4))
        }
        box.addView(stepRow("•", currentStep, current = true), matchWrap(top = 4))
    }

    private fun stepRow(mark: String, text: String, current: Boolean) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(context).apply {
            this.text = mark; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(if (current) ACCENT else SUCCESS); setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(dp(22), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        addView(TextView(context).apply {
            this.text = text; textSize = 14f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setTextColor(if (current) c.onSurface else c.muted)
            if (current) setTypeface(typeface, Typeface.BOLD)
        })
    }

    private fun nudge(sheet: View) {
        statusTask?.text = "Phone Agent is using your phone. Tap Stop or Take over."
        sheet.animate().cancel()
        ObjectAnimator.ofFloat(sheet, View.TRANSLATION_X, 0f, -14f, 14f, -8f, 8f, 0f).setDuration(320).start()
        sheet.removeCallbacks(restoreTask)
        sheet.postDelayed(restoreTask, 2500)
    }

    private val restoreTask = Runnable { statusTask?.text = taskText }

    /** Show or hide the frame; when hidden it must also stop catching touches. */
    private fun setFrameShown(shown: Boolean) {
        val v = status ?: return
        v.visibility = if (shown) View.VISIBLE else View.GONE
        setWindowTouchable(v, shown)
    }

    private fun setWindowTouchable(v: View, touchable: Boolean) {
        val lp = attached[v] ?: return
        lp.flags = if (touchable) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { wm.updateViewLayout(v, lp) }
    }

    private var systemPrompt = false
    /** Set per run: whether the agent answers permission prompts (changes the pill's text). */
    var agentAnswersPrompts = true
    private var promptPill: View? = null

    /**
     * Android's permission and installer prompts ignore taps while any other window covers them
     * (tap-jacking protection). While one is up, take the frame and sheet off the screen entirely
     * and show only a small pill at the very top, away from the prompt's buttons.
     */
    fun setSystemPrompt(showing: Boolean) {
        if (showing == systemPrompt) return
        systemPrompt = showing
        if (status == null) return
        if (showing) {
            setFrameShown(false)
            showPromptPill()
        } else {
            hide(promptPill); promptPill = null
            setFrameShown(!hostVisible)
        }
    }

    private fun showPromptPill() {
        if (promptPill != null) return
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.parseColor("#F21F1E1D"), dp(20))
            setPadding(dp(14), dp(7), dp(14), dp(7))
            addView(View(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
            }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
            addView(TextView(context).apply {
                text = if (agentAnswersPrompts) "Phone Agent is answering a system prompt"
                else "Phone Agent paused · answer the prompt"
                textSize = 13f; setTextColor(Color.WHITE)
            })
        }
        val lp = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, focusable = false).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(4)
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }
        add(pill, lp)
        promptPill = pill
    }

    /** Hide the frame for a moment so the agent's own screenshots show only the app. */
    fun setHiddenForCapture(hidden: Boolean) {
        status?.visibility = if (hidden || hostVisible || systemPrompt) View.INVISIBLE else View.VISIBLE
    }

    private fun hideStatus() {
        statusPulse?.cancel(); statusPulse = null
        statusSheet?.removeCallbacks(restoreTask)
        hide(status); status = null; statusTitle = null; statusTask = null; statusSteps = null; statusSheet = null
        hide(promptPill); promptPill = null
    }

    // ---- result toast ----------------------------------------------------------------------

    fun showResult(result: RunResult) {
        hideStatus()
        dismissToast()
        val stopped = result.summary.startsWith("You stopped")
        val tookOver = result.summary.startsWith("You took over")
        val (glyph, color, title) = when {
            result.success -> Triple("✓", SUCCESS, "Done")
            tookOver -> Triple("✋︎", c.muted, "You're in control")
            stopped -> Triple("■", c.muted, "Stopped")
            else -> Triple("!", DANGER, "Not completed")
        }
        val icon = TextView(context).apply {
            text = glyph
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        }
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = title; textSize = 15f; setTextColor(c.onSurface); setTypeface(typeface, Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = result.summary; textSize = 14f; setTextColor(c.muted); maxLines = 5
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.1f)
            }, matchWrap(top = 2))
        }
        val close = TextView(context).apply {
            text = "OK"; textSize = 14f; setTextColor(ACCENT); setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(12), dp(8), dp(4), dp(8))
            setOnClickListener { dismissToast() }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(c.surface, dp(20)).apply { setStroke(dp(1), c.outline) }
            elevation = dp(10).toFloat()
            setPadding(dp(16), dp(14), dp(12), dp(14))
            addView(icon, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(14) })
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(close)
            setOnClickListener { dismissToast() }
        }
        val lp = params(panelWidth(), WindowManager.LayoutParams.WRAP_CONTENT, focusable = false).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(40)
        }
        add(row, lp)
        toast = row
        row.alpha = 0f; row.translationY = dp(24).toFloat()
        row.animate().alpha(1f).translationY(0f).setDuration(220).start()
        if (result.success) row.postDelayed({ if (toast === row) dismissToast() }, 10_000)
        showBubble()
    }

    private fun dismissToast() { hide(toast); toast = null }

    // ---- approvals & questions ------------------------------------------------------------

    override fun onStep(step: Int, description: String) = showStatus(step, description)

    override suspend fun confirm(description: String): Boolean = suspendCancellableCoroutine { cont ->
        val quote = TextView(context).apply {
            text = description
            textSize = 16f
            setTextColor(c.onSurface)
            setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1.1f)
            background = rounded(c.chip, dp(12))
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        showDialog(
            glyph = "!", glyphColor = WARNING,
            title = "Allow this action?",
            body = "Phone Agent paused and will only do this if you approve.",
            content = quote,
            secondary = "Deny" to { dismissCard(); RunLog.add("User denied: $description"); cont.resumeOnce(false) },
            primary = "Approve" to { dismissCard(); RunLog.add("User approved: $description"); cont.resumeOnce(true) },
        )
        cont.invokeOnCancellation { context.mainExecutor.execute { dismissCard() } }
    }

    override suspend fun ask(question: String): String? = suspendCancellableCoroutine { cont ->
        val field = editText("Your answer")
        showDialog(
            glyph = "?", glyphColor = ACCENT,
            title = "Phone Agent needs your input",
            body = question,
            content = field,
            focusable = true,
            secondary = "Skip" to { hideKeyboard(field); dismissCard(); cont.resumeOnce(null) },
            primary = "Send" to { val a = field.text.toString(); hideKeyboard(field); dismissCard(); cont.resumeOnce(a) },
        )
        cont.invokeOnCancellation { context.mainExecutor.execute { dismissCard() } }
    }

    private fun showDialog(
        glyph: String,
        glyphColor: Int,
        title: String,
        body: String,
        content: View,
        secondary: Pair<String, () -> Unit>,
        primary: Pair<String, () -> Unit>,
        focusable: Boolean = false,
    ) {
        dismissCard()
        val icon = TextView(context).apply {
            text = glyph; textSize = 20f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(glyphColor) }
        }
        val panel = sheet().apply {
            addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(TextView(context).apply {
                text = title; textSize = 20f; setTextColor(c.onSurface); setTypeface(typeface, Typeface.BOLD)
            }, matchWrap(top = 14))
            addView(TextView(context).apply {
                text = body; textSize = 14f; setTextColor(c.muted); setLineSpacing(0f, 1.1f)
            }, matchWrap(top = 6))
            addView(content, matchWrap(top = 16))
            addView(actions(secondary, primary, equal = true), matchWrap(top = 20))
        }
        val scrim = FrameLayout(context).apply {
            setBackgroundColor(Color.parseColor("#80000000"))
            addView(panel, FrameLayout.LayoutParams(panelWidth(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            isClickable = true // block taps on the app behind while waiting
        }
        val lp = params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, focusable).apply {
            if (focusable) softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }
        add(scrim, lp)
        card = scrim
        status?.let { setWindowTouchable(it, false) }
        panel.scaleX = 0.94f; panel.scaleY = 0.94f; panel.alpha = 0f
        panel.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(180).start()
        (content as? EditText)?.let { f -> f.requestFocus(); f.postDelayed({ showKeyboard(f) }, 150) }
    }

    fun dismissCard() {
        hide(card); card = null
        status?.let { if (!hostVisible && !systemPrompt) setWindowTouchable(it, true) }
    }

    // ---- window plumbing -------------------------------------------------------------------

    /** Makes every overlay window ignore touches while the agent dispatches a gesture. */
    fun setTouchable(touchable: Boolean) {
        for ((v, lp) in attached) {
            if (touchable && v === status && (hostVisible || card != null || systemPrompt)) continue
            if (v === promptPill) continue
            lp.flags = if (touchable) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { wm.updateViewLayout(v, lp) }
        }
    }

    fun removeAll() {
        statusPulse?.cancel()
        attached.keys.toList().forEach { hide(it) }
        bubble = null; input = null; status = null; card = null; toast = null
    }

    private fun add(v: View, lp: WindowManager.LayoutParams) {
        runCatching { wm.addView(v, lp); attached[v] = lp }
            .onFailure { RunLog.add("Overlay error: ${it.message}") }
    }

    private fun hide(v: View?) {
        if (v == null) return
        attached.remove(v)
        runCatching { wm.removeView(v) }
    }

    private fun params(w: Int, h: Int, focusable: Boolean) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    )

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(
        v: View,
        lp: WindowManager.LayoutParams,
        onLongPress: () -> Unit,
        onDrag: (dragging: Boolean, overDismiss: Boolean) -> Unit = { _, _ -> },
        isOverDismiss: () -> Boolean = { false },
        onDismiss: () -> Unit = {},
        onClick: () -> Unit,
    ) {
        var startX = 0; var startY = 0; var downX = 0f; var downY = 0f; var moved = false; var longFired = false
        val longPress = Runnable {
            if (!moved) { longFired = true; v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); onLongPress() }
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x; startY = lp.y; downX = e.rawX; downY = e.rawY; moved = false; longFired = false
                    v.postDelayed(longPress, LONG_PRESS_MS)
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start(); true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) { moved = true; v.removeCallbacks(longPress) }
                    if (moved) {
                        lp.x = startX + dx.toInt(); lp.y = startY + dy.toInt()
                        runCatching { wm.updateViewLayout(v, lp) }
                        onDrag(true, isOverDismiss())
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPress)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                    if (moved) {
                        val drop = e.actionMasked == MotionEvent.ACTION_UP && isOverDismiss()
                        onDrag(false, false)
                        if (drop) onDismiss() else snapToEdge(v, lp)
                    }
                    else if (!longFired && e.actionMasked == MotionEvent.ACTION_UP) onClick()
                    true
                }
                else -> false
            }
        }
    }

    /** Snap the bubble to the nearest side so it never sits over the middle of the screen. */
    private fun snapToEdge(v: View, lp: WindowManager.LayoutParams) {
        val left = lp.x + v.width / 2 < screenWidth() / 2
        val target = if (left) dp(EDGE_GAP) else screenWidth() - v.width - dp(EDGE_GAP)
        lp.y = lp.y.coerceIn(statusBarHeight(), wm.currentWindowMetrics.bounds.height() - v.height - dp(80))
        prefs.edit().putBoolean("bubble_left", left).putInt("bubble_y", lp.y).apply()
        ValueAnimator.ofInt(lp.x, target).apply {
            duration = 180
            addUpdateListener { lp.x = it.animatedValue as Int; runCatching { wm.updateViewLayout(v, lp) } }
            start()
        }
    }

    // ---- view helpers ----------------------------------------------------------------------

    private fun sheet() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(c.surface, dp(24)).apply { setStroke(dp(1), c.outline) }
        elevation = dp(12).toFloat()
        setPadding(dp(20), dp(20), dp(20), dp(16))
    }

    private fun header(subtitle: String) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(context).apply {
            text = "✦"; textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
        }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(12) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = "Phone Agent"; textSize = 13f; setTextColor(c.muted); setTypeface(typeface, Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = subtitle; textSize = 18f; setTextColor(c.onSurface); setTypeface(typeface, Typeface.BOLD)
            })
        })
    }

    private fun editText(hintText: String) = EditText(context).apply {
        hint = hintText
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        textSize = 16f
        setTextColor(c.onSurface)
        setHintTextColor(c.muted)
        background = rounded(c.chip, dp(14))
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun chip(label: String, onClick: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 13f
        setTextColor(c.onSurface)
        maxLines = 1
        setPadding(dp(12), dp(7), dp(12), dp(7))
        background = ripple(rounded(c.surface, dp(16)).apply { setStroke(dp(1), c.outline) })
        setOnClickListener { onClick() }
    }

    private fun actions(
        secondary: Pair<String, () -> Unit>,
        primary: Pair<String, () -> Unit>,
        equal: Boolean = false,
        primaryColor: Int = ACCENT,
    ) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        fun lp() = if (equal) LinearLayout.LayoutParams(0, dp(48), 1f)
        else LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
        addView(button(secondary.first, filled = false, onClick = secondary.second), lp().apply { marginEnd = dp(10) })
        addView(button(primary.first, filled = true, color = primaryColor, onClick = primary.second), lp())
    }

    private fun button(label: String, filled: Boolean, color: Int = ACCENT, onClick: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(20), 0, dp(20), 0)
        setTextColor(if (filled) Color.WHITE else c.onSurface)
        background = ripple(
            if (filled) rounded(color, dp(24))
            else rounded(Color.TRANSPARENT, dp(24)).apply { setStroke(dp(1), c.outline) }
        )
        setOnClickListener { onClick() }
    }

    private fun matchWrap(top: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(top) }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius.toFloat()
    }

    private fun ripple(bg: GradientDrawable) =
        RippleDrawable(ColorStateList.valueOf(Color.parseColor("#33000000")), bg, null)

    private fun showKeyboard(v: View) =
        context.getSystemService(InputMethodManager::class.java).showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)

    private fun hideKeyboard(v: View) = hideKeyboardFrom(v)

    private fun hideKeyboardFrom(v: View) =
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0)

    private fun screenWidth() = wm.currentWindowMetrics.bounds.width()

    private fun panelWidth() = minOf(screenWidth() - dp(24), dp(480))

    private fun navBarHeight(): Int {
        val id = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun statusBarHeight(): Int {
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()


    private fun <T> CancellableContinuation<T>.resumeOnce(value: T) { if (isActive) resume(value) }

    private data class Palette(val surface: Int, val onSurface: Int, val muted: Int, val outline: Int, val chip: Int) {
        companion object {
            fun of(ctx: Context): Palette {
                val dark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
                return if (dark) Palette(
                    surface = Color.parseColor("#2B2A27"), onSurface = Color.parseColor("#F2F0EA"),
                    muted = Color.parseColor("#A9A69E"), outline = Color.parseColor("#403E3A"),
                    chip = Color.parseColor("#36342F"),
                ) else Palette(
                    surface = Color.WHITE, onSurface = Color.parseColor("#1F1E1D"),
                    muted = Color.parseColor("#6B6963"), outline = Color.parseColor("#E6E2D8"),
                    chip = Color.parseColor("#F4F2EC"),
                )
            }
        }
    }

    companion object {
        private const val EDGE_GAP = 8
        private const val WAITING = "Waiting for your approval"
        private const val LONG_PRESS_MS = 450L
        val ACCENT = Color.parseColor("#D97757")
        private val DANGER = Color.parseColor("#D14B4B")
        private val SUCCESS = Color.parseColor("#3E9B6B")
        private val WARNING = Color.parseColor("#E0A030")
    }
}
