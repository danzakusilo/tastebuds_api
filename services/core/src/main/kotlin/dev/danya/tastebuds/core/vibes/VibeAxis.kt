package dev.danya.tastebuds.core.vibes

/**
 * What the feel of a work is measured on, the same for every kind of media (docs/PLAN.md §5.1). Stored vectors have one value
 * from -1 to 1 for each, in this order. The names are used in `vibes/words.txt`.
 */
enum class VibeAxis {
    /** Quiet to loud and lively. */
    ENERGY,

    /** Slow to fast. */
    PACE,

    /** Bleak to joyful. */
    VALENCE,

    /** Calm to tense. */
    TENSION,

    /** Light-hearted to aching. */
    MELANCHOLY,

    /** Cold to warm and close. */
    WARMTH,

    /** Simple to dense. */
    DENSITY,

    /** Bare to lush. */
    TEXTURE,

    /** Told in one line to fragmented. */
    STRUCTURE,

    /** Down to earth to fantastical. */
    FANTASY,

    /** Intimate to epic. */
    SCALE,

    /** Serious to funny. */
    HUMOR,

    /** Unromantic to romantic. */
    ROMANCE,

    /** Familiar to strange. */
    STRANGENESS,

    /** Forward-looking to nostalgic. */
    NOSTALGIA,

    /** Content first to form first. */
    CRAFT,
}
