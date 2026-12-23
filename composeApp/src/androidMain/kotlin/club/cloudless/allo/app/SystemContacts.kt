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
        // Asked for since #202: the app shows these on a person's sheet, puts
        // them in the archive and finds people by them, so a row saying
        // "already has everything the phone knows" while a street sat here
        // unread was simply false.
        CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE to "postal",
        CommonDataKinds.Website.CONTENT_ITEM_TYPE to "website",
        CommonDataKinds.Nickname.CONTENT_ITEM_TYPE to "nickname",
    )

    private class Draft(val id: String) {
        var name: String = ""
        val phones = mutableListOf<Import.Entry>()
        val emails = mutableListOf<Import.Entry>()
        var birthday: Triple<Int?, Int, Int>? = null
        var organization: String? = null
        var note: String? = null
        val addresses = mutableListOf<Import.Address>()
        val websites = mutableListOf<Import.Entry>()
        var nickname: String? = null
        val occasions = mutableListOf<Import.Occasion>()
    }

    fun read(context: Context): List<Import.Person> {
        val cols = arrayOf(
            ContactsContract.Data.CONTACT_ID,
            ContactsContract.Data.MIMETYPE,
            ContactsContract.Data.DISPLAY_NAME_PRIMARY,
            ContactsContract.Data.DATA1,
            ContactsContract.Data.DATA2,
            ContactsContract.Data.DATA3,
            // An address in parts, which is how `ADR` keeps it and how every
            // other client reads it. `DATA1` holds the same address as one
            // line, and importing that into the street field would make a card
            // that looks right here and wrong everywhere else (#202).
            ContactsContract.Data.DATA4,
            ContactsContract.Data.DATA5,
            ContactsContract.Data.DATA6,
            ContactsContract.Data.DATA7,
            ContactsContract.Data.DATA8,
            ContactsContract.Data.DATA9,
            ContactsContract.Data.DATA10,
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
            // What somebody called a date of their own, which the phone keeps
            // only for `TYPE_CUSTOM`. Every other kind is named by its type.
            val d3At = c.getColumnIndexOrThrow(ContactsContract.Data.DATA3)
            fun col(name: String): Int = c.getColumnIndexOrThrow(name)
            val postal = listOf(
                CommonDataKinds.StructuredPostal.POBOX,
                CommonDataKinds.StructuredPostal.NEIGHBORHOOD,
                CommonDataKinds.StructuredPostal.STREET,
                CommonDataKinds.StructuredPostal.CITY,
                CommonDataKinds.StructuredPostal.REGION,
                CommonDataKinds.StructuredPostal.POSTCODE,
                CommonDataKinds.StructuredPostal.COUNTRY,
            ).map(::col)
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
                    //
                    // The rest are not dropped any more (#304). They were, in
                    // silence, while the screen said the card already had
                    // everything the phone knew - about a wedding date, in an
                    // app whose reason to exist is saying so before the day
                    // arrives. They come in as what they are instead: rows of
                    // their own, of the kind this app already keeps.
                    "event" -> VCard.parseDate(value)?.let { (y, m, d) ->
                        if (type == CommonDataKinds.Event.TYPE_BIRTHDAY) {
                            if (draft.birthday == null) draft.birthday = Triple(y, m, d)
                        } else {
                            val occasion = Import.Occasion(
                                kind = eventKind(type),
                                year = y,
                                month = m,
                                day = d,
                                label = c.getString(d3At)?.trim().orEmpty(),
                            )
                            if (draft.occasions.none { Import.sameOccasion(it, occasion) }) {
                                draft.occasions += occasion
                            }
                        }
                    }
                    "org" -> if (value.isNotBlank() && draft.organization == null) draft.organization = value
                    "note" -> if (value.isNotBlank() && draft.note == null) draft.note = value
                    // The seven `ADR` fields in the order the format writes
                    // them. A row with nothing but a formatted line - which
                    // happens, some accounts fill only that - keeps the line as
                    // the street rather than being dropped: a legible address
                    // in the wrong field beats no address at all.
                    "postal" -> {
                        val parts = postal.map { c.getString(it)?.trim().orEmpty() }
                        val filled = if (parts.any { it.isNotBlank() }) parts else listOf("", "", value, "", "", "", "")
                        val address = Import.Address(filled, postalType(type))
                        if (address.readable.isNotBlank() && draft.addresses.none { Import.sameAddress(it.readable, address.readable) }) {
                            draft.addresses += address
                        }
                    }
                    "website" -> if (value.isNotBlank() && draft.websites.none { Import.sameWebsite(it.value, value) }) {
                        draft.websites += Import.Entry(value)
                    }
                    "nickname" -> if (value.isNotBlank() && draft.nickname == null) draft.nickname = value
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
                    addresses = it.addresses.toList(),
                    websites = it.websites.toList(),
                    nickname = it.nickname,
                    occasions = it.occasions.toList(),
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

    private fun postalType(type: Int?): String? = when (type) {
        CommonDataKinds.StructuredPostal.TYPE_HOME -> "home"
        CommonDataKinds.StructuredPostal.TYPE_WORK -> "work"
        else -> null
    }

    private fun emailType(type: Int?): String? = when (type) {
        CommonDataKinds.Email.TYPE_HOME -> "home"
        CommonDataKinds.Email.TYPE_WORK -> "work"
        else -> null
    }

    /**
     * Android's date kinds as this app's own slugs, for everything that is not
     * a birthday.
     *
     * There are three of them there and three used here. `TYPE_OTHER` and
     * `TYPE_CUSTOM` both arrive as `custom`, which is the app's word for a
     * date somebody keeps for their own reasons - the difference between them
     * on the phone is only whether it was given a name, and that name comes
     * through as the label.
     *
     * `deceased` is the app's fourth kind and has no counterpart on the phone,
     * so nothing is ever imported as one: guessing that from `TYPE_OTHER`
     * would put the worst possible wrong word on somebody's card.
     */
    private fun eventKind(type: Int?): String = when (type) {
        CommonDataKinds.Event.TYPE_ANNIVERSARY -> "anniversary"
        else -> "custom"
    }
}
