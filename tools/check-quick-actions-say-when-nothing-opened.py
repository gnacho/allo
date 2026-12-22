#!/usr/bin/env python3
"""Call, Message and Email say so when there is nowhere to go (#196).

Measured with the mail app disabled: `startActivity` threw, the system logged
`result code=-91`, and the button did nothing and said nothing. A phone with no
mail client is ordinary on F-Droid, a tablet has no dialer and no SMS app, and
desktop has none of the three - the interface's own defaults return `false`.

Two halves, and either one alone puts it back. The platform has to report
whether anything opened, and the sheet has to say something when it did not.
Guarded here because `composeApp` has no test infrastructure: a button doing
nothing is invisible to every test in the repo.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
COMMON = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/Common.kt"
SHEET = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/ContactScreen.kt"
ANDROID = ROOT / "composeApp/src/androidMain/kotlin/club/cloudless/allo/app/MainActivity.kt"
STRINGS = {
    "en": ROOT / "composeApp/src/commonMain/composeResources/values/strings.xml",
    "es": ROOT / "composeApp/src/commonMain/composeResources/values-es/strings.xml",
}
ACTIONS = {
    "dial": "contact_no_dialer",
    "message": "contact_no_messages",
    "email": "contact_no_mail",
}

problems = []
common = COMMON.read_text()
sheet = re.sub(r"//.*$", "", SHEET.read_text(), flags=re.M)
android = ANDROID.read_text()

# 1. The three of them answer whether anything opened. Without this the screen
#    has nothing to go on and the old silence comes back by itself.
for action in ACTIONS:
    if not re.search(rf"fun {action}\([^)]*\):\s*Boolean", common):
        problems.append(
            f"`PlatformActions.{action}` no longer says whether anything opened: the screen "
            f"cannot tell a tap that worked from one that went nowhere (#196)"
        )

# 2. Android reports it rather than swallowing it. `runCatching { … }` on its
#    own is exactly what the bug was.
if not re.search(r"fun open\(i: Intent\):\s*Boolean", android):
    problems.append(
        "`MainActivity.open` swallows the failure again: `ActivityNotFoundException` was caught "
        "and that was the end of it, which is the bug this gate is about (#196)"
    )

# 3. And the sheet says something. Each button checked on its own, because one
#    of the three left unchecked is one button that still does nothing.
for action, key in ACTIONS.items():
    call = re.search(rf"if \(!platform\.{action}\([^)]*\)\) notify\((\w+)\)", sheet)
    if not call:
        problems.append(
            f"the {action} button on a contact's sheet does not say anything when nothing "
            f"opened: pressed on a phone without that app it does nothing at all, which is what "
            f"teaches people the app is broken (#196)"
        )
    else:
        # And with the right words: the variable it notifies with has to be
        # the one read from this action's string. Three near-identical
        # sentences are easy to cross over, and the wrong one is worse than
        # none - it would send somebody looking for a mail app over a call.
        said = call.group(1)
        if not re.search(rf"val {said}\s*=\s*stringResource\(Res\.string\.{key}\)", sheet):
            problems.append(
                f"the {action} button notifies with `{said}`, which is not read from "
                f"`{key}`: the wrong sentence sends somebody looking for the wrong app (#196)"
            )

# 4. Both languages, because a missing string is a crash at the moment the app
#    has something to explain.
for lang, path in STRINGS.items():
    text = path.read_text()
    for key in ACTIONS.values():
        if f'name="{key}"' not in text:
            problems.append(f"`{key}` is missing from the {lang} strings (#196)")

if problems:
    print("check-quick-actions-say-when-nothing-opened: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-quick-actions-say-when-nothing-opened: OK (the platform reports it, Android does not "
    "swallow it, and all three buttons say so)"
)
