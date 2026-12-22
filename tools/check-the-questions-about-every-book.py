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
    "booksForMatching": "the shared answer the importer's two halves ask.",
}

# Promise everywhere in their name and still ask `books()`. Measured: one
# person and one note under a book with rows and no pairing naming it, and all
# six of the ones checked returned nothing. Tracked by #219, which also says
# why they are not one change: the reading ones can be widened, the home screen
# ones need a decision, and the two that decide what gets deleted need a device.
NARROW_FOR_NOW = {
    "contactListEverywhere", "recentsEverywhere", "favoritesEverywhere",
    "itemsOfKindEverywhere", "allItemsEverywhere", "aliveUidsEverywhere",
    "orphansEverywhere", "peopleEverywhere", "nameAnywhere", "knownAnywhere",
    "personAnywhere", "itemsOfAnywhere",
}
TRACKED_BY = "#219"

problems = []
src = OCRM.read_text()

starts = [(m.start(), m.group(1)) for m in re.finditer(r"(?m)^\s*(?:internal |private )?fun (\w+)", src)]
bodies = {}
for i, (pos, name) in enumerate(starts):
    end = starts[i + 1][0] if i + 1 < len(starts) else len(src)
    bodies.setdefault(name, src[pos:end])


def asks_wide(body: str) -> bool:
    # Without dropping the declaration line, `booksForMatching` reads as asking
    # itself and can never fail - measured, by breaking it and watching the gate
    # pass.
    inside = "\n".join(body.splitlines()[1:])
    return "booksWithRows" in inside or "booksForMatching" in inside


def asks_narrow(body: str) -> bool:
    return re.search(r"\bbooks\(\)", body) is not None


for name, why in MUST_BE_WIDE.items():
    body = bodies.get(name)
    if body is None:
        problems.append(f"`{name}` cannot be found, and it is one of the ones that has to see every book (#218)")
        continue
    if not why.strip():
        problems.append(f"`{name}` is required to ask the wide question, with no reason given (#218)")
    if not asks_wide(body):
        problems.append(
            f"`{name}` no longer asks `booksWithRows()`, and it has to - {why} A book this phone has rows "
            f"in and the pairing does not name would be invisible to it, which is the defect "
            f"found in #140, #166, #172 and #218 (#218)"
        )

# Anything else that promises everywhere has to be in one list or the other.
for name, body in bodies.items():
    if name in MUST_BE_WIDE or not re.search(r"(Everywhere|Anywhere)$", name):
        continue
    if name in NARROW_FOR_NOW:
        # Still narrow on purpose, and tracked. If it has been widened since,
        # the list is simply out of date and should shrink.
        if asks_wide(body):
            problems.append(
                f"`{name}` asks the wide question now and is still listed as narrow: take it out "
                f"of `NARROW_FOR_NOW`, so the list only ever gets shorter ({TRACKED_BY})"
            )
        continue
    if asks_narrow(body) and not asks_wide(body):
        problems.append(
            f"`{name}` promises everywhere and asks `books()`, which is not everywhere: either it "
            f"asks `booksWithRows()`, or it joins `NARROW_FOR_NOW` with the issue that tracks it "
            f"({TRACKED_BY}) (#218)"
        )
    elif not asks_narrow(body) and not asks_wide(body):
        problems.append(
            f"`{name}` promises everywhere and asks about no books at all: say which it means "
            f"(#218)"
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
    f"{len(NARROW_FOR_NOW)} still narrow and tracked by {TRACKED_BY})"
)
