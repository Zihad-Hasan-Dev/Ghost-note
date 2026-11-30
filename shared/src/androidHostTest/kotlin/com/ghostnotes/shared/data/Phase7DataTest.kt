package com.ghostnotes.shared.data

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.repository.FileMediaRepository
import com.ghostnotes.shared.data.repository.SqlCollectionRepository
import com.ghostnotes.shared.data.repository.SqlGhostComposer
import com.ghostnotes.shared.data.repository.SqlGhostObjectRepository
import com.ghostnotes.shared.data.repository.SqlLibraryRepository
import com.ghostnotes.shared.data.repository.SqlMomentRepository
import com.ghostnotes.shared.data.repository.SqlPlacementRepository
import com.ghostnotes.shared.data.repository.SqlSpecialRepository
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.special.CapsuleState
import com.ghostnotes.shared.domain.special.Capsules
import com.ghostnotes.shared.domain.special.CollectionLockService
import com.ghostnotes.shared.domain.special.LocalAlert
import com.ghostnotes.shared.domain.special.MomentInput
import com.ghostnotes.shared.domain.special.MomentKind
import com.ghostnotes.shared.domain.special.ProtectionService
import com.ghostnotes.shared.domain.special.ReminderScheduler
import com.ghostnotes.shared.domain.special.SecretSettings
import com.ghostnotes.shared.domain.special.TimeCapsule
import com.ghostnotes.shared.domain.special.VaultCrypto
import com.ghostnotes.shared.domain.special.VaultSession
import com.ghostnotes.shared.domain.special.VisibilityConditions
import com.ghostnotes.shared.domain.special.VisibilityMode
import com.ghostnotes.shared.domain.special.VisibilityPolicy
import com.ghostnotes.shared.domain.special.TimeWindow
import com.ghostnotes.shared.platform.CryptoPrimitives
import com.ghostnotes.shared.platform.LocalNotifier
import com.ghostnotes.shared.platform.NotifierStatus
import com.ghostnotes.shared.platform.PermissionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.File
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Phase 7 data layer on real SQLite (JDBC), real files and the real platform crypto (javax.crypto). */
class Phase7DataTest {
    private lateinit var dirs: TempDirectories
    private lateinit var provider: DatabaseProvider
    private lateinit var db: GhostDatabase
    private lateinit var objects: SqlGhostObjectRepository
    private lateinit var composer: SqlGhostComposer
    private lateinit var media: FileMediaRepository
    private lateinit var special: SqlSpecialRepository
    private lateinit var moments: SqlMomentRepository
    private lateinit var collections: SqlCollectionRepository
    private lateinit var library: SqlLibraryRepository
    private lateinit var session: VaultSession
    private lateinit var protection: ProtectionService
    private val clock = TestClock()
    private val day = 86_400_000L

    @BeforeTest
    fun setUp() {
        dirs = TempDirectories()
        provider = newProvider(dirs, clock)
        db = provider.database
        val files = MediaFileStore(dirs.media)
        val placements = SqlPlacementRepository(db, ImmediateDispatchers)
        session = VaultSession(dirs, null, null)
        media = FileMediaRepository(db, files, dirs, ImmediateDispatchers, clock, SequentialIds("m"), session)
        objects = SqlGhostObjectRepository(db, placements, files, ImmediateDispatchers, clock, SequentialIds("o"))
        composer = SqlGhostComposer(db, media, files, placements, ImmediateDispatchers, clock, SequentialIds("c"))
        special = SqlSpecialRepository(db, ImmediateDispatchers, clock)
        moments = SqlMomentRepository(db, ImmediateDispatchers, clock, SequentialIds("mo"))
        collections = SqlCollectionRepository(db, ImmediateDispatchers, clock, SequentialIds("col"))
        library = SqlLibraryRepository(db, files, ImmediateDispatchers, clock)
        // Fewer PBKDF2 rounds keep the test fast; the production count is VaultCrypto.ITERATIONS.
        protection = ProtectionService(objects, composer, media, session, ImmediateDispatchers, iterations = 2_000)
    }

