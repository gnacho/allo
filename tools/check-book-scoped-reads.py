#!/usr/bin/env python3
"""Keeps the screens from quietly going back to reading one address book.

Ten bugs with one shape: #116, #119, #121, #123, #125, #127, #118, #130, #133
and #136. A screen answers a question about people - what is coming up, who is
starred, what did I lend out, whose pets are these - and reads `_book.value`,
so the answer is about whichever book happens to be open. Nothing crashes and
no test fails: the screen is simply wrong about what the phone has, and says so
with the confidence of an empty state.

They are not caught by the test suite because the suite tests `Ocrm`, and these
calls live in the composables. So this reads the screens instead, and the
exceptions are listed here with their reason rather than discovered one issue
at a time.

Each entry is a budget: how many book-scoped reads a screen is allowed, and
why. More than the budget fails - a new one was added. Fewer also fails, which
is the part that keeps this honest: fixing one makes you come and delete its
line, instead of leaving a reason behind that no longer describes anything.
"""

import pathlib
import re
import sys

SCREENS = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app")

# Reads that answer "in the book on screen". Their `…Everywhere` siblings are
# the ones a screen about the phone should be using.
SCOPED = re.compile(
    r"ocrm\.(itemsOfKind|itemsOf|contactList|people|allItems|orphans|recents|favorites|contactUids|nameOf|duplicates)\s*\("
)

ALLOWED = {
    ("ContactScreen.kt", "people"): (
        1,
        "the relationship picker: writing happens in the open book, so that is "
        "what it offers. Reading names is separate and uses peopleEverywhere (#133).",
    ),
    ("JournalScreen.kt", "itemsOfKind"): (
        1,
        "JOURNAL_ENTRY is bookScoped on purpose: an entry belongs to the book it "
        "was written in, not to the people mentioned in it.",
    ),
    ("JournalScreen.kt", "people"): (
        1,
        "mentions are picked from, and shown from, the same book as the entry, "
        "which is the book this screen is about.",
    ),
    ("DuplicatesScreen.kt", "duplicates"): (
        1,
        "two cards for one person are offered within the open book only: merging "
        "cards in two books is a move between books as well, which is out of "
        "scope on purpose (#338).",
    ),
    ("PeopleScreen.kt", "contactList"): (
        1,
        "the contacts tab is one address book with a picker on top of it. That "
        "is what the tab is.",
    ),
}


def main() -> int:
    if not SCREENS.is_dir():
        print(f"not found: {SCREENS} (run me from the repository root)")
        return 2

    found: dict[tuple[str, str], list[tuple[int, str]]] = {}
    for path in sorted(SCREENS.glob("*.kt")):
        for n, line in enumerate(path.read_text().splitlines(), 1):
            for m in SCOPED.finditer(line):
                found.setdefault((path.name, m.group(1)), []).append((n, line.strip()))

    problems = []
    for key, hits in sorted(found.items()):
        budget = ALLOWED.get(key, (0, ""))[0]
        if len(hits) > budget:
            where = "\n".join(f"      {n}: {text}" for n, text in hits)
            problems.append(
                f"  {key[0]} reads ocrm.{key[1]}(…) {len(hits)} time(s), {budget} allowed:\n{where}\n"
                f"      A screen about the phone reads the Everywhere sibling. If this one is\n"
                f"      really about the open book, say why in tools/check-book-scoped-reads.py."
            )

    for key, (budget, reason) in sorted(ALLOWED.items()):
        got = len(found.get(key, []))
        if got < budget:
            problems.append(
                f"  {key[0]} no longer reads ocrm.{key[1]}(…) {budget} time(s) but {got}.\n"
                f"      Good - now delete its entry from ALLOWED, so the list keeps meaning\n"
                f"      something. It currently claims: {reason}"
            )

    if problems:
        print("Book-scoped reads in the screens:\n")
        print("\n".join(problems))
        return 1

    total = sum(len(h) for h in found.values())
    print(f"check-book-scoped-reads: OK ({total} scoped reads, all accounted for)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
