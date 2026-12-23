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

3. The two counts on "Sync and account" - what the server refused and the
   cards whose edit lost - are read out of the database and lead to their
   list. Measured for conflicts (#272), real `412`, real SQLite:

       right after the conflict    count=1  icon in the list=yes  reachable=yes
       one more sync, nothing new  count=0  icon=yes              reachable=yes
       looking at the other book   count=0  in no list at all     reachable=NO

   `SyncState.conflicts` is summed by the run that is going, and `syncNow`
   starts it at zero, so the sentence went away with the conflict still open;
   and the icon is drawn by the open book's own list, so a card in another
   book carried it nowhere. This is #138's bug one table over, and #186's
   point about a number nobody can act on.

4. Nobody works out for itself whose rows have nobody to belong to. The
   restore dialog's count and the orphan review both ask `Orphans`, and the
   set of the living it is asked about leaves tombstones out. Measured on a
   device (#282): a person deleted on this phone, a backup from before that
   restored, and the two numbers were

       dialog      "Added 0 people and 2 entries. 6 were already here..."
       home screen "2 things belong to somebody who is gone"

   `Backup.plan` counted `contact !in uids` against every card including
   tombstones, so the tombstone answered for the person it is the absence of.
   The same second opinion got the other two cases wrong as well: a phone with
   nothing alive in it was told about rows its orphan screen refuses to offer,
   and a relationship whose far end is gone was never counted at all. Point 2
   again, one table over.
"""

import pathlib
import re
import sys

HOME = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app/HomeScreen.kt")
SCREENS = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app")
FEED = pathlib.Path("shared/src/commonMain/kotlin/club/cloudless/allo/core/Feed.kt")
SYNC = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app/OtherScreens.kt")
SQL = pathlib.Path("shared/src/commonMain/sqldelight/club/cloudless/allo/db/Ocrm.sq")
BACKUP = pathlib.Path("shared/src/commonMain/kotlin/club/cloudless/allo/core/Backup.kt")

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

    # The same promise one screen over (#272). "Sync and account" counts two
    # things somebody is then expected to deal with - what the server refused
    # and the cards whose edit lost - and both have to be read from the
    # database and lead to their list.
    #
    # The conflict count used to come out of `SyncState.conflicts`, summed by
    # the run that happened to be going: `syncNow` starts at `var conflicts =
    # 0`, so one more sync with nothing new in it said there were none while
    # the edit was still sitting in the column. #138 settled this for refusals
    # by reading the rows; conflicts got the count and none of the rest, and
    # the sentence was `Text` with nowhere to go - which on a card in a book
    # that was not the open one meant no list, no icon and no way in at all.
    # Only the sync screen's own body: the two lists it counts are also read by
    # the screens they lead to, which live in this same file, so looking at the
    # whole of it passes with the count itself reading nothing. Measured - two
    # breaks that did not bite until this was cut down to one function.
    whole = strip_comments(SYNC.read_text()) if SYNC.is_file() else ""
    sync = whole.split("fun SyncScreen", 1)[-1].split("\n@Composable", 1)[0]
    for call, screen, what in (
        ("ocrm.rejectedRows()", "Screen.Refused", "what the server refused (#138)"),
        ("ocrm.conflictedCards()", "Screen.Conflicts", "the cards whose edit lost (#272)"),
    ):
        if call not in sync:
            problems.append(
                f"  the sync screen does not read {what} from the database.\n"
                f"      `{call}` is the read that outlives the run. A count taken from the\n"
                f"      last sync's report is zero again the next time anything syncs, with\n"
                f"      the rows still sitting there."
            )
        if f"nav.go({screen})" not in sync:
            problems.append(
                f"  nothing on the sync screen leads to {screen}.\n"
                f"      Telling somebody there are {what} and leaving them nowhere to go is\n"
                f"      the half of this that #186 is about: a number shown is a number\n"
                f"      somebody then goes looking for."
            )
    # And the number and its list have to be the same read, for #112's reason.
    if "ocrm.conflictedCards()" not in whole.split("fun ConflictsScreen", 1)[-1]:
        problems.append(
            "  the conflicts screen does not read `conflictedCards()`.\n"
            "      The number and the list behind it go through one answer, or they\n"
            "      disagree the first time either is changed (#112, #180)."
        )
    # Every book, because which book is open is not what makes a conflict worth
    # showing: filtering by it is how the card became invisible in the first
    # place.
    sql = SQL.read_text() if SQL.is_file() else ""
    query = sql.split("contactsInConflict:", 1)[-1].split(";", 1)[0] if "contactsInConflict:" in sql else ""
    if not query:
        problems.append(
            "  `contactsInConflict` is gone from Ocrm.sq.\n"
            "      It is the one read of the column that outlives a sync run (#272)."
        )
    elif "book" in query:
        problems.append(
            f"  `contactsInConflict` filters by book: `{' '.join(query.split())[:70]}…`\n"
            f"      A conflict on a card in the book nobody is looking at is exactly the\n"
            f"      one that was invisible before this existed (#272)."
        )

    # 4. The restore's orphan count is the orphan screen's question (#282).
    backup = strip_comments(BACKUP.read_text()) if BACKUP.is_file() else ""
    plan = backup.split("fun plan(", 1)[-1].split("\n    fun ", 1)[0] if "fun plan(" in backup else ""
    if not plan:
        problems.append(
            "  `Backup.plan` is gone.\n"
            "      It is where the restore dialog's counts come from (#282)."
        )
    else:
        orphans = next((l for l in plan.splitlines() if "val orphans" in l), "")
        if "Orphans.isOrphan" not in orphans:
            problems.append(
                f"  the restore counts orphans on its own: `{' '.join(orphans.split())[:70]}…`\n"
                f"      Whose rows have nobody to belong to is one question, asked of\n"
                f"      `Orphans`, or the dialog and the review it points at disagree -\n"
                f"      measured on a device at 0 against 2 (#282, #112, #180, #186)."
            )
        alive = next((l for l in plan.splitlines() if "val alive" in l), "")
        if "filterNot { it.deleted }" not in alive:
            problems.append(
                f"  the set of the living the restore asks about keeps tombstones: `{' '.join(alive.split())[:70]}…`\n"
                f"      A deleted card is the absence of somebody, not somebody: counting it\n"
                f"      as alive is how the rows it owns went unmentioned (#282)."
            )

    if problems:
        print("Numbers on the home screen that do not keep their promise:\n")
        print("\n".join(problems))
        return 1

    print(
        f"check-home-counters-lead-somewhere: OK ({len(kpis)} counters on the home screen, all of "
        f"them doors, one answer about open tasks; both of the sync screen's counts read from the "
        f"database and leading to their list; the restore's orphan count asked of `Orphans`)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
