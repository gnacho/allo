#!/usr/bin/env python3
"""The readable file says when something is over (#210).

`Export everything` promises one readable file with everything written about
somebody, and since #164 that file is the archive: what is kept when the phone
is gone. Measured by rendering it:

    #### 2023-11-14 · Pendiente

    #### 2023-11-14 · Ya hecha

    #### Ya pagada

    - Tipo: they_owe
    - Cantidad: 900.00 EUR

The finished task read exactly like the open one, and the debt that had been
paid back read exactly like a live one - the larger of the two, so a reader
taking the file at its word came away believing they were owed 900 EUR.

A file nobody keeps is an inconvenience. A file that is kept and is wrong is
believed, which is worse than having none.

So: for every kind the app stores, whatever field stops it from being true any
more has to be printed. The kinds are read off the model rather than listed
here, so a new one has to be decided about; a kind with no such field is fine
and needs a reason written next to it.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MODEL = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Model.kt"
EXPORT = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Export.kt"

# Kinds with a field that ends them, and what the export has to read to say so.
ENDS = {
    "TASK": r'd\.long\("completed_at"\)',
    "DEBT": r'd\.string\("status"\) == "settled"',
    # A gift's status is the whole of what it is - an idea, given, received -
    # and goes out through the same `type` line as everybody else's.
    "GIFT": r'type\(d\.string\("status"\)\)',
}
# And kinds that nothing ends, with why. A reason, not a shrug: the test is
# whether a reader a year from now could be misled by its absence.
NEVER_OVER = {
    "NOTE": "a note is what somebody wrote down; it does not stop having been written.",
    "JOURNAL_ENTRY": "the same, and it is dated, so it reads as a day rather than as a state.",
    "ACTIVITY": "a conversation that happened happened. There is nothing to finish.",
    "REMINDER": "recurring by nature - it has a next date rather than an end - and the one "
                "that is switched off is deleted rather than kept as a dead row.",
    "DATE": "a birthday does not complete. It comes round again.",
    "RELATIONSHIP": "ending one means deleting the row; there is no settled relationship kept "
                    "on file.",
    "PET": "a pet's death is recorded as a date on the pet, which the export already prints, "
           "rather than as a status on the row.",
    "LIFE_EVENT": "an event is a thing that happened on a day, and the day is the heading.",
}

problems = []


def no_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return "\n".join(re.sub(r"//.*$", "", line) for line in text.splitlines())


export = no_comments(EXPORT.read_text())

# `details` is where the short labelled facts are written. Read on its own so
# that a field mentioned elsewhere in the file - in `when_`, in `body` - cannot
# pass for being printed as a fact.
details = re.search(r"private fun details\(.*?\n    \}", export, re.S)
if not details:
    problems.append("`Export.details` cannot be read (#210)")
    details_src = ""
else:
    details_src = details.group(0)

kinds = re.findall(r'(?m)^\s*(\w+)\("[\w_]+", "[\w-]+"', MODEL.read_text())
if not kinds:
    problems.append("`enum class Kind` cannot be read (#210)")

for kind in kinds:
    if kind in NEVER_OVER:
        if not NEVER_OVER[kind].strip():
            problems.append(
                f"`Kind.{kind}` is listed as never being over, with no reason given (#210)"
            )
        continue
    pattern = ENDS.get(kind)
    if pattern is None:
        problems.append(
            f"`Kind.{kind}` is in neither list: either something ends it and the archive has "
            f"to say so, or nothing does and that needs writing down here. A kind nobody "
            f"decided about is one the file quietly reads as still waiting (#210)"
        )
    elif not re.search(pattern, details_src):
        problems.append(
            f"`Export.details` no longer prints what ends a `Kind.{kind}`: the file would "
            f"read a finished one exactly like a live one, and the file is the archive (#210)"
        )

# And the words for it exist in both languages, since a label the catalogue
# does not have is a label that cannot be printed.
for lang in ("values", "values-es"):
    strings = ROOT / f"composeApp/src/commonMain/composeResources/{lang}/strings.xml"
    text = strings.read_text()
    for name in ("export_status", "export_settled", "export_finished"):
        if f'name="{name}"' not in text:
            problems.append(f"`{name}` is missing from `{lang}/strings.xml` (#210)")

# The wording is built in one place; a field added to `Words` and never filled
# in there is a blank label in a real file, which no test of the core catches.
labels = (ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/Labels.kt").read_text()
words = re.search(r"data class Words\((.*?)\n    \)", EXPORT.read_text(), re.S)
if not words:
    problems.append("`Export.Words` cannot be read (#210)")
else:
    built = re.search(r"return Export\.Words\((.*?)\n    \)", labels, re.S)
    for field in re.findall(r"(?m)^\s*val (\w+):", no_comments(words.group(1))):
        if built and not re.search(rf"(?m)^\s*{field} =", built.group(1)):
            problems.append(
                f"`Words.{field}` is never given a wording in `exportWords`: it has a default "
                f"and the file would print whatever that is, in either language (#210)"
            )

if problems:
    print("check-the-archive-says-what-is-over: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-the-archive-says-what-is-over: OK (every kind either prints what ends it or is "
    "written down as never being over, and the words exist in both languages)"
)
