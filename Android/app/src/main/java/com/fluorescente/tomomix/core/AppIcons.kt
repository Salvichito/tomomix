package com.fluorescente.tomomix.core

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.edit
import com.fluorescente.tomomix.R

/**
 * The home-screen icons someone can pick (iOS AppIconChoice). Each one is an
 * <activity-alias> of MainActivity in the manifest, named `.Icon<alias>`, with
 * its own adaptive icon. Exactly one alias is switched on at a time; the
 * Classic one is on in the manifest, so a fresh install always has an icon.
 *
 * Widgets, notifications and the rest open MainActivity directly, so they
 * work the same whichever alias is on.
 *
 * Switching off the alias the app was opened from makes Android close the
 * app's task at once. So when that would happen, the switch waits (saved as
 * "pending") until the person leaves the app with Home or Recents
 * (MainActivity.onUserLeaveHint), or until the next launch.
 *
 * Adding an icon: run Android/tools/make-alt-icons.py, add an alias to the
 * manifest (enabled="false"), then a row here. Never rename or remove an
 * alias: a phone that had it on would lose its icon.
 */
object AppIcons {
    data class Choice(val id: String, val label: String, val alias: String, val mipmap: Int) {
        val isPremium: Boolean get() = id != "default"
        /** On in the manifest (only Classic). */
        val onByDefault: Boolean get() = id == "default"
    }

    val all = listOf(
        Choice("default", tr(R.string.classic), "IconClassic", R.mipmap.ic_launcher),
        Choice("yellow", tr(R.string.yellow), "IconYellow", R.mipmap.ic_launcher_yellow),
        Choice("pastelorange", tr(R.string.pastel_orange), "IconPastelOrange", R.mipmap.ic_launcher_pastelorange),
        Choice("fuchsia", tr(R.string.fuchsia), "IconFuchsia", R.mipmap.ic_launcher_fuchsia),
        Choice("pastelpurple", tr(R.string.pastel_purple), "IconPastelPurple", R.mipmap.ic_launcher_pastelpurple),
        Choice("blueyellow", tr(R.string.blue_yellow), "IconBlueYellow", R.mipmap.ic_launcher_blueyellow),
        Choice("clearblue", tr(R.string.clear_blue), "IconClearBlue", R.mipmap.ic_launcher_clearblue),
        Choice("white", tr(R.string.white), "IconWhite", R.mipmap.ic_launcher_white),
    )
    val classic get() = all.first()

    private fun component(ctx: Context, c: Choice) = ComponentName(ctx.packageName, "com.fluorescente.tomomix.${c.alias}")

    private fun isOn(ctx: Context, c: Choice): Boolean =
        when (ctx.packageManager.getComponentEnabledSetting(component(ctx, c))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> c.onByDefault
            else -> false
        }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("app_icon", Context.MODE_PRIVATE)
    private fun pending(ctx: Context): Choice? = prefs(ctx).getString("pending", null)?.let { id -> all.firstOrNull { it.id == id } }
    private fun setPending(ctx: Context, c: Choice?) = prefs(ctx).edit { if (c == null) remove("pending") else putString("pending", c.id) }

    /** The icon on the home screen now. */
    private fun enabled(ctx: Context): Choice = all.firstOrNull { it.isPremium && isOn(ctx, it) } ?: classic

    /** The icon picked: the one on the home screen, or the one waiting to go there. */
    fun current(ctx: Context): Choice = pending(ctx) ?: enabled(ctx)

    /**
     * Picks an icon. Returns true if it is on the home screen already, false
     * if it waits until the person leaves the app.
     */
    fun choose(activity: Activity, choice: Choice): Boolean {
        val now = enabled(activity)
        if (choice == now) { setPending(activity, null); return true }
        // Which alias opened this task: switching it off would close the app.
        val root = runCatching {
            activity.getSystemService(ActivityManager::class.java).appTasks
                .firstOrNull { it.taskInfo?.taskId == activity.taskId }?.taskInfo?.baseIntent?.component?.className
        }.getOrNull()
        val rootAlias = all.firstOrNull { root?.endsWith(".${it.alias}") == true }
        return if (rootAlias == null || rootAlias == choice) {
            set(activity, choice); setPending(activity, null); true
        } else {
            setPending(activity, choice); false
        }
    }

    /** Puts a waiting icon on the home screen. Call once the app is out of sight. */
    fun applyPending(ctx: Context) {
        val c = pending(ctx) ?: return
        setPending(ctx, null)
        runCatching { set(ctx, c) }.onFailure { Log.w("AppIcons", "icon switch failed", it) }
    }

    /**
     * Switches the launcher icon. The new alias goes on before the others go
     * off, so there is never a moment with no icon. DONT_KILL_APP keeps the
     * game running; the home screen redraws on its own.
     */
    fun set(ctx: Context, choice: Choice) {
        val pm = ctx.packageManager
        val wanted = all.map { c ->
            val state = when {
                c == choice && c.onByDefault -> PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                c == choice -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else -> PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            c to state
        }.sortedBy { (c, _) -> if (c == choice) 0 else 1 }
        if (Build.VERSION.SDK_INT >= 33) {
            pm.setComponentEnabledSettings(wanted.map { (c, s) ->
                PackageManager.ComponentEnabledSetting(component(ctx, c), s, PackageManager.DONT_KILL_APP)
            })
        } else {
            for ((c, s) in wanted) pm.setComponentEnabledSetting(component(ctx, c), s, PackageManager.DONT_KILL_APP)
        }
    }

    /**
     * Run at launch: puts a waiting icon in place, then makes sure exactly
     * one icon is on. Something odd (an
     * interrupted switch, a launcher tool) could leave none or two; none would
     * leave no way to open the app from the app drawer.
     */
    fun repair(ctx: Context) {
        applyPending(ctx)
        runCatching {
            val on = all.filter { isOn(ctx, it) }
            if (on.size != 1) {
                val keep = on.firstOrNull { it.isPremium } ?: classic
                Log.w("AppIcons", "${on.size} launcher icons on; keeping ${keep.id}")
                set(ctx, keep)
            }
        }
    }
}
