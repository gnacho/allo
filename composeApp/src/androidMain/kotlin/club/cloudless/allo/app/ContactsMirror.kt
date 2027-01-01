package club.cloudless.allo.app

import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds
import club.cloudless.allo.core.Mirror

/**
 * Writes the app's people into the phone's own address book, so they turn up
 * in the Contacts app, the dialer, and anywhere else that reads contacts.
 *
 * Every row written belongs to this app's account and nothing else is
 * touched. The deciding - who is new, who changed, who left - is [Mirror] in
 * common code, where it is tested; what is left here is the batch of writes
 * and the awkward parts of the content provider, which are:
 *
 * - `CALLER_IS_SYNCADAPTER`, without which deletes are not deletes. The
 *   provider keeps deleted rows around as tombstones for the sync adapter
 *   that owns them, and only a caller claiming to be that sync adapter
 *   actually removes them. Without the flag the mirror would fill up with
 *   rows marked deleted and never freed.
 * - `SOURCE_ID` for the card's UID and `SYNC1` for the fingerprint, so the
 *   state of the mirror lives in the mirror. Keeping a second copy in this
 *   app's own database would mean two things that can disagree - and they
 *   would, the first time somebody removed the account.
 * - Writes in batches. One `applyBatch` per card would be hundreds of round
 *   trips through a content provider on the first sync.
 */
object ContactsMirror {

