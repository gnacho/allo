#!/usr/bin/env python3
"""The mirror writes the whole card, and notices when it changes (#204).

The setting says it writes these people into the phone's address book so they
turn up in Contacts and in the dialer. Measured with it on: somebody with a
street, a site and a name she goes by arrived in the phone as a name, two
numbers and two addresses, and nothing said the rest had stayed behind. The
street was one this app had read out of the phone's own book in the first
place.

Four things have to hold at once, and each one alone fails silently:

- the card the mirror builds carries everything the app shows about somebody,
- the fingerprint covers it, or a field reaches the phone only on the day the
  card changes for another reason,
- the writer turns it into a row,
- and the row count stays exact, because a batch over the provider's five
  hundred operations throws and that failure is swallowed on purpose - a
  guess that is too low loses a whole batch of people quietly.

The field list is read from `Mirror.Card` rather than kept here, so a field
added to it has to be carried through all four.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MIRROR = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Mirror.kt"
WRITER = ROOT / "composeApp/src/androidMain/kotlin/club/cloudless/allo/app/ContactsMirror.kt"
EXPORT = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Export.kt"

# The row each field becomes in the phone's address book.
AS_A_ROW = {
    "displayName": "CommonDataKinds.StructuredName",
    "given": "CommonDataKinds.StructuredName",
    "family": "CommonDataKinds.StructuredName",
    "phones": "CommonDataKinds.Phone",
    "emails": "CommonDataKinds.Email",
    "birthday": "CommonDataKinds.Event",
    "organization": "CommonDataKinds.Organization",
    "note": "CommonDataKinds.Note",
    "addresses": "CommonDataKinds.StructuredPostal",
    "websites": "CommonDataKinds.Website",
    "nickname": "CommonDataKinds.Nickname",
}
# How the app's own fields are named on a mirrored card, for the one rule that
# compares the two. `cadence` is this app's reason to exist and no address book
# has anywhere to put it; `uid` is the key the row is found again by, and it is
# written as SOURCE_ID rather than as something about a person.
AS_THE_ARCHIVE_CALLS_IT = {"name": "displayName"}
NOT_IN_AN_ADDRESS_BOOK = {"cadence", "uid"}

problems = []


def no_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return "\n".join(re.sub(r"//.*$", "", line) for line in text.splitlines())


def fields_of(text, name):
    block = re.search(rf"data class {name}\((.*?)\n    \)", text, re.S)
    return re.findall(r"(?m)^\s*val (\w+):", no_comments(block.group(1))) if block else []


mirror = MIRROR.read_text()
writer = no_comments(WRITER.read_text())
card_fields = fields_of(mirror, "Card")
archive = fields_of(EXPORT.read_text(), "Person")

if not card_fields:
    problems.append("`Mirror.Card` cannot be read (#204)")

# 1. Everything the app says it knows about a person is on the card it writes
#    into the phone, or is listed above as something no address book holds.
for field in archive:
    if field in NOT_IN_AN_ADDRESS_BOOK:
        continue
    wanted = AS_THE_ARCHIVE_CALLS_IT.get(field, field)
    if wanted not in card_fields:
        problems.append(
            f"`{field}` is in the archive and not on the card the mirror builds: the Contacts "
            f"app would show half a person, and nothing says which half (#204)"
        )

# 2. The fingerprint covers every field of the card. This is the quiet one:
#    the mirror only writes when the fingerprint differs, so a field outside it
#    is a field that reaches the phone by accident or not at all.
print_fp = re.search(r"val fingerprint: String\s*\n\s*get\(\) = buildString \{(.*?)\n            \}", mirror, re.S)
if not print_fp:
    problems.append("`Card.fingerprint` cannot be read, and it is what decides whether anything is written (#204)")
else:
    body = no_comments(print_fp.group(1))
    for field in card_fields:
        # The uid is not something about a person that could change: it is how
        # the row is found again at all, written as SOURCE_ID. A card with a
        # different uid is a different row rather than an edited one.
        if field == "uid":
            continue
        if not re.search(rf"\b{field}\b", body):
            problems.append(
                f"`{field}` is not in the fingerprint: the mirror writes only when the "
                f"fingerprint changes, so editing it alone would never reach the phone (#204)"
            )

# 3. And each one is actually written as a row of the kind the address book
#    keeps it in. Two halves, because either alone passes a break: the row of
#    that kind is registered, and `insert` reads the field to fill it.
#
#    Looking for the name of the kind anywhere in the file is not enough - the
#    `withValue` lines inside the block mention it half a dozen times, so
#    pointing the postal loop at an empty list still read as fine. Found by
#    breaking it on purpose, the same way the importer's gate was wrong.
insert = re.search(r"private fun insert\(.*?\n    private fun ", writer, re.S)
if not insert:
    problems.append("`insert` cannot be read, and it is what turns a card into rows (#204)")
else:
    body = insert.group(0)
    for field, kind in AS_A_ROW.items():
        if field not in card_fields:
            continue
        if f"data({kind}.CONTENT_ITEM_TYPE)" not in body:
            problems.append(
                f"nothing writes a `{kind}` row: `{field}` is carried to the writer and dropped "
                f"there, which looks right from everywhere except the phone (#204)"
            )
        elif not re.search(rf"card\.{field}\b", body):
            problems.append(
                f"`insert` never reads `card.{field}`: the row it belongs in may well be written "
                f"from something else, and that field reaches nobody's phone (#204)"
            )

# 4. The row count is exact. It used to be a guess of eight a card, which a
#    card with two addresses and a website passes.
# Up to a blank line or the end of the object, because it may well be the last
# thing in the file - looking for a blank line alone found nothing and read as
# the function being gone.
rows = re.search(r"private fun rows\(card: Mirror\.Card\): Int =((?:.*\n)*?)(?:\n|\})", writer)
if not rows:
    problems.append(
        "`rows` is gone: the batch is cut by it, and the provider throws over five hundred "
        "operations - swallowed here, so a whole batch of people would go missing quietly (#204)"
    )
else:
    counted = rows.group(1)
    for field in card_fields:
        if field in ("uid",):
            continue
        if not re.search(rf"\b{field}\b", counted):
            problems.append(f"`{field}` is not counted in `rows`, so a batch can run past the provider's limit (#204)")

if re.search(r"chunked\(BATCH / ROWS_PER_CARD\)", writer):
    problems.append(
        "the batch is cut by a guess of rows a card again: a card now carries addresses, "
        "websites and a nickname, and the guess being low loses the batch in silence (#204)"
    )

if problems:
    print("check-mirror-writes-the-whole-card: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-mirror-writes-the-whole-card: OK (the card carries everything, the fingerprint "
    "covers it, every field is written as a row, and the batch is counted rather than guessed)"
)
