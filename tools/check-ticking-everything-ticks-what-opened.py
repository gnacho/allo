#!/usr/bin/env python3
"""Ticking everything ticks what the screen opened with (#290).

The import screen holds one rule twice over: a card matched by the name alone
is a proposal, not a match. `Import.plan` says so in a comment, the screen
gives those people their own heading, and the list opens with them unticked
while everybody else is ticked. The **All** button used to ignore it:

    picked = selectable.map { it.person.id }.toSet()   // selectable = !isNoop

Measured on a device: a card in the app with nothing on it but the name
`Diego Perez`, the same name with a number in the phone, and one tap took
`Import 1` to `Import 2` with both boxes ticked. Importing then wrote a
stranger's number onto a card that was already here - the one write this
screen does that cannot fail safely, with nothing on screen to say it happened
and nothing to undo it with.

So the question "who does importing everything include?" is answered in one
place, `Plan.offeredByDefault`, and this gate holds the two ends of that:

  - the property is stated once in the core and still turns down both a guess
    and somebody with nothing to add, and
  - no selection on the screen is built from a filter of its own. Grouping the
    list into its headings is not a selection and is left alone; what cannot
    come back is a second answer to the same question, because the looser of
    two answers is the one that writes.

There are no UI tests in composeApp, so this is the net under the button.
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCREEN = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/ImportScreen.kt"
CORE = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Import.kt"

DECIDER = "offeredByDefault"
# What the property has to keep turning down. A guess waits to be agreed with,
# and importing somebody who already has everything the phone knows is a write
# with nothing in it.
TURNS_DOWN = ("isNoop", "uncertain")


def fail(message: str) -> None:
    print(f"check-ticking-everything-ticks-what-opened: CANNOT CHECK\n  - {message}")
    sys.exit(2)


for path in (SCREEN, CORE):
    if not path.exists():
        fail(f"{path.relative_to(ROOT)} is not there, so this gate is reading nothing")

screen = SCREEN.read_text(encoding="utf-8")
core = CORE.read_text(encoding="utf-8")

# Nothing to check if the screen has no button to tick everybody with, or no
# selection at all: this gate would then pass by having found nothing.
if "Res.string.import_all" not in screen:
    fail("the screen has no `import_all` button, so there is nothing here to agree with the list")
assignments = re.findall(r"picked = ([^\n]*)", screen)
if not assignments:
    fail("nothing on the screen assigns `picked`, so the selection is not where this gate looks")
definitions = re.findall(rf"val {DECIDER}: Boolean get\(\) = ([^\n]*)", core)
if not definitions:
    fail(f"`Plan.{DECIDER}` is not defined in {CORE.name}, so there is no single answer to read")

problems = []

if len(definitions) > 1:
    problems.append(
        f"`{DECIDER}` is defined {len(definitions)} times. One answer to this question was the point (#290)"
    )
body = definitions[0]
for turned_down in TURNS_DOWN:
    if turned_down not in body:
        problems.append(
            f"`{DECIDER}` no longer looks at `{turned_down}`, so importing everything would include "
            f"somebody the list deliberately leaves out"
        )

# Every name on the screen that stands for a filtered list of plans, with what
# it was filtered by, so that a selection built out of one can be traced.
held = {
    name: expression
    for name, expression in re.findall(r"val (\w+) = ((?:all|made|plans)\??\.[^\n]*)", screen)
}

for expression in assignments:
    selection = ".map {" in expression and "toSet()" in expression
    if not selection:
        continue  # clearing it, or toggling one row, which is a tap each
    if DECIDER in expression:
        continue
    source = re.match(r"(?:if \([^)]*\) emptySet\(\) else )?(\w+)", expression)
    traced = held.get(source.group(1), "") if source else ""
    if DECIDER in traced:
        continue
    problems.append(
        f"`picked = {expression.strip()}` is built from a filter of its own rather than from "
        f"`{DECIDER}`. Two answers to who importing everything includes, and the looser one writes (#290)"
    )

# The label has to agree with the button: if it reads "none" only when a wider
# list is ticked, the tap that follows is the wrong one.
label = re.search(r"val allOn = ([^\n]*)", screen)
if not label:
    problems.append("nothing decides between the `all` and `none` labels, which this gate expected to read")
else:
    # Any name in the line that stands for a filtered list of plans, since the
    # other side of the comparison is the selection itself.
    traced = " ".join(held.get(name, "") for name in re.findall(r"\w+", label.group(1)))
    if DECIDER not in label.group(1) and DECIDER not in traced:
        problems.append(
            f"the `all`/`none` label is decided against a list that is not `{DECIDER}`, so the button "
            f"says one thing and ticks another (#290)"
        )

if problems:
    print("check-ticking-everything-ticks-what-opened: FAIL")
    for problem in problems:
        print(f"  - {problem}")
    sys.exit(1)

print(
    "check-ticking-everything-ticks-what-opened: OK "
    "(importing everything means what the list opened with)"
)
