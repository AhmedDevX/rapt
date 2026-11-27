package com.rabt.app

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import org.json.JSONObject

/** Invisible helper. Opened from the share sheet (sends the shared text) or the quick-settings tile
 *  (reads the phone clipboard; Android only allows that while an app window has focus). */
class ClipSendActivity : Activity() {
    private var done = false
    private var shared: String? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (intent?.action == Intent.ACTION_SEND) shared = intent.getStringExtra(Intent.EXTRA_TEXT)
        if (!Cfg(this).paired) { Toast.makeText(this, "Rabt: pair with your laptop first", Toast.LENGTH_LONG).show(); finish() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        val text = shared ?: run {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        }
        if (text.isNullOrEmpty()) { Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show(); finish(); return }
        val app = applicationContext
        Net.cmd.execute {
            val msg = try { Net.call(Cfg(app), "POST", "/api/clip", JSONObject().put("text", text).toString()); Cfg(app).lastSent = text; "Sent to laptop" }
            catch (e: Exception) { "Laptop not reachable" }
            runOnUiThread { Toast.makeText(app, msg, Toast.LENGTH_SHORT).show(); finish() }
        }
    }
}
