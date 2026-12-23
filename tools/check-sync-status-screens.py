#!/usr/bin/env python3
"""A screen that says how the sync is doing has to read the error too.

Measured on a device (#181). A server answering `401` to everything, which is
what a token revoked on the web does:

    REPORT /carddav/u/work/ -> 401        every request, refused
    y=296  'Synced today'                 the home screen

`lastSyncAt` is deliberately left at the last run that worked, so the sentence
was a true fact read as a reassurance. The app knew: `Sync and account` said
"The server no longer accepts the token (did you revoke it?)". Two screens read
the sync state and only one of them read `error`, so the four failures -
`unauthorized`, `missing-book`, `unreadable`, `server 5xx` - fell through to
"Synced <whenever it last worked>" on the screen people actually look at.

Two halves, both of them things no test here can see. There is no UI test
infrastructure in `composeApp`, which is why this is a gate.

1. A screen that tells somebody how the sync is doing - one that reads
   `offline` or `lastSyncAt` to pick its words - has to read `error` as well.
   Reading `running` alone does not count as telling anybody anything: that is
   a spinner.

2. Every name `Ocrm.syncNow` puts in `error` has to be a name some screen
   knows, with words in both languages. A new failure added in the data layer
   and never translated shows up as whatever the server said, in English, in
   the middle of a Spanish screen.
"""

import pathlib
import re
import sys

SCREENS = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app")
OCRM = pathlib.Path("shared/src/commonMain/kotlin/club/cloudless/allo/data/Ocrm.kt")
STRINGS = {
    "en": pathlib.Path("composeApp/src/commonMain/composeResources/values/strings.xml"),
    "es": pathlib.Path("composeApp/src/commonMain/composeResources/values-es/strings.xml"),
}

# `sync.offline`, `sync.lastSyncAt`: the fields a screen reads when it is about
# to say something about the state of things, as opposed to `running`, which is
# how long the spinner spins.
TELLING = ("sync.offline", "sync.lastSyncAt")
# `error = "unauthorized"`, and the interpolated `"server ${e.status}"` which is
# the deliberate catch-all rather than a name anybody wrote.
ASSIGNED = re.compile(r'\berror = (?:if \([^)]*\) )?"([a-z-]+)"')


