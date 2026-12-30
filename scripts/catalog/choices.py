"""What the starter catalogue takes and leaves out. This is taste, so change it when the result looks silly."""

from typing import NamedTuple


class Kind(NamedTuple):
    number: int
    """How many works we take."""
    looked_at: int
    """How many candidates we ask about. Some are unwanted, and most "musical works" are songs."""
    fewest_links: int
    """Works that fewer Wikipedia languages and sister projects cover are not even looked at."""
    classes: list[str]
    """What Wikidata calls such works. The names are in WikidataKinds.kt, except for those that are only here."""
    fewest_links_of_class: dict[str, int] = {}
    """For a class that needs more links than the others."""


KINDS = {
    "FILM": Kind(1150, 1200, 45, ["Q11424", "Q202866", "Q24862", "Q17517379", "Q506240", "Q24869", "Q93204", "Q29168811"]),
    "TV": Kind(450, 750, 20, ["Q5398426", "Q1259759", "Q117467246", "Q581714", "Q15416", "Q526877", "Q1261214"]),
    "ANIME": Kind(300, 450, 12, ["Q63952888", "Q20650540", "Q1107", "Q220898"]),
    "GAME": Kind(450, 650, 20, ["Q7889", "Q116774927", "Q209163"]),
    "BOOK": Kind(
        600,
        1200,
        25,
        [
            *["Q7725634", "Q47461344", "Q571", "Q8261", "Q1667921", "Q277759", "Q116476516", "Q21198342", "Q8274"],
            *["Q14406742", "Q1004", "Q725377", "Q3297186", "Q21191134", "Q104213567", "Q747381", "Q1279564", "Q12106333"],
            # play, short story, epic poem, poetry, novella, poem
            *["Q25379", "Q49084", "Q37484", "Q482", "Q149537", "Q5185279"],
            # holy book of Christianity: only this brings in the Bible
            "Q12910132",
        ],
    ),
    "MUSIC_ALBUM": Kind(350, 500, 20, ["Q482994", "Q169930"]),
    "MUSIC_TRACK": Kind(300, 500, 18, ["Q7366", "Q134556"]),
    # symphonic poem, musical composition
    "MUSIC_WORK": Kind(250, 1000, 8, ["Q105543609", "Q58483083", "Q58483088", "Q15079786", "Q1344", "Q207628", "Q2188189"]),
    # Radio programmes count only when they are famous. Otherwise they would crowd out the podcasts.
    "PODCAST": Kind(150, 300, 2, ["Q24634210", "Q1555508"], {"Q1555508": 9}),
}

