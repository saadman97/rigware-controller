package com.rigware.controller

import org.junit.Assert.assertTrue
import org.junit.Test

/** WCAG 2.1 AA: 4.5 for text, 3 for things you must be able to see but not read. */
class SkinTest {
    private fun check(min: Double, vararg p: Triple<String, Int, Int>) { val bad = p.filter { Ink.contrast(it.second, it.third) < min }.map { "${it.first}: %.2f".format(Ink.contrast(it.second, it.third)) }; assertTrue("needs $min: $bad", bad.isEmpty()) }
    private fun Skin.grounds() = listOf("stage" to stage, "panel" to panel, "raised" to raised, "sheet" to sheet)
    private fun each(f: (Skin) -> Unit) { try { Skin.all.forEach { Ink.skin = it; f(it) } } finally { Ink.skin = Skin.STAGE } }

    @Test fun mainAndQuietTextReadsEverywhere() = each { s -> for ((n, g) in s.grounds()) check(4.5, Triple("${s.key} text on $n", s.text, g), Triple("${s.key} dim on $n", s.dim, g), Triple("${s.key} accent on $n", s.accent, g), Triple("${s.key} warn on $n", s.warn, g)) }
    @Test fun disabledTextCanStillBeSeen() = each { s -> check(3.0, Triple("${s.key} mute", s.mute, s.raised)) }
    @Test fun everyColourReadsAsText() = each { s -> s.palette.forEachIndexed { i, c -> for ((n, g) in s.grounds() + ("well" to s.well)) check(4.5, Triple("${s.key} ${s.names[i]} on $n", c, g)) } }
    @Test fun textOnColourReads() = each { s -> (s.palette.toList() + s.accent + s.warn + s.text).forEach { c -> check(4.5, Triple("${s.key} on ${Integer.toHexString(c)}", Ink.on(c), c)) } }
    @Test fun switchedOffKnobsAndTheirNumbersCanBeSeen() = each { s -> s.palette.forEachIndexed { i, c -> val off = Ink.off(c); check(3.0, Triple("${s.key} ${s.names[i]} off cap", off, s.panel)); check(4.5, Triple("${s.key} ${s.names[i]} off number", Ink.on(off), off)) } }
}
