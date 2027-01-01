package app.wisp.keyboard.kbd

import android.os.SystemClock
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import app.wisp.keyboard.style.Theme
import app.wisp.keyboard.style.ThemeFonts

/**
 * The strip above the keys (48 dp). While a word is being typed it shows three suggestions with the best one bold in
 * the middle; otherwise it shows the tool icons. A grid button on the left swaps between the everyday tools and the row with
 * editing, resize and settings; the voice button is always on the right.
 */
class SuggestionBarView(context: Context, private val palette: Palette = Palette()) : View(context) {

    interface Listener {
        fun onSuggestion(index: Int)
        fun onTool(tool: Tool)
        /** The mic was tapped: start listening, or, while listening, stop and insert. */
        fun onMic()
        /** The offer to paste what was just copied was tapped, or closed with its cross. */
        fun onPaste()
        fun onPasteDismissed()
    }

    /**
     * A tool on the strip. The first row holds the few used all the time; the [more] ones (editing, then resize and settings) are on the second
     * row, behind the grid button. [label] names it in the settings list. Emoji has its own key beside the space bar, so here it is off unless
     * the user switches it on.
     */
    enum class Tool(val label: String, val icon: Icons.Icon, val more: Boolean = false) {
        CLIPBOARD("Clipboard", Icons.Icon.CLIPBOARD), REWRITE("Rewrite", Icons.Icon.SPARKLE), INCOGNITO("Private", Icons.Icon.INCOGNITO), EMOJI("Emoji", Icons.Icon.EMOJI),
        UNDO("Undo", Icons.Icon.UNDO, true), REDO("Redo", Icons.Icon.REDO, true), SELECT_ALL("Select all", Icons.Icon.SELECT_ALL, true), CUT("Cut", Icons.Icon.CUT, true),
        COPY("Copy", Icons.Icon.COPY, true), PASTE("Paste", Icons.Icon.PASTE, true), RESIZE("Resize", Icons.Icon.CROP, true), SETTINGS("Settings", Icons.Icon.SLIDERS, true),
    }

    var listener: Listener? = null

    /** False where voice input must not run (password fields). */
    var micEnabled = true
        set(v) { if (field != v) { field = v; invalidate() } }

    private var items: List<BarItem> = emptyList()

    /** Something was copied a moment ago: its text is offered on the strip, one tap to paste, ahead of the tools and of the guesses for a
     *  word the cursor happens to touch. The first key pressed ends the offer. Null: no offer. */
    var pasteOffer: String? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    private val pasteShown get() = pasteOffer != null && !showMore && !voiceActive && voiceMessage == null

