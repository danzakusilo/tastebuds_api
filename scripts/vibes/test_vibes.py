"""Run with: python3 -m unittest discover -s scripts/vibes"""

import contextlib
import io
import json
import pathlib
import re
import tempfile
import unittest
from unittest import mock

import ask
import choose
import made_up
import measures
import page
import report
from axes import AXES, ROOT, RUBRIC, feels_by_table, works

SECRET = "sk-made-up-key"


class WithModel(unittest.TestCase):
    def setUp(self):
        self.model = made_up.Model()
        self.addCleanup(self.model.close)
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)
        self.pauses = []
        for patch in (
            mock.patch.multiple(ask, FOLDER=self.folder, ADDRESS=self.model.address),
            mock.patch.object(ask.time, "sleep", self.pauses.append),
            mock.patch.object(ask.os, "fsync"),
            mock.patch.multiple(report, FOLDER=self.folder, DOWNLOADS=self.folder),
            mock.patch.object(measures, "DRAWS", 100),
            mock.patch.dict(ask.os.environ, {ask.KEY: SECRET}),
        ):
            patch.start()
            self.addCleanup(patch.stop)

    def run_ask(self, reply: str = "yes") -> str:
        """Everything that the command prints, with the message that it ends with."""
        printed = io.StringIO()
        with contextlib.redirect_stdout(printed), contextlib.redirect_stderr(printed), mock.patch("builtins.input", return_value=reply):
            try:
                ask.main()
            except SystemExit as end:
                print(end, file=printed)
        return printed.getvalue()

    def report(self, judgement: dict | None = None) -> str:
        if judgement:
            (self.folder / "vibe-judgement.json").write_text(json.dumps(judgement))
        self.run_report()
        return (self.folder / "report.md").read_text()

    def run_report(self) -> str:
        printed = io.StringIO()
        with mock.patch("sys.argv", ["report.py"]), contextlib.redirect_stdout(printed):
            report.main()
        return printed.getvalue()

    def answers(self) -> ask.Answers:
        answers = ask.Answers(self.folder)
        answers.close()
        return answers

    def content(self) -> dict:
        return page.content(self.answers().by_work())


