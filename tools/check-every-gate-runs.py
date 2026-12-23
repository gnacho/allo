#!/usr/bin/env python3
"""A gate that is not named in the workflow runs nowhere.

`ci.yml` names every check one at a time, each with its own `name:` saying
what it is about. That is deliberate - a red run says which promise broke
without anybody opening the log - and it means writing a gate is only half of
adding one. The other half is a line in the workflow, and nothing was checking
that the two halves agreed.

Measured when this was written (#276): `check-no-doc-comment-is-stranded` was
written, broken on purpose five times to see it bite, pushed, and green in CI,
with CI never having run it. 31 files under `tools/`, 30 named in `ci.yml`.

Both directions fail, and the second is the nastier one: a gate deleted from
`tools/` while still named in the workflow fails the whole run with a
file-not-found from a step whose name says it is about the address book, which
is a bad way to find out.

This gate covers itself, which is the point: it is in `tools/`, so it has to be
in the workflow too.
"""

import pathlib
import re
import sys

WORKFLOW = pathlib.Path(".github/workflows/ci.yml")
GATES = pathlib.Path("tools")


def main() -> int:
    if not WORKFLOW.exists():
        print(f"no workflow at {WORKFLOW} (run me from the repository root)")
        return 2

    on_disk = {p.name for p in GATES.glob("check-*.py")}
    if not on_disk:
        print(f"no gates under {GATES}/ (run me from the repository root)")
        return 2

    # Every `tools/check-….py` the workflow mentions, wherever it mentions it:
    # a gate run from a composite step or a shell line still counts as run.
    #
    # A commented-out line does not count, because it does not run - the first
    # version of this counted them, and a gate parked behind a `#` is exactly
    # the thing being looked for. Nor does a name with something after the
    # `.py`: `tools/check-screens-scroll.py.disabled` held the real name inside
    # it and quietly passed, which is how the first version of this gate failed
    # its own second break.
    lines = [
        line for line in WORKFLOW.read_text().split("\n")
        if not line.strip().startswith("#")
    ]
    in_workflow = set(
        re.findall(r"tools/(check-[\w-]+\.py)(?![\w.-])", "\n".join(lines))
    )

    unrun = sorted(on_disk - in_workflow)
    missing = sorted(in_workflow - on_disk)

    if unrun:
        print(
            "Gates that exist and run nowhere. The workflow names every check one\n"
            "at a time, so writing the file is only half of adding a gate:\n"
        )
        for name in unrun:
            print(f"  tools/{name}")
        print(
            "\n  Add a step to .github/workflows/ci.yml with a `name:` saying what the\n"
            "  gate is about - or delete the file, if the answer is that it should not\n"
            "  be run (#276)."
        )

    if missing:
        if unrun:
            print()
        print(
            "Gates the workflow runs that are not here. This fails the whole run with\n"
            "a file-not-found, from a step whose name says it is about something else:\n"
        )
        for name in missing:
            print(f"  tools/{name}")
        print("\n  Remove the step, or put the file back (#276).")

    if unrun or missing:
        return 1

    print(
        f"check-every-gate-runs: OK ({len(on_disk)} gates under tools/, "
        f"all {len(in_workflow)} named in the workflow)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
