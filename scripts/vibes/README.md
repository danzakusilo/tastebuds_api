# Checking the 16 axes

Tastebuds compares how works feel, as values on 16 axes such as energy or warmth. Until now the values come from a table of
words. A language model could describe all works better, but that costs money and decides every pick. These scripts find out
first whether its values mean anything: whether it says the same when it is asked again, whether a person agrees, whether some
axes say the same as others, and whether it does better than the table of words.

It needs Python 3.10 or newer, and nothing else.

## What to do

1. Ask the model about [150 works](works.json), three times each. This says what it costs at most, and asks before it starts.
   ```bash
   read -rs TASTEBUDS_ANTHROPIC_APIKEY && export TASTEBUDS_ANTHROPIC_APIKEY   # paste the key and press Enter
   scripts/vibes/ask.py
   ```
   All runs together stop before a dollar. When a run is interrupted, start it again: what is answered is kept and isn't paid again.
2. Open `docs/research/vibe-axes/page.html` in a browser and answer its questions. That takes about 30 minutes. The browser keeps what
   you enter. At the end, click "Save to a file".
3. Write the report:
   ```bash
   scripts/vibes/report.py
   ```
   It takes the newest file that the page has saved in `~/Downloads`, and says which one, from when, and how much is in it. When your
   browser saves elsewhere, write the file behind the command. The report is `docs/research/vibe-axes/report.md`. Read "What follows" first.
4. Commit `answers.jsonl` and `report.md`. The page isn't committed, because it can be made again for free. The file with the judgement
   says what one person knows and feels, so keep it to yourself.

When the report says that there were too few judgements, open the page again, go on, save, and repeat step 3.

## What the person is asked

- **Which of the 150 works they know.**
- **How 18 of them feel**, with 16 questions each: this end, that end, or neither. The order of the questions is mixed.
- **Which works feel alike.** Up to 30 times they see a work beside three others that they know, of other kinds, and say how many of
  them feel like it. For each of 10 works the three come once from the model, once from the table of words, and once from a
  random draw, because without that nobody knows how many would fit by accident. The page doesn't say which is which.

## What is good enough

[thresholds.py](thresholds.py) has the limits, each with its reason. They were written down before anybody had seen an answer. Don't
change them after a run, or the result means nothing.

## Changing something

- **[rubric.md](rubric.md)** tells the model what the axes mean, with examples that aren't among the 150 works. After a change
  all works are asked again. What the old answers cost still counts for the limit of a dollar, so for another round move `answers.jsonl`
  away first.
- **[works.json](works.json)** was chosen once with `choose.py`, whose rule is at its top. Leave it, or old results can't be compared.
- **[words.json](words.json)** has the feel of the 150 works according to the table of words, computed by the service's own
  code. When the first line of `vibes/words.txt` has a new version, run
  `./gradlew :services:core:classes` and `scripts/vibes/words.py`.
- **Tests:** `python3 -m unittest discover -s scripts/vibes`. They use a made-up model and no key.
