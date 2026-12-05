package com.danielealbano.androidremotecontrolmcp.data.model

private const val DEFAULT_WEBP_QUALITY = 75
private const val DEFAULT_JPEG_QUALITY = 70

/** Wire formats for MCP screen images. */
enum class ScreenshotFormat(
    val mimeType: String,
    val defaultQuality: Int,
) {
    WEBP("image/webp", DEFAULT_WEBP_QUALITY),
    JPEG("image/jpeg", DEFAULT_JPEG_QUALITY),
}