    @AfterTest
    fun tearDown() {
        provider.close()
        dirs.delete()
    }

    private fun note(title: String = "Rooftop", text: String = "the city hums below me"): GhostObject = runBlocking {
        composer.create(GhostDraft(GhostObjectType.TEXT, title, "written at dusk", RichText(text))).getOrThrow()
    }

    private val photoBytes = ("JPEGDATA-original-sunset-pixels-" + "x".repeat(200)).encodeToByteArray()
    private val renderBytes = ("PNGDATA-rendered-sunset-" + "y".repeat(100)).encodeToByteArray()

    private fun photo(): GhostObject = runBlocking {
        composer.create(
            GhostDraft(
                GhostObjectType.PHOTO, "Sunset", "over the river", Photo("new:orig", "new:render", 4, 3, caption = "golden hour"),
                media = listOf(DraftMedia("new:orig", MediaKind.IMAGE, photoBytes, "image/jpeg", "jpg"), DraftMedia("new:render", MediaKind.RENDER, renderBytes, "image/png", "png")),
            ),
        ).getOrThrow()
    }

    private fun filesOf(id: GhostId): List<File> =
        db.mediaAssetQueries.selectForObject(id.value).executeAsList().map { File(dirs.media.toString(), it.relative_path) }

    private fun rawRow(id: GhostId) = db.ghostObjectQueries.selectById(id.value).executeAsOne()

    // ───────────────────────────── Crypto ─────────────────────────────

    @Test
    fun cryptoIsAuthenticatedEncryption() {
        val key = VaultCrypto.newKey()
        val plain = "a ghost's secret".encodeToByteArray()
        val blob = VaultCrypto.seal(key, plain)
        assertTrue(VaultCrypto.isSealed(blob))
        assertFalse(String(blob, Charsets.ISO_8859_1).contains("secret"))
        assertContentEquals(plain, VaultCrypto.open(key, blob))
        assertNull(VaultCrypto.open(VaultCrypto.newKey(), blob), "another key fails the MAC")
        val tampered = blob.copyOf().also { it[25] = (it[25].toInt() xor 1).toByte() }
        assertNull(VaultCrypto.open(key, tampered), "a changed byte fails the MAC")
        assertFalse(VaultCrypto.seal(key, plain).contentEquals(blob), "a fresh IV each time")
        assertContentEquals(ByteArray(0), VaultCrypto.open(key, VaultCrypto.seal(key, ByteArray(0))))
        // PBKDF2-HMAC-SHA256 test vector (RFC 7914 §11): P = "passwd", S = "salt", c = 1, dkLen = 64.
        assertEquals(
            "55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc49ca9cccf179b645991664b39d77ef317c71b845b1e30bd509112041d3a19783",
            CryptoPrimitives.pbkdf2Sha256("passwd", "salt".encodeToByteArray(), 1, 64).joinToString("") { "%02x".format(it) },
        )
        assertNotNull(VaultCrypto.passwordProblem("abc"))
        assertNull(VaultCrypto.passwordProblem("abcd"))
    }

    // ───────────────────────────── Password protection ─────────────────────────────

    @Test
    fun protectionEncryptsEverythingAtRest() = runTest {
        val p = photo()
        val modified = p.updatedAt
        val plainFiles = filesOf(p.id)
        assertEquals(2, plainFiles.size)
        protection.protect(p.id, "moonlight", hint = "the river").getOrThrow()
        protection.lock(p.id)

        // On disk: no plain text in the row, the old plain files are gone, the new ones are ciphertext.
        val row = rawRow(p.id)
        assertEquals("", row.description)
        assertFalse(row.content_json.contains("golden hour"))
        assertFalse(row.content_json.contains("over the river"))
        assertTrue(plainFiles.none { it.exists() }, "the unencrypted files are deleted")
        val encrypted = filesOf(p.id)
        assertEquals(2, encrypted.size)
        encrypted.forEach { f ->
            val bytes = f.readBytes()
            assertTrue(VaultCrypto.isSealed(bytes))
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains("sunset"))
        }
        val stored = objects.get(p.id).getOrThrow()
        assertIs<GhostContent.Protected>(stored.content)
        assertEquals("the river", (stored.content as GhostContent.Protected).hint)
        assertEquals(modified, stored.updatedAt, "protecting is not modifying")
        // Integrity checks still work on the encrypted files.
        db.mediaAssetQueries.selectForObject(p.id.value).executeAsList().forEach { a ->
            assertEquals(com.ghostnotes.shared.domain.model.MediaIntegrity.OK, media.verify(a.toDomain()))
        }

