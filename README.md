# Allo

<p align="center">
  <a href="README.md">English</a> |
  <a href="README.es.md">Español</a>
</p>

Personal CRM in the style of Monica for Android (Kotlin Multiplatform, desktop
for development). It works fully offline and syncs with OpenCloud:

- **Contacts** over CardDAV (Radicale behind OpenCloud).
- **The CRM** (activities, notes, tasks, reminders, important dates,
  relationships, pets, gifts, debts, life events, journal) through the `prm`
  module of [ocapps](https://github.com/gnacho/ocapps), or, on a server that
  does not have it, as files over plain WebDAV.

Every feature works on every server, and all of them work with no server at all.

Website: [allo.cloudless.club](https://allo.cloudless.club) (source in [`web/`](web/)).
An earlier version hid the lot when the module was missing - no history on a
contact, no reminders, no pets - which had it backwards: the notebook is the
app, and the server is where a copy of it is kept.

You connect with a single code (QR or text). The web app generates it at
**Contacts → Settings → Phone app**. The code still begins with `ocrm1:`: the
server writes it, so it is a wire format rather than a name, and renaming it
would only break pairing against servers that already work.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/screenshot-home-en-dark.png">
    <source media="(prefers-color-scheme: light)" srcset="assets/screenshot-home-en-light.png">
    <img alt="Today screen: what is coming up this week and who has gone quiet" src="assets/screenshot-home-en-light.png" width="240">
  </picture>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/screenshot-contact-en-dark.png">
    <source media="(prefers-color-scheme: light)" srcset="assets/screenshot-contact-en-light.png">
    <img alt="Lucía Moreno's card: days without talking, monthly rhythm and history" src="assets/screenshot-contact-en-light.png" width="240">
  </picture>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/screenshot-upcoming-en-dark.png">
    <source media="(prefers-color-scheme: light)" srcset="assets/screenshot-upcoming-en-light.png">
    <img alt="Upcoming: this week's tasks and birthdays" src="assets/screenshot-upcoming-en-light.png" width="240">
  </picture>
</p>
<p align="center"><sub>Taken on an emulator from a made-up backup. They follow your light or dark theme.</sub></p>

## Install

Android 8 or later. The three ways below install the same app signed with the
same key, so you can move from one to another without reinstalling or losing
anything.

- **F-Droid client** (F-Droid, Droid-ify, Neo Store...): add the repository of
  the cloudless.club apps
  `https://fdroid.cloudless.club/repo` with the fingerprint
  `A48781F4D34B36BD22F64093BEFD5AA184047E42388758EFD7167FD224176F4A`,
  or open [this link](fdroidrepos://fdroid.cloudless.club/repo?fingerprint=a48781f4d34b36bd22f64093befd5aa184047e42388758efd7167fd224176f4a)
  on the phone. Updates then arrive with the rest of your apps. Allo is not in
  the main F-Droid catalogue yet (#341): new apps wait six months there.
- **[Obtainium](https://obtainium.imranr.dev/)**: add `https://github.com/gnacho/allo`.
- **APK**: download `allo-X.Y.Z.apk` from
  [the latest release](https://github.com/gnacho/allo/releases/latest). This
  build can check for a newer release itself, when you ask it to.

## Modules

| Module | What it holds |
| --- | --- |
| `shared/…/core` | Pure Kotlin with no dependencies. JSON, connection code, reminder rules, vCard, WebDAV XML, home feed, and **the sync engine**. Compiled and tested. |
| `shared/…/data` | Adapters: SQLDelight (`Ocrm.sq`), Ktor (CardDAV + prm), Keystore for the secret, and `Ocrm`, the single entry point for the screens. |
| `composeApp` | Compose Multiplatform screens (Android and desktop), sync worker, QR scanner (CameraX + ZXing, no Play Services), biometric lock. |

## Sync

Every change is written locally first. The screens never wait on the network.

**Relationship rows (prm).**
1. The phone sends its queue of pending operations (`pending_op`), oldest first.
2. It then reads `GET changes?book=&since=` from its cursor, page by page, and moves the cursor in the same transaction as the rows.

The queue is compacted as it is written:
- an edit to something not yet sent folds into its creation;
- two edits keep the last one;
- creating something and deleting it before syncing sends nothing.

Conflict rules:
- An edit queued on the phone beats a server edit.
- A delete queued on the phone beats a server edit.
- A delete on the server beats everything, and the screen reports it.
- If the server rejects an operation (4xx), it is dropped and the screen reports it. For an edit, the book is re-read so the phone shows what the server has.

A PUT on the server replaces the whole row, so an edit always sends the whole row. Fields the server derives are translated: a task is sent with `completed`.

**Relationship rows without the module (files).**

A server with no `prm` module still has files, so the rows go in one JSON file each, in a hidden folder in the account's own files:

```
.allo/<book>-<hash>/<contact UID>/<kind>-<id>.json
```

A sync is a `PROPFIND Depth: 0` on the book's folder. Servers of this family keep an etag per collection and propagate it upwards, so an unchanged etag means nothing below it moved and a sync with nothing to do is one request; when it has changed, a `Depth: 1` says which contacts' folders moved and only those are opened. `sync-collection` would be the obvious way and is not available: against a files collection the measured answer was `400`.

Three things are worth knowing about it:

- **The folder is a hint; the file is the truth.** A row's book and contact are read from the JSON, never from the path. Servers are free to spell a folder name back differently, and they do - a folder created as `urn%3Auuid%3Aada` is listed as `urn:uuid:ada` - and a phone that did not recognise its own folder would see its rows missing from a listing it had read in full.
- **Push happens before pull**, as with the module. One consequence differs: an edit queued here, of a row another phone deleted, recreates the row, because a PUT to a free path does not fail. The module loses the edit instead. `If-Match` would prevent it and turn every ordinary race between two phones into a refusal.
- **A book keeps the transport it started with.** Installing the module later does not move anything: the two keep their rows in different places, so a freshly installed module is empty, and re-deciding would read that emptiness over a history sitting in the files beside it. A book is moved from one to the other only by hand, under **More → Sync and account**, and never by the app on its own ([#89](https://github.com/gnacho/allo/issues/89)).

Which one a book uses is shown under **More → Sync and account**, as "Where things are kept".

**Contacts (CardDAV).**
- Every write is conditional: `If-Match` with the ETag the phone last saw, or `If-None-Match: *` for new contacts.
- If the server changed the contact in the meantime (412), the phone keeps the server's version and stores its own beside it. The contact screen offers "Use mine" or "Keep the server's". Nothing typed is lost silently.
- Incoming changes use RFC 6578 `sync-collection`. If the server no longer accepts the token, the app lists the whole book again.

Reminders use the server's rules, ported line by line from `recur.go`, so they stay correct offline. `RecurParityTest` checks 1200 cases generated by the Go code itself.

## Security

- The token is an OpenCloud *app token*: labelled, expiring after 90 days, and revocable from the web.
- On the phone it is encrypted with an AES-GCM key held in the Android Keystore. It is excluded from backups, and so is the database.
- The app refuses `http://` servers except in debug builds, and it never follows redirects, so the `Authorization` header is never resent to another host.
- An `ocrm1:` link only connects when the app is not connected yet; a link cannot swap the account.
- Optional fingerprint or PIN lock. Text shared into the app waits behind it: the share arrives at the same activity as everything else, so there is one lock rather than one per way in.
- `READ_CONTACTS` is asked for only when the importer is started, never at install, and the app carries on without it. It reads the phone's address book and never writes to it; nothing is sent anywhere that the contacts of the book were not already sent to.
- `READ_PHONE_STATE` and `READ_CALL_LOG` are asked for only when "Tell me who is ringing" is switched on, never at install, and the receiver does nothing at all while it is off. Nothing about a call leaves the phone unless you tap to record it, and nothing is recorded for a number that is not already somebody's card, so a stranger's number is never written down. The second permission is not for mining the log: since Android 9 it is what the number in the ringing broadcast is gated on, and only the most recent row is ever read.
- "Disconnect" deletes the token and the local copy. The screen reminds you to revoke the token on the web too.

## Export

"Export everything", under "More", writes everything the app holds as one Markdown file, saved wherever the system picker is pointed - your own backup folder, an SD card, a cloud folder.

The format is deliberately plain, because an export nobody can read without this exact version of this app does not solve the problem it is for:

- One `##` heading per person, in name order, with their phone numbers, emails and organisation as `- Label: value` lines, and the card's own note under "About this person".
- Under each person, one `###` heading per kind - interactions, notes, tasks, reminders, dates, life events, journal entries, relationships, gifts, debts, pets - and one `####` heading per row, most recent first, reading `YYYY-MM-DD · title`.
- Short fields are `- Label: value` lines under the row; the long text of a note, an interaction or a journal entry follows as paragraphs, **exactly as it was written**. Only headings are flattened to one line, because a heading with a newline in it is not a heading.
- Dates are always `YYYY-MM-DD`, so 03/04 cannot be read two ways, and a birthday with no year is written as `MM-DD` rather than invented.
- Rows whose contact is no longer on this phone are written under "Without a person" rather than left out. An export that quietly drops rows is worse than no export, because it will be trusted.

Headings, rather than bullet lists, because a note with two paragraphs in it ends a list and silently reparents everything after it.

## Backup and restore

The export above is for reading. "Make a backup" writes the other kind: one JSON file that this app can put back, and the row under it, "Restore a backup", is what puts it back. Two files rather than one doing both jobs, because a format that has to be readable in ten years cannot also carry etags and a queue of pending uploads without becoming unreadable.

It matters most in the configuration this app allows and most of its rivals do not: no account, no server, nothing synced anywhere. There the phone holds the only copy of your own record of your own relationships.

What goes in: every address book the phone has (not only the one on screen), every entry, and the sync bookkeeping - `href`, `etag`, `remote_id`, the dirty flags and the uploads not yet sent. That last part is the one worth explaining: a phone with an edit it has not uploaded yet is part of what that phone was, and a restore without server identity would re-upload everything the server already has.

What does not: the app token. It lives in the Keystore, is revocable from the web, and belongs to a phone rather than to a backup. A restored phone is paired again, once.

Restoring has one rule above the others: **it can only put things back, never take things away.**

- Entries are matched on their local id, and the newer version wins, so restoring the same file twice changes nothing the second time.
- Cards are matched on their href, and one already here is left exactly as it is: the address book is the live copy and syncs on its own, so the backup is older by definition.
- Nothing is ever deleted, including entries that are here and not in the file. A backup from last month restored onto a phone used since cannot wipe the weeks in between.
- An entry whose person is on no card is restored and counted, not dropped, and shows up under entries without a person. A row dropped from a restore is lost twice.
- Queued deletes are not queued again, because the row they would delete may be alive on this phone.
- An upload is queued only once: not if the same one is already waiting, and not to create a row the server already has. Restoring the same file twice would otherwise upload the same entry twice, which is a duplicate on the server rather than a restore.

Afterwards it says what it did: people and entries added, how many were already here, how many belong to nobody on this phone. A restore that says "done" and nothing else is a restore nobody can check.

The format, so it is not only this version that can read it:

```json
{"allo": 1, "exported_at": 1766200000,
 "contacts": [{"href": "...", "book": "...", "etag": "...", "vcard": "BEGIN:VCARD...", "dirty": false, "new": false, "deleted": false, "conflict": null}],
 "items": [{"local_id": "...", "remote_id": "7", "kind": "activity", "book": "...", "contact": "uid", "updated_at": 1766200000, "data": {}}],
 "pending": [{"op": "create", "local_id": "...", "kind": "note", "book": "...", "contact": "uid", "input": {}}]}
```

`data` is the server's own JSON for that row, unknown fields included. A row whose `kind` this version does not have, or a card with no `vcard`, is dropped rather than failing the whole file: a backup is read by whatever version is installed on the day the phone was lost. A file without the `allo` marker is refused outright, so a mis-tap in the picker cannot restore something that is not a backup.

## Keeping in touch

Each person can be given a rhythm - weekly, monthly, every three months, once a year - and the home screen lists the ones who have gone quiet for longer than their own. Nobody owes their sister and a supplier the same silence, so there is no single number for everybody.

**Nothing is set by default, and that is the point.** The list only ever fills up with people put there on purpose: most of an address book is the plumber, and a list that chases everybody is one you stop reading, which is the failure mode that kills apps of this kind.

Only interactions count as contact. A note is something written down about somebody, not a conversation that happened - filing a link somebody sent you cannot be allowed to reset the clock.

Somebody with a rhythm and nothing logged at all is listed as having nothing registered rather than skipped, because setting a rhythm and watching nothing happen would look broken, and rather than as "0 days ago", because the app does not know when they were last spoken to and a number it invented is how a list like this stops being believed.

It is drawn as well as listed. The ring around somebody's avatar is what is left of their rhythm: it empties as the days go by, and turns orange and whole on the day the home screen starts listing them, which `RhythmTest` holds to be the same day. Dashed means a rhythm with nothing logged, and no ring means no rhythm.

The rhythm is kept on the vCard as `X-ALLO-CADENCE`, which means it needs no server at all: a card in a local-only address book carries it exactly as a synced one does. Clients that do not know the field keep it anyway - this app and the web contacts app both write back the properties they do not understand.

### The weekly catch-up list

The rhythm would be useless if it could only be seen by opening the app: the point of it is the week when nothing is due and the app is not opened at all. So once a week, on a day you choose, one notification says how many people have gone quiet for longer than their own rhythm, and lists them.

**One a week, not one a day, and that is the whole design.** A reminder is late once and then gets dealt with. Somebody past their rhythm is past it again tomorrow, and the day after, until a conversation is logged - so announcing it the way reminders are announced would be the same notification every morning about the same person. That is how notifications get switched off for good, and switching them off would take the reminders down too.

Three rules follow from that:

- On the chosen day, once, with no action buttons. There is nothing to tick off: the only thing that takes somebody off the list is having spoken to them, so a button could only lie about what it did.
- Never within four days of the last one, whatever the chosen day says. Without it, changing the day from Sunday to Monday would send a second digest the next morning.
- But if a whole week has gone by without one - the phone was off, the app was not running - it is sent anyway. A weekly digest that silently skips weeks is worse than a late one.

Nothing is sent on a week when everybody is up to date. A weekly "all caught up" is a notification you can do nothing with, and the way the useful ones stop being read.

### On the home screen

A widget, **Today**, puts the home screen of the app on the phone's: what is coming up this week - reminders, dates, birthdays, tasks - and who has gone quiet for longer than their rhythm. It is the same list the app shows, worked out by the same code, so the two cannot disagree; when there is not room for all of it, the rows are shared out so that a busy week does not push every person off, and a last line says how many more are in the app.

It is read-only, for the reason the digest has no buttons, and tapping it opens the app. It is redrawn after every change, after a sync that brought something, and once a day after midnight, when "tomorrow" becomes "today".

**While the app is locked, the widget says so and nothing else** - not names, and not a count. A widget can be seen by anybody holding the phone, often without unlocking it, and "three people you have not called" is already something about somebody's life.

## Sharing into it

Anything that shares plain text - a browser, a messaging app, a notes app - offers Allo as a destination. The text arrives on a screen that asks who it is about, with a search box over the address book and the people most recently opened at the top, and the form it opens is the ordinary one, so the text can be edited before it is kept.

It is filed as a **note** by default rather than as an interaction, and that is a deliberate choice rather than an oversight. An interaction says "we were in contact on this date", and that is what the recall features count: the point of the staleness figures is to answer "you have not spoken in five months". Filing a link somebody sent as an interaction invents contact that did not happen. The interaction is one tap away for the case where the share really is the record of a conversation.

A subject is used as the title when the sharing app sends one, and dropped from the body when it was sent twice, which is what a page shared from a browser usually looks like. A share with no subject becomes a note with no title, shown by its first line - except as an interaction, which keeps its title in a field of its own and so gives up the first line to it.

Images are out of scope: there is nowhere to keep an attachment yet.

## In the phone's own contacts

Switched off until asked for, under Sync and account: **Show these people in the phone's contacts**. With it on, the app's people are written into the address book under an Allo account, so they turn up in the Contacts app, in the dialer, and in anything else that reads contacts - which is where somebody actually looks somebody up.

One direction. Nothing typed in the Contacts app comes back here. A mirror that wrote both ways needs a rule for the case where both sides changed since the last sync, and a wrong rule there is visible to every app on the phone; the importer under "More" remains the way to bring people in, once, on request.

Three things are worth knowing about how it behaves:

- **The rows belong to an account, and switching the mirror off removes the account.** The system takes its contacts with it, which means undoing the mirror is not this app's code running correctly - it happens even if the app has been uninstalled in the meantime.
- **Nothing is rewritten unless the address book would show something different.** Each card carries a fingerprint of the parts that reach the address book, so a new note, a reminder or a rhythm does not touch the contact. Rewriting is not free: it moves the contact's last-updated stamp, which tells every other app that somebody changed when nobody did.
- **People removed in the app leave the address book too.** A mirror that only ever adds is how a dialer fills up with people who were deleted months ago.

Everything written is keyed by the card's UID, so renaming somebody is a rename rather than a new person plus an orphan.

## Two cards for one person

Under More, **Find duplicates** lists pairs of cards in the open book that share a phone number or an email (a number written two ways counts as one). Never by name alone: two people with the same name are normal. Nothing is merged on its own. Tapping a pair asks which card stays, and says what it gains, how many entries move to it and that the other card will be deleted.

The merge is one step. The card that stays gets every number, email, address, website and unknown field of the other one, keeping its own name, birthday and rhythm where it has them, and both notes when they differ. Every entry about the other card moves to it, people mentioned in activities, life events and journal entries are rewritten, and a relationship between the two is removed. What reaches the server is ordinary sync: an edited card, a deleted card, and for each moved entry a delete of the old one and a create of the new one, so both the module and the files over WebDAV take it as they take anything else.

Three limits, on purpose:

- **One book.** Two cards in two books are a move between books as well as a merge, and that is not offered.
- **Not over pending changes.** If the card that goes, or an entry about it, has a change still waiting to be sent or refused by the server, or either card was changed in two places, the merge is refused until that is synced or decided.
- **No undo.** A moved entry is a new entry, so a snooze set on it before the merge does not follow it.

## Requirements on the server

- opencloud-contacts with the mobile-link patch (it generates the code). This is the one requirement: it is what writes the pairing code.
- Nothing else. With ocapps and its change-log patch (`006_changes.sql`, `GET changes`) the rows go in the module; without it they go in files over WebDAV, and every feature works either way.
- With no account at all, everything works and stays on the phone.

## Building

Needs JDK 17 and the Android SDK with platform `android-36`. Point Gradle at the
SDK with a `local.properties` file (`sdk.dir=/path/to/Android/Sdk`).

```sh
./gradlew :composeApp:assembleGithubDebug     # APK
./gradlew :composeApp:assembleGithubRelease   # minified APK, the one attached to GitHub Releases
./gradlew :composeApp:assembleFdroidRelease   # minified APK without the updater, what F-Droid builds
./gradlew :composeApp:run                     # desktop window, for working on the screens
./gradlew :shared:desktopTest                 # core tests
```

Debug builds accept `http://` to test against a local server.

The Android app comes in two flavours that differ in one thing. `github` can
check GitHub for a newer release and install it; `fdroid` cannot, and has
neither the `REQUEST_INSTALL_PACKAGES` permission nor the code, because an
F-Droid client updates it. The `fdroid` release, signed with the same key as
the GitHub one, is what the self-hosted repository serves; publishing it is
done from [gnacho/cloudless-fdroid](https://github.com/gnacho/cloudless-fdroid), the repository of all the cloudless.club apps. The release APK is
`composeApp/build/outputs/apk/github/release/composeApp-github-release.apk`;
it was `composeApp/build/outputs/apk/release/composeApp-release.apk` before
the flavours, and the asset can still be uploaded under that name. F-Droid
notes are in [docs/fdroid](docs/fdroid/README.md).

Without Gradle, the core is tested with only the Kotlin compiler and JUnit 4:

```sh
KOTLINC_HOME=… JUNIT_JAR=… HAMCREST_JAR=… tools/test-core-standalone.sh
```

### Changing the database

A schema change is the one change that cannot be caught by testing the thing
you just built: a fresh install is always fine, and only the phones that
already have the app break. So the schema lives in two places that the build
keeps in agreement.

1. Edit the `CREATE` statements in `shared/src/commonMain/sqldelight/club/cloudless/allo/db/Ocrm.sq`.
   That is what a fresh install gets, and where the generated types come from.
2. Add the next numbered file in `shared/src/commonMain/sqldelight/migrations/`
   (`1.sqm`, `2.sqm`, …) with the `ALTER`/`CREATE` that walks an existing
   database to the same place. Never edit a migration that has been released:
   it has already run on other people's phones, and only a new one reaches them.
3. Freeze the new schema: `./gradlew :shared:generateCommonMainOcrmDatabaseSchema`,
   which writes `shared/src/commonMain/sqldelight/databases/<version>.db`.

`./gradlew :shared:verifySqlDelightMigration` fails if steps 1 and 2 disagree,
and runs as part of `check` and in CI. `MigrationTest` starts from the oldest
frozen `.db`, migrates it all the way up and reads a row back, which is what
catches a released migration being edited after the fact.

## Status

- **Builds:** core, `data/`, the Android app (debug and minified release) and the
  desktop target all compile. Core tests: 34 passing, including server parity.
- **Not run on a device yet.** Compiling is not the same as working: nothing here
  has been exercised against a real OpenCloud server from a phone.

## License

[AGPL-3.0-or-later](LICENSE).

The screens and the website are set in [Onest](https://github.com/googlefonts/onest), which is under
the [SIL Open Font License](licenses/Onest-OFL.txt).
