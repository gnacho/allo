#!/usr/bin/env python3
"""A doc comment documents something, or it stops being true where nobody looks.

A KDoc block followed by another KDoc block, with no declaration between them,
is attached to nothing: it is in no generated documentation and no IDE shows
it. In a repository where the reason something exists is kept in the comment
above it, that is not a formatting problem - it is prose that has stopped
being checked by anybody reading the thing it was about.

Measured on `ff4f9b3`, every `.kt` under `*/src`: 16 of them (#274). They were
three kinds, and the second is why this is a gate rather than a tidy-up:

1. A heading written as documentation. `Ports.kt`, `Crm.kt`, `Labels.kt`: a
   block after `package` meant as the file's own heading, which Kotlin reads
   as documentation of whatever comes next - except something else was already
   documenting that.

2. **A block that stayed where it was when a declaration was inserted in front
   of it.** `Backup.kt`: *"What to write, given what is already here"*, with
   the rule the whole of restore is built on - "a restore can only put things
   back, never take things away" - ended up above a one-line `uidOf` helper,
   fifty lines from `plan`, which had no documentation at all. Same shape in
   `MainActivity` (the back stack across a rotation, stranded above `onStop`),
   `ReminderWorker`, `Common`, `Feed`, `Mirror`, `Model` and `Ocrm`.

3. Two answers to the same question, where only the second is read.
   `Feed.Person` carried an older description saying the type was only about
   the attention list, which stopped being true when the birthday moved onto
   it (#98). `Ocrm.overduePeople` had two. `Ports.markItemRejected` had its
   description in one block and its `@param` in another, so the description
   was the one that lost.

The check is deliberately blunt - it does not try to work out which block is
the stranded one, because both answers are wrong: either the prose belongs to
something and should be on it, or it is a heading and should not be a doc
comment. Both are a one-line change, and neither is a judgement call.
"""

import pathlib
import re
import sys

ROOTS = ("shared/src", "composeApp/src")


def stranded(path: pathlib.Path):
    """Every KDoc in [path] whose next non-blank line opens another KDoc."""
    lines = path.read_text().split("\n")
    out = []
    open_at = None
    for i, line in enumerate(lines):
        t = line.strip()
        if open_at is None:
            if t.startswith("/**"):
                open_at = ("doc", i)
            elif t.startswith("/*"):
                open_at = ("plain", i)
            # `/** … */` on one line still strands whatever it was meant for.
            if open_at and "*/" in t[2:]:
                kind, start = open_at
                open_at = None
                if kind == "doc" and _next_opens_a_doc(lines, i):
                    out.append((start + 1, _first_words(lines, start, start + 2)))
        elif "*/" in t:
            kind, start = open_at
            open_at = None
            if kind == "doc" and _next_opens_a_doc(lines, i):
                out.append((start + 1, _first_words(lines, start + 1, start + 3)))
    return out


def _next_opens_a_doc(lines, i: int) -> bool:
    j = i + 1
    while j < len(lines) and not lines[j].strip():
        j += 1
    return j < len(lines) and lines[j].strip().startswith("/**")


def _first_words(lines, start: int, end: int) -> str:
    return " ".join(x.strip(" */") for x in lines[start:end]).strip()[:78]


def main() -> int:
    files = sorted(p for root in ROOTS for p in pathlib.Path(root).glob("**/*.kt"))
    if not files:
        print("no Kotlin sources found (run me from the repository root)")
        return 2

    problems = []
    for p in files:
        for line, words in stranded(p):
            problems.append(f"  {p}:{line}\n      “{words}…”")

    if problems:
        print(
            "Doc comments attached to nothing, which is prose nobody is reading "
            "next to the thing it is about:\n"
        )
        print("\n".join(problems))
        print(
            "\n  Either it belongs to a declaration - put it on that one, which is "
            "usually\n  further down than where it ended up - or it is a heading, and "
            "a heading is\n  `//` or `/* */`, not `/**` (#274)."
        )
        return 1

    print(f"check-no-doc-comment-is-stranded: OK ({len(files)} files, every doc comment on something)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