def main() -> int:
    if not SCREENS.is_dir() or not OCRM.is_file():
        print(f"not found: {SCREENS} (run me from the repository root)")
        return 2

    screens = {path.name: path.read_text() for path in sorted(SCREENS.glob("*.kt"))}
    problems = []

    telling = {f: t for f, t in screens.items() if any(field in t for field in TELLING)}
    if not telling:
        print("no screen reads the sync state - has it been renamed?")
        return 2

    for name, text in sorted(telling.items()):
        if "sync.error" not in text:
            problems.append(
                f"  {name} says how the sync is doing and never reads `sync.error`.\n"
                f"      A refused sync keeps the time of the last one that worked, so this\n"
                f"      screen would say `Synced <then>` while nothing is reaching the server\n"
                f"      (#181). Read the error first and send somebody to the sync screen."
            )

    # The names themselves. A screen compares them as strings, which is the only
    # place the data layer and the screens meet.
    named = sorted(set(ASSIGNED.findall(OCRM.read_text())))
    if not named:
        problems.append(
            f"  {OCRM.name} puts no named failure in `error` any more.\n"
            f"      Either they were renamed or they are all `server <status>` now, which\n"
            f"      is the one thing a screen cannot say anything useful about."
        )
    for failure in named:
        where = [f for f, t in screens.items() if f'"{failure}"' in t]
        if not where:
            problems.append(
                f"  no screen knows what `{failure}` is, though `{OCRM.name}` reports it.\n"
                f"      It would arrive as raw text from the data layer, in English, wherever\n"
                f"      the catch-all prints what the server said."
            )
            continue
        key = "sync_" + failure.replace("-", "_")
        for lang, path in STRINGS.items():
            if not path.is_file():
                continue
            if f'name="{key}"' not in path.read_text():
                problems.append(
                    f"  {key} is missing from strings.xml ({lang}), for the `{failure}` failure.\n"
                    f"      Said in one language only is said to half the people it happens to."
                )

    # --- and what a failure about one book does to the others (#262) ---------
    #
    # Measured on the real `syncNow` against a server answering 404 for one
    # collection and normally for the other. With the missing book named first
    # in the pairing code, the sync left the loop over the books and the
    # healthy one was not asked a single question - not its cards, not the
    # module, not the files:
    #
    #     pairing names        requests made
    #     gone, work           REPORT /carddav/u/gone/
    #     work, gone           REPORT /carddav/u/work/, the module, the files,
    #                          then REPORT /carddav/u/gone/
    #
    # Same server, same fault, and whether a book that is there got synced
    # depended on the order the pairing code listed them in. It did not heal
    # either: every run started at the same book and stopped in the same place.
    #
    # So leaving the loop is only for the failures that are about the whole
    # run - there is nothing to ask the next book when there is no network, no
    # accepted token, or a gateway answering instead of the server. Anything
    # that is about *one* book carries on to the next.
    WHOLE_RUN = ("OfflineException", "offline", "401", "unauthorized", "unreadable")
    sync = re.search(r"\n    suspend fun syncNow\(\): SyncState = syncLock\.withLock \{(.*?)\n        changed\(\)", OCRM.read_text(), re.S)
    if not sync:
        problems.append("  `syncNow` cannot be read, so what a failure does to the other books cannot be checked (#262).")
    else:
        lines = sync.group(1).splitlines()
        for i, line in enumerate(lines):
            if not re.search(r"(?:^|\W)break\s*$", line):
                continue
            # What this break is about has to be *next to it*: its own line, or
            # the two above - and not a line holding another `break`, because
            # then the reason being read is that other break's. Written with a
            # wide window first, which made the check blind in exactly the way
            # it is here to catch: a bare `if (conflicts > 3) break` dropped in
            # next to `if (pr.offline) break` read as being about `offline`.
            # Comments do not count as reasons either, and that was measured
            # too: a `break` put in under a comment explaining that the thing
            # *used to* arrive as `offline` read as being about `offline`. A
            # window wide enough to hold prose is a window that can be talked
            # into anything - the third time this check was blind in exactly
            # the shape it exists to catch.
            window = [
                l for l in lines[max(0, i - 2):i]
                if not re.search(r"(?:^|\W)break\s*$", l) and not l.strip().startswith(("//", "/*", "*"))
            ]
            why = "\n".join(window + [re.sub(r"//.*$", "", line)])
            if not any(w in why for w in WHOLE_RUN):
                problems.append(
                    f"  a `break` on line {i + 1} of `syncNow` leaves the loop over the books for\n"
                    f"      something that is not about the whole run. A fault in one address book\n"
                    f"      left every book after it unasked, and which ones those were depended on\n"
                    f"      the order the pairing code listed them in (#262). Carry on to the next\n"
                    f"      book and remember the failure, as `missingBooks` does."
                )
        if re.search(r"missingBook[^}]{0,200}?\bbreak\b", sync.group(1)):
            problems.append(
                "  a missing address book leaves the loop over the books again: that is the\n"
                "      measured failure of #262, where a book deleted in the web app froze every\n"
                "      other book's sync until somebody re-paired the phone."
            )
        if "missingBooks = missing" not in sync.group(1):
            problems.append(
                "  `syncNow` no longer hands over which books were missing: the screen then has\n"
                "      to say `that address book` about one it cannot name, which with more than\n"
                "      one book paired tells nobody which one to go and look at (#262)."
            )

        if "missingBooks = missing" in sync.group(1) and "unfinishedBooks = unfinished" not in sync.group(1):
            problems.append(
                "  `syncNow` no longer hands over which books did not finish: their notes and tasks\n"
                "      were left half sent or half read while the server was answering, and before\n"
                "      this that was reported as the phone being offline, which stopped the run and\n"
                "      cost every book after them (#268)."
            )
        if "missingBooks = missing" in sync.group(1) and "doubtedBooks = doubted" not in sync.group(1):
            problems.append(
                "  `syncNow` no longer hands over which books answered without listing what they\n"
                "      hold. Before it did, that was reported as the phone being offline, in runs\n"
                "      where the server had just accepted a card by PUT (#266)."
            )

    # And the sentence has to have somewhere to put the name. Both of the
    # failures that are about one book out of several: one is not on the server
    # (#262), the other answered without listing anything (#266).
    NAMED_BOOKS = {
        "sync_missing_book": ("missingBooks", "a book that is not on the server", "#262"),
        "sync_doubted_book": ("doubtedBooks", "a book that answered without listing what it holds", "#266"),
        "sync_unfinished_book": (
            "unfinishedBooks", "a book whose notes and tasks did not all get through", "#268",
        ),
    }
    screen_says = "\n".join(screens.values())
    for string_name, (field, what, issue) in NAMED_BOOKS.items():
        for lang, path in STRINGS.items():
            if not path.is_file():
                continue
            said = re.search(rf'name="{string_name}">([^<]*)<', path.read_text(encoding="utf-8"))
            if said and "%1$s" not in said.group(1):
                problems.append(
                    f"  {string_name} ({lang}) names no book: it is the one sentence somebody gets\n"
                    f"      about {what}, and `that address book` identifies nothing when two are\n"
                    f"      paired ({issue})."
                )
        if not re.search(rf"{string_name},\s*sync\.{field}", screen_says):
            problems.append(
                f"  no screen passes `sync.{field}` to `{string_name}`: the name is known by then,\n"
                f"      and a sentence with a hole in it is worse than one without ({issue})."
            )

    # --- and what `offline` is allowed to mean (#266) ------------------------
    #
    # `ContactSync` judges the server's answer about one book: a listing that
    # came back empty while the phone holds cards is not believed, and the cards
    # are kept, which is #93 and is right. It used to report that as `offline`,
    # and `offline` is what `syncNow` stops the whole run on.
    #
    # Measured, two paired books with a note waiting in each, the first
    # answering 207 with nothing in it: the entire run was a PUT the server
    # accepted and one REPORT. The book's own notes and tasks were never sent,
    # the second book was asked nothing at all, every later run did the same,
    # and the screen offered to send it all once the network came back - from a
    # network that had just carried a 201.
    #
    # So offline is the phone having nothing to talk to: a network failure, or
    # a server too broken to answer with anything of its own. A judgement about
    # what one book said is not that, however poor the answer was.
    OFFLINE_IS = ("OfflineException", ">= 500")
    # Both transports, because both made the same mistake: the contacts one
    # about a listing it would not believe (#266), the files one about a folder
    # listing it would not believe, a folder it could not make, a folder gone
    # mid-run and a file held back (#268). Each of those is one book's business,
    # and each of them stopped every book after it.
    JUDGING = (
        ("ContactSync", "#266", "`doubted`"),
        ("FileSync", "#268", "`unfinished`"),
    )
    for name, issue, instead in JUDGING:
        judge = pathlib.Path(f"shared/src/commonMain/kotlin/club/cloudless/allo/core/{name}.kt")
        if not judge.is_file():
            problems.append(f"  `{name}` cannot be read, so what it calls offline cannot be checked ({issue}).")
            continue
        lines = judge.read_text().splitlines()
        for i, line in enumerate(lines):
            if "offline = true" not in line:
                continue
            why = "\n".join(lines[max(0, i - 2):i + 1])
            if not any(w in why for w in OFFLINE_IS):
                problems.append(
                    f"  `{name}` line {i + 1} reports being offline for something other than a\n"
                    f"      network failure or a 5xx. Offline stops the whole run in `syncNow`, so a\n"
                    f"      judgement about one book's answer told as offline costs that book's notes\n"
                    f"      and tasks, every book after it, and says the network is down while the\n"
                    f"      server is answering ({issue}). Report it on its own, as {instead} does."
                )

    if problems:
        print("Screens and sync failures that do not meet:\n")
        print("\n".join(problems))
        return 1

    print(
        f"check-sync-status-screens: OK ({len(telling)} screens telling, "
        f"{len(named)} named failures, all said in both languages; every `break` in the "
        f"run is about the whole run, {len(NAMED_BOOKS)} failures about one book name it, "
        f"and offline means the phone, not a poor answer)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