# Classes, genres and forms of things that are no media to have a taste in, and wholes whose parts are listed one by one.
UNWANTED_CLASSES = {
    # Parts of holy books. The whole books stay.
    *["Q29154430", "Q215495", "Q34274", "Q6718887", "Q1054662"],  # book of the Bible, epistle, gospel, apocrypha, apocryphal gospel
    *["Q18813", "Q265283", "Q19786", "Q3086228", "Q14405870"],  # New Testament, letters of Paul, Old Testament, historical books
    *["Q5852633", "Q201410", "Q3620673", "Q34990", "Q162062"],  # canonical gospels, deuterocanonical books, apocrypha, Torah
    *["Q83367", "Q208190", "Q369042", "Q106046", "Q29334"],  # Tanakh, Ketuvim, pastoral epistles, synoptic gospels, Septuagint
    *["Q310756", "Q6559906", "Q7239036", "Q3627146"],  # the six books of hadith, psalm, prayers
    # Law and politics
    *["Q7755", "Q820655", "Q1414472", "Q1691434", "Q79700418", "Q1194894", "Q7048853", "Q62662439"],
    *["Q727002", "Q3497659", "Q116741026", "Q1144504", "Q2101619", "Q7281191"],
    # Reference works, magazines, websites, forgeries and hoaxes
    *["Q13136", "Q5292", "Q23622", "Q1002697", "Q35127", "Q190084", "Q2839017", "Q7958155", "Q8513"],
    # Anthems and chants
    *["Q23691", "Q22808060", "Q2489759", "Q7148059"],
    # Contests, prize ceremonies, news, charts and lists
    *["Q106594041", "Q60723717", "Q62584801", "Q16913666", "Q107655869", "Q35769", "Q868557", "Q1364556", "Q1358344"],
    *["Q373899", "Q4504495", "Q80096233", "Q14350", "Q43229", "Q163740", "Q17232649", "Q72398691"],
    # Pornography: hentai, shotacon, pornographic podcast
    *["Q172067", "Q597887", "Q106639851"],
    # Platforms and tools that are listed as games
    *["Q81989119", "Q122759350"],
}
UNWANTED_WORKS = {
    # Holy books that are parts or collections of others, and prayers, hymns and mantras that are listed as books
    *["Q18813", "Q19786", "Q29334", "Q732870", "Q210752", "Q51643", "Q235131", "Q1762323", "Q1369122", "Q864653"],
    *["Q279417", "Q743376", "Q210080", "Q597353", "Q728880", "Q623354", "Q1329536"],
    # Manuscripts, lists, inscriptions, church and state documents
    *["Q212180", "Q733492", "Q157082", "Q270860", "Q154483", "Q75561", "Q208571", "Q641178", "Q309061", "Q1377760", "Q779933"],
    # Textbooks and classifications
    *["Q200306", "Q286567", "Q849308", "Q29270", "Q81413", "Q427827"],
    # Not a work at all, or not of this kind: hexameter, picture book, a help page of Wikipedia, a cave, a law, a ringtone
    *["Q109548", "Q254554", "Q10786016", "Q110904767", "Q207281", "Q187715", "Q22738", "Q506207", "Q578401", "Q723407"],
    *["Q212495", "Q28572509", "Q20711488", "Q1008417", "Q51883198", "Q106827", "Q215386", "Q6803111"],
    # Propaganda of dictators, and songs of the Nazis or loved by them
    *["Q48244", "Q125469", "Q107790", "Q154059", "Q700867", "Q665353"],
    # Things that are holy but no books: a lamp, a cloth
    *["Q170476", "Q178331"],
    # Broadcasts of governments, exercises, and podcasts that few know outside the community of Wikipedia
    *["Q1723090", "Q832241", "Q957396", "Q12445223", "Q117815661", "Q136349779", "Q108885142"],
    *["Q22909772", "Q26763394", "Q27008413", "Q46859478", "Q47679517", "Q63974868"],
    # An anthem without that class
    "Q570327",
    # Television that also counts as a radio programme: Hockey Night in Canada, Buitenhof
    *["Q1808977", "Q2482092"],
    # Series that have the title, author and year of their first novel, with which they would become one work
    *["Q44523", "Q11679", "Q25169"],  # Twilight, The Hunger Games, The Hitchhiker's Guide to the Galaxy
    # Known to many Wikipedias only because one person wrote about it in all of them
    *["Q8172269", "Q16385821", "Q104750296", "Q11252497", "Q16494556", "Q81668633", "Q1207421"],
}
# Facts that say nothing about how a work feels
UNWANTED_TAGS = {
    # feature film, studio album, song, 3D film, musical hit
    *["Q24869", "Q208569", "Q7366", "Q229390", "Q1997853"],
    # How it was called or advertised: title for Spain, Hispanic America, Quebec, Argentina, Portugal, Brazil, Poland and France
    *["Q27847754", "Q27834579", "Q22101947", "Q106341285", "Q121422371", "Q121422399", "Q75837423", "Q78848552"],
    # episode title format, teaser campaign, tagline
    *["Q50649564", "Q619066", "Q1292193"],
    # Insulting, out of date, or a mistake: magical negro, transsexualism, child from dreamed sex relations, Drochia
    *["Q738600", "Q190965", "Q117211501", "Q2440155"],
    # explicit and other podcasts, in-app purchases, root detection, HDR, set in a future that is past, entries by mistake
    *["Q106588463", "Q106677578", "Q98177775", "Q99763488", "Q309254", "Q108284325", "Q131757497", "Q10162355", "Q54980267", "Q18733"],
}
# Pictures on Wikimedia Commons that are no covers: an old symbol of the podcast, a notice about a showing in a village,
# a screenshot of "Victorious"
UNWANTED_PICTURES = {
    "DEA_Patch_-_Cocaine_Intelligence_Unit.png",
    "Poster_Cine_Felix.jpg",
    "מתוך_הערך_ויקטוריוס_באנגלית_2013-12-02_16-28.jpg",
}
# Names that are misspelled in Wikidata
NAMES = {"Q29564107": "Billie Eilish"}
# Where the dates in Wikidata are those of a later edition, or wrong, or the description is about another work too
YEARS = {
    "Q703301": 1980,  # Doraemon: Nobita's Dinosaur
    "Q213841": 1999,  # A Series of Unfortunate Events
    "Q493574": 1826,  # The Last of the Mohicans
    "Q2572": 1975,  # Love of My Life
    "Q597273": 1973,  # Keep Yourself Alive
}
