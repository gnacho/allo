#!/usr/bin/env python3
"""Every full screen has to be able to scroll.

A screen whose content is taller than the phone and cannot scroll does not
look broken: it looks like a screen that ends there. What fell off the bottom
of the sync screen was the only way to sign out of an account (#156), and
nothing failed, because nothing is wrong with a `Column` - it just stops
drawing.

How tall any of these gets depends on state nobody can predict from the
source: how many rows somebody has, whether notifications are blocked, how
large their font is. So the rule is the shape, not the height: a screen that
can grow must either be a lazy list or scroll.

The list below is explicit and so are the exemptions, because this is a gate
and a gate that grows silently stops being one.
"""

import pathlib
import re
import sys

APP = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app")

# Screens that are allowed not to scroll, each with the reason it cannot grow.
EXEMPT = {
    # Its own window, sized by the system, with the content already in a
    # scrolling container inside.
    "ConnectScreen": "paired down to a fixed scanner and one field, scrolls inside",
}

SCROLLS = ("LazyColumn", "verticalScroll", "LazyVerticalGrid", "LazyRow")


def root(body: str) -> str | None:
    """The container the screen's own `modifier` goes into, and its contents.

    Only this part counts. A dialog is written next to it, not inside it, and
    the second version of this gate passed a screen with nothing scrolling
    because the hour picker's `LazyColumn` was somewhere in the same function.
    """
    m = re.search(r"^(\s*)(\w+)\(\s*modifier", body, re.M)
    if not m:
        return None
    start = body.index("{", m.start())
    depth = 0
    for i in range(start, len(body)):
        if body[i] == "{":
            depth += 1
        elif body[i] == "}":
            depth -= 1
            if depth == 0:
                return body[m.start():i + 1]
    return body[m.start():]


def body(text: str, name: str) -> str | None:
    """The source of one composable: its own braces, and nothing after them.

    Counted rather than cut at the next `fun`, which is how the first version
    of this gate passed a screen with no scrolling at all - it ran off the end
    of the function and found the next screen's `LazyColumn`.
    """
    m = re.search(r"^fun " + re.escape(name) + r"\(", text, re.M)
    if not m:
        return None
    start = text.index("{", m.start())
    depth = 0
    for i in range(start, len(text)):
        if text[i] == "{":
            depth += 1
        elif text[i] == "}":
            depth -= 1
            if depth == 0:
                return text[m.start():i + 1]
    return text[m.start():]


def main() -> int:
    app = (APP / "App.kt").read_text()
    # The screens the navigator can show, read off the `when` that shows them.
    wanted = sorted(set(re.findall(r"->\s*(\w+Screen)\(", app)))
    if not wanted:
        print("check-screens-scroll: FAIL - no screens found in App.kt")
        return 1

    sources = {p.name: p.read_text() for p in APP.glob("*.kt")}
    bad, checked = [], 0
    for name in wanted:
        if name in EXEMPT:
            continue
        found = next((b for s in sources.values() if (b := body(s, name))), None)
        if found is None:
            bad.append(f"{name}: not found in {APP}")
            continue
        checked += 1
        top = root(found)
        if top is None:
            bad.append(f"{name}: nothing takes the screen's own modifier, so there is no root to judge")
        elif not any(s in top for s in SCROLLS):
            bad.append(f"{name}: no {' / '.join(SCROLLS)} - content taller than the phone is unreachable")

    stale = sorted(set(EXEMPT) - set(wanted))
    if stale:
        bad.append("exempt but no longer a screen: " + ", ".join(stale))

    if bad:
        print("check-screens-scroll: FAIL")
        for b in bad:
            print("  -", b)
        return 1
    print(f"check-screens-scroll: OK ({checked} screens scroll, {len(EXEMPT)} exempt with a reason)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
