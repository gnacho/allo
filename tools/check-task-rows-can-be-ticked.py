#!/usr/bin/env python3
"""A task can be ticked off wherever it is shown, and there is one row for it.

Measured on a device (#188). The list #186 added drew a tick at the left edge
of every open task, and the tick was decoration - `Icon(Icons.Filled.Check,
null)`:

    Open tasks
      'Renew the passport'            checkable nodes: 0
      'in 21 days · Ada Lovelace'

while the same task on its person's sheet has had a working checkbox all
along:

      checkable [43,1182][169,1308] checked=false   Renew the passport
      checkable [43,1413][169,1539] checked=true    Already done

So the one screen that existed *for* open tasks was the only place a task
could not be ticked off, and the shape people reach for first on a to-do list
was there without being the control. Same mistake as #186, one screen later.

It happened because a second row for an `Item` was written by hand instead of
calling the one that already existed. That is what this watches, and it is a
gate rather than a test because `composeApp` has no UI tests.

Four things:

1. One `fun ItemRow` in the whole app. Two rows for the same data is two
   answers about what that data can do.
2. Every call to it says what tapping the checkbox does - `onToggle` written
   out, even if it is `null`. A decision, not an omission.
3. The task list's `onToggle` is a real one. Rule 2 is satisfied by an
   explicit `null`, which would put the bug straight back.
4. No screen draws a tick as an icon. In this app a tick means done, and the
   control for done is `Checkbox`; a drawn one is a button that is not there.
"""

import pathlib
import re
import sys

APP = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app")
TICK = re.compile(r"Icons\.(?:Filled|Default|Outlined|Rounded|Sharp|TwoTone)\.Check\b")


def strip_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"(?m)^\s*//.*$", "", text)


def call_args(text: str, start: int) -> str:
    """The text inside the parentheses of a call beginning at `start`."""
    depth = 0
    for i in range(start, len(text)):
        if text[i] == "(":
            depth += 1
        elif text[i] == ")":
            depth -= 1
            if depth == 0:
                return text[start:i]
    return text[start:]


def main() -> int:
    if not APP.is_dir():
        print(f"not found: {APP} (run me from the repository root)")
        return 2

    sources = {p: strip_comments(p.read_text()) for p in sorted(APP.glob("*.kt"))}
    problems = []

    rows = [p.name for p, t in sources.items() if re.search(r"\bfun ItemRow\s*\(", t)]
    if len(rows) != 1:
        problems.append(
            f"  {len(rows)} functions draw the row of an Item: {', '.join(rows) or 'none'}.\n"
            f"      There is one, on purpose. #188 was a second one, written by hand for the\n"
            f"      task list, which drew a tick that did nothing while the first had been\n"
            f"      drawing a working checkbox all along."
        )

    calls = 0
    for path, text in sources.items():
        for m in re.finditer(r"(?<![\w.])ItemRow\s*\(", text):
            if re.search(r"\bfun\s+ItemRow\s*\($", text[: m.end()]):
                continue
            calls += 1
            args = call_args(text, m.end() - 1)
            where = f"{path.name}:{text[: m.start()].count(chr(10)) + 1}"
            if "onToggle" not in args:
                problems.append(
                    f"  {where} draws tasks without saying whether they can be ticked off.\n"
                    f"      Pass `onToggle`, even if the answer is `null`. A task that cannot be\n"
                    f"      ticked where it is listed is the #188 bug, and an omission reads the\n"
                    f"      same as a decision until somebody taps it."
                )
            elif path.name == "OtherScreens.kt" and "fun TasksScreen" in text[: m.start()]:
                after = args[args.index("onToggle") + len("onToggle"):].lstrip()
                if not after.startswith("=") or after[1:].lstrip().startswith("null"):
                    problems.append(
                        f"  {where} is the list of open tasks and its checkbox does nothing.\n"
                        f"      `onToggle = null` passes the rule above and puts #188 back: the one\n"
                        f"      screen that exists for open tasks being the one place a task cannot\n"
                        f"      be ticked off."
                    )

    if calls == 0:
        print("nothing calls ItemRow - has the task list stopped using it?")
        return 2

    for path, text in sources.items():
        for m in TICK.finditer(text):
            problems.append(
                f"  {path.name}:{text[: m.start()].count(chr(10)) + 1} draws a tick as an icon:\n"
                f"      `{m.group(0)}`. In this app a tick means done, and the control for done is\n"
                f"      `Checkbox`. A drawn one is the control people reach for first, not being\n"
                f"      the control (#188)."
            )

    if problems:
        print("Tasks that cannot be ticked off where they are shown:\n")
        print("\n".join(problems))
        return 1

    print(f"check-task-rows-can-be-ticked: OK (one row for an item, {calls} call sites, every one of them deciding about the checkbox, no drawn ticks)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