        // Locked: nothing can be read.
        val asset = media.get((stored.content as GhostContent.Protected).assetIds.first()).getOrThrow()
        assertIs<AppResult.Err>(media.read(asset))
        assertEquals(stored, protection.reveal(stored), "nothing to reveal while locked")
        assertIs<AppResult.Err>(protection.unlock(p.id, "sunlight"), "wrong password")

        // Unlocked: decrypted in memory, identical to the original.
        protection.unlock(p.id, "moonlight").getOrThrow()
        val shown = protection.reveal(stored)
        val c = assertIs<Photo>(shown.content)
        assertEquals("golden hour", c.caption)
        assertEquals("over the river", shown.description)
        assertContentEquals(photoBytes, media.read(media.get(c.originalAssetId).getOrThrow()).getOrThrow())
        assertContentEquals(renderBytes, media.read(media.get(c.renderAssetId).getOrThrow()).getOrThrow())
        // A platform player gets a decrypted copy in the private cache, removed on lock.
        val path = media.absolutePath(media.get(c.renderAssetId).getOrThrow())
        assertContentEquals(renderBytes, File(path).readBytes())
        assertTrue(path.contains("vault"))
        protection.lock(p.id)
        assertFalse(File(path).exists(), "decrypted copies are deleted when it locks")

