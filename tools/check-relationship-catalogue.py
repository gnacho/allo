#!/usr/bin/env python3
"""Fails if the phone's relationship catalogue has drifted from the server's.

`core/Relationships.kt` is a copy of `internal/prm/store/reltypes.go`, and the
copy is deliberate: the phone writes offline and the module refuses a slug it
does not know, so it cannot ask first and then write. What is not deliberate is
the two disagreeing. A slug added over there cannot be recorded from here at
all; an inverse changed over there makes this app show the far end of a
relationship as the wrong kind of relative, silently, because `flip()` is
computed here.

That is a drift between two repositories, so it is checked where the two can be
compared - here, before a merge - rather than by having the phone trust a table
it was handed at runtime. Reading it from the server is the thing this check
exists to avoid: the catalogue decides what a relationship *means*, and the one
place the app must not take a stranger's word for is that.

Run from the repository root, no arguments. Needs network: the server's table
is read from the public repository, not from a checkout.
"""

import re
import sys
import urllib.error
import urllib.request

GO = "https://raw.githubusercontent.com/gnacho/ocapps/main/internal/prm/store/reltypes.go"
KT = "shared/src/commonMain/kotlin/club/cloudless/allo/core/Relationships.kt"
STRINGS = (
    "composeApp/src/commonMain/composeResources/values/strings.xml",
    "composeApp/src/commonMain/composeResources/values-es/strings.xml",
)

# The Go table writes the group as a constant and this one as a Kotlin one, so
# the names are mapped rather than compared: what has to match is the value.
GROUPS = {
    "GroupFamily": "family",
    "GroupRomantic": "romantic",
    "GroupFriendship": "friendship",
    "GroupWork": "work",
    "GroupOther": "other",
}


def server():
    """The catalogue as `{slug: (inverse, group)}`, read from ocapps."""
    try:
        with urllib.request.urlopen(GO, timeout=30) as r:
            src = r.read().decode()
    except (urllib.error.URLError, TimeoutError) as e:
        sys.exit(f"could not read the server's catalogue from {GO}: {e}")
    return {
        slug: (inverse, GROUPS.get(group, group))
        for slug, inverse, group in re.findall(
            r'\{Slug:\s*"([^"]+)",\s*Inverse:\s*"([^"]+)",\s*Group:\s*(\w+)\}', src
        )
    }


def phone():
    """The same, read from this repository."""
    with open(KT) as f:
        src = f.read()
    return {
        slug: (inverse, group.lower())
        for slug, inverse, group in re.findall(
            r'Type\("([^"]+)",\s*"([^"]+)",\s*(\w+)\)', src
        )
    }


def unnamed(slugs):
    """Catalogue slugs with no `rel_<slug>` string in a language file.

    `relationshipLabel()` falls back to the raw slug, which is the right answer
    for a type written by a newer server - readable and deletable beats blank.
    It is the wrong answer for a type this build does ship, where it means the
    picker offers `ex_spouse` in the middle of a list of words.
    """
    out = []
    for path in STRINGS:
        with open(path) as f:
            named = set(re.findall(r'<string name="rel_(\w+)"', f.read()))
        for slug in sorted(slugs - named):
            out.append(f"  {slug}: no rel_{slug} in {path}")
    return out


def main():
    theirs, ours = server(), phone()
    # An empty side means a table was rewritten into a shape these patterns do
    # not match, which would otherwise pass as "no differences found".
    if len(theirs) < 20 or len(ours) < 20:
        sys.exit(
            f"a catalogue came back too small to be the catalogue: "
            f"server {len(theirs)} entries, phone {len(ours)}. "
            f"If either table was rewritten, this script needs rewriting with it."
        )

    drift = []
    for slug in sorted(set(theirs) | set(ours)):
        if slug not in ours:
            drift.append(
                f"  {slug}: on the server, missing here - cannot be recorded from the phone"
            )
        elif slug not in theirs:
            drift.append(
                f"  {slug}: here, not on the server - a create with it comes back a 400"
            )
        elif theirs[slug] != ours[slug]:
            t, o = theirs[slug], ours[slug]
            drift.append(
                f"  {slug}: server says inverse={t[0]} group={t[1]}, "
                f"this copy says inverse={o[0]} group={o[1]}"
            )

    if drift:
        print(
            "The relationship catalogue has drifted from gnacho/ocapps:",
            *drift,
            "",
            "Copy the server's entries into core/Relationships.kt. A wrong inverse",
            "shows the far end of a relationship as the wrong kind of relative, and",
            "a slug the module does not know comes back a 400 and is dropped.",
            sep="\n",
            file=sys.stderr,
        )
        return 1

    missing = unnamed(set(ours))
    if missing:
        print(
            "Catalogue types this build ships with no word for them:",
            *missing,
            "",
            "relationshipLabel() falls back to the slug, so these would be offered",
            "in the picker as `uncle_aunt` rather than as a relationship.",
            sep="\n",
            file=sys.stderr,
        )
        return 1

    print(f"catalogue in step with the server: {len(theirs)} types, all named in both languages")
    return 0


if __name__ == "__main__":
    sys.exit(main())
