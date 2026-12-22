#!/usr/bin/env python3
"""Keeps the files that claim to hold everything from asking the pairing.

Three bugs with one shape, all closed, none of them caught by a test:

  #140 - the JSON backup read `books()`, so a book the pairing stopped naming
         was missing from the file. One contact and one note on the phone, and
         `backup items = 0`.
  #166 - the readable document did the same, after #164 had made it the
         archive. The person was on the phone, in the JSON backup, and in no
         readable file at all.
  #172 - the restore asked the pairing who was already here, so somebody in a
         dropped book was invisible to the comparison and arrived as a second
         copy, taking her note with her and leaving the card that syncs with an
         empty sheet.

The shape. `books()` answers "which books does this pairing name", which is the
right question for a screen - a book the account no longer names is not
somewhere to list people from - and the wrong one for a file. `booksWithRows()`
answers "which books is anything filed under", which is what a file claiming to
hold everything has to read, and what a restore has to compare against.

Nothing is broken today: the three functions that build or consume those files
all read the database. Nothing stops the fourth one either, and that is what
this is for. A new export, a share sheet, a "send this person to another app"
can be written with `books()`, compile, pass the suite, and be wrong in the way
somebody only finds out about after moving to a new phone.

Same reasoning as `check-book-scoped-reads.py`, which was written after ten
bugs where a screen read the open book. Three is fewer than ten and each one
costs more, because the thing that is wrong is the copy somebody kept.

Two halves:

  1. In `Ocrm.kt`, a function that touches `Export.` or `Backup.` has to be
     named below, with what it builds, and has to read `booksWithRows`. A
     function that stops building files has to come and delete its line, so
     the list keeps describing something.
  2. In the screens, the file is assembled from what `Ocrm` gathered, never
     from a screen's own reads. So `Export.markdown` has to be fed by
     `everything()`, `Backup.write` by `backup()`, and `Backup.read` has to
     end up in `restore()`.
"""

import pathlib
import re
import sys

OCRM = pathlib.Path("shared/src/commonMain/kotlin/club/cloudless/allo/data/Ocrm.kt")
SCREENS = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app")

# A function that mentions either one is on a file path: it builds the document,
# builds the backup, or decides what a restore writes.
TOUCHES = re.compile(r"\b(?:Export|Backup)\.")
# The query that answers "which books is anything filed under".
DATABASE = "booksWithRows"
FUNCTION = re.compile(r"^    (?:private |internal |)(?:suspend )?fun (\w+)\s*[(<]")

# The functions in `Ocrm` that build or consume a file, and what each one is.
# Every one of them has to read the database rather than the pairing.
BUILDERS = {
    "everything": (
        "the readable document, which is the archive since #164 and was the "
        "last list to forget a dropped book (#166)."
    ),
    "backup": (
        "the JSON backup, the file that can put the phone back. First place "
        "this difference cost something (#140)."
    ),
    "restore": (
        "the restore. Reads the database to answer 'who is already here', or "
        "it writes a second copy of somebody it cannot see (#172)."
    ),
}

# What each file-building call in the screens has to be fed by. A screen that
# assembles one of these out of its own reads is the same bug one layer up.
# The open bracket and no more: `backup()` grew an argument when the file
# started carrying the phone's own switches (#232), and what this rule is about
# is which call gathers the rows, not how many parameters it takes.
FED_BY = {
    "Export.markdown(": "ocrm.everything()",
    "Backup.write(": "ocrm.backup(",
    "Backup.read(": "ocrm.restore(",
}


def functions(text: str) -> dict[str, list[str]]:
    """The code of each top-level function in the class, comments dropped.

    Comments are dropped because a KDoc naming `[Backup.plan]` says nothing
    about what the code does, and because the KDoc of the next function would
    otherwise be read as the tail of this one. A `/**` at this indentation ends
    the function above it for the same reason.
    """
    out: dict[str, list[str]] = {}
    current: str | None = None
    in_block = False
    for line in text.splitlines():
        stripped = line.strip()
        if in_block:
            if "*/" in stripped:
                in_block = False
            continue
        if stripped.startswith("/*"):
            if "*/" not in stripped:
                in_block = True
            current = None
            continue
        if stripped.startswith("//") or stripped.startswith("*"):
            continue
        m = FUNCTION.match(line)
        if m:
            current = m.group(1)
            out.setdefault(current, [])
        if current is not None:
            out[current].append(line)
    return out


def main() -> int:
    if not OCRM.is_file() or not SCREENS.is_dir():
        print(f"not found: {OCRM} (run me from the repository root)")
        return 2

    problems = []
    bodies = functions(OCRM.read_text())
    touching = {name: code for name, code in bodies.items() if any(TOUCHES.search(l) for l in code)}

    for name, code in sorted(touching.items()):
        if name not in BUILDERS:
            problems.append(
                f"  Ocrm.{name}() touches Export/Backup and is not in BUILDERS.\n"
                f"      A file that claims to hold everything reads the database, not the\n"
                f"      pairing: `booksWithRows()`, not `books()`. Say in\n"
                f"      tools/check-file-builders-read-the-phone.py which file this builds,\n"
                f"      or build it out of a function that is already listed."
            )
        elif not any(DATABASE in l for l in code):
            where = next((l.strip() for l in code if "books()" in l), "")
            problems.append(
                f"  Ocrm.{name}() builds a file and does not read `{DATABASE}`.\n"
                + (f"      {where}\n" if where else "")
                + f"      That is #140, #166 and #172: a book the pairing stopped naming is\n"
                f"      still a book somebody filed people under. It claims to be: {BUILDERS[name]}"
            )

    for name, reason in sorted(BUILDERS.items()):
        if name not in touching:
            problems.append(
                f"  Ocrm.{name}() no longer touches Export/Backup.\n"
                f"      Good - now delete its entry from BUILDERS, so the list keeps meaning\n"
                f"      something. It currently claims: {reason}"
            )

    screens = {path.name: path.read_text() for path in sorted(SCREENS.glob("*.kt"))}
    for name, text in screens.items():
        for call, source in sorted(FED_BY.items()):
            if call in text and source not in text:
                problems.append(
                    f"  {name} calls {call}…) without {source}.\n"
                    f"      The file is assembled from what Ocrm gathered, which reads every\n"
                    f"      book anything is filed under. A screen's own reads are about the\n"
                    f"      book on screen, and a file built from those is half a file."
                )

    if problems:
        print("Files that claim to hold everything:\n")
        print("\n".join(problems))
        return 1

    print(
        f"check-file-builders-read-the-phone: OK ({len(BUILDERS)} file builders, "
        f"all reading the database; {len(FED_BY)} screen calls fed by them)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