    /** What is already there: card UID to the fingerprint last written. */
    fun state(resolver: ContentResolver): Map<String, String> {
        val out = HashMap<String, String>()
        resolver.query(
            syncUri(ContactsContract.RawContacts.CONTENT_URI),
            arrayOf(ContactsContract.RawContacts.SOURCE_ID, ContactsContract.RawContacts.SYNC1),
            "${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND ${ContactsContract.RawContacts.ACCOUNT_NAME} = ?",
            arrayOf(MirrorAccount.TYPE, MirrorAccount.NAME),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val uid = c.getString(0) ?: continue
                out[uid] = c.getString(1).orEmpty()
            }
        }
        return out
    }

    /**
     * Applies a plan, in batches, and says how many rows were written.
     *
     * An update replaces the card's data rows rather than diffing them. It
     * sounds wasteful and is not: a card with two numbers that loses one would
     * otherwise need the provider's rows matched against the vCard's lines one
     * by one, which is a second merge rule - written here, untested, in the one
     * place where a mistake is visible to every app on the phone. Replacing the
     * lot is one rule, and the rewrite only happens when the fingerprint says
     * something the address book shows has actually changed.
     *
     * What it no longer replaces is the raw contact itself (#298). An update
     * used to be folded into the delete batch and then inserted again, which
     * meant a new row with a new id every time a name was corrected - and
     * everything the *phone* keeps on that row went with it. The Contacts app
     * shows these people as "created by Allo, view-only" and still offers Add
     * to Favorites and Contact settings on them, so there is something to
     * lose: measured on a device, a person starred by hand came back from an
     * edit made in this app with `starred = 0` and a fresh `_id`. The star was
     * never ours - the mirror writes the account, the source id and the
     * fingerprint, and `STARRED` appears nowhere in this app - so it was not
     * ours to reset, any more than a ringtone or a group is.
     *
     * The data rows are narrowed to the mimetypes this app writes, for the
     * same reason: a group membership is a data row too.
     */
    fun apply(context: Context, plan: Mirror.Plan): Int {
        if (plan.isEmpty) return 0
        val resolver = context.contentResolver
        var done = 0
        // Where the raw contacts already are, asked for once and only when
        // there is an update to land on one.
        val ids = if (plan.update.isEmpty()) emptyMap() else rawIds(resolver)
        // An update whose row has gone - removed from the system settings
        // between the two queries - is an add, not a write into nothing.
        val (changed, vanished) = plan.update.partition { ids[it.uid] != null }
        for (chunk in plan.remove.chunked(BATCH)) {
            val ops = ArrayList<ContentProviderOperation>(chunk.size)
            for (uid in chunk) ops += ContentProviderOperation.newDelete(syncUri(ContactsContract.RawContacts.CONTENT_URI))
                .withSelection(
                    "${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND ${ContactsContract.RawContacts.ACCOUNT_NAME} = ? AND ${ContactsContract.RawContacts.SOURCE_ID} = ?",
                    arrayOf(MirrorAccount.TYPE, MirrorAccount.NAME, uid),
                )
                .build()
            done += run(resolver, ops)
        }
        // Counted rather than estimated. It used to divide the batch by a
        // guess of eight rows a card, which stopped being safe the moment a
        // card could also carry addresses, websites and a nickname (#204): a
        // batch over the provider's five hundred operations throws, and the
        // failure is swallowed here on purpose, so a whole batch of people
        // would quietly never reach the phone.
        //
        // The operations are built from the cards each time a batch is sent,
        // not moved between lists: `insert` points its data rows at the raw
        // contact by position, and moving them afterwards would hang
        // somebody's phone number off whoever happened to land at that index.
        fun send(cards: List<Mirror.Card>): Int = Mirror.write(cards) { some ->
            val ops = ArrayList<ContentProviderOperation>()
            for (card in some) insert(ops, card, ids[card.uid])
            run(resolver, ops)
        }
        val batch = mutableListOf<Mirror.Card>()
        var size = 0
        // One more than `rows` counts: an update clears the old data rows and
        // stamps the new fingerprint, instead of inserting the raw contact.
        for (card in plan.add + vanished + changed) {
            val needed = rows(card) + 1
            if (batch.isNotEmpty() && size + needed > BATCH) {
                done += send(batch)
                batch.clear()
                size = 0
            }
            batch += card
            size += needed
        }
        done += send(batch)
        return done
    }

    /**
     * One card as the provider wants it: a raw contact and its data rows.
     *
     * @param rawId the raw contact this card is already written to, if it is.
     *   Given one, the row stays where it is and only what this app put on it
     *   is rewritten (#298); given none, a new raw contact is created and the
     *   data rows hang off it by position in this batch.
     */
    private fun insert(ops: MutableList<ContentProviderOperation>, card: Mirror.Card, rawId: Long? = null) {
        val at = ops.size
        if (rawId == null) {
            ops += ContentProviderOperation.newInsert(syncUri(ContactsContract.RawContacts.CONTENT_URI))
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, MirrorAccount.TYPE)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, MirrorAccount.NAME)
                .withValue(ContactsContract.RawContacts.SOURCE_ID, card.uid)
                .withValue(ContactsContract.RawContacts.SYNC1, card.fingerprint)
                .build()
        } else {
            // Only the mimetypes this app writes: a group membership, which is
            // a data row like any other, is the phone's and stays.
            ops += ContentProviderOperation.newDelete(syncUri(ContactsContract.Data.CONTENT_URI))
                .withSelection(
                    "${ContactsContract.Data.RAW_CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} IN (" +
                        MIRRORED.joinToString(",") { "?" } + ")",
                    arrayOf(rawId.toString()) + MIRRORED,
                )
                .build()
            ops += ContentProviderOperation.newUpdate(syncUri(ContactsContract.RawContacts.CONTENT_URI))
                .withSelection("${ContactsContract.RawContacts._ID} = ?", arrayOf(rawId.toString()))
                .withValue(ContactsContract.RawContacts.SYNC1, card.fingerprint)
                .build()
        }

        // `fields` rather than `build`, which is what it was called: the
        // receiver is `ContentProviderOperation.Builder`, which has a `build()`
        // of its own. It was not a bug - `.apply(fields)` passes the parameter
        // rather than calling it inside the block, and a parameter wins over a
        // member anyway - but writing it as `.apply { build() }` one day would
        // silently call the builder's method and drop every field, which is
        // exactly how #88's header bug worked. Renamed so that cannot happen.
        fun data(mime: String, fields: ContentProviderOperation.Builder.() -> Unit) {
            ops += ContentProviderOperation.newInsert(syncUri(ContactsContract.Data.CONTENT_URI))
                .let {
                    if (rawId == null) it.withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, at)
                    else it.withValue(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                }
                .withValue(ContactsContract.Data.MIMETYPE, mime)
                .apply(fields)
                .build()
        }

        if (card.displayName.isNotBlank() || card.given != null || card.family != null) {
            data(CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE) {
                withValue(CommonDataKinds.StructuredName.DISPLAY_NAME, card.displayName)
                card.given?.let { withValue(CommonDataKinds.StructuredName.GIVEN_NAME, it) }
                card.family?.let { withValue(CommonDataKinds.StructuredName.FAMILY_NAME, it) }
            }
        }
        for (p in card.phones) data(CommonDataKinds.Phone.CONTENT_ITEM_TYPE) {
            withValue(CommonDataKinds.Phone.NUMBER, p.value)
            withValue(CommonDataKinds.Phone.TYPE, phoneType(p.type))
        }
        for (e in card.emails) data(CommonDataKinds.Email.CONTENT_ITEM_TYPE) {
            withValue(CommonDataKinds.Email.ADDRESS, e.value)
            withValue(CommonDataKinds.Email.TYPE, mailType(e.type))
        }
        card.birthday?.let {
            data(CommonDataKinds.Event.CONTENT_ITEM_TYPE) {
                withValue(CommonDataKinds.Event.START_DATE, it)
                withValue(CommonDataKinds.Event.TYPE, CommonDataKinds.Event.TYPE_BIRTHDAY)
            }
        }
        card.organization?.let {
            data(CommonDataKinds.Organization.CONTENT_ITEM_TYPE) {
                withValue(CommonDataKinds.Organization.COMPANY, it)
                withValue(CommonDataKinds.Organization.TYPE, CommonDataKinds.Organization.TYPE_WORK)
            }
        }
        card.note?.let { data(CommonDataKinds.Note.CONTENT_ITEM_TYPE) { withValue(CommonDataKinds.Note.NOTE, it) } }
        // The seven fields apart and the one line as well (#204). The provider
        // keeps both: the Contacts app lays out the parts, and anything that
        // just wants an address to show or to hand to a map reads
        // FORMATTED_ADDRESS - left empty, some of them show nothing at all.
        for (a in card.addresses) data(CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE) {
            withValue(CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS, a.readable)
            withValue(CommonDataKinds.StructuredPostal.POBOX, a.parts.getOrNull(0).orEmpty())
            withValue(CommonDataKinds.StructuredPostal.NEIGHBORHOOD, a.parts.getOrNull(1).orEmpty())
            withValue(CommonDataKinds.StructuredPostal.STREET, a.parts.getOrNull(2).orEmpty())
            withValue(CommonDataKinds.StructuredPostal.CITY, a.parts.getOrNull(3).orEmpty())
            withValue(CommonDataKinds.StructuredPostal.REGION, a.parts.getOrNull(4).orEmpty())
            withValue(CommonDataKinds.StructuredPostal.POSTCODE, a.parts.getOrNull(5).orEmpty())
            withValue(CommonDataKinds.StructuredPostal.COUNTRY, a.parts.getOrNull(6).orEmpty())
            withValue(CommonDataKinds.StructuredPostal.TYPE, postalType(a.type))
        }
        for (w in card.websites) data(CommonDataKinds.Website.CONTENT_ITEM_TYPE) {
            withValue(CommonDataKinds.Website.URL, w)
            withValue(CommonDataKinds.Website.TYPE, CommonDataKinds.Website.TYPE_OTHER)
        }
        card.nickname?.let {
            data(CommonDataKinds.Nickname.CONTENT_ITEM_TYPE) {
                withValue(CommonDataKinds.Nickname.NAME, it)
                withValue(CommonDataKinds.Nickname.TYPE, CommonDataKinds.Nickname.TYPE_DEFAULT)
            }
        }
    }

    /**
     * One batch, written whole or not at all. A failure is swallowed
     * deliberately: [Mirror.write] tries the rest without the card the
     * provider refuses, and there is nothing useful to tell somebody about it
     * either - the next sync tries again, because the fingerprint of a card
     * that was not written is not in the mirror.
     */
    private fun run(resolver: ContentResolver, ops: ArrayList<ContentProviderOperation>): Int =
        if (ops.isEmpty()) 0
        else runCatching { resolver.applyBatch(ContactsContract.AUTHORITY, ops).size }.getOrDefault(0)

    /**
     * The flag that makes a delete a delete.
     *
     * Also what stops the provider marking every row dirty as this app writes
     * it, which would make the rows look like local edits waiting to be
     * uploaded - to an adapter that does not upload.
     */
    private fun syncUri(uri: Uri): Uri = uri.buildUpon()
        .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(ContactsContract.RawContacts.ACCOUNT_NAME, MirrorAccount.NAME)
        .appendQueryParameter(ContactsContract.RawContacts.ACCOUNT_TYPE, MirrorAccount.TYPE)
        .build()

    private fun phoneType(t: String?): Int = when (t) {
        "cell", "mobile" -> CommonDataKinds.Phone.TYPE_MOBILE
        "home" -> CommonDataKinds.Phone.TYPE_HOME
        "work" -> CommonDataKinds.Phone.TYPE_WORK
        "fax" -> CommonDataKinds.Phone.TYPE_FAX_WORK
        "pager" -> CommonDataKinds.Phone.TYPE_PAGER
        else -> CommonDataKinds.Phone.TYPE_OTHER
    }

    private fun postalType(t: String?): Int = when (t) {
        "home" -> CommonDataKinds.StructuredPostal.TYPE_HOME
        "work" -> CommonDataKinds.StructuredPostal.TYPE_WORK
        else -> CommonDataKinds.StructuredPostal.TYPE_OTHER
    }

    private fun mailType(t: String?): Int = when (t) {
        "home" -> CommonDataKinds.Email.TYPE_HOME
        "work" -> CommonDataKinds.Email.TYPE_WORK
        else -> CommonDataKinds.Email.TYPE_OTHER
    }

    /** Where each mirrored card is written: card UID to raw contact id. */
    private fun rawIds(resolver: ContentResolver): Map<String, Long> {
        val out = HashMap<String, Long>()
        resolver.query(
            syncUri(ContactsContract.RawContacts.CONTENT_URI),
            arrayOf(ContactsContract.RawContacts.SOURCE_ID, ContactsContract.RawContacts._ID),
            "${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND ${ContactsContract.RawContacts.ACCOUNT_NAME} = ?",
            arrayOf(MirrorAccount.TYPE, MirrorAccount.NAME),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val uid = c.getString(0) ?: continue
                out[uid] = c.getLong(1)
            }
        }
        return out
    }

    /**
     * The data rows this app owns, and so the only ones an update clears.
     *
     * Kept in step with [insert] by the gate for #204: a kind written there
     * and missing here would be left behind on an update, which reads as the
     * old number still being on the card.
     */
    private val MIRRORED = arrayOf(
        CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
        CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
        CommonDataKinds.Email.CONTENT_ITEM_TYPE,
        CommonDataKinds.Event.CONTENT_ITEM_TYPE,
        CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
        CommonDataKinds.Note.CONTENT_ITEM_TYPE,
        CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE,
        CommonDataKinds.Website.CONTENT_ITEM_TYPE,
        CommonDataKinds.Nickname.CONTENT_ITEM_TYPE,
    )

    /** The provider's batch limit is 500 operations; this leaves room. */
    private const val BATCH = 400

    /**
     * How many operations one card becomes: the raw contact and one row per
     * thing written about them. Kept in step with [insert] by the gate for
     * #204, because the number being wrong is not visible from here - it shows
     * up as a batch of people silently missing from the phone.
     */
    private fun rows(card: Mirror.Card): Int = 1 +
        (if (card.displayName.isNotBlank() || card.given != null || card.family != null) 1 else 0) +
        card.phones.size + card.emails.size +
        (if (card.birthday != null) 1 else 0) +
        (if (card.organization != null) 1 else 0) +
        (if (card.note != null) 1 else 0) +
        card.addresses.size + card.websites.size +
        (if (card.nickname != null) 1 else 0)
}
