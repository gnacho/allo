#!/usr/bin/env python3
"""A number drawn as a button has to be a button, and agree with its list.

Measured on a device (#186). The home screen's three counters are all
`Card(onClick = …)`, so all three take the tap, show the ripple and tell a
screen reader they are buttons. The third was handed `{}`:

    tap (955,454)  Open tasks  ->  still on Home
    tap (228,454)  People      ->  Contacts

And there was nowhere for it to go: `UPCOMING_KINDS` is reminders and dates,
so the Upcoming tab never showed a task, and `Feed.attention` picks one up
only with a due date inside seven days. A task due in three weeks, or with no
date, was counted on the home screen and visible nowhere but inside its
person's sheet.

Two halves, both of them things no test here can see - there is no UI test
infrastructure in `composeApp`, which is why this is a gate.

1. Every `Kpi(…)` on the home screen ends in a lambda that navigates. An empty
   one is a button that lies to everybody who taps it, screen reader included.

2. No screen works out for itself which tasks are open. The number and the
   list behind it go through `Feed.openTasks`, for the reason #112 gave for
   notes and #180 for people: a number that disagrees with the list it opens
   is worse than either being wrong on its own.
"""

import pathlib
import re
import sys

HOME = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app/HomeScreen.kt")
SCREENS = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app")
FEED = pathlib.Path("shared/src/commonMain/kotlin/club/cloudless/allo/core/Feed.kt")

# `Kpi(stringResource(…), data.people) { nav.tab(Screen.People) }` - the label,
# the number and whatever the lambda holds.
KPI = re.compile(r"Kpi\((?P<args>[^\n]*?)\)\s*\{(?P<body>[^\n]*?)\}")
# `data.tasks` -> `tasks`, which is what the message should name.
COUNT = re.compile(r"data\.(\w+)")
# A screen deciding for itself what an open task is: a collection operation
# naming the kind. `ItemForm` reading `completed_at` off the one task it is
# editing is a different thing and stays allowed.
OWN_FILTER = re.compile(r"\.(?:count|filter|filterIsInstance|any|none|partition|mapNotNull)\s*\{[^}]*Kind\.TASK")


def strip_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"(?m)^\s*//.*$", "", text)


def main() -> int:
    if not HOME.is_file() or not FEED.is_file():
        print(f"not found: {HOME} (run me from the repository root)")
        return 2

    home = strip_comments(HOME.read_text())
    problems = []

    kpis = list(KPI.finditer(home))
    if not kpis:
        print("no counters on the home screen - have they been renamed?")
        return 2

    for m in kpis:
        body = m.group("body").strip()
        number = COUNT.search(m.group("args"))
        name = number.group(1) if number else m.group("args")[:40]
        if not body:
            problems.append(
                f"  the {name} counter is drawn as a button and does nothing when tapped.\n"
                f"      `Card(onClick = …)` takes the tap, shows the ripple and tells a screen\n"
                f"      reader it is a button, so an empty lambda lies to everybody who tries\n"
                f"      it (#186). Send it somewhere, or stop drawing it as a card."
            )
        elif "nav." not in body:
            problems.append(
                f"  the {name} counter's tap does not navigate: `{body}`.\n"
                f"      It is one of three cards side by side; the other two open a screen, and\n"
                f"      somebody who taps this one is owed the same."
            )

    # `\b…\(`, not a substring: `fun openTasksRenamed(` contains `fun openTasks`
    # and a rename is exactly how this answer would stop being shared. The
    # break that was supposed to catch that did not, which is how this was
    # found.
    if not re.search(r"\bfun openTasks\s*\(", FEED.read_text()):
        problems.append(
            "  Feed.openTasks is gone.\n"
            "      It is the one answer the home screen's number and the task list both read,\n"
            "      so that they cannot disagree about what open means (#112, #180, #186)."
        )
    else:
        for path in sorted(SCREENS.glob("*.kt")):
            text = strip_comments(path.read_text())
            for m in OWN_FILTER.finditer(text):
                problems.append(
                    f"  {path.name} works out for itself which tasks are open:\n"
                    f"      `{m.group(0)[:70]}…`\n"
                    f"      Call `Feed.openTasks` instead. A rule written twice disagrees with\n"
                    f"      itself the first time one copy is changed."
                )

    if problems:
        print("Numbers on the home screen that do not keep their promise:\n")
        print("\n".join(problems))
        return 1

    print(f"check-home-counters-lead-somewhere: OK ({len(kpis)} counters, all of them doors, one answer about open tasks)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
