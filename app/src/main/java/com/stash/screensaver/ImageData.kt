package com.stash.screensaver

/** A single image to display: Stash id, full-image URL, and native pixel dimensions. */
data class ImageData(
    val id: String,
    val url: String,
    val width: Int,
    val height: Int
)
