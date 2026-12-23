package com.danglorioso.fantasyscoreboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewOutlineProvider
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Player photos, loaded in the background so they're ready before anyone scores. */
object Headshots {
    private val cache = ConcurrentHashMap<String, Bitmap>()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val pool = Executors.newFixedThreadPool(2)

    fun get(url: String?): Bitmap? = url?.let { cache[it] }

    fun prefetch(urls: List<String>) {
        for (u in urls) {
            if (cache.containsKey(u) || !pending.add(u)) continue
            pool.execute {
                try {
                    val c = URL(u).openConnection() as HttpURLConnection
                    c.connectTimeout = 10000; c.readTimeout = 10000
                    val opts = BitmapFactory.Options().apply { inSampleSize = 2 }   // ~175 px: plenty for a 160 px circle
                    val bmp = c.inputStream.use { BitmapFactory.decodeStream(it, null, opts) }
                    c.disconnect()
                    if (bmp != null) cache[u] = bmp
                } catch (_: Exception) {
                    pending.remove(u)   // try again next poll
                }
            }
        }
    }
}

object Fonts {
    lateinit var w700: Typeface
    lateinit var w800: Typeface
    lateinit var w900: Typeface
    fun load(context: Context) {
        if (::w900.isInitialized) return
        w700 = Typeface.createFromAsset(context.assets, "fonts/nunito_700.ttf")
        w800 = Typeface.createFromAsset(context.assets, "fonts/nunito_800.ttf")
        w900 = Typeface.createFromAsset(context.assets, "fonts/nunito_900.ttf")
    }
}

/**
 * The floating scoreboard widget. Mirrors FantasyOverlay/ScoreboardView.swift and the alert
 * animation timeline in PiPController.swift. Drawn at 960x240 and scaled to the view's size.
 */
class WidgetView(context: Context, private val tracker: ScoreTracker, private val prefs: Prefs) : View(context) {
    private companion object {
        const val W = 960f
        const val H = 240f
        val GROUND = rgb(11, 13, 18)
        val GREEN = rgb(51, 184, 77)
        val RED = rgb(219, 56, 56)
        val UP_GREEN = rgb(115, 235, 102)
        val DOWN_RED = rgb(255, 107, 107)
        val LEAD_TEXT = rgb(255, 179, 71)
        val GOLD = rgb(245, 184, 61)
        const val WHITE = -0x1
        fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        fun withAlpha(c: Int, a: Float) = ((a * 255).roundToInt().coerceIn(0, 255) shl 24) or (c and 0xFFFFFF)
    }

    private val main = Handler(Looper.getMainLooper())
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val emoji = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()
    private val glowScore = ellipseGlow(0.32f * W, H / 2, 0.45f * W, 0.45f * H)
    private val glowLead = ellipseGlow(W / 2, H / 2, 0.5f * W, 0.5f * H)

    private var alertEvent: ScoreEvent? = null
    private var alertStart = 0L
    private var lastSoundFor = -1L
    var onLeadChange: (() -> Unit)? = null

    private val listener: () -> Unit = { sync() }
    private val idleTick = object : Runnable {
        override fun run() { invalidate(); main.postDelayed(this, 1000) }
    }

