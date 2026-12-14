package com.danglorioso.fantasyscoreboard

import android.content.Context
import android.content.SharedPreferences

/** App settings. Mirrors FantasyOverlay/Config.swift. */
object Config {
    const val season = 2026

    // Polling
    const val pollSeconds = 10.0
    const val demoPollSeconds = 6.0
    const val metaRefreshSeconds = 300.0
    const val clockRefreshSeconds = 30.0
    val backoffSeconds = listOf(30.0, 60.0)

    // Alerts
    const val minimumPointChange = 0.5
    val pointChangeOptions = listOf(0.01, 0.05, 0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9,
        1.0, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0)
    const val alertOnLeadChange = true
    const val defaultSoundVolume = 0.6f
    val alertDelayOptions = listOf(0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 60, 75, 90, 105, 120)
    const val idleColumns = 4
    const val idlePageSeconds = 8.0
    const val burstSeconds = 2.5
    const val leadBurstSeconds = 4.0
    const val slideSeconds = 0.45
    const val detailSeconds = 8.0
    const val fadeOutSeconds = 0.3
    fun alertSeconds(isLeadChange: Boolean) =
        (if (isLeadChange) leadBurstSeconds else burstSeconds) + slideSeconds + detailSeconds + fadeOutSeconds

    /** The widget is drawn at 960x240 (the Apple TV's PiP video size) and scaled to fit. */
    const val designWidth = 960f
    const val designHeight = 240f
    /** Widget width as a share of the screen width, per size setting. */
    val widgetWidths = mapOf("small" to 0.29f, "medium" to 0.355f, "large" to 0.43f)
    /** Gap from the screen edge, as a share of screen height. */
    const val widgetMargin = 0.045f
}

/** Everything saved on this TV, including the league/relay details. */
class Prefs(context: Context) {
    val sp: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var leagueId: String
        get() = sp.getString("leagueId", "") ?: ""
        set(v) = sp.edit().putString("leagueId", v.trim()).apply()
    /** Your relay (tizen/server). Recommended: keeps the cookies off the TV. */
    var apiBase: String
        get() = (sp.getString("apiBase", "") ?: "").trimEnd('/')
        set(v) = sp.edit().putString("apiBase", v.trim()).apply()
    var apiToken: String
        get() = sp.getString("apiToken", "") ?: ""
        set(v) = sp.edit().putString("apiToken", v.trim()).apply()
    /** Or: talk to ESPN directly with your cookies. */
    var espnS2: String
        get() = sp.getString("espnS2", "") ?: ""
        set(v) = sp.edit().putString("espnS2", v.trim()).apply()
    var swid: String
        get() = sp.getString("swid", "") ?: ""
        set(v) = sp.edit().putString("swid", v.trim()).apply()

    val isConfigured: Boolean
        get() = leagueId.isNotEmpty() && leagueId.all { it.isDigit() } &&
            (apiBase.isNotEmpty() || (espnS2.isNotEmpty() && swid.isNotEmpty()))

    var widgetOn: Boolean
        get() = sp.getBoolean("widgetOn", true)
        set(v) = sp.edit().putBoolean("widgetOn", v).apply()
    var position: String
        get() = sp.getString("position", "top-right") ?: "top-right"
        set(v) = sp.edit().putString("position", v).apply()
    var size: String
        get() = sp.getString("size", "medium") ?: "medium"
        set(v) = sp.edit().putString("size", v).apply()

    var minimumPointChange: Double
        get() = roundTo(sp.getFloat("minimumPointChange", Config.minimumPointChange.toFloat()).toDouble(), 2)
        set(v) = sp.edit().putFloat("minimumPointChange", v.toFloat()).apply()
    var soundVolume: Float
        get() = sp.getFloat("soundVolume", Config.defaultSoundVolume)
        set(v) = sp.edit().putFloat("soundVolume", v).apply()
    var alertDelaySeconds: Int
        get() = sp.getInt("alertDelaySeconds", 0)
        set(v) = sp.edit().putInt("alertDelaySeconds", v).apply()
    var demoMode: Boolean
        get() = if (isConfigured) sp.getBoolean("demoMode", false) else true
        set(v) = sp.edit().putBoolean("demoMode", v).apply()

    private fun prefix() = if (demoMode) "demo." else "live."
    var selectedTeamIds: Set<Int>
        get() = (sp.getStringSet(prefix() + "teams", emptySet()) ?: emptySet()).mapNotNull { it.toIntOrNull() }.toSet()
        set(v) = sp.edit().putStringSet(prefix() + "teams", v.map { it.toString() }.toSet()).apply()
    var selectedGameIds: Set<String>
        get() = sp.getStringSet(prefix() + "games", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet(prefix() + "games", v).apply()

    fun nickname(teamName: String): String = sp.getString("nickname.$teamName", "") ?: ""
    fun setNickname(teamName: String, value: String) {
        val v = value.take(Nicknames.maxLength)
        sp.edit().apply { if (v.isBlank()) remove("nickname.$teamName") else putString("nickname.$teamName", v) }.apply()
    }
}
