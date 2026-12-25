#!/usr/bin/env python3
"""
Every switch this app has, in the file that claims to bring the phone back.

The hint over `Make a backup` says the file is "one file with everything,
including what has not been uploaded yet, so a new phone can be put back the
way this one is". Measured on a device, a real backup written through the save
dialog by a phone with call watching on:

    claves: ['allo', 'exported_at', 'contacts', 'items', 'pending']
    'settings': False

Every person and every row, and none of the seven switches that decide what the
app does (#232). A phone restored with the reminder off is a phone that stops
reminding, without saying so, which is the failure #188 is about.

A switch is easy to add and easy to forget, and forgetting is silent: the file
is written by one screen, read by another, and nothing fails. So this is the
net, and it has three parts:

  - every mutable setting on `PlatformActions` is either carried in
    `Backup.Settings` or written down here as deliberately not carried, with
    the reason,
  - every field of `Backup.Settings` is in both halves of the file - a field
    the writer puts in and the reader ignores travels nowhere, and
  - the screens still read them on the way out and put them back on the way
    in, through `Backup.restorable`, which is where the rule about permissions
    lives.

The lists below are names, and a list of names can be emptied. What cannot be
emptied is the first rule: it is generated from the interface, so a setting
added to the app and to nothing else fails here until somebody says which it
is.
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PLATFORM = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/Common.kt"
BACKUP = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Backup.kt"
SCREEN = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/OtherScreens.kt"

# Platform setting -> the field of `Backup.Settings` that carries it.
CARRIED = {
    "lockEnabled": "lock",
    "accentName": "accent",
    "notifyEnabled": "notify",
    "notifyHour": "notifyHour",
    "digestWeekday": "digestWeekday",
    "callsEnabled": "calls",
    "mirrorContacts": "mirror",
    "hideScreen": "hideScreen",
}

# Settings the file deliberately does not carry, each with the reason. Empty
# since #232, and able to be filled again only on purpose: a setting that does
# not travel has to be written down here, with why, before it can pass.
#
# What is not here because it is not a setting: what has been snoozed and what
# has already been notified today. Those are about a day, and the day a backup
# is restored is not the day it was written.
NOT_CARRIED: dict[str, str] = {}

problems = []

platform = PLATFORM.read_text(encoding="utf-8")
body = re.search(r"\ninterface PlatformActions \{(.*?)\n\}\n", platform, re.S)
if not body:
    problems.append(f"{PLATFORM.name} no longer declares `interface PlatformActions`, so this gate is reading nothing")
    settings_on_platform: list[str] = []
else:
    # A setting is something somebody can change: `var`. The `val can...` and
    # `val ...Allowed` beside them are the phone answering, not a preference.
    settings_on_platform = re.findall(r"^    var (\w+)", body.group(1), re.M)

for name in settings_on_platform:
    if name in CARRIED and name in NOT_CARRIED:
        problems.append(f"`{name}` is both carried and written off as not carried, so the file is anybody's guess")
    elif name not in CARRIED and name not in NOT_CARRIED:
        problems.append(
            f"`{name}` is a setting of this phone and the backup says nothing about it. Carry it in "
            f"`Backup.Settings`, or write down in NOT_CARRIED why a new phone is still \"the way this "
            f"one is\" without it (#232)"
        )
    elif name in NOT_CARRIED and not NOT_CARRIED[name].strip():
        problems.append(f"`{name}` is excused with an empty reason, which excuses anything")

for name in list(CARRIED) + list(NOT_CARRIED):
    if name not in settings_on_platform:
        problems.append(
            f"`{name}` is listed here and is no longer a setting on `PlatformActions`. Drop it, so these "
            f"lists stay lists of things somebody checked"
        )

backup = BACKUP.read_text(encoding="utf-8")
cls = re.search(r"data class Settings\((.*?)\n    \) \{", backup, re.S)
if not cls:
    problems.append(f"{BACKUP.name} no longer declares `data class Settings`, which is what the file carries")
    fields: list[str] = []
else:
    fields = re.findall(r"^        val (\w+):", cls.group(1), re.M)

for name, field in CARRIED.items():
    if field not in fields:
        problems.append(f"`{name}` is said to be carried as `{field}`, and `Backup.Settings` has no such field")

for field in fields:
    if field not in CARRIED.values():
        problems.append(
            f"`Backup.Settings.{field}` carries something this gate has never heard of. Say which setting "
            f"it is, in CARRIED, so adding a field and reading it from nowhere cannot pass"
        )

# Both halves of the file. A field the writer puts in and the reader skips
# travels nowhere, and nothing fails: the file is written on one screen and
# read on another, days apart, on another phone.
writer = re.search(r"private fun settings\(s: Settings\) = jsonObj\((.*?)\n    \)", backup, re.S)
reader = re.search(r"private fun readSettings\(o: JsonValue\.Obj\?\): Settings \{(.*?)\n    \}", backup, re.S)
if not writer:
    problems.append("the writer of the settings object is gone, so nothing of the phone is in the file")
if not reader:
    problems.append("the reader of the settings object is gone, so what is in the file is never put back")
for field in fields:
    if writer and f"s.{field}" not in writer.group(1):
        problems.append(f"`{field}` is in `Backup.Settings` and the writer does not put it in the file")
    if reader and not re.search(rf"\b{field} = ", reader.group(1)):
        problems.append(f"`{field}` is in the file and the reader does not take it out of it")

# And the screens, which are the only reason any of this moves. No UI tests
# here, so the gate is what says the file is still filled in and emptied.
screen = SCREEN.read_text(encoding="utf-8")
for call, what in (
    ("ocrm.backup(platform.switches(", "the backup is taken without the phone's switches, so the file carries none of them"),
    ("platform.put(content.settings", "the restore never puts the switches back, so the file carries them nowhere"),
    ("Backup.restorable(", "the switches are put back without asking `Backup.restorable`, which is where the rule about permissions lives (#176, #224)"),
):
    if call not in screen:
        problems.append(what)

if problems:
    print("check-the-backup-carries-the-switches: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    f"check-the-backup-carries-the-switches: OK "
    f"({len(settings_on_platform)} settings on the phone, {len(CARRIED)} carried, "
    f"{len(NOT_CARRIED)} written off, each field in both halves of the file)"
)
