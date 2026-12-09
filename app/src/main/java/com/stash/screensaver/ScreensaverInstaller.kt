package com.stash.screensaver

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Makes this app the active system screensaver without going through the picker.
 *
 * Google TV replaced the AOSP screensaver picker with its own Ambient-mode source list, which
 * only ever offers Google's own sources — no third-party dream is listed there, whatever it
 * declares in its manifest, and `android.settings.DREAM_SETTINGS` resolves to nothing at all.
 * That picker is just a front-end for the `screensaver_components` secure setting, so writing
 * the setting directly is the only way to select this dream on those devices.
 *
 * Writing it needs WRITE_SECURE_SETTINGS, a privileged permission that cannot be requested at
 * runtime but can be granted once over adb:
 *
 *     adb shell pm grant com.stash.screensaver android.permission.WRITE_SECURE_SETTINGS
 *
 * Without that grant every call here fails cleanly and the settings screen shows the command
 * instead, so nothing here breaks on a device where the normal picker works.
 */
object ScreensaverInstaller {

    private const val TAG = "StashScreensaver"

    // The Settings.Secure.SCREENSAVER_* constants are @hide, so the keys are spelled out.
    private const val KEY_COMPONENTS = "screensaver_components"
    private const val KEY_ENABLED = "screensaver_enabled"
    private const val KEY_ON_SLEEP = "screensaver_activate_on_sleep"
    private const val KEY_ON_DOCK = "screensaver_activate_on_dock"

    enum class Result { APPLIED, ALREADY_ACTIVE, NO_PERMISSION, FAILED }

    private fun self(context: Context) = ComponentName(context, ScreensaverService::class.java)

    /** The dream the system will show, or null. Reading secure settings needs no permission. */
    fun activeComponent(context: Context): String? = try {
        Settings.Secure.getString(context.contentResolver, KEY_COMPONENTS)
    } catch (e: Exception) {
        null
    }

    fun isActive(context: Context): Boolean {
        val active = activeComponent(context) ?: return false
        val mine = self(context)
        // The setting may hold the full or the abbreviated component form, and on some builds a
        // comma-separated list, so compare parsed components rather than raw strings.
        return active.split(',').any { ComponentName.unflattenFromString(it.trim()) == mine }
    }

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    /** Points the system at this dream and makes sure screensavers are switched on at all. */
    fun apply(context: Context): Result {
        if (isActive(context)) return Result.ALREADY_ACTIVE
        if (!hasPermission(context)) return Result.NO_PERMISSION
        return try {
            val resolver = context.contentResolver
            Settings.Secure.putString(resolver, KEY_COMPONENTS, self(context).flattenToString())
            Settings.Secure.putInt(resolver, KEY_ENABLED, 1)
            Settings.Secure.putInt(resolver, KEY_ON_SLEEP, 1)
            Settings.Secure.putInt(resolver, KEY_ON_DOCK, 1)
            Log.d(TAG, "Claimed the screensaver slot: ${self(context).flattenToString()}")
            Result.APPLIED
        } catch (e: Exception) {
            // The grant can be revoked by a factory reset or an OS update.
            Log.w(TAG, "Could not set the screensaver: ${e.message}")
            Result.FAILED
        }
    }

    fun adbCommand(context: Context): String =
        "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS"
}
