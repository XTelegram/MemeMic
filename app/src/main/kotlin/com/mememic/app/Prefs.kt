package com.mememic.app

import android.content.Context
import org.json.JSONArray

object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("mememic", Context.MODE_PRIVATE)

    const val DEFAULT_TARGET = "com.dts.freefiremax"

    fun target(ctx: Context): String = p(ctx).getString("target", DEFAULT_TARGET)!!
    fun setTarget(ctx: Context, pkg: String) = p(ctx).edit().putString("target", pkg).apply()
    fun targetLabel(ctx: Context): String = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(target(ctx), 0)).toString()
    }.getOrDefault(target(ctx))

    fun micGain(ctx: Context) = p(ctx).getInt("micGain", 100)
    fun memeGain(ctx: Context) = p(ctx).getInt("memeGain", 80)
    fun setGains(ctx: Context, mic: Int, meme: Int) = p(ctx).edit().putInt("micGain", mic).putInt("memeGain", meme).apply()

    fun overlay(ctx: Context) = p(ctx).getBoolean("overlay", true)
    fun setOverlay(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("overlay", v).apply()

    /** "Memes in your ear": how loud you hear your own memes (0 = off) */
    fun monitorVol(ctx: Context) = p(ctx).getInt("monitorVol", 30)
    fun setMonitorVol(ctx: Context, v: Int) = p(ctx).edit().putInt("monitorVol", v).apply()

    fun echoCancel(ctx: Context) = p(ctx).getBoolean("echo", true)
    fun setEchoCancel(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("echo", v).apply()

    /** Floating panel size: 0 Small, 1 Medium, 2 Large */
    fun panelSize(ctx: Context) = p(ctx).getInt("panelSize", 0)
    fun setPanelSize(ctx: Context, v: Int) = p(ctx).edit().putInt("panelSize", v).apply()
    fun panelScale(ctx: Context) = when (panelSize(ctx)) { 2 -> 1.3f; 1 -> 1.0f; else -> 0.8f }

    fun bubbleX(ctx: Context) = p(ctx).getInt("bx", 24)
    fun bubbleY(ctx: Context) = p(ctx).getInt("by", 320)
    fun setBubble(ctx: Context, x: Int, y: Int) = p(ctx).edit().putInt("bx", x).putInt("by", y).apply()

    /** myinstants region for Get memes: "in" (India) or "us" (global) */
    fun region(ctx: Context): String = p(ctx).getString("region", "in")!!
    fun setRegion(ctx: Context, r: String) = p(ctx).edit().putString("region", r).apply()

    /** Favourites as small quick buttons under the bubble */
    fun quickSlots(ctx: Context) = p(ctx).getBoolean("quick", true)
    fun setQuickSlots(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("quick", v).apply()

    /** Meme source links you've used, most recent first */
    fun sources(ctx: Context): List<String> = runCatching {
        val a = JSONArray(p(ctx).getString("sources", "[]"))
        (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())

    fun addSource(ctx: Context, url: String) {
        val l = (listOf(url.trim()) + sources(ctx).filter { it != url.trim() }).take(20)
        p(ctx).edit().putString("sources", JSONArray(l).toString()).apply()
    }
}
