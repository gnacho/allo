#!/usr/bin/env python3
"""A question about every book is asked of every book (#218).

`books()` is what the database and the pairing agree on. `q.booksWithRows()` is
every book there is anything filed under. The difference has cost something
four times now: #140 the backup, #166 the readable file, #172 the way back in
from a restore, and #218 the importer, where a card filed under a book the
pairing stopped naming was invisible to the question "is she already here", so
the person came in a second time under a second uid.

So the functions that have to see everything are checked here against the wide
question, and the ones that still ask the narrow one are written down with the
issue that tracks them. A function whose name promises everywhere and is in
neither list fails: that is the only way this stops being found four times.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OCRM = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/data/Ocrm.kt"
ORPHANS = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Orphans.kt"
STRINGS = {
    "en": ROOT / "composeApp/src/commonMain/composeResources/values/strings.xml",
    "es": ROOT / "composeApp/src/commonMain/composeResources/values-es/strings.xml",
}

# Must ask the wide question. The name is not the test here - these are the
# four that were measured to be wrong and the two halves of the importer - so
# they are named, and dropping the wide question in any of them fails.
MUST_BE_WIDE = {
    "everything": "the readable archive (#166).",
    "backup": "the file that puts a new phone back (#140).",
    "restore": "the way back in, where a card matched against the wrong list arrives twice (#172).",
    "knownForImport": "is this person already here (#218).",
    "importPeople": "where to write what was ticked (#218).",
    "everyBookHere": "the shared answer every one of these asks.",
    # Widened in #219, each with a test, after one person and one note under a
    # book with rows and no pairing naming it were measured to be invisible to
    # all of them.
    "contactListEverywhere": "the list of everybody the app holds (#219).",
    "itemsOfKindEverywhere": "everything filed of one kind, and through it `allItemsEverywhere` (#219).",
    "peopleEverywhere": "every card, for the screens that count and remind (#219).",
    "personAnywhere": "a card by uid, and through it `knownAnywhere` (#219).",
    "itemsOfAnywhere": "everything filed about somebody (#219).",
    "recentsEverywhere": "who was looked at last, on the home screen and the share screen (#219).",
    "favoritesEverywhere": (
        "who somebody starred. A choice rather than a record, so losing it "
        "because a server stopped listing a book loses the choice (#219)."
    ),
    "orphansEverywhere": (
        "what is offered for deletion, and deleted by `removeOrphans`. Widened "
        "last of the three and only after `aliveUidsEverywhere`, so that a row "
        "filed beside the person it belongs to is never offered (#219)."
    ),
    "aliveUidsEverywhere": (
        "whose cards are still here. Widened first of the three, because a "
        "narrow answer here does not hide a row - it declares its owner "
        "missing, and a row whose owner is missing is offered for deletion "
        "(#219)."
    ),
}

# Promise everywhere and ask about no books, because the question is in the SQL
# and the SQL reads the whole table. Listed rather than silent: a read that asks
# nothing is right only while its query stays book-blind.
ASKS_NO_BOOKS = {
    "nameAnywhere": "`contactNameByUid` selects by uid alone, with no book in the where clause.",
    "photoAnywhere": "`cardsByUid` selects by uid alone, with no book in the where clause (#336).",
}

# Promise everywhere in their name and still ask `books()`. Measured: one
# person and one note under a book with rows and no pairing naming it, and all
# six of the ones checked returned nothing. Tracked by #219, which also says
# why they are not one change: the reading ones can be widened, the home screen
# ones need a decision, and the two that decide what gets deleted need a device.
# Ask no books of their own because they hand the question to one that does.
# Named with what they must call, so that a rewrite which inlines the loop has
# to say which question it is asking.
DELEGATES_TO = {
    "allItemsEverywhere": "itemsOfKindEverywhere",
    "knownAnywhere": "personAnywhere",
    "sharedAnywhere": "itemsOfKindEverywhere",
}

# About a person, whatever their name says. #219 widened the reads whose names
# promise everywhere; these promise nothing in their name and do the same job,
# so the name was never the test - what they are asked for is. Each hangs off a
# sentence the app shows, which is written down with it.
ABOUT_A_PERSON = {
    "deleteOne": (
        "what goes when somebody is deleted, under a confirmation that says "
        "*everything stored against them goes too*. Measured before #226: her "
        "card went and `int-1`, `task-1` and `rel-1` stayed, offered by "
        "nothing, because the orphan review refuses while the open book has "
        "nobody in it (#226)."
    ),
    "cardsForCalls": (
        "who is ringing. #123 widened the rest of that path for this shape of "
        "defect and `books()` was the right answer then; the uid goes straight "
        "to `knownAnywhere`, which is wide, so a narrow answer here means the "
        "uid never arrives and the wide half is never reached (#226)."
    ),
    "dueToday": (
        "what is due today, for the daily notification. Said \"across every "
        "book\" in its own documentation while asking for one of the two "
        "(#226)."
    ),
    "overduePeople": (
        "who has not been heard from. Read people wide and their activities "
        "narrow, so somebody was chased as never heard from on the day she "
        "was called: `Feed.overdue` reads \"no activity on record\" as \"no "
        "activity\" (#226)."
    ),
    "mendRefs": (
        "the other half of that delete: a relationship whose other end has "
        "gone reads as `Unnamed` for ever, and the module counts it as state "
        "held for somebody who is not there (#226)."
    ),
}

# About a person and still asking the pairing's list, each with what it costs.
# Empty since #226 closed the last of them, and able to be filled again only on
# purpose: a read that is about a person and asks the pairing's list has to be
# written down here, with the issue that tracks it, before it can pass.
STILL_THE_PAIRINGS_LIST: dict[str, str] = {}

# Asking the pairing's list is the right question here, and these are all of
# them: both are about which books this account has, not about what is filed.
ASKS_THE_PAIRING_ON_PURPOSE = {
    "changed": "the last opened book is only worth reopening while the pairing still names it.",
    "books": "the pairing's list is what this function is.",
    "visibleBooks": "the books to offer on screen, which is the account's list plus the phone's own.",
}

# Empty, and the point of the gate is that it can only be filled on purpose:
# every one of the twelve named in #219 has been widened, so a read that
# promises everywhere and asks the pairing's list has to be written down here
# with the issue that tracks it before it can pass.
NARROW_FOR_NOW: set[str] = set()
TRACKED_BY = "#219"

problems = []
src = OCRM.read_text()

starts = [(m.start(), m.group(1)) for m in re.finditer(r"(?m)^\s*(?:internal |private )?fun (\w+)", src)]
bodies = {}
for i, (pos, name) in enumerate(starts):
    end = starts[i + 1][0] if i + 1 < len(starts) else len(src)
    bodies.setdefault(name, src[pos:end])


def strip_comments(body: str) -> str:
    """Without the comments, because they talk about `books()` constantly.

    Every one of these functions explains in its own comment which question it
    asks and which one it used to ask, so a check that reads the comments would
    read `books()` in the very sentences saying it is not asked any more.
    """
    body = re.sub(r"/\*.*?\*/", "", body, flags=re.S)
    return re.sub(r"(?m)^\s*//.*$|//.*$", "", body)


def inside(name: str, body: str) -> str:
    """The body without the line that declares it.

    `everyBookHere` would otherwise read as asking itself and could never
    fail - measured, by breaking it and watching the gate pass. Dropping the
    whole line is too much, and was measured too: a one-liner answers on the
    same line it is declared on, so `peopleEverywhere` read as asking nothing.
    Only the words `fun <name>` go.
    """
    return re.sub(rf"\bfun {re.escape(name)}\b", "", body)


def asks_wide(name: str, body: str) -> bool:
    body = inside(name, body)
    return "booksWithRows" in body or "everyBookHere" in body


def still_asks_the_pairing(name: str, body: str) -> bool:
    """Whether a narrow question is left in a function that has a wide one.

    Measured while breaking this gate: `deleteOne` asks three questions - whose
    cards are still here, her rows, the relationships about her - and narrowing
    only the first left the other two wide, so `asks_wide` was satisfied and
    the gate passed on the exact defect #226 is about. One wide question does
    not make a function wide.

    The sum is not a narrow question: `restore` and `everyBookHere` write
    `books() + booksWithRows()` out, which is the wide answer spelled rather
    than called.
    """
    body = strip_comments(inside(name, body))
    body = re.sub(r"books\(\)\s*\+\s*q\.booksWithRows\(\)[^\n]*", "", body)
    return re.search(r"\bbooks\(\)", body) is not None


def asks_about_books(name: str, body: str) -> bool:
    return asks_wide(name, body) or re.search(r"\bbooks\(\)", inside(name, body)) is not None


# A name in two lists is a decision taken twice and read once: the checks below
# look at the lists in order, so a function required to be wide and also listed
# as a known hole would be checked as wide and never noticed as both.
LISTS = {
    "MUST_BE_WIDE": set(MUST_BE_WIDE),
    "ASKS_NO_BOOKS": set(ASKS_NO_BOOKS),
    "DELEGATES_TO": set(DELEGATES_TO),
    "NARROW_FOR_NOW": set(NARROW_FOR_NOW),
    "ABOUT_A_PERSON": set(ABOUT_A_PERSON),
    "STILL_THE_PAIRINGS_LIST": set(STILL_THE_PAIRINGS_LIST),
    "ASKS_THE_PAIRING_ON_PURPOSE": set(ASKS_THE_PAIRING_ON_PURPOSE),
}
for a in LISTS:
    for b in LISTS:
        if a < b:
            for both in sorted(LISTS[a] & LISTS[b]):
                problems.append(
                    f"`{both}` is in both `{a}` and `{b}`, which say opposite things about it: "
                    f"one list each, so that widening one of these means taking it out of the "
                    f"other ({TRACKED_BY})"
                )

for name, why in MUST_BE_WIDE.items():
    body = bodies.get(name)
    if body is None:
        problems.append(f"`{name}` cannot be found, and it is one of the ones that has to see every book (#218)")
        continue
    if not why.strip():
        problems.append(f"`{name}` is required to ask the wide question, with no reason given (#218)")
    if not asks_wide(name, body):
        problems.append(
            f"`{name}` no longer asks `booksWithRows()`, and it has to - {why} A book this phone has rows "
            f"in and the pairing does not name would be invisible to it, which is the defect "
            f"found in #140, #166, #172 and #218 (#218)"
        )
    elif still_asks_the_pairing(name, body):
        problems.append(
            f"`{name}` asks the wide question and the pairing's list as well - {why} A function that "
            f"asks more than one question is only as wide as its narrowest, and narrowing one of "
            f"them while another stays wide is what this gate was measured to miss (#226)"
        )

for name, to in DELEGATES_TO.items():
    body = bodies.get(name)
    if body is None:
        problems.append(f"`{name}` cannot be found, and it is written down as delegating to `{to}` (#219)")
        continue
    if to not in MUST_BE_WIDE:
        problems.append(f"`{name}` is written down as delegating to `{to}`, which is not required to ask the wide question (#219)")
    if to not in inside(name, body):
        problems.append(
            f"`{name}` promises everywhere and no longer goes through `{to}`, which is where the "
            f"question about every book was being asked for it: ask it here instead (#219)"
        )

for name, why in ABOUT_A_PERSON.items():
    body = bodies.get(name)
    if body is None:
        problems.append(f"`{name}` cannot be found, and it is one of the reads that are about a person (#226)")
        continue
    if not why.strip():
        problems.append(f"`{name}` is required to ask the wide question, with no reason given (#226)")
    if not asks_wide(name, body):
        problems.append(
            f"`{name}` is about a person, not about a book, and no longer asks the wide question - {why} "
            f"The pairing's list is not every book, and a row filed under a book it does not name is "
            f"a row this cannot see (#226)"
        )
    elif still_asks_the_pairing(name, body):
        problems.append(
            f"`{name}` asks the wide question and the pairing's list as well - {why} It asks more "
            f"than one question, and it is only as wide as its narrowest: measured, narrowing one "
            f"of the three in `deleteOne` left the other two wide and this gate passed (#226)"
        )

for name, why in STILL_THE_PAIRINGS_LIST.items():
    body = bodies.get(name)
    if body is None:
        problems.append(f"`{name}` cannot be found, and it is written down as still asking the pairing's list (#226)")
        continue
    if not why.strip():
        problems.append(f"`{name}` is written down as a known hole, with nothing said about what it costs (#226)")
    if asks_wide(name, body):
        problems.append(
            f"`{name}` asks the wide question now and is still listed as a known hole: take it out of "
            f"`STILL_THE_PAIRINGS_LIST` and into `ABOUT_A_PERSON`, so that what has been widened "
            f"cannot quietly narrow again (#226)"
        )

# The net that does not depend on any of the lists above, which is the whole
# reason it is here: every list of names can be emptied by whoever wants to
# empty it, and #218 and #219 were both found after a list said everything was
# fine. So every function that asks `books()` at all has to be written down
# somewhere, with what it is asking and why. A read added tomorrow that asks
# the pairing's list fails until somebody says which of these it is.
for name, body in bodies.items():
    if re.search(r"\bbooks\(\)", strip_comments(inside(name, body))) is None:
        continue
    if name in ASKS_THE_PAIRING_ON_PURPOSE or name in STILL_THE_PAIRINGS_LIST:
        continue
    if name in MUST_BE_WIDE or name in ABOUT_A_PERSON:
        # Allowed to hold both, because the wide answer is the two lists added
        # together and `restore` writes that sum out rather than calling it.
        continue
    problems.append(
        f"`{name}` asks `books()`, which is the books this pairing names and not every book there "
        f"is anything filed under. Either it asks `everyBookHere()`, or it goes in "
        f"`ASKS_THE_PAIRING_ON_PURPOSE` with why the pairing's list is the right question, or in "
        f"`STILL_THE_PAIRINGS_LIST` with the issue that tracks it. Four defects have come out of "
        f"this difference - #140, #166, #172, #218 - and five more out of the same difference "
        f"asked about a person (#226)"
    )

# A read that asks nothing is only right while its query stays book-blind.
for name, why in ASKS_NO_BOOKS.items():
    body = bodies.get(name)
    if body is None:
        problems.append(f"`{name}` cannot be found, and it is written down as asking about no books (#219)")
    elif not why.strip():
        problems.append(f"`{name}` is written down as asking about no books, with no reason given (#219)")
    elif asks_about_books(name, body):
        problems.append(
            f"`{name}` asks about books now and is still written down as asking about none - {why} "
            f"Say which list it belongs in (#219)"
        )

# Anything else that promises everywhere has to be in one of the three lists.
for name, body in bodies.items():
    if name in MUST_BE_WIDE or name in ASKS_NO_BOOKS or name in DELEGATES_TO or not re.search(r"(Everywhere|Anywhere)$", name):
        continue
    if name in NARROW_FOR_NOW:
        # Still narrow on purpose, and tracked. If it has been widened since,
        # the list is simply out of date and should shrink.
        if asks_wide(name, body):
            problems.append(
                f"`{name}` asks the wide question now and is still listed as narrow: take it out "
                f"of `NARROW_FOR_NOW` and into `MUST_BE_WIDE`, so what has been widened cannot "
                f"quietly narrow again ({TRACKED_BY})"
            )
        continue
    if not asks_about_books(name, body):
        problems.append(
            f"`{name}` promises everywhere and asks about no books at all: either that is because "
            f"its query reads the whole table, in which case say so in `ASKS_NO_BOOKS`, or it is "
            f"reading one book and lying about it (#218)"
        )
    elif not asks_wide(name, body):
        problems.append(
            f"`{name}` promises everywhere and asks `books()`, which is not everywhere: either it "
            f"asks `everyBookHere()`, or it joins `NARROW_FOR_NOW` with the issue that tracks it "
            f"({TRACKED_BY}) (#218)"
        )

# The list is only honest while the issue is named in it.
gate = Path(__file__).read_text()
if not re.fullmatch(r"#\d+", TRACKED_BY) or TRACKED_BY not in gate or "NARROW_FOR_NOW" not in gate:
    problems.append(
        "the narrow list has lost the issue that tracks it: a list of known holes with nowhere "
        "to read about them is a list nobody will ever shorten (#218)"
    )

# --- and what it does with two cards for one person (#258) -------------------
#
# Asking every book is half of it. A person in an account book and in the
# phone's own is two cards - what #160 and #254 leave behind, what #130 files -
# and a list with one entry each used to be made with `distinctBy { it.uid }`.
# That keeps the first, and `everyBookHere` puts the **open book first**, so
# the app read the card in whichever book it was sitting on and dropped the
# other one whole.
#
# Measured on a device: a rhythm set through the sheet and a birthday ten days
# off, both on the phone's own card, both gone from `Needs attention` and
# `Upcoming` the moment the account book was selected; and a ringing phone that
# said "Ada Lovelace" with one book open and nothing at all with the other.
#
# So every `distinctBy { it.uid }` left in `Ocrm` is written down with its
# reason. The two that remain are not reading a card - they are choosing a row
# to file against - which is a different question with one right answer.
KEEPS_ONE_ROW = {
    "contactListEverywhere": (
        "the query filters inside each book first, so a card that matches is never dropped for "
        "not being the open book's; the dedup is choosing where filing lands, and it sorts the "
        "open book first on purpose"
    ),
    "importPeople": (
        "it is picking the href to write the ticked additions to, and one write needs one row - "
        "the open book first, so somebody in two books is completed where the app already is"
    ),
}

ocrm = OCRM.read_text()
# Anywhere on the line, not just at the start of one: the call this was found
# in was written mid-chain, `…executeAsList().distinctBy { it.uid }.mapNotNull`,
# so a check that only looked at the start of a line would have been blind to
# the very thing it is here for. Comments are skipped, or the paragraph above
# explaining the mistake reads as the mistake.
code = [
    "" if line.lstrip().startswith(("*", "//", "/*")) else line
    for line in ocrm.splitlines()
]
owner = None
for line in code:
    fn = re.match(r"    (?:internal )?fun (\w+)", line)
    if fn:
        owner = fn.group(1)
    if "distinctBy { it.uid }" not in line:
        continue
    if owner not in KEEPS_ONE_ROW:
        problems.append(
            f"`{owner}` keeps one of a person's cards with `distinctBy {{ it.uid }}`: with the "
            f"open book sorted first that reads whichever card the app happens to be sitting on "
            f"and drops the other whole. Either fold the copies, or say here why one row is the "
            f"right answer (#258)"
        )
# A reason left behind after the thing it excused is gone is how a list of
# exceptions becomes a list nobody ever shortens. `knownForImport` was on this
# list as an unmeasured hypothesis; it measured as broken (#260), was folded,
# and its line had to go - which only happened because taking it off was
# forced. So: each name here has to still be keeping one row.
kept = set()
owner = None
for line in code:
    fn = re.match(r"    (?:internal )?fun (\w+)", line)
    if fn:
        owner = fn.group(1)
    if "distinctBy { it.uid }" in line and owner:
        kept.add(owner)
for name in KEEPS_ONE_ROW:
    if not re.search(rf"(?m)^    (?:internal )?fun {name}\b", ocrm):
        problems.append(f"`{name}` is written down as keeping one row and no longer exists (#258)")
    elif name not in kept:
        problems.append(
            f"`{name}` no longer keeps one of a person's cards and is still written down as "
            f"doing it: take its line out, so the reasons left here all still excuse something "
            f"(#258)"
        )

# And the two that were measured wrong have to go on folding. Named rather than
# inferred: these are the ones a device was measured on.
if not re.search(r"groupBy \{ it\.uid \}\.values\.map\(Feed::onePerson\)", ocrm):
    problems.append(
        "`peopleEverywhere` no longer folds a person's cards with `Feed.onePerson`: the rhythm "
        "and the birthday live on the card, and reading one of two is how a birthday ten days "
        "away stopped existing (#258)"
    )
known = re.search(r"fun knownForImport\(\): List<Import\.Known> =(.*?)\n\n", ocrm, re.S)
if not known:
    problems.append("the list the duplicate check is made from cannot be read (#260)")
elif "Cards.fold(cards)" not in known.group(1):
    problems.append(
        "`knownForImport` no longer folds a person's cards with `Cards.fold`: measured with her "
        "number on the card in the book that was not open, it handed over `[uid-ada: []]` and the "
        "importer answered `match=null`, so ticking her wrote a second card under a second uid "
        "(#260)"
    )

calls = re.search(r"fun cardsForCalls\(\): List<Calls\.Card> =(.*?)\n\n", ocrm, re.S)
if not calls:
    problems.append("the card list a ringing phone is answered from cannot be read (#258)")
elif "flatMap { card -> card.all(\"TEL\")" not in calls.group(1):
    problems.append(
        "`cardsForCalls` no longer takes the numbers off every card a person has: a number on "
        "the card in the book that is not open made the phone ring with nothing on the screen, "
        "and a ringing phone has no second chance to look somebody up (#258)"
    )

# --- what a deletion takes, and the one thing it leaves (#264) ---------------
#
# The confirmation says *everything stored against them goes too*, and three
# times it was not true: #146 a relationship filed under somebody else and
# pointing at her, #148 her rows in a book her card was not in, and #264 a life
# event she was the only person at.
#
# The first two were defects and were fixed. The third is a decision, written
# down in `MendRefsTest`: *an event is something that was written, and the
# review exists to say what is about to go*. What was wrong there was only what
# the app said about it. Measured: delete her, and the one row left is offered
# back as *stored against a contact that is no longer here, deleted somewhere
# else and the deletion arrived by sync* - nothing was deleted somewhere else
# and nothing arrived by sync. The confirmation a second earlier had promised
# the opposite, and then the review blamed another client for a row this phone
# had made the moment before.
#
# So two things are checked, and neither can be seen by a test: there is no UI
# test infrastructure in `composeApp`.
DELETION_TAKES = {
    "mine": "her own rows, in every book one of them is filed under (#148)",
    "theirs": "the relationships filed under somebody else that point at her (#146)",
}
# `removeOrphans` deletes a list here too - `orphansEverywhere().forEach { ... }`
# - and matched an empty group, which is how this check first passed while
# reading nothing at all. Only a sum of names is the deletion's own list.
takes = next(
    (m for m in re.finditer(r"\(([^()]+)\)\.forEach \{ crm\.delete", OCRM.read_text()) if "+" in m.group(1)),
    None,
)
if not takes:
    problems.append(
        "`deleteOne` no longer deletes a list of rows in one expression, so what a "
        "deletion takes with it cannot be read here (#146, #148)."
    )
else:
    for name, what in DELETION_TAKES.items():
        if not re.search(rf"\b{name}\b", takes.group(1)):
            problems.append(
                f"`deleteOne` deletes `{takes.group(1).strip()}` and no longer takes `{name}`: "
                f"{what}. The confirmation says *everything stored against them goes too*, and "
                f"each of those was a time it was not true."
            )

# And while a life event can be left behind - which is what `nobodyLeftAt` is
# for - every confirmation that promises everything goes has to say so, and the
# review must not put it down to a sync. A shared activity is the same promise
# kept for a different reason (#59): it stays on the guests' sheets, so the
# confirmation has to say that too.
_ORPHANS_SRC = ORPHANS.read_text() if ORPHANS.is_file() else ""
LEAVES_AN_EVENT = bool(re.search(r"\bnobodyLeftAt\b", _ORPHANS_SRC))
LEAVES_AN_ACTIVITY = bool(re.search(r"\bnobodyLeftAtActivity\b", _ORPHANS_SRC))
PROMISES = ("people_delete_hint_local", "people_delete_hint_account")
SAYS_IT = {"en": "life event", "es": "hito vital"}
SAYS_ACTIVITY = {"en": "interaction", "es": "interacción"}
BLAMES_SYNC = {"en": "this phone", "es": "este teléfono"}
A_SERVER = {"en": ("the server",), "es": ("del servidor", "al servidor")}
THIS_BOOK = {"en": ("this address book",), "es": ("esta libreta", "esta agenda")}
NO_BOOK = {"en": ("none of",), "es": ("ninguna",)}
for lang, path in STRINGS.items():
    if not path.is_file():
        continue
    text = path.read_text(encoding="utf-8")
    for key in PROMISES:
        # Plurals, not one string: both screens read the same key with a
        # quantity (#300), so every quantity of it is a promise and the search
        # has to see the whole block rather than the first line of it.
        block = re.search(rf'name="{key}">(.*?)</plurals>', text, re.S)
        said = re.search(r"(.*)", block.group(1), re.S) if block else None
        if not said:
            problems.append(f"  {key} is missing from strings.xml ({lang}), and it is a promise about a deletion (#264).")
        else:
            if LEAVES_AN_EVENT and SAYS_IT[lang] not in said.group(1).lower():
                problems.append(
                    f"{key} ({lang}) promises everything stored against somebody goes, and a life event "
                    f"nobody else was at does not go: `Orphans` still has `nobodyLeftAt`, which is the "
                    f"row being kept back for the review. Say so, or take it (#264)."
                )
            if LEAVES_AN_ACTIVITY and SAYS_ACTIVITY[lang] not in said.group(1).lower():
                problems.append(
                    f"{key} ({lang}) promises everything stored against somebody goes, and a shared "
                    f"activity somebody else was at does not go: `Orphans` still has "
                    f"`nobodyLeftAtActivity`, which is the row kept on the guests' sheets. Say so, or "
                    f"take it (#59)."
                )
    # And no deletion confirmation names a server on every phone (#300).
    #
    # The sheet's own delete used to have a sentence of its own - "Both are
    # deleted from the server on the next sync" - with nothing choosing it. On a
    # phone with no account connected, deleting one person who was only ever on
    # this phone promised a server that did not exist, while deleting two of the
    # same people from the list correctly said nothing leaves the phone. Two
    # screens, one action, opposite answers.
    #
    # So the local half may not name a server, and the account half has to name
    # the book instead of one: `bookName` is what turns the phone's own book
    # into a name and leaves a collection path alone.
    said_local = re.search(rf'name="{PROMISES[0]}">(.*?)</plurals>', text, re.S)
    if said_local and any(w in said_local.group(1).lower() for w in A_SERVER[lang]):
        problems.append(
            f"{PROMISES[0]} ({lang}) names a server, and it is the sentence shown when the people "
            f"are only on this phone. That was #300: a deletion promising a sync that cannot "
            f"happen."
        )
    said_account = re.search(rf'name="{PROMISES[1]}">(.*?)</plurals>', text, re.S)
    if said_account and "%1$s" not in said_account.group(1):
        problems.append(
            f"{PROMISES[1]} ({lang}) no longer takes the book's name, so it can only say \"the "
            f"server\" - and a person can be in a book that is not the open one (#300)."
        )

    # And the line under the count says what the count means (#318). Since
    # #219 Home counts `orphansEverywhere()`: rows from every book whose person
    # is in none. Measured with the account's book open and the rows filed in
    # the phone's own: "no longer in this address book" named a book that
    # person was never in. So it may not point at the open one, and it has to
    # say none of them.
    hint = re.search(r'name="orphans_hint">([^<]*)<', text)
    if not hint:
        problems.append(f"orphans_hint is missing from strings.xml ({lang}), and Home reads it (#318).")
    else:
        h = hint.group(1).lower()
        if any(w in h for w in THIS_BOOK[lang]):
            problems.append(
                f"orphans_hint ({lang}) says the contact is gone from *this* address book, and the "
                f"count above it is every book: the open one is often not where the rows are (#318)."
            )
        if not any(w in h for w in NO_BOOK[lang]):
            problems.append(
                f"orphans_hint ({lang}) no longer says their contact is in none of the address "
                f"books, which is the one thing `orphansEverywhere` means (#318)."
            )

    body = re.search(r'name="orphans_body">([^<]*)<', text)
    if body and BLAMES_SYNC[lang] not in body.group(1).lower():
        problems.append(
            f"orphans_body ({lang}) says where the deletion happened without allowing for this "
            f"phone. The row somebody is being asked about is most often one their own deletion "
            f"left a second earlier, and blaming another client for it is the app getting the "
            f"story wrong about itself (#264)."
        )

# And both screens ask it the same way, through one function, because the two
# of them answering separately is what #300 was.
#
# The sheet reaches across books - it is opened from Home's recently viewed and
# from the far end of a relationship - so the person's own book decides, not the
# open one. Measured on a device with the phone's own book open and somebody
# from the account on screen: the account's path is what the confirmation
# names, where the open book would have said nothing leaves this phone.
COMMON = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/Common.kt"
SHEET = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/ContactScreen.kt"
LIST = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/PeopleScreen.kt"
if not (COMMON.is_file() and SHEET.is_file() and LIST.is_file()):
    print(
        "check-the-questions-about-every-book: CANNOT CHECK\n"
        "  - the screens that confirm a deletion cannot be read, and whether they still answer it "
        "the same way is the whole of #300"
    )
    sys.exit(2)

picker = re.search(r"fun deleteHint\(.*?\n\n", COMMON.read_text(encoding="utf-8"), re.S)
if not picker:
    problems.append(
        "`deleteHint` is gone, and it is the one place that turns a book into what a deletion is "
        "about to do. Two screens asking it separately is what #300 was."
    )
elif "LocalBook.isLocal" not in strip_comments(picker.group(0)):
    problems.append(
        "`deleteHint` no longer asks whether the book is the phone's own, so it says the same "
        "thing with an account and without one (#300)."
    )

for who, path, arg in (
    ("the sheet", SHEET, "c.book"),
    ("the list", LIST, "book"),
):
    body = strip_comments(path.read_text(encoding="utf-8"))
    if "deleteHint(" not in body:
        problems.append(
            f"{who} confirms a deletion without `deleteHint`, so it has a sentence of its own "
            f"again - which on the sheet was \"deleted from the server\" on every phone (#300)."
        )
    elif f"deleteHint({arg}" not in body:
        problems.append(
            f"{who} calls `deleteHint` with something other than `{arg}`: the sheet reaches across "
            f"books, so the person's own book is what decides, not the open one (#300)."
        )
    for key in PROMISES:
        if key in body:
            problems.append(
                f"{who} reads `{key}` itself rather than through `deleteHint`, which is how the two "
                f"screens came to answer the same question differently (#300)."
            )

# --- a shared activity is read from every participant's sheet (#59) ---------
#
# `itemsOf` reads a person's own rows by their `contact` column, which is right
# for every kind that belongs to one person. An activity belongs to every
# participant, so the sheet also has to read it by the participant list; a read
# that narrowed back to the column alone would show a three-person lunch on the
# owner's sheet and nowhere else, quietly.
items_of = bodies.get("itemsOf")
if items_of is None:
    print(
        "check-the-questions-about-every-book: CANNOT CHECK\n"
        "  - `itemsOf` cannot be found in Ocrm.kt, so whether a guest's sheet still reads a "
        "shared activity cannot be checked (#59)"
    )
    sys.exit(2)
if "Participants.involves" not in items_of:
    problems.append(
        "`itemsOf` no longer reads an activity's participants with `Participants.involves`: a shared "
        "activity would go back to owner-only, and a guest's sheet would not show it (#59)"
    )

# The call briefing reads every book and says how long since the last
# interaction with whoever is ringing (#326). It has to count the same lunches
# the sheet does, or the screen seen while the phone rings says "months" about
# somebody who was at lunch yesterday. `itemsOfAnywhere` adds them through
# `sharedAnywhere`, and that one reads the participant list.
anywhere = bodies.get("itemsOfAnywhere")
shared_anywhere = bodies.get("sharedAnywhere")
if anywhere is None:
    print(
        "check-the-questions-about-every-book: CANNOT CHECK\n"
        "  - `itemsOfAnywhere` cannot be found in Ocrm.kt, so whether the call briefing still "
        "counts an interaction the caller was a guest at cannot be checked (#326)"
    )
    sys.exit(2)
if not re.search(r"\bsharedAnywhere\s*\(", strip_comments(anywhere)):
    problems.append(
        "`itemsOfAnywhere` no longer adds `sharedAnywhere`: the call briefing would leave out a lunch "
        "the caller was a guest at and count the days from an older one (#326)"
    )
elif shared_anywhere is None or "Participants.involves" not in strip_comments(shared_anywhere):
    problems.append(
        "`sharedAnywhere` no longer reads an activity's participants with `Participants.involves`, "
        "so the call briefing is owner-only again (#326)"
    )

if problems:
    print("check-the-questions-about-every-book: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    f"check-the-questions-about-every-book: OK ({len(MUST_BE_WIDE)} asked of every book, "
    f"{len(ASKS_NO_BOOKS)} asking the whole table, {len(DELEGATES_TO)} handing the question on, "
    f"{len(NARROW_FOR_NOW)} still narrow and "
    f"tracked by {TRACKED_BY}; {len(ABOUT_A_PERSON)} about a person and wide, "
    f"{len(STILL_THE_PAIRINGS_LIST)} about a person and tracked by #226, "
    f"{len(ASKS_THE_PAIRING_ON_PURPOSE)} asking the pairing on purpose; "
    f"{len(KEEPS_ONE_ROW)} keeping one of a person's cards with a reason, and the three that "
    f"read them all still folding; {len(DELETION_TAKES)} things a deletion takes and the one it leaves said honestly)"
)
