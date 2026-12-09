package com.stash.screensaver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Re-claims the screensaver slot after a reboot — but only when the user asked for it.
 *
 * Google TV's ambient service can reassert its own source (after a system update, or as soon as
 * anyone opens the Source picker and selects something), which silently drops this dream.
 * Re-applying on boot keeps the choice sticky. It is opt-in because overriding whatever
 * screensaver the user has chosen, on every boot, without being asked, would be hostile.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!AppConfig.load(context).claimScreensaver) return
        Log.d("StashScreensaver", "Boot re-claim: ${ScreensaverInstaller.apply(context)}")
    }
}
