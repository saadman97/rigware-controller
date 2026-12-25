package com.rigware.controller

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Everything that makes a skin. Colours are named by their job, never by how they look, so each one can be checked for contrast.
 * round: rounded corners instead of the Rigware 45 degree cut. rim: a thin outline round every plate. dropX, dropY: the flat shadow, in dp.
 */
class Skin(
    val key: String, val title: String,
    val stage: Int, val panel: Int, val raised: Int, val sheet: Int, val well: Int, val edge: Int, val faint: Int, val shadow: Int, val scrim: Int,
    val text: Int, val dim: Int, val mute: Int, val accent: Int, val warn: Int, val palette: IntArray, val names: Array<String>,
    val round: Boolean, val rim: Boolean, val dropX: Float, val dropY: Float,
) {
    companion object {
        private fun c(v: Long) = v.toInt()
        private val NAMES = arrayOf("Purple", "Lime", "Pink", "Cyan", "Amber", "White", "Orange", "Blue")
        val STAGE = Skin("stage", "Stage", c(0xFF120A14), c(0xFF24162A), c(0xFF38253F), c(0xFF1B1020), c(0xFF000000), c(0xFF4A3352), c(0xFF2A1A31), c(0xFF000000), c(0xCC0A050B),
            c(0xFFEFE9F1), c(0xFFB3A1BA), c(0xFF8C7495), c(0xFFB7F03C), c(0xFFFF6FB0),
            intArrayOf(c(0xFFC58BE8), c(0xFFB7F03C), c(0xFFFF6FB0), c(0xFF5FDCEB), c(0xFFFFC94A), c(0xFFEFE9F1), c(0xFFFF8A4C), c(0xFF7FA6FF)), NAMES, round = false, rim = false, dropX = -2.4f, dropY = 3.2f)
        /** Deep colours, so the same colour reads as a filled button and as text on white. */
        val WHITE = Skin("white", "White", c(0xFFF1EFF3), c(0xFFFFFFFF), c(0xFFE9E5EC), c(0xFFFFFFFF), c(0xFFE4DFE7), c(0xFFCDC5D2), c(0xFFE2DDE5), c(0xFFD6CFDA), c(0x99120A14),
            c(0xFF1A121D), c(0xFF5C5063), c(0xFF85798C), c(0xFF5F1A69), c(0xFFB0125C),
            intArrayOf(c(0xFF7A3AA3), c(0xFF3A6B00), c(0xFFB0206A), c(0xFF00667A), c(0xFF835200), c(0xFF3B3040), c(0xFFA83E00), c(0xFF2A55BD)), NAMES.copyOf().also { it[1] = "Green"; it[5] = "Graphite" }, round = true, rim = true, dropX = 0f, dropY = 2f)
        val BLACK = Skin("black", "Black", c(0xFF000000), c(0xFF121212), c(0xFF242424), c(0xFF0D0D0D), c(0xFF000000), c(0xFF3C3C3C), c(0xFF1C1C1C), c(0xFF000000), c(0xCC000000),
            c(0xFFFFFFFF), c(0xFFA8A8A8), c(0xFF7D7D7D), c(0xFFFFFFFF), c(0xFFFF7AB6),
            intArrayOf(c(0xFFC79BF2), c(0xFFB7F03C), c(0xFFFF7AB6), c(0xFF6BE0EE), c(0xFFFFCF5C), c(0xFFFFFFFF), c(0xFFFF9459), c(0xFF8AB0FF)), NAMES, round = true, rim = true, dropX = 0f, dropY = 0f)
        val all = listOf(STAGE, WHITE, BLACK)
    }
}

/** The skin in use. */
object Ink {
    var skin = Skin.STAGE
    val STAGE get() = skin.stage; val PANEL get() = skin.panel; val RAISED get() = skin.raised; val SHEET get() = skin.sheet; val WELL get() = skin.well; val EDGE get() = skin.edge; val FAINT get() = skin.faint
    val SHADOW get() = skin.shadow; val HAZE get() = skin.text; val DIM get() = skin.dim; val MUTE get() = skin.mute; val LIME get() = skin.accent; val PINK get() = skin.warn
    val palette get() = skin.palette; val names get() = skin.names
    fun of(c: Control) = palette[c.color.coerceIn(0, palette.size - 1)]
    fun mix(a: Int, b: Int, t: Float): Int { fun m(s: Int): Int { val x = a shr s and 255; val y = b shr s and 255; return (x + (y - x) * t).toInt() shl s }; return (0xFF shl 24) or m(16) or m(8) or m(0) }
    /** A colour that is there but switched off. */
    fun off(c: Int) = mix(c, PANEL, .25f)
    private const val DARK = 0xFF120A14.toInt(); private const val LIGHT = 0xFFFFFFFF.toInt()
    /** Text that sits on a colour: near-black or white, whichever is easier to read there. */
    fun on(bg: Int) = if (contrast(bg, DARK) >= contrast(bg, LIGHT)) DARK else LIGHT
    private fun light(c: Int): Double { fun f(s: Int): Double { val v = (c shr s and 255) / 255.0; return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4) }; return .2126 * f(16) + .7152 * f(8) + .0722 * f(0) }
    /** WCAG contrast, 1 to 21. */
    fun contrast(a: Int, b: Int): Double { val x = light(a); val y = light(b); return (max(x, y) + .05) / (min(x, y) + .05) }
}
