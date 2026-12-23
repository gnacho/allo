#!/usr/bin/env python3
"""A move has to leave the source alone, and only its own failed writes may be undone (#89).

Moving a book copies every row into the other place and then flips the book's
transport. Two things must never happen quietly, and neither is caught by the
unit tests, because they are about what the code *could* do as it grows rather
than about what it does today:

1. The destination must be checked for existing rows before anything is
   written. The move refuses on a destination that already holds a history,
   rather than merging two of them.

2. The only deletes or removals in the move are the cleanup of the rows *this
   attempt* wrote, after a failure halfway. Nothing may delete the source - the
   old copy is left untouched by design - and nothing may delete a local row.

Both are checked on the shape of the source, not on behaviour: a delete of the
source would pass every test until somebody's server names a row differently.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TP = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/TransportMove.kt"

problems = []

if not TP.exists():
    print("CANNOT CHECK: the move does not live in TransportMove.kt any more.")
    print("If it was renamed, rename it here too; if it was dropped, delete this file.")
    sys.exit(2)

text = TP.read_text(encoding="utf-8")

# -- 1. The destination has to be asked whether it is empty -------------------

if not re.search(r"\bDESTINATION_NOT_EMPTY\b", text):
    print("CANNOT CHECK: TransportMove.kt has no DESTINATION_NOT_EMPTY refusal.")
    print("A move without one is free to write over whatever the destination already holds.")
    sys.exit(2)

# Both destinations are probed: the module's change log and the files listing.
if not re.search(r"\bchanges\s*\(", text) or not re.search(r"\blist\s*\(", text):
    problems.append(
        "The move does not ask the destination what it already holds. It must\n"
        "read the module's `changes(...)` and the files' `list(...)` and refuse\n"
        "with DESTINATION_NOT_EMPTY before writing anything."
    )

# -- 2. Deletes and removals only over what this attempt wrote ----------------

if not re.search(r"\bcleanup\b", text):
    print("CANNOT CHECK: TransportMove.kt has no cleanup helper to delete its own failed writes.")
    print("Without it a failure halfway cannot be told apart from a delete of the source.")
    sys.exit(2)

# The only delete and remove that may exist, both over the `written` list that
# holds exactly the rows this attempt got an answer for.
known = [
    "prm.delete(w.kind, w.remoteId)",
    "files.remove(root + w.remoteId",
]
stripped = text
for k in known:
    stripped = stripped.replace(k, "")

leftover = re.findall(r"\b(?:prm\s*\.\s*delete|files\s*\.\s*remove)\s*\(", stripped)
if leftover:
    problems.append(
        "The move deletes or removes from somewhere other than the rows this\n"
        "attempt wrote. The source is left untouched, so the only allowed deletes\n"
        "are the cleanup over `written`:\n"
        "    prm.delete(w.kind, w.remoteId)\n"
        "    files.remove(root + w.remoteId, null)\n"
        f"Found instead: {', '.join(leftover)}"
    )

# -- 3. Local rows are never deleted ------------------------------------------

if re.search(r"\bdeleteItem\s*\(", text):
    problems.append(
        "The move deletes a local row (`deleteItem`). A move copies and switches;\n"
        "the phone's rows keep their old names until every write has landed."
    )

# The pending-changes refusal counts only this book's ops (#328). The whole
# outbox includes rows in the phone's own book, which wait to be moved into an
# account and are never sent: refusing for them asked for a sync that could not
# clear it, under a Sync screen saying "0 changes pending".
if not re.search(r"\bpendingOps\s*\(\s*\)", text):
    print("CANNOT CHECK: TransportMove.kt no longer reads the outbox, so the pending refusal cannot be checked (#328).")
    sys.exit(2)
if re.search(r"\bpendingOps\s*\(\s*\)\s*\.\s*(isNotEmpty|isEmpty|size|count)\b", text):
    problems.append(
        "The move asks the whole outbox whether anything is pending. Rows in the phone's own\n"
        "book wait there for good, so any of them blocks every move with \"sync first\" (#328)."
    )
elif not re.search(r"\bopBook\s*\(", text):
    problems.append(
        "The move no longer works out which book a pending op is about (`opBook`): only this\n"
        "book's ops can make its rows differ from the source (#328)."
    )

# The Sync screen shows two moves one under the other (#324): this book's rows
# between the module and files, and the contacts kept only on this phone into
# the account. Both headings used to start with "Move" and neither said which
# book it was about - the second one is about a book that is not the open one.
# Each heading names what it is about, and neither is just another "Move".
STRINGS = {
    "en": ROOT / "composeApp/src/commonMain/composeResources/values/strings.xml",
    "es": ROOT / "composeApp/src/commonMain/composeResources/values-es/strings.xml",
}
NAMES = {
    "en": {"move_transport_title": "this book", "local_move_title": "only on this phone"},
    "es": {"move_transport_title": "esta libreta", "local_move_title": "solo en este móvil"},
}
for lang, path in STRINGS.items():
    if not path.exists():
        print(f"CANNOT CHECK: {path} is gone.")
        sys.exit(2)
    xml = path.read_text(encoding="utf-8")
    for key, must in NAMES[lang].items():
        said = re.search(rf'<string name="{key}">([^<]*)<', xml)
        if not said:
            print(f"CANNOT CHECK: `{key}` is missing from {lang}. If it was renamed, rename it here too.")
            sys.exit(2)
        heading = said.group(1)
        if must not in heading:
            problems.append(
                f"`{key}` ({lang}) no longer says {must!r}: the two moves on the Sync\n"
                f"screen are about different books, and the heading is what tells them apart (#324)."
            )
        if re.match(r"(Move|Moving|Mover|Llév)", heading):
            problems.append(
                f"`{key}` ({lang}) starts with a verb of moving again ({heading!r}): two\n"
                f"\"Move\" headings in a row read as one thing said twice (#324)."
            )

if problems:
    print("A move has to leave the source alone, and only its own failed writes may be undone:\n")
    for p in problems:
        print(f"  - {p}\n")
    sys.exit(1)

print("ok: the move checks the destination is empty and deletes only what it wrote, "
      "and both moves on the Sync screen say which book they are about")
