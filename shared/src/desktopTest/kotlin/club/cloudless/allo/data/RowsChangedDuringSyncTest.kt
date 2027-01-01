package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Crm
import club.cloudless.allo.core.FakePrm
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.PrmRemote
import club.cloudless.allo.core.PrmSync
import club.cloudless.allo.core.Zone
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.core.runSync
import club.cloudless.allo.db.OcrmDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The same as `EditsDuringSyncTest`, over the real queue: there the id of an
 * operation is free again as soon as it is dropped, so the next one takes it.
 */
class RowsChangedDuringSyncTest {
    private val store = SqlStore(
        OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) }),
    )
    private val server = FakePrm()
    private var ids = 0
    private var clock = 1_000L
    private val crm = Crm(store, { "L${++ids}" }, { clock++ }, Zone.UTC)
    private var during: (() -> Unit)? = null
    private val remote = object : PrmRemote by server {
        override suspend fun create(kind: Kind, book: String, contact: String?, input: JsonValue.Obj) =
            server.create(kind, book, contact, input).also { during?.also { during = null }?.invoke() }

        override suspend fun update(kind: Kind, id: String, input: JsonValue.Obj) =
            server.update(kind, id, input).also { during?.also { during = null }?.invoke() }
    }
    private val sync = PrmSync(remote, store, { "R${++ids}" }, { clock++ })

    private fun note(text: String) = crm.create(Kind.NOTE, "b1", "u1", jsonObj("body" to text))
    private fun bodies() = store.items("b1").map { it.data.string("body") }
    private fun onServer() = server.rows.values.map { it.data.string("body") }

    @Test
    fun `a note written after deleting the one being sent is sent too`() {
        val first = note("one")
        during = { crm.delete(first.localId); note("two") }

        repeat(3) { runSync { sync.sync("b1") } }

        assertEquals(listOf<String?>("two"), bodies())
        assertEquals(listOf<String?>("two"), onServer())
    }

    @Test
    fun `a note deleted while its edit is being sent stays deleted`() {
        val made = note("one")
        runSync { sync.sync("b1") }
        crm.update(made.localId, jsonObj("body" to "two"))
        during = { crm.delete(made.localId) }

        repeat(3) { runSync { sync.sync("b1") } }

        assertEquals(emptyList(), bodies())
        assertEquals(emptyList(), onServer())
    }
}
