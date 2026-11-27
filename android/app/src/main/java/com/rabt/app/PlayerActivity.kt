package com.rabt.app

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.MediaController
import android.widget.TextView
import android.widget.VideoView

/** Streams a laptop media file straight from the laptop (HTTP range requests, so seeking works). */
class PlayerActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val cfg = Cfg(this)
        val path = intent.getStringExtra("path") ?: return finish()
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val vv = VideoView(this)
        root.addView(vv, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        val msg = TextView(this).apply { setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER; text = "Loading..." }
        root.addView(msg, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        setContentView(root)
        val mc = MediaController(this); mc.setAnchorView(vv); vv.setMediaController(mc)
        vv.setOnPreparedListener { msg.visibility = View.GONE; it.start() }
        vv.setOnErrorListener { _, _, _ -> msg.visibility = View.VISIBLE
            msg.text = "This phone can't play this file format.\nTry downloading it instead."; true }
        vv.setVideoURI(Uri.parse(Net.fileUrl(cfg, path)))
    }
}
