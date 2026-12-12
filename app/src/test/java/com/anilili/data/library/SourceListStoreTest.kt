package com.anilili.data.library

import android.app.Application
import com.anilili.data.model.*
import com.anilili.data.privacy.IncognitoMode
import com.anilili.data.reading.ReadingProgressStore
import com.anilili.data.storage.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class SourceListStoreTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var database: MediaDatabase
    private lateinit var store: SourceListStore
    private fun ref(id: String = "title", kind: MediaKind = MediaKind.MANGA): MediaRef {
        val source = MediaSourceRef("quickjs", "repository", "source", id, IdentityProvenance("fixture"))
        return MediaRef(kind, source.mediaKey(kind), emptyList(), sourceRef = source)
    }
    private fun library(ref: MediaRef) = LocalEntity(LocalCollection.LIBRARY, buildJsonObject {
        put("ref", storageJson.encodeToJsonElement(ref)); put("title", "Title"); put("isAdult", false)
    })
    @Before fun open() {
        context.deleteDatabase("source-lists.db")
        database = MediaDatabase(context, "source-lists.db"); store = SourceListStore(database)
        IncognitoMode.init(context); runBlocking { IncognitoMode.set(false) }
    }
    @After fun close() { runBlocking { IncognitoMode.set(false) }; database.close(); context.deleteDatabase("source-lists.db") }

    @Test fun pinnedCategoryAdaptationsMatchTheirAttribution() {
        val ports = Json.parseToJsonElement(java.io.File("src/main/assets/extensions/PREDECESSOR.json").readText())
            .jsonObject.getValue("categoryPorts").jsonArray.map { it.jsonObject }
        assertEquals(listOf("f16484aa3f5f11f2b897ac94866d59b821b8ed9c2c1cbb618ae62a978daf1454",
            "a040e2909bbd4ff6e37229a1a893f3dd0bc28cf19362c43925efe1f97758a19b"),
            ports.map { it.getValue("originalSha256").jsonPrimitive.content })
        ports.forEach { port -> assertEquals(port.getValue("adaptedSha256").jsonPrimitive.content,
            com.anilili.data.extensions.extensionSha256(java.io.File("../" + port.getValue("target").jsonPrimitive.content).readBytes())) }
    }

    @Test fun createsNormalizesRejectsDuplicatesAndKeepsStableIdsAcrossRenameAndRestart() = runBlocking<Unit> {
        val account = database.accountScope("profile")
        val first = store.create(account, "  Persona  "); val second = store.create(account, "Gym")
        assertEquals(listOf("Persona", "Gym"), store.page(account).map { it.name })
        for (name in listOf("", "  ", "persona", " GYM ", "bad\u0000name")) {
            try { store.create(account, name); fail("Invalid name accepted") } catch (_: IllegalArgumentException) { }
        }
        store.rename(account, first.id, "New name")
        try { store.rename(account, first.id, "gym"); fail("Duplicate rename accepted") } catch (_: IllegalArgumentException) { }
        database.close(); database = MediaDatabase(context, "source-lists.db"); store = SourceListStore(database)
        assertEquals(listOf(first.id, second.id), store.page(account).map { it.id })
        assertEquals("New name", store.get(account, first.id)!!.name)
    }

    @Test fun nonexclusiveTypedMembershipAndSafeDeletionKeepOtherListsTitlesAndProgress() = runBlocking<Unit> {
        val account = database.accountScope("profile"); val title = ref(); val movie = ref(kind = MediaKind.MOVIE)
        database.transaction("profile") { put(library(title)); put(library(movie)) }
        val first = store.create(account, "First"); val second = store.create(account, "Second", title)
        assertEquals(0L, store.count(account, first.id))
        assertEquals(setOf(second.id), store.listsOf(account, title))
        store.setMember(account, first.id, title, true); store.setMember(account, first.id, movie, true)
        val revision = database.changes.value
        store.setMember(account, first.id, title, true)
        assertEquals(revision, database.changes.value)
        assertEquals(2L, store.count(account, first.id)); assertEquals(setOf(first.id, second.id), store.listsOf(account, title))
        store.rename(account, first.id, "Renamed"); assertEquals(listOf(title, movie), store.members(account, first.id))
        store.setMember(account, first.id, title, false)
        assertEquals(setOf(second.id), store.listsOf(account, title))
        ReadingProgressStore(database).save("profile", title, "unit", 2, 10, false, account = account)
        store.delete(account, first.id)
        assertEquals(listOf(title), store.members(account, second.id)); assertEquals(1L, store.count(account, second.id))
        assertEquals(2, ReadingProgressStore(database).get("profile", title, "unit")!!.position)
        database.transaction("profile") { assertNotNull(entity(LocalCollection.LIBRARY, library(movie).key)) }
    }

    @Test fun staleReorderKeepsUnnamedListsAndPagingUsesManualOrder() = runBlocking<Unit> {
        val account = database.accountScope("profile")
        val a = store.create(account, "A"); val b = store.create(account, "B"); val c = store.create(account, "C")
        store.reorder(account, listOf(c.id, "deleted", a.id))
        assertEquals(listOf(c.id, a.id, b.id), store.page(account).map { it.id })
        assertEquals(listOf(a.id), store.page(account, offset = 1, limit = 1).map { it.id })
        store.move(account, a.id, -5)
        assertEquals(listOf(a.id, c.id, b.id), store.page(account).map { it.id })
        store.move(account, c.id, Int.MAX_VALUE)
        assertEquals(listOf(a.id, b.id, c.id), store.page(account).map { it.id })
        val revision = database.changes.value
        try { store.reorder(account, listOf(a.id, a.id)); fail("Duplicate order accepted") } catch (_: IllegalArgumentException) { }
        assertEquals(revision, database.changes.value)
    }

    @Test fun manualIncognitoChangesAreLocalAndCapturedAccountCannotWriteAfterSwitch() = runBlocking<Unit> {
        val account = database.accountScope("profile")
        IncognitoMode.set(true)
        val list = store.create(account, "Local")
        database.transaction("profile") { assertTrue(outbox().isEmpty()); activateBinding(CloudBinding("account", "remote")) }
        try { store.rename(account, list.id, "Wrong account"); fail("Stale account wrote a list") } catch (_: StaleAccountScopeException) { }
        val current = database.accountScope("profile")
        assertTrue(store.page(current).isEmpty()); assertTrue(store.page(database.accountScope("other-profile")).isEmpty())
    }

    @Test fun failedMembershipRollsBackOutboxAndDoesNotAffectAnExistingList() = runBlocking<Unit> {
        database.transaction("profile") { activateBinding(CloudBinding("account", "remote")); put(library(ref())) }
        val account = database.accountScope("profile")
        val list = store.create(account, "List")
        val before = database.transaction("profile") { outbox() }; val revision = database.changes.value
        database.writableDatabase.execSQL("CREATE TRIGGER reject_list_member BEFORE INSERT ON list_memberships BEGIN SELECT RAISE(ABORT,'fixture'); END")
        try { store.setMember(account, list.id, ref(), true); fail("Rejected membership committed") } catch (_: android.database.sqlite.SQLiteException) { }
        try { store.create(account, "Failed creation", ref()); fail("An empty list survived rejected creation") } catch (_: android.database.sqlite.SQLiteException) { }
        try { store.create(account, "Missing title", ref("missing")); fail("An empty list survived a missing title") } catch (_: IllegalStateException) { }
        assertEquals(revision, database.changes.value); assertEquals(0L, store.count(account, list.id))
        assertEquals(listOf(list.id), store.page(account).map { it.id })
        database.transaction("profile") { assertEquals(before, outbox()) }
    }

    @Test fun memberPagingAndCountsUseTheParentIndex() {
        for (sql in listOf("SELECT payload FROM list_memberships WHERE profile_id=? AND scope=? AND parent_id=? ORDER BY sort_position,entity_key LIMIT 101",
            "SELECT COUNT(*) FROM list_memberships WHERE profile_id=? AND scope=? AND parent_id=?")) {
            val details = database.readableDatabase.rawQuery("EXPLAIN QUERY PLAN $sql", arrayOf("profile", "guest", "list")).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.getString(3)) }
            }
            assertTrue(details.toString(), details.any { it.contains("list_memberships_order") })
            assertFalse(details.toString(), details.any { it.contains("TEMP B-TREE") })
        }
    }

    @Test fun actualSchemaEightListsUpgradeWithoutChangingPayloadMembershipOrOutbox() = runBlocking<Unit> {
        database.transaction("profile") { activateBinding(CloudBinding("account", "remote")); put(library(ref("first"))); put(library(ref("second"))) }
        val account = database.accountScope("profile")
        val before = database.transaction("profile") { outbox() }
        val parent = LocalEntity(LocalCollection.LIST, buildJsonObject { put("id", "legacy"); put("name", "Existing"); put("createdAt", 1L) })
        val other = LocalEntity(LocalCollection.LIST, buildJsonObject { put("id", "other"); put("name", "Other"); put("createdAt", 1L) })
        val members = listOf(ref("first") to 9, ref("second") to 1).map { (ref, position) -> LocalEntity(LocalCollection.LIST_MEMBER, buildJsonObject {
            put("parentId", parent.key); put("ref", storageJson.encodeToJsonElement(ref)); put("position", position); put("addedAt", 1L)
        }) }
        val db = database.writableDatabase
        db.execSQL("DROP TABLE list_memberships"); db.execSQL("DROP TABLE custom_lists")
        for ((table, foreign) in listOf("custom_lists" to "", "list_memberships" to ", FOREIGN KEY(profile_id,scope,parent_id) REFERENCES custom_lists(profile_id,scope,entity_key) ON DELETE CASCADE")) {
            db.execSQL("CREATE TABLE $table (profile_id TEXT NOT NULL,scope TEXT NOT NULL,entity_key TEXT NOT NULL,kind TEXT,media_key TEXT,parent_id TEXT,payload TEXT NOT NULL,updated_at INTEGER NOT NULL,PRIMARY KEY(profile_id,scope,entity_key)$foreign)")
            db.execSQL("CREATE INDEX ${table}_media ON $table(profile_id,scope,kind,media_key)")
        }
        for (row in listOf(parent, other) + members) db.execSQL("INSERT INTO ${row.collection.table}(profile_id,scope,entity_key,kind,media_key,parent_id,payload,updated_at) VALUES(?,?,?,?,?,?,?,?)",
            arrayOf<Any?>("profile", account.binding!!.scope, row.key, row.ref?.kind?.name, row.ref?.mediaKey, row.parentId, row.value.toString(), if (row.key == other.key) 2L else 1L))
        db.version = 8
        database.close(); database = MediaDatabase(context, "source-lists.db"); store = SourceListStore(database)
        assertEquals(9, database.readableDatabase.version)
        assertEquals(listOf(ref("second"), ref("first")), store.members(account, parent.key))
        assertEquals(2L, store.count(account, parent.key)); assertEquals("Existing", store.get(account, parent.key)!!.name)
        database.transaction("profile") {
            assertEquals(before, outbox())
            assertEquals(LocalEntity(LocalCollection.LIST, JsonObject(parent.value + ("position" to JsonPrimitive(1L)))), entity(LocalCollection.LIST, parent.key))
        }
        assertEquals(listOf(other.key, parent.key), store.page(account).map { it.id })
        store.rename(account, parent.key, "Still here")
        assertEquals(listOf(other.key, parent.key), store.page(account).map { it.id })
        store.reorder(account, listOf(parent.key))
        assertEquals(2, store.members(account, parent.key).size)
    }
}
