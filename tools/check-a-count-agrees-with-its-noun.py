#!/usr/bin/env python3
"""
A number printed next to a noun agrees with it, in both languages (#244).

Measured on a device, on the screen somebody reaches the first time they
connect an account to a phone they had been using without one:

    Written on this phone: 1 contacts, 1 entries.

That came from a `<string>` with two `%d` in it, three lines above a
`<plurals>` doing the same job properly. One person and one note is not an
unusual case there: it is what somebody has the first time they try the app
without a server.

Two counts in one sentence cannot be one `<plurals>` - the plural machinery
selects on a single quantity - so the sentence is composed from two pluralised
pieces, which is what `%1$s, %2$s` is for.

What this checks, for English and Spanish alike:

  - the four sentences this was found in are `<plurals>` with both forms;
  - the two composed sentences take strings, not numbers, so nobody quietly
    puts the counts back into the sentence;
  - no `<string>` carries more than one `%d`. A second count in a sentence is
    the shape that cannot be pluralised at all;
  - every `<string>` with a `%d` left is one of the few where a number is not a
    count of things - a day, a year, an HTTP status - and each is listed here
    with the reason. A new one has to be thought about rather than written;
  - the screens ask for them with `pluralStringResource`. A `<plurals>` read
    with `stringResource` does not compile, but the composed sentences would
    happily take integers again.

`home_last_contact` ("Last contact %1$d days ago") is deliberately allowed:
`Feed.overdue` only reports somebody when `days > cadence.days` and the
shortest cadence is a day, so it never prints one.
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LANGS = {
    "en": ROOT / "composeApp/src/commonMain/composeResources/values/strings.xml",
    "es": ROOT / "composeApp/src/commonMain/composeResources/values-es/strings.xml",
}
SCREENS = (
    ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/OtherScreens.kt",
    ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/ImportScreen.kt",
)

# Must be plurals, in every language, with both forms.
COUNTED = (
    # An import does two things and said both with the first of these, so
    # somebody whose card was completed where it stood was told a contact had
    # been copied and went looking for a name that was never added (#288).
    "import_done",
    "import_done_completed",
    "local_move_contacts",
    "local_move_entries",
    "restore_added_people",
    "restore_added_entries",
    "restore_done_kept",
    "restore_done_orphans",
)

# Sentences built from pluralised pieces: they take strings, never counts.
COMPOSED = ("local_move_counts", "restore_done_added", "import_done_both")

# A `%d` that is not a count of things. Each one needs a reason, because the
# point of this gate is that writing a new one is a decision.
NOT_A_COUNT = {
    "date_day_month": "a day of the month",
    "date_day_month_year": "a day and a year",
    "date_month_year": "a year",
    "orphans_and_more": "'and N more' has no noun after the number",
    "home_last_contact": "Feed.overdue needs days > cadence.days, and the shortest cadence is a day, so it never prints one",
    "refused_why": "an HTTP status, not a quantity",
    "refused_why_plain": "an HTTP status, not a quantity",
}

def arguments(text: str, at: int) -> list[str]:
    """The arguments of the call whose open bracket is at or after [at].

    Split on the commas of this call only: a pluralised piece is itself a call
    with commas in it, and splitting on all of them turns one argument into
    three that look like bare counts.
    """
    start = text.find("(", at)
    depth, args, current = 0, [], ""
    for ch in text[start:]:
        if ch in "([":
            depth += 1
            if depth == 1:
                continue
        elif ch in ")]":
            depth -= 1
            if depth == 0:
                args.append(current)
                break
        if depth == 1 and ch == ",":
            args.append(current)
            current = ""
            continue
        current += ch
    return [a.strip() for a in args if a.strip()]


problems = []

for lang, path in LANGS.items():
    text = path.read_text(encoding="utf-8")

    for name in COUNTED:
        block = re.search(rf'<plurals name="{name}">(.*?)</plurals>', text, re.S)
        if not block:
            problems.append(
                f"`{name}` is not a `<plurals>` in {lang}. A count written into a fixed sentence says "
                f"\"1 contacts\" the first time somebody uses it (#244)"
            )
            continue
        for quantity in ("one", "other"):
            if f'quantity="{quantity}"' not in block.group(1):
                problems.append(f"`{name}` has no `{quantity}` form in {lang}")

    for name in COMPOSED:
        sentence = re.search(rf'<string name="{name}">(.*?)</string>', text, re.S)
        if not sentence:
            problems.append(f"`{name}` is missing from the {lang} strings")
            continue
        body = sentence.group(1)
        if re.search(r"%\d?\$?d", body):
            problems.append(
                f"`{name}` takes a number again in {lang}. It is two counts in one sentence, which no "
                f"`<plurals>` can select on: the pieces are pluralised and this sentence joins them (#244)"
            )
        if body.count("%1$s") != 1 or body.count("%2$s") != 1:
            problems.append(f"`{name}` no longer joins two pluralised pieces in {lang}")

    for m in re.finditer(r'<string name="([^"]+)">(.*?)</string>', text, re.S):
        name, body = m.group(1), m.group(2)
        found = re.findall(r"%\d?\$?d", body)
        if not found:
            continue
        if len(found) > 1 and name not in NOT_A_COUNT:
            problems.append(
                f"`{name}` ({lang}) has {len(found)} numbers in one sentence. Two counts cannot be "
                f"pluralised together: compose the sentence from pluralised pieces (#244)"
            )
            continue
        if name not in NOT_A_COUNT:
            problems.append(
                f"`{name}` ({lang}) prints a number inside a fixed sentence. Either it is a count, and "
                f"belongs in a `<plurals>`, or it is not, and belongs in this gate's list with the reason why"
            )

screens = "\n".join(path.read_text(encoding="utf-8") for path in SCREENS)
for name in COUNTED:
    if f"Res.plurals.{name}" not in screens:
        problems.append(f"nothing asks for `{name}`, so the plural forms are written and never used")
for name in COMPOSED:
    at = screens.find(f"Res.string.{name},")
    if at < 0:
        problems.append(f"`{name}` is not formatted anywhere this gate can read")
        continue
    # Everything after the sentence itself, which is the first argument.
    pieces = arguments(screens, screens.rfind("(", 0, at))[1:]
    if not pieces:
        problems.append(f"`{name}` is handed no pieces at all")
        continue
    # The pieces either pluralise where they are handed over, or they are
    # names standing for a pluralised piece built a few lines up - which is
    # what a sentence assembled outside a composable looks like. A count
    # handed straight to the sentence is neither.
    for arg in pieces:
        if "pluralStringResource" in arg or "getPluralString" in arg:
            continue
        held = re.search(rf"\b(?:val|var)\s+{re.escape(arg)}\s*=\s*([^\n]*)", screens)
        if held and ("pluralStringResource" in held.group(1) or "getPluralString" in held.group(1)):
            continue
        problems.append(
            f"`{name}` is given `{arg}`, which is not a pluralised piece. Handing it the counts straight "
            f"brings back \"1 contacts, 1 entries\" (#244)"
        )

if problems:
    print("check-a-count-agrees-with-its-noun: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print("check-a-count-agrees-with-its-noun: OK (counts are pluralised in both languages, and the two-count sentences are composed)")
