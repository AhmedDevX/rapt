package com.rabt.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Item(val id: String, var kind: String, var title: String, var body: String,
                var done: Boolean, var deleted: Boolean, var updated: Long, var dirty: Boolean)

/** Local-first notes and tasks. Works offline; changes are marked dirty and pushed when the laptop is reachable. */
object Store {
    private val items = LinkedHashMap<String, Item>()
    private var file: File? = null
    private var loaded = false
    var onChange: (() -> Unit)? = null   // UI refresh
    var pushHook: (() -> Unit)? = null   // set by the sync service: send local edits right away

    @Synchronized private fun load(ctx: Context) {
        if (loaded) return
        file = File(ctx.filesDir, "items.json")
        runCatching {
            val a = JSONArray(file!!.readText())
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                items[o.getString("id")] = Item(o.getString("id"), o.getString("kind"), o.getString("title"),
                    o.optString("body"), o.optBoolean("done"), o.optBoolean("deleted"), o.getLong("updated"), o.optBoolean("dirty"))
            }
        }
        loaded = true
    }

    @Synchronized private fun save() {
        val a = JSONArray()
        items.values.forEach { a.put(toJson(it, true)) }
        file?.writeText(a.toString())
    }

    private fun toJson(i: Item, withDirty: Boolean = false) = JSONObject().put("id", i.id).put("kind", i.kind)
        .put("title", i.title).put("body", i.body).put("done", i.done).put("deleted", i.deleted)
        .put("updated", i.updated).also { if (withDirty) it.put("dirty", i.dirty) }

    @Synchronized fun list(ctx: Context): List<Item> {
        load(ctx)
        return items.values.filter { !it.deleted }.sortedWith(compareBy<Item> { it.kind == "note" && false }.thenByDescending { it.updated })
    }

    @Synchronized fun upsert(ctx: Context, id: String?, kind: String, title: String, body: String, done: Boolean) {
        load(ctx)
        val k = id ?: UUID.randomUUID().toString().replace("-", "")
        items[k] = Item(k, kind, title, body, done, false, System.currentTimeMillis(), true)
        save(); onChange?.invoke(); pushHook?.invoke()
    }

    @Synchronized fun delete(ctx: Context, id: String) {
        load(ctx)
        items[id]?.let { it.deleted = true; it.updated = System.currentTimeMillis(); it.dirty = true }
        save(); onChange?.invoke(); pushHook?.invoke()
    }

    @Synchronized fun dirtyJson(ctx: Context): Pair<JSONArray, List<Pair<String, Long>>> {
        load(ctx)
        val a = JSONArray(); val sent = ArrayList<Pair<String, Long>>()
        items.values.filter { it.dirty }.forEach { a.put(toJson(it)); sent.add(Pair(it.id, it.updated)) }
        return Pair(a, sent)
    }

    @Synchronized fun markSent(sent: List<Pair<String, Long>>) {
        sent.forEach { (id, upd) -> items[id]?.let { if (it.updated == upd) it.dirty = false } }
        save()
    }

    /** Apply items from the laptop. Newer edit wins; ties favour the laptop copy. */
    @Synchronized fun applyRemote(ctx: Context, arr: JSONArray): Boolean {
        load(ctx)
        var changed = false
        for (n in 0 until arr.length()) {
            val o = arr.getJSONObject(n)
            val id = o.getString("id"); val upd = o.getLong("updated")
            val mine = items[id]
            if (mine != null && mine.updated > upd) continue
            if (mine != null && mine.updated == upd && !mine.dirty && mine.title == o.getString("title") && mine.done == o.optBoolean("done") && mine.deleted == o.optBoolean("deleted")) continue
            items[id] = Item(id, o.optString("kind", "note"), o.optString("title"), o.optString("body"),
                o.optBoolean("done"), o.optBoolean("deleted"), upd, false)
            changed = true
        }
        if (changed) { save(); onChange?.invoke() }
        return changed
    }

    fun pushAndPull(ctx: Context, cfg: Cfg, wait: Int) {
        val (arr, sent) = dirtyJson(ctx)
        if (arr.length() > 0) {
            Net.call(cfg, "POST", "/api/sync", JSONObject().put("items", arr).toString())
            markSent(sent)
        }
        val r = Net.call(cfg, "GET", "/api/sync?since=" + cfg.rev + "&wait=" + wait, null, (wait + 8) * 1000)
        applyRemote(ctx, r.getJSONArray("items"))
        cfg.rev = r.getLong("rev")
    }
}
