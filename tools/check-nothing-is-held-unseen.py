#!/usr/bin/env python3
"""Whatever the app holds about somebody, a screen shows it (#200).

Measured: a card with `ADR;TYPE=HOME:;;Calle Mayor 3;Teruel;;44001;Spain` was
returned by a search for "Teruel", and her sheet - every tab, every row - did
not contain the word. The app answered with somebody and then had nothing to
show for why, which from the outside reads as the search being wrong about her.

Three fields were in that position at once: the address, the website and the
nickname. All read by `VCard`, all written into the archive, all searchable
since #190, none of them on any screen. `VCard`'s own KDoc said so - "no screen
in this app shows these" - which is how long that can sit there without
anybody noticing.

So the rule is drawn from the archive rather than from a list kept here: every
field of `Export.Person`, which is the app's own statement of what it knows
about a person, has to be shown somewhere. A new field added to the archive
fails this until a screen shows it, which is the moment to decide where - not
months later, when a search finds somebody by it.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
EXPORT = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Export.kt"
SCREENS = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app"
SHEET = SCREENS / "ContactScreen.kt"
STRINGS = {
    "en": ROOT / "composeApp/src/commonMain/composeResources/values/strings.xml",
    "es": ROOT / "composeApp/src/commonMain/composeResources/values-es/strings.xml",
}

# Where each of the archive's fields is shown. The pattern is what a screen has
# to contain, so that moving a row is fine and deleting it is not.
SHOWN_BY = {
    "name": r"\bc\.name\b",
    "nickname": r"c\.card\.nickname",
    "phones": r"c\.card\.phones",
    "emails": r"c\.card\.emails",
    "organization": r"c\.card\.organization",
    "addresses": r"c\.card\.addresses",
    "websites": r"c\.card\.websites",
    "birthday": r"c\.card\.birthday",
    "note": r"c\.card\.note",
    "cadence": r"Cadence\.of\(c\.card\)",
    # The card's CATEGORIES (#337): searchable since #190 like everything a
    # person wrote, so the sheet has to show them - checked on the sheet below.
    "groups": r"Groups\.of\(c\.card\)",
}
# An identity rather than something about a person: it is on no screen on
# purpose, because nobody has ever wanted to read one.
EXEMPT = {"uid"}
# What the rows are labelled with. A row with no label is a value with no idea
# what it is, and a missing string is a crash at the moment it is shown.
LABELS = ("contact_address", "contact_website", "contact_nickname", "contact_groups")

problems = []


def no_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return "\n".join(re.sub(r"//.*$", "", line) for line in text.splitlines())


# The archive's own idea of a person, read rather than restated.
export = EXPORT.read_text()
block = re.search(r"data class Person\((.*?)\n    \)", export, re.S)
if not block:
    problems.append(
        "`Export.Person` cannot be found, so this gate cannot tell what the app says it knows "
        "about somebody (#200)"
    )
    fields = []
else:
    fields = re.findall(r"(?m)^\s*val (\w+):", no_comments(block.group(1)))
    if len(fields) < 8:
        problems.append(f"`Export.Person` has only {len(fields)} fields, which does not look right (#200)")

screens = "\n".join(no_comments(p.read_text()) for p in sorted(SCREENS.glob("*.kt")))

for field in fields:
    if field in EXEMPT:
        continue
    pattern = SHOWN_BY.get(field)
    if pattern is None:
        problems.append(
            f"`{field}` is written into the archive and this gate does not know which screen "
            f"shows it: either show it and say so here, or the app holds something about "
            f"somebody that nobody can read - and the search will find her by it (#200)"
        )
    elif not re.search(pattern, screens):
        problems.append(
            f"no screen reads `{field}` any more: it is still archived and still searchable, so "
            f"a search would answer with somebody the app then has nothing to show for (#200)"
        )

# The three that were missing, checked on the sheet itself rather than anywhere
# on any screen: the details tab is where the rest of the card is, and a value
# shown on some other screen instead would not answer the search that found her.
sheet = no_comments(SHEET.read_text())
for field in ("nickname", "addresses", "websites"):
    # One line, tying the field to a row built from it. Not "the file mentions
    # both somewhere": the sheet reads nine things about a person, and a
    # pattern loose enough to pair any of them with any row is a pattern that
    # passes while the row is gone (#198 was found that way).
    if not re.search(rf"(?m)^.*c\.card\.{field}.*add\(Detail\(.*$", sheet):
        problems.append(
            f"the details tab does not build a row from `c.card.{field}`: it is archived and "
            f"searchable, and the sheet is where somebody looks after a search answers (#200)"
        )

# The groups on the sheet itself and not only as chips on People (#337): a
# search for "family" answers with somebody, and their sheet is where it has
# to say why.
if not re.search(r"Groups\.of\(c\.card\)", sheet):
    problems.append(
        "the sheet does not read `Groups.of(c.card)`: a search finds somebody by a group "
        "and their sheet has nothing to show for it (#337)"
    )

for lang, path in STRINGS.items():
    text = path.read_text()
    for key in LABELS:
        if f'name="{key}"' not in text:
            problems.append(f"`{key}` is missing from the {lang} strings (#200)")

if problems:
    print("check-nothing-is-held-unseen: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    f"check-nothing-is-held-unseen: OK (all {len(fields)} fields of the archive are on a screen, "
    "the card's own rows are on the sheet, and both languages have the labels)"
)
