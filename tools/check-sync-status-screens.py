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

    if problems:
        print("Screens and sync failures that do not meet:\n")
        print("\n".join(problems))
        return 1

    print(
        f"check-sync-status-screens: OK ({len(telling)} screens telling, "
        f"{len(named)} named failures, all said in both languages)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
