#!/usr/bin/env python3
"""Everything the importer reads off the phone reaches the card (#214).

`Import from the phone` copies people out of the phone's address book. #202
taught it to read addresses, websites and nicknames, because it was telling
people by name that their card "already has everything the phone knows" without
having looked at three of the things the app shows on a sheet.

That fixed the comparison and the completing of a card already here. It did not
fix the card made for somebody who is **not** here yet: the plan was built with
seven positional arguments, so those same three took their defaults and were
never written. Measured: a person with all eight fields through `Import.card`
came out with no `ADR`, no `URL` and no `NICKNAME`, and the importer then
offered to add all three to the card it had just made. Importing twice was how
you got a complete card.

So, for every field `Import.Person` has: the new card has to carry it, or it is
listed below with a reason. The fields are read out of the data class rather
than listed here, so a field added later has to be decided about instead of
silently going missing for everybody who was only ever in the phone.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
IMPORT = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Import.kt"

# Fields the new card does not carry as a field of its own, and why.
NOT_CARRIED = {
    "id": "the phone provider's own key, used to keep a tick on screen across a redraw. "
          "It names a row in somebody else's database and means nothing in a vCard.",
    "name": "written as `FN` and `N` by `VCard.create`, which also has to cope with a "
            "person who has no name at all, so it cannot go through the plan.",
}

# Fields that are imported, but as a row beside the card rather than a line in
# it, and who writes them.
#
# Not the same thing as NOT_CARRIED, and kept apart on purpose: these are read,
# counted and shown, so asking whether `apply` writes them is asking the wrong
# question - a vCard has nowhere to put them. Excusing them from that check and
# stopping there is how #214 comes back one file over, so the writer is named
# here and looked for, and the count is not excused at all.
BESIDE_THE_CARD = {
    "occasions": (
        "shared/src/commonMain/kotlin/club/cloudless/allo/data/Ocrm.kt",
        "fileDates",
        "a date that is not a birthday is a row of kind `DATE` - the same row the form "
        "writes, `Titles` names and the reminders announce. There is no `ANNIVERSARY` "
        "line in what this app writes onto a card, so the import files it beside one "
        "(#304).",
    ),
}

problems = []
src = IMPORT.read_text()

person = re.search(r"data class Person\(\s*(.*?)\n    \)", src, re.S)
if not person:
    problems.append("`data class Person` cannot be read (#214)")
    fields = []
else:
    body = "\n".join(
        line for line in person.group(1).splitlines()
        if not line.strip().startswith(("//", "*", "/*"))
    )
    fields = re.findall(r"(?m)^\s*val (\w+):", body)

if not problems and len(fields) < 5:
    problems.append(f"only {len(fields)} fields read off `Person`, which cannot be right (#214)")

# What `card()` hands to the plan. By name on purpose: positionally is how the
# three went missing, and a reader cannot tell a seventh argument from an
# eighth.
card = re.search(r"fun card\(uid: String, person: Person\): VCard \{(.*?)\n    \}", src, re.S)
if not card:
    problems.append("`Import.card` cannot be read (#214)")
    card_src = ""
else:
    card_src = card.group(1)
    plan_call = re.search(r"Plan\(\s*(.*?)\n            \)", card_src, re.S)
    if not plan_call:
        problems.append("the plan built by `Import.card` cannot be read (#214)")
    elif re.search(r"Plan\(person, ", card_src):
        problems.append(
            "`Import.card` builds the plan positionally again: that is exactly how "
            "`addresses`, `websites` and `nickname` went missing, because nothing in a "
            "list of seven says which seven they are (#214)"
        )

for field in fields:
    if field in NOT_CARRIED:
        if not NOT_CARRIED[field].strip():
            problems.append(f"`Person.{field}` is listed as not carried, with no reason given (#214)")
        continue
    if field in BESIDE_THE_CARD:
        continue
    if f"{field} = person.{field}" not in card_src:
        problems.append(
            f"`Import.card` does not pass `{field}`: somebody new would arrive without it, and "
            f"the importer would then offer to add it to the card it had just made (#214)"
        )

# Passing it is half of it. A field in the plan that `apply` does not write is
# the same loss one step later, and it is also what the completing of an
# existing card depends on.
apply_fn = re.search(r"fun apply\(card: VCard, plan: Plan\): VCard \{(.*?)\n    \}", src, re.S)
if not apply_fn:
    problems.append("`Import.apply` cannot be read (#214)")
else:
    for field in fields:
        if field in NOT_CARRIED:
            continue
        if field in BESIDE_THE_CARD:
            where, writer, why = BESIDE_THE_CARD[field]
            path = ROOT / where
            if not why.strip():
                problems.append(
                    f"`Person.{field}` is listed as written beside the card, with no reason "
                    f"given (#304)"
                )
            if not path.exists():
                print(
                    "check-the-import-keeps-what-the-phone-knows: CANNOT CHECK\n"
                    f"  - `{where}` is gone, and it is where `{field}` is supposed to be written:\n"
                    f"    this check cannot tell whether the import still keeps it"
                )
                sys.exit(2)
            beside = path.read_text()
            if f"fun {writer}" not in beside:
                problems.append(
                    f"`{writer}` is gone from `{where}`, so `{field}` is read off the phone, "
                    f"counted and offered, and nothing writes it anywhere (#304)"
                )
            elif field not in beside:
                problems.append(
                    f"`{where}` no longer mentions `{field}` at all, so whatever `{writer}` "
                    f"writes now, it is not what the import read off the phone (#304)"
                )
            if f"plan.{field}" in apply_fn.group(1):
                problems.append(
                    f"`Import.apply` writes `{field}` onto the card after all: either the card "
                    f"has a field for it and this list is wrong, or something is being written "
                    f"into a vCard line that does not mean that (#304)"
                )
            continue
        if f"plan.{field}" not in apply_fn.group(1):
            problems.append(
                f"`Import.apply` does not write `{field}`: it would be read off the phone, "
                f"carried in the plan, offered on screen, and then dropped (#214)"
            )

# And the screen has to say what it would add. A field added in silence is a
# person agreeing to something they were not told about.
additions = re.search(r"val additions: Int\s*\n\s*get\(\) =(.*?)\n\n", src, re.S)
if not additions:
    problems.append("`Plan.additions` cannot be read (#214)")
else:
    for field in fields:
        if field in NOT_CARRIED:
            continue
        if field not in additions.group(1):
            problems.append(
                f"`Plan.additions` does not count `{field}`: a card missing only that would "
                f"read as \"already has everything the phone knows\", which is the sentence "
                f"#202 was opened about (#214)"
            )

if problems:
    print("check-the-import-keeps-what-the-phone-knows: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-the-import-keeps-what-the-phone-knows: OK (every field of `Import.Person` is passed "
    "by name, written, and counted, or written down as not carried with a reason)"
)
