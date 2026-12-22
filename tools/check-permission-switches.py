#!/usr/bin/env python3
"""A switch that is on while the system refuses has to say so.

Measured on a device (#176). The mirror switched on and working, then the
contacts permission revoked in the system settings, which is one tap and
something people do:

    E DatabaseUtils: SecurityException: Permission Denial: writing
      com.android.providers.contacts.ContactsProvider2 … requires WRITE_CONTACTS
    switch y=1777 checked=true   <- "Show these people in the phone's contacts"

Nobody added after that reached the dialer, nobody removed left it, and the
screen went on saying the mirror was on, under a hint promising it writes
people into the address book. `Tell me who is ringing` did the same with
`READ_PHONE_STATE`. Notifications did not: they had a notice and a button to
ask again, written for exactly this reason -

    // Said plainly, because the switch above being on while the system is
    // silencing the app is exactly the situation where somebody concludes the
    // app is broken.

So the answer existed and two of the three switches did not have it. Nothing
fails and no test notices: the switch is bound to the preference, and the
preference is true. There is no UI test infrastructure in `composeApp`, which
is why this is a gate.

The list is not written down here on purpose. Every permission the platform
knows about appears in `Common.kt` as a `somethingAllowed`, so a new one is in
this check the moment it exists, rather than the next time somebody reads a
screen looking for it.
"""

import pathlib
import re
import sys

PLATFORM = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app/Common.kt")
SCREENS = pathlib.Path("composeApp/src/commonMain/kotlin/club/cloudless/allo/app")
STRINGS = {
    "en": pathlib.Path("composeApp/src/commonMain/composeResources/values/strings.xml"),
    "es": pathlib.Path("composeApp/src/commonMain/composeResources/values-es/strings.xml"),
}

# `val notifyAllowed`, `val callsAllowed`, `val mirrorAllowed`: whether the
# system is currently letting the app do the thing, which is a different
# question from whether somebody asked for it.
ALLOWED = re.compile(r"\bval (\w+)Allowed\s*:")


def main() -> int:
    if not PLATFORM.is_file() or not SCREENS.is_dir():
        print(f"not found: {PLATFORM} (run me from the repository root)")
        return 2

    permissions = sorted(set(ALLOWED.findall(PLATFORM.read_text())))
    if not permissions:
        print(f"no `somethingAllowed` found in {PLATFORM.name} - has it been renamed?")
        return 2

    screens = {path.name: path.read_text() for path in sorted(SCREENS.glob("*.kt"))}
    texts = {lang: path.read_text() for lang, path in STRINGS.items() if path.is_file()}

    problems = []
    for name in permissions:
        flag = f"platform.{name}Allowed"
        # The switch itself. A permission with no switch is not something
        # somebody can be told is on, so there is nothing to check.
        where = [f for f, text in screens.items() if f"platform.{name}Enabled" in text or f"platform.{name}Contacts" in text]
        if not where:
            continue

        for screen in where:
            text = screens[screen]
            # Asking when it is switched on - `if (it && !platform.xAllowed)` -
            # is not the same as saying so afterwards. The notice is a read of
            # the flag that is not that line.
            notices = [
                line.strip()
                for line in text.splitlines()
                if f"!{flag}" in line and "it &&" not in line
            ]
            if not notices:
                problems.append(
                    f"  {screen} has a {name} switch and never reads `{flag}` except to ask.\n"
                    f"      A switch that is on while the system refuses is how somebody decides\n"
                    f"      the app is broken (#176). Say it on the screen, with a button that\n"
                    f"      asks again, the way the notifications switch does."
                )
                continue

            for suffix in ("blocked", "allow"):
                key = f"{name}_{suffix}"
                if f"Res.string.{key}" not in text:
                    problems.append(
                        f"  {screen} says nothing with `{key}` though it reads `{flag}`.\n"
                        f"      The notice needs words and a button: `{name}_blocked` for what the\n"
                        f"      system is doing, `{name}_allow` for asking again."
                    )
                for lang, body in texts.items():
                    if f'name="{key}"' not in body:
                        problems.append(
                            f"  {key} is missing from strings.xml ({lang}).\n"
                            f"      A notice nobody can read in their own language is not a notice."
                        )

    if problems:
        print("Switches that can be on while the system refuses:\n")
        print("\n".join(problems))
        return 1

    print(f"check-permission-switches: OK ({len(permissions)} permissions, every switch says when it is refused)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
