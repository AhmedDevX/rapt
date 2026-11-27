package com.rabt.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var cfg: Cfg
    private lateinit var content: FrameLayout
    private lateinit var tabs: LinearLayout
    private lateinit var status: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var tab = "files"
    private var dir = ""
    private var pickDir = ""
    private var mediaQuery = ""
    private var clipMsg = ""
    private var sender: RcSender? = null
    var fullAccess = false
    private lateinit var xferCard: LinearLayout
    private lateinit var xferTitle: TextView
    private lateinit var xferInfo: TextView
    private lateinit var xferTrack: LinearLayout
    private lateinit var xferFill: View
    private var xferStart = 0L; private var xferLast = 0L

    private fun fmtTime(sec: Long): String = if (sec >= 3600) String.format("%d:%02d:%02d", sec / 3600, sec % 3600 / 60, sec % 60) else String.format("%d:%02d", sec / 60, sec % 60)

    /** Progress card. label like "Uploading movie.mp4 (2 of 3)"; doneBefore = bytes of earlier files in a batch. */
    internal fun xferShow(label: String) { xferStart = System.currentTimeMillis(); xferLast = 0; runOnUiThread { xferTitle.text = label; xferInfo.text = "Starting..."; setFrac(0.0); xferCard.visibility = View.VISIBLE } }
    internal fun xferUpdate(done: Long, total: Long, batchDone: Long = 0, batchTotal: Long = 0) {
        val now = System.currentTimeMillis()
        if (now - xferLast < 150 && done < total) return
        xferLast = now
        val d = batchDone + done; val t = if (batchTotal > 0) batchTotal else total
        val secs = (now - xferStart) / 1000.0
        val rate = if (secs > 0.5) d / secs else 0.0
        val frac = if (t > 0) (d.toDouble() / t).coerceIn(0.0, 1.0) else 0.0
        val left = if (rate > 0 && t > d) ((t - d) / rate).toLong() else 0L
        runOnUiThread {
            setFrac(frac)
            xferInfo.text = if (t > 0) String.format("%d%%  -  %s of %s  -  %s/s  -  %s left", (frac * 100).toInt(), size(d), size(t), size(rate.toLong()), if (rate > 0) fmtTime(left) else "...")
                            else size(d) + " so far"
        }
    }
    private fun setFrac(f: Double) {
        (xferFill.layoutParams as LinearLayout.LayoutParams).weight = f.toFloat()
        (xferTrack.getChildAt(1).layoutParams as LinearLayout.LayoutParams).weight = (1.0 - f).toFloat().coerceAtLeast(0.0001f)
        xferTrack.requestLayout()
    }
    internal fun xferHide2() = xferHide()
    private fun xferHide(msg: String? = null) = runOnUiThread { if (msg != null) { xferInfo.text = msg; setFrac(1.0); xferCard.postDelayed({ xferCard.visibility = View.GONE }, 2500) } else xferCard.visibility = View.GONE }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        cfg = Cfg(this)
        window.statusBarColor = C.BG1; window.navigationBarColor = C.BG2
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = appBackground(); clipChildren = false }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(18), dp(16), dp(6)) }
        top.addView(text("ربط", 24f, C.ACC, true))
        top.addView(text("  Rabt", 20f, C.FG, true), LinearLayout.LayoutParams(0, -2, 1f))
        status = chip("", C.MUTED); status.setOnClickListener { laptopDialog() }
        top.addView(status)
        root.addView(top)
        content = FrameLayout(this).apply { clipChildren = false }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        xferCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = glass(22, 0x3AFFFFFF.toInt(), C.ACC); setPadding(dp(16), dp(12), dp(16), dp(12)); visibility = View.GONE }
        xferTitle = text("", 14f, C.FG, true); xferInfo = text("", 12f, C.MUTED)
        xferTrack = LinearLayout(this).apply { background = glass(8, 0x33FFFFFF, 0); orientation = LinearLayout.HORIZONTAL }
        xferFill = View(this).apply { background = glass(8, C.ACC, 0) }
        xferTrack.addView(xferFill, LinearLayout.LayoutParams(0, -1, 0f)); xferTrack.addView(View(this), LinearLayout.LayoutParams(0, -1, 1f))
        xferCard.addView(xferTitle); xferCard.addView(xferTrack, LinearLayout.LayoutParams(-1, dp(8)).apply { setMargins(0, dp(8), 0, dp(6)) }); xferCard.addView(xferInfo)
        root.addView(xferCard, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(14), dp(4), dp(14), 0) })
        tabs = LinearLayout(this).apply { background = glass(30, 0x2EFFFFFF, C.EDGE); setPadding(dp(6), dp(6), dp(6), dp(6)); gravity = Gravity.CENTER }
        root.addView(tabs, LinearLayout.LayoutParams(-1, dp(62)).apply { setMargins(dp(14), dp(4), dp(14), dp(14)) })
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        Store.onChange = { ui.post { if (tab == "notes") render() } }
        build()
    }

    override fun onResume() {
        super.onResume()
        if (cfg.paired) { SyncService.start(this); Net.pool.execute { runCatching { Store.pushAndPull(this, cfg, 0) } } }
        ui.post(statusTick)
    }

    override fun onPause() { super.onPause(); ui.removeCallbacks(statusTick); stopSender() }

    /** Android only lets an app read the clipboard while it has focus, so this is the earliest automatic moment. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && cfg.paired && cfg.autoSend) autoSendClipboard()
    }

    private fun readClip(): String? {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return runCatching { cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() }.getOrNull()
    }

    private fun autoSendClipboard() {
        val t = readClip() ?: return
        if (t.isEmpty() || t == cfg.lastSent || t == cfg.lastClip) return
        sendClip(t, auto = true)
    }

    private val statusTick = object : Runnable {
        override fun run() {
            if (cfg.paired) {
                status.text = (if (cfg.online) "●  " else "○  ") + cfg.hostName
                status.setTextColor(if (cfg.online) C.OK else C.BAD)
            } else status.text = ""
            ui.postDelayed(this, 2000)
        }
    }

    private fun build() {
        tabs.removeAllViews()
        if (!cfg.paired) { tabs.visibility = View.GONE; renderPair(); return }
        tabs.visibility = View.VISIBLE
        listOf("files" to "Files", "media" to "Media", "notes" to "Notes", "clip" to "Clipboard", "remote" to "Remote").forEach { (k, label) ->
            val sel = k == tab
            val t = text(label, 12.5f, if (sel) C.ON_ACC else C.MUTED, sel).apply { gravity = Gravity.CENTER }
            if (sel) {
                t.background = glowPill()
                t.elevation = dp(8).toFloat()
                if (Build.VERSION.SDK_INT >= 28) { t.outlineSpotShadowColor = C.ACC; t.outlineAmbientShadowColor = C.ACC }
            }
            t.setOnClickListener { tab = k; build() }
            tabs.addView(t, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        render()
    }

    private fun render() {
        stopSender()
        content.removeAllViews()
        when (tab) {
            "files" -> renderFiles(); "media" -> renderMedia(); "notes" -> renderNotes()
            "clip" -> renderClip(); "remote" -> renderRemote()
        }
    }

    private fun toast(s: String) = runOnUiThread { Toast.makeText(this, s, Toast.LENGTH_SHORT).show() }

    private fun fail(e: Exception) {
        if (e is Unauthorized) { cfg.unpair(); SyncService.stop(this); runOnUiThread { build() }; toast("Pairing was removed on the laptop") }
        else toast("Laptop not reachable: " + (e.message ?: ""))
    }

    private fun listView() = ListView(this).apply {
        divider = android.graphics.drawable.ColorDrawable(0); dividerHeight = dp(8)
        clipToPadding = false; setPadding(dp(14), dp(4), dp(14), dp(10)); selector = android.graphics.drawable.ColorDrawable(0)
        overScrollMode = View.OVER_SCROLL_NEVER
    }

    private fun glassRow(title: String, sub: String = "", icon: String = "", dim: Boolean = false): View = card(14).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        if (icon.isNotEmpty()) addView(text(icon, 20f, C.ACC, true).apply { setPadding(0, 0, dp(14), 0) })
        val c = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        c.addView(text(title, 16f, if (dim) C.MUTED else C.FG, true).apply { maxLines = 2 })
        if (sub.isNotEmpty()) c.addView(text(sub, 12.5f, C.MUTED).apply { maxLines = 2 })
        addView(c, LinearLayout.LayoutParams(0, -2, 1f))
    }

    // ---------------------------------------------------------------- pairing
    private fun renderPair() {
        content.removeAllViews()
        val c = col(18)
        c.addView(text("Add your laptop", 26f, C.FG, true))
        c.addView(text("Open Rabt on the laptop and read the 6-digit code. Both devices must be on the same Wi-Fi.", 14f, C.MUTED).apply { setPadding(0, dp(6), 0, dp(16)) })
        val card = card(18)
        val list = col(0)
        val ip = input("Laptop address, e.g. 192.168.1.20", cfg.host)
        val code = input("6-digit code").apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; textSize = 24f; letterSpacing = 0.3f }
        val msg = text("", 13f, C.BAD)
        fun doPair(host: String, port: Int) {
            val cd = code.text.toString().trim()
            if (host.isEmpty() || cd.length != 6) { msg.setTextColor(C.BAD); msg.text = "Enter the laptop address and the 6-digit code"; return }
            msg.setTextColor(C.MUTED); msg.text = "Pairing..."
            Net.pool.execute {
                try {
                    val r = Net.pair(host, port, cd, Build.MODEL ?: "Phone")
                    cfg.host = host; cfg.port = port; cfg.token = r.getString("token"); cfg.hostName = r.optString("host_name", host); cfg.rev = 0
                    runOnUiThread { tab = "files"; build(); SyncService.start(this) }
                } catch (e: Exception) { runOnUiThread { msg.setTextColor(C.BAD); msg.text = e.message ?: "Could not connect" } }
            }
        }
        card.addView(btn("Find laptops on this Wi-Fi", true) {
            list.removeAllViews(); list.addView(text("Searching...", 14f, C.MUTED))
            Net.pool.execute {
                val found = Net.discover()
                runOnUiThread {
                    list.removeAllViews()
                    if (found.isEmpty()) list.addView(text("None found. Type the laptop address below.", 14f, C.MUTED))
                    found.forEach { f -> list.addView(btn(f.name + "  (" + f.ip + ")") { ip.setText(f.ip) }) }
                }
            }
        })
        card.addView(list)
        card.addView(ip, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        card.addView(code, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        card.addView(btn("Pair", true) { doPair(ip.text.toString().trim(), 45455) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        card.addView(msg)
        c.addView(card)
        content.addView(ScrollView(this).apply { addView(c); clipChildren = false })
    }

    private fun laptopDialog() {
        if (!cfg.paired) return
        AlertDialog.Builder(this).setTitle(cfg.hostName).setMessage(cfg.host + ":" + cfg.port + (if (cfg.online) "\nConnected" else "\nNot reachable right now"))
            .setPositiveButton("Close", null)
            .setNegativeButton("Unpair") { _, _ -> cfg.unpair(); SyncService.stop(this); build() }.show()
    }

    // ---------------------------------------------------------------- files
    private fun renderFiles() {
        val c = col(0)
        val head = col(14).apply { setPadding(dp(14), dp(4), dp(14), 0) }
        val path = text(if (dir.isEmpty()) "Shared folders" else dir, 13f, C.MUTED).apply { setPadding(dp(6), dp(4), 0, dp(6)) }
        head.addView(row(btn("◀  Up") { dir = dir.substringBeforeLast('/', ""); render() },
            btn("Upload here", true) { if (dir.isEmpty()) toast("Open a folder first") else { pickDir = dir; pickFiles() } }))
        head.addView(path)
        c.addView(head)
        val lv = listView()
        c.addView(lv, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(c)
        val entries = ArrayList<JSONObject>()
        val ad = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, ArrayList()) {
            override fun getView(p: Int, v: View?, g: ViewGroup): View {
                val e = entries[p]; val d = e.getBoolean("dir")
                return glassRow(e.getString("name"), if (d) "Folder" else size(e.getLong("size")), if (d) "▣" else "▤")
            }
        }
        lv.adapter = ad
        val my = dir
        Net.pool.execute {
            try {
                val r = Net.call(cfg, "GET", if (my.isEmpty()) "/api/fs/roots" else "/api/fs/list?path=" + Net.enc(my))
                val a = r.getJSONArray(if (my.isEmpty()) "roots" else "entries")
                runOnUiThread {
                    if (my != dir) return@runOnUiThread
                    fullAccess = r.optBoolean("full", fullAccess)
                    entries.clear(); ad.clear()
                    for (i in 0 until a.length()) { entries.add(a.getJSONObject(i)); ad.add(a.getJSONObject(i).getString("name")) }
                    path.text = (if (my.isEmpty()) (if (fullAccess) "Whole laptop" else "Shared folders") else my) +
                        (if (a.length() == 0) (if (my.isEmpty()) "\nNo folder shared yet. Add one in Rabt on the laptop." else "   (empty)") else "")
                }
            } catch (e: Exception) { fail(e) }
        }
        lv.setOnItemClickListener { _, _, p, _ ->
            val e = entries[p]; val name = e.getString("name")
            val full = if (dir.isEmpty()) name else "$dir/$name"
            if (e.getBoolean("dir")) { dir = full; render() }
            else AlertDialog.Builder(this).setTitle(name).setItems(arrayOf("Download to phone", "Play / open")) { _, w ->
                if (w == 0) downloadFile(full, name) else startActivity(Intent(this, PlayerActivity::class.java).putExtra("path", full))
            }.show()
        }
    }

    private fun size(n: Long): String = when {
        n >= 1 shl 30 -> String.format("%.1f GB", n / 1073741824.0)
        n >= 1 shl 20 -> String.format("%.1f MB", n / 1048576.0)
        n >= 1024 -> (n / 1024).toString() + " KB"
        else -> "$n B"
    }

    private fun downloadFile(path: String, name: String) {
        xferShow("Downloading $name")
        val app = applicationContext
        Net.pool.execute {
            try { val where = Net.download(app, cfg, path, name) { d, t -> xferUpdate(d, t) }; xferHide("Done. Saved to $where"); toast("Saved to $where") }
            catch (e: Exception) { xferHide(); fail(e) }
        }
    }

    private fun pickFiles() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 7)
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != 7 || res != RESULT_OK || data == null) return
        val uris = ArrayList<android.net.Uri>()
        data.clipData?.let { for (i in 0 until it.itemCount) uris.add(it.getItemAt(i).uri) } ?: data.data?.let { uris.add(it) }
        val target = pickDir; val app = applicationContext
        val sizes = uris.map { Net.displayName(app, it).second.coerceAtLeast(0L) }
        val grand = sizes.sum()
        xferShow("Uploading " + uris.size + " file(s)")
        Net.pool.execute {
            try {
                var before = 0L
                uris.forEachIndexed { idx, u ->
                    val b = before
                    runOnUiThread { xferTitle.text = "Uploading " + Net.displayName(app, u).first + (if (uris.size > 1) "  (" + (idx + 1) + " of " + uris.size + ")" else "") }
                    Net.upload(app, cfg, target, u) { d, t -> xferUpdate(d, t, b, if (grand > 0) grand else 0) }
                    before += sizes[idx]
                }
                xferHide("Done. Uploaded " + uris.size + " file(s)"); toast("Uploaded " + uris.size + " file(s)"); runOnUiThread { if (tab == "files") render() }
            }
            catch (e: Exception) { xferHide(); fail(e) }
        }
    }

    // ---------------------------------------------------------------- media
    private fun renderMedia() {
        val c = col(0)
        val q = input("Search videos and music", mediaQuery)
        c.addView(row(q, btn("Search", true) { mediaQuery = q.text.toString(); render() }, weights = false).apply {
            setPadding(dp(14), dp(4), dp(14), 0); (q.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f }
        })
        val lv = listView()
        c.addView(lv, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(c)
        val items = ArrayList<JSONObject>()
        val ad = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, ArrayList()) {
            override fun getView(p: Int, v: View?, g: ViewGroup): View {
                val e = items[p]
                return glassRow(e.getString("name"), size(e.getLong("size")), if (e.optBoolean("audio")) "♪" else "▶")
            }
        }
        lv.adapter = ad
        val my = mediaQuery
        Net.pool.execute {
            try {
                val a = Net.call(cfg, "GET", "/api/media?q=" + Net.enc(my), null, 30000).getJSONArray("items")
                runOnUiThread {
                    items.clear(); ad.clear()
                    for (i in 0 until a.length()) { items.add(a.getJSONObject(i)); ad.add("x") }
                    if (a.length() == 0) toast("No media found in the shared folders")
                }
            } catch (e: Exception) { fail(e) }
        }
        lv.setOnItemClickListener { _, _, p, _ -> startActivity(Intent(this, PlayerActivity::class.java).putExtra("path", items[p].getString("path"))) }
    }

    // ---------------------------------------------------------------- notes
    private fun renderNotes() {
        val c = col(0)
        c.addView(row(btn("+ Note", true) { editItem(null) }, btn("+ Task") { editItem(Item("", "task", "", "", false, false, 0, false)) }).apply { setPadding(dp(14), dp(4), dp(14), 0) })
        val lv = listView()
        c.addView(lv, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(c)
        val items = Store.list(this)
        lv.adapter = object : ArrayAdapter<Item>(this, android.R.layout.simple_list_item_1, items) {
            override fun getView(p: Int, v: View?, g: ViewGroup): View {
                val it = items[p]
                val icon = if (it.kind == "task") (if (it.done) "☑" else "☐") else "✎"
                return glassRow(it.title, it.body.replace("\n", " ").take(80), icon, it.done)
            }
        }
        lv.setOnItemClickListener { _, _, p, _ -> editItem(items[p]) }
    }

    private fun editItem(it: Item?) {
        val isNew = it == null || it.id.isEmpty()
        val kind = it?.kind ?: "note"
        val c = col(16)
        val t = input("Title", it?.title ?: ""); val b = input("Details", it?.body ?: "").apply { minLines = 4; gravity = Gravity.TOP }
        c.addView(t); c.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        val done = CheckBox(this).apply { text = "Done"; setTextColor(C.FG); isChecked = it?.done ?: false }
        if (kind == "task") c.addView(done)
        val d = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(if (kind == "task") "Task" else "Note").setView(c)
            .setPositiveButton("Save") { _, _ ->
                if (t.text.isNotBlank()) { Store.upsert(this, if (isNew) null else it!!.id, kind, t.text.toString().trim(), b.text.toString().trim(), done.isChecked); render() }
            }.setNegativeButton("Cancel", null)
        if (!isNew) d.setNeutralButton("Delete") { _, _ -> Store.delete(this, it!!.id); render() }
        d.show()
    }

    // ---------------------------------------------------------------- clipboard
    private fun renderClip() {
        val c = col(14)
        val latest = card(16)
        latest.addView(text("From the laptop", 12.5f, C.MUTED))
        val last = text(cfg.lastClip.ifEmpty { "Nothing yet. Copy something on the laptop." }.take(500), 16f).apply { setPadding(0, dp(6), 0, 0) }
        Net.pool.execute { runCatching {
            val j = Net.call(cfg, "GET", "/api/clip?since=0")
            val t = j.optString("text")
            if (t.isNotEmpty() && j.optString("from") == "laptop") { cfg.lastClip = t; runOnUiThread { if (tab == "clip") last.text = t.take(500) } }
        } }
        latest.addView(last)
        c.addView(latest)
        val send = card(16)
        send.addView(text("To the laptop", 12.5f, C.MUTED))
        val res = text(clipMsg.ifEmpty { "Copy text on the phone, then tap the button." }, 14f, if (clipMsg.startsWith("Sent")) C.OK else C.MUTED).apply { setPadding(0, dp(6), 0, dp(10)) }
        send.addView(res)
        send.addView(btn("Send my phone clipboard", true) {
            val txt = readClip()
            if (txt.isNullOrEmpty()) { clipMsg = "Phone clipboard is empty"; render() } else sendClip(txt, auto = false)
        }, LinearLayout.LayoutParams(-1, -2))
        val e = input("Or type text to send").apply { minLines = 2; gravity = Gravity.TOP }
        send.addView(e, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        send.addView(btn("Send typed text") { val s = e.text.toString(); if (s.isNotEmpty()) { sendClip(s, auto = false); e.setText("") } }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        c.addView(send, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        val opt = card(16)
        val sw = Switch(this).apply {
            text = "Send automatically when I open Rabt"; setTextColor(C.FG); isChecked = cfg.autoSend
            thumbTintList = ColorStateList.valueOf(C.ACC); trackTintList = ColorStateList.valueOf(0x66FFB36B)
            setOnCheckedChangeListener { _, on -> cfg.autoSend = on }
        }
        opt.addView(sw)
        opt.addView(text("Android only lets an app read the clipboard while it is on screen. Fastest ways: this switch, the \"Send clipboard\" button in the Rabt notification, the Quick Settings tile, or Share > Send to laptop.", 12.5f, C.MUTED).apply { setPadding(0, dp(8), 0, 0) })
        c.addView(opt, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        content.addView(ScrollView(this).apply { addView(c); clipChildren = false })
        ui.postDelayed({ if (tab == "clip" && cfg.lastClip.isNotEmpty()) last.text = cfg.lastClip.take(500) }, 1500)
    }

    private fun sendClip(t: String, auto: Boolean) {
        Net.cmd.execute {
            try {
                Net.call(cfg, "POST", "/api/clip", JSONObject().put("text", t).toString()); cfg.lastSent = t
                clipMsg = "Sent to laptop at " + java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
                runOnUiThread { if (tab == "clip") render(); if (auto) toast("Clipboard sent to laptop") }
            } catch (e: Exception) { clipMsg = "Could not send: " + (e.message ?: "laptop not reachable"); runOnUiThread { if (tab == "clip") render() }; fail(e) }
        }
    }

    // ---------------------------------------------------------------- remote
    private fun stopSender() { sender?.stop(); sender = null }

    private fun rc(vararg kv: Pair<String, Any>) {
        val j = JSONObject(); kv.forEach { j.put(it.first, it.second) }
        Net.cmd.execute { try { Net.call(cfg, "POST", "/api/rc", j.toString(), 5000) } catch (e: Exception) { if (e is Unauthorized || (e.message ?: "").contains("off")) fail(e) } }
    }

    private fun renderRemote() {
        val s = RcSender(cfg.host, cfg.token).also { it.start() }
        sender = s
        val c = col(14)
        val pad = Touchpad(this, s)
        pad.onTap = { rc("action" to "click") }
        pad.onDouble = { rc("action" to "double_click") }
        c.addView(pad, LinearLayout.LayoutParams(-1, 0, 1f))
        c.addView(text("One finger: move, tap = click, double tap = double click. Two fingers: scroll.", 12f, C.MUTED).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(4)) })
        fun k(label: String, a: String) = btn(label) { rc("action" to a) }
        c.addView(row(btn("Left click", true) { rc("action" to "click") }, btn("Right click") { rc("action" to "click", "button" to "right") }))
        c.addView(row(k("Vol −", "vol_down"), k("Mute", "mute"), k("Vol +", "vol_up")))
        c.addView(row(k("⏮ Prev", "prev"), k("Play/Pause", "play_pause"), k("Next ⏭", "next")))
        c.addView(row(k("◀", "left"), k("F5", "f5"), k("▶", "right"), k("Esc", "esc")))
        val e = input("Type here")
        c.addView(row(e, btn("Send") { val s2 = e.text.toString(); if (s2.isNotEmpty()) { rc("action" to "text", "text" to s2); e.setText("") } }, btn("⏎") { rc("action" to "enter") }, weights = false).apply {
            (e.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f }
        })
        content.addView(c)
    }
}

/** Glass touchpad. Moves are batched by [RcSender] (UDP, ~8 ms), so the pointer follows the finger with no queue. */
class Touchpad(ctx: Context, private val tx: RcSender) : View(ctx) {
    var onTap: () -> Unit = {}; var onDouble: () -> Unit = {}
    private var lx = 0f; private var ly = 0f; private var down = 0L; private var moved = 0f
    private var lastTap = 0L; private var fx = 0f; private var fy = 0f
    private val dot = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0x22FFFFFF }
    init { background = ctx.glass(26, 0x1FFFFFFF, C.EDGE) }

    override fun onDraw(c: android.graphics.Canvas) {
        super.onDraw(c)
        val step = context.dp(28); var x = step.toFloat()
        while (x < width) { var y = step.toFloat(); while (y < height) { c.drawCircle(x, y, 2f, dot); y += step }; x += step }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { lx = e.x; ly = e.y; down = e.eventTime; moved = 0f; fx = 0f; fy = 0f; parent.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_POINTER_DOWN -> { lx = e.getX(0); ly = e.getY(0); moved = 100f }
            MotionEvent.ACTION_MOVE -> {
                // use every sample in the batch, not just the last one: smoother and lower latency
                for (h in 0 until e.historySize + 1) {
                    val x = if (h < e.historySize) e.getHistoricalX(0, h) else e.getX(0)
                    val y = if (h < e.historySize) e.getHistoricalY(0, h) else e.getY(0)
                    val dx = x - lx; val dy = y - ly; lx = x; ly = y
                    moved += Math.abs(dx) + Math.abs(dy)
                    if (e.pointerCount >= 2) { fy += dy; if (Math.abs(fy) >= 10f) { tx.scroll(-(fy / 10f).toInt()); fy -= (fy / 10f).toInt() * 10f } }
                    else { fx += dx; fy += dy; val ix = fx.toInt(); val iy = fy.toInt(); if (ix != 0 || iy != 0) { tx.move(ix, iy); fx -= ix; fy -= iy } }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (moved < context.dp(6) && e.eventTime - down < 250) {
                    if (e.eventTime - lastTap < 350) { onDouble(); lastTap = 0 } else { onTap(); lastTap = e.eventTime }
                    performClick()
                }
            }
        }
        return true
    }
    override fun performClick(): Boolean = super.performClick()
}
