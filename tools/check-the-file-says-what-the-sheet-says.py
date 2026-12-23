#!/usr/bin/env python3
"""A field a person's sheet reads out loud is a field the archive writes down.

Measured (#286). A journal entry written with a mood, a life event with a
place, both shown on the sheet, both exported without them:

    sheet   Married · 15 June 2024 · Granada · Lucia Vega, Pedro Soto
    file    #### 2024-06-15 · Boda de Ana
            - Type: Married

Then, straight at the exporter, four more: a relationship's note, a gift's
amount - which a debt had been writing down since #210, a few lines away in
the same function - a pet's breed, and the worst of them, a reminder with
`recur_every: 2`, which the sheet reads as "every 2 weeks" and the file wrote
down as "weekly". Not thin: wrong.

They all have one cause. `Export.details` was written kind by kind as each
kind arrived, and the sheets kept being given fields it never heard about. No
test noticed, because `ExportTest` counted one heading per row - a kind that
falls out of the document entirely is caught, a field that falls out of a row
is not - and because nothing compared the two lists at all.

So this compares them. For each kind, the data fields `ItemRow` reads -
"the only row for an `Item` in the app, on purpose", which makes it the list
of what a kind shows - against the ones `Export` reads. What the file is allowed not
to repeat is listed below, each with its reason, because an exemption with a
reason written next to it is a decision and a bare list is a hole.

This is static on purpose: a row is a `JsonValue.Obj` with whatever the server
sent in it, so there is no type to compare and no amount of running the app
proves a field was not forgotten. The lists are what the two files read.
"""
from __future__ import annotations

import pathlib
import re
import sys

SHEET = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app/ContactScreen.kt")
EXPORT = pathlib.Path("shared/src/commonMain/kotlin/club/cloudless/allo/core/Export.kt")
MODEL = pathlib.Path("shared/src/commonMain/kotlin/club/cloudless/allo/core/Model.kt")

# Read off a row's `data` in either file: `d.string("mood")`, `i.data.long("amount")`.
FIELD = re.compile(r'\b(?:d|data|i\.data)\.(?:string|long|obj|array)\("([a-z_]+)"\)')
# Fields read through a helper instead of off the row: `participantsOf(d)` is
# `participants`, read that way because the shape needs unpacking. Named one by
# one rather than guessed from the call, so adding a helper means saying here
# which field it reads.
HELPERS = {
    "LifeEvents.participantsOf": "participants",
    "Journal.mentionsOf": "mentions",
    "Journal.writtenAbout": "written_about",
    "Feed.nextAt": "next_at",
    "Relationships.otherEnd": "other",
}
# `Kind.JOURNAL_ENTRY ->`, including the two-kind arms (`Kind.PET, Kind.GIFT ->`).
ARM = re.compile(r"^(?P<indent>\s*)Kind\.(?P<kinds>[A-Z_]+(?:\s*,\s*Kind\.[A-Z_]+)*)\s*->", re.M)

# What the archive does not have to repeat as a field, and why.
EVERYWHERE = {
    # The heading of a row is its title, by whichever name each kind keeps it
    # in: `Titles.of`, the same rule the screens use.
    "title", "name", "reason", "label", "other", "other_name",
    # The heading also carries the date, from `when_` / `Feed.ownDate`, so a
    # field repeated underneath reads as a second, different date.
    "due_at", "next_at", "happened_at", "created_at", "date", "year", "month", "day",
    "written_about",
    # Written as part of the amount it belongs to, never on its own.
    "currency",
    # The book a row is in is not something written about a person.
    "book",
}

# Fields a sheet reads for a reason that is not "show it": sorting, deciding
# whether another field is worth showing, resolving somebody's name.
SHEET_ONLY = {
    # `takeIf { d.string("title")?.isNotBlank() }`: whether the body would be
    # repeating the heading. The body is written out either way.
    "body",
    # Read to decide whether to say "settled" and, for a gift, which of three
    # words to use; both of those the file writes from the same field.
    "status",
}


