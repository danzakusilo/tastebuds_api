# The starter catalogue

`works.jsonl` has the well-known works that every installation knows before anyone has searched, one per line. The
`migrate` command loads it after the migrations ([how](../../../../../../../docs/deploy/DATABASE.md#the-starter-catalogue)),
and so does a local run at its start.

- **Made on:** 2026-12-30, by [`scripts/catalog/starter.py`](../../../../../../../scripts/catalog/starter.py)
- **Source:** [Wikidata](https://www.wikidata.org), whose data is in the public domain
  ([CC0](https://creativecommons.org/publicdomain/zero/1.0/)). The file has only addresses of covers, no pictures. For books
  they come from Open Library, for anime from AniList and for albums from the Cover Art Archive. Some old films have a
  poster on Wikimedia Commons. Logos are left out, because many of them can't be seen on the app's dark pages.
  The ids of TMDB and IGDB are from Wikidata as well, and nothing else of these two is in the file.
- **Chosen by** the number of Wikipedia languages and sister projects that cover a work, with a number of works for each
  kind. What is left out, and why, is in [`choices.py`](../../../../../../../scripts/catalog/choices.py).

## Make a new one
```bash
scripts/catalog/starter.py --user-agent "media-catalog/1.0"
```
It needs only Python and takes about an hour, because it asks slowly. When Wikidata refuses, it stops. Run it again later:
it keeps the answers in `build/starter-catalog` and goes on from there. Delete that folder first when you want fresh data.
Look through the result kind by kind before you commit it, and change the date above.

Another version of the file reaches a database with the next `migrate`. It adds and updates works and never removes one,
because people's takes may point to it. What it says about a work replaces what was there, also when it leaves something out.
Only a cover from a source other than Wikidata stays when the file has none, and an id for TMDB or IGDB.
Live answers of the sources only add what the file doesn't have.

## A line
| Field | Meaning |
|---|---|
| `id` | Id in Wikidata |
| `kind` | One of our kinds of media |
| `title` | English title, or the one that Wikidata gives for all languages |
| `links` | Number of Wikipedia languages and sister projects, from which we estimate how well known it is |
| `year`, `creators`, `description` | When they are known. The creators are those of the kind: directors, authors, performers, ..., in the order of Wikidata. A song that many people sing has its writers instead, and singers of covers are left out. A work that came out decades after it was written has the year when it was written |
| `tags` | What says something about its feel, the most telling first: genres, form, movement, key, instruments, subjects, motifs, setting, period, audience. Music, books and podcasts with fewer than three also get up to three genres or movements that at least two other works of the first person behind them have. Classical works, plays, novellas and short stories get only movements, because their genre is about that one work |
| `ids` | Ids of the same work in the other sources, so that their answers join this work |
| `tmdb`, `igdb` | Where the worker asks for a picture: of a film or series at TMDB (`movie/603`, `tv/1396`), and of a game at IGDB. These ids join no works. Of several, it is the shortest one, because later editions have longer ids |
| `cover` | Address of a cover, only from servers that the app loads pictures from |
| `titles` | Other titles and names. A search finds these too |
