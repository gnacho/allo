#!/usr/bin/env python3
"""
What this app is allowed to promise about the credential somebody pastes in.

Under the field where the pairing code goes, this app used to say:

    The token only gives access to your contacts and the CRM. You can revoke
    it anytime from the web.

The second sentence is true. The first was not, and it is the one being read
at the moment somebody decides whether to hand a credential to a phone (#230).

What the code carries is an account-wide app password. Read on both sides,
rather than assumed:

  - the web app that mints it documents it as "an account-wide app password",
    and the call that mints it is `POST /auth-app/tokens?expiry=...&label=...`,
    which has no scope to ask for, and
  - `ConnectionCode.basicAuth()` sends it as `Basic base64(user:token)`, which
    is the account's own credential: anything the account can do over WebDAV
    and OCS, that token can do.

Not measured against a live server. A `PROPFIND` on a files endpoint with such
a token turns the argument into a number, and it needs the account #2 is
waiting for.

Unlike the address book promises (#224), this claim needs no function to pick
between two phones: the credential is the same credential in every state of
this app, so the honest sentence is one sentence. What the net has instead is
the code the claim rests on - while the token is still sent as the account's
Basic credential, no string gets to say its reach is limited, and if that ever
stops being how this app authenticates, this gate asks for the new answer to
be measured rather than keeping the old one.

There are no UI tests in composeApp, so this is the net under the screen.
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
STRINGS = sorted((ROOT / "composeApp/src/commonMain/composeResources").glob("values*/strings.xml"))
SCREEN = ROOT / "composeApp/src/commonMain/kotlin/club/cloudless/allo/app/ConnectScreen.kt"
CREDENTIAL = ROOT / "shared/src/commonMain/kotlin/club/cloudless/allo/core/ConnectionCode.kt"

# The note that is read at the moment the credential is handed over.
NOTE = "connect_token_note"

# A string is a claim about the credential if it names one and limits it. A
# wide net and a short list on purpose, the shape #224 settled on: a new
# sweeping sentence lands here and has to be answered for, instead of being
# caught only if somebody thought to add its exact wording to a blacklist.
NAMES_IT = ("token", "app password", "contraseña de aplicación", "credential", "credencial")
# Matched at a word boundary, and only at the front of the word so that
# "limitado" and "limitada" are both caught. Measured, when it was matched
# anywhere: "Ajustes" contains "just", and the string telling somebody how to
# revoke the token was asked to justify a limit it never claimed.
LIMITS = (
    "only", "just", "limited", "nothing else", "no other", "never", "nowhere",
    "solo", "sólo", "limitad", "nada más", "nada mas", "ningún otro", "ningun otro", "nunca",
)
LIMIT_WORDS = re.compile("|".join(r"\b" + re.escape(w) for w in LIMITS))

# The sentence that was on screen, and what it is answered with. Kept as the
# words rather than the idea because a list that can be argued with is a list
# that gets argued with - and the structural rule below holds even if somebody
# empties this one.
MEASURED_FALSE = {
    "only gives access to your contacts": (
        "the mint call carries no scope - `POST /auth-app/tokens?expiry=8760h&label=ocrm-mobile` - "
        "and this client sends it as the account's own Basic credential (#230)"
    ),
    "solo da acceso a tus contactos": (
        "the mint call carries no scope - `POST /auth-app/tokens?expiry=8760h&label=ocrm-mobile` - "
        "and this client sends it as the account's own Basic credential (#230)"
    ),
}

CLAIMS = {
    NOTE: (
        "the `only` is about which phone the token was minted for, not about what it reaches: "
        "the issuer gives it its own label, so revoking it leaves everything else signed in. "
        "What it reaches is said plainly in the same sentence, which is checked below"
    ),
}

# The scope, in the note, in every language. A claim that a credential is
# limited is forbidden below; saying nothing at all about it would pass that
# and still be a step back from the honest version, so the note has to name
# what the token is for.
SAYS_THE_SCOPE = ("whole account", "entire account", "toda tu cuenta", "toda la cuenta")

# How this app authenticates, which is what makes a limited-reach claim false.
# The account's login and the token, as the account's own Basic credential.
ACCOUNT_WIDE = re.compile(r'fun basicAuth\(\)[^\n]*Base64\.encode\("\$user:\$token"')

problems = []
found = {}

for path in STRINGS:
    lang = path.parent.name
    text = path.read_text(encoding="utf-8")
    strings = dict(re.findall(r'<string name="([^"]+)">(.*?)</string>', text, re.S))

    for key, raw in strings.items():
        value = raw.lower()
        for said, answer in MEASURED_FALSE.items():
            if said in value:
                problems.append(f'`{key}` ({lang}) says "{said}", and {answer}')
        if any(n in value for n in NAMES_IT) and LIMIT_WORDS.search(value):
            found.setdefault(key, []).append(lang)

    note = strings.get(NOTE)
    if note is None:
        problems.append(f"`{NOTE}` is missing from {lang}, so one language says nothing about the credential")
    elif not any(s in note.lower() for s in SAYS_THE_SCOPE):
        problems.append(
            f"`{NOTE}` ({lang}) no longer says what the token reaches. It is an app password for "
            f"the whole account, and this is the sentence somebody reads while deciding to paste "
            f"it (#230)"
        )

for key, langs in sorted(found.items()):
    reason = CLAIMS.get(key)
    if reason is None:
        problems.append(
            f"`{key}` ({', '.join(langs)}) tells somebody the credential is limited in some way. "
            f"Say why that is true, in CLAIMS, or stop saying it: the last sweeping one called an "
            f"account-wide app password contacts-only, under the field where it is pasted (#230)"
        )
    elif not reason.strip():
        problems.append(f"`{key}` is allowed to claim with an empty reason, which allows anything")

for key in CLAIMS:
    if key not in found:
        problems.append(
            f"`{key}` is listed in CLAIMS and no longer reads like a claim about the credential. "
            f"Drop it, so the list stays a list of things somebody checked"
        )

# The note is only worth anything where it is read.
screen = SCREEN.read_text(encoding="utf-8") if SCREEN.exists() else ""
if f"Res.string.{NOTE}" not in screen:
    problems.append(
        f"{SCREEN.name} does not show `{NOTE}`, so what the credential reaches is not said where "
        f"it is handed over"
    )

# And the rule with no wording in it: while the token is the account's own
# Basic credential, there is nothing it does not reach.
code = CREDENTIAL.read_text(encoding="utf-8") if CREDENTIAL.exists() else ""
if not ACCOUNT_WIDE.search(code):
    problems.append(
        f"{CREDENTIAL.name} no longer sends the token as the account's own Basic credential, which "
        f"is the reason every claim above is written the way it is. Measure what the new credential "
        f"reaches and say so here, rather than leaving an answer that was true of the old one (#230)"
    )

if problems:
    print("check-what-the-app-promises-about-the-credential: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

print(
    f"check-what-the-app-promises-about-the-credential: OK "
    f"({len(found)} claim(s) with a reason, the scope named in {len(STRINGS)} languages, "
    f"and the token still the account's own Basic credential)"
)
