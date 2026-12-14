package com.danglorioso.fantasyscoreboard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.media.MediaPlayer
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import kotlin.math.roundToInt

/**
 * Keeps the tracker running in the background and floats the widget over whatever is on
 * screen (Live TV, or any other app) with the "display over other apps" permission.
 */
class OverlayService : Service() {
    companion object {
        const val ACTION_UPDATE = "com.danglorioso.fantasyscoreboard.UPDATE"
        const val ACTION_RESTART = "com.danglorioso.fantasyscoreboard.RESTART"
        const val ACTION_TEST = "com.danglorioso.fantasyscoreboard.TEST"
        const val ACTION_REFRESH = "com.danglorioso.fantasyscoreboard.REFRESH"
        /** The running tracker, so Settings can show status and team lists. */
        var tracker: ScoreTracker? = null
            private set

        fun canDraw(context: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context)

        fun send(context: Context, action: String) {
            val i = Intent(context, OverlayService::class.java).setAction(action)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }
    }

    private lateinit var prefs: Prefs
    private var view: WidgetView? = null
    private var player: MediaPlayer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        Nicknames.prefs = prefs
        goForeground()
        val t = ScoreTracker(prefs)
        tracker = t
        t.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        when (intent?.action) {
            ACTION_RESTART -> tracker?.restart()
            ACTION_TEST -> tracker?.sendTestAlert()
            ACTION_REFRESH -> tracker?.refreshNow()
        }
        updateWindow()
        return START_STICKY
    }

    override fun onDestroy() {
        removeWindow()
        tracker?.shutdown()
        tracker = null
        player?.release()
        super.onDestroy()
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("widget", "Scoreboard widget", NotificationManager.IMPORTANCE_MIN))
            Notification.Builder(this, "widget")
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val n = builder.setContentTitle("Fantasy Scoreboard").setContentText("Scoreboard is running")
            .setSmallIcon(android.R.drawable.star_on).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
    }

    private fun params(): WindowManager.LayoutParams {
        val dm = resources.displayMetrics
        val screenW = maxOf(dm.widthPixels, dm.heightPixels)
        val screenH = minOf(dm.widthPixels, dm.heightPixels)
        val w = (screenW * (Config.widgetWidths[prefs.size] ?: 0.355f)).roundToInt()
        val h = (w * Config.designHeight / Config.designWidth).roundToInt()
        val margin = (screenH * Config.widgetMargin).roundToInt()
        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                   else WindowManager.LayoutParams.TYPE_PHONE
        // Not focusable or touchable: the remote keeps controlling Live TV underneath.
        val p = WindowManager.LayoutParams(w, h, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT)
        val pos = prefs.position
        p.gravity = (if (pos.startsWith("top")) Gravity.TOP else Gravity.BOTTOM) or
            (if (pos.endsWith("right")) Gravity.END else Gravity.START)
        p.x = margin
        p.y = margin
        p.title = "Fantasy Scoreboard"
        return p
    }

    private fun updateWindow() {
        if (!prefs.widgetOn || !canDraw(this)) { removeWindow(); return }
        val wm = getSystemService(WindowManager::class.java)
        val v = view
        if (v == null) {
            val nv = WidgetView(this, tracker!!, prefs)
            nv.onLeadChange = { playHorn() }
            try {
                wm.addView(nv, params())
                view = nv
            } catch (e: Exception) {
                // Permission missing or revoked: Settings shows how to fix it.
            }
        } else {
            wm.updateViewLayout(v, params())
            v.invalidate()
        }
    }

    private fun removeWindow() {
        view?.let { try { getSystemService(WindowManager::class.java).removeView(it) } catch (_: Exception) { } }
        view = null
    }

    private fun playHorn() {
        val vol = prefs.soundVolume
        if (vol <= 0f) return
        try {
            player?.release()
            player = MediaPlayer.create(this, R.raw.lead_change_air_horn)?.apply {
                setVolume(vol, vol)
                setOnCompletionListener { it.release(); if (player === it) player = null }
                start()
            }
        } catch (_: Exception) { }
    }
}

/** Starts the widget again after the TV restarts (if it was on). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Prefs(context).widgetOn && OverlayService.canDraw(context)) {
            OverlayService.send(context, OverlayService.ACTION_UPDATE)
        }
    }
}
