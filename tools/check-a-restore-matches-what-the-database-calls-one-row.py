#!/usr/bin/env python3
"""A restore matches a row by everything the database calls the same row (#296).

`restore_confirm_body` promises that nothing is ever deleted and that a backup
from before today cannot undo what was written since. Whether that holds comes
down to one question: when is a row in the file the row that is already here?

`Backup.plan` used to answer it with `local_id` alone. But `local_id` is this
phone's own name for a row - a row read back from a server is given a fresh one
(`existing?.localId ?: newLocalId()`) - so on a phone that has synced, which is
every phone a backup is restored onto, the file's name for a row is a name this
database has never held. Each of them read as missing here, and `upsertItem`
writes with `INSERT OR REPLACE` against

    CREATE UNIQUE INDEX item_remote ON item(kind, remote_id);

so the row that was here was deleted and the file's older version took its
place, with the newer-version-wins comparison never running. Measured on a
device: `LO QUE ESCRIBI HOY` replaced by an older `Incoming call`, reported as
added, with the server still holding the newer one and nothing queued to tell
it otherwise.

So this reads the schema rather than a list kept here: every unique index on
`item` is a way the database says two rows are one row, and a restore that does
not match on it is a restore that can delete one. A new index - a second
transport naming rows another way, say - fails here rather than on somebody's
phone a year later.

Checked:

1. Every unique index on `item` is matched on by `Backup.plan`.
2. The write lands on the row that is here, under the `local_id` this phone
   already gave it, rather than deleting it and inserting the file's.
3. A row written over an older one is said rather than counted as added, in
   both languages: the dialog before the restore promises that nothing already
   here changes, so the one after it cannot call it added.
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCHEMA = ROOT / "shared/src/commonMain/sqldelight/club/cloudless/allo/db/Ocrm.sq"
BACKUP = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Backup.kt"
SCREEN = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/OtherScreens.kt"
STRINGS = {
    "en": ROOT / "composeApp/src/commonMain/composeResources/values/strings.xml",
    "es": ROOT / "composeApp/src/commonMain/composeResources/values-es/strings.xml",
}

# How a column of `item` is spelled in Kotlin. A column that arrives without an
# entry here stops the check rather than passing it: the point is to notice a
# new way of naming a row, and a name this file cannot read is exactly that.
AS_KOTLIN = {
    "local_id": "localId",
    "remote_id": "remoteId",
    "kind": "kind",
    "book": "book",
    "contact": "contact",
    "etag": "etag",
}

schema = SCHEMA.read_text(encoding="utf-8")
backup = BACKUP.read_text(encoding="utf-8")

unique = [
    [c.strip() for c in cols.split(",")]
    for cols in re.findall(r"CREATE UNIQUE INDEX \w+ ON item\(([^)]*)\)", schema)
]
primary = re.search(r"CREATE TABLE item \((.*?)\n\);", schema, re.S)
if primary:
    for line in primary.group(1).splitlines():
        if "PRIMARY KEY" in line:
            unique.append([line.strip().split()[0]])

if not unique:
    print(
        "check-a-restore-matches-what-the-database-calls-one-row: CANNOT CHECK\n"
        "  - no unique index or primary key found on `item`, so there is nothing here saying which\n"
        "    two rows are one row - either the schema moved or this file can no longer read it (#296)"
    )
    sys.exit(2)

plan = re.search(r"fun plan\(.*?\n    \}", backup, re.S)
if not plan:
    print(
        "check-a-restore-matches-what-the-database-calls-one-row: CANNOT CHECK\n"
        "  - `Backup.plan` was not found, and it is the thing that decides what a restore writes (#296)"
    )
    sys.exit(2)
# Comments out, which was found by breaking this: adding `etag` to the unique
# index passed, because the word is written in a comment inside `plan` and a
# substring does not know the difference between code and prose.
body = re.sub(r"//[^\n]*", "", plan.group(0))
body = re.sub(r"/\*.*?\*/", "", body, flags=re.S)

problems = []

# 1. Matched on every way the database has of saying "the same row".
for cols in unique:
    unknown = [c for c in cols if c not in AS_KOTLIN]
    if unknown:
        print(
            "check-a-restore-matches-what-the-database-calls-one-row: CANNOT CHECK\n"
            f"  - `item` is unique on {', '.join(unknown)}, which this file cannot spell in Kotlin.\n"
            "    Add it to `AS_KOTLIN` and make sure the restore matches on it: a column the database\n"
            "    calls an identity and the restore does not is how a row gets deleted (#296)"
        )
        sys.exit(2)
    missing = [c for c in cols if AS_KOTLIN[c] not in body]
    if missing:
        problems.append(
            f"`item` is unique on ({', '.join(cols)}) and `Backup.plan` never looks at "
            f"{', '.join('`' + AS_KOTLIN[c] + '`' for c in missing)}. Two rows the database calls one "
            f"row are written one over the other by `INSERT OR REPLACE`, which deletes the one that "
            f"was here - the one thing `restore_confirm_body` promises never happens (#296)"
        )

# 2. The write keeps the name this phone gave the row.
if not re.search(r"copy\(localId\s*=", body):
    problems.append(
        "the rows to write are not put back under the `local_id` this phone already gave them, so a "
        "row is deleted and reinserted rather than updated: the etag, anything marked about a refusal "
        "and any queued upload pointing at that id go with it (#296)"
    )

# 3. A row written over an older one is said, not called added.
screen = SCREEN.read_text(encoding="utf-8")
if "itemsOverwritten" not in backup:
    problems.append(
        "`Backup.Plan` no longer counts the rows written over something older, so the dialog is back "
        "to calling them added (#296, the confusion #288 was one screen over)"
    )
if "Res.plurals.restore_done_over" not in screen:
    problems.append(
        "the restore says nothing about rows written over an older version, and the dialog before "
        "it is where somebody decides to point a file at a phone they are using (#296)"
    )
if "plan.itemsOverwritten" not in screen or "- plan.itemsOverwritten" not in screen:
    problems.append(
        "the count of what was added does not take out the rows written over something older: they "
        "were not added, and somebody reads that number as new things to go and look at (#296)"
    )
for lang, path in STRINGS.items():
    text = path.read_text(encoding="utf-8")
    if 'name="restore_done_over"' not in text:
        problems.append(
            f"`restore_done_over` is missing from the {lang} strings: half the people reading the "
            f"result of a restore would not be told a row was replaced (#296)"
        )

# 4. And what is read before the restore does not deny it (#302).
#
# #296 reported the overwrite and stopped there. The two sentences read on the
# way in still said the opposite: the button promised a restore only *puts back
# what is missing*, and the confirmation promised *anything already here is kept
# as it is*. Measured on a device, seconds apart: a row saying `LO QUE VEO EN
# PANTALLA` came back as the file's `Incoming call`, under a confirmation that
# had just said nothing already here changes.
#
# These two are read at the moment somebody decides whether to point a backup at
# a phone they are still using, so each of them has to say which version wins
# rather than deny there is a contest - in both languages, because half the
# people reading it read the other one.
BEFORE = ("restore_confirm_body", "more_restore_hint")
DENIES = {
    "en": ("kept as it is", "is left as it is"),
    "es": ("se queda como está", "se mantiene como está"),
}
WINS = {"en": ("newer version",), "es": ("más nueva",)}
for lang, path in STRINGS.items():
    text = path.read_text(encoding="utf-8")
    for key in BEFORE:
        said = re.search(rf'name="{key}">([^<]*)<', text)
        if not said:
            print(
                "check-a-restore-matches-what-the-database-calls-one-row: CANNOT CHECK\n"
                f"  - `{key}` is not in the {lang} strings, and it is one of the two sentences read\n"
                f"    before a restore - whether they deny the overwrite is the whole of #302"
            )
            sys.exit(2)
        value = said.group(1)
        for denial in DENIES[lang]:
            if denial in value:
                problems.append(
                    f"`{key}` ({lang}) says a row already here is kept as it is, and a row the file "
                    f"has a newer version of is written over. That is #302: the result counts the "
                    f"replacement the sentence before it denies."
                )
        if not any(w in value for w in WINS[lang]):
            problems.append(
                f"`{key}` ({lang}) no longer says that a newer version in the file wins, so somebody "
                f"pointing a backup at a phone they are using is not told what it can change (#302)"
            )


if problems:
    print("check-a-restore-matches-what-the-database-calls-one-row: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-a-restore-matches-what-the-database-calls-one-row: OK "
    "(a restore matches every identity the database has, writes onto the row that is here, says so, "
    "and what is read before it says which version wins)"
)
