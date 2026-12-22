#!/usr/bin/env python3
"""
What a refusal shows is words, or it says there were none (#236).

The phone keeps the body of the response that refused a row, so that the
screens can say why. For as long as nobody read that body before printing it,
"why" was whatever had arrived. Measured on a device, against a server
answering 400 to the PUT of an edit:

    con el modulo    Error 400 · {"message":"body: too long for this server"}
    con un proxy     Error 400 · <!DOCTYPE html>
                     <html lang="en">
                     <head>
                       <meta charset="utf-8">
                     ...

Three hundred characters of a gateway's HTML under somebody's note, on a card
three lines tall. The sentence inside that page - "your session may have
expired" - is the gateway talking to a browser, not the server talking to this
phone, so quoting it would be worse than quoting nothing.

The rule: the body is stored and read, never transcribed. So,

  - no screen reads `rejectedReason`, the stored body. They read the row's
    `refusalReason`, which is the one place the reading happens, because two
    screens showed this line and each had its own copy of the logic;
  - the reading throws markup away rather than hunting for prose inside it;
  - the body is still stored whole, so a better reading can be applied to rows
    already in the database;
  - and the line shown when there is nothing to show says that, rather than
    leaving a bare error number to be read as the explanation.
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REFUSALS = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Refusals.kt"
MODEL = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Model.kt"
REMOTES = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/data/Remotes.kt"
SCREENS = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app"
STRINGS = {
    "en": ROOT / "composeApp/src/commonMain/composeResources/values/strings.xml",
    "es": ROOT / "composeApp/src/commonMain/composeResources/values-es/strings.xml",
}

problems = []

if not REFUSALS.exists():
    problems.append(
        "`Refusals` is gone, and with it the only thing standing between a proxy's HTML and a card under "
        "somebody's note (#236)"
    )
    refusals = ""
else:
    refusals = REFUSALS.read_text(encoding="utf-8")

# Markup is refused outright. Reading it instead - pulling the text out of the
# `<p>` - would quote a gateway talking to a browser as if the server had said
# it to this phone.
if refusals and not re.search(r'startsWith\("<"\)\s*\)\s*return null', refusals):
    problems.append(
        "the reading no longer throws markup away. An HTML error page is a transcript, and the sentence "
        "inside it is addressed to a browser, not to this phone (#236)"
    )

# The row is where the reading hangs, so that every screen gets the same one.
model = MODEL.read_text(encoding="utf-8")
if not re.search(r"val refusalReason\b", model):
    problems.append(
        "`Item.refusalReason` is gone. It exists because two screens showed this line and each had its own "
        "copy of reading the body (#236)"
    )
elif "Refusals.readable" not in model:
    problems.append("`Item.refusalReason` no longer reads the body through `Refusals`, so what it shows is anyone's guess")

# No screen reads the stored body. This is the check that actually holds: the
# screens are read out of the source, so a third one cannot start transcribing.
transcribers = []
for f in sorted(SCREENS.rglob("*.kt")):
    for n, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
        stripped = line.strip()
        if stripped.startswith("//") or stripped.startswith("*"):
            continue
        if "rejectedReason" in stripped:
            transcribers.append(f"{f.relative_to(ROOT)}:{n}")
if transcribers:
    problems.append(
        "a screen reads `rejectedReason`, the body of the response, instead of `refusalReason`: "
        + ", ".join(transcribers)
        + ". That body has been measured arriving as three hundred characters of a proxy's HTML (#236)"
    )

# The body is kept whole. Reading it on the way in instead would mean a row
# already stored can never be read any better than it was the day it arrived.
if REMOTES.exists():
    remotes = REMOTES.read_text(encoding="utf-8")
    # The body in the exception itself, not the word anywhere in the file:
    # `bodyAsText` is how every answer is read, so looking for it at all would
    # have let a `ServerException(status, "refused")` through.
    thrown = re.search(r"throw ServerException\((.*?)\)\n", remotes, re.S)
    if not thrown:
        problems.append("nothing in `Remotes` throws a `ServerException`, so this gate cannot see what a refusal carries")
    elif "bodyAsText()" not in thrown.group(1):
        problems.append(
            "the response body is no longer kept when a request is refused. It is what a row stores, and "
            "reading it where it is shown is what lets rows already in the database be read again (#236)"
        )
    if "Refusals" in remotes:
        problems.append(
            "the body is being read on the way in. Then a row stores words chosen by whichever version of "
            "the app received them, and improving the reading never reaches it (#236)"
        )

# A bare error number is not an explanation. The line for "nothing to show"
# has to say that there is nothing, in both languages.
for lang, path in STRINGS.items():
    text = path.read_text(encoding="utf-8")
    m = re.search(r'<string name="refused_why_plain">(.*?)</string>', text, re.S)
    if not m:
        problems.append(f"`refused_why_plain` is missing from the {lang} strings, and it is the line for a refusal with no reason")
        continue
    said = m.group(1)
    # What is left once the error number and the separator are taken out.
    rest = re.sub(r"%\d\$[ds]|·|Error|error", "", said).strip(" .·-")
    if len(rest) < 12:
        problems.append(
            f"the {lang} `refused_why_plain` is a bare error number ({said!r}). When the server gave no "
            f"reason that can be shown, the line has to say so, or the number is read as the explanation (#236)"
        )

if problems:
    print("check-a-refusal-is-read-not-transcribed: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    f"check-a-refusal-is-read-not-transcribed: OK "
    f"({len(list(SCREENS.rglob('*.kt')))} screen files, none of them transcribing the body; markup refused; "
    f"the body kept whole; and both languages say when there was no reason)"
)
