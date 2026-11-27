package com.rabt.app

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.content.ContentValues
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/** Sends mouse moves/scrolls as tiny UDP packets on a background thread, batching deltas every ~8 ms.
 *  Latest-wins and loss-tolerant, so the pointer never lags behind a queue. */
class RcSender(private val host: String, private val token: String) {
    private val dx = java.util.concurrent.atomic.AtomicInteger(); private val dy = java.util.concurrent.atomic.AtomicInteger()
    private val sc = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var run = true
    private val t = Thread {
        try {
            val s = DatagramSocket(); val addr = InetAddress.getByName(host)
            fun send(m: String) { val b = m.toByteArray(); s.send(DatagramPacket(b, b.size, addr, 45456)) }
            while (run) {
                val x = dx.getAndSet(0); val y = dy.getAndSet(0); val c = sc.getAndSet(0)
                if (x != 0 || y != 0) send("$token|m|$x|$y")
                if (c != 0) send("$token|s|$c")
                Thread.sleep(8)
            }
            s.close()
        } catch (_: Exception) { }
    }.apply { isDaemon = true }
    fun start() = t.start()
    fun move(x: Int, y: Int) { dx.addAndGet(x); dy.addAndGet(y) }
    fun scroll(v: Int) { sc.addAndGet(v) }
    fun stop() { run = false }
}

class Unauthorized : Exception("not paired")

data class Found(val ip: String, val port: Int, val name: String)

object Net {
    /** One thread for small, ordered commands (remote control, clipboard sends). */
    val cmd = Executors.newSingleThreadExecutor()
    val pool = Executors.newCachedThreadPool()

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun call(cfg: Cfg, method: String, path: String, body: String? = null, timeoutMs: Int = 10000): JSONObject {
        val c = URL(cfg.baseUrl + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 5000
            c.readTimeout = timeoutMs
            c.setRequestProperty("Authorization", "Bearer " + cfg.token)
            if (body != null) {
                val b = body.toByteArray()
                c.doOutput = true
                c.setFixedLengthStreamingMode(b.size)
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(b) }
            }
            val code = c.responseCode
            // Read the whole body and do NOT disconnect: that lets Android reuse the TCP connection (keep-alive).
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "{}"
            if (code == 401) throw Unauthorized()
            if (code !in 200..299) throw Exception(runCatching { JSONObject(txt).getString("error") }.getOrDefault("error $code"))
            return JSONObject(txt)
        } catch (e: java.io.IOException) { c.disconnect(); throw e }
    }

    fun pair(ip: String, port: Int, code: String, deviceName: String): JSONObject {
        val c = URL("http://$ip:$port/api/pair").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.connectTimeout = 5000; c.readTimeout = 8000; c.doOutput = true
            val b = JSONObject().put("code", code).put("name", deviceName).toString().toByteArray()
            c.setFixedLengthStreamingMode(b.size)
            c.outputStream.use { it.write(b) }
            if (c.responseCode != 200) throw Exception("Wrong or expired code")
            return JSONObject(c.inputStream.bufferedReader().readText())
        } finally { c.disconnect() }
    }

    fun fileUrl(cfg: Cfg, path: String) = cfg.baseUrl + "/api/fs/get?path=" + enc(path) + "&t=" + cfg.token

    /** Find laptops on the same Wi-Fi: UDP broadcast, replies within 2 seconds. */
    fun discover(): List<Found> {
        val out = LinkedHashMap<String, Found>()
        try {
            DatagramSocket().use { s ->
                s.broadcast = true; s.soTimeout = 500
                val msg = "RABT?".toByteArray()
                val targets = HashSet<InetAddress>()
                targets.add(InetAddress.getByName("255.255.255.255"))
                NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { ni ->
                    if (ni.isUp && !ni.isLoopback) ni.interfaceAddresses.forEach { ia -> ia.broadcast?.let { targets.add(it) } }
                }
                repeat(2) { targets.forEach { t -> runCatching { s.send(DatagramPacket(msg, msg.size, t, 45454)) } } }
                val end = System.currentTimeMillis() + 2000
                val buf = ByteArray(512)
                while (System.currentTimeMillis() < end) {
                    try {
                        val p = DatagramPacket(buf, buf.size); s.receive(p)
                        val j = JSONObject(String(p.data, 0, p.length))
                        if (j.optString("app") == "rabt") {
                            val ip = p.address.hostAddress ?: continue
                            out[ip] = Found(ip, j.optInt("port", 45455), j.optString("name", ip))
                        }
                    } catch (e: SocketTimeoutException) { }
                }
            }
        } catch (e: Exception) { }
        return out.values.toList()
    }

    fun displayName(ctx: Context, uri: Uri): Pair<String, Long> {
        var name = "file"; var size = -1L
        ctx.contentResolver.query(uri, null, null, null, null)?.use {
            if (it.moveToFirst()) {
                val n = it.getColumnIndex(OpenableColumns.DISPLAY_NAME); val z = it.getColumnIndex(OpenableColumns.SIZE)
                if (n >= 0) name = it.getString(n) ?: name
                if (z >= 0 && !it.isNull(z)) size = it.getLong(z)
            }
        }
        return Pair(name, size)
    }

    /** Upload a phone file into a laptop folder. progress(bytesSent, total). */
    fun upload(ctx: Context, cfg: Cfg, dir: String, uri: Uri, progress: (Long, Long) -> Unit): String {
        val (name, size0) = displayName(ctx, uri)
        var size = size0
        var stream: InputStream? = null
        var tmp: File? = null
        if (size < 0) { // server needs a length, so copy to cache first
            tmp = File(ctx.cacheDir, "up.tmp")
            ctx.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            size = tmp.length(); stream = tmp.inputStream()
        } else stream = ctx.contentResolver.openInputStream(uri)
        val c = URL(cfg.baseUrl + "/api/fs/put?path=" + enc(dir) + "&name=" + enc(name)).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 5000; c.readTimeout = 60000
            c.setRequestProperty("Authorization", "Bearer " + cfg.token)
            c.setRequestProperty("Content-Type", "application/octet-stream")
            c.setFixedLengthStreamingMode(size)
            var sent = 0L
            stream!!.use { i -> c.outputStream.use { o ->
                val buf = ByteArray(65536)
                while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); sent += n; progress(sent, size) }
            } }
            if (c.responseCode == 401) throw Unauthorized()
            if (c.responseCode != 200) throw Exception("Upload refused (" + c.responseCode + ")")
            return name
        } finally { c.disconnect(); tmp?.delete() }
    }

    /** Download a laptop file into Downloads/Rabt. */
    fun download(ctx: Context, cfg: Cfg, path: String, name: String, progress: (Long, Long) -> Unit): String {
        val c = URL(fileUrl(cfg, path)).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 5000; c.readTimeout = 30000
            if (c.responseCode != 200) throw Exception("Download failed (" + c.responseCode + ")")
            val total = c.contentLengthLong
            val mime = c.contentType ?: "application/octet-stream"
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Rabt")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val r: ContentResolver = ctx.contentResolver
            val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw Exception("Cannot create file")
            var got = 0L
            try {
                c.inputStream.use { i -> r.openOutputStream(uri)!!.use { o ->
                    val buf = ByteArray(65536)
                    while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); got += n; progress(got, total) }
                } }
            } catch (e: Exception) { r.delete(uri, null, null); throw e }
            r.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return "Downloads/Rabt/$name"
        } finally { c.disconnect() }
    }
}
