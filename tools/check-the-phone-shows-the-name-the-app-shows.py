#!/usr/bin/env python3
"""
The address book shows the name this app shows, not one Android made up (#246).

The mirror's switch promises the people here "turn up in Contacts and in the
dialer". They did, under a different name. Android does not keep
`StructuredName.DISPLAY_NAME` as it is handed over: when the parts are sent
too, the provider rebuilds the display name out of them and drops the one that
was asked for.

Measured on a device:

    FN:Dona Carmen / N:Ruiz;Carmen;;;
    content query .../data  ->  display_name=Carmen Ruiz, data1=Dona Carmen
    content query .../phone_lookup/%2B34600999111  ->  display_name=Carmen Ruiz
    incoming call, pkg=com.google.android.dialer  ->  android.title=(Carmen Ruiz)

`data1` is what the app asked for; `display_name` is what every other app on
the phone reads. The same happened to `FN:Lord Byron` with
`N:Byron;George;;Lord;`, who was George Byron everywhere on the phone. And
because #242 made the briefing stay quiet when the mirror exists - the dialer
is already saying who it is - the app said nothing on that call, so the wrong
name was the only name.

What this checks:

  - the deciding is in `Mirror.card`, in common code with the rest of the
    deciding, and not in the Android batch. The Android side applies rows; a
    rule about names living there is a rule no test can read;
  - the parts reach `Card` through that decision rather than straight off the
    vCard, which is the bug written out;
  - agreement is tested in both name orders. Name order is not the same
    everywhere - Android keeps a `FULL_NAME_STYLE` for exactly that - and a
    card written family-name-first is not a card whose parts are wrong;
  - a card with no `FN` keeps its parts: there is nothing for them to disagree
    with, and they are the only name the person has here. Dropping them leaves
    the phone showing a number;
  - the parts are still part of the fingerprint, so a card that stops sending
    them counts as changed. Without that, the rows already written keep the
    wrong name until something else about the person happens to change, which
    for most people is never;
  - the Android side writes `DISPLAY_NAME` always and the parts only from
    `card.given` / `card.family`, never worked out there from the name;
  - the two cards this was measured on are in the tests, by name.
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MIRROR = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Mirror.kt"
ANDROID = ROOT / "composeApp/src/androidMain/kotlin/club/cloudless/allo/app/ContactsMirror.kt"
TEST = ROOT / "shared/src/commonTest/kotlin/club/cloudless/allo/core/MirrorTest.kt"

problems = []


def without_comments(text: str) -> str:
    """The code, not the explanation of it."""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"//.*", "", text)


mirror = MIRROR.read_text(encoding="utf-8")
code = without_comments(mirror)

decide = re.search(r"\n    private fun partsSayTheSameName\(([^)]*)\)[^{]*\{(.*?)\n    \}\n", code, re.S)
if not decide:
    problems.append(
        "`Mirror.partsSayTheSameName` is gone. Whether a name's parts are safe to send is the decision this "
        "is about, and it belongs here with the rest of the deciding, where a test can read it (#246)"
    )
else:
    args, body = decide.group(1), decide.group(2)
    if "middle" not in args:
        problems.append(
            "`partsSayTheSameName` no longer looks at the middle name, so `FN:Ana Maria Ruiz` with "
            "`N:Ruiz;Ana;Maria;;` reads as a disagreement and loses parts that were right (#246)"
        )
    # Both orders have to be tried: one joinToString is one order.
    if len(re.findall(r"listOf\(", body)) < 3 or body.count("joinToString") < 1:
        problems.append(
            "agreement is no longer tested in both name orders. A card whose `FN` reads family name first is "
            "not a card whose parts are wrong, and Android keeps a FULL_NAME_STYLE for that reason (#246)"
        )
    if not re.search(r"if \([^)]*isBlank\(\)\)\s*return true", body):
        problems.append(
            "a card with no name of its own no longer keeps its parts. There is nothing for them to disagree "
            "with and they are the only name the person has here: without them the phone shows a number (#246)"
        )

card = re.search(r"\n    fun card\(vcard: String\): Card\? \{(.*?)\n    \}\n", code, re.S)
if not card:
    problems.append("`Mirror.card` is not where this gate can read it, and it is where the parts are decided")
else:
    body = card.group(1)
    if "partsSayTheSameName" not in body:
        problems.append(
            "`Mirror.card` no longer asks whether the parts say the same name, so they go to the provider "
            "unconditionally and it overwrites the name with them - the bug this gate is here for (#246)"
        )
    # The arguments the Card is built with, not the local variables above them:
    # `val given = ...` has a takeIf of its own and would answer for both.
    ctor = re.search(r"return Card\(\n(.*?)\n        \)", body, re.S)
    if not ctor:
        problems.append("the `Card` this gate has to read is not built in `Mirror.card` in a shape it can see")
    else:
        built = ctor.group(1)
        for field in ("given", "family"):
            found = re.search(rf"^            {field} = ([^,\n]*)", built, re.M)
            if not found:
                problems.append(f"`Mirror.card` no longer fills `{field}`, which the Contacts app shows and sorts on")
            elif "parts" not in found.group(1):
                problems.append(
                    f"`{field}` reaches the card without passing the agreement test. Sent alongside a name they "
                    f"disagree with, the provider keeps the parts and throws the name away (#246)"
                )

fingerprint = re.search(r"val fingerprint[^=]*=(.*?)\n\n", mirror, re.S)
if not fingerprint:
    problems.append("`Mirror.Card.fingerprint` is not readable here, and it is what decides whether anything is rewritten")
else:
    fp = without_comments(fingerprint.group(1))
    if not re.search(r"\bgiven\b", fp) or not re.search(r"\bfamily\b", fp):
        problems.append(
            "the fingerprint no longer covers the name parts, so a card that stops sending them is not seen as "
            "changed and the rows already in the address book keep the wrong name forever (#246)"
        )

android = without_comments(ANDROID.read_text(encoding="utf-8"))
name_block = re.search(r"data\(CommonDataKinds\.StructuredName\.CONTENT_ITEM_TYPE\) \{(.*?)\n            \}", android, re.S)
if not name_block:
    problems.append("the Android side no longer writes a `StructuredName` row, so nobody here has a name at all")
else:
    rows = name_block.group(1)
    if "StructuredName.DISPLAY_NAME, card.displayName" not in re.sub(r"\s+", " ", rows).replace(" ,", ","):
        problems.append(
            "`DISPLAY_NAME` is not written from `card.displayName`. It is the one name this app is sure of (#246)"
        )
    for field in ("given", "family"):
        if f"card.{field}?.let" not in rows:
            problems.append(
                f"the `{field}` part is no longer written straight from `card.{field}`. Working it out on the "
                f"Android side puts the decision back where no test can see it (#246)"
            )
    if re.search(r"displayName\s*\.?\s*(split|substringBefore|substringAfter|trim\(\)\.split)", rows):
        problems.append(
            "the Android side is splitting the display name into parts itself. Guessing the parts here is how "
            "the provider ends up with parts that contradict the name (#246)"
        )

test = TEST.read_text(encoding="utf-8")
for name, vcard_n in (("Dona Carmen", "N:Ruiz;Carmen;;;"), ("Lord Byron", "N:Byron;George;;Lord;")):
    if name not in test or vcard_n not in test:
        problems.append(
            f"the card measured as showing the wrong name on a device, `FN:{name}` with `{vcard_n}`, is no "
            f"longer in MirrorTest. The measurement is the reason this rule exists (#246)"
        )

if problems:
    print("check-the-phone-shows-the-name-the-app-shows: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print("check-the-phone-shows-the-name-the-app-shows: OK (the parts only travel when they spell the name itself)")
