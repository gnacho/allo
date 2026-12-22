#!/usr/bin/env python3
"""Whatever a card holds that lives nowhere else is in the backup (#212).

`Make a backup` promises one file with everything, "so a new phone can be put
back the way this one is". Measured end to end: somebody marked as a favourite,
a backup taken through the real picker, and the word `favorite` nowhere in the
file. Then the whole round trip - clear the app, start with no account, restore
- and five people came back with nobody marked.

The mark is not in the vCard and is never sent anywhere, so sync cannot bring
it back either: the backup was the only route and it was the one dropping it.

So, for every column the `contact` table has: either the backup writes it, or
it is listed below with a reason. The columns are read out of the schema rather
than listed here, so a column added later has to be decided about instead of
quietly going missing until somebody changes phones.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SQ = ROOT / "shared/src/commonMain/sqldelight/club/cloudless/allo/db/Ocrm.sq"
BACKUP = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Backup.kt"
STORE = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/data/SqlStore.kt"

# Columns the file does not carry, and why. The test of a reason: would
# somebody setting up a new phone notice it was gone and have to redo it?
NOT_CARRIED = {
    # Worked out from the vCard whenever a row is written, so carrying them
    # would be carrying a second copy of an answer the card already gives.
    "uid": "read off the vCard when the row is written.",
    "name": "the same - the formatted name, or an email or phone when there is none.",
    "sort_key": "derived from the name.",
    "search_text": "derived from the whole card (#190).",
    "is_group": "a property of the card, read off it.",
    # And the one real choice left out, deliberately.
    "last_viewed_at": "'Recently viewed' is a record of using this phone rather than "
                      "something somebody chose, and a phone that has not been used yet "
                      "having no history is honest rather than lossy.",
}
# Where the rest are written in the file. The key in the JSON, which is not
# always the column's name.
CARRIED = {
    "href": '"href" to c.href',
    "book": '"book" to c.book',
    "etag": '"etag" to c.etag',
    "vcard": '"vcard" to c.vcard',
    "dirty": '"dirty" to c.dirty',
    "is_new": '"new" to c.isNew',
    "deleted": '"deleted" to c.deleted',
    "conflict": '"conflict" to c.conflict',
    "favorite": '"favorite" to c.favorite',
}

problems = []

sq = SQ.read_text()
table = re.search(r"CREATE TABLE contact\s*\((.*?)\n\);", sq, re.S)
if not table:
    problems.append("`CREATE TABLE contact` cannot be read (#212)")
    columns = []
else:
    body = "\n".join(
        line for line in table.group(1).splitlines() if not line.strip().startswith("--")
    )
    columns = re.findall(r"(?m)^\s*(\w+)\s+(?:TEXT|INTEGER|REAL|BLOB)", body)

backup = BACKUP.read_text()
writer = re.search(r"private fun contact\(c: StoredContact\)(.*?)\n    \)", backup, re.S)
if not writer:
    problems.append("the backup's card writer cannot be read (#212)")
    writer_src = ""
else:
    writer_src = writer.group(1)

for column in columns:
    if column in NOT_CARRIED:
        if not NOT_CARRIED[column].strip():
            problems.append(f"`contact.{column}` is listed as not carried, with no reason given (#212)")
        continue
    expected = CARRIED.get(column)
    if expected is None:
        problems.append(
            f"`contact.{column}` is in neither list: a column the backup does not write is a "
            f"column somebody loses when they change phones, and nobody finds out until then "
            f"(#212)"
        )
    elif expected not in writer_src:
        problems.append(
            f"the backup no longer writes `contact.{column}`: it would be in the database, "
            f"not in the file, and gone on the next phone (#212)"
        )

# Written is half of it. A key in the file that nothing reads back is the same
# loss one step later.
reader = re.search(r"private fun readContact\(.*?\n    \}", backup, re.S)
if not reader:
    problems.append("the backup's card reader cannot be read (#212)")
else:
    for column, expected in CARRIED.items():
        key = re.search(r'"([^"]+)" to', expected).group(1)
        if f'"{key}"' not in reader.group(0):
            problems.append(
                f'the backup writes `"{key}"` and never reads it back: the file would carry '
                f"it and the restore would throw it away (#212)"
            )

# And the store has to hand it over in the first place. A field defaulted on
# the way out of SQLite is a field that is false in every file ever written.
stored = re.search(r"private fun Contact\.toStored\(\) =(.*?)\n\n", STORE.read_text(), re.S)
if not stored:
    problems.append("`Contact.toStored` cannot be read (#212)")
elif "favorite" not in stored.group(1):
    problems.append(
        "`Contact.toStored` does not read `favorite`: every card would leave the database "
        "unmarked and the file would be correct about nothing (#212)"
    )

# The mark can only ever be added by a write that is not somebody tapping the
# star - this is the restore's one rule, and it lives in SQL.
upsert = re.search(r"upsertContact:(.*?);\s*\n", sq, re.S)
if not upsert:
    problems.append("`upsertContact` cannot be read (#212)")
elif not re.search(r"max\(coalesce\(\(SELECT favorite FROM contact WHERE href = :href\), 0\), :favorite\)", upsert.group(1)):
    problems.append(
        "`upsertContact` no longer takes the larger of the stored and the arriving `favorite`: "
        "either a pull from the server clears a mark somebody made, or a restore cannot add "
        "one - and the restore may only ever add (#212)"
    )

if problems:
    print("check-the-backup-carries-what-only-lives-here: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-the-backup-carries-what-only-lives-here: OK (every column of `contact` is written, "
    "read back, or written down as not carried with a reason)"
)
