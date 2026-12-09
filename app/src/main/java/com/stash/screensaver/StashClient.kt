package com.stash.screensaver

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

// Gson maps these onto the findImages reply. Stash mixes camelCase (findImages) with snake_case
// (visual_files) in the same document, so the field names are spelled exactly as they arrive.
private data class StashResponse(val data: StashData?, val errors: List<StashError>?)
private data class StashError(val message: String?)
private data class StashData(val findImages: FindImages?)
private data class FindImages(val images: List<StashImage>?)
private data class StashImage(val id: String?, val paths: StashPaths?, val visual_files: List<VisualFile>?)
private data class StashPaths(val image: String?)
private data class VisualFile(val width: Int, val height: Int)

private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .build()

/**
 * Talks to a Stash server's GraphQL endpoint: builds the image query from the configured
 * orientation / resolution / tag / studio filters, runs the per-criterion sub-queries the
 * weighted pool needs, and answers the settings screen's connection test.
 */
class StashClient(private val http: OkHttpClient = defaultHttpClient()) {

    /**
     * Human-readable description of the most recent failure (HTTP error, exception, or a GraphQL
     * errors array), or null if the last query succeeded. Lets the UI tell "query rejected:
     * unknown field X" apart from "server unreachable".
     */
    @Volatile
    var lastError: String? = null
        private set

    private val gson = Gson()

    /** Fetches a batch using the config's base filters. */
    suspend fun fetchImages(config: AppConfig): List<ImageData> =
        fetchGeneral(config, config.retrieveCount)

    /**
     * Fetches up to [count] images using the config's base filters. When the orientation is
     * "both", splits the batch by portraitPercent and runs the two halves in parallel — Stash's
     * orientation filter takes a single value, so one query cannot produce a controlled mix.
     */
    suspend fun fetchGeneral(config: AppConfig, count: Int): List<ImageData> {
        if (config.imageOrientation != "both") {
            return runQuery(config, wrapQuery(count, baseFilterBody(config, config.imageOrientation)))
        }

        val portraitPct = config.portraitPercent.coerceIn(0, 100)
        val portraitCount = (count * portraitPct / 100.0).roundToInt()
        val landscapeCount = count - portraitCount

        return coroutineScope {
            val portrait = async {
                if (portraitCount > 0) runQuery(config, wrapQuery(portraitCount, baseFilterBody(config, "portrait")))
                else emptyList()
            }
            val landscape = async {
                if (landscapeCount > 0) runQuery(config, wrapQuery(landscapeCount, baseFilterBody(config, "landscape")))
                else emptyList()
            }
            (portrait.await() + landscape.await()).shuffled()
        }
    }

    /** Fetches up to [count] images matching a single weighted criterion. */
    suspend fun fetchByCriterion(config: AppConfig, criterion: WeightedCriterion, count: Int): List<ImageData> {
        val body = orientationFragment(config.imageOrientation) + "\n" +
            RESOLUTION_FRAGMENT + "\n" +
            criterionFragment(config, criterion)
        return runQuery(config, wrapQuery(count, body))
    }

    /**
     * Connection check for the settings screen. Exercises the exact URL, method, and auth path
     * the screensaver uses (a GraphQL POST carrying the ApiKey header) — a plain GET of the web
     * root reports success even when the API key is wrong, because Stash serves its login page
     * with HTTP 200.
     */
    suspend fun testConnection(config: AppConfig): String = withContext(Dispatchers.IO) {
        val address = config.stashAddress.trim()
        try {
            val request = buildRequest(config, "query { version { version } }")
            http.newCall(request).execute().use { response ->
                if (response.code == 401 || response.code == 403) {
                    return@withContext "Server reached at $address but authentication failed (${response.code}) — check the API key."
                }
                if (!response.isSuccessful) {
                    return@withContext "Server reached at $address but error: ${response.code}"
                }

                val text = response.body?.string().orEmpty()
                val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
                    ?: return@withContext "Reached $address, but the reply was not JSON — is this a Stash server?"

                val errors = root.getAsJsonArray("errors")
                if (errors != null && errors.size() > 0) {
                    val message = runCatching { errors[0].asJsonObject.get("message").asString }.getOrNull()
                        ?: "unknown error"
                    return@withContext "Server reached at $address but GraphQL error: $message"
                }

                val version = runCatching {
                    root.getAsJsonObject("data").getAsJsonObject("version").get("version").asString
                }.getOrNull()
                if (version != null) "Success! Connected to $address (Stash $version)"
                else "Success! Connected to $address"
            }
        } catch (e: Exception) {
            "Error connecting to $address: ${e.localizedMessage ?: "Connection failed"}"
        }
    }

    private suspend fun runQuery(config: AppConfig, query: String): List<ImageData> = withContext(Dispatchers.IO) {
        try {
            http.newCall(buildRequest(config, query)).execute().use { response ->
                if (!response.isSuccessful) {
                    lastError = "HTTP ${response.code}"
                    Log.w(TAG, "query failed: $lastError")
                    return@withContext emptyList()
                }

                val text = response.body?.string().orEmpty()
                val parsed = runCatching { gson.fromJson(text, StashResponse::class.java) }.getOrNull()

                // A rejected GraphQL query arrives as HTTP 200 with an errors array and null
                // data; without this check it is indistinguishable from "no matching images".
                val errors = parsed?.errors
                if (!errors.isNullOrEmpty()) {
                    lastError = "query rejected: " + errors.joinToString("; ") { it.message ?: "unknown error" }
                    Log.w(TAG, lastError!!)
                    return@withContext emptyList()
                }

                lastError = null
                mapImages(parsed)
            }
        } catch (e: Exception) {
            lastError = e.localizedMessage ?: e.javaClass.simpleName
            Log.w(TAG, "query failed: ${e.message}")
            emptyList()
        }
    }

