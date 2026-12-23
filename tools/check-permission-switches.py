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
ANDROID = pathlib.Path("composeApp/src/androidMain/kotlin/club/cloudless/allo/app/MainActivity.kt")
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
        # The switch itself, which is the screen that *sets* the setting. A
        # permission with no switch is not something somebody can be told is
        # on, so there is nothing to check.
        #
        # Setting and not merely naming: the refusal screen in the importer
        # reads `platform.mirrorContacts` to say, truthfully, that the mirror
        # is writing to the address book this app has just been refused (#224).
        # Reading it was enough to be asked here for a notice about a switch
        # that screen does not have, and it already says the same thing in its
        # own words, with the same button.
        where = [
            f for f, text in screens.items()
            if re.search(rf"platform\.{name}(?:Enabled|Contacts)\s*=[^=]", text)
        ]
        if not where:
            continue

        for screen in where:
            text = screens[screen]
            # Asking when it is switched on - `if (it && !platform.xAllowed)` -
            # is not the same as saying so afterwards. The notice is a read of
            # the flag that is not that line, whether it reads it in the `if`
            # or through a `remember` keyed on the epoch (#178).
            notices = [
                line.strip()
                for line in text.splitlines()
                if flag in line and "it &&" not in line
            ]
            if not notices:
                problems.append(
                    f"  {screen} has a {name} switch and never reads `{flag}` except to ask.\n"
                    f"      A switch that is on while the system refuses is how somebody decides\n"
                    f"      the app is broken (#176). Say it on the screen, with a button that\n"
                    f"      asks again, the way the notifications switch does."
                )
                continue

            # And the notice has to be shown *because* of it. Found by the
            # breakage battery: with the read moved into a `remember`, turning
            # the condition into `if (false)` left the notice in the file,
            # unreachable, and this check said nothing. A dead notice is a
            # missing notice.
            shown = re.compile(r"if \(.*!(?:platform\.)?" + name + r"Allowed")
            conditions = [line for line in text.splitlines() if "it &&" not in line]
            if not any(shown.search(line) for line in conditions):
                problems.append(
                    f"  {screen} has the words for {name} and never shows them.\n"
                    f"      The notice has to be behind `if (… !{name}Allowed)`. A condition that\n"
                    f"      cannot be true leaves the strings in the file and nothing on screen."
                )
                continue

            # A notice that cannot notice is half a notice: granting the
            # permission touches nothing a screen holds, so a screen that
            # never reads the epoch goes on saying the system is refusing
            # after it has stopped - including right after the notice's own
            # button did the asking (#178).
            if "platform.permissionEpoch" not in text:
                problems.append(
                    f"  {screen} tells somebody about {name} and never reads `platform.permissionEpoch`.\n"
                    f"      Nothing about a permission being granted touches state this screen\n"
                    f"      holds, so the notice would stay up until somebody left and came back."
                )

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

    # The other half of the epoch, which no screen can check: a counter that
    # never moves is read on every composition and answers the same thing
    # forever, which looks exactly like the bug it was written to fix.
    if ANDROID.is_file():
        android = ANDROID.read_text()
        m = re.search(r"override val permissionEpoch[^=]*=\s*(\w+)", android)
        if not m:
            problems.append(
                f"  {ANDROID.name} does not answer `permissionEpoch`.\n"
                f"      Without it every screen asks a question that is answered `0` forever,\n"
                f"      and a notice about a permission never goes away (#178)."
            )
        elif f"{m.group(1)}++" not in android:
            problems.append(
                f"  {ANDROID.name} answers `permissionEpoch` with `{m.group(1)}`, which nothing bumps.\n"
                f"      A counter that never moves is the same as no counter: the screens would\n"
                f"      go on saying the system is refusing after it stopped (#178)."
            )

    # The fourth switch, which has no `lockAllowed` to find: the app lock is
    # the phone's own lock borrowed, so what the system can refuse is being
    # asked at all. Measured (#284): PIN set, lock switched on, PIN removed,
    # and the app opened on a single `Unlock` button that could never succeed
    # - the prompt errored and only `onAuthenticationSucceeded` was listening,
    # while the switch to turn the lock off was behind `canLock` and gone from
    # the settings screen. Clearing the app's data was the only way back in.
    if ANDROID.is_file():
        android = ANDROID.read_text()
        if "BiometricPrompt(" in android:
            if "onAuthenticationError" not in android:
                problems.append(
                    f"  {ANDROID.name} asks for the lock without listening for the refusal.\n"
                    f"      A phone with no credential left answers the prompt with an error. With\n"
                    f"      nothing listening the app stays shut behind a button that cannot succeed,\n"
                    f"      in front of everything somebody wrote and has not uploaded (#284)."
                )
            elif "Lock.phoneCannotAsk" not in android:
                problems.append(
                    f"  {ANDROID.name} decides for itself which refusals mean the phone cannot ask.\n"
                    f"      That rule is `Lock.phoneCannotAsk`, which is under test: a dismissed prompt\n"
                    f"      and a sensor lockout keep the lock, and only the three codes that mean there\n"
                    f"      is nothing to ask for drop it (#284)."
                )
            if not re.search(r"\blockEnabled\s*=\s*false", android):
                problems.append(
                    f"  {ANDROID.name} never turns the lock off.\n"
                    f"      Opening once is not a way out: the preference is still true on the next\n"
                    f"      launch, and the switch that would clear it is behind `canLock`, which is\n"
                    f"      false in exactly this state (#284)."
                )
            else:
                for lang, body in texts.items():
                    for key in ("lock_dropped", "lock_dropped_title"):
                        if f'name="{key}"' not in body:
                            problems.append(
                                f"  {key} is missing from strings.xml ({lang}).\n"
                                f"      A lock switched off on somebody's behalf without a word is a\n"
                                f"      setting that changed by itself (#284)."
                            )

    if problems:
        print("Switches that can be on while the system refuses:\n")
        print("\n".join(problems))
        return 1

    print(
        f"check-permission-switches: OK ({len(permissions)} permissions, every switch says "
        f"when it is refused and stops saying it when it is not)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
