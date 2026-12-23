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

Also what that hint claims about *why* they were found (#314). The search
matches a card's phones, emails, organisation and address on purpose - the box
asks for them - so the sentence "somebody by that name is in another one" was
read out to people who had typed a phone number. Measured on a device:
`611222333`, `lucia@panaderia.example`, `Panaderia` and `Calle Mayor` were all
answered with somebody's *name*.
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
if not re.search(r"people_no_match_hint_elsewhere\b", src):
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

# 5. The empty share screen names a way out that is on it (#308).
#
#    Same shape one screen over, and worse, because this one arrives holding
#    something nothing else is keeping. Measured with a plain-text share into a
#    fresh install: "Add somebody first and the share will have somewhere to
#    go", over a screen whose only tappable things were back, two kind chips
#    and a search box. Leaving lands on Home, the intent is spent, and the text
#    does not come back - so doing what the sentence asked cost the thing it
#    was about. Checked after obeying it: the contact was there, `select
#    count(*) from item` was 0.
#
#    So: the choice is a pure function a test can reach, the branch with nobody
#    in it offers making somebody, the branch where a search came back empty
#    does not, and the making happens here rather than by sending somebody to a
#    sheet, which is what was losing the text.
SHARE = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/ShareScreen.kt"
share = SHARE.read_text()

# The resource itself and not a name starting with it: measured, renaming it
# to `share_nobody_hintX` left this guard unable to fire, which is the same
# hole a plain `in` left in the import gate (#306).
if not re.search(r"share_nobody_hint\b", share):
    print(
        "check-people-search-points-somewhere: CANNOT CHECK\n"
        "  - the share screen no longer says anything to somebody with no contacts, which is what\n"
        "    #308 is about"
    )
    sys.exit(2)

if "fun shareWayOut(" not in share:
    print(
        "check-people-search-points-somewhere: CANNOT CHECK\n"
        "  - `shareWayOut` is gone, so nothing this can read decides what an empty share screen\n"
        "    offers. That lived inline until #308 and no test could reach it"
    )
    sys.exit(2)

# The call and not the declaration: `fun shareWayOut(` takes the two booleans
# by name, and reading those back would check nothing at all.
asked = re.search(r"(?<!fun )shareWayOut\((.*?)\)\)", share, re.S)
if not asked:
    problems.append(
        "the share screen no longer asks `shareWayOut`, so one empty state is shown whatever is "
        "there (#308)"
    )
else:
    args = {}
    for name in ("anybody", "anyMatch"):
        found = re.search(rf"{name}\s*=\s*([^\n,]*)", asked.group(1))
        if found:
            args[name] = found.group(1)
    if len(args) < 2:
        print(
            "check-people-search-points-somewhere: CANNOT CHECK\n"
            "  - `shareWayOut` is no longer asked by the names of its two arguments, so there is\n"
            "    no telling which of them is read off what (#308)"
        )
        sys.exit(2)
    if "people" not in args["anybody"]:
        problems.append(
            "the share screen decides what to offer without looking at whether it has anybody at "
            "all, which is the only case with no way on (#308)"
        )
    if "matches" not in args["anyMatch"]:
        problems.append(
            "the share screen decides what to offer without looking at whether anybody matches "
            "what was typed, so a search that found nobody is offered a new card (#308, #192)"
        )

# The arm with nobody in it is the one that has to offer something, and the arm
# where the search came back empty is the one that must not: a card made from a
# half-typed name is a card nobody asked for.
add_arm = re.search(r"ShareWayOut\.ADD_SOMEBODY\s*->\s*\{(.*?)\n            \}", share, re.S)
if not add_arm:
    problems.append(
        "the share screen has no `ShareWayOut.ADD_SOMEBODY` branch, so an app with nobody in it "
        "gets one of the other two and no way on (#308)"
    )
elif "adding = true" not in add_arm.group(1):
    problems.append(
        "the branch for a share into an app with nobody in it offers no way to add anybody. That "
        "is #308: the sentence asked for one and the screen had none (#308)"
    )

narrow_arm = re.search(r"ShareWayOut\.NARROW_THE_SEARCH\s*->(.*?)ShareWayOut\.", share, re.S)
if narrow_arm and "adding = true" in narrow_arm.group(1):
    problems.append(
        "the share screen offers a new card when a search came back empty. The name was "
        "half-typed, not missing, which is the line #192 drew one screen over (#308, #192)"
    )

# Held here rather than handed to a sheet. The people list opens the new
# contact and is right to; this screen doing the same is how the text was lost.
made = re.search(r"val made = ocrm\.newContact\((.*?)\n\s*\}\)", share, re.S)
if not made:
    problems.append(
        "nothing on the share screen makes a contact, so the way out it names is somewhere else "
        "again (#308)"
    )
else:
    if "picked" not in made.group(1):
        problems.append(
            "the share screen makes a contact and does not go on with them in hand, so the text "
            "it is holding has nowhere to go (#308)"
        )
    if "nav." in made.group(1):
        problems.append(
            "the share screen navigates away after making a contact. That is exactly how #308 "
            "lost the text: leaving spends the intent and nothing brings it back"
        )

# 4. What the hint claims about *why* they were found (#314).
#
#    The box says "Search people, phones, emails…" and means it: the query
#    reaches `searchContacts` as the name, the folded name, the card's
#    searchable text - phones, emails, organisation, address, note - and the
#    digits of a phone typed loosely. The hint said "somebody by that name"
#    about every one of those. Measured on a device with two books: typing
#    `611222333` was told somebody is called that.
#
#    The fix is not to search less, nor to say less to everybody: when it was
#    the name, saying so is what tells somebody their spelling was fine and the
#    book was wrong. So the screen asks a pure function which of the two it is,
#    and this checks that it still asks, and that the two answers have not
#    swapped places - which compiles, reads fine, and is the bug inverted.
COMMON = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/Common.kt"
common = COMMON.read_text()

if "fun foundByName(" not in common:
    print(
        "check-people-search-points-somewhere: CANNOT CHECK\n"
        "  - `foundByName` is gone, so nothing this can read decides whether the people found in\n"
        "    the other books were found by their name (#314)"
    )
    sys.exit(2)

decl = re.search(r"fun foundByName\([^)]*\)\s*:\s*Boolean\s*=\s*([^\n]*)", common)
if not decl:
    print(
        "check-people-search-points-somewhere: CANNOT CHECK\n"
        "  - `foundByName` no longer reads as one expression returning Boolean, so there is no\n"
        "    telling what it decides on (#314)"
    )
    sys.exit(2)

body = decl.group(1)
if "Names.matches" not in body:
    problems.append(
        "`foundByName` no longer reads the query the way the search read it. `Names.fold` is what "
        "wrote every sort key and what `searchContacts` folds the query with; a second opinion "
        "here answers differently from the list it is describing (#314)"
    )
if "isNotBlank" not in body:
    problems.append(
        "`foundByName` no longer rules out an empty query. `Names.matches` answers true for one by "
        "design - a picker with nothing typed shows everybody - so read as \"was it the name\" it "
        "would promise a name nobody typed (#314)"
    )

# The call, with the two answers in the order that makes each one true.
choice = re.search(
    r"if \(foundByName\((?P<args>.*?)\)\s*\)\s*(?P<yes>Res\.string\.\w+)[\s,]*else\s*(?P<no>Res\.string\.\w+)",
    src,
    re.S,
)
if not choice:
    problems.append(
        "the people screen no longer asks `foundByName` to choose its hint, so one sentence is "
        "read out whatever the query matched - which is #314 itself (#314)"
    )
else:
    args = choice.group("args")
    if "query" not in args:
        problems.append(
            "the people screen decides what the match was without looking at what was typed (#314)"
        )
    if "elsewhere" not in args or ".name" not in args:
        problems.append(
            "the people screen decides what the match was without looking at the names it found "
            "in the other books, so the answer is about something else (#314)"
        )
    if not re.search(r"people_no_match_hint_elsewhere\b", choice.group("yes")):
        problems.append(
            "the hint that says somebody is there *by that name* is no longer the one shown when "
            "the name is what matched. Inverted, it is #314 the other way round (#314)"
        )
    if not re.search(r"people_no_match_hint_elsewhere_match\b", choice.group("no")):
        problems.append(
            "a match on a phone, an email or an address is no longer told apart from a match on a "
            "name, which is what #314 is (#314)"
        )

for lang, path in STRINGS.items():
    text = path.read_text()
    # The dialog's own words, because a missing string is a crash at the moment
    # the only way out of this screen is being offered.
    for key in (
        "share_nobody_hint",
        "people_new_contact",
        "people_full_name",
        "action_create",
        # Both halves of #314: one of them missing leaves the screen with a
        # single sentence again, and it is a crash either way.
        "people_no_match_hint_elsewhere",
        "people_no_match_hint_elsewhere_match",
    ):
        if f'name="{key}"' not in text:
            problems.append(f"`{key}` is missing from the {lang} strings (#308)")

if problems:
    print("check-people-search-points-somewhere: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-people-search-points-somewhere: OK (the screen asks, the title and hint change, the "
    "hint only says it was their name when it was, the list under them says which book, the "
    "sheet opens it, and an empty share screen offers the way out it names without losing "
    "what it is holding)"
)
