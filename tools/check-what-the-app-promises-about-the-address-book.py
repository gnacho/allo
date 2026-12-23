#!/usr/bin/env python3
"""
What this app is allowed to promise about the phone's address book.

The refusal screen in the importer used to say, on every phone and in every
state: "It never writes anything back, and the permission is used nowhere
else." Measured with the mirror on and the contacts permission then revoked,
eight rows written by this app were sitting in the phone's address book, unable
to be taken back, while that sentence was on screen (#224).

Both halves were false. The mirror writes - its own setting says so, two
screens away - and READ_CONTACTS is half of MIRROR_PERMISSIONS, because reading
is how the mirror knows what it wrote last time.

A sweeping promise is worth catching because of where it is read: not in a
privacy policy, but at the moment somebody is deciding whether to grant a
permission. So:

  - any string that talks about the address book and denies something is in
    PROMISES with the reason it is true, and
  - the two halves of the honest answer stay behind `addressBookUse`, so that
    going back to one sentence for every phone cannot be done quietly.
  - in Spanish, only a string about the phone's address book says "agenda";
    this app's books are "libretas" (#317), and
  - an empty card names the way out that exists for its own book (#316).

There are no UI tests in composeApp, so this is the net under the screen.
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
STRINGS = sorted((ROOT / "composeApp/src/commonMain/composeResources").glob("values*/strings.xml"))
SCREEN = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/ImportScreen.kt"

# A string is a promise about the address book if it names one and denies
# something. Deliberately a wide net and a short list: a new sweeping sentence
# lands here and has to be answered for, rather than being caught by whether
# somebody thought to add its exact wording to a blacklist.
NAMES_IT = ("address book", "agenda", "phone's contacts", "contactos del móvil", "contacts app", "app de contactos")
DENIES = ("never", "nowhere", "nothing", "no other", "nunca", "ningún", "ningun", "nada", "no se usa")

# The same, wider, for the one string whose wording is ours to choose. A net
# this wide across every string asks for a reason from sentences that are not
# promises at all - measured: three, one of which was called the honest half of
# this very screen here, for saying what had been written "cannot be taken
# back". It was not honest, it was false (#280), and it was written off in a
# comment instead of being measured. Inside a string we control, a false
# positive costs a rewording and nothing else, and it is what catches a
# sweeping promise phrased around the words below.
DENIES_WIDE = DENIES + ("not ", "no longer", "only reads", "tampoco", "no toca", "solo lee")

# Sentences measured false on a device, which no string gets to say however it
# is listed below: the mirror exists, so there is no state of this app in which
# they are true for the whole of it. Left as the words rather than the idea
# because a list that is allowed to be argued with is a list that gets argued
# with.
MEASURED_FALSE = {
    "never writes anything back": "eight rows written by this app were in the address book when this was last on screen (#224)",
    "used nowhere else": "READ_CONTACTS is half of MIRROR_PERMISSIONS: reading is how the mirror knows what it wrote (#224)",
    "nunca escribe nada": "eight rows written by this app were in the address book when this was last on screen (#224)",
    "no se usa en ningún otro sitio": "READ_CONTACTS is half of MIRROR_PERMISSIONS: reading is how the mirror knows what it wrote (#224)",
    "cannot be taken back": "switching the mirror off removes the account and the rows go with it: measured on a device with the permission still revoked, account gone and the address book at 0 rows (#280)",
    "no se puede retirar": "switching the mirror off removes the account and the rows go with it: measured on a device with the permission still revoked, account gone and the address book at 0 rows (#280)",
}

# Strings allowed to deny something only because they are talking about
# importing, which really does only read. Checked rather than trusted, because
# MEASURED_FALSE above can be emptied by whoever wants to say those words
# again, and a gate that only guards its own list of forbidden wordings guards
# the wordings and not the promise (#218, #219). Here the rule has no wording
# in it: in a string about importing, a sentence that denies something has to
# be a sentence about importing. "It never writes anything back" is not, which
# is how a sentence about the importer came to speak for the mirror.
SCOPED_TO_IMPORTING = {"import_refused_hint"}
IMPORTING = ("import", "copy", "copia", "copiar")

PROMISES = {
    "import_refused_hint": (
        "scoped to importing, which really does only read: it is the mirror that writes, "
        "and this sentence no longer speaks for the whole app (#224). Checked, in "
        "SCOPED_TO_IMPORTING"
    ),
    "import_refused_only_read": (
        "true only when `addressBookUse` says ONLY_READ, which is checked below"
    ),
    "mirror_setting_hint": (
        "the setting that does the writing, saying that nothing typed in Contacts comes back"
    ),
    "sync_missing_book": (
        "about an address book on the server, not the one on the phone"
    ),
    "sync_unfinished_book": (
        "about an address book on the server as well: `nothing here was deleted` is about this "
        "app's own copy of the notes and tasks under it, which is what #93 keeps when a listing "
        "cannot be believed (#268). The phone's address book is not involved either way"
    ),
    "sync_doubted_book": (
        "also about an address book on the server: `nothing here was deleted` is about this "
        "app's own copy of it, which is the thing #93 keeps when a listing cannot be believed "
        "(#266). Nothing in it is said about the phone's address book either way"
    ),
}

# The two halves of the honest answer, and the function that chooses between
# them. Each half must be in every language and used once, in that `when`.
HALVES = ("import_refused_only_read", "import_refused_also_writing")
DECIDER = "addressBookUse("

problems = []
found = {}

for path in STRINGS:
    lang = path.parent.name
    text = path.read_text(encoding="utf-8")
    for m in re.finditer(r'<string name="([^"]+)">(.*?)</string>', text, re.S):
        key, value = m.group(1), m.group(2).lower()
        for said, measured in MEASURED_FALSE.items():
            if said in value:
                problems.append(f"`{key}` ({lang}) says \"{said}\", and {measured}")
        if key in SCOPED_TO_IMPORTING:
            # Sentences, and a colon does not end one: "Importing only reads:
            # nothing in Contacts is changed by it" is one promise and says
            # whose promise it is at the front.
            for sentence in re.split(r"(?<=\.)\s+", value):
                denial = next((d for d in DENIES_WIDE if d in sentence), None)
                if denial and not any(i in sentence for i in IMPORTING):
                    problems.append(
                        f"`{key}` ({lang}) denies something in a sentence that is not about "
                        f"importing: \"{sentence.strip()[:70]}\". It is allowed to speak for the "
                        f"importer and not for the app, because the mirror writes (#224)"
                    )
        if any(n in value for n in NAMES_IT) and any(d in value for d in DENIES):
            found.setdefault(key, []).append(lang)

for key, langs in sorted(found.items()):
    reason = PROMISES.get(key)
    if reason is None:
        problems.append(
            f"`{key}` ({', '.join(langs)}) tells somebody what this app does not do to the "
            f"phone's address book. Say why that is true, in PROMISES, or stop saying it: the "
            f"last sweeping one was read while eight rows this app had written sat in there (#224)"
        )
    elif not reason.strip():
        problems.append(f"`{key}` is allowed to promise with an empty reason, which allows anything")

for key in PROMISES:
    if key not in found:
        problems.append(
            f"`{key}` is listed as a promise about the address book and no longer reads like one. "
            f"Drop it from PROMISES, so the list stays a list of things somebody checked"
        )

# The honest answer has two halves and a function that picks one.
screen = SCREEN.read_text(encoding="utf-8") if SCREEN.exists() else ""
if DECIDER not in screen:
    problems.append(
        f"{SCREEN.name} does not ask `addressBookUse`, so the refusal screen is back to one "
        f"sentence for every phone, which is what #224 was"
    )

for half in HALVES:
    uses = screen.count(f"Res.string.{half}")
    if uses != 1:
        problems.append(
            f"`{half}` is used {uses} times in {SCREEN.name} and should be used once, in the "
            f"`when` on `addressBookUse`"
        )
    for path in STRINGS:
        if f'name="{half}"' not in path.read_text(encoding="utf-8"):
            problems.append(f"`{half}` is missing from {path.parent.name}, so one language keeps the old promise")

# Both halves have to be reachable: a `when` that answers the same thing twice
# is a sentence that never changes.
branch = re.search(r"when \(addressBookUse\((.*?)\)\) \{(.*?)\}", screen, re.S)
if branch:
    arms = re.findall(r"AddressBookUse\.(\w+)\s*->\s*Res\.string\.(\w+)", branch.group(2))
    if len({a[1] for a in arms}) != 2:
        problems.append("the two arms of `addressBookUse` show the same string, so the phone makes no difference")
elif DECIDER in screen:
    problems.append("`addressBookUse` is asked but not in a `when` that chooses a string")

# The way out that needs no permission, which is what the writing half of the
# sentence now offers: switch that setting off and what it wrote goes. Measured
# on a device (#280) - account removed, address book at 0 rows, permission
# still revoked. Four links, and any one of them alone turns the sentence into
# the false one it replaced, on a screen that does not say it.
mirror_switch = {
    "canMirrorContacts": "the switch is drawn on any phone that can mirror",
    "platform.mirrorContacts": "its state is the saved setting",
    "MirrorAccount.disable": "switching it off removes the account",
    "removeAccountExplicitly": "and the system takes the rows with it",
}
sync = (ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/OtherScreens.kt").read_text(encoding="utf-8")
activity = (ROOT / "composeApp/src/androidMain/kotlin/club/cloudless/allo/app/MainActivity.kt").read_text(encoding="utf-8")
account_file = ROOT / "composeApp/src/androidMain/kotlin/club/cloudless/allo/app/MirrorAccount.kt"
account = account_file.read_text(encoding="utf-8") if account_file.exists() else ""

# Only the screen that has the switch, not every screen in that file.
screen_body = sync.split("fun SyncScreen", 1)[-1].split("\n@Composable", 1)[0]
at = screen_body.find("Res.string.mirror_setting)")
if at == -1:
    problems.append(
        "`SyncScreen` no longer shows the mirror setting, so the sentence on the refusal screen "
        "offers a way out that is not there (#280)"
    )
else:
    guards = re.findall(r"if \(([^)]*)\) \{", screen_body[:at])
    guard = guards[-1] if guards else ""
    if "canMirrorContacts" not in guard:
        problems.append(
            f"the mirror switch is drawn under `{guard.strip()[:60]}` rather than what the phone "
            f"can do: the refusal screen tells somebody to switch it off (#280)"
        )
    if "mirrorAllowed" in guard or "mirrorAllowed" in screen_body[max(0, at - 400):at]:
        problems.append(
            "the mirror switch is drawn only where the permission is granted, and the one screen "
            "that points at it is the one shown when it is refused: the way out would be hidden "
            "exactly when it is needed (#280)"
        )
    state = re.search(r"var mirror by remember \{ mutableStateOf\((.*?)\) \}", screen_body)
    if not state:
        problems.append("`SyncScreen` no longer keeps the mirror switch's state, so what it shows cannot be checked (#280)")
    elif "mirrorAllowed" in state.group(1) or "platform.mirrorContacts" not in state.group(1):
        problems.append(
            f"the mirror switch reads `{state.group(1)}`: with the permission revoked it would say "
            f"OFF while rows this app wrote sit in the address book, and switching an off switch "
            f"off takes nothing back (#280)"
        )
    setter = activity.split("override var mirrorContacts", 1)[-1].split("\n        override", 1)[0]
    if "MirrorAccount.disable" not in setter:
        problems.append(
            "switching the mirror off no longer removes the account, which is the thing that takes "
            "the written rows away without any permission (#280)"
        )
    if "removeAccountExplicitly" not in account:
        problems.append(
            "`MirrorAccount.disable` no longer removes the account explicitly, so the rows it wrote "
            "stay in the phone's address book - which is what the refusal screen used to say, "
            "wrongly, and would start saying rightly (#280)"
        )

# In Spanish, "agenda" is the phone's own address book and "libreta" is one of
# this app's (#317). The search screen once called this app's books "agendas",
# so "she is in another agenda" pointed at the system Contacts app - the one
# place she was not being offered from - while More, two taps away, called the
# same thing "Libreta". The rule has no list of wordings in it: a Spanish
# string that says "agenda" has to be one about the phone's address book, and
# is named here with the reason.
SAYS_AGENDA = {
    "import_refused_hint": "the importer asking to read the phone's address book",
    "import_refused_only_read": "what the importer does to the phone's address book",
    "import_refused_also_writing": "what the mirror writes into the phone's address book",
    "import_nobody": "the phone's address book being empty",
    "mirror_setting_hint": "the mirror writing into the phone's address book",
    "mirror_blocked": "the phone's address book permission being off",
    "mirror_allow": "asking for the phone's address book permission",
    "contact_empty_hint_import": "the phone's address book being what phones and emails are copied from (#316)",
}
es_strings = ROOT / "composeApp/src/commonMain/composeResources/values-es/strings.xml"
if not es_strings.is_file():
    print(
        "check-what-the-app-promises-about-the-address-book: CANNOT CHECK\n"
        "  - the Spanish strings cannot be read, so which book each one calls an agenda cannot "
        "be told (#317)"
    )
    sys.exit(2)
es_text = es_strings.read_text(encoding="utf-8")
agendas = {
    m.group(1)
    for m in re.finditer(r'<(?:string|plurals) name="([^"]+)">(.*?)</(?:string|plurals)>', es_text, re.S)
    if re.search(r"\bagendas?\b", m.group(2).lower())
}
if not agendas:
    print(
        "check-what-the-app-promises-about-the-address-book: CANNOT CHECK\n"
        "  - no Spanish string says \"agenda\" at all, which is not this app: the importer and the "
        "mirror both have to name the phone's address book (#317)"
    )
    sys.exit(2)
for key in sorted(agendas - set(SAYS_AGENDA)):
    problems.append(
        f"`{key}` (es) says \"agenda\", which in this app is the phone's own address book. If it "
        f"is about one of this app's books, that is a \"libreta\" (#317); if it really is the "
        f"phone's, say so in SAYS_AGENDA"
    )

# Where an empty card sends somebody for phones and emails (#316). The editor
# only renames, so the hint names a way out, and "edit the contact on the web"
# was said about cards kept on this phone, which have no web copy. The screen
# asks `detailsWay`, by the card's own book, and each answer has its sentence.
COMMON = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/Common.kt"
CARD = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/ContactScreen.kt"
common = COMMON.read_text(encoding="utf-8") if COMMON.is_file() else ""
way = re.search(r"fun detailsWay\((?P<args>[^)]*)\)\s*:\s*DetailsWay\s*=\s*when\s*\{(?P<body>.*?)\n\}", common, re.S)
if not way or not CARD.is_file():
    print(
        "check-what-the-app-promises-about-the-address-book: CANNOT CHECK\n"
        "  - `detailsWay` or the contact screen cannot be read, so nothing says which way out an "
        "empty card names (#316)"
    )
    sys.exit(2)
if "LocalBook.isLocal(" not in way.group("body"):
    problems.append(
        "`detailsWay` no longer asks whether the card is kept on this phone, so a local card can "
        "be sent to the web again, where there is no copy of it (#316)"
    )
if "canImport" not in way.group("body"):
    problems.append(
        "`detailsWay` names \"Import from the phone\" without asking whether there is a phone "
        "address book to import from (#316)"
    )
card = re.sub(r"//.*$", "", CARD.read_text(encoding="utf-8"), flags=re.M)
call = re.search(r"when \(detailsWay\((?P<args>[^)]*)\)\)\s*\{(?P<body>.*?)\}", card, re.S)
if not call:
    problems.append(
        "the empty Details tab no longer asks `detailsWay`, so one sentence is said about every "
        "card again - which was \"edit it on the web\" to cards with no web copy (#316)"
    )
else:
    if "c.book" not in call.group("args"):
        problems.append(
            "the empty Details tab asks `detailsWay` about something other than the card's own "
            "book; the card can be in a book that is not open (#316)"
        )
    if "canImportContacts" not in call.group("args"):
        problems.append(
            "the empty Details tab does not tell `detailsWay` whether this platform can import (#316)"
        )
    for answer, key in (
        ("WEB", "contact_empty_hint"),
        ("IMPORT", "contact_empty_hint_import"),
        ("NOWHERE", "contact_empty_hint_nowhere"),
    ):
        if not re.search(rf"DetailsWay\.{answer}\s*->\s*Res\.string\.{key}\b", call.group("body")):
            problems.append(
                f"`DetailsWay.{answer}` is no longer answered with `{key}`, so the sentence under an "
                f"empty card is not the one for where that card lives (#316)"
            )
for path in STRINGS:
    text = path.read_text(encoding="utf-8")
    for key in ("contact_empty_hint", "contact_empty_hint_import", "contact_empty_hint_nowhere"):
        if not re.search(rf'<string name="{key}">', text):
            problems.append(f"`{key}` is missing from {path.parent.name}: a crash on an empty card (#316)")
    said = re.search(r'<string name="contact_empty_hint_import">([^<]*)<', text)
    if said and not re.search(r"import|importar", said.group(1).lower()):
        problems.append(
            f"`contact_empty_hint_import` ({path.parent.name}) no longer names the import, which is "
            f"the one way a phone or an email reaches a local card (#316)"
        )

if problems:
    print("check-what-the-app-promises-about-the-address-book: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    f"check-what-the-app-promises-about-the-address-book: OK "
    f"({len(found)} promises, each with a reason, and both halves of the honest one behind `addressBookUse`; "
    f"{len(agendas)} Spanish strings say agenda, all about the phone's; an empty card names its own way out)"
)
