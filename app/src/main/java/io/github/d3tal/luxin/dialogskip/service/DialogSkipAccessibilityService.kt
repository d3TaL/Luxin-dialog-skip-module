package io.github.d3tal.luxin.dialogskip.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Core click engine for Genshin dialogue skip.
 *
 * UI patterns (from real screenshots):
 *  - Continue: yellow diamond near **bottom center**. Dialogue block height varies.
 *  - Choices: rounded pills on the **right** side, Y depends on block height + count.
 *  - Top-left "Авто" marks dialogue mode.
 *
 * Strategy:
 *  1. Walk a11y tree for choice buttons (text). If found → handle by [choiceMode].
 *  2. Else click **continue zone**: several points along bottom-center strip
 *     (diamond moves vertically with text block, so we probe 3 Y levels).
 */
class DialogSkipAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "DialogSkipA11y"

        @Volatile
        var instance: DialogSkipAccessibilityService? = null
            private set

        val lastClickAtMs = AtomicLong(0)
        val enabled = AtomicBoolean(false)

        /** Texts that look like player choice / leave options (RU + EN). */
        private val CHOICE_HINTS = listOf(
            "мне нужно идти", "у меня сейчас нет времени", "нет времени",
            "до свидания", "пока", "оставить", "отказаться",
            "i need to go", "i must go", "no time", "goodbye", "leave",
            "насчёт", "что ты", "я тоже", "ого,", // partial dialogue choices
        )

        /** Explicit continue / confirm labels (rare in Genshin; mostly diamond). */
        private val CONTINUE_LABELS = listOf(
            "продолжить", "пропустить", "далее", "continue", "skip", "next", "авто",
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var prefs: ModulePrefs
    private var settings: ModulePrefs.Settings = ModulePrefs.Settings(
        enabled = false,
        showOverlay = true,
        useTextDetect = true,
        useCoordFallback = true,
        clickDelayMs = 450,
        coordXPercent = 0.50f,   // center — under the diamond
        coordYPercent = 0.91f,
        choiceMode = ModulePrefs.ChoiceMode.PICK_LAST,
        restoreOnBoot = false,
    )

    private var lastAttemptAt = 0L
    private val pendingClick = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        prefs = ModulePrefs(applicationContext)
        scope.launch {
            prefs.settingsFlow.collectLatest { s ->
                settings = s
                enabled.set(s.enabled)
                Log.d(TAG, "settings: enabled=${s.enabled} delay=${s.clickDelayMs} choice=${s.choiceMode}")
            }
        }
        Log.i(TAG, "AccessibilityService connected")
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !enabled.get()) return
        if (!settings.useTextDetect && !settings.useCoordFallback) return

        val now = System.currentTimeMillis()
        if (now - lastAttemptAt < settings.clickDelayMs) return
        if (pendingClick.get()) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> Unit
            else -> return
        }

        val root = rootInActiveWindow ?: return
        try {
            // 1) Choices on the right (text nodes)
            if (settings.useTextDetect) {
                val choices = findChoiceNodes(root)
                if (choices.isNotEmpty()) {
                    when (settings.choiceMode) {
                        ModulePrefs.ChoiceMode.IGNORE -> {
                            // only advance plain dialogues; do nothing while choices visible
                            return
                        }
                        ModulePrefs.ChoiceMode.PICK_LAST -> {
                            lastAttemptAt = now
                            clickNode(choices.last())
                            return
                        }
                        ModulePrefs.ChoiceMode.PICK_FIRST -> {
                            lastAttemptAt = now
                            clickNode(choices.first())
                            return
                        }
                    }
                }

                // Explicit "continue"-like label
                findLabeledContinue(root)?.let {
                    lastAttemptAt = now
                    clickNode(it)
                    return
                }
            }

            // 2) Plain dialogue → continue zone (bottom-center strip)
            if (settings.useCoordFallback && looksLikeDialogue(root)) {
                lastAttemptAt = now
                clickContinueZone()
            }
        } finally {
            root.recycle()
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "onInterrupt")
    }

    // ------------------------------------------------------------------
    // Tree helpers
    // ------------------------------------------------------------------

    private fun looksLikeDialogue(root: AccessibilityNodeInfo): Boolean {
        // Cheap heuristic: "Авто" in top bar, or any gold-name style text near bottom
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var nodes = 0
        while (queue.isNotEmpty() && nodes < 80) {
            val n = queue.removeFirst()
            nodes++
            val t = (n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")
            val low = t.lowercase()
            if (low.contains("авто") || low.contains("auto")) return true
            // dialogue name lines are short; choice pills are longer — weak signal
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        // If a11y tree is almost empty (Unity), assume dialogue when fallback is on
        return nodes < 5 || true
    }

    private fun findChoiceNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val found = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        val dm = resources.displayMetrics
        val minX = dm.widthPixels * 0.55f  // choices live on the right half

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val text = (node.text?.toString() ?: "").trim()
            val desc = (node.contentDescription?.toString() ?: "").trim()
            val combined = "$text $desc".lowercase()

            if (text.isNotEmpty() || desc.isNotEmpty()) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val onRight = rect.centerX() >= minX
                val looksChoice = CHOICE_HINTS.any { combined.contains(it) } ||
                    (onRight && text.length in 3..80 && (node.isClickable || node.parent?.isClickable == true))

                if (looksChoice && !rect.isEmpty && onRight) {
                    val clickable = if (node.isClickable) node else {
                        var p = node.parent
                        var target: AccessibilityNodeInfo? = null
                        while (p != null) {
                            if (p.isClickable) {
                                target = p
                                break
                            }
                            val next = p.parent
                            p.recycle()
                            p = next
                        }
                        target
                    }
                    if (clickable != null) {
                        val r = Rect()
                        clickable.getBoundsInScreen(r)
                        found.add(clickable to r)
                    }
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it) }
        }

        // top → bottom order
        return found.sortedBy { it.second.top }.map { it.first }
    }

    private fun findLabeledContinue(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val t = ((node.text?.toString() ?: "") + " " + (node.contentDescription?.toString() ?: "")).lowercase()
            if (CONTINUE_LABELS.any { t.contains(it) } && t.length < 40) {
                if (node.isClickable) return node
                var p = node.parent
                while (p != null) {
                    if (p.isClickable) return p
                    val next = p.parent
                    p.recycle()
                    p = next
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    // ------------------------------------------------------------------
    // Continue zone — adaptive Y because dialogue block height changes
    // ------------------------------------------------------------------

    /**
     * Yellow diamond sits under the text block near bottom-center.
     * Text block height varies → diamond Y shifts.
     * We fire one click at the configured base Y; if user needs more reliability
     * they can lower delay so the next event retries a nearby point.
     *
     * Probe order: preferred Y, then slightly higher, then slightly lower.
     */
    private fun clickContinueZone() {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * settings.coordXPercent.coerceIn(0.35f, 0.65f)
        val baseY = settings.coordYPercent.coerceIn(0.75f, 0.96f)
        // three candidates: base, up ~4%, down ~3% of screen
        val ys = listOf(
            baseY,
            (baseY - 0.04f).coerceAtLeast(0.72f),
            (baseY + 0.03f).coerceAtMost(0.97f),
        )
        // rotate probe by last click so we don't always hit the same pixel
        val idx = ((lastClickAtMs.get() / 100) % ys.size).toInt()
        val y = dm.heightPixels * ys[idx]
        performGestureClick(x, y) {
            pendingClick.set(false)
            lastClickAtMs.set(System.currentTimeMillis())
            Log.d(TAG, "continue-zone click ($x, $y) probe=$idx")
        }
    }

    // ------------------------------------------------------------------
    // Clicks
    // ------------------------------------------------------------------

    private fun clickNode(node: AccessibilityNodeInfo) {
        if (pendingClick.getAndSet(true)) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty) {
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            pendingClick.set(false)
            if (ok) {
                lastClickAtMs.set(System.currentTimeMillis())
                Log.d(TAG, "ACTION_CLICK text=${node.text}")
            }
            return
        }
        performGestureClick(rect.centerX().toFloat(), rect.centerY().toFloat()) {
            pendingClick.set(false)
            lastClickAtMs.set(System.currentTimeMillis())
            Log.d(TAG, "node gesture text=${node.text} at ${rect.centerX()},${rect.centerY()}")
        }
    }

    private fun performGestureClick(x: Float, y: Float, onDone: () -> Unit) {
        if (pendingClick.getAndSet(true) && onDone != {}) {
            // already set by caller sometimes
        }
        pendingClick.set(true)
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 45)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = onDone()
            override fun onCancelled(gestureDescription: GestureDescription?) {
                pendingClick.set(false)
                Log.w(TAG, "gesture cancelled")
            }
        }, null)
        if (!ok) {
            pendingClick.set(false)
            Log.w(TAG, "dispatchGesture=false")
        }
    }

    fun forceClickNow() {
        clickContinueZone()
    }
}