class TheWholeWay(WithModel):
    def advice(self, text: str) -> dict[str, str]:
        rows = (line.split(" | ") for line in text.splitlines() if line.startswith("| ") and "Axis" not in line)
        return {row[0].removeprefix("| "): row[-1] for row in rows}

    def test_a_random_axis_and_two_that_say_the_same_show_in_the_report(self):
        self.model.random_axis = "craft"
        self.model.same_axes = ("melancholy", "nostalgia")
        self.run_ask()
        text = self.report(made_up.judgement(self.content(), 60, 20))
        advice = self.advice(text)
        self.assertIn("Drop. The model doesn't give the same answer twice.", advice["craft"])
        # The person agrees with melancholy, and nostalgia only repeats it.
        self.assertRegex(advice["nostalgia"], "Drop|Merge")
        self.assertIn("melancholy and nostalgia: 1.00", text)
        self.assertIn("Keep.", advice["melancholy"])
        self.assertIn("**The model can describe all works.**", text)
        self.assertNotIn("We can't say yet", text)

    def test_without_a_person_the_report_says_that_it_does_not_know(self):
        self.run_ask()
        text = self.report()
        self.assertIn("**Too few judgements to say", text)
        self.assertEqual(set(self.advice(text)), set(AXES))
        self.assertNotIn("Keep.", text)

    def test_a_person_who_feels_the_opposite_makes_an_axis_drop(self):
        self.run_ask()
        judgement = made_up.judgement(self.content(), 40, 0)
        for feel in judgement["feel"].values():
            feel["humor"] *= -1
        self.assertIn("Drop. The person sees it differently.", self.advice(self.report(judgement))["humor"])

    def test_a_person_who_feels_as_the_table_of_words_makes_the_model_lose(self):
        self.run_ask()
        words = {work: dict(zip(AXES, (value * 10 for value in feel))) for work, feel in feels_by_table()[1].items() if feel}
        text = self.report(made_up.judgement(self.content(), 60, 20, words))
        self.assertIn("**Don't pay for describing all works yet.**", text)
        self.assertEqual(text.count("The model is worse."), 2)

    def test_a_yes_needs_enough_axes_that_could_be_checked(self):
        self.run_ask()
        judgement = made_up.judgement(self.content(), 60, 20)
        for checked, expected in ((15, "**The model can describe all works.**"), (3, "**Not yet.**")):
            for feel in judgement["feel"].values():
                for axis in list(AXES)[checked:]:
                    feel.pop(axis, None)
            text = self.report(judgement)
            self.assertIn(expected, text)
            self.assertRegex(text, r"show no reasons from them: .*craft\.\n")

    def test_the_newest_judgement_counts_and_the_report_says_which_one_that_is(self):
        self.run_ask()
        for name, saved, number in (("", "2026-12-31 18:00:00", 14), ("-2", "2026-12-31 09:00:00", 13), (" (1)", "2026-12-30 23:00:00", 12)):
            judgement = {**made_up.judgement(self.content(), number, 2), "saved": saved}
            (self.folder / f"vibe-judgement{name}.json").write_text(json.dumps(judgement))
        self.assertIn("Read 14 works and 6 groups, saved on 2026-12-31 18:00:00", self.run_report())
        self.assertIn("how 14 of them feel to them and judged 6 groups", (self.folder / "report.md").read_text())

    def test_there_is_no_report_while_questions_are_open(self):
        with mock.patch.object(ask, "LIMIT", ask.DOLLAR // 25):
            self.run_ask()
        self.assertGreater(len(self.answers().by_work()), 0)
        with self.assertRaisesRegex(SystemExit, r"hasn't answered \d+ questions yet"):
            self.run_report()

    def test_a_model_that_knows_no_work_is_a_result_too(self):
        with mock.patch.object(made_up.Model, "answer", lambda model, _: model.message(dict.fromkeys(AXES, 0))):
            self.run_ask()
        with self.assertRaisesRegex(SystemExit, "could describe none of the 150 works"):
            self.run_report()

    def test_the_judgement_of_another_page_is_refused(self):
        self.run_ask()
        with self.assertRaises(SystemExit):
            self.report({**made_up.judgement(self.content(), 1, 0), "page": "another"})

    def test_the_page_says_nothing_about_where_neighbours_come_from(self):
        self.run_ask()
        text = (self.folder / "page.html").read_text()
        self.assertIsNone(re.search(r"\b(model|table|words|chance|random)\b", text, re.IGNORECASE))
        self.assertNotRegex(text, r"(src|href)=|https?://")


class Money(WithModel):
    def test_an_interrupted_run_goes_on_without_paying_twice(self):
        self.model.failures = [(200, {}, self.model.message(made_up.feel_of(""), "refusal"))]
        real_send, calls = ask.send, []

        def send(*arguments):
            calls.append(arguments)
            if len(calls) == 100:
                raise KeyboardInterrupt
            return real_send(*arguments)

        with mock.patch.object(ask, "send", send):
            self.assertIn("won't be paid again", self.run_ask())
        before = self.answers().spent
        self.assertIn("Open this page", self.run_ask())
        self.assertEqual(len(self.model.answered), ask.ROUNDS * len(works()))
        self.assertGreater(self.answers().spent, before)
        self.assertNotIn("Spent", self.run_ask())

    def test_a_request_that_nobody_knows_the_end_of_counts_with_its_highest_price(self):
        answers = ask.Answers(self.folder)
        answers.before("Q1/1", 1234)
        answers.close()
        with (self.folder / "answers.jsonl").open("a") as file:
            file.write('{"outcome": "RE')
        self.assertEqual(self.answers().spent, 1234)

    def test_nothing_is_asked_without_a_yes(self):
        printed = self.run_ask("no")
        self.assertRegex(printed, r"450 questions .* cost \$0\.\d\d at most")
        self.assertEqual(self.model.requests, [])

    def test_the_limit_holds_when_the_model_reports_more_tokens_than_it_can_have_used(self):
        self.model.usage = {**made_up.USAGE, "output_tokens": 33_333}
        self.assertIn("Stopped, because the next question could go over the limit", self.run_ask())
        self.assertLessEqual(self.answers().spent, ask.LIMIT)
        self.assertGreater(self.answers().spent, ask.LIMIT * 0.95)

    def test_what_can_be_used_by_nobody_is_paid_at_most_twice(self):
        too_big = self.model.message({axis: 11 for axis in AXES})
        cut_off = self.model.message(made_up.feel_of(""), "max_tokens")
        self.model.failures = [(200, {}, too_big), (200, {}, cut_off)]
        self.assertIn("1 works are left out", self.run_ask())
        self.assertEqual(len(self.model.requests), ask.ROUNDS * len(works()) + 1)


class Failures(WithModel):
    def test_the_key_is_in_no_output_and_no_file(self):
        echo = json.dumps({"error": {"message": f"wrong key {SECRET}"}}).encode()
        elsewhere = {"Location": f"{self.model.address}/elsewhere"}
        for status, headers in ((401, {}), (400, {}), (500, {}), (307, elsewhere), (200, {})):
            self.model.failures = [(status, headers, echo)] * 5
            printed = self.run_ask()
            self.assertNotIn(SECRET, printed)
        for path in self.folder.iterdir():
            self.assertNotIn(SECRET, path.read_text())
        self.assertEqual(self.model.requests[0][0]["Authorization"], f"Bearer {SECRET}")

    def test_a_key_that_no_header_can_hold_is_not_printed(self):
        with mock.patch.dict(ask.os.environ, {ask.KEY: f"{SECRET}\nmore"}):
            self.assertNotIn(SECRET, self.run_ask())

    def test_it_waits_when_the_model_has_too_much_to_do(self):
        self.model.failures = [(429, {"retry-after": "7"}, b""), (529, {}, b"")]
        self.assertIn("Open this page", self.run_ask())
        self.assertEqual(self.pauses, [7, ask.PAUSES[1]])

    def test_it_gives_up_when_the_model_stays_away(self):
        self.model.failures = [(500, {}, b"")] * 10
        self.assertIn("Run this again later", self.run_ask())
        self.assertEqual(len(self.model.requests), len(ask.PAUSES) + 1)
        self.assertGreater(self.answers().spent, 0)


class Works(unittest.TestCase):
    def test_a_creator_and_a_title_count_once(self):
        def work(identifier, kind, title, creator, year=2000):
            return {"id": identifier, "kind": kind, "title": title, "creators": [creator], "year": year}

        catalog = [
            work("Q1", "FILM", "Dune", "A"),
            work("Q2", "FILM", "Heat", "A"),
            work("Q3", "FILM", "Tomorrow", "B", choose.NEWEST + 1),
            work("Q1845", "FILM", "Left out", "C"),
            work("Q4", "BOOK", "Children of Dune", "D"),
            work("Q5", "BOOK", "Emma", "A"),
        ]
        self.assertEqual([found["id"] for found in choose.choose(catalog)], ["Q1", "Q5"])

    def test_the_rubric_has_the_axes_of_the_service_and_no_work_that_we_ask_about(self):
        enum = (ROOT / "services/core/src/main/kotlin/dev/danya/tastebuds/core/vibes/VibeAxis.kt").read_text()
        self.assertEqual([axis.lower() for axis in re.findall(r"^    ([A-Z]+),$", enum, re.MULTILINE)], list(AXES))
        examples = re.findall(r'"(.+?)"', RUBRIC.split("# Examples")[1])
        self.assertEqual({work["title"] for work in works()} & set(examples), set())


class Measures(unittest.TestCase):
    def test_order_counts_only_works_that_the_person_put_differently(self):
        self.assertEqual(measures.right_order([(1, 5), (1, 1), (0, 2)]), 0.5)
        self.assertEqual(measures.right_order([(1, 5), (-1, 5)]), 0.5)
        self.assertIsNone(measures.right_order([(0, 1), (0, 2)]))

    def test_reliability_is_the_share_that_repeats(self):
        self.assertEqual(measures.reliability([[1, 1, 1], [5, 5, 5]]), 1)
        self.assertLess(measures.reliability([[1, 5], [5, 1], [1, 5]]), 0)
        self.assertIsNone(measures.reliability([[2, 2], [2, 2]]))


if __name__ == "__main__":
    unittest.main()
