#!/usr/bin/env python3
"""The mirror writes the whole card, and notices when it changes (#204).

The setting says it writes these people into the phone's address book so they
turn up in Contacts and in the dialer. Measured with it on: somebody with a
street, a site and a name she goes by arrived in the phone as a name, two
numbers and two addresses, and nothing said the rest had stayed behind. The
street was one this app had read out of the phone's own book in the first
place.

Five things have to hold at once, and each one alone fails silently:

- the card the mirror builds carries everything the app shows about somebody,
- the fingerprint covers it, or a field reaches the phone only on the day the
  card changes for another reason,
- the writer turns it into a row,
- somebody who is in two books is merged rather than written from whichever
  card came back first, which dropped the other one whole (#252),
- and the row count stays exact, because a batch over the provider's five
  hundred operations throws and that failure is swallowed on purpose - a
  guess that is too low loses a whole batch of people quietly.

The field list is read from `Mirror.Card` rather than kept here, so a field
added to it has to be carried through all four.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MIRROR = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Mirror.kt"
WRITER = ROOT / "composeApp/src/androidMain/kotlin/club/cloudless/allo/app/ContactsMirror.kt"
EXPORT = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/Export.kt"

# The row each field becomes in the phone's address book.
AS_A_ROW = {
    "displayName": "CommonDataKinds.StructuredName",
    "given": "CommonDataKinds.StructuredName",
    "family": "CommonDataKinds.StructuredName",
    "phones": "CommonDataKinds.Phone",
    "emails": "CommonDataKinds.Email",
    "birthday": "CommonDataKinds.Event",
    "organization": "CommonDataKinds.Organization",
    "note": "CommonDataKinds.Note",
    "addresses": "CommonDataKinds.StructuredPostal",
    "websites": "CommonDataKinds.Website",
    "nickname": "CommonDataKinds.Nickname",
}
# How the app's own fields are named on a mirrored card, for the one rule that
# compares the two. `cadence` is this app's reason to exist and no address book
# has anywhere to put it; `uid` is the key the row is found again by, and it is
# written as SOURCE_ID rather than as something about a person.
AS_THE_ARCHIVE_CALLS_IT = {"name": "displayName"}
#
# Groups (#337) are not written either, deliberately. The phone keeps a group
# as a row of its own in the account, which the mirror would have to create
# with a title, keep in step when the word changes and remove when nobody is
# left in it - a second thing to write, with its own way of going stale. A
# membership row naming a group that does not exist makes the provider create
# one with no title, which shows in Contacts as a blank label. And leaving them
# out clears nothing the phone had: an update clears only the kinds in
# `MIRRORED`, and a group membership is not one of them.
NOT_IN_AN_ADDRESS_BOOK = {"cadence", "uid", "groups"}

problems = []


def no_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return "\n".join(re.sub(r"//.*$", "", line) for line in text.splitlines())


def fields_of(text, name):
    block = re.search(rf"data class {name}\((.*?)\n    \)", text, re.S)
    return re.findall(r"(?m)^\s*val (\w+):", no_comments(block.group(1))) if block else []


mirror = MIRROR.read_text()
writer = no_comments(WRITER.read_text())
card_fields = fields_of(mirror, "Card")
archive = fields_of(EXPORT.read_text(), "Person")

if not card_fields:
    problems.append("`Mirror.Card` cannot be read (#204)")

# 1. Everything the app says it knows about a person is on the card it writes
#    into the phone, or is listed above as something no address book holds.
for field in archive:
    if field in NOT_IN_AN_ADDRESS_BOOK:
        continue
    wanted = AS_THE_ARCHIVE_CALLS_IT.get(field, field)
    if wanted not in card_fields:
        problems.append(
            f"`{field}` is in the archive and not on the card the mirror builds: the Contacts "
            f"app would show half a person, and nothing says which half (#204)"
        )

# 2. The fingerprint covers every field of the card. This is the quiet one:
#    the mirror only writes when the fingerprint differs, so a field outside it
#    is a field that reaches the phone by accident or not at all.
print_fp = re.search(r"val fingerprint: String\s*\n\s*get\(\) = buildString \{(.*?)\n            \}", mirror, re.S)
if not print_fp:
    problems.append("`Card.fingerprint` cannot be read, and it is what decides whether anything is written (#204)")
else:
    body = no_comments(print_fp.group(1))
    for field in card_fields:
        # The uid is not something about a person that could change: it is how
        # the row is found again at all, written as SOURCE_ID. A card with a
        # different uid is a different row rather than an edited one.
        if field == "uid":
            continue
        if not re.search(rf"\b{field}\b", body):
            problems.append(
                f"`{field}` is not in the fingerprint: the mirror writes only when the "
                f"fingerprint changes, so editing it alone would never reach the phone (#204)"
            )

# 3. And each one is actually written as a row of the kind the address book
#    keeps it in. Two halves, because either alone passes a break: the row of
#    that kind is registered, and `insert` reads the field to fill it.
#
#    Looking for the name of the kind anywhere in the file is not enough - the
#    `withValue` lines inside the block mention it half a dozen times, so
#    pointing the postal loop at an empty list still read as fine. Found by
#    breaking it on purpose, the same way the importer's gate was wrong.
insert = re.search(r"private fun insert\(.*?\n    private fun ", writer, re.S)
if not insert:
    problems.append("`insert` cannot be read, and it is what turns a card into rows (#204)")
else:
    body = insert.group(0)
    for field, kind in AS_A_ROW.items():
        if field not in card_fields:
            continue
        if f"data({kind}.CONTENT_ITEM_TYPE)" not in body:
            problems.append(
                f"nothing writes a `{kind}` row: `{field}` is carried to the writer and dropped "
                f"there, which looks right from everywhere except the phone (#204)"
            )
        elif not re.search(rf"card\.{field}\b", body):
            problems.append(
                f"`insert` never reads `card.{field}`: the row it belongs in may well be written "
                f"from something else, and that field reaches nobody's phone (#204)"
            )

# 4. The row count is exact. It used to be a guess of eight a card, which a
#    card with two addresses and a website passes.
# Up to a blank line or the end of the object, because it may well be the last
# thing in the file - looking for a blank line alone found nothing and read as
# the function being gone.
rows = re.search(r"private fun rows\(card: Mirror\.Card\): Int =((?:.*\n)*?)(?:\n|\})", writer)
if not rows:
    problems.append(
        "`rows` is gone: the batch is cut by it, and the provider throws over five hundred "
        "operations - swallowed here, so a whole batch of people would go missing quietly (#204)"
    )
else:
    counted = rows.group(1)
    for field in card_fields:
        if field in ("uid",):
            continue
        if not re.search(rf"\b{field}\b", counted):
            problems.append(f"`{field}` is not counted in `rows`, so a batch can run past the provider's limit (#204)")

# 5. And the person who is in two books arrives whole (#252). `plan` used to
#    keep the first card of a UID and drop the rest, so the half of her that
#    was written on the other card never reached the phone. Measured: her
#    server card held a name and an email, the card written here held two
#    numbers, two addresses, two sites and a nickname, and the address book
#    got the name and the email - so the dialer could not find her, which is
#    the half of the promise somebody switches this on for.
#
#    The field list is read from `Card` for the same reason as above: a field
#    added to the card and not to the merge is this bug again, one field at a
#    time, and nothing in the Contacts app would say so.
merge = re.search(r"\n    fun merge\((.*?)\n    \}\n", mirror, re.S)
if not merge:
    problems.append(
        "`Mirror.merge` is gone: two cards with one UID are one person in two books, and "
        "keeping the first drops everything the other card holds (#252)"
    )
else:
    body = no_comments(merge.group(1))
    for field in card_fields:
        # Read off the copies, not merely named. `nickname = null` keeps the
        # word `nickname` in the function and passes a plain name search -
        # found by breaking this gate on purpose, twice.
        if field == "uid":
            # The key, the same on every copy by definition.
            if "copies.first().uid" not in body:
                problems.append("`Mirror.merge` does not carry the UID, which is how the row is found again (#252)")
            continue
        if not re.search(rf"\bit\.{field}\b", body):
            problems.append(
                f"`Mirror.merge` never reads `it.{field}` off the copies: somebody in two books "
                f"would reach the address book without it, and the Contacts app shows no sign "
                f"of the card that was dropped (#252)"
            )
    # The importer's comparisons rather than `distinct()`, which compares the
    # text and would put `ada@example.org` and `Ada@example.org` in the
    # Contacts app as two addresses.
    for same in ("sameNumber", "sameEmail", "sameAddress", "sameWebsite"):
        if f"Import::{same}" not in body and f"Import.{same}" not in body:
            problems.append(
                f"`Mirror.merge` does not use `Import.{same}`: the same thing written twice "
                f"in two books becomes two rows in the Contacts app (#252)"
            )

plan = re.search(r"\n    fun plan\((.*?)\n    \}\n", mirror, re.S)
if not plan:
    problems.append("`Mirror.plan` cannot be read, and it is what decides who is written (#204)")
else:
    body = no_comments(plan.group(1))
    if not re.search(r"groupBy \{ it\.uid \}", body) or "merge" not in body:
        problems.append(
            "`Mirror.plan` does not group the cards of a UID and merge them: whichever card "
            "the database happens to return first would win, and the other is dropped whole (#252)"
        )
    if re.search(r"if \(!seen\.add\(c\.uid\)\) continue", body):
        problems.append(
            "`Mirror.plan` is dropping the second card of a UID again: it avoids writing "
            "somebody twice and loses a whole card doing it (#252)"
        )

# 6. An update lands on the raw contact that is already there (#298).
#
#    It used to be folded into the delete batch and inserted again, so every
#    corrected name gave the person a new row with a new id - and everything
#    the *phone* keeps on that row went with it. The Contacts app shows these
#    people as view-only and still offers Add to Favorites and Contact
#    settings, so there is something to lose: measured on a device, somebody
#    starred by hand came back from an edit made in this app with `starred = 0`
#    and a fresh `_id`. The mirror writes the account, the source id and the
#    fingerprint and nothing else, so the star was never ours to reset.
#
#    Comments stripped first. Half the sentences above name the old behaviour,
#    and a substring does not know prose from code - which is how the restore's
#    gate passed a break at first.
apply_fn = re.search(r"fun apply\(context: Context, plan: Mirror\.Plan\): Int \{.*?\n    \}", writer, re.S)
if not apply_fn:
    print(
        "check-mirror-writes-the-whole-card: CANNOT CHECK\n"
        "  - `apply` cannot be read, and it is what decides whether an update rewrites the row "
        "or replaces it (#298)"
    )
    sys.exit(2)
apply_body = no_comments(apply_fn.group(0))

for gone, why in {
    "plan.update.map { it.uid }": (
        "an update is folded into the delete batch again, so the raw contact is thrown away and "
        "rebuilt: a star, a ringtone, a group and the row's own id go with it, and none of that "
        "was ours (#298)"
    ),
    "plan.add + plan.update": (
        "every update inserts a new raw contact again rather than writing onto the one that is "
        "there (#298)"
    ),
}.items():
    if gone in apply_body:
        problems.append(why)

if "rawIds(" not in apply_body:
    problems.append(
        "`apply` never looks up where the mirrored cards already are, so an update has no row to "
        "land on (#298)"
    )
if "newUpdate" not in no_comments(writer):
    problems.append(
        "nothing updates a raw contact: the fingerprint is stamped on it, and an update that only "
        "inserts leaves the old one saying it is still current (#298)"
    )

# And the data rows an update clears cover every kind the writer writes: one
# left out stays behind, which reads on the phone as the old number still
# being on the card.
mirrored = re.search(r"private val MIRRORED = arrayOf\((.*?)\)\n", writer, re.S)
if not mirrored:
    print(
        "check-mirror-writes-the-whole-card: CANNOT CHECK\n"
        "  - `MIRRORED` cannot be read, and it is what an update clears before writing the card "
        "again (#298)"
    )
    sys.exit(2)
if insert:
    # `[\w.]+` and not `\w+`, which was found by breaking this: the kinds are
    # written `data(CommonDataKinds.Nickname.CONTENT_ITEM_TYPE)`, and `\w+`
    # stops at the dot, so the set came back empty and taking a kind out of
    # MIRRORED passed. A gate that finds nothing and says OK is worse than no
    # gate, which is the second time that has turned up in a week.
    written = set(re.findall(r"data\(([\w.]+)\.CONTENT_ITEM_TYPE\)", no_comments(insert.group(0))))
    if not written:
        print(
            "check-mirror-writes-the-whole-card: CANNOT CHECK\n"
            "  - no data rows can be read out of `insert`, so there is nothing here saying what an "
            "update has to clear (#298)"
        )
        sys.exit(2)
    for kind in sorted(written):
        if f"{kind}.CONTENT_ITEM_TYPE" not in mirrored.group(1):
            problems.append(
                f"`{kind}` is written by `insert` and not cleared by an update: the old row stays "
                f"next to the new one, which the Contacts app shows as both (#298)"
            )

if re.search(r"chunked\(BATCH / ROWS_PER_CARD\)", writer):
    problems.append(
        "the batch is cut by a guess of rows a card again: a card now carries addresses, "
        "websites and a nickname, and the guess being low loses the batch in silence (#204)"
    )

if problems:
    print("check-mirror-writes-the-whole-card: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    "check-mirror-writes-the-whole-card: OK (the card carries everything, the fingerprint "
    "covers it, every field is written as a row, two books are merged rather than halved, "
    "the batch is counted rather than guessed, and an update lands on the row that is there)"
)
