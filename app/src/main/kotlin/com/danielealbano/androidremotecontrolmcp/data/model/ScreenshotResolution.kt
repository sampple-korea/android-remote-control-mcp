package com.danielealbano.androidremotecontrolmcp.data.model

private const val LOW_EDGE_PX = 480
private const val MEDIUM_EDGE_PX = 700
private const val HIGH_EDGE_PX = 1280

/** Maximum long edge of an encoded screen image, in pixels. */
enum class ScreenshotResolution(
    val maxDimensionPx: Int,
) {
    LOW(LOW_EDGE_PX),
    MEDIUM(MEDIUM_EDGE_PX),
    HIGH(HIGH_EDGE_PX),
}
