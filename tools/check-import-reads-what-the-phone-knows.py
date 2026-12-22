#!/usr/bin/env python3
"""The importer reads what the phone knows, and its count says so (#202).

Measured on a device. A contact in the phone's own address book with a street,
a website and a name he goes by; his card in the app with a phone and an email.
The import screen put him under "Already here, nothing to add" and said, by
name:

    Already has everything the phone knows

It was false. The reader asked for six kinds of row and not those three, so
they were never copied and never counted - and somebody told there is nothing
left to copy does not look again.

What that sentence needs to be true is a chain, and any link alone breaks it
quietly: the archive knows a field, the importer has somewhere to put it, the
phone is asked for it, the count includes it, and `apply` writes it. A field
counted but never written imports nothing; a field written but never counted
is offered to nobody. So all five are checked here, and the list of fields is
read from the archive rather than kept in this file - a field added there has
to be decided about rather than forgotten.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
EXPORT = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Export.kt"
IMPORT = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Import.kt"
READER = ROOT / "composeApp/src/androidMain/kotlin/club/cloudless/allo/app/SystemContacts.kt"

# What the phone is asked for, per field, and what `apply` has to write.
FROM_PHONE = {
    "phones": ("CommonDataKinds.Phone", r'card\.add\("TEL"'),
    "emails": ("CommonDataKinds.Email", r'card\.add\("EMAIL"'),
    "birthday": ("CommonDataKinds.Event", r'card\.set\("BDAY"'),
    "organization": ("CommonDataKinds.Organization", r'card\.set\("ORG"'),
    "note": ("CommonDataKinds.Note", r'card\.set\("NOTE"'),
    "addresses": ("CommonDataKinds.StructuredPostal", r'card\.addStructured\("ADR"'),
    "websites": ("CommonDataKinds.Website", r'card\.add\("URL"'),
    "nickname": ("CommonDataKinds.Nickname", r'card\.set\("NICKNAME"'),
}
# Not things the phone's address book has an idea of. The name is the person
# rather than something about them, the uid is this app's own key, and a rhythm
# of keeping in touch is this app's whole reason to exist - no other address
# book has one to copy.
NOT_ON_A_PHONE = {"uid", "name", "cadence"}

problems = []


def no_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return "\n".join(re.sub(r"//.*$", "", line) for line in text.splitlines())


def fields_of(text, name):
    block = re.search(rf"data class {name}\((.*?)\n    \)", text, re.S)
    return re.findall(r"(?m)^\s*val (\w+):", no_comments(block.group(1))) if block else []


archive = fields_of(EXPORT.read_text(), "Person")
imported = fields_of(IMPORT.read_text(), "Person")
planned = fields_of(IMPORT.read_text(), "Plan")
reader = no_comments(READER.read_text())
imp = no_comments(IMPORT.read_text())

if not archive or not imported or not planned:
    problems.append("`Export.Person`, `Import.Person` or `Import.Plan` cannot be read (#202)")

# 1. Everything the archive says the app knows about somebody can come from the
#    phone, or is listed above as something no phone has.
for field in archive:
    if field in NOT_ON_A_PHONE:
        continue
    if field not in imported:
        problems.append(
            f"`{field}` is in the archive and `Import.Person` has nowhere to put it: the phone's "
            f"copy of it can never be copied, while the screen says there is nothing left to "
            f"take (#202)"
        )

# 2. The phone is actually asked for it. The reader queries one list of row
#    kinds, and a field missing from that list reads as empty for everybody.
#    The registration itself, not the name anywhere in the file: taking the
#    postal row out of that list still left `CommonDataKinds.StructuredPostal`
#    written twice further down, in the code that reads its fields and its
#    type, so the break passed. Found by breaking it on purpose.
for field, (kind, _) in FROM_PHONE.items():
    if field in imported and f"{kind}.CONTENT_ITEM_TYPE to" not in reader:
        problems.append(
            f"the reader does not ask the phone for `{kind}`, so `{field}` arrives empty from "
            f"every contact and nobody is told why (#202)"
        )

# 3. The count includes it. This is the sentence itself: "nothing to add" is
#    `additions == 0`, so a field left out of that sum is a field the app holds
#    somebody's copy of and declares there is nothing to copy.
additions = re.search(r"val additions: Int\s*\n\s*get\(\) =(.*?)\n\n", imp, re.S)
if not additions:
    problems.append("`Plan.additions` cannot be read, and it is what \"nothing to add\" means (#202)")
else:
    counted = additions.group(1)
    for field in planned:
        if field in ("person", "match", "uncertain"):
            continue
        if not re.search(rf"\b{field}\b", counted):
            problems.append(
                f"`{field}` is planned and not counted: `isNoop` would call it nothing to add, "
                f"and the row would say the card already has everything the phone knows (#202)"
            )

# 4. And `apply` writes it, because a field counted and not written offers
#    somebody an import that does nothing.
for field, (_, written) in FROM_PHONE.items():
    if field in imported and not re.search(written, imp):
        problems.append(
            f"`Import.apply` does not write `{field}` onto the card: it would be offered, "
            f"counted, ticked and then quietly not imported (#202)"
        )

# 5. A second address does not replace the first. `setStructured` is right for
#    `N` and wrong here: somebody has a home and a work address.
if re.search(r'setStructured\("ADR"', imp):
    problems.append(
        "`Import.apply` writes `ADR` with `setStructured`, which replaces every address on the "
        "card: importing a work address would drop where somebody lives (#202)"
    )

if problems:
    print("check-import-reads-what-the-phone-knows: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-import-reads-what-the-phone-knows: OK (every field of the archive can come from the "
    "phone, is asked for, is counted and is written)"
)
