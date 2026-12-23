#!/usr/bin/env python3
"""
Nothing somebody typed is thrown away because a server said no.

Four bugs with one shape, two of them closed before this gate existed:

  #92  - a revoked token made the outbox drop every queued op, so a note
         written a minute earlier was deleted having never been sent anywhere.
         Closed by `refusesContent`: only a 4xx about the *content* may be
         dropped.
  #138 - a refused create dropped the row with the op. The count of refusals
         lived in memory, so the next sync cleared the only sign that anything
         had happened. Closed by keeping the row and marking it.
  #234 - a refused edit dropped the op, left the row unmarked, and read the
         book again, so the server's older words replaced the new ones.
         Measured with a probe over the real `Outbox.push`:

             ANTES   texto=LO QUE ACABO DE ESCRIBIR  ops=1  rejected=0
             DESPUES marcada=false  ops=0
                     rejectedItems (what the screen can open)=0
                     informe: rejected=1  offline=false  -> "Synced"
                     readAgain llamado 1 vez

  #270 - and then the re-read that #234's branch asks for erased the mark it
         had just written. Both pulls build each row out of the server's
         answer, a server's answer says nothing about a refusal, and the upsert
         they used writes every column from the row it is handed. Measured over
         the real `syncNow`, with the only difference being whether the
         server's change log answers:

             el pull responde    refused=false  razon=nada  lo escrito=nada  la lista=0
             el pull congelado   refused=true   title: not allowed  conservado  1 fila

         Closed by `upsertItemFromServer`, which leaves those four columns
         alone. The test positioned to catch it was asserting it instead, on
         #138's reasoning that there was nothing of anybody's to keep.

The shape is always the same: the server refuses, the op is dropped - which is
right, a 400 about the content is a 400 for ever - and the words go with it.
The rule that replaces it is that the op may go and the row may not, because
after the op is dropped the phone is the only place the words exist.

So, three things, none of which a test noticed for two of the three bugs:

  - every branch of the refusal in `Outbox` either marks the row or is one of
    the ops that carries nothing anybody typed, named here with the reason,
  - the mark carries what was refused, and editing clears it, or a row would
    stay refused for ever over wording it no longer has,
  - what is put in front of a person as their own words is `asWritten` rather
    than `data`, or somebody is asked to fix words they did not write - and in
    the export's case never finds out the words existed.

The third rule used to be about the form alone, and the export was missed for
as long as that lasted (#250). Measured on a device: a refused note went into
the readable file as the server's older sentence, and the wording its author
wrote was nowhere in it. That file promises "everything written about them"
and since #164 it is the archive, the copy somebody keeps, so it was the only
copy that had them missing. The surfaces are listed below: a screen that shows
a row back to the person who wrote it belongs on that list, and the ones that
show what the server holds - the conflict screen, say - do not.

The names below are a list, and a list can be emptied. What cannot be emptied
is the first rule: the branches are read out of the source, so a new one has to
be answered for.
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUTBOX = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Outbox.kt"
CRM = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Crm.kt"
MODEL = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Model.kt"
FORM = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/ItemForm.kt"
EXPORT = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Export.kt"

# Ops that carry nothing anybody typed, so dropping them loses nothing. Each
# one needs its reason written down, because "it is fine" is what was believed
# about the edit for as long as #234 lasted.
CARRIES_NOTHING_TYPED = {
    "Delete": "the row is already gone from the phone, which is why the op carries its name on the server instead",
    "Dismiss": "a dismissal is a date, and the next reminder will offer it again",
}

problems = []

outbox = OUTBOX.read_text(encoding="utf-8")

# The refusal: the `when (op)` inside the content-refusal branch. Found by the
# statement that drops the op rather than by line number.
block = re.search(
    r"if \(!refusesContent\(e\.status\)\).*?store\.transaction \{(.*?)\n                \}",
    outbox,
    re.S,
)
if not block:
    problems.append(
        "the content-refusal branch of `Outbox.push` is not where this gate can read it. It is the one "
        "place that decides what a 'no' costs: if it moved, this has to move with it"
    )
    branches = []
else:
    body = block.group(1)
    if "store.removeOp(op.opId)" not in body:
        problems.append("the refused op is no longer dropped, which means a 400 about the content is retried for ever")
    branches = re.findall(r"is PendingOp\.(\w+) ->", body)
    if not branches:
        problems.append("no `is PendingOp...` branch in the refusal, so what happens to the row depends on nothing")

    # Every op there is, not only the ones with a branch. A new kind of op
    # falling into `else` is exactly how the edit got there: `else ->
    # readAgain(book)` was written when the only other op was a delete, and it
    # quietly adopted the edit afterwards.
    kinds = re.findall(
        r"data class (\w+)\(override val opId: Long",
        MODEL.read_text(encoding="utf-8"),
    )
    if not kinds:
        problems.append("the kinds of `PendingOp` are not where this gate can read them, so the list below is unchecked")
    for name in kinds:
        if name not in branches and name not in CARRIES_NOTHING_TYPED:
            problems.append(
                f"`PendingOp.{name}` has no branch in the refusal, so it falls into `else` and the row is "
                f"left to the re-read. Give it one, or write it down in CARRIES_NOTHING_TYPED with why "
                f"losing what it carried costs nobody anything (#234)"
            )

    for name in CARRIES_NOTHING_TYPED:
        if name not in kinds:
            problems.append(f"`PendingOp.{name}` is written off here and is no longer a kind of op. Drop it from the list")

    for name in branches:
        # The branch's own code, up to the next branch or the end.
        start = body.index(f"is PendingOp.{name} ->")
        rest = body[start:]
        nxt = re.search(r"\n                        (?:is PendingOp\.\w+|else) ->", rest[1:])
        code = rest[: nxt.start() + 1] if nxt else rest
        marks = "markItemRejected" in code
        if name in CARRIES_NOTHING_TYPED and marks:
            problems.append(
                f"`PendingOp.{name}` is written off here as carrying nothing anybody typed, and its branch "
                f"marks the row anyway. One of the two is wrong"
            )
        elif not marks and name not in CARRIES_NOTHING_TYPED:
            problems.append(
                f"a refused `PendingOp.{name}` drops the op without keeping the row. Mark it, so it is "
                f"counted and can be opened, or write it down in CARRIES_NOTHING_TYPED with why losing it "
                f"costs nobody anything (#92, #138, #234)"
            )
    # The `else` branch itself, not the word anywhere in the block: the edit
    # branch calls `readAgain` too, so looking for it at all would have let an
    # `else -> Unit` through - and `else` is where every op nobody has thought
    # about ends up.
    fallback = re.search(r"\n                        else -> (.*?)(?=\n                    \})", body, re.S)
    if not fallback:
        problems.append("the refusal has no `else`, so an op nobody listed decides nothing at all")
    elif "readAgain" not in fallback.group(1):
        problems.append(
            "the `else` of the refusal no longer reads the book again, so the phone can be left showing an "
            "edit the server will never have"
        )

for name, reason in CARRIES_NOTHING_TYPED.items():
    if not reason.strip():
        problems.append(f"`PendingOp.{name}` is excused with an empty reason, which excuses anything")

# What the mark carries, and that it can be cleared. A row marked for ever over
# wording it no longer has is the same dead end one step along.
if "op.input" not in outbox:
    problems.append(
        "the mark no longer carries what the refused op was carrying. Once the op is dropped there is no "
        "other copy of it (#234)"
    )

crm = CRM.read_text(encoding="utf-8")
if "rejectedInput = null" not in crm:
    problems.append("editing a refused row no longer clears the refused wording, so it would be offered for ever")
if "current.rejected && current.remoteId == null" not in crm:
    problems.append(
        "the way back from a refusal no longer asks whether the server has this row. A refused edit offered "
        "again as a create asks for a second copy of somebody already up there (#234)"
    )

model = MODEL.read_text(encoding="utf-8")
# `\b`, not a plain substring: `val asWrittenOld` contains `val asWritten`,
# and renaming something is the commonest way of removing it.
if not re.search(r"val asWritten\b", model):
    problems.append("`Item.asWritten` is gone, and with it the only thing that knows which wording a form should open on")

form = FORM.read_text(encoding="utf-8")
if "existing?.asWritten" not in form:
    problems.append(
        "the form opens on the row rather than on `asWritten`, so a refused edit asks somebody to change "
        "the server's words instead of their own (#234)"
    )

# Everywhere else a row is shown back to the person who wrote it. Each one
# names what reading it has to contain, because each reads the row its own way.
SHOWS_WHAT_WAS_WRITTEN = {
    "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/OtherScreens.kt": (
        "i.copy(data = i.asWritten)",
        "the sheet of refused changes lists rows by the server's wording, so somebody is asked to fix a "
        "sentence they would not recognise (#234)",
    ),
    "shared/src/commonMain/kotlin/club/cloudless/allo/core/Export.kt": (
        "it.copy(data = it.asWritten)",
        "the export writes the server's older wording into the file, and the words somebody wrote are in "
        "neither the file nor anywhere else, because the op carrying them was dropped (#250)",
    ),
}

for path, (needle, why) in SHOWS_WHAT_WAS_WRITTEN.items():
    src = (ROOT / path).read_text(encoding="utf-8")
    if needle not in src:
        problems.append(f"{why} [`{needle}` not in {path}]")

# And that the export shows the converted rows rather than keeping them to one
# side: the document is built from three reads of the list - who a row is
# about, what is left over, and the counts - and a row filed by one wording
# and printed in another reads as a file that contradicts itself.
export = EXPORT.read_text(encoding="utf-8")
written = re.search(r"val written = items\.map \{ it\.copy\(data = it\.asWritten\) \}", export)
if not written:
    problems.append(
        "the export no longer makes one list of the rows as they were written, so each part of the "
        "document is free to read a different wording (#250)"
    )
else:
    # The body of `markdown` and no further: what it hands on is already the
    # converted list, so the helpers reading their own `items` parameter are
    # reading the right thing and must not be mistaken for this.
    rest = export[written.end():]
    end = rest.find("private fun StringBuilder.person(")
    after = rest[: end if end != -1 else len(rest)]
    for use in re.findall(r"(?m)^\s*(?:val \w+ = |\s*p\.uid to )(\w+)\.filter", after):
        if use != "written":
            problems.append(
                f"the export files its rows from `{use}` rather than from the wording it prints, so a "
                f"refused edit that moved a date is shown under one day and sorted under another (#250)"
            )

# And the step after the mark: the re-read the refusal itself asks for. Both
# pulls build a row out of what a server answered, and a server answers nothing
# about a refusal, so writing such a row with the plain upsert sets all four
# columns back to their defaults - in the same run that wrote them (#270).
PULLS = {
    "shared/src/commonMain/kotlin/club/cloudless/allo/core/PrmSync.kt": "the module's change log",
    "shared/src/commonMain/kotlin/club/cloudless/allo/core/FileSync.kt": "the files read back off the server",
}

for path, what in PULLS.items():
    src = (ROOT / path).read_text(encoding="utf-8")
    # A row built from scratch, which is what a pull does: the other callers
    # here write `copy(...)` of a row they have just read, and those keep the
    # columns because the row they copied has them.
    for built in re.finditer(r"store\.upsertItem\(\s*\n\s*Item\(", src):
        line = src[: built.start()].count("\n") + 1
        problems.append(
            f"a pull writes a row it built from {what} with `store.upsertItem`, which writes every column "
            f"from that row - so the refusal goes back to never having happened, erased by the re-read the "
            f"refusal asked for. Use `upsertItemFromServer` [{path}:{line}] (#270)"
        )

STORE = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Ports.kt"
if "fun upsertItemFromServer" not in STORE.read_text(encoding="utf-8"):
    problems.append(
        "`LocalStore` no longer has a way to write a row as a server has it, so every pull is back to "
        "deciding what a refusal column means (#270)"
    )

# The statements themselves, because a column can be set to null in SQL just as
# easily as in Kotlin. Two statements and not an upsert: the dialect is the
# SQLite of `minSdk 26`, and 3.18 has no `ON CONFLICT DO UPDATE`.
SQL = ROOT / "shared/src/commonMain/sqldelight/club/cloudless/allo/db/Ocrm.sq"
sql = SQL.read_text(encoding="utf-8")
for name in ("insertItemFromServer", "updateItemFromServer"):
    stmt = re.search(rf"(?m)^{name}:\n(.*?);\n", sql, re.S)
    if not stmt:
        problems.append(f"`{name}` is not in the schema, so what a pull writes is unchecked here (#270)")
    elif "rejected_" in stmt.group(1):
        problems.append(
            f"`{name}` names a refusal column. What a server answered has nothing to say about one, and "
            f"saying it in SQL loses the words just as thoroughly (#270)"
        )

# The fake the shared tests run against, which is where the rule is measured
# more often than against the database.
FAKES = ROOT / "shared/src/commonTest/kotlin/club/cloudless/allo/core/Fakes.kt"
fake = re.search(r"override fun upsertItemFromServer\(item: Item\) \{(.*?)\n    \}", FAKES.read_text(encoding="utf-8"), re.S)
if not fake:
    problems.append("the in-memory store does not implement `upsertItemFromServer`, so the tests measure something else")
elif "rejectedAt = held" not in fake.group(1):
    problems.append(
        "the in-memory store's `upsertItemFromServer` does not carry the refusal over, so every test using "
        "it would pass with the database getting this wrong (#270)"
    )

if problems:
    print("check-a-refusal-keeps-what-was-written: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    f"check-a-refusal-keeps-what-was-written: OK "
    f"({len(branches)} branches of the refusal, {len(CARRIES_NOTHING_TYPED)} ops written off with a reason, "
    f"the mark carries the wording, and the forms open on it, as do the "
    f"{len(SHOWS_WHAT_WAS_WRITTEN)} places that show a row back to whoever wrote it, "
    f"and the {len(PULLS)} pulls write rows without touching any of it)"
)