    /** While on, nothing typed is learned; the toggle is shown in the accent colour. */
    var incognito = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private var composing = false
    private var predicting = false       // next-word guesses: the grid button stays, and a tap on it brings the tools back
    private var toolsOverGuesses = false
    private var showMore = false
    private var theme: Theme? = null
    private val density = resources.displayMetrics.density
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 16f * density }
    private val line = Paint().apply { strokeWidth = 1f * density }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private var tools: List<Tool> = Toolbar.DEFAULT

    /** Which tools the strip shows, in order (the user can reorder and remove them). */
    fun setTools(list: List<Tool>) { if (list != tools) { tools = list; invalidate() } }

    /** Takes the font, colours and mic glow of the current theme. */
    fun setTheme(t: Theme) {
        theme = t
        text.typeface = ThemeFonts.typeface(context, t.font, if (t.weight > 500) 500 else t.weight)
        invalidate()
    }

    // Voice typing shows in this strip, not in a panel of its own: the live transcript takes the place of the suggestions and tools, and the
    // mic becomes the stop button. The keys below stay exactly as they are.
    private var voiceActive = false
    private var voiceText = ""
    private var voiceMessage: String? = null
    private var voiceLevel = 0f
    private var waveBars = FloatArray(11) { 0.18f }
    private var pressedSlot = NONE              // NONE, GRID, MIC, PASTE, PASTE_CLOSE, or 0..N
    private var downX = 0f
    private var downY = 0f

    /** [active]: the microphone is open; [text]: what has been recognised so far; [message]: a status or problem to show instead of text. */
    fun setVoice(active: Boolean, text: String, message: String?, level: Float = 0f) {
        voiceLevel = level
        if (voiceActive == active && voiceText == text && voiceMessage == message) {
            if (active) invalidate()
            return
        }
        voiceActive = active; voiceText = text; voiceMessage = message
        invalidate()
    }

    fun setState(s: BarState) {
        if (items === s.items && composing == s.composing) return
        items = s.items; predicting = s.predicting; toolsOverGuesses = false
        composing = s.composing
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (HEIGHT_DP * density).toInt())

    private val cell get() = 44f * density
    private val micSize get() = 40f * density
    private val micArea get() = 48f * density
    private val ink get() = theme?.stripFg ?: palette.textMuted
    private fun row(): List<Tool> = tools.filter { it.more == showMore }

    private var loggedAt = -1

    /** Debug builds say where the strip's fixed parts are on the screen (the three word slots, the grid button, the mic), for tools/e2e/lib.sh. */
    private fun logGeometry() {
        val at = IntArray(2); getLocationOnScreen(at)
        if (at[1] * 10000 + width == loggedAt) return
        loggedAt = at[1] * 10000 + width
        val y = at[1] + height / 2
        val x0 = 4f * density; val cw = (width - micArea - x0) / 3f
        fun x(v: Float) = (at[0] + v).toInt()
        android.util.Log.i(app.wisp.keyboard.Probe.GEOMETRY, "bar y=$y grid=${x(x0 + cell / 2f)} mic=${x(width - micArea / 2f)} s0=${x(x0 + cw / 2f)} s1=${x(x0 + cw * 1.5f)} s2=${x(x0 + cw * 2.5f)}")
    }

    override fun onDraw(c: Canvas) {
        if (app.wisp.keyboard.BuildConfig.DEBUG && isShown) logGeometry()
        val t = theme
        line.color = t?.sep ?: palette.key
        drawMic(c)
        val d = density
        if (voiceActive || voiceMessage != null) { drawTranscript(c); return }
        val words = composing && !toolsOverGuesses && !pasteShown
        val left = if (words && !predicting) 4f * d else 4f * d + cell
        if (!words || predicting) {
            if (pressedSlot == GRID) {
                fill.color = palette.accent; fill.alpha = 38
                c.drawRoundRect(4f * d + 2f * d, height / 2f - 18f * d, 4f * d + cell - 2f * d, height / 2f + 18f * d, 12f * d, 12f * d, fill)
                fill.alpha = 255
            }
            Icons.draw(c, Icons.Icon.GRID, 4f * d + cell / 2f, height / 2f, 20f * d, if (showMore && !words) palette.accent else ink)
            // Subtle divider separating the mode toggle from the shortcuts/suggestions
            c.drawLine(left, height / 2f - 10f * d, left, height / 2f + 10f * d, line)
        }
        val x0 = left; val x1 = width - micArea
        val fm = text.fontMetrics
        val y = height / 2f - (fm.ascent + fm.descent) / 2f
        if (words) {
            val cw = (x1 - x0) / 3f
            for (i in 0 until 3) {
                val it = items.getOrNull(i)?.takeIf { s -> s.text.isNotEmpty() } ?: continue
                text.typeface = Typeface.create(text.typeface, if (i == 1) Typeface.BOLD else Typeface.NORMAL)
                text.color = if (it.highlight) palette.accent else ink
                text.alpha = if (i == 1) 255 else 204
                val label = if (it.quoted) "“${it.text}”" else it.text      // as the word is: a theme's capitals look never turns suggestions into shouting
                c.drawText(ellipsize(label, cw - 12f * d), x0 + i * cw + cw / 2f, y, text)
                if (i > 0) c.drawLine(x0 + i * cw, height / 2f - 10f * d, x0 + i * cw, height / 2f + 10f * d, line)
            }
            text.alpha = 255
            return
        }
        val offer = pasteOffer
        if (offer != null && pasteShown) {
            val box = RectF(x0 + 4f * d, height / 2f - 17f * d, x1 - 6f * d, height / 2f + 17f * d)
            fill.color = palette.key; c.drawRoundRect(box, 17f * d, 17f * d, fill)
            Icons.draw(c, Icons.Icon.CLIPBOARD, box.left + 20f * d, height / 2f, 17f * d, palette.accent)
            Icons.draw(c, Icons.Icon.CLOSE, box.right - 18f * d, height / 2f, 14f * d, ink)
            text.textAlign = Paint.Align.LEFT; text.typeface = Typeface.create(text.typeface, Typeface.NORMAL); text.color = palette.text
            c.drawText(ellipsize(offer.replace('\n', ' '), box.width() - 76f * d), box.left + 36f * d, y, text)
            text.textAlign = Paint.Align.CENTER
            return
        }
        val r = row()
        if (r.isEmpty()) return
        val cw = (x1 - x0) / r.size
        for ((i, tool) in r.withIndex()) {
            val l = x0 + i * cw + 2f * d
            val rr = x0 + (i + 1) * cw - 2f * d
            val cx = x0 + i * cw + cw / 2f
            val active = tool == Tool.INCOGNITO && incognito
            val pressed = pressedSlot == i
            if (pressed || active) {
                fill.color = if (active) palette.accent else ink
                fill.alpha = if (pressed) 42 else 36
                c.drawRoundRect(l, height / 2f - 18f * d, rr, height / 2f + 18f * d, 12f * d, 12f * d, fill)
                fill.alpha = 255
            }
            val col = if (active) palette.accent else if (tool == Tool.REWRITE) 0xFFFFB86B.toInt() else ink
            Icons.draw(c, tool.icon, cx, height / 2f, 20f * d, col)
        }
    }

    /** Wispr Flow-style live reactive waveform while recording, or status text while transcribing/polishing. */
    private fun drawTranscript(c: Canvas) {
        val d = density
        val cy = height / 2f
        val y = cy - (text.fontMetrics.ascent + text.fontMetrics.descent) / 2f
        var x = 14f * d
        if (voiceActive) {
            fill.color = app.wisp.keyboard.style.Brand.RECORDING
            c.drawCircle(x + 3.5f * d, cy, 3.5f * d, fill)
            x += 14f * d
        }
        val isListeningOnly = voiceActive && voiceText.isBlank() && (voiceMessage == null || voiceMessage!!.startsWith("Listening"))
        if (isListeningOnly) {
            // Animate 11 smooth bars reactive to voiceLevel
            val now = SystemClock.uptimeMillis() / 90.0
            val barW = 3f * d
            val gap = 3.5f * d
            val amp = voiceLevel.coerceIn(0.08f, 1f)
            fill.color = palette.accent
            for (i in waveBars.indices) {
                val centerWeight = 1f - kotlin.math.abs(i - waveBars.size / 2f) / (waveBars.size / 2f + 0.5f)
                val wave = (0.35 + 0.65 * kotlin.math.abs(kotlin.math.sin(now + i * 0.55))).toFloat()
                val target = (0.16f + 0.84f * amp * centerWeight * wave).coerceIn(0.14f, 1f)
                waveBars[i] += (target - waveBars[i]) * 0.45f
                val h = (6f + waveBars[i] * 22f) * d
                val bx = x + i * (barW + gap)
                c.drawRoundRect(bx, cy - h / 2f, bx + barW, cy + h / 2f, barW / 2f, barW / 2f, fill)
            }
            x += waveBars.size * (barW + gap) + 10f * d
            text.textAlign = Paint.Align.LEFT
            text.color = ink; text.alpha = 185
            val room = width - micArea - x - 6f * d
            c.drawText(ellipsize("Listening…", room), x, y, text)
            text.alpha = 255; text.textAlign = Paint.Align.CENTER
            postInvalidateOnAnimation()
            return
        }
        val room = width - micArea - x - 8f * d
        text.textAlign = Paint.Align.LEFT
        val message = voiceMessage
        if (voiceText.isBlank() || message != null) {
            text.color = if (message != null && !voiceActive) palette.accent else ink; text.alpha = 210
            c.drawText(ellipsize(message ?: "Listening…", room), x, y, text)
        } else {
            val words = voiceText.trim()
            var from = 0
            while (from < words.length - 1 && text.measureText(words, from, words.length) > room) from++
            val shown = words.substring(from)
            val tent = words.split(' ').takeLast(3).joinToString(" ").length.coerceAtMost(shown.length)
            val solid = shown.substring(0, shown.length - tent)
            text.color = palette.text; text.alpha = 255
            c.drawText(solid, x, y, text)
            text.alpha = 140
            c.drawText(shown.substring(solid.length), x + text.measureText(solid), y, text)
        }
        text.alpha = 255; text.textAlign = Paint.Align.CENTER
    }

    /** The voice button, always there so voice is one tap away: an accent disc with the mic on it (a stop square while listening). */
    private fun drawMic(c: Canvas) {
        val t = theme
        val cx = width - micArea / 2f; val cy = height / 2f
        val acc = if (micEnabled) palette.accent else palette.key
        fill.color = acc
        fill.setShadowLayer(0f, 0f, 0f, 0)
        if (micEnabled && t?.micGlow != null) { fill.setShadowLayer(t.micGlow.blur * density, 0f, 0f, t.micGlow.color); setLayerType(LAYER_TYPE_SOFTWARE, null) }
        if (voiceActive) {
            // A ring that swells and fades while the microphone is open.
            val ph = (SystemClock.uptimeMillis() % 1500) / 1500f
            fill.alpha = ((1f - ph) * 110).toInt(); c.drawCircle(cx, cy, micSize / 2f * (1f + 0.6f * ph), fill); fill.alpha = 255
            postInvalidateOnAnimation()
        }
        c.drawCircle(cx, cy, micSize / 2f, fill)
        fill.clearShadowLayer()
        if (voiceActive) { fill.color = palette.onAccent; c.drawRoundRect(cx - 7f * density, cy - 7f * density, cx + 7f * density, cy + 7f * density, 2.5f * density, 2.5f * density, fill) }
        else Icons.draw(c, Icons.Icon.MIC, cx, cy, 19f * density, if (micEnabled) palette.onAccent else palette.textMuted, strokeWidth = 1.9f)
    }

    private fun ellipsize(s: String, maxWidth: Float): String {
        if (text.measureText(s) <= maxWidth) return s
        var n = s.length
        while (n > 1 && text.measureText(s, 0, n) + text.measureText("…") > maxWidth) n--
        return s.substring(0, n) + "…"
    }

    private fun hitSlot(x: Float): Int {
        if (x >= width - micArea) return if (micEnabled) MIC else NONE
        val words = composing && !toolsOverGuesses && !pasteShown
        val x0 = if (words && !predicting) 4f * density else 4f * density + cell
        if (x < x0) return if (words && !predicting) NONE else GRID
        if (pasteShown) return if (x > width - micArea - 42f * density) PASTE_CLOSE else PASTE
        if (words) {
            val i = ((x - x0) / ((width - micArea - x0) / 3f)).toInt().coerceIn(0, 2)
            return if (items.getOrNull(i)?.text?.isNotEmpty() == true) i else NONE
        }
        val r = row()
        if (r.isEmpty()) return NONE
        return ((x - x0) / ((width - micArea - x0) / r.size)).toInt().coerceIn(0, r.size - 1)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val slop = 18f * density
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                pressedSlot = hitSlot(e.x)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressedSlot != NONE) {
                    val moved = kotlin.math.hypot((e.x - downX).toDouble(), (e.y - downY).toDouble()) > slop
                    if (moved || hitSlot(e.x) != pressedSlot) {
                        pressedSlot = NONE
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                pressedSlot = NONE
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val slot = pressedSlot
                pressedSlot = NONE
                invalidate()
                if (slot == NONE) return true
                val words = composing && !toolsOverGuesses && !pasteShown
                when (slot) {
                    MIC -> listener?.onMic()
                    GRID -> {
                        if (words) { toolsOverGuesses = true; showMore = false }
                        else showMore = !showMore
                        invalidate()
                    }
                    PASTE -> listener?.onPaste()
                    PASTE_CLOSE -> listener?.onPasteDismissed()
                    else -> {
                        if (words) listener?.onSuggestion(slot)
                        else row().getOrNull(slot)?.let { listener?.onTool(it) }
                    }
                }
            }
        }
        return true
    }

    companion object {
        const val HEIGHT_DP = 48f
        private const val NONE = -1
        private const val GRID = -2
        private const val MIC = -3
        private const val PASTE = -4
        private const val PASTE_CLOSE = -5
    }
}
