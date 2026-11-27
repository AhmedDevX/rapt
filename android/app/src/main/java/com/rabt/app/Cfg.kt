package com.rabt.app

import android.content.Context
import android.content.SharedPreferences

/** Where the laptop is and the pairing token. The transport is "a base URL + token",
 *  so an internet mode later only has to supply a different base URL (relay/tunnel). */
class Cfg(ctx: Context) {
    private val p: SharedPreferences = ctx.applicationContext.getSharedPreferences("rabt", Context.MODE_PRIVATE)
    var host: String get() = p.getString("host", "") ?: "" ; set(v) = p.edit().putString("host", v).apply()
    var port: Int get() = p.getInt("port", 45455) ; set(v) = p.edit().putInt("port", v).apply()
    var token: String get() = p.getString("token", "") ?: "" ; set(v) = p.edit().putString("token", v).apply()
    var hostName: String get() = p.getString("hostName", "") ?: "" ; set(v) = p.edit().putString("hostName", v).apply()
    var rev: Long get() = p.getLong("rev", 0) ; set(v) = p.edit().putLong("rev", v).apply()
    var lastClip: String get() = p.getString("lastClip", "") ?: "" ; set(v) = p.edit().putString("lastClip", v).apply()
    var online: Boolean get() = p.getBoolean("online", false) ; set(v) = p.edit().putBoolean("online", v).apply()
    var lastSent: String get() = p.getString("lastSent", "") ?: "" ; set(v) = p.edit().putString("lastSent", v).apply()
    var autoSend: Boolean get() = p.getBoolean("autoSend", true) ; set(v) = p.edit().putBoolean("autoSend", v).apply()
    val paired: Boolean get() = token.isNotEmpty() && host.isNotEmpty()
    /** Replace this with a relay URL later. */
    val baseUrl: String get() = "http://$host:$port"
    fun unpair() { p.edit().remove("token").remove("rev").putBoolean("online", false).apply() }
}
