package club.cloudless.allo.core

/** Where a book's relationship rows live on the server. */
enum class Transport {
    /** The `prm` module: an endpoint per kind of row, and a cursor of changes. */
    MODULE,

    /** A JSON file per row, over plain WebDAV. See [FileSync]. */
    FILES,

    ;

    val wire get() = if (this == MODULE) "module" else "files"

    companion object {
        fun of(wire: String?) = when (wire) {
            "module" -> MODULE
            "files" -> FILES
            else -> null
        }
    }
}

/**
 * Deciding which transport a book uses - once, and then never again.
 *
 * The app was written against a server with the `prm` module installed, which
 * is not a thing most servers have. Without it, the previous version hid every
 * screen that needed it: no history on a contact, no reminders, no pets, no
 * journal. That is backwards. The point of this app is a notebook about the
 * people in somebody's life, and a server is where it is kept, not what makes
 * it work. So a server without the module gets [Transport.FILES] rather than a
 * crippled app.
 */
object Transports {

    /**
     * @param saved what [Transport.wire] was written for this book, if a
     *   version that records it has synced the book before.
     * @param syncedBefore whether this book has ever finished a sync. Tells a
     *   book last synced by a version that only had the module - which is
     *   therefore on the module - from a book nothing has ever looked at.
     * @param moduleAvailable whether the module answered just now.
     *
     * A book keeps the transport it started with, even when the other one
     * appears later. It is tempting to re-decide on each sync, and it would
     * lose people's history: the two transports keep their rows in different
     * places, so a server that has just had the module installed holds nothing
     * in it. Re-deciding would read that empty module over a history sitting in
     * the files beside it and conclude every row had been deleted.
     *
     * Moving a book from one to the other is a real thing somebody might want,
     * and it is a migration rather than a detection: read one, write the other,
     * under a user who asked for it. That is [TransportMove] (#89), never this.
     */
    fun pick(saved: String?, syncedBefore: Boolean, moduleAvailable: Boolean): Transport {
        Transport.of(saved)?.let { return it }
        // No record and a sync behind it: the version that synced it had only
        // the module, so that is where its rows are and what its remote ids
        // mean. Not re-decided even if the module has since been removed - the
        // rows do not move because an endpoint stopped answering.
        if (syncedBefore) return Transport.MODULE
        return if (moduleAvailable) Transport.MODULE else Transport.FILES
    }
}

/**
 * Finding the WebDAV collection the file transport writes under.
 *
 * Servers of this family answer file requests on more than one root and not
 * always on the same ones: `/remote.php/dav/files/<user>/` and
 * `/remote.php/webdav/` and `/dav/files/<user>/` were all measured answering
 * 207 on one server, and a different one need not answer on all three. So it is
 * asked rather than assumed, once per book, and the answer is kept.
 *
 * The app's own folder is a dot-directory: hidden in the web interface and in
 * the desktop clients, because somebody's files are theirs and an app that
 * leaves a visible folder of machine-readable JSON in them has misunderstood
 * whose disk it is.
 */
object FileBase {
    const val FOLDER = ".allo"

    /**
     * In the order they are tried. The user's own files first: that is where a
     * person's own data belongs, and `/remote.php/webdav/` is the old
     * compatibility root, which may be mapped somewhere else entirely.
     */
    fun candidates(user: String): List<String> = listOf(
        "/remote.php/dav/files/$user/",
        "/dav/files/$user/",
        "/remote.php/webdav/",
    )

    /** `<root>.allo/`, the collection the transport puts books under. */
    fun under(root: String) = root.trimEnd('/') + "/" + FOLDER + "/"
}
