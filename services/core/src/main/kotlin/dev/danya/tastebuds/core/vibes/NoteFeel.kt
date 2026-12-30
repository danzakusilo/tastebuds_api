package dev.danya.tastebuds.core.vibes

/** What somebody's text says about the feel of a work: a value from -1 to 1 on each [VibeAxis], and from 0 to 1 how clearly it says so. */
class NoteFeel internal constructor(
    internal val values: FloatArray,
    internal val sureness: FloatArray,
) {
    init {
        require(values.size == VibeAxis.entries.size && sureness.size == values.size) { "a feel has ${VibeAxis.entries.size} values" }
    }

    /**
     * How [work] feels to the one who wrote the text. Where the text says something, it counts more than what we know about the work,
     * and what it leaves out counts less, because it isn't what this person loves about it. Null when nothing is known.
     */
    fun on(work: Feel?): Feel? {
        val leftOut = 1 - sureness.max() * LESS
        val values = values.indices.map { values[it] * sureness[it] + (work?.values?.get(it) ?: 0f) * (1 - sureness[it]) * leftOut }
        return if (values.all { it == 0f }) null else Feel(values.toFloatArray())
    }

    private companion object {
        /** So much the rest of the work loses next to a text that is completely sure about something. */
        const val LESS = 0.5f
    }
}
