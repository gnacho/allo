#!/usr/bin/env python3
"""
A person in two books goes into the document with both cards' fields (#238).

The readable file lists somebody once, which is right: the same card can be in
two books - adopted into an account, shared into one, imported from the phone
while the server holds its own copy. It used to do that with `distinctBy`,
which keeps the first card and drops the other one whole. Measured on a device:

    local:default/     EMAIL ada@example.org, TEL +34600111222,
                       EMAIL ada@example.com, ADR Calle Mayor 3 Teruel,
                       ADR Plaza del Torico 7, TEL;WORK +34 900 112 233,
                       URL https://ada.example.org, URL https://ada.phone.example,
                       NICKNAME La Condesa
    /carddav/u/work/   EMAIL ada@example.org

    exportado          ## Ada Lovelace

                       - Email: ada@example.org

Nothing in the file said so: the counts under `Contents` add up either way.
And since #164 that file is the archive, so it was the copy somebody keeps
that had the fields missing.

What this checks, and the first one is the point:

  - every field of `Export.Person` is named in `Export.merge`. A field added
    to the card and not to the merge is this bug again, one field at a time,
    and it would be found the same way: by somebody reading an archive years
    later and noticing something is not in it;
  - `everything()` groups rather than keeping the first card;
  - lists are merged with the importer's comparisons rather than `distinct()`,
    which would print `ada@example.org` and `Ada@example.org` as two addresses;
  - the backup is *not* merged. It carries the cards as they are, or restoring
    would collapse two books into one.
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
EXPORT = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Export.kt"
OCRM = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/data/Ocrm.kt"

problems = []

export = EXPORT.read_text(encoding="utf-8")

# The card, read out of the source. This is the list that grows.
person = re.search(r"data class Person\((.*?)\n    \)", export, re.S)
if not person:
    problems.append("`Export.Person` is not where this gate can read it, so the list of fields below is unchecked")
    fields = []
else:
    fields = re.findall(r"\n        val (\w+):", person.group(1))
    if len(fields) < 5:
        problems.append(f"only {len(fields)} fields found on `Export.Person`, which cannot be right")

merge = re.search(r"\n    fun merge\((.*?)\n    \}\n", export, re.S)
if not merge:
    problems.append(
        "`Export.merge` is gone. Without it the document keeps one of a person's cards and drops the other "
        "whole, which is what #238 was"
    )
    body = ""
else:
    # Without its comments: this very file explains which fields are merged and
    # why, so a field named only in a comment - or in a comment saying it is
    # deliberately dropped - would answer for itself.
    body = re.sub(r"//.*", "", merge.group(1))
    body = re.sub(r"/\*.*?\*/", "", body, flags=re.S)

for field in fields:
    # `uid` is the thing being grouped by, so it is named by definition; it is
    # checked anyway, because `copies.first().uid` is how it gets there.
    if body and not re.search(rf"\b{field}\b", body):
        problems.append(
            f"`Person.{field}` is never named in `Export.merge`, so for somebody with a card in two books it "
            f"is taken from one card and the other one's is dropped (#238)"
        )

# How the lists are merged. `distinct()` compares the text, and two books
# format the same phone number differently.
if body:
    for field, same in (("phones", "sameNumber"), ("emails", "sameEmail"), ("addresses", "sameAddress"), ("websites", "sameWebsite")):
        if field in [f for f in fields] and f"Import::{same}" not in body and f"Import.{same}" not in body:
            problems.append(
                f"`{field}` is not merged with `Import.{same}`. The importer already answers this question, "
                f"and comparing the text instead prints the same thing twice (#238)"
            )
    if re.search(r"\.distinct\(\)\s*$", body, re.M) and "note" not in body:
        problems.append("a list is merged with `distinct()`, which calls two spellings of one thing two things")

ocrm = OCRM.read_text(encoding="utf-8")

# `everything` - the document - groups. `backup` does not.
everything = re.search(r"\n    fun everything\(\)(.*?)\n    \}\n", ocrm, re.S)
if not everything:
    problems.append("`everything()` is not where this gate can read it, and it is the one place the document's people are gathered")
else:
    whole = everything.group(1)
    if "distinctBy { it.uid }" in whole:
        problems.append(
            "`everything()` keeps one card per person with `distinctBy`, which drops every field only the "
            "other card had. Group and merge (#238)"
        )
    if "Export.merge" not in whole:
        problems.append("`everything()` no longer merges the cards of a person who is in two books (#238)")

backup = re.search(r"\n    fun backup\(([^)]*)\)(.*?)\n    \}\n", ocrm, re.S)
if not backup:
    problems.append("`backup()` is not where this gate can read it")
elif "Export.merge" in backup.group(2):
    problems.append(
        "`backup()` merges the cards. It must not: it carries them as they are, and restoring a merged card "
        "would collapse two books into one (#238)"
    )

if problems:
    print("check-the-readable-file-carries-every-card: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    f"check-the-readable-file-carries-every-card: OK "
    f"({len(fields)} fields of a card, all of them named in the merge; the document groups, the backup does not)"
)
