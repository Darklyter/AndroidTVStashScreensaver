package com.stash.screensaver

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/** Which Stash entity a weighted pool criterion filters on. */
enum class CriterionType { TAG, PERFORMER, STUDIO }

/**
 * One weighted pool criterion. [weightPercent] is a target share of the pool that should match
 * this criterion — weights are independent, may sum to more than 100%, and may overlap freely,
 * so realized proportions are approximate.
 */
data class WeightedCriterion(
    var type: CriterionType = CriterionType.TAG,
    var id: Int = 0,
    var weightPercent: Double = 0.0
)

/**
 * Every user setting, loaded from and saved to SharedPreferences. The screensaver service and
 * both activities all read the same snapshot, so there is one definition of a default.
 */
data class AppConfig(
    // --- Server ---
    var stashAddress: String = "192.168.1.71",
    var stashPort: String = "9999",
    var apiKey: String = "",

    // --- Query ---
    var retrieveCount: Int = 250,
    var imageOrientation: String = "portrait",   // portrait | landscape | both
    var portraitPercent: Int = 50,               // portrait share when orientation is "both"
    var includedTags: String = "",               // CSV of numeric Stash tag IDs
    var excludedTags: String = "",
    var includedStudios: String = "",            // CSV of numeric Stash studio IDs
    var includeChildStudios: Boolean = true,
    var useGalleryMetadata: Boolean = true,
    var weightedCriteria: MutableList<WeightedCriterion> = mutableListOf(),

    // --- Layout ---
    var autoFill: Boolean = true,                // emergent image count vs. a fixed displayCount
    var displayCount: Int = 4,
    var targetCoveragePercent: Int = 75,
    var scaleVariancePercent: Int = 20,

    // --- Timing ---
    var refreshDelaySeconds: Int = 30,
    var delayVariancePercent: Int = 20,
    var kenBurnsEnabled: Boolean = true,

    // --- Appearance ---
    var bgColorType: String = "black",           // black | grey | white | other
    var bgCustomHex: String = "#000000",
    var splashGender: String = "female",
    // 4k by default: Android TV boxes commonly report a 1080p logical display while scanning
    // out at 4K, so decoding at the logical size alone leaves images visibly soft on a 4K panel.
    var resMode: String = "4k",                  // auto | high | 1080p | 4k

    // --- Activation ---
    var claimScreensaver: Boolean = false        // re-assert this dream as the system screensaver on boot
) {
    val baseUrl: String get() = "http://${normalizeAddress(stashAddress)}:${stashPort.trim()}"
    val graphQlUrl: String get() = "$baseUrl/graphql"

    /** True when at least one criterion would actually contribute to the pool. */
    val hasWeightedCriteria: Boolean
        get() = weightedCriteria.any { it.weightPercent > 0.0 && it.id > 0 }

    fun save(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            putString(KEY_ADDRESS, stashAddress)
            putString(KEY_PORT, stashPort)
            putString(KEY_API_KEY, apiKey)

            putInt(KEY_RETRIEVE_COUNT, retrieveCount)
            putString(KEY_ORIENTATION, imageOrientation)
            putInt(KEY_PORTRAIT_PERCENT, portraitPercent)
            putString(KEY_INCLUDED_TAGS, includedTags)
            putString(KEY_EXCLUDED_TAGS, excludedTags)
            putString(KEY_INCLUDED_STUDIOS, includedStudios)
            putBoolean(KEY_CHILD_STUDIOS, includeChildStudios)
            putBoolean(KEY_GALLERY_METADATA, useGalleryMetadata)
            putString(KEY_WEIGHTED, GSON.toJson(weightedCriteria))

            putBoolean(KEY_AUTO_FILL, autoFill)
            putInt(KEY_DISPLAY_COUNT, displayCount)
            putInt(KEY_TARGET_COVERAGE, targetCoveragePercent)
            putInt(KEY_SCALE_VARIANCE, scaleVariancePercent)

            putInt(KEY_REFRESH_DELAY, refreshDelaySeconds)
            putInt(KEY_DELAY_VARIANCE, delayVariancePercent)
            putBoolean(KEY_KEN_BURNS, kenBurnsEnabled)

            putString(KEY_BG_TYPE, bgColorType)
            putString(KEY_BG_HEX, bgCustomHex)
            putString(KEY_SPLASH_GENDER, splashGender)
            putBoolean(KEY_CLAIM_SCREENSAVER, claimScreensaver)
            putString(KEY_RES_MODE, resMode)
            apply()
        }
    }

    companion object {
        const val PREFS_NAME = "stash_prefs"

        private const val KEY_ADDRESS = "stash_address"
        private const val KEY_PORT = "stash_port"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_RETRIEVE_COUNT = "retrieve_count"
        private const val KEY_ORIENTATION = "image_orientation"
        private const val KEY_PORTRAIT_PERCENT = "portrait_percent"
        private const val KEY_INCLUDED_TAGS = "included_tags"
        private const val KEY_EXCLUDED_TAGS = "excluded_tags"
        private const val KEY_INCLUDED_STUDIOS = "included_studios"
        private const val KEY_CHILD_STUDIOS = "include_child_studios"
        private const val KEY_GALLERY_METADATA = "use_gallery_metadata"
        private const val KEY_WEIGHTED = "weighted_criteria"
        private const val KEY_AUTO_FILL = "auto_fill"
        private const val KEY_DISPLAY_COUNT = "display_count"
        private const val KEY_TARGET_COVERAGE = "target_coverage"
        private const val KEY_SCALE_VARIANCE = "scale_variance"
        private const val KEY_REFRESH_DELAY = "refresh_delay"
        private const val KEY_DELAY_VARIANCE = "delay_variance"
        private const val KEY_KEN_BURNS = "ken_burns"
        private const val KEY_BG_TYPE = "bg_color_type"
        private const val KEY_BG_HEX = "bg_custom_hex"
        private const val KEY_SPLASH_GENDER = "splash_gender"
        private const val KEY_RES_MODE = "res_mode"
        private const val KEY_CLAIM_SCREENSAVER = "claim_screensaver"

        private val GSON = Gson()

        fun load(context: Context): AppConfig {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val defaults = AppConfig()
            return AppConfig(
                stashAddress = prefs.getString(KEY_ADDRESS, defaults.stashAddress) ?: defaults.stashAddress,
                stashPort = prefs.getString(KEY_PORT, defaults.stashPort) ?: defaults.stashPort,
                apiKey = prefs.getString(KEY_API_KEY, defaults.apiKey) ?: defaults.apiKey,

                retrieveCount = prefs.getInt(KEY_RETRIEVE_COUNT, defaults.retrieveCount),
                imageOrientation = prefs.getString(KEY_ORIENTATION, defaults.imageOrientation) ?: defaults.imageOrientation,
                portraitPercent = prefs.getInt(KEY_PORTRAIT_PERCENT, defaults.portraitPercent),
                includedTags = prefs.getString(KEY_INCLUDED_TAGS, defaults.includedTags) ?: defaults.includedTags,
                excludedTags = prefs.getString(KEY_EXCLUDED_TAGS, defaults.excludedTags) ?: defaults.excludedTags,
                includedStudios = prefs.getString(KEY_INCLUDED_STUDIOS, defaults.includedStudios) ?: defaults.includedStudios,
                includeChildStudios = prefs.getBoolean(KEY_CHILD_STUDIOS, defaults.includeChildStudios),
                useGalleryMetadata = prefs.getBoolean(KEY_GALLERY_METADATA, defaults.useGalleryMetadata),
                weightedCriteria = parseCriteria(prefs.getString(KEY_WEIGHTED, null)),

                autoFill = prefs.getBoolean(KEY_AUTO_FILL, defaults.autoFill),
                displayCount = prefs.getInt(KEY_DISPLAY_COUNT, defaults.displayCount),
                targetCoveragePercent = prefs.getInt(KEY_TARGET_COVERAGE, defaults.targetCoveragePercent),
                scaleVariancePercent = prefs.getInt(KEY_SCALE_VARIANCE, defaults.scaleVariancePercent),

                refreshDelaySeconds = prefs.getInt(KEY_REFRESH_DELAY, defaults.refreshDelaySeconds),
                delayVariancePercent = prefs.getInt(KEY_DELAY_VARIANCE, defaults.delayVariancePercent),
                kenBurnsEnabled = prefs.getBoolean(KEY_KEN_BURNS, defaults.kenBurnsEnabled),

                bgColorType = prefs.getString(KEY_BG_TYPE, defaults.bgColorType) ?: defaults.bgColorType,
                bgCustomHex = prefs.getString(KEY_BG_HEX, defaults.bgCustomHex) ?: defaults.bgCustomHex,
                splashGender = prefs.getString(KEY_SPLASH_GENDER, defaults.splashGender) ?: defaults.splashGender,
                resMode = prefs.getString(KEY_RES_MODE, defaults.resMode) ?: defaults.resMode,
                claimScreensaver = prefs.getBoolean(KEY_CLAIM_SCREENSAVER, defaults.claimScreensaver)
            )
        }

        private fun parseCriteria(json: String?): MutableList<WeightedCriterion> {
            if (json.isNullOrBlank()) return mutableListOf()
            return try {
                val type = object : TypeToken<MutableList<WeightedCriterion>>() {}.type
                GSON.fromJson<MutableList<WeightedCriterion>>(json, type) ?: mutableListOf()
            } catch (e: Exception) {
                // A malformed list must not wipe every other setting — fall back to none.
                mutableListOf()
            }
        }

        /**
         * Makes a typed-in address safe to interpolate into a URL: strips an http(s):// scheme
         * and trailing slashes, drops a trailing ":port" (the Port field governs), and brackets a
         * bare IPv6 literal.
         */
        fun normalizeAddress(address: String): String {
            var a = address.trim()
            if (a.startsWith("http://", ignoreCase = true)) a = a.substring(7)
            else if (a.startsWith("https://", ignoreCase = true)) a = a.substring(8)
            a = a.trimEnd('/')

            if (a.startsWith("[")) return a // already-bracketed IPv6

            val colons = a.count { it == ':' }
            if (colons == 1) {
                val idx = a.indexOf(':')
                val host = a.substring(0, idx)
                val suffix = a.substring(idx + 1)
                if (suffix.isNotEmpty() && suffix.all { it.isDigit() }) a = host
            } else if (colons >= 2) {
                a = "[$a]" // a bare IPv6 literal must be bracketed in a URL
            }
            return a
        }
    }
}