def arms(text: str, start: int, end: int) -> dict[str, set[str]]:
    """The fields read under each `Kind.X ->` arm between two offsets."""
    found: dict[str, set[str]] = {}
    marks = [m for m in ARM.finditer(text) if start <= m.start() < end]
    for n, m in enumerate(marks):
        stop = marks[n + 1].start() if n + 1 < len(marks) else end
        # The last arm has no next arm to stop it, so it would swallow the rest
        # of the function - which is how `ItemRow` appeared to show a journal
        # entry's `completed_at`. An arm ends where the `when` does: the first
        # line indented less than the arm itself.
        if n + 1 == len(marks):
            for line in re.finditer(r"\n(\s*)(?=\S)", text[m.end():stop]):
                if len(line.group(1)) <= len(m.group("indent").rsplit("\n", 1)[-1]):
                    stop = m.end() + line.start()
                    break
        body = text[m.end():stop]
        names = set(FIELD.findall(body))
        names |= {field for call, field in HELPERS.items() if call + "(" in body}
        # The first name arrives without its `Kind.`, which the pattern ate.
        for kind in re.findall(r"[A-Z_]+", m.group("kinds")):
            if kind == "Kind":
                continue
            found.setdefault(kind, set()).update(names)
    return found


def region(text: str, needle: str, path: pathlib.Path) -> tuple[int, int]:
    start = text.find(needle)
    if start < 0:
        print(f"  {path.name} has no `{needle}` - has it been renamed?")
        sys.exit(2)
    # To the start of the next declaration at the same indentation - a
    # top-level `fun` in the screen file, a member of `object Export` in the
    # other - which is as far as one `when` on `Kind` can reach.
    indent = " " * (start - text.rfind("\n", 0, start) - 1)
    rest = text[start + len(needle):]
    nxt = re.search(rf"\n{indent}(?:private |internal )?(?:@Composable\s+)?(?:fun|val|object|class) ", rest)
    return start, start + len(needle) + (nxt.start() if nxt else len(rest))


def main() -> int:
    for path in (SHEET, EXPORT, MODEL):
        if not path.is_file():
            print(f"not found: {path} (run me from the repository root)")
            return 2

    sheet_text = SHEET.read_text()
    export_text = EXPORT.read_text()

    # Every kind there is, so a new one cannot be added to the model and
    # quietly left out of both.
    kinds = set(re.findall(r'^\s{4}([A-Z_]+)\("', MODEL.read_text(), re.M))
    if not kinds:
        print(f"  no kinds found in {MODEL.name} - has `enum class Kind` changed shape?")
        return 2

    shown: dict[str, set[str]] = {}
    start, end = region(sheet_text, "fun ItemRow(", SHEET)
    for kind, names in arms(sheet_text, start, end).items():
        shown.setdefault(kind, set()).update(names)

    written: dict[str, set[str]] = {}
    for needle in ("private fun details(", "private fun body(", "private fun when_("):
        start, end = region(export_text, needle, EXPORT)
        for kind, names in arms(export_text, start, end).items():
            written.setdefault(kind, set()).update(names)

    # A gate that found nothing and says OK is worse than no gate: it is a
    # green tick for a file it could not read.
    if not any(k in kinds for k in shown):
        print(f"  no `Kind.X ->` arms found in {SHEET.name}'s `ItemRow` - has the row changed shape?")
        return 2
    if not any(k in kinds for k in written):
        print(f"  no `Kind.X ->` arms found in {EXPORT.name} - has `details` changed shape?")
        return 2

    problems = []
    for kind in sorted(shown):
        if kind not in kinds:
            continue
        missing = sorted(shown[kind] - written.get(kind, set()) - EVERYWHERE - SHEET_ONLY)
        for field in missing:
            problems.append(
                f"  {kind} shows `{field}` on a sheet and the file never writes it.\n"
                f"      Either `Export.details` or `Export.body` reads it, or it goes in\n"
                f"      {pathlib.Path(__file__).name} with the reason it is not worth keeping (#286)."
            )

    if problems:
        print("Fields the sheets show and the archive drops:\n")
        print("\n".join(problems))
        return 1

    counted = sum(len(v) for k, v in shown.items() if k in kinds)
    print(
        f"check-the-file-says-what-the-sheet-says: OK ({len(shown)} kinds with a sheet, "
        f"{counted} fields read there, all of them written down or exempted with a reason)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