    init {
        Fonts.load(context)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, view.height * 22f / 240f)
            }
        }
        clipToOutline = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        tracker.onChange(listener)
        main.post(idleTick)
        sync()
    }

    override fun onDetachedFromWindow() {
        tracker.removeListener(listener)
        main.removeCallbacks(idleTick)
        super.onDetachedFromWindow()
    }

    private fun sync() {
        val e = tracker.currentEvent
        if (e != null && e.id != alertEvent?.id) {
            alertEvent = e
            alertStart = System.currentTimeMillis()
            if (e.kind == EventKind.LEAD_CHANGE && lastSoundFor != e.id) { lastSoundFor = e.id; onLeadChange?.invoke() }
        }
        invalidate()
    }

    // MARK: Drawing

    override fun onDraw(canvas: Canvas) {
        val s = width / W
        canvas.save()
        canvas.scale(s, s)
        fill.shader = null
        fill.color = GROUND
        canvas.drawRect(0f, 0f, W, H, fill)

        val e = alertEvent
        var drewAlert = false
        if (e != null) {
            val t = (System.currentTimeMillis() - alertStart) / 1000.0
            val st = timeline(e, t)
            val current = tracker.currentEvent
            if (st.finished && (current == null || current.id != e.id)) {
                alertEvent = null
            } else {
                drawAlert(canvas, e, st)
                drewAlert = true
                if (!st.finished) postInvalidateOnAnimation()
            }
        }
        if (!drewAlert) drawIdle(canvas)
        canvas.restore()
    }

    // MARK: Idle: one column per matchup

    private fun drawIdle(canvas: Canvas) {
        val shown = tracker.displaySnapshot ?: tracker.snapshot
        val matchups = shown?.matchups ?: emptyList()
        if (matchups.isEmpty()) { drawQuiet(canvas); return }
        val per = Config.idleColumns
        val pages = max(1, ceil(matchups.size / per.toDouble()).toInt())
        val page = if (pages > 1) ((System.currentTimeMillis() / 1000.0 / Config.idlePageSeconds).toLong() % pages).toInt() else 0
        val items = matchups.drop(page * per).take(per)
        val colW = (W - (items.size - 1)) / items.size
        items.forEachIndexed { i, m ->
            val x0 = i * (colW + 1)
            drawColumn(canvas, m, x0, colW)
            if (i < items.size - 1) {
                fill.color = withAlpha(WHITE, 0.08f)
                canvas.drawRect(x0 + colW, 0f, x0 + colW + 1, H, fill)
            }
        }
    }

    private fun drawQuiet(canvas: Canvas) {
        val msg = tracker.recent.firstOrNull() ?: tracker.errorMessage ?: tracker.statusLine()
        emoji.textSize = 56f
        emoji.alpha = 77
        val ballW = emoji.measureText("🏈")
        val size = fitSize(msg, 760f - ballW, 28f, 0.6f, Fonts.w700)
        text.typeface = Fonts.w700; text.textSize = size
        val total = ballW + 18 + min(text.measureText(msg), 760f - ballW)
        var x = (W - total) / 2
        drawCentered(canvas, "🏈", x + ballW / 2, H / 2, emoji)
        x += ballW + 18
        textLeft(canvas, msg, x, H / 2, size, Fonts.w700, withAlpha(WHITE, 0.3f), 760f - ballW)
    }

    private fun drawColumn(canvas: Canvas, m: MatchupScore, x0: Float, colW: Float) {
        val a = m.home; val b = m.away; val pa = m.homeWinProbability
        var winner: TeamScore? = null
        if (b != null && pa != null) {
            when (percentInt(pa)) { 100 -> winner = a; 0 -> winner = b }
        }
        // Bright = the team ESPN favors; before a probability (or at exactly 50%) fall back
        // to points; a tie leaves both bright.
        val fav = m.favorite ?: m.leaderId
        fun leading(t: TeamScore, o: TeamScore?): Boolean {
            winner?.let { return it.id == t.id }
            if (o == null || fav == null) return true
            return fav == t.id
        }
        val left = x0 + 16; val right = x0 + colW - 16
        val top = (H - 158) / 2
        drawTeamRow(canvas, a, left, right, top, leading(a, b), winner != null)
        val midY = top + 62 + 17
        if (b != null && winner != null) {
            // "✓ LABEL WINS" badge in the winner's color
            val label = "${Nicknames.label(winner)} WINS"
            val maxW = right - left - 28 - 22
            val size = fitSize(label, maxW, 17f, 0.6f, Fonts.w900)
            text.typeface = Fonts.w900; text.textSize = size
            val w = min(text.measureText(label), maxW) + 22 + 28
            rect.set((left + right - w) / 2, midY - 13, (left + right + w) / 2, midY + 13)
            fill.color = TeamColors.color(winner.id)
            canvas.drawRoundRect(rect, 13f, 13f, fill)
            stroke(canvas, rect, 13f, 1.5f, withAlpha(WHITE, 0.35f))
            checkmark(canvas, rect.left + 14, midY, 14f)
            textLeft(canvas, label, rect.left + 14 + 22, midY, size, Fonts.w900, WHITE, maxW)
            drawTeamRow(canvas, b, left, right, top + 96, leading(b, a), true)
        } else if (b != null) {
            val has = pa != null
            textCenter(canvas, if (has) "${percentInt(pa!!)}%" else "–", left + 20, midY, 16f, Fonts.w800, withAlpha(WHITE, 0.85f))
            textCenter(canvas, if (has) "${100 - percentInt(pa!!)}%" else "–", right - 20, midY, 16f, Fonts.w800, withAlpha(WHITE, 0.85f))
            val bl = left + 46; val br = right - 46
            rect.set(bl, midY - 5, br, midY + 5)
            if (has) {
                fill.color = TeamColors.color(b.id)
                canvas.drawRoundRect(rect, 5f, 5f, fill)
                canvas.save()
                canvas.clipRect(bl, midY - 5, bl + (br - bl) * clamp01(pa!!).toFloat(), midY + 5)
                fill.color = TeamColors.color(a.id)
                canvas.drawRoundRect(rect, 5f, 5f, fill)
                canvas.restore()
            } else {
                fill.color = withAlpha(WHITE, 0.12f)
                canvas.drawRoundRect(rect, 5f, 5f, fill)
            }
            drawTeamRow(canvas, b, left, right, top + 96, leading(b, a), false)
        } else {
            textCenter(canvas, "BYE", (left + right) / 2, top + 62 + 48, 22f, Fonts.w800, withAlpha(WHITE, 0.5f))
        }
    }

    private fun drawTeamRow(canvas: Canvas, t: TeamScore, left: Float, right: Float, top: Float, isLeading: Boolean, decided: Boolean) {
        val alpha = if (isLeading) 1f else if (decided) 0.45f else 0.72f
        val cy = top + 31
        fill.color = withAlpha(TeamColors.color(t.id), alpha)
        rect.set(left, top, left + 8, top + 62)
        canvas.drawRoundRect(rect, 4f, 4f, fill)
        // The score never shrinks; the nickname does.
        val score = fmt1(t.points)
        text.typeface = Fonts.w900; text.textSize = 36f
        val sw = text.measureText(score)
        textRight(canvas, score, right, cy, 36f, Fonts.w900, withAlpha(WHITE, alpha))
        val lx = left + 18
        textLeft(canvas, Nicknames.label(t), lx, cy, 28f, Fonts.w900, withAlpha(WHITE, alpha), right - sw - 6 - lx, 0.5f)
    }

    // MARK: Alerts

    private class Stage(val intro: Float, val morph: Float, val settle: Float, val exit: Float, val pulse: Float, val finished: Boolean)

    /** Works out where the alert is at `t` seconds in, like buildAlertTimeline in PiPController.swift. */
    private fun timeline(e: ScoreEvent, t: Double): Stage {
        val lead = e.kind == EventKind.LEAD_CHANGE
        val intro = 7.0 / 30
        val burstEnd = max(intro + 0.3, if (lead) Config.leadBurstSeconds else Config.burstSeconds)
        val slideEnd = burstEnd + Config.slideSeconds
        val settleEnd = slideEnd + 0.6
        val full = Config.alertSeconds(lead)
        val fadeStart = full - Config.fadeOutSeconds
        return when {
            t < intro -> Stage((t / intro).toFloat(), 0f, 0f, 0f, 0f, false)
            t < burstEnd -> Stage(1f, 0f, 0f, 0f, if (lead) sin((t - intro) * 2 * PI * 1.6).toFloat() else 0f, false)
            t < slideEnd -> Stage(1f, ((t - burstEnd) / Config.slideSeconds).toFloat(), 0f, 0f, 0f, false)
            t < settleEnd -> Stage(1f, 1f, ((t - slideEnd) / 0.6).toFloat(), 0f, 0f, false)
            t < fadeStart -> Stage(1f, 1f, 1f, 0f, 0f, false)
            else -> Stage(1f, 1f, 1f, clamp01((t - fadeStart) / Config.fadeOutSeconds).toFloat(), 0f, t >= full)
        }
    }

    private fun easeInOut(x: Float): Float { val t = x.coerceIn(0f, 1f); return if (t < 0.5f) 4 * t * t * t else 1 - (-2 * t + 2).pow(3) / 2 }
    private fun easeOutBack(x: Float): Float {
        val t = x.coerceIn(0f, 1f); val c1 = 1.70158f; val c3 = c1 + 1
        return 1 + c3 * (t - 1).pow(3) + c1 * (t - 1).pow(2)
    }

    private fun drawAlert(canvas: Canvas, e: ScoreEvent, st: Stage) {
        val alpha = min(1f, st.intro * 3) * (1 - st.exit)
        if (alpha <= 0.01f) return
        val layer = canvas.saveLayerAlpha(0f, 0f, W, H, (alpha * 255).roundToInt())
        val m = easeInOut(st.morph)
        if (m > 0f) {
            canvas.save(); canvas.translate((1 - m) * W, 0f)
            drawDetails(canvas, e, easeInOut(st.settle))
            canvas.restore()
        }
        if (m < 1f) {
            canvas.save(); canvas.translate(-m * W, 0f)
            drawBurst(canvas, e, st)
            canvas.restore()
        }
        canvas.restoreToCount(layer)
    }

    private fun ellipseGlow(cx: Float, cy: Float, rx: Float, ry: Float): RadialGradient {
        val g = RadialGradient(0f, 0f, 1f, withAlpha(WHITE, 0.34f), 0, Shader.TileMode.CLAMP)
        g.setLocalMatrix(Matrix().apply { setScale(rx, ry); postTranslate(cx, cy) })
        return g
    }

    private fun drawBurst(canvas: Canvas, e: ScoreEvent, st: Stage) {
        val lead = e.kind == EventKind.LEAD_CHANGE
        val flash = if (lead) max(0f, st.pulse) else 0f
        fill.color = if (lead) rgb((242 + 13 * flash).roundToInt(), (140 + 70 * flash).roundToInt(), (26 + 90 * flash).roundToInt())
                     else if (e.totalDelta >= 0) GREEN else RED
        canvas.drawRect(0f, 0f, W, H, fill)
        fill.shader = if (lead) glowLead else glowScore
        fill.alpha = (255 * (if (lead) (0.34f + 0.2f * flash) / 0.34f else 1f)).roundToInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, W, H, fill)
        fill.shader = null; fill.alpha = 255
        val grow = 0.3f + 0.7f * easeOutBack(st.intro)

        if (!lead) {
            val c = e.changes.first()
            val inL = 120f; val inR = W - 172
            canvas.save()
            canvas.scale(grow, grow, (inL + inR) / 2, H / 2)
            val leftW = inR - inL - 160 - 16
            val lcx = inL + leftW / 2
            val big = displaySigned(c.delta)
            text.setShadowLayer(12f, 0f, 3f, withAlpha(0, 0.25f))
            if (c.play != null) {
                textCenter(canvas, big, lcx, 83.5f, fitSize(big, leftW, 146f, 0.5f, Fonts.w900), Fonts.w900, WHITE)
                text.clearShadowLayer()
                val ps = fitSize(c.play, leftW - 32, if (c.play.length > 16) 24f else 28f, 0.6f, Fonts.w800, 2.6f)
                text.typeface = Fonts.w800; text.textSize = ps; text.letterSpacing = 2.6f / ps
                val pw = text.measureText(c.play) + 32
                rect.set(lcx - pw / 2, 181.5f - ps / 2 - 7, lcx + pw / 2, 181.5f + ps / 2 + 7)
                fill.color = withAlpha(0, 0.36f)
                canvas.drawRoundRect(rect, rect.height() / 2, rect.height() / 2, fill)
                drawCentered(canvas, c.play, lcx, 181.5f, text.apply { color = WHITE })
                text.letterSpacing = 0f
            } else {
                textCenter(canvas, big, lcx, H / 2, fitSize(big, leftW, 170f, 0.5f, Fonts.w900), Fonts.w900, WHITE)
            }
            val hx = inR - 80
            drawHeadshot(canvas, c.player, hx, 94f, 80f)
            val name = c.player.shortName
            text.setShadowLayer(8f, 0f, 2f, withAlpha(0, 0.25f))
            textCenter(canvas, name, hx, 203f, fitSize(name, 160f, min(42f, 180f / max(1f, name.length * 0.58f)), 0.5f, Fonts.w900), Fonts.w900, WHITE)
            text.clearShadowLayer()
            canvas.restore()
        } else {
            val maxW = W - 60
            // Team name pill
            val ps = fitSize(e.team.name, maxW - 48, 46f, 0.5f, Fonts.w900)
            text.typeface = Fonts.w900; text.textSize = ps
            val pw = min(text.measureText(e.team.name), maxW - 48) + 48
            canvas.save()
            canvas.scale(grow, grow, W / 2, 63f)
            rect.set(W / 2 - pw / 2, 63f - ps * 0.6f - 6, W / 2 + pw / 2, 63f + ps * 0.6f + 6)
            fill.color = TeamColors.argb(0.42f, 150 / 255f, 62 / 255f, 0f)
            canvas.drawRoundRect(rect, rect.height() / 2, rect.height() / 2, fill)
            stroke(canvas, rect, rect.height() / 2, 2f, withAlpha(WHITE, 0.35f))
            textCenter(canvas, e.team.name, W / 2, 63f, ps, Fonts.w900, WHITE, maxW - 48)
            canvas.restore()
            // LEAD CHANGE, pulsing
            canvas.save()
            val pulse = grow * (1 + 0.06f * flash)
            canvas.scale(pulse, pulse, W / 2, 155.5f)
            text.setShadowLayer(12f, 0f, 3f, withAlpha(0, 0.25f))
            textCenter(canvas, "LEAD CHANGE", W / 2, 155.5f, fitSize("LEAD CHANGE", maxW, 104f, 0.5f, Fonts.w900), Fonts.w900, WHITE)
            text.clearShadowLayer()
            canvas.restore()
        }
    }

    /** The player's ESPN photo in a white ring, or a silhouette until it has loaded. */
    private fun drawHeadshot(canvas: Canvas, p: Player, cx: Float, cy: Float, r: Float) {
        fill.color = withAlpha(0, 0.3f)
        canvas.drawCircle(cx, cy + 4, r + 6, fill)
        fill.color = WHITE
        canvas.drawCircle(cx, cy, r + 6, fill)
        fill.color = TeamColors.argb(1f, 0.25f, 0.25f, 0.25f)
        canvas.drawCircle(cx, cy, r, fill)
        val bmp = Headshots.get(p.headshotURL)
        if (bmp != null) {
            val shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val scale = max(2 * r / bmp.width, 2 * r / bmp.height)
            shader.setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                postTranslate(cx - bmp.width * scale / 2, cy - bmp.height * scale / 2)
            })
            fill.shader = shader
            canvas.drawCircle(cx, cy, r, fill)
            fill.shader = null
        } else {
            fill.color = withAlpha(WHITE, 0.75f)
            val u = r * 0.56f * 2 / 24
            canvas.drawCircle(cx, cy - r * 0.56f + 7 * u, 5 * u, fill)
            path.reset()
            val bx = cx - 12 * u; val by = cy - r * 0.56f
            path.moveTo(bx + 2 * u, by + 23 * u)
            path.cubicTo(bx + 2 * u, by + 17.5f * u, bx + 6.5f * u, by + 14 * u, bx + 12 * u, by + 14 * u)
            path.cubicTo(bx + 17.5f * u, by + 14 * u, bx + 22 * u, by + 17.5f * u, bx + 22 * u, by + 23 * u)
            path.close()
            canvas.drawPath(path, fill)
        }
    }

    private fun drawScoreRow(canvas: Canvas, t: TeamScore, top: Float, highlighted: Boolean) {
        fill.color = if (highlighted) TeamColors.color(t.id, 0.30f) else withAlpha(WHITE, 0.05f)
        canvas.drawRect(0f, top, 380f, top + 120, fill)
        fill.color = TeamColors.color(t.id)
        canvas.drawRect(0f, top, 14f, top + 120, fill)
        val color = if (highlighted) WHITE else withAlpha(WHITE, 0.85f)
        val score = fmt1(t.points)
        text.typeface = Fonts.w900; text.textSize = 68f
        val sw = text.measureText(score)
        textRight(canvas, score, 360f, top + 60, 68f, Fonts.w900, color)
        textLeft(canvas, Nicknames.label(t), 32f, top + 60, 44f, Fonts.w900, color, 360f - sw - 8 - 32, 0.45f)
    }

    private fun drawDetails(canvas: Canvas, e: ScoreEvent, settle: Float) {
        val lead = e.kind == EventKind.LEAD_CHANGE
        drawScoreRow(canvas, e.team, 0f, true)
        e.opponent?.let { drawScoreRow(canvas, it, 120f, false) }
        if (lead) {
            fill.shader = LinearGradient(380f, 0f, W, 0f, withAlpha(GOLD, 0.30f), withAlpha(GOLD, 0.10f), Shader.TileMode.CLAMP)
            canvas.drawRect(380f, 0f, W, H, fill)
            fill.shader = null
            fill.color = GOLD
            canvas.drawRect(380f, H - 6, W, H, fill)
        }
        val x = 412f; val maxW = W - 28 - x
        val hasWin = e.winProbability != null
        val rows = ArrayList<Float>()
        rows.add(30f); rows.add(2f)
        if (!lead) { rows.add(62f); rows.add(54f) } else { rows.add(62f); if (e.opponent != null) rows.add(46f) }
        if (hasWin) { rows.add(8f); rows.add(30f) }
        var y = (H - rows.sum()) / 2

        textLeft(canvas, e.team.name.uppercase(), x, y + 15, 22f, Fonts.w800, TeamColors.light(e.team.id), maxW, 0.6f, 1.8f)
        y += 32
        if (!lead) {
            val c = e.changes.first()
            textLeft(canvas, c.player.shortName, x, y + 31, 54f, Fonts.w900, WHITE, maxW, 0.5f)
            y += 62
            // "+6.0  → 18.4 pts", shrunk together if needed
            val delta = displaySigned(c.delta)
            val total = "→ ${fmt1(c.player.points)} pts"
            text.typeface = Fonts.w900; text.textSize = 46f
            val dw = text.measureText(delta)
            text.typeface = Fonts.w800; text.textSize = 30f
            val tw = text.measureText(total)
            val k = min(1f, maxW / (dw + 12 + tw)).coerceAtLeast(0.6f)
            textLeft(canvas, delta, x, y + 27, 46f * k, Fonts.w900, if (c.delta >= 0) UP_GREEN else DOWN_RED)
            textLeft(canvas, total, x + (dw + 12) * k, y + 29, 30f * k, Fonts.w800, withAlpha(WHITE, 0.75f))
            y += 54
        } else {
            textLeft(canvas, "LEADS", x, y + 31, 54f, Fonts.w900, LEAD_TEXT)
            y += 62
            e.opponent?.let {
                textLeft(canvas, it.name, x, y + 23, 32f, Fonts.w800, withAlpha(WHITE, 0.9f), maxW, 0.5f)
                y += 46
            }
        }
        if (hasWin) {
            y += 8
            val now = e.winProbability!!
            val before = e.previousWinProbability ?: now
            val shown = before + (now - before) * settle
            val delta = ((now - before) * 100).roundToInt()
            val cy = y + 15
            var cx = x
            textLeft(canvas, "WIN", cx, cy, 20f, Fonts.w800, withAlpha(WHITE, 0.75f))
            text.typeface = Fonts.w800; text.textSize = 20f
            cx += text.measureText("WIN") + 12
            val pct = "${(shown * 100).roundToInt()}%"
            textLeft(canvas, pct, cx, cy, 30f, Fonts.w900, WHITE)
            text.typeface = Fonts.w900; text.textSize = 30f
            cx += max(62f, text.measureText(pct)) + 12
            if (delta != 0) {
                val color = withAlpha(if (delta > 0) UP_GREEN else DOWN_RED, settle)
                triangle(canvas, cx + 8, cy, 14f, delta > 0, color)
                textLeft(canvas, "${kotlin.math.abs(delta)}", cx + 18, cy, 22f, Fonts.w800, color)
                text.typeface = Fonts.w800; text.textSize = 22f
                cx += 18 + text.measureText("${kotlin.math.abs(delta)}") + 12
            }
            val tr = W - 28
            if (tr - cx > 20) {
                rect.set(cx, cy - 7, tr, cy + 7)
                fill.color = withAlpha(WHITE, 0.18f)
                canvas.drawRoundRect(rect, 7f, 7f, fill)
                rect.set(cx, cy - 7, cx + max(14f, (tr - cx) * clamp01(shown).toFloat()), cy + 7)
                fill.color = TeamColors.color(e.team.id)
                canvas.drawRoundRect(rect, 7f, 7f, fill)
            }
        }
    }

    // MARK: Text helpers (sizes in 960x240 units; y = vertical center)

    /** Shrinks a font size until the text fits (SwiftUI's minimumScaleFactor). */
    private fun fitSize(s: String, maxW: Float, size: Float, minScale: Float, tf: Typeface, spacing: Float = 0f): Float {
        text.typeface = tf; text.textSize = size; text.letterSpacing = if (spacing > 0) spacing / size else 0f
        val w = text.measureText(s)
        text.letterSpacing = 0f
        return if (w <= maxW || w <= 0f) size else max(size * minScale, size * maxW / w)
    }

    private fun drawCentered(canvas: Canvas, s: String, cx: Float, cy: Float, p: Paint) {
        val fm = p.fontMetrics
        p.textAlign = Paint.Align.CENTER
        canvas.drawText(s, cx, cy - (fm.ascent + fm.descent) / 2, p)
        p.textAlign = Paint.Align.LEFT
    }

    private fun textCenter(canvas: Canvas, s: String, cx: Float, cy: Float, size: Float, tf: Typeface, color: Int, maxW: Float = 0f) {
        text.typeface = tf; text.color = color
        text.textSize = if (maxW > 0) fitSize(s, maxW, size, 0.5f, tf) else size
        drawCentered(canvas, s, cx, cy, text)
    }

    private fun textRight(canvas: Canvas, s: String, right: Float, cy: Float, size: Float, tf: Typeface, color: Int) {
        text.typeface = tf; text.textSize = size; text.color = color
        val fm = text.fontMetrics
        text.textAlign = Paint.Align.RIGHT
        canvas.drawText(s, right, cy - (fm.ascent + fm.descent) / 2, text)
        text.textAlign = Paint.Align.LEFT
    }

    /** Left-aligned text, shrunk to fit maxW (down to minScale), then cut off with "…" if still too wide. */
    private fun textLeft(canvas: Canvas, s: String, x: Float, cy: Float, size: Float, tf: Typeface, color: Int,
                         maxW: Float = 0f, minScale: Float = 1f, spacing: Float = 0f) {
        var str = s
        val sz = if (maxW > 0) fitSize(s, maxW, size, minScale, tf, spacing) else size
        text.typeface = tf; text.textSize = sz; text.color = color
        text.letterSpacing = if (spacing > 0) spacing / sz else 0f
        if (maxW > 0 && text.measureText(str) > maxW) {
            while (str.length > 1 && text.measureText("$str…") > maxW) str = str.dropLast(1)
            str = "$str…"
        }
        val fm = text.fontMetrics
        canvas.drawText(str, x, cy - (fm.ascent + fm.descent) / 2, text)
        text.letterSpacing = 0f
    }

    private fun stroke(canvas: Canvas, r: RectF, radius: Float, width: Float, color: Int) {
        fill.style = Paint.Style.STROKE; fill.strokeWidth = width; fill.color = color
        val inset = RectF(r.left + width / 2, r.top + width / 2, r.right - width / 2, r.bottom - width / 2)
        canvas.drawRoundRect(inset, radius, radius, fill)
        fill.style = Paint.Style.FILL
    }

    private fun checkmark(canvas: Canvas, x: Float, cy: Float, size: Float) {
        fill.style = Paint.Style.STROKE; fill.strokeWidth = size * 0.22f; fill.color = WHITE
        fill.strokeCap = Paint.Cap.ROUND; fill.strokeJoin = Paint.Join.ROUND
        path.reset()
        path.moveTo(x, cy)
        path.lineTo(x + size * 0.35f, cy + size * 0.35f)
        path.lineTo(x + size, cy - size * 0.4f)
        canvas.drawPath(path, fill)
        fill.style = Paint.Style.FILL; fill.strokeCap = Paint.Cap.BUTT
    }

    private fun triangle(canvas: Canvas, cx: Float, cy: Float, size: Float, up: Boolean, color: Int) {
        fill.color = color
        path.reset()
        val h = size * 0.8f
        if (up) { path.moveTo(cx, cy - h / 2); path.lineTo(cx + size / 2, cy + h / 2); path.lineTo(cx - size / 2, cy + h / 2) }
        else { path.moveTo(cx, cy + h / 2); path.lineTo(cx + size / 2, cy - h / 2); path.lineTo(cx - size / 2, cy - h / 2) }
        path.close()
        canvas.drawPath(path, fill)
    }
}
