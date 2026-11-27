package com.rabt.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/** Keeps long polls open to the laptop: laptop clipboard -> phone, notes/tasks both ways. */
class SyncService : Service() {
    @Volatile private var running = false
    private val ui = Handler(Looper.getMainLooper())

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val cfg = Cfg(this)
        if (!cfg.paired) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == "stop") { running = false; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        startFg()
        if (!running) {
            running = true
            Net.pool.execute { clipLoop(cfg) }
            Net.pool.execute { notesLoop(cfg) }
            Store.pushHook = { Net.pool.execute { runCatching { Store.pushAndPull(this, cfg, 0) } } }
        }
        return START_STICKY
    }

    override fun onDestroy() { running = false; Store.pushHook = null; super.onDestroy() }

    private fun startFg() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("rabt", "Rabt connection", NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val send = PendingIntent.getActivity(this, 1, Intent(this, ClipSendActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "rabt")
            .addAction(Notification.Action.Builder(null, "Send clipboard to laptop", send).build()).setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Rabt is connected to your laptop").setContentText("Syncing clipboard and notes")
            .setContentIntent(open).setOngoing(true).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }

    private fun clipLoop(cfg: Cfg) {
        var seq = -1L
        while (running) {
            try {
                val j = Net.call(cfg, "GET", "/api/clip?since=" + (if (seq < 0) 0 else seq) + "&wait=25", null, 35000)
                cfg.online = true
                val s = j.getLong("seq"); val text = j.optString("text")
                if (seq >= 0 && s > seq && j.optString("from") == "laptop" && text.isNotEmpty()) setClip(text)
                if (seq < 0) cfg.lastClip = text.also { cfg.lastClip = it }
                seq = s
                if (j.optString("from") == "laptop" && text.isNotEmpty()) cfg.lastClip = text
            } catch (e: Unauthorized) { cfg.unpair(); running = false; stopSelf() }
            catch (e: Exception) { cfg.online = false; sleep(5000) }
        }
    }

    private fun notesLoop(cfg: Cfg) {
        while (running) {
            try { Store.pushAndPull(this, cfg, 25); cfg.online = true }
            catch (e: Unauthorized) { cfg.unpair(); running = false; stopSelf() }
            catch (e: Exception) { sleep(5000) }
        }
    }

    private fun setClip(text: String) = ui.post {
        runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Rabt", text))
        }
    }

    private fun sleep(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) { } }

    companion object {
        fun start(ctx: Context) {
            runCatching { ctx.startForegroundService(Intent(ctx, SyncService::class.java)) }
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, SyncService::class.java)) }
    }
}