        // A protected ghost cannot be duplicated (the copy would be unprotected).
        assertIs<AppResult.Err>(composer.duplicate(p.id))
    }

    @Test
    fun passwordChangeEditAndRemoval() = runTest {
        val n = note()
        protection.protect(n.id, "first-pass").getOrThrow()
        protection.changePassword(n.id, "first-pass", "second-pass").getOrThrow()
        protection.lock(n.id)
        assertIs<AppResult.Err>(protection.unlock(n.id, "first-pass"))
        protection.unlock(n.id, "second-pass").getOrThrow()
        assertIs<AppResult.Err>(protection.changePassword(n.id, "wrong", "third-pass"))

        // A studio edit while unlocked is saved encrypted again.
        val edit = GhostDraft(GhostObjectType.TEXT, "Rooftop", "new description", RichText("an edited secret line"))
        protection.saveEdited(n.id, edit).getOrThrow()
        assertFalse(rawRow(n.id).content_json.contains("edited secret"))
        assertEquals("an edited secret line", (protection.reveal(objects.get(n.id).getOrThrow()).content as RichText).text)
        protection.lock(n.id)
        assertIs<AppResult.Err>(protection.saveEdited(n.id, edit), "saving needs the ghost unlocked")

        // Removing the password needs it, and restores the plain ghost.
        assertIs<AppResult.Err>(protection.unprotect(n.id, "nope"))
        protection.unprotect(n.id, "second-pass").getOrThrow()
        val plain = objects.get(n.id).getOrThrow()
        assertEquals("an edited secret line", (plain.content as RichText).text)
        assertEquals("new description", plain.description)
        assertTrue(rawRow(n.id).content_json.contains("edited secret"))
    }

    @Test
    fun protectedPhotoFilesComeBackAfterUnprotect() = runTest {
        val p = photo()
        protection.protect(p.id, "moonlight").getOrThrow()
        protection.unprotect(p.id, "moonlight").getOrThrow()
        val back = assertIs<Photo>(objects.get(p.id).getOrThrow().content)
        filesOf(p.id).forEach { assertFalse(VaultCrypto.isSealed(it.readBytes())) }
        assertContentEquals(photoBytes, media.read(media.get(back.originalAssetId).getOrThrow()).getOrThrow())
        assertEquals("golden hour", back.caption)
    }

    // ───────────────────────────── Time capsules and visibility ─────────────────────────────

    @Test
    fun capsulesAreEnforcedByTheDataLayer() = runTest {
        val n = note()
        val modified = objects.get(n.id).getOrThrow().updatedAt
        assertIs<AppResult.Err>(special.sealCapsule(n.id), "no opening date yet")
        assertIs<AppResult.Err>(special.setCapsuleDraft(n.id, TimeCapsule(clock.millis + 1_000)), "too soon")
        special.setCapsuleDraft(n.id, TimeCapsule(clock.millis + 7 * day, message = "  for later  ")).getOrThrow()
        // A draft can still be edited.
        composer.update(n.id, GhostDraft(GhostObjectType.TEXT, "Rooftop", "", RichText("still editable"))).getOrThrow()
        val sealed = special.sealCapsule(n.id).getOrThrow()
        assertEquals(clock.millis, sealed.sealedAtMs)
        assertEquals("for later", sealed.message)

        // Sealed: no edit, no duplicate, no change of the capsule, no removal, no opening.
        assertIs<AppResult.Err>(composer.update(n.id, GhostDraft(GhostObjectType.TEXT, "Rooftop", "", RichText("peek"))))
        assertIs<AppResult.Err>(composer.duplicate(n.id))
        assertIs<AppResult.Err>(special.setCapsuleDraft(n.id, TimeCapsule(clock.millis + day)))
        assertIs<AppResult.Err>(special.removeCapsule(n.id))
        assertIs<AppResult.Err>(special.openCapsule(n.id))
        assertIs<AppResult.Err>(protection.protect(n.id, "pass1"), "protecting rewrites the content, which a sealed capsule forbids")
        assertEquals("still editable", (objects.get(n.id).getOrThrow().content as RichText).text)

        clock.advance(7 * day)
        assertEquals(CapsuleState.READY, Capsules.state(objects.get(n.id).getOrThrow().special.capsule!!, clock.millis))
        assertIs<AppResult.Err>(composer.update(n.id, GhostDraft(GhostObjectType.TEXT, "Rooftop", "", RichText("peek"))), "not before it is opened")
        special.openCapsule(n.id).getOrThrow()
        composer.update(n.id, GhostDraft(GhostObjectType.TEXT, "Rooftop", "", RichText("after opening"))).getOrThrow()
        special.removeCapsule(n.id).getOrThrow()
        assertNull(objects.get(n.id).getOrThrow().special.capsule)
        assertTrue(objects.get(n.id).getOrThrow().updatedAt > modified)
    }

    @Test
    fun expiredCapsulesStaySealed() = runTest {
        val n = note()
        special.setCapsuleDraft(n.id, TimeCapsule(clock.millis + day, expiresAtMs = clock.millis + 2 * day)).getOrThrow()
        special.sealCapsule(n.id).getOrThrow()
        clock.advance(3 * day)
        assertIs<AppResult.Err>(special.openCapsule(n.id))
        assertIs<AppResult.Err>(special.removeCapsule(n.id))
        assertIs<AppResult.Err>(special.setVisibility(n.id, VisibilityPolicy()))
        assertIs<AppResult.Err>(composer.update(n.id, GhostDraft(GhostObjectType.TEXT, "Rooftop", "", RichText("peek"))))
        // It can still go to the trash.
        library.moveToTrash(listOf(n.id)).getOrThrow()
    }

    @Test
    fun visibilityAndSecrecyAreStoredWithoutTouchingModified() = runTest {
        val n = note()
        val modified = objects.get(n.id).getOrThrow().updatedAt
        clock.advance(60_000)
        val policy = VisibilityPolicy(VisibilityMode.SCHEDULED, fromMs = clock.millis + day, conditions = VisibilityConditions(timeWindow = TimeWindow(18 * 60, 22 * 60), daysOfWeek = setOf(5, 6), maxDistanceM = 50))
        special.setVisibility(n.id, policy).getOrThrow()
        special.setSecret(n.id, SecretSettings(hideTitle = true)).getOrThrow()
        val o = objects.get(n.id).getOrThrow()
        assertEquals(policy, o.special.visibility)
        assertTrue(o.special.secret!!.hideTitle)
        assertEquals(modified, o.updatedAt)
        assertIs<AppResult.Err>(special.setVisibility(n.id, VisibilityPolicy(VisibilityMode.TEMPORARY, untilMs = clock.millis - 1)))
        // Duplicates keep the visibility rules, not the secrecy or a capsule.
        val copy = composer.duplicate(n.id).getOrThrow()
        val stored = objects.get(copy.id).getOrThrow()
        assertEquals(policy, stored.special.visibility)
        assertNull(stored.special.secret)
        // A trashed ghost's rules cannot be changed.
        library.moveToTrash(listOf(n.id)).getOrThrow()
        assertIs<AppResult.Err>(special.setSecret(n.id, null))
    }

    // ───────────────────────────── Collections, memories, notifications ─────────────────────────────

    @Test
    fun lockedCollectionsHideTheirMembers() = runTest {
        val a = note("A")
        val b = note("B")
        val c = collections.create("Diary").getOrThrow()
        collections.setMember(c.id, a.id, true).getOrThrow()
        val locks = CollectionLockService(collections, session, ImmediateDispatchers, iterations = 2_000)
        assertEquals(emptySet(), locks.hiddenMembers.first())
        locks.lock(c.id, "diary-pw", hint = "the usual").getOrThrow()
        val stored = collections.get(c.id)!!
        assertNotNull(stored.lock)
        assertFalse(db.collectionsQueries.selectCollectionById(c.id).executeAsOne().lock_json!!.contains("diary-pw"), "only a verifier is stored")
        assertEquals(setOf(a.id), locks.hiddenMembers.first())
        assertEquals(setOf(a.id), locks.lockedMembers.first())
        assertIs<AppResult.Err>(locks.unlock(c.id, "wrong"))
        locks.unlock(c.id, "diary-pw").getOrThrow()
        assertEquals(emptySet(), locks.hiddenMembers.first())
        assertEquals(setOf(a.id), locks.lockedMembers.first(), "still private in notifications while open")
        session.lockAll()
        assertEquals(setOf(a.id), locks.hiddenMembers.first(), "Lock now / leaving the app closes it again")
        assertIs<AppResult.Err>(locks.removeLock(c.id, "wrong"))
        locks.removeLock(c.id, "diary-pw").getOrThrow()
        assertNull(collections.get(c.id)!!.lock)
        assertTrue(b.id !in locks.hiddenMembers.first())
    }

    @Test
    fun memoriesAreValidatedAndDeletedWithTheirGhost() = runTest {
        val n = note()
        assertIs<AppResult.Err>(moments.create(MomentInput(n.id, MomentKind.REMINDER, "", date = "2026-12-01")))
        assertIs<AppResult.Err>(moments.create(MomentInput(n.id, MomentKind.PLACE, "Here", date = "2026-12-01", placeId = "missing")))
        assertIs<AppResult.Err>(moments.create(MomentInput(GhostId("nobody"), MomentKind.REMINDER, "x", date = "2026-12-01")))
        val m = moments.create(MomentInput(n.id, MomentKind.SPECIAL_DATE, " Anniversary ", date = "2019-12-01", yearly = true)).getOrThrow()
        assertEquals("Anniversary", m.title)
        val u = moments.update(m.id, MomentInput(n.id, MomentKind.MILESTONE, "First day", date = "2019-09-01", timeMinute = 600)).getOrThrow()
        assertEquals(MomentKind.MILESTONE, u.kind)
        assertEquals(600, u.timeMinute)
        moments.setDone(m.id, true).getOrThrow()
        assertNotNull(moments.get(m.id)!!.doneAt)
        assertEquals(1, moments.observeForObject(n.id).first().size)
        library.moveToTrash(listOf(n.id)).getOrThrow()
        library.deletePermanently(listOf(n.id)).getOrThrow()
        assertEquals(0, moments.observeAll().first().size, "deleted with the ghost (foreign key cascade)")
    }

    private class RecordingNotifier : LocalNotifier {
        @Volatile var last: List<LocalAlert>? = null
        override suspend fun replaceAll(alerts: List<LocalAlert>) { last = alerts }
        override fun status() = NotifierStatus(PermissionStatus.GRANTED, true, last?.size ?: 0)
        override fun openExactTimingSettings() = Unit
    }

    @Test
    fun schedulerHandsTheNextAlertsToTheSystem() = runBlocking {
        val n = note()
        special.setCapsuleDraft(n.id, TimeCapsule(clock.millis + 3 * day)).getOrThrow()
        special.sealCapsule(n.id).getOrThrow()
        moments.create(MomentInput(n.id, MomentKind.REMINDER, "Water the plant", date = com.ghostnotes.shared.domain.special.TimeMath.localDate(clock.millis + day, kotlinx.datetime.TimeZone.UTC).toString(), timeMinute = 8 * 60)).getOrThrow()
        val notifier = RecordingNotifier()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val locks = CollectionLockService(collections, session, ImmediateDispatchers, iterations = 2_000)
        val scheduler = ReminderScheduler(library, moments, locks, notifier, com.ghostnotes.shared.core.AppLifecycleTracker(clock), scope, clock) { kotlinx.datetime.TimeZone.UTC }
        try {
            scheduler.start()
            withTimeout(10_000) { while (notifier.last?.size != 2) kotlinx.coroutines.delay(50) }
            assertEquals(setOf("capsule", "moment"), notifier.last!!.map { it.id.substringBefore(":") }.toSet())
            assertTrue(notifier.last!!.first { it.id.startsWith("moment") }.body.contains("Rooftop"))
            assertEquals(clock.millis + 3 * day, notifier.last!!.first { it.id.startsWith("capsule") }.fireAtMs)
        } finally {
            scope.cancel()
        }
    }

    // ───────────────────────────── Migration ─────────────────────────────

    @Test
    fun migratesAVersion5DatabaseKeepingData() {
        provider.close()
        val dbFile = File(dirs.databaseFile.toString())
        dbFile.delete()
        File("src/commonMain/sqldelight/databases/5.db").copyTo(dbFile, overwrite = true)
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { c ->
            c.createStatement().use { s ->
                s.execute("PRAGMA user_version = 5")
                s.execute("INSERT INTO ghost_object(id, type, title, description, content_json, content_version, created_at, updated_at, is_favorite, is_archived, trashed_at, style_json, last_opened_at) VALUES ('old', 'text', 'From Phase 6', '', '{\"kind\":\"plain_text\",\"text\":\"hi\"}', 1, 1, 1, 1, 0, NULL, '{}', 5)")
                s.execute("INSERT INTO ghost_collection(id, name, created_at, updated_at, description) VALUES ('c', 'Poems', 1, 1, 'mine')")
            }
        }
        val migrated = newProvider(dirs, clock)
        try {
            val d = migrated.database
            val row = d.ghostObjectQueries.selectById("old").executeAsOne()
            assertEquals("From Phase 6", row.title)
            assertEquals("{}", row.special_json)
            assertEquals(5L, row.last_opened_at)
            assertNull(d.collectionsQueries.selectCollectionById("c").executeAsOne().lock_json)
            assertEquals("mine", d.collectionsQueries.selectCollectionById("c").executeAsOne().description)
            assertEquals(0, d.momentsQueries.countMoments().executeAsOne())
            assertEquals(GhostDatabase.Schema.version, DatabaseProvider.readUserVersion(dirs.databaseFile))
            assertEquals(7L, GhostDatabase.Schema.version)
            assertTrue(File(dirs.root.toString(), "backups").listFiles()!!.any { it.name.startsWith("ghostnotes-v5-") }, "backed up before migrating")
        } finally {
            migrated.close()
        }
    }
}
