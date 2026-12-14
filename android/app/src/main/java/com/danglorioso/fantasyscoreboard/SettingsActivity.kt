package com.danglorioso.fantasyscoreboard

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Settings, driven by the remote. Mirrors the Apple TV app's settings, plus Android-only
 * options (widget on/off, position, size, and the league/relay connection).
 *
 * The connection can also be set from a Mac in one command (see android/README.md):
 *   adb shell am start -n com.danglorioso.fantasyscoreboard/.SettingsActivity \
 *     --es leagueId 1234567 --es apiBase https://your-relay.vercel.app --es apiToken TOKEN
 */
class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private val stack = ArrayList<String>().apply { add("main") }
    private var focusIndex = 0
    private val listener: () -> Unit = { if (!editing) refreshStatus() }
    private var statusView: TextView? = null
    private var editing = false
    private var horn: MediaPlayer? = null

    private sealed class Item {
        class Header(val text: String) : Item()
        class Note(val text: String, val color: Int = Color.argb(115, 255, 255, 255)) : Item()
        class Status : Item()
        class Action(val label: String, val value: String = "", val run: () -> Unit) : Item()
        class Toggle(val label: String, val value: Boolean, val detail: String = "", val set: (Boolean) -> Unit) : Item()
        class Choice<T>(val label: String, val options: List<T>, val value: T, val text: (T) -> String, val set: (T) -> Unit) : Item()
        class Link(val label: String, val value: String, val screen: String) : Item()
        class Input(val label: String, val value: String, val hint: String, val numeric: Boolean = false,
                    val maxLength: Int = 0, val secret: Boolean = false, val commit: (String) -> Unit) : Item()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Nicknames.prefs = prefs
        Fonts.load(this)
        applyExtras(intent)
        scroll = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(Color.rgb(16, 19, 26)) }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(56), dp(32), dp(56), dp(48)) }
        scroll.addView(list)
        setContentView(scroll)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        applyExtras(intent)
        render()
    }

    /** Lets the connection be set with `adb shell am start ... --es leagueId ...`. */
    private fun applyExtras(i: Intent?) {
        val x = i?.extras ?: return
        var changed = false
        x.getString("leagueId")?.let { prefs.leagueId = it; changed = true }
        x.getString("apiBase")?.let { prefs.apiBase = it; changed = true }
        x.getString("apiToken")?.let { prefs.apiToken = it; changed = true }
        x.getString("espnS2")?.let { prefs.espnS2 = it; changed = true }
        x.getString("swid")?.let { prefs.swid = it; changed = true }
        if (changed) {
            if (prefs.isConfigured) prefs.demoMode = false
            restartService()
        }
    }

    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private var watched: ScoreTracker? = null
    /** Follows the background service's tracker (it starts a moment after this screen). */
    private val watch = object : Runnable {
        override fun run() {
            val t = OverlayService.tracker
            if (t !== watched) {
                watched?.removeListener(listener)
                t?.onChange(listener)
                watched = t
                if (!editing) refreshStatus()
            }
            ui.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        super.onResume()
        syncService()
        render()
        ui.post(watch)
    }

    override fun onPause() {
        ui.removeCallbacks(watch)
        watched?.removeListener(listener)
        watched = null
        super.onPause()
    }

    override fun onDestroy() { horn?.release(); super.onDestroy() }

    private fun syncService() {
        if (prefs.widgetOn && OverlayService.canDraw(this)) OverlayService.send(this, OverlayService.ACTION_UPDATE)
        else stopService(Intent(this, OverlayService::class.java))
    }
    private fun restartService() {
        if (OverlayService.tracker != null) OverlayService.send(this, OverlayService.ACTION_RESTART) else syncService()
    }
    private fun updateService() { if (OverlayService.tracker != null) OverlayService.send(this, OverlayService.ACTION_UPDATE) }

    // MARK: Screens

    private fun items(screen: String): List<Item> {
        val t = OverlayService.tracker
        val snap = t?.snapshot
        return when (screen) {
            "main" -> buildList {
                add(Item.Status())
                if (!OverlayService.canDraw(this@SettingsActivity)) {
                    add(Item.Note("The widget needs permission to show over other apps. From your Mac, run:\n" +
                        "adb shell appops set $packageName SYSTEM_ALERT_WINDOW allow\nthen reopen this app.", Color.rgb(255, 150, 120)))
                    add(Item.Action("Open permission settings") { openOverlaySettings() })
                }
                add(Item.Header("Scoreboard"))
                add(Item.Toggle("Show scoreboard", prefs.widgetOn) { prefs.widgetOn = it; syncService() })
                add(Item.Choice("Position", listOf("top-right", "top-left", "bottom-right", "bottom-left"), prefs.position,
                    { mapOf("top-right" to "Top right", "top-left" to "Top left", "bottom-right" to "Bottom right", "bottom-left" to "Bottom left")[it] ?: it }) {
                    prefs.position = it; updateService() })
                add(Item.Choice("Size", listOf("small", "medium", "large"), prefs.size, { it.replaceFirstChar { c -> c.uppercase() } }) {
                    prefs.size = it; updateService() })
                add(Item.Header("Alerts"))
                add(Item.Choice("Minimum point change", withValue(Config.pointChangeOptions, prefs.minimumPointChange),
                    prefs.minimumPointChange, ::pointLabel) { prefs.minimumPointChange = it })
                add(Item.Input("Exact minimum", "", "e.g. 0.25", numeric = true) { s ->
                    s.replace(',', '.').trim().toDoubleOrNull()?.takeIf { it > 0 }?.let {
                        prefs.minimumPointChange = maxOf(0.01, (it * 100).roundToInt() / 100.0)
                    }
                })
                add(Item.Choice("Alert delay", withValue(Config.alertDelayOptions, prefs.alertDelaySeconds), prefs.alertDelaySeconds,
                    { if (it == 0) "Off" else "$it seconds" }) { prefs.alertDelaySeconds = it; OverlayService.tracker?.updateDisplaySnapshot() })
                add(Item.Note("Minimum point change: players alert once their points move by at least this much; smaller gains add up until they reach it. " +
                    "Alert delay: holds alerts and the between-alerts scores back so they don't get ahead of the game on TV. Over the air, Off is usually right."))
                add(Item.Header("Sound"))
                add(Item.Choice("Lead change sound", listOf(0f, 0.3f, 0.6f, 1f), prefs.soundVolume,
                    { mapOf(0f to "Off", 0.3f to "Low", 0.6f to "Medium", 1f to "High")[it] ?: "${(it * 100).roundToInt()}%" }) { prefs.soundVolume = it })
                add(Item.Action("Preview sound") { previewHorn() })
                add(Item.Header("Teams & games"))
                add(Item.Link("Fantasy teams", if (prefs.selectedTeamIds.isEmpty()) "All" else "${prefs.selectedTeamIds.size} selected", "teams"))
                add(Item.Link("Team nicknames", nicknameSummary(snap), "nicknames"))
                add(Item.Link("NFL games", gameSummary(snap), "games"))
                add(Item.Header("League"))
                add(Item.Link("League & relay", if (prefs.isConfigured) "League ${prefs.leagueId}" else "Not set up", "league"))
                add(Item.Header("Testing"))
                add(Item.Toggle("Demo mode (fake scores)", prefs.demoMode) {
                    if (!it && !prefs.isConfigured) { stack.add("league"); return@Toggle }
                    prefs.demoMode = it; restartService()
                })
                add(Item.Action("Send test alert") { OverlayService.send(this@SettingsActivity, OverlayService.ACTION_TEST); moveTaskToBack(true) })
                add(Item.Action("Refresh now") { OverlayService.send(this@SettingsActivity, OverlayService.ACTION_REFRESH) })
                add(Item.Note("The widget floats over Live TV and other apps. Use the remote as usual; come back here from Apps to change settings."))
            }
            "teams" -> buildList {
                add(Item.Header("Fantasy teams"))
                add(Item.Action((if (prefs.selectedTeamIds.isEmpty()) "✓ " else "") + "All teams") { prefs.selectedTeamIds = emptySet() })
                snap?.allTeams?.forEach { team ->
                    add(Item.Toggle(team.name, team.id in prefs.selectedTeamIds, Nicknames.label(team)) {
                        val s = prefs.selectedTeamIds.toMutableSet(); if (!s.add(team.id)) s.remove(team.id); prefs.selectedTeamIds = s
                    })
                }
                if (snap == null) add(Item.Note("Teams appear once the scoreboard has loaded your league."))
                add(Item.Note("Only alert for these teams. Nothing selected = all teams."))
            }
            "nicknames" -> buildList {
                add(Item.Header("Team nicknames"))
                snap?.allTeams?.forEach { team ->
                    add(Item.Input(team.name, prefs.nickname(team.name), "ESPN: ${team.abbrev}", maxLength = Nicknames.maxLength) {
                        prefs.setNickname(team.name, it); OverlayService.tracker?.updateDisplaySnapshot()
                    })
                }
                if (snap == null) add(Item.Note("Teams appear once the scoreboard has loaded your league."))
                add(Item.Note("Up to ${Nicknames.maxLength} characters. Leave blank to use ESPN's abbreviation."))
            }
            "games" -> buildList {
                add(Item.Header("NFL games this week"))
                add(Item.Action((if (prefs.selectedGameIds.isEmpty()) "✓ " else "") + "All games") { prefs.selectedGameIds = emptySet() })
                snap?.games?.forEach { g ->
                    add(Item.Toggle(g.name, g.id in prefs.selectedGameIds, g.detail) {
                        val s = prefs.selectedGameIds.toMutableSet(); if (!s.add(g.id)) s.remove(g.id); prefs.selectedGameIds = s
                    })
                }
                add(Item.Note("Only alert for players in these games. Nothing selected = all games."))
            }
            "league" -> buildList {
                add(Item.Header("League & relay"))
                add(Item.Input("League ID", prefs.leagueId, "from your league's URL", numeric = true) { prefs.leagueId = it; restartService() })
                add(Item.Input("Relay address", prefs.apiBase, "https://your-relay.vercel.app") { prefs.apiBase = it; restartService() })
                add(Item.Input("Relay token", prefs.apiToken, "the TOKEN on your relay", secret = true) { prefs.apiToken = it; restartService() })
                add(Item.Note("Or, without a relay, ESPN's cookies (only used when the relay address is empty):"))
                add(Item.Input("espn_s2", prefs.espnS2, "long cookie value", secret = true) { prefs.espnS2 = it; restartService() })
                add(Item.Input("SWID", prefs.swid, "{XXXXXXXX-...}", secret = true) { prefs.swid = it; restartService() })
                add(Item.Note("Typing these with the remote is slow. From your Mac, one adb command can fill them in; see android/README.md."))
            }
            else -> emptyList()
        }
    }

    private fun pointLabel(v: Double): String {
        val r = (v * 100).roundToInt() / 100.0
        val num = if (r == r.toLong().toDouble()) r.toLong().toString() else r.toString()
        val unit = if (r == 1.0) "point" else "points"
        return when {
            r < 0.015 -> "$num $unit (any change)"
            r == 6.0 -> "$num $unit (touchdowns)"
            else -> "$num $unit"
        }
    }
    private fun <T : Comparable<T>> withValue(options: List<T>, v: T): List<T> =
        if (options.contains(v)) options else (options + v).sorted()
    private fun nicknameSummary(snap: LeagueSnapshot?): String {
        val teams = snap?.allTeams ?: return "—"
        val n = teams.count { Nicknames.nickname(it.name) != null }
        return if (n == 0) "None" else "$n of ${teams.size}"
    }
    private fun gameSummary(snap: LeagueSnapshot?): String {
        val n = (snap?.games ?: emptyList()).count { it.id in prefs.selectedGameIds }
        return if (n == 0) "All" else "$n selected"
    }

    private fun statusText(): String {
        val t = OverlayService.tracker
        val lines = ArrayList<String>()
        if (t == null) lines.add(if (prefs.widgetOn) "Starting…" else "Scoreboard is off")
        else {
            lines.add(t.statusLine())
            t.errorMessage?.let { lines.add(it) }
        }
        if (!prefs.isConfigured) lines.add("League not set up yet: showing demo data.")
        return lines.joinToString("\n")
    }
    private fun refreshStatus() { statusView?.text = statusText() }

    // MARK: Rendering

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).roundToInt()
    private fun tv(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = true) = TextView(this).apply {
        text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setTextColor(color)
        typeface = if (bold) Fonts.w800 else Fonts.w700
    }

    private var rows: List<Pair<Item, View>> = emptyList()

    private fun render() {
        list.removeAllViews()
        statusView = null
        val screen = stack.last()
        list.addView(tv(if (screen == "main") "Fantasy Scoreboard" else "‹ Settings", 26f).apply {
            typeface = Fonts.w900; setPadding(0, 0, 0, dp(12))
        })
        val built = ArrayList<Pair<Item, View>>()
        for (item in items(screen)) {
            val v = viewFor(item)
            list.addView(v)
            built.add(item to v)
        }
        rows = built
        val focusables = built.filter { it.second.isFocusable }
        if (focusables.isNotEmpty()) {
            val target = focusables[focusIndex.coerceIn(0, focusables.size - 1)].second
            target.post { target.requestFocus() }
        }
    }

    private fun viewFor(item: Item): View = when (item) {
        is Item.Status -> tv(statusText(), 15f, Color.argb(190, 255, 255, 255), bold = false).also {
            statusView = it; it.setPadding(dp(8), 0, dp(8), dp(8))
        }
        is Item.Header -> tv(item.text.uppercase(), 13f, Color.argb(115, 255, 255, 255)).apply {
            letterSpacing = 0.08f; setPadding(dp(8), dp(18), dp(8), dp(6))
        }
        is Item.Note -> tv(item.text, 13f, item.color, bold = false).apply { setPadding(dp(8), dp(6), dp(8), dp(4)) }
        is Item.Action -> row(item.label, item.value)
        is Item.Toggle -> row(item.label + (if (item.detail.isNotEmpty()) "  " else ""), if (item.value) "On" else "Off", item.detail,
            valueColor = if (item.value) Color.rgb(60, 200, 90) else null)
        is Item.Choice<*> -> row(item.label, "‹ " + choiceText(item) + " ›")
        is Item.Link -> row(item.label, item.value + "  ›")
        is Item.Input -> row(item.label, if (item.value.isEmpty()) item.hint else if (item.secret) "•".repeat(minOf(12, item.value.length)) else item.value,
            dim = item.value.isEmpty())
    }

    @Suppress("UNCHECKED_CAST")
    private fun choiceText(c: Item.Choice<*>): String = (c as Item.Choice<Any?>).text(c.value)

    private fun row(label: String, value: String, detail: String = "", dim: Boolean = false, valueColor: Int? = null): View {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(46)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            isFocusable = true
            isClickable = true
        }
        val l = tv(label, 18f)
        val d = tv(detail, 18f, Color.argb(128, 255, 255, 255), bold = false)
        val v = tv(value, 17f, valueColor ?: Color.argb(if (dim) 100 else 180, 255, 255, 255), bold = false).apply { gravity = Gravity.END }
        l.isSingleLine = true; d.isSingleLine = true; v.isSingleLine = true
        r.addView(l, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        r.addView(d, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val bg = GradientDrawable().apply { cornerRadius = dp(12).toFloat() }
        r.background = bg
        r.setOnFocusChangeListener { _, has ->
            bg.setColor(if (has) Color.WHITE else Color.TRANSPARENT)
            val c = if (has) Color.rgb(16, 19, 26) else Color.WHITE
            l.setTextColor(c)
            d.setTextColor(if (has) Color.argb(140, 16, 19, 26) else Color.argb(128, 255, 255, 255))
            v.setTextColor(if (has) Color.argb(200, 16, 19, 26) else (valueColor ?: Color.argb(if (dim) 100 else 180, 255, 255, 255)))
            if (has) focusIndex = rows.filter { it.second.isFocusable }.indexOfFirst { it.second === r }.coerceAtLeast(0)
        }
        r.setOnClickListener { activate(r) }
        r.setOnKeyListener { _, code, ev ->
            if (ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> change(r, -1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> change(r, 1)
                else -> false
            }
        }
        return r
    }

    private fun itemFor(v: View) = rows.firstOrNull { it.second === v }?.first

    @Suppress("UNCHECKED_CAST")
    private fun change(v: View, dir: Int): Boolean {
        when (val item = itemFor(v)) {
            is Item.Choice<*> -> {
                val c = item as Item.Choice<Any?>
                var idx = c.options.indexOf(c.value)
                if (idx < 0) idx = c.options.indexOfFirst { o -> o is Number && c.value is Number && abs(o.toDouble() - (c.value as Number).toDouble()) < 1e-4 }
                c.set(c.options[(idx + dir + c.options.size) % c.options.size])
            }
            is Item.Toggle -> item.set(!item.value)
            else -> return false
        }
        render()
        return true
    }

    private fun activate(v: View) {
        when (val item = itemFor(v)) {
            is Item.Choice<*>, is Item.Toggle -> { change(v, 1); return }
            is Item.Link -> { stack.add(item.screen); focusIndex = 0 }
            is Item.Action -> item.run()
            is Item.Input -> { edit(v, item); return }
            else -> return
        }
        render()
    }

    /** Text entry with the TV's on-screen keyboard. */
    private fun edit(v: View, item: Item.Input) {
        val row = v as LinearLayout
        val field = EditText(this).apply {
            setText(item.value)
            hint = item.hint
            setSingleLine(true)
            setTextColor(Color.rgb(16, 19, 26))
            setHintTextColor(Color.argb(120, 16, 19, 26))
            inputType = if (item.numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL else InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
            if (item.maxLength > 0) filters = arrayOf(android.text.InputFilter.LengthFilter(item.maxLength))
            minWidth = dp(320)
        }
        row.removeViewAt(2)
        row.addView(field)
        editing = true
        fun finish(save: Boolean) {
            if (!editing) return
            editing = false
            if (save) item.commit(field.text.toString())
            render()
        }
        field.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) { finish(true); true } else false
        }
        field.setOnKeyListener { _, code, ev ->
            if (ev.action == KeyEvent.ACTION_UP && code == KeyEvent.KEYCODE_BACK) { finish(false); true } else false
        }
        field.requestFocus()
        field.post {
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (stack.size > 1) { stack.removeAt(stack.size - 1); focusIndex = 0; render() }
        else super.onBackPressed()
    }

    private fun openOverlaySettings() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            statusView?.text = "This TV doesn't have that settings screen. Use the adb command above."
        }
    }

    private fun previewHorn() {
        val vol = prefs.soundVolume
        if (vol <= 0f) return
        horn?.release()
        horn = MediaPlayer.create(this, R.raw.lead_change_air_horn)?.apply { setVolume(vol, vol); start() }
    }
}
