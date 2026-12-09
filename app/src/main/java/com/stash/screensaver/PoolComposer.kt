package com.stash.screensaver

import kotlin.math.ceil
import kotlin.math.max

/**
 * Builds a weighted image pool. Runs one random sub-query per weighted criterion, taking roughly
 * weight% of the pool from each, unions and dedups by image id, then tops the batch up with a
 * generally-filtered query when the weights leave it short.
 *
 * Weights are independent, may sum past 100%, and criteria may overlap, so the realized
 * proportions are approximate by design.
 */
class PoolComposer(
    private val client: StashClient,
    private val config: AppConfig
) {
    suspend fun compose(poolSize: Int): List<ImageData> {
        val byId = LinkedHashMap<String, ImageData>()

        for (criterion in config.weightedCriteria) {
            if (criterion.weightPercent <= 0.0 || criterion.id <= 0) continue
            val take = max(1, ceil(criterion.weightPercent / 100.0 * poolSize).toInt())
            for (image in client.fetchByCriterion(config, criterion, take)) {
                byId[image.id] = image
            }
        }

        if (byId.size < poolSize) {
            for (image in client.fetchGeneral(config, poolSize)) {
                if (byId.size >= poolSize) break
                if (!byId.containsKey(image.id)) byId[image.id] = image
            }
        }

        return byId.values.shuffled()
    }
}
