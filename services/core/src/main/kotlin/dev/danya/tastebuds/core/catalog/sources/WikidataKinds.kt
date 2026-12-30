package dev.danya.tastebuds.core.catalog.sources

import dev.danya.tastebuds.core.catalog.MediaKind

/**
 * What Wikidata calls our kinds. Its search finds the instances of a class but not those of its subclasses, so this lists
 * the classes that real titles have (checked on 2026-12-30 with 150 titles, from "Spirited Away" to "Serial").
 */
internal object WikidataKinds {
    const val SONG = "Q7366"

    private val classes: Map<MediaKind, List<String>> =
        mapOf(
            // film, animated, short, animated short, television, feature, documentary, animated feature
            MediaKind.FILM to listOf("Q11424", "Q202866", "Q24862", "Q17517379", "Q506240", "Q24869", "Q93204", "Q29168811"),
            // series, miniseries, animated television series, animated series, programme, web series, special
            MediaKind.TV to listOf("Q5398426", "Q1259759", "Q117467246", "Q581714", "Q15416", "Q526877", "Q1261214"),
            // television series, film, anime, original video animation
            MediaKind.ANIME to listOf("Q63952888", "Q20650540", "Q1107", "Q220898"),
            // video game, Pokémon pair, expansion
            MediaKind.GAME to listOf("Q7889", "Q116774927", "Q209163"),
            MediaKind.BOOK to
                listOf(
                    // literary work, written work, book, novel, novel series, book series, play
                    "Q7725634",
                    "Q47461344",
                    "Q571",
                    "Q8261",
                    "Q1667921",
                    "Q277759",
                    "Q116476516",
                    // manga series, manga, comic book series, comic, graphic novel, limited comic series, comic strip
                    "Q21198342",
                    "Q8274",
                    "Q14406742",
                    "Q1004",
                    "Q725377",
                    "Q3297186",
                    "Q21191134",
                    // light novel series, light novel, short story collection, poetry collection
                    "Q104213567",
                    "Q747381",
                    "Q1279564",
                    "Q12106333",
                ),
            // album, extended play
            MediaKind.MUSIC_ALBUM to listOf("Q482994", "Q169930"),
            // song, single. Most songs are a "musical work" in the form of a song.
            MediaKind.MUSIC_TRACK to listOf(SONG, "Q134556"),
            // musical work, dramatic musical work, choreographic work, ballet, opera
            MediaKind.MUSIC_WORK to listOf("Q105543609", "Q58483083", "Q58483088", "Q15079786", "Q1344"),
            // podcast, radio programme (many podcasts are only listed as that)
            MediaKind.PODCAST to listOf("Q24634210", "Q1555508"),
        )

    private val kindByClass = classes.flatMap { (kind, ids) -> ids.map { it to kind } }.toMap()

    fun of(wikidataClass: String): MediaKind? = kindByClass[wikidataClass]

    /** The part of a Wikidata search that limits it to [kinds]. */
    fun condition(kinds: Set<MediaKind>): String {
        val anyOf = kinds.flatMap { kind -> classes.getValue(kind).map { "P31=$it" } + EXTRA_CONDITIONS[kind].orEmpty() }
        val noSongs = MediaKind.MUSIC_WORK in kinds && MediaKind.MUSIC_TRACK !in kinds
        return "haswbstatement:" + anyOf.joinToString("|") + if (noSongs) " -haswbstatement:P7937=$SONG" else ""
    }

    private val EXTRA_CONDITIONS =
        mapOf(
            MediaKind.MUSIC_TRACK to listOf("P7937=$SONG"),
            // Whatever AniList has is anime, also when Wikidata calls it an animated film.
            MediaKind.ANIME to listOf("P8729"),
        )
}
