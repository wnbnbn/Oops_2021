package com.localfeed.app.core

enum class HoloMaterial(val title: String) {
    AUTO("自动"),
    AURORA("极光"),
    PRISM("棱镜"),
    GALAXY("星河");

    fun nextManual(): HoloMaterial = when (this) {
        AUTO -> AURORA
        AURORA -> PRISM
        PRISM -> GALAXY
        GALAXY -> AUTO
    }
}

object HoloMaterialRules {
    fun resolve(requested: HoloMaterial, tierLevel: Int): HoloMaterial {
        if (requested != HoloMaterial.AUTO) return requested
        return when {
            tierLevel >= 5 -> HoloMaterial.GALAXY
            tierLevel >= 4 -> HoloMaterial.PRISM
            else -> HoloMaterial.AURORA
        }
    }
}

data class HoloRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

/** One geometry source for image layout, rounded clipping and every material layer. */
object HoloGeometry {
    fun content(
        width: Int,
        height: Int,
        paddingLeft: Int,
        paddingTop: Int,
        paddingRight: Int,
        paddingBottom: Int
    ): HoloRect {
        val left = paddingLeft.coerceIn(0, width.coerceAtLeast(0)).toFloat()
        val top = paddingTop.coerceIn(0, height.coerceAtLeast(0)).toFloat()
        val right = (width - paddingRight).coerceIn(left.toInt(), width.coerceAtLeast(0)).toFloat()
        val bottom = (height - paddingBottom).coerceIn(top.toInt(), height.coerceAtLeast(0)).toFloat()
        return HoloRect(left, top, right, bottom)
    }
}
