package io.github.d3tal.luxin.dialogskip.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import kotlinx.coroutines.runBlocking

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = ModulePrefs(context)
        val settings = runBlocking { prefs.get() }
        if (settings.restoreOnBoot && settings.showOverlay && Settings.canDrawOverlays(context)) {
            OverlayService.start(context)
        }
    }
}
