#!/usr/bin/env python3
"""A question about every book is asked of every book (#218).

`books()` is what the database and the pairing agree on. `q.booksWithRows()` is
every book there is anything filed under. The difference has cost something
four times now: #140 the backup, #166 the readable file, #172 the way back in
from a restore, and #218 the importer, where a card filed under a book the
pairing stopped naming was invisible to the question "is she already here", so
the person came in a second time under a second uid.

So the functions that have to see everything are checked here against the wide
question, and the ones that still ask the narrow one are written down with the
issue that tracks them. A function whose name promises everywhere and is in
neither list fails: that is the only way this stops being found four times.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OCRM = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/data/Ocrm.kt"

# Must ask the wide question. The name is not the test here - these are the
# four that were measured to be wrong and the two halves of the importer - so
# they are named, and dropping the wide question in any of them fails.
MUST_BE_WIDE = {
    "everything": "the readable archive (#166).",
    "backup": "the file that puts a new phone back (#140).",
    "restore": "the way back in, where a card matched against the wrong list arrives twice (#172).",
    "knownForImport": "is this person already here (#218).",
    "importPeople": "where to write what was ticked (#218).",
    "everyBookHere": "the shared answer every one of these asks.",
    # Widened in #219, each with a test, after one person and one note under a
    # book with rows and no pairing naming it were measured to be invisible to
    # all of them.
    "contactListEverywhere": "the list of everybody the app holds (#219).",
    "itemsOfKindEverywhere": "everything filed of one kind, and through it `allItemsEverywhere` (#219).",
    "peopleEverywhere": "every card, for the screens that count and remind (#219).",
    "personAnywhere": "a card by uid, and through it `knownAnywhere` (#219).",
    "itemsOfAnywhere": "everything filed about somebody (#219).",
    "recentsEverywhere": "who was looked at last, on the home screen and the share screen (#219).",
    "favoritesEverywhere": (
        "who somebody starred. A choice rather than a record, so losing it "
        "because a server stopped listing a book loses the choice (#219)."
    ),
    "orphansEverywhere": (
        "what is offered for deletion, and deleted by `removeOrphans`. Widened "
        "last of the three and only after `aliveUidsEverywhere`, so that a row "
        "filed beside the person it belongs to is never offered (#219)."
    ),
    "aliveUidsEverywhere": (
        "whose cards are still here. Widened first of the three, because a "
        "narrow answer here does not hide a row - it declares its owner "
        "missing, and a row whose owner is missing is offered for deletion "
        "(#219)."
    ),
}

# Promise everywhere and ask about no books, because the question is in the SQL
# and the SQL reads the whole table. Listed rather than silent: a read that asks
# nothing is right only while its query stays book-blind.
ASKS_NO_BOOKS = {
    "nameAnywhere": "`contactNameByUid` selects by uid alone, with no book in the where clause.",
}

# Promise everywhere in their name and still ask `books()`. Measured: one
# person and one note under a book with rows and no pairing naming it, and all
# six of the ones checked returned nothing. Tracked by #219, which also says
# why they are not one change: the reading ones can be widened, the home screen
# ones need a decision, and the two that decide what gets deleted need a device.
# Ask no books of their own because they hand the question to one that does.
# Named with what they must call, so that a rewrite which inlines the loop has
# to say which question it is asking.
DELEGATES_TO = {
    "allItemsEverywhere": "itemsOfKindEverywhere",
    "knownAnywhere": "personAnywhere",
}

# Empty, and the point of the gate is that it can only be filled on purpose:
# every one of the twelve named in #219 has been widened, so a read that
# promises everywhere and asks the pairing's list has to be written down here
# with the issue that tracks it before it can pass.
NARROW_FOR_NOW: set[str] = set()
TRACKED_BY = "#219"

problems = []
src = OCRM.read_text()

starts = [(m.start(), m.group(1)) for m in re.finditer(r"(?m)^\s*(?:internal |private )?fun (\w+)", src)]
bodies = {}
for i, (pos, name) in enumerate(starts):
    end = starts[i + 1][0] if i + 1 < len(starts) else len(src)
    bodies.setdefault(name, src[pos:end])


def inside(name: str, body: str) -> str:
    """The body without the line that declares it.

    `everyBookHere` would otherwise read as asking itself and could never
    fail - measured, by breaking it and watching the gate pass. Dropping the
    whole line is too much, and was measured too: a one-liner answers on the
    same line it is declared on, so `peopleEverywhere` read as asking nothing.
    Only the words `fun <name>` go.
    """
    return re.sub(rf"\bfun {re.escape(name)}\b", "", body)


def asks_wide(name: str, body: str) -> bool:
    body = inside(name, body)
    return "booksWithRows" in body or "everyBookHere" in body


def asks_about_books(name: str, body: str) -> bool:
    return asks_wide(name, body) or re.search(r"\bbooks\(\)", inside(name, body)) is not None


# A name in two lists is a decision taken twice and read once: the checks below
# look at the lists in order, so a function required to be wide and also listed
# as a known hole would be checked as wide and never noticed as both.
LISTS = {
    "MUST_BE_WIDE": set(MUST_BE_WIDE),
    "ASKS_NO_BOOKS": set(ASKS_NO_BOOKS),
    "DELEGATES_TO": set(DELEGATES_TO),
    "NARROW_FOR_NOW": set(NARROW_FOR_NOW),
}
for a in LISTS:
    for b in LISTS:
        if a < b:
            for both in sorted(LISTS[a] & LISTS[b]):
                problems.append(
                    f"`{both}` is in both `{a}` and `{b}`, which say opposite things about it: "
                    f"one list each, so that widening one of these means taking it out of the "
                    f"other ({TRACKED_BY})"
                )

for name, why in MUST_BE_WIDE.items():
    body = bodies.get(name)
    if body is None:
        problems.append(f"`{name}` cannot be found, and it is one of the ones that has to see every book (#218)")
        continue
    if not why.strip():
        problems.append(f"`{name}` is required to ask the wide question, with no reason given (#218)")
    if not asks_wide(name, body):
        problems.append(
            f"`{name}` no longer asks `booksWithRows()`, and it has to - {why} A book this phone has rows "
            f"in and the pairing does not name would be invisible to it, which is the defect "
            f"found in #140, #166, #172 and #218 (#218)"
        )

for name, to in DELEGATES_TO.items():
    body = bodies.get(name)
    if body is None:
        problems.append(f"`{name}` cannot be found, and it is written down as delegating to `{to}` (#219)")
        continue
    if to not in MUST_BE_WIDE:
        problems.append(f"`{name}` is written down as delegating to `{to}`, which is not required to ask the wide question (#219)")
    if to not in inside(name, body):
        problems.append(
            f"`{name}` promises everywhere and no longer goes through `{to}`, which is where the "
            f"question about every book was being asked for it: ask it here instead (#219)"
        )

# A read that asks nothing is only right while its query stays book-blind.
for name, why in ASKS_NO_BOOKS.items():
    body = bodies.get(name)
    if body is None:
        problems.append(f"`{name}` cannot be found, and it is written down as asking about no books (#219)")
    elif not why.strip():
        problems.append(f"`{name}` is written down as asking about no books, with no reason given (#219)")
    elif asks_about_books(name, body):
        problems.append(
            f"`{name}` asks about books now and is still written down as asking about none - {why} "
            f"Say which list it belongs in (#219)"
        )

# Anything else that promises everywhere has to be in one of the three lists.
for name, body in bodies.items():
    if name in MUST_BE_WIDE or name in ASKS_NO_BOOKS or name in DELEGATES_TO or not re.search(r"(Everywhere|Anywhere)$", name):
        continue
    if name in NARROW_FOR_NOW:
        # Still narrow on purpose, and tracked. If it has been widened since,
        # the list is simply out of date and should shrink.
        if asks_wide(name, body):
            problems.append(
                f"`{name}` asks the wide question now and is still listed as narrow: take it out "
                f"of `NARROW_FOR_NOW` and into `MUST_BE_WIDE`, so what has been widened cannot "
                f"quietly narrow again ({TRACKED_BY})"
            )
        continue
    if not asks_about_books(name, body):
        problems.append(
            f"`{name}` promises everywhere and asks about no books at all: either that is because "
            f"its query reads the whole table, in which case say so in `ASKS_NO_BOOKS`, or it is "
            f"reading one book and lying about it (#218)"
        )
    elif not asks_wide(name, body):
        problems.append(
            f"`{name}` promises everywhere and asks `books()`, which is not everywhere: either it "
            f"asks `everyBookHere()`, or it joins `NARROW_FOR_NOW` with the issue that tracks it "
            f"({TRACKED_BY}) (#218)"
        )

# The list is only honest while the issue is named in it.
gate = Path(__file__).read_text()
if not re.fullmatch(r"#\d+", TRACKED_BY) or TRACKED_BY not in gate or "NARROW_FOR_NOW" not in gate:
    problems.append(
        "the narrow list has lost the issue that tracks it: a list of known holes with nowhere "
        "to read about them is a list nobody will ever shorten (#218)"
    )

if problems:
    print("check-the-questions-about-every-book: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    f"check-the-questions-about-every-book: OK ({len(MUST_BE_WIDE)} asked of every book, "
    f"{len(ASKS_NO_BOOKS)} asking the whole table, {len(DELEGATES_TO)} handing the question on, "
    f"{len(NARROW_FOR_NOW)} still narrow and "
    f"tracked by {TRACKED_BY})"
)
