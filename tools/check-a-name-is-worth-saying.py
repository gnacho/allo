#!/usr/bin/env python3
"""
Somebody with nothing written down yet is still named while the phone rings (#242).

The briefing used to give up whenever the name was all it had:

    // Nothing to say is a reason to say nothing: a notification reading
    // only the name is noise on top of a screen already showing the name.
    if (brief.empty) return

That rests on "a screen already showing the name", and the screen is the
dialer. The dialer only has the name when the person is in the *phone's*
address book, which for somebody who lives in this app means the mirror has
written them there - and the mirror is off until it is asked for, deliberately,
because it is the one setting that changes what other apps see.

Measured on a device: a card with a number and no rows, mirror off, rang with
no notification at all, while the dialer showed `600555444`. The setting that
did this is called "Tell me who is ringing".

What this checks:

  - the decision is `Calls.worthBriefing`, in the file that has no Android in
    it, and it is a question about both halves: what there is to say, and
    whether the phone is already saying it. A `brief.empty` read on its own in
    the Android file is the bug again;
  - it is asked with the mirror's own account rather than with the setting.
    The account owns those rows: remove it and the system takes them with it,
    whatever the setting says;
  - the name-only notification still has a second line, in both languages. A
    notification with an empty body is a worse answer than the one before it.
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
    """The code, not the explanation of it."""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"//.*", "", text)


calls = CALLS.read_text(encoding="utf-8")
worth = re.search(r"\n    fun worthBriefing\((.*?)\n\n", calls, re.S)
if not worth:
    problems.append(
        "`Calls.worthBriefing` is gone. Deciding whether to post a briefing in the Android file is how the "
        "decision stopped being testable and started being wrong (#242)"
    )
else:
    signature = without_comments(worth.group(1))
    if "dialerShowsName" not in signature:
        problems.append(
            "`worthBriefing` is no longer told whether the phone is already showing the name, which is the "
            "whole of the question: without it, either every name is noise or no name is (#242)"
        )
    if not re.search(r"\bempty\b", signature):
        problems.append(
            "`worthBriefing` no longer looks at whether there is anything to say, so either it posts the name "
            "twice or it is back to posting nothing (#242)"
        )

watch = WATCH.read_text(encoding="utf-8")
brief = re.search(r"\n    private suspend fun brief\((.*?)\n    \}\n", watch, re.S)
if not brief:
    problems.append("`brief` is not where this gate can read it, and it is the function that decides to say nothing")
else:
    code = without_comments(brief.group(1))
    if "Calls.worthBriefing" not in code:
        problems.append("the briefing does not ask `Calls.worthBriefing`, so the decision has moved back into the Android file (#242)")
    if re.search(r"if \([^)]*\bbrief\.empty\b[^)]*\)\s*return", code):
        problems.append(
            "the briefing returns on `brief.empty` by itself. Somebody with nothing written down yet is exactly "
            "who this leaves unnamed, and the dialer has only their number (#242)"
        )
    if "MirrorAccount.exists" not in code:
        problems.append(
            "the briefing does not ask whether the mirror's account exists. The setting can say on while the "
            "account and its rows are gone, and the account is what the dialer reads (#242)"
        )
    if "call_brief_nothing_yet" not in code or "ifEmpty" not in code:
        problems.append(
            "the name-only briefing has no second line. A notification with a title and an empty body is a "
            "worse answer than the silence it replaced (#242)"
        )

for path, lang in ((EN, "en"), (ES, "es")):
    if 'name="call_brief_nothing_yet"' not in path.read_text(encoding="utf-8"):
        problems.append(f"`call_brief_nothing_yet` is missing from the {lang} strings")

if problems:
    print("check-a-name-is-worth-saying: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print("check-a-name-is-worth-saying: OK (the name is posted unless the dialer is already showing it)")
