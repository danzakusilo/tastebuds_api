package dev.danya.tastebuds.core.vibes

import kotlin.math.sqrt

/** How a work feels: a value from -1 to 1 on each [VibeAxis], where 0 also means that we don't know. */
class Feel internal constructor(
    internal val values: FloatArray,
) {
    init {
        require(values.size == VibeAxis.entries.size) { "a feel has ${VibeAxis.entries.size} values" }
    }

    private val length = sqrt(values.sumOf { it.toDouble() * it })

    operator fun get(axis: VibeAxis): Double = values[axis.ordinal].toDouble()

    /** 1 for the same feel, 0 for nothing in common, -1 for the opposite. */
    fun closenessTo(other: Feel): Double = values.indices.sumOf { values[it].toDouble() * other.values[it] } / (length * other.length)
}
