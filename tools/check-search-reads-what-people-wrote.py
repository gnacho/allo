#!/usr/bin/env python3
"""The search box reads what somebody wrote, not the whole card (#190).

The box says "Search people, phones, emails…" and used to match the raw vCard
text, which includes every line the format needs. Measured over a real
database: `3.0` returned every contact, because `VERSION:3.0` is in every card
ever written, and four characters of a generated UUID returned the person
holding it.

Tests cover the behaviour. This covers the shape, because the clause is one
word away from coming back: `search_text` and `vcard` are both columns of the
same table, both hold text, and swapping one for the other in a query compiles,
passes a casual read, and reintroduces the bug for everybody whose card has a
photo in it.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SQ = ROOT / "shared/src/commonMain/sqldelight/club/cloudless/allo/db/Ocrm.sq"
VCARD = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/VCard.kt"
STORE = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/data/SqlStore.kt"
OCRM = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/data/Ocrm.kt"

problems = []


def no_sql_comments(text):
    return "\n".join(re.sub(r"--.*$", "", line) for line in text.splitlines())


def no_kotlin_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return "\n".join(re.sub(r"//.*$", "", line) for line in text.splitlines())


sq = no_sql_comments(SQ.read_text())

# 1. No query matches a typed string against the raw card. The column exists so
#    that an email still finds somebody; reading `vcard` is the bug itself.
statements = re.split(r"(?m)^(?=\w[\w]*:$)", sq)
for st in statements:
    name = (re.match(r"(?m)^(\w+):$", st) or [None, None])[1]
    if not name:
        continue
    body = st[st.index("\n"):] if "\n" in st else ""
    if "LIKE" not in body.upper():
        continue
    if re.search(r"\bvcard\b", body):
        problems.append(
            f"`{name}` matches text against the `vcard` column, which holds UID, VERSION, "
            "PRODID, REV and a base64 PHOTO as well as what somebody wrote - "
            "`search_text` is the same text with those left out (#190)"
        )

# 2. And the search is over the column that exists for it, rather than having
#    quietly fallen back to the name alone, which would be a different bug
#    wearing the same green tests.
#
#    Each clause on its own, not "the words appear somewhere in the statement":
#    the typed text and the typed digits are matched by two separate clauses,
#    and a break that pointed the first one at `name` while the second kept
#    reading the column passed a check written that way.
search = next((s for s in statements if s.startswith("searchContacts:")), "")
if not re.search(r"search_text\s+LIKE\s+'%'\s*\|\|\s*:q", search):
    problems.append(
        "`searchContacts` does not match the typed text against `search_text`: an email or a "
        "street address has to find somebody, which is what the raw card used to be read for (#190)"
    )
digits = re.search(r":digits <> ''(.*?)(?=\n\s*(?:OR|AND|ORDER|;))", search, re.S)
if not digits:
    problems.append("the phone-number clause is gone from `searchContacts` (#184, #190)")
elif "search_text" not in digits.group(1):
    problems.append(
        "the phone-number clause does not read `search_text`: it takes the separators out of "
        "both sides, so a UUID becomes one long number and eight digits of it answer a phone "
        "search (#190)"
    )

# 3. Somebody has to work the column out on write, or it stays empty and the
#    search silently narrows to the name.
store = no_kotlin_comments(STORE.read_text())
if not re.search(r"\bcard\.searchable\b", store):
    problems.append(
        "`SqlStore.upsertContact` does not fill `search_text` from `VCard.searchable`: "
        "an empty column means the search box finds people by name and nothing else (#190)"
    )
if not re.search(r"fun fillSearchText\s*\(", store):
    problems.append("`SqlStore.fillSearchText` is gone: the cards already on the phone would never be filled in (#190)")

# 4. And it has to run for the cards written before the column existed. A
#    commented-out call is the exact shape this would rot into.
ocrm = no_kotlin_comments(OCRM.read_text())
if not re.search(r"\bstore\.fillSearchText\s*\(\s*\)", ocrm):
    problems.append(
        "nothing calls `fillSearchText` on start-up: every card written before this column "
        "existed would stay unsearchable by its email (#190)"
    )

# 5. The decision about which lines are a person's, which is the whole fix.
vcard = VCARD.read_text()
if not re.search(r"val searchable\b", vcard):
    problems.append("`VCard.searchable` is gone (#190)")
else:
    body = vcard[vcard.index("val searchable"):][:400]
    if "PLUMBING" not in body:
        problems.append("`VCard.searchable` no longer leaves out what the format needs (#190)")
    if "isBytes" not in body:
        problems.append(
            "`VCard.searchable` no longer leaves out properties carrying bytes: a base64 photo "
            "is kilobytes that match almost any three characters typed (#190)"
        )
    if re.search(r"it\.name\s*\+|\$\{?it\.name", body):
        problems.append(
            "`VCard.searchable` includes property names: `EMAIL` and `NICKNAME` would be "
            "search terms that return the whole book (#190)"
        )
    plumbing = re.search(r"private val PLUMBING = setOf\((.*?)\)", vcard, re.S)
    if not plumbing:
        problems.append("`PLUMBING` is gone (#190)")
    else:
        listed = set(re.findall(r'"([^"]+)"', plumbing.group(1)))
        # The ones measured as returning somebody they should not. VERSION and
        # PRODID are in every card; UID and REV are per-card and invisible;
        # PHOTO is the kilobytes.
        for needed in ("VERSION", "UID", "PRODID", "REV", "PHOTO", "BEGIN", "END"):
            if needed not in listed:
                problems.append(f"`PLUMBING` no longer leaves out `{needed}`, which nobody searching has ever typed on purpose (#190)")

if problems:
    print("check-search-reads-what-people-wrote: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-search-reads-what-people-wrote: OK (no query reads the raw card, the column is "
    "filled on write and backfilled on start-up, and the format's own lines stay out of it)"
)
