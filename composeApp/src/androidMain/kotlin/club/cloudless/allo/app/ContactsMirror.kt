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
     * An update is a delete followed by an insert rather than a diff of the
     * data rows. It sounds wasteful and is not: a card with two numbers that
     * loses one would otherwise need the provider's rows matched against the
     * vCard's lines one by one, which is a second merge rule - written here,
     * untested, in the one place where a mistake is visible to every app on
     * the phone. Replacing the lot is one rule, and the rewrite only happens
     * when the fingerprint says something the address book shows has actually
     * changed.
     */
    fun apply(context: Context, plan: Mirror.Plan): Int {
        if (plan.isEmpty) return 0
        val resolver = context.contentResolver
        var done = 0
        for (chunk in (plan.remove + plan.update.map { it.uid }).chunked(BATCH)) {
            val ops = ArrayList<ContentProviderOperation>(chunk.size)
            for (uid in chunk) ops += ContentProviderOperation.newDelete(syncUri(ContactsContract.RawContacts.CONTENT_URI))
                .withSelection(
                    "${ContactsContract.RawContacts.ACCOUNT_TYPE} = ? AND ${ContactsContract.RawContacts.ACCOUNT_NAME} = ? AND ${ContactsContract.RawContacts.SOURCE_ID} = ?",
                    arrayOf(MirrorAccount.TYPE, MirrorAccount.NAME, uid),
                )
                .build()
            done += run(resolver, ops)
        }
        for (chunk in (plan.add + plan.update).chunked(BATCH / ROWS_PER_CARD)) {
            val ops = ArrayList<ContentProviderOperation>()
            for (card in chunk) insert(ops, card)
            done += run(resolver, ops)
        }
        return done
    }

    /** One card as the provider wants it: a raw contact and its data rows. */
    private fun insert(ops: MutableList<ContentProviderOperation>, card: Mirror.Card) {
        val at = ops.size
        ops += ContentProviderOperation.newInsert(syncUri(ContactsContract.RawContacts.CONTENT_URI))
            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, MirrorAccount.TYPE)
            .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, MirrorAccount.NAME)
            .withValue(ContactsContract.RawContacts.SOURCE_ID, card.uid)
            .withValue(ContactsContract.RawContacts.SYNC1, card.fingerprint)
            .build()

        // `fields` rather than `build`, which is what it was called: the
        // receiver is `ContentProviderOperation.Builder`, which has a `build()`
        // of its own. It was not a bug - `.apply(fields)` passes the parameter
        // rather than calling it inside the block, and a parameter wins over a
        // member anyway - but writing it as `.apply { build() }` one day would
        // silently call the builder's method and drop every field, which is
        // exactly how #88's header bug worked. Renamed so that cannot happen.
        fun data(mime: String, fields: ContentProviderOperation.Builder.() -> Unit) {
            ops += ContentProviderOperation.newInsert(syncUri(ContactsContract.Data.CONTENT_URI))
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, at)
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
    }

    /**
     * One batch. A failure is swallowed deliberately: a single card the
     * provider refuses must not take the other three hundred with it, and
     * there is nothing useful to tell somebody about it either - the next
     * sync tries again, because the fingerprint of a card that was not
     * written is not in the mirror.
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

    private fun mailType(t: String?): Int = when (t) {
        "home" -> CommonDataKinds.Email.TYPE_HOME
        "work" -> CommonDataKinds.Email.TYPE_WORK
        else -> CommonDataKinds.Email.TYPE_OTHER
    }

    /** The provider's batch limit is 500 operations; this leaves room. */
    private const val BATCH = 400

    /** Name, a couple of numbers, an address, a birthday: eight is generous. */
    private const val ROWS_PER_CARD = 8
}