    private fun buildRequest(config: AppConfig, query: String): Request {
        val payload = gson.toJson(mapOf("query" to query))
        val builder = Request.Builder()
            .url(config.graphQlUrl)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .addHeader("Accept", "application/json")
        val key = config.apiKey.trim()
        if (key.isNotEmpty()) builder.addHeader("ApiKey", key)
        return builder.build()
    }

    private fun mapImages(response: StashResponse?): List<ImageData> {
        val images = response?.data?.findImages?.images ?: return emptyList()
        val result = ArrayList<ImageData>(images.size)
        for (image in images) {
            val url = image.paths?.image
            if (url.isNullOrEmpty()) continue
            val file = image.visual_files?.firstOrNull()
            result.add(ImageData(image.id ?: "unknown", url, file?.width ?: 0, file?.height ?: 0))
        }
        return result
    }

    companion object {
        private const val TAG = "StashScreensaver"
        private const val RESOLUTION_FRAGMENT =
            "resolution: { value: STANDARD_HD, modifier: GREATER_THAN }"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private fun wrapQuery(perPage: Int, imageFilterBody: String): String = """
            query {
              findImages(
                filter: { per_page: $perPage, sort: "random", direction: DESC }
                image_filter: {
                  $imageFilterBody
                }
              ) {
                images {
                  id
                  paths { image }
                  visual_files {
                    ... on ImageFile { width height }
                  }
                }
              }
            }
        """.trimIndent()

        private fun orientationFragment(orientation: String): String = when (orientation) {
            "portrait" -> "orientation: { value: PORTRAIT },"
            "landscape" -> "orientation: { value: LANDSCAPE },"
            else -> ""
        }

        /** Orientation + resolution + the user's tag/studio filters. */
        private fun baseFilterBody(config: AppConfig, orientation: String): String =
            orientationFragment(orientation) + "\n" + RESOLUTION_FRAGMENT + "\n" + galleriesFilter(config)

        /**
         * Filter fragment for one weighted criterion. Tags and studios filter through
         * galleries_filter; performers filter at gallery or image level depending on where the
         * library keeps its metadata. The user's excluded tags are injected into every criterion
         * query — weighting composes within the base filters, so a weighted image must still
         * honor content exclusions.
         */
        internal fun criterionFragment(config: AppConfig, criterion: WeightedCriterion): String {
            val excluded = parseIds(config.excludedTags)
            val excludedCsv = excluded.joinToString(",")

            return when (criterion.type) {
                CriterionType.PERFORMER -> {
                    if (config.useGalleryMetadata) {
                        // Libraries organized at the gallery level attach performers to galleries,
                        // not images — an image-level performer filter matches nothing there.
                        val tagsPart = if (excluded.isNotEmpty())
                            ",\n  tags: { modifier: EXCLUDES, value: [$excludedCsv] }" else ""
                        "galleries_filter: {\n  performers: { modifier: INCLUDES, value: [${criterion.id}] }$tagsPart\n},"
                    } else {
                        var body = "performers: { modifier: INCLUDES, value: [${criterion.id}] }"
                        if (excluded.isNotEmpty()) {
                            body += ",\ngalleries_filter: {\n  tags: { modifier: EXCLUDES, value: [$excludedCsv] }\n},"
                        }
                        body
                    }
                }
                CriterionType.STUDIO -> {
                    val depth = if (config.includeChildStudios) 99 else 0
                    val tagsPart = if (excluded.isNotEmpty())
                        ",\n  tags: { modifier: EXCLUDES, value: [$excludedCsv] }" else ""
                    "galleries_filter: {\n  studios: { modifier: INCLUDES, value: [${criterion.id}], depth: $depth }$tagsPart\n},"
                }
                CriterionType.TAG -> {
                    val excludesPart = if (excluded.isNotEmpty()) ", excludes: [$excludedCsv]" else ""
                    "galleries_filter: {\n  tags: { modifier: INCLUDES, value: [${criterion.id}]$excludesPart }\n},"
                }
            }
        }

        /** The user's included/excluded tag and studio filters, nested under galleries_filter. */
        private fun galleriesFilter(config: AppConfig): String {
            val included = parseIds(config.includedTags)
            val excluded = parseIds(config.excludedTags)
            val studios = parseIds(config.includedStudios)

            val content = StringBuilder()

            if (included.isNotEmpty() || excluded.isNotEmpty()) {
                val modifier = if (included.isNotEmpty()) "INCLUDES" else "EXCLUDES"
                val valuePart = if (included.isNotEmpty())
                    "value: [${included.joinToString(",")}]"
                else
                    "value: [${excluded.joinToString(",")}]"
                val excludePart = if (included.isNotEmpty() && excluded.isNotEmpty())
                    "\n    excludes: [${excluded.joinToString(",")}]" else ""
                content.append("tags: {\n    modifier: $modifier\n    $valuePart$excludePart\n  }")
            }

            if (studios.isNotEmpty()) {
                if (content.isNotEmpty()) content.append(",\n  ")
                val depth = if (config.includeChildStudios) 99 else 0
                content.append("studios: {\n    modifier: INCLUDES\n    value: [${studios.joinToString(",")}]\n    depth: $depth\n  }")
            }

            return if (content.isEmpty()) "" else "galleries_filter: {\n  $content\n},"
        }

        internal fun parseIds(csv: String): List<Int> =
            csv.split(',').mapNotNull { it.trim().toIntOrNull() }
    }
}
