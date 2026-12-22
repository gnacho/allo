#!/usr/bin/env python3
"""The briefing says what this app knows, and the notification prints it (#206).

The setting says: while the phone rings, what this app knows about them.
Measured with a real call, from a number on somebody's card. The receiver ran
and no notification appeared, while the app held a note about her and an open
task, because the briefing was this:

    val empty: Boolean get() = daysSinceLast == null && due == 0

Recorded conversations and whatever falls due today, and nothing else. A note
about somebody - the thing this app exists to keep - was looked at by nobody
at the one moment it is worth most.

Three ways for that to come back, each silent on its own:

- a kind of row the app stores about a person that the briefing does not read,
- a fact the briefing works out and the notification never prints,
- a fact left out of `empty`, which skips the whole notification and is how
  this bug worked in the first place.

The kinds are read from the model rather than listed here, so a new one has to
be decided about. Leaving one out is allowed and sometimes right - it needs a
reason written next to it below.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MODEL = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Model.kt"
CALLS = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Calls.kt"
WATCH = ROOT / "composeApp/src/androidMain/kotlin/club/cloudless/allo/app/CallWatch.kt"

# Kinds the briefing does not read, and why. A reason, not a shrug: the test of
# one is whether it would change what somebody does in the five seconds before
# answering.
LEFT_OUT = {
    "GIFT": "an idea for a present is for shopping, not for a ringing phone, and reading it "
            "out on the lock screen is how a surprise stops being one.",
    "PET": "the dog's name does not change whether this call gets answered.",
    "RELATIONSHIP": "who somebody is related to is on their sheet; it is not news.",
    "LIFE_EVENT": "dated, so the one that matters today already arrives as something due.",
    "JOURNAL_ENTRY": "the journal is about the day rather than about a person, and is not "
                     "attached to one.",
}
# Where each kind the briefing does read is read.
READ_AS = {
    "NOTE": r"it\.kind == Kind\.NOTE",
    "DEBT": r"it\.kind == Kind\.DEBT",
    "ACTIVITY": r"it\.kind == Kind\.ACTIVITY",
    # Through `Notify.due` and `Feed.openTasks`, which is the point: the
    # briefing and the daily notification cannot disagree about what is late.
    "TASK": r"Feed\.openTasks",
    "REMINDER": r"Notify\.due",
    "DATE": r"Notify\.due",
}

# Facts that cannot be the only thing a card holds, so leaving them out of
# `empty` changes nothing. Held to that by a test rather than by assertion:
# `the summary never arrives without its day`.
NEVER_ALONE = {
    "lastSummary": "read off the same row as `daysSinceLast`, so one is never there without "
                   "the other.",
}

problems = []


def no_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return "\n".join(re.sub(r"//.*$", "", line) for line in text.splitlines())


calls = no_comments(CALLS.read_text())
watch = no_comments(WATCH.read_text())

kinds = re.findall(r'(?m)^\s*(\w+)\("[\w_]+", "[\w-]+"', MODEL.read_text())
if not kinds:
    problems.append("`enum class Kind` cannot be read (#206)")

# 1. Every kind of row the app keeps about a person is either read by the
#    briefing or left out with a reason above.
for kind in kinds:
    if kind in LEFT_OUT:
        if not LEFT_OUT[kind].strip():
            problems.append(f"`Kind.{kind}` is left out of the briefing with no reason given (#206)")
        continue
    pattern = READ_AS.get(kind)
    if pattern is None:
        problems.append(
            f"`Kind.{kind}` is neither read by the briefing nor listed in this check with a "
            f"reason: the setting promises what this app knows about somebody, and a kind "
            f"nobody decided about is a kind that silently goes unsaid (#206)"
        )
    elif not re.search(pattern, calls):
        problems.append(
            f"the briefing no longer reads `Kind.{kind}`: it would be held here and never "
            f"said while the phone rings (#206)"
        )

# 1b. And a debt is read only while it is unsettled. Its own rule rather than
#     part of the pattern above, so that the sentence points at the status
#     rather than reading as the briefing having dropped debts altogether -
#     a check that misdescribes what broke sends somebody to the wrong place.
if "DEBT" in kinds and re.search(r"Kind\.DEBT", calls) and not re.search(
    r'Kind\.DEBT && it\.data\.string\("status"\) != "settled"', calls
):
    problems.append(
        "the briefing reads debts without checking `status`: a debt that was paid back would "
        "be announced on a lock screen, which is the app saying a thing that stopped being "
        "true (#208)"
    )

# 2. `empty` covers every fact of the briefing. This is the bug itself: it
#    decides whether there is a notification at all, so a fact outside it is a
#    fact that, on its own, produces silence.
block = re.search(r"data class Brief\((.*?)\n    \) \{(.*?)\n    \}", CALLS.read_text(), re.S)
if not block:
    problems.append("`Calls.Brief` cannot be read (#206)")
    facts = []
else:
    facts = re.findall(r"(?m)^\s*val (\w+):", no_comments(block.group(1)))
    # Over however many lines it takes - it outgrew one the moment there was a
    # fourth fact - but stopping at a blank line or at the next member, so that
    # a field mentioned somewhere else below cannot pass for being checked.
    empty = re.search(
        r"val empty: Boolean get\(\) =(.*?)(?:\n\s*\n|\n\s*(?:val|fun|@)|$)",
        no_comments(block.group(2)),
        re.S,
    )
    if not empty:
        problems.append("`Brief.empty` cannot be read, and it is what decides whether anything is said (#206)")
    else:
        for fact in facts:
            if fact in NEVER_ALONE:
                continue
            if not re.search(rf"\b{fact}\b", empty.group(1)):
                problems.append(
                    f"`{fact}` is not in `Brief.empty`: somebody whose card holds that and "
                    f"nothing else gets no notification at all, which is #206 exactly"
                )

# 3. And the notification prints it. A fact worked out and never shown is the
#    same silence by another route.
for fact in facts:
    if not re.search(rf"brief\.{fact}\b", watch):
        problems.append(
            f"the notification never reads `brief.{fact}`: it is worked out, counted as a "
            f"reason to notify, and then not said (#206)"
        )

if problems:
    print("check-the-briefing-says-what-is-known: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-the-briefing-says-what-is-known: OK (every kind is read or left out with a reason, "
    "`empty` covers every fact, and the notification prints them)"
)
