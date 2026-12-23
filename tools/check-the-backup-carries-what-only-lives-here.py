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

The same rule is applied to `item`, because the same thing happened again on
that table (#248). A row the server had refused came back from a backup with
its refusal gone: the sync screen stopped counting it, the sheet stopped
offering the way back that #138 built, and the phone said it was up to date
about a row the server does not hold. `item` is the other half of what a backup
is for, and "everything, including what has not been uploaded yet" is the
promise it has to keep.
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

# The same rule on the other table (#248). What a row of `item` holds about
# having been refused lives nowhere else: a refused row has no operation left
# to re-send, and the server does not hold what the row says, so neither sync
# nor the queue can tell a restored phone about it.
ITEM_NOT_CARRIED = {
    "next_at": "copied out of `data` for the home and reminders screens, and worked out "
               "again from the same fields when the row is written.",
}
ITEM_CARRIED = {
    "local_id": '"local_id" to i.localId',
    "remote_id": '"remote_id" to i.remoteId',
    "kind": '"kind" to i.kind.wire',
    "book": '"book" to i.book',
    "contact": '"contact" to i.contact',
    "data": '"data" to i.data',
    "updated_at": '"updated_at" to i.updatedAt',
    "etag": '"etag" to i.etag',
    "rejected_at": '"rejected_at" to i.rejectedAt',
    "rejected_status": '"rejected_status" to i.rejectedStatus',
    "rejected_reason": '"rejected_reason" to i.rejectedReason',
    "rejected_input": '"rejected_input" to i.rejectedInput',
}

item_table = re.search(r"CREATE TABLE item\s*\((.*?)\n\);", sq, re.S)
if not item_table:
    problems.append("`CREATE TABLE item` cannot be read (#248)")
    item_columns = []
else:
    item_body = "\n".join(
        line for line in item_table.group(1).splitlines() if not line.strip().startswith("--")
    )
    item_columns = re.findall(r"(?m)^\s*(\w+)\s+(?:TEXT|INTEGER|REAL|BLOB)", item_body)

item_writer = re.search(r"private fun item\(i: Item\) = jsonObj\((.*?)\n    \)", backup, re.S)
if not item_writer:
    problems.append("the backup's entry writer cannot be read (#248)")
    item_writer_src = ""
else:
    item_writer_src = item_writer.group(1)

for column in item_columns:
    if column in ITEM_NOT_CARRIED:
        if not ITEM_NOT_CARRIED[column].strip():
            problems.append(f"`item.{column}` is listed as not carried, with no reason given (#248)")
        continue
    expected = ITEM_CARRIED.get(column)
    if expected is None:
        problems.append(
            f"`item.{column}` is in neither list: a column the backup does not write is a "
            f"column somebody loses when they change phones, and nobody finds out until then "
            f"(#248)"
        )
    elif expected not in item_writer_src:
        problems.append(
            f"the backup no longer writes `item.{column}`: it would be in the database, not "
            f"in the file, and gone on the next phone (#248)"
        )

item_reader = re.search(r"private fun readItem\(.*?\n    \}", backup, re.S)
if not item_reader:
    problems.append("the backup's entry reader cannot be read (#248)")
else:
    reader_src = item_reader.group(0)
    for column, expected in ITEM_CARRIED.items():
        key = re.search(r'"([^"]+)" to', expected).group(1)
        # Read through `remoteId`, which also takes the number that files
        # written before #61 carry under `server_id`.
        if key == "remote_id":
            if "remoteId(o)" not in reader_src:
                problems.append(
                    "the backup no longer reads the row's name on the server: a restore would "
                    "treat every synced row as never sent and upload a second copy of all of "
                    "it (#248)"
                )
            continue
        if f'"{key}"' not in reader_src:
            problems.append(
                f'the backup writes `"{key}"` and never reads it back: the file would carry '
                f"it and the restore would throw it away (#248)"
            )
    # A refusal is one fact, and the date is the half of it every screen tests.
    # Read on their own, the other three could put a reason on a row the app
    # does not consider refused - half a refusal, which is worse than none.
    for field in ("rejectedStatus", "rejectedReason", "rejectedInput"):
        if not re.search(rf"(?m)^\s*{field} = rejectedAt\?\.let", reader_src):
            problems.append(
                f"`{field}` is read without `rejectedAt?.let`: a file carrying one and not the "
                f"other would restore half a refusal (#248)"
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

# --- and what the restore does with the cards it carries (#256) --------------
#
# Carrying both cards is right - two rows is what the phone held - but the way
# back in files anything under a book this phone does not have into the phone's
# own book, and two cards for one person come out of that sharing an href.
# Written one after the other they were one row, the last of them, and whatever
# only the other said was gone without a word. Measured on a device: a person
# whose account card carried her number, address, website and nickname and
# whose phone-book card was a stub came back as the stub.
#
# So the plan has to decide once per row, and the rows are keyed by whatever
# the table's primary key is - read from the schema rather than written here,
# so changing that key makes this complain instead of letting the restore
# quietly start overwriting again.
key = re.search(r"(?m)^\s*(\w+)\s+TEXT NOT NULL PRIMARY KEY", table.group(1)) if table else None
if not key:
    problems.append("the primary key of `contact` cannot be read (#256)")
else:
    grouped = re.search(rf"val newCards = \w+\.groupBy \{{ it\.{key.group(1)} \}}", backup)
    if not grouped:
        problems.append(
            f"the restore's plan no longer groups the arriving cards by `{key.group(1)}`, which is "
            f"what `contact` is keyed by: two cards that are now one row would be written one over "
            f"the other and what only the first said would be lost (#256)"
        )

# And the fold itself may only ever add, like everything else a restore does.
# `set` replaces every property of its name, so one call inside the fold is how
# the emptier of two cards starts winning again.
# The fold itself moved to `Cards` when the importer and the reads that answer
# questions about a person turned out to need the same one (#258, #260). Read
# from wherever it lives rather than from `Backup`, so that one fold stays one
# fold: a second copy of "only ever add" is a second place for it to stop being
# true.
fold = re.search(
    r"fun fold\(cards: List<VCard>\): VCard \{(.*?)\n    \}",
    (ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Cards.kt").read_text(),
    re.S,
)
if fold and "Cards.fold(" not in backup:
    problems.append(
        "the restore no longer folds with `Cards.fold`: the restore, the importer and the reads "
        "that answer questions about a person all fold two cards for one person, and three folds "
        "is three chances for one of them to start replacing instead of adding (#256, #260)"
    )
if not fold:
    problems.append("the restore's fold cannot be read (#256)")
else:
    for call in ("set(", "setStructured(", "setName("):
        if call in fold.group(1):
            problems.append(
                f"the restore's fold calls `{call}`, which replaces what is already on the card: "
                f"folding two copies of one person may only ever add (#256)"
            )
    if "addProperty" not in fold.group(1):
        problems.append(
            "the restore's fold no longer adds the other copy's properties as they came: written "
            "field by field it would drop the photos, certificates and `X-` fields this app has no "
            "screen for, and escaping a value twice turns an address into nonsense (#256)"
        )

# The sentence on the screen is about people. It said "added 13 people" over a
# phone holding 10, because it counted the cards in the file.
screen = (ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/OtherScreens.kt").read_text()
said = re.search(r"Res\.plurals\.restore_added_people, ([^,]+),", screen)
if not said:
    problems.append("the restored-people count cannot be read (#256)")
elif said.group(1).strip() != "plan.people":
    problems.append(
        f"the screen counts `{said.group(1).strip()}` and calls them people: a person the file "
        f"holds two cards for is one person, and the file holds two cards for everybody whose "
        f"book has been moved into an account (#256)"
    )

if problems:
    print("check-the-backup-carries-what-only-lives-here: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-the-backup-carries-what-only-lives-here: OK (every column of `contact` and of `item` "
    "is written, read back, or written down as not carried with a reason, and the way back in "
    "decides once per row and only ever adds)"
)
