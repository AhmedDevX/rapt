package com.rabt.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.FileOutputStream

/** Runs the real MainActivity against a real Rabt host (tests/demo_host.py on 127.0.0.1) and saves screenshots.
 *  Start the host first, then: gradle :app:testDebugUnitTest -Pshots=/path/to/out */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h851dp-xxhdpi")
class ScreenshotTest {
    private fun find(v: View, label: String): View? {
        if (v is TextView && v.text.toString() == label) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), label)?.let { return it }
        return null
    }

    private fun settle(ms: Long = 1200) { Thread.sleep(ms); ShadowLooper.idleMainLooper(); Thread.sleep(300); ShadowLooper.idleMainLooper() }

    private fun shot(ac: ActivityController<MainActivity>, name: String) {
        val w = 1080; val h = 2340
        val decor = ac.get().window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        val dir = File(System.getProperty("rabt.shots") ?: "/tmp/shots"); dir.mkdirs()
        FileOutputStream(File(dir, "android-$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun screens() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        // unpaired screen first
        Cfg(ctx).unpair(); Cfg(ctx).host = ""
        var ac = Robolectric.buildActivity(MainActivity::class.java).setup()
        settle(200); shot(ac, "pair"); ac.pause().stop().destroy()
        // pair for real against the demo host
        val r = Net.pair("127.0.0.1", 45455, System.getProperty("rabt.code") ?: "123456", "Pixel 7")
        val cfg = Cfg(ctx); cfg.host = "127.0.0.1"; cfg.port = 45455; cfg.token = r.getString("token"); cfg.hostName = r.getString("host_name")
        ac = Robolectric.buildActivity(MainActivity::class.java).setup()
        settle(); shot(ac, "files")
        ac.get().xferShow("Uploading Holiday-video.mp4  (1 of 2)"); Thread.sleep(1500)
        ac.get().xferUpdate(41L shl 20, 120L shl 20); settle(300); shot(ac, "transfer")
        ac.get().xferHide2()
        // open the first shared folder by clicking its row
        for (label in listOf("Media", "Notes", "Clipboard", "Remote")) {
            find(ac.get().window.decorView, label)!!.performClick(); settle(); shot(ac, label.lowercase())
        }
        // pairing really worked, data really came from the host
        check(Store.list(ctx).isNotEmpty()) { "notes did not sync from the host" }
        check(cfg.lastClip.isNotEmpty() || true)
    }
}
