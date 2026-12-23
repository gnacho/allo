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
    # The name was exempt here until a card kept the number `Import.card` had
    # named it after, while the phone had learnt who they were and the screen
    # said the card already had everything the phone knows (#292). Written
    # through `rename` rather than `set`, so `N` follows `FN` instead of being
    # left spelling out the number (#47).
    "name": ("CommonDataKinds.StructuredName", r"\.rename\("),
}
# Not things the phone's address book has an idea of. The uid is this app's own
# key, and a rhythm of keeping in touch is this app's whole reason to exist - no
# other address book has one to copy. The name used to be here too, as the
# person rather than something about them, which held right up until a card went
# on being called `+34600999888` with the phone knowing better (#292).
NOT_ON_A_PHONE = {"uid", "cadence"}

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

# 2b. The plan has somewhere to carry it. Found by breaking the gate: taking
#    the name out of `Plan` altogether passed every check here, because the
#    count is read against the plan's own fields and a field that is not there
#    is a field nothing asks about. A field the phone is asked for and the card
#    can receive has to survive the plan, or the reading of it is for nothing.
for field in FROM_PHONE:
    if field in imported and field not in planned:
        problems.append(
            f"`{field}` is read off the phone and `Import.Plan` has nowhere to carry it, so it is "
            f"asked for, parsed and then dropped before anybody is offered it (#292)"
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

# 6. The maybe section names what it looked at, in both languages (#278).
#
#    `import_section_maybe_hint` is the one sentence somebody has while
#    deciding whether two people are the same person. It used to say "no number
#    and no address" in English and "ningún teléfono ni correo" in Spanish,
#    while the filter checked phones and emails - so a card holding an address
#    was offered as having nothing to check the name against, with the address
#    sitting right there, and the two languages did not even agree on the
#    claim. The fields are read from the filter rather than listed here: one
#    added there has to be said on screen rather than forgotten.
FIELD_WORDS = {
    "phones": {"en": ("number",), "es": ("teléfono",)},
    "emails": {"en": ("email",), "es": ("correo",)},
    "addresses": {"en": ("address",), "es": ("dirección",)},
}
STRINGS = {
    "en": ROOT / "composeApp/src/commonMain/composeResources/values/strings.xml",
    "es": ROOT / "composeApp/src/commonMain/composeResources/values-es/strings.xml",
}

name_only = no_comments(imp).split("private fun nameOnly", 1)
if len(name_only) == 1:
    problems.append(
        "`Import.nameOnly` is gone: the maybe section's sentence is about what it filters on, "
        "so this check cannot tell whether the sentence is still true (#278)"
    )
else:
    body = name_only[1].split("\n    private fun ", 1)[0].split("\n    fun ", 1)[0]
    checked = set(re.findall(r"it\.card\.(\w+)\.isEmpty\(\)", body))
    unknown = checked - set(FIELD_WORDS)
    if unknown:
        problems.append(
            f"`Import.nameOnly` now also checks {sorted(unknown)}, which this gate has no word "
            f"for: add it to FIELD_WORDS and say it in both languages (#278)"
        )
    for lang, path in STRINGS.items():
        hint = re.search(
            r'<string name="import_section_maybe_hint">(.*?)</string>', path.read_text(), re.S
        )
        if not hint:
            problems.append(f"`import_section_maybe_hint` is missing from the {lang} strings (#278)")
            continue
        said = hint.group(1).lower()
        for field in checked & set(FIELD_WORDS):
            if not any(w in said for w in FIELD_WORDS[field][lang]):
                problems.append(
                    f"the {lang} `import_section_maybe_hint` does not say it looked at `{field}`, "
                    f"which `Import.nameOnly` checks - somebody decides whether two people are the "
                    f"same person on that sentence (#278)"
                )
        for field in set(FIELD_WORDS) - checked:
            if any(w in said for w in FIELD_WORDS[field][lang]):
                problems.append(
                    f"the {lang} `import_section_maybe_hint` claims `{field}` was checked and "
                    f"`Import.nameOnly` does not check it (#278)"
                )

# 7. The line above the list names a destination it can keep (#294).
#
#    "They will be copied to /carddav/u/work/." was said over a list with
#    people already here in it, who are completed where their card lives -
#    across every book, deliberately, since #125. Measured with two books: the
#    new person landed in the account, and a birthday for somebody in the
#    phone's own book landed there, under a sentence promising the account.
#    With one book it is true, which is why nobody noticed. So the longer
#    sentence has to exist in both languages, say where the rest are written,
#    and be chosen by a condition that knows both things that make the short
#    one false.
SCREEN = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/ImportScreen.kt"
BOOK_WORD = {"en": "book", "es": "libro"}
screen = SCREEN.read_text(encoding="utf-8")

if "Res.string.import_into" not in screen:
    print(
        "check-import-reads-what-the-phone-knows: CANNOT CHECK\n"
        "  - the import screen no longer says where contacts are going, which is what #294 is about"
    )
    sys.exit(2)

for lang, path in STRINGS.items():
    text = path.read_text(encoding="utf-8")
    said = re.search(r'<string name="import_into_and_stay">(.*?)</string>', text, re.S)
    if not said:
        problems.append(
            f"`import_into_and_stay` is missing from the {lang} strings: the one line above the "
            f"list would be back to naming a book for people written somewhere else (#294)"
        )
        continue
    if "%1$s" not in said.group(1):
        problems.append(f"the {lang} `import_into_and_stay` names no book at all (#294)")
    if BOOK_WORD[lang] not in said.group(1).lower():
        problems.append(
            f"the {lang} `import_into_and_stay` does not say where the rest are written. It is the "
            f"half of the sentence the short one was missing (#294)"
        )

chosen = re.search(r"if \((\w+)\) Res\.string\.import_into_and_stay else Res\.string\.import_into", screen)
if not chosen:
    problems.append(
        "nothing chooses between the two destination sentences, so one of them is said always (#294)"
    )
else:
    condition = re.search(rf"val {chosen.group(1)} = ([^\n]*)", screen)
    said_by = condition.group(1) if condition else ""
    if "books" not in said_by:
        problems.append(
            "the destination sentence is chosen without looking at how many books there are, and "
            "with one book the short sentence is the true one (#294)"
        )
    if "isNew" not in said_by:
        problems.append(
            "the destination sentence is chosen without looking at whether anybody is being "
            "completed, which is who it is wrong about (#294)"
        )

# 8. A date that is not a birthday arrives as what it is (#304).
#
#    The phone keeps every date in one table and tells them apart by a type.
#    The reader asked for that table from the start and kept only
#    `TYPE_BIRTHDAY`, which is right - importing a wedding as a birthday has
#    the app congratulate somebody on the wrong day - and dropped the rest in
#    silence, while the row said "Already has everything the phone knows" and
#    had no checkbox at all. Measured with one `contact_event` row and nothing
#    else changed between the two runs: `data2 = 1` was nothing to add,
#    `data2 = 3` was "Adds birthday".
#
#    Checks 1 to 7 all passed on that, because the field they follow is
#    `birthday` and `birthday` was read. What is followed here is the other
#    half: the kinds of date, from the phone's type to the app's own slug, and
#    the one field of a plan that is written beside the card rather than into
#    it.
OCRM = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/data/Ocrm.kt"
LABELS = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/Labels.kt"

event_kind = re.search(r"private fun eventKind\(type: Int\?\): String = when \(type\) \{(.*?)\n    \}", reader, re.S)
known_slugs = re.search(r"fun dateKindLabel\(slug: String\?\): String = when \(slug\) \{(.*?)\n\}", LABELS.read_text(encoding="utf-8"), re.S)
ocrm = no_comments(OCRM.read_text(encoding="utf-8"))
written_people = re.search(r"fun importPeople\(plans: List<Import\.Plan>\): Import\.Written \{(.*?)\n    \}\n", ocrm, re.S)

if not event_kind or not known_slugs or not written_people:
    print(
        "check-import-reads-what-the-phone-knows: CANNOT CHECK\n"
        "  - `SystemContacts.eventKind`, `dateKindLabel` or `Ocrm.importPeople` cannot be read, and\n"
        "    they are the three ends of what #304 was about: the phone's kinds of date, the app's\n"
        "    own, and the one field of a plan that is not written onto the card"
    )
    sys.exit(2)

kinds = event_kind.group(1)
slugs = set(re.findall(r'"(\w+)" ->', known_slugs.group(1)))
produced = set(re.findall(r'-> "(\w+)"', kinds))

# 8a. A row is only a birthday when the phone says so. Without the type being
#     named, every anniversary in the address book becomes a birthday.
if "TYPE_BIRTHDAY" not in reader:
    problems.append(
        "the reader no longer asks whether an event row is a birthday, so every wedding and "
        "every date somebody keeps for their own reasons would be imported as one and announced "
        "on the wrong day (#304)"
    )

# 8b. And nothing else becomes one by the back door: an `else` falling through
#     to `birthday` is the same mistake written in the other file.
if "birthday" in produced:
    problems.append(
        "`eventKind` turns a date that is not a birthday into one, which is the thing the reader "
        "refuses to do two lines above it (#304)"
    )

# 8c. `deceased` is the app's fourth kind and the phone has no counterpart for
#     it, so nothing may be guessed into it.
if "deceased" in produced:
    problems.append(
        "`eventKind` imports a date as `deceased`, which no phone says: it would put the worst "
        "possible wrong word on somebody's card (#304)"
    )

# 8d. Every slug it does produce is one the app knows. An unknown one is drawn
#     as a birthday wherever it is shown, which is how this would come back.
for slug in sorted(produced - slugs):
    problems.append(
        f"`eventKind` imports a date as `{slug}`, which `dateKindLabel` has no name for: the row "
        f"would be shown as a birthday, which is what reading it as a birthday was avoiding (#304)"
    )

# 8e. The plan's dates are written. Check 4 follows the fields `Import.apply`
#     writes onto the card, and this one cannot be there - a date is a row of
#     its own. Both halves of the import, because the break that passes
#     everything else is writing them for the people arriving and not for the
#     people already here, who are exactly the ones the false sentence was
#     about.
if "occasions" in planned:
    halves = re.split(r"\n\s*\} else \{\n", written_people.group(1), maxsplit=1)
    if len(halves) != 2:
        print(
            "check-import-reads-what-the-phone-knows: CANNOT CHECK\n"
            "  - `importPeople` no longer has the two halves #304 is about, so this cannot tell\n"
            "    whether a date is written for the people already here as well as the arrivals"
        )
        sys.exit(2)
    for half, who in zip(halves, ("somebody arriving from the phone", "somebody already here")):
        if "occasions" not in half:
            problems.append(
                f"`importPeople` does not write the plan's dates for {who}: they would be read off "
                f"the phone, counted, offered, ticked and then dropped (#304)"
            )
    if "occasions" not in screen:
        problems.append(
            "the import row does not say what date it is adding, so a wedding would be offered as "
            "an unexplained tick on a row with nothing else to add (#304)"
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
