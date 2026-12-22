#!/usr/bin/env python3
"""
A ringing phone says who is ringing, even when the number is on two cards (#240).

`calls_setting_hint` promises "While the phone rings, what this app knows about
them". `Calls.match` answers with a name only when exactly one card has the
number, which is right for filing a call - a row goes under one person, and
guessing which is a quiet lie about somebody's family - and was also, for a
while, the only answer the briefing could get. Measured on a device, same
number both times:

    one card has the number     2 records posted, "Ada Lovelace" and her rows
    two cards have the number   0 records posted, and the dialer shows a number

A shared landline is the case where the number itself is no use, so silence
there is the worst place for it. This is the shape of #234, where an `else ->`
branch written for one queued operation silently governed another.

What this checks:

  - `match` is *defined in terms of* `candidates`, so the two cannot drift.
    They are one question - who is on this number - asked by two callers who
    then differ on what to do with several answers;
  - `candidates` does not narrow to one itself;
  - the briefing asks `candidates`, and has a branch for several names that
    posts a notification rather than returning;
  - the offer to record still asks `match`. Nothing is filed on a guess, and
    that decision is older than this one;
  - both languages can say how many people here have the number. A title gets
    cut off, and two names cut short read as one name.
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CALLS = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Calls.kt"
WATCH = ROOT / "composeApp/src/androidMain/kotlin/club/cloudless/allo/app/CallWatch.kt"
EN = ROOT / "composeApp/src/commonMain/composeResources/values/strings.xml"
ES = ROOT / "composeApp/src/commonMain/composeResources/values-es/strings.xml"

problems = []


def without_comments(text: str) -> str:
    """The code itself. This repo explains its decisions where it makes them,
    and a gate reading the explanation instead of the code would pass on a
    comment saying the right thing over code doing the wrong one."""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"//.*", "", text)


calls = CALLS.read_text(encoding="utf-8")

match = re.search(r"\n    fun match\([^\n]*", calls)
if not match:
    problems.append("`Calls.match` is gone, and it is what keeps a call from being filed under a guess")
elif "candidates(" not in match.group(0):
    problems.append(
        "`Calls.match` no longer answers with `candidates`. Two reads of the same cards is how the briefing "
        "and the filing came to disagree about who is ringing (#240)"
    )

candidates = re.search(r"\n    fun candidates\((.*?)\n    \}\n", calls, re.S)
if not candidates:
    problems.append(
        "`Calls.candidates` is gone. Without it the briefing can only be told about a number one person has, "
        "and a shared landline rings with nothing on the screen (#240)"
    )
else:
    body = without_comments(candidates.group(1))
    if "singleOrNull" in body or "firstOrNull" in body:
        problems.append(
            "`Calls.candidates` narrows to one card. It is the unnarrowed question on purpose: `match` is the "
            "narrowing, and the briefing needs what it narrowed away (#240)"
        )
    if "sameNumber" not in body:
        problems.append("`Calls.candidates` no longer compares numbers with `Import.sameNumber`, so the same number written two ways is two numbers")

watch = WATCH.read_text(encoding="utf-8")

brief = re.search(r"\n    private suspend fun brief\((.*?)\n    \}\n", watch, re.S)
if not brief:
    problems.append("`brief` is not where this gate can read it, and it is the function that says who is ringing")
else:
    whole = brief.group(1)
    code = without_comments(whole)
    if "Calls.candidates" not in code:
        problems.append(
            "the briefing does not ask `Calls.candidates`. Asked through `match` it is told nothing at all "
            "when two cards share the number, which is the one case the number cannot answer (#240)"
        )
    if re.search(r"\bCalls\.match\b", code):
        problems.append("the briefing asks `Calls.match`, which has no answer for a number two people share (#240)")
    several = re.search(r"if \(uids\.size > 1\) \{(.*?)\n        \}", code, re.S)
    if not several:
        problems.append(
            "the briefing has no branch for a number on more than one card. Finding several and carrying on as "
            "if there were one would file a note under the wrong name; finding several and returning is #240 again"
        )
    elif "Notifications.plain" not in several.group(1):
        problems.append(
            "the branch for several names posts nothing. Two names is the answer to who is ringing, and this "
            "is the case where the dialer has none (#240)"
        )
    elif "call_brief_several" not in several.group(1):
        problems.append("the branch for several names does not say how many there are, and a cut-off title of two names reads as one")

record = re.search(r"\n    private suspend fun offerToRecord\((.*?)\n    \}\n", watch, re.S)
if not record:
    problems.append("`offerToRecord` is not where this gate can read it")
elif not re.search(r"\bCalls\.match\b", without_comments(record.group(1))):
    problems.append(
        "the offer to record no longer asks `Calls.match`. A row goes under one person's name, and offering to "
        "write one for a number two people share means writing it under a guess"
    )

for path, lang in ((EN, "en"), (ES, "es")):
    text = path.read_text(encoding="utf-8")
    block = re.search(r'<plurals name="call_brief_several">(.*?)</plurals>', text, re.S)
    if not block:
        problems.append(f"`call_brief_several` is missing from the {lang} strings, so a shared number is named without saying how many share it")
        continue
    for quantity in ("one", "other"):
        if f'quantity="{quantity}"' not in block.group(1):
            problems.append(f"`call_brief_several` has no `{quantity}` form in the {lang} strings")

if problems:
    print("check-the-briefing-says-who-is-ringing: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print("check-the-briefing-says-who-is-ringing: OK (one question, two callers: the briefing names them all, the filing still needs one)")
