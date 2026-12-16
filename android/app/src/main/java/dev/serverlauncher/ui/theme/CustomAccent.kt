package dev.serverlauncher.ui.theme

import java.util.Locale
import kotlin.math.pow

private const val WHITE = 0xFFFFFF

internal fun parseAccent(input: String): Int? {
    val digits = input.removePrefix("#")
    if (digits.length != 6 || digits.any { it !in '0'..'9' && it !in 'A'..'F' && it !in 'a'..'f' })
        return null
    return digits.toIntOrNull(16)
}

internal fun Int.accentHex() = "#" + toString(16).padStart(6,'0').uppercase(Locale.ROOT)

internal data class AccentRoles(val action: Int, val onAction: Int, val link: Int)

internal fun accentRoles(rgb: Int, light: Boolean, surfaces: List<Int>): AccentRoles? {
    if (rgb !in 0..WHITE || surfaces.isEmpty()) return null
    val onAction = if (accentContrast(rgb,0) >= accentContrast(rgb,WHITE)) 0 else WHITE
    val end = if (light) 0 else WHITE
    fun passes(color: Int) = surfaces.all {
        // Test a slightly stronger tint than the shared selected and chip roles.
        accentContrast(color,it) >= 4.55 && accentContrast(color,accentBlend(it,color,49)) >= 4.55
    }
    if (passes(rgb)) return AccentRoles(rgb,onAction,rgb)
    if (!passes(end)) return null
    var lo = 0
    var hi = 255
    while (hi - lo > 1) {
        val mid = (lo + hi) / 2
        if (passes(accentBlend(rgb,end,mid))) hi = mid else lo = mid
    }
    return AccentRoles(rgb,onAction,accentBlend(rgb,end,hi))
}

internal fun accentBlend(from: Int, to: Int, amount: Int): Int {
    fun channel(shift: Int): Int {
        val a = (from shr shift) and 255
        val b = (to shr shift) and 255
        return ((a * (255 - amount) + b * amount + 127) / 255) shl shift
    }
    return channel(16) or channel(8) or channel(0)
}

internal fun accentContrast(first: Int, second: Int): Double {
    fun luminance(color: Int): Double {
        fun linear(shift: Int): Double {
            val v = ((color shr shift) and 255) / 255.0
            return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
        }
        return .2126 * linear(16) + .7152 * linear(8) + .0722 * linear(0)
    }
    val a = luminance(first)
    val b = luminance(second)
    return (maxOf(a,b) + .05) / (minOf(a,b) + .05)
}
