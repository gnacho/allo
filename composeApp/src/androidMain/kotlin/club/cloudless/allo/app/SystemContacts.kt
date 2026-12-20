package club.cloudless.allo.app

import android.content.Context
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds
import club.cloudless.allo.core.Import
import club.cloudless.allo.core.VCard

/**
 * The phone's own address book, read for the importer.
 *
 * One query over `ContactsContract.Data` rather than one per person: the data
 * table holds every row of every contact - names, numbers, addresses - and
 * asking per contact turns an address book of three hundred people into three
 * hundred round trips through a content provider.
 *
 * Nothing is written here, ever. The permission asked for is `READ_CONTACTS`
 * and this is the only code that uses it.
 */
object SystemContacts {

    private val MIME = mapOf(
        CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE to "name",
        CommonDataKinds.Phone.CONTENT_ITEM_TYPE to "phone",
        CommonDataKinds.Email.CONTENT_ITEM_TYPE to "email",
        CommonDataKinds.Event.CONTENT_ITEM_TYPE to "event",
        CommonDataKinds.Organization.CONTENT_ITEM_TYPE to "org",
        CommonDataKinds.Note.CONTENT_ITEM_TYPE to "note",
    )

    private class Draft(val id: String) {
        var name: String = ""
        val phones = mutableListOf<Import.Entry>()
        val emails = mutableListOf<Import.Entry>()
        var birthday: Triple<Int?, Int, Int>? = null
        var organization: String? = null
        var note: String? = null
    }

    fun read(context: Context): List<Import.Person> {
        val cols = arrayOf(
            ContactsContract.Data.CONTACT_ID,
            ContactsContract.Data.MIMETYPE,
            ContactsContract.Data.DISPLAY_NAME_PRIMARY,
            ContactsContract.Data.DATA1,
            ContactsContract.Data.DATA2,
            ContactsContract.Data.DATA3,
        )
        val where = MIME.keys.joinToString(",") { "?" }.let { "${ContactsContract.Data.MIMETYPE} IN ($it)" }
        val drafts = LinkedHashMap<String, Draft>()
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            cols,
            where,
            MIME.keys.toTypedArray(),
            "${ContactsContract.Data.DISPLAY_NAME_PRIMARY} COLLATE LOCALIZED ASC",
        )?.use { c ->
            val idAt = c.getColumnIndexOrThrow(ContactsContract.Data.CONTACT_ID)
            val mimeAt = c.getColumnIndexOrThrow(ContactsContract.Data.MIMETYPE)
            val nameAt = c.getColumnIndexOrThrow(ContactsContract.Data.DISPLAY_NAME_PRIMARY)
            val d1At = c.getColumnIndexOrThrow(ContactsContract.Data.DATA1)
            val d2At = c.getColumnIndexOrThrow(ContactsContract.Data.DATA2)
            while (c.moveToNext()) {
                val id = c.getString(idAt) ?: continue
                val draft = drafts.getOrPut(id) { Draft(id) }
                c.getString(nameAt)?.takeIf { it.isNotBlank() }?.let { if (draft.name.isBlank()) draft.name = it }
                val value = c.getString(d1At)?.trim().orEmpty()
                val type = if (c.isNull(d2At)) null else c.getInt(d2At)
                when (MIME[c.getString(mimeAt)]) {
                    "phone" -> if (value.isNotBlank() && draft.phones.none { Import.sameNumber(it.value, value) }) {
                        draft.phones += Import.Entry(value, phoneType(type))
                    }
                    "email" -> if (value.isNotBlank() && draft.emails.none { Import.sameEmail(it.value, value) }) {
                        draft.emails += Import.Entry(value, emailType(type))
                    }
                    // An event row is a birthday only when it says so: the same
                    // table holds anniversaries and whatever somebody typed as
                    // a custom date, and importing those as a birthday would
                    // tell the app to congratulate people on the wrong day.
                    "event" -> if (type == CommonDataKinds.Event.TYPE_BIRTHDAY && draft.birthday == null) {
                        draft.birthday = VCard.parseDate(value)
                    }
                    "org" -> if (value.isNotBlank() && draft.organization == null) draft.organization = value
                    "note" -> if (value.isNotBlank() && draft.note == null) draft.note = value
                    else -> {}
                }
            }
        }
        return drafts.values
            // Somebody with nothing but an id is a leftover row of some account,
            // not a person: importing them would add blank cards.
            .filter { it.name.isNotBlank() || it.phones.isNotEmpty() || it.emails.isNotEmpty() }
            .map {
                Import.Person(
                    id = it.id,
                    name = it.name,
                    phones = it.phones.toList(),
                    emails = it.emails.toList(),
                    birthday = it.birthday,
                    organization = it.organization,
                    note = it.note,
                )
            }
    }

    /** Android's phone kinds as vCard writes them. Anything else goes without a
     *  label rather than with a guessed one. */
    private fun phoneType(type: Int?): String? = when (type) {
        CommonDataKinds.Phone.TYPE_MOBILE -> "cell"
        CommonDataKinds.Phone.TYPE_HOME -> "home"
        CommonDataKinds.Phone.TYPE_WORK -> "work"
        CommonDataKinds.Phone.TYPE_FAX_HOME, CommonDataKinds.Phone.TYPE_FAX_WORK -> "fax"
        else -> null
    }

    private fun emailType(type: Int?): String? = when (type) {
        CommonDataKinds.Email.TYPE_HOME -> "home"
        CommonDataKinds.Email.TYPE_WORK -> "work"
        else -> null
    }
}
