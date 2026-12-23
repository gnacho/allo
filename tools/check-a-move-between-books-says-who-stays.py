#!/usr/bin/env python3
"""Moving a book into another one says who it refuses, in the statement (#254).

"Move it to the account" promises that somebody the account already has stays
on the phone: *"%1$d contact stayed on this phone, and everything written about
them stayed with it: the account already has somebody with the same id."* The
count of them is read back off the database afterwards, so the statement is the
only thing that decides it.

It used to decide it by accident. The move was an `UPDATE OR IGNORE`, and the
only unique column of `contact` is `href`, so the collision was seen only when
the card already up there happened to be stored at exactly `<book><uid>.vcf`.
The file name is the server's to choose. Measured on a device against a server
that called it `ada.vcf`: nobody stayed, nothing was reported as skipped, and
the account's book ended up holding `uid-ada` twice - which is not a thing a
CardDAV collection is allowed to hold.

So two things are checked here, and the second is the one that keeps the first
honest:

1. The move names the rows it refuses, with the destination's uids.
2. `uid` is still not unique anywhere. If a unique index on it ever appears,
   `OR IGNORE` really would be enough and this file should be deleted rather
   than left saying something that stopped being true.

Not a test because the test suite can only ask the statement what it does, and
what went wrong here was *why* it did it: the right answer for the wrong reason
passes every test until somebody's server names a file differently.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SQ = ROOT / "shared/src/commonMain/sqldelight/club/cloudless/allo/db/Ocrm.sq"

problems = []
sql = SQ.read_text(encoding="utf-8")


def statement(name: str) -> str:
    """The body of a named query, comments taken out."""
    m = re.search(rf"^{name}:\n(.*?;)\s*$", sql, re.S | re.M)
    if not m:
        return ""
    return "\n".join(l for l in m.group(1).splitlines() if not l.strip().startswith("--"))


# -- 1. The move says who stays ------------------------------------------

move = statement("moveLocalContacts")
if not move:
    problems.append(
        "moveLocalContacts is not in Ocrm.sq any more. If the move was renamed, "
        "rename it here too; if it was dropped, delete this file with it."
    )
else:
    flat = " ".join(move.split())
    # The destination's uids, read from the destination. `NOT IN` or `NOT
    # EXISTS` both say it; what is not allowed is nothing saying it.
    refuses = re.search(
        r"uid\s+NOT\s+IN\s*\(\s*SELECT\s+uid\s+FROM\s+contact\s+WHERE\s+book\s*=\s*:book", flat, re.I
    ) or re.search(r"NOT\s+EXISTS\s*\(\s*SELECT[^)]*FROM\s+contact[^)]*uid", flat, re.I)
    if not refuses:
        problems.append(
            "moveLocalContacts does not say which rows it refuses. A uid the "
            "destination already holds has to be named in the WHERE clause:\n"
            "    AND uid NOT IN (SELECT uid FROM contact WHERE book = :book AND deleted = 0)\n"
            "`UPDATE OR IGNORE` is not that condition: it only fires when the "
            "href collides, which is up to how the server names its files (#254)."
        )
    elif not re.search(r"deleted\s*=\s*0", flat, re.I):
        problems.append(
            "moveLocalContacts refuses a uid the destination holds, including "
            "the ones it has deleted. A tombstone waiting to be sent is not "
            "somebody the account has, so it is not a reason to leave her on "
            "the phone: add `AND deleted = 0` to the subquery (#254)."
        )

# -- 2. The reason the condition is needed -------------------------------

# `sqlite_autoindex` on href is the primary key and is not written down here.
unique_uid = [
    l.strip()
    for l in sql.splitlines()
    if re.search(r"CREATE\s+UNIQUE\s+INDEX", l, re.I) and re.search(r"\buid\b", l)
]
if unique_uid:
    problems.append(
        "There is a unique index covering `contact(uid)` now:\n    "
        + "\n    ".join(unique_uid)
        + "\nWhich is a better answer than the condition in moveLocalContacts: "
        "the database refuses the duplicate wherever it comes from, not only in "
        "the move. Keep the index, simplify the statement, and delete this file - "
        "it exists to say that nothing was enforcing this (#254)."
    )

if problems:
    print("Moving a book into another one has to say who stays behind:\n")
    for p in problems:
        print(f"  - {p}\n")
    sys.exit(1)
print("ok: the move refuses a uid the destination already holds, and says so")
