#!/usr/bin/env python3
"""A search that finds nobody here says who is one book over (#192).

Measured on a device: `Nina Nueva` in `/carddav/u/family/` with
`/carddav/u/work/` open, and typing her name answered "Try another part of the
name, a phone or an email." - about somebody the phone was holding. The same
words #121 had already fixed for the screen that files shared text.

The reach is tested over a real database. This is about the screen, where
there is no test infrastructure: the hint and the list have to stay together,
because either one alone is the bug back. A hint that says somebody is in
another book with no list under it is a dead end, and a list with the old hint
above it contradicts itself in the same breath.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCREEN = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/PeopleScreen.kt"
SHEET = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/ContactScreen.kt"
STRINGS = {
    "en": ROOT / "composeApp/src/commonMain/composeResources/values/strings.xml",
    "es": ROOT / "composeApp/src/commonMain/composeResources/values-es/strings.xml",
}

problems = []
src = re.sub(r"//.*$", "", SCREEN.read_text(), flags=re.M)

# 1. The screen asks the question at all.
if not re.search(r"ocrm\.contactsInOtherBooks\s*\(", src):
    problems.append(
        "`PeopleScreen` does not ask `contactsInOtherBooks`: a search for somebody who is one "
        "book over would go back to telling them the name was wrong (#192)"
    )

# 2. The hint changes when there is somebody to point at. Telling somebody to
#    try another part of the name is only right when the name was the problem.
if "people_no_match_here" not in src:
    problems.append(
        "the empty state still claims nobody matches, full stop, while the hint under it says "
        "somebody does: the book is what has nobody, and the title is where that is said (#192)"
    )
if "people_no_match_hint_elsewhere" not in src:
    problems.append(
        "the empty state no longer has a hint for when somebody is in another book: "
        "`people_no_match_hint` says the name was wrong, which it was not (#192)"
    )

# 3. And the list is under it, saying which book each person is in. A name on
#    its own would be the merged list this deliberately is not.
def braced_block(text, head):
    """The whole `if (…) { … }`, counted rather than matched.

    A lazy regex stops at the first closing brace, which here is four levels
    in - so the body it returns is the title and nothing else, and every rule
    below would be checking a block it has not got.
    """
    i = text.find(head)
    if i < 0:
        return None
    j = text.index("{", i)
    depth = 0
    for k in range(j, len(text)):
        if text[k] == "{":
            depth += 1
        elif text[k] == "}":
            depth -= 1
            if depth == 0:
                return text[i:k + 1]
    return None


block = braced_block(src, "if (rows.isEmpty() && elsewhere.isNotEmpty()")
if not block:
    problems.append(
        "the list of people in the other books is gone from `PeopleScreen`: a hint saying "
        "somebody is elsewhere, with nothing under it, is a dead end (#192)"
    )
else:
    body = block
    if "bookName(" not in body:
        problems.append(
            "the rows from other books do not say which book: without it this is the merged "
            "list it is deliberately not, and two people with the same name are the normal "
            "case rather than the corner one (#192)"
        )
    if "Screen.Contact(" not in body:
        problems.append("tapping somebody from another book does not open them (#192)")

# 4. And the sheet opens the book of whoever it is showing, which is what
#    makes tapping one of these rows work - and what makes every other screen
#    that reaches a person work, because none of them open anything
#    themselves. Measured: Home navigates with a bare `nav.go` and the sheet
#    still came up with her rows on it. One line away from every one of them
#    opening empty, and the rule that used to live here asked the caller to
#    open the book a second time instead, which froze the copy in place (#194).
if not re.search(r"showBookOf\s*\(", SHEET.read_text()):
    problems.append(
        "`ContactScreen` no longer opens the book of the person it is showing: a card is read "
        "by href from any book but its rows are the open book's, so the sheet would come up "
        "empty from here, from Home, from what is coming, from a shared link and from a "
        "notification (#127, #194)"
    )

# 4. Both languages, because a missing string is a crash at the moment the
#    screen has something useful to say.
for lang, path in STRINGS.items():
    text = path.read_text()
    for key in ("people_no_match_here", "people_no_match_hint_elsewhere", "people_elsewhere"):
        if f'name="{key}"' not in text:
            problems.append(f"`{key}` is missing from the {lang} strings (#192)")

if problems:
    print("check-people-search-points-somewhere: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-people-search-points-somewhere: OK (the screen asks, the title and hint change, the "
    "list under them says which book, and the sheet opens it)"
)
