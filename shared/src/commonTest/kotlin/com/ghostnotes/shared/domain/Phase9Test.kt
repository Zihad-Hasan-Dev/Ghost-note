package com.ghostnotes.shared.domain

import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.data.backup.ArchiveException
import com.ghostnotes.shared.data.backup.ArchiveReader
import com.ghostnotes.shared.data.backup.ArchiveWriter
import com.ghostnotes.shared.data.backup.GhostArchive
import com.ghostnotes.shared.data.backup.Sha256
import com.ghostnotes.shared.domain.library.DuplicateCleanup
import com.ghostnotes.shared.domain.library.DuplicateGroup
import com.ghostnotes.shared.domain.library.DuplicateKind
import com.ghostnotes.shared.domain.library.KeepRule
import com.ghostnotes.shared.domain.library.LibraryEntry
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.security.AppLockService
import com.ghostnotes.shared.domain.security.BiometricGate
import com.ghostnotes.shared.domain.security.LockPolicy
import com.ghostnotes.shared.domain.security.LockState
import com.ghostnotes.shared.domain.security.SecurePreferences
import com.ghostnotes.shared.domain.security.UnlockResult
import com.ghostnotes.shared.domain.special.VaultSession
import com.ghostnotes.shared.platform.AppDirectories
import com.ghostnotes.shared.platform.BiometricAuthenticator
import com.ghostnotes.shared.platform.BiometricOutcome
import com.ghostnotes.shared.platform.BiometricStatus
import com.ghostnotes.shared.platform.Hashing
import com.ghostnotes.shared.platform.SecureStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.files.Path
import kotlinx.io.readByteArray
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class Phase9Test {

    // ── SHA-256 ─────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun sha256MatchesStandardVectorsAndThePlatform() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sha256.hex(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Sha256.hex("abc".encodeToByteArray()))
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Sha256.hex("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray()),
        )
        val rnd = Random(7)
        for (size in listOf(1, 55, 56, 63, 64, 65, 127, 128, 1000, 70_001)) {
            val data = rnd.nextBytes(size)
            assertEquals(Hashing.sha256Hex(data), Sha256.hex(data), "size $size")
            // Incremental in uneven pieces gives the same digest.
            val d = Sha256()
            var i = 0
            while (i < data.size) { val n = minOf(rnd.nextInt(1, 200), data.size - i); d.update(data, i, n); i += n }
            assertEquals(Hashing.sha256Hex(data), d.hex())
        }
    }

    // ── Archive format ──────────────────────────────────────────────────────────────────────────────────────────

    private fun archive(password: String?, entries: Map<String, ByteArray>): ByteArray {
        val buf = Buffer()
        val w = ArchiveWriter(buf, password, iterations = 1_000)
        entries.forEach { (n, b) -> w.addBytes(n, b) }
        w.finish("{}")
        return buf.readByteArray()
    }

    private fun readAll(bytes: ByteArray, password: String?): Map<String, ByteArray> {
        val r = ArchiveReader(Buffer().apply { write(bytes) }, password)
        val out = LinkedHashMap<String, ByteArray>()
        while (true) {
            val (name, size) = r.nextEntry() ?: break
            val b = Buffer()
            while (true) { val c = r.readChunk() ?: break; b.write(c) }
            out[name] = b.readByteArray()
            assertEquals(size, out.getValue(name).size.toLong())
        }
        return out
    }

    @Test
    fun archivesRoundTripPlainAndEncryptedInChunks() {
        val big = Random(3).nextBytes(GhostArchive.CHUNK * 2 + 17) // three chunks
        val entries = mapOf("database.db" to "sqlite".encodeToByteArray(), "media/images/a.jpg" to big, "empty.bin" to ByteArray(0))
        for (pw in listOf(null, "correct horse")) {
            val bytes = archive(pw, entries)
            val back = readAll(bytes, pw)
            assertEquals(entries.keys + GhostArchive.MANIFEST, back.keys)
            entries.forEach { (k, v) -> assertTrue(v.contentEquals(back.getValue(k)), k) }
        }
        // Encrypted: neither the names nor the content appear in the file.
        val enc = archive("pw-1234", mapOf("media/images/secret-name.jpg" to "PLAINTEXT-MARKER".encodeToByteArray()))
        val text = enc.decodeToString()
        assertFalse("secret-name" in text)
        assertFalse("PLAINTEXT-MARKER" in text)
    }

    @Test
    fun archiveReaderRefusesWrongPasswordsDamageAndUnsafeNames() {
        val enc = archive("right", mapOf("a" to "x".encodeToByteArray()))
        assertEquals(ArchiveException.Kind.PASSWORD_REQUIRED, assertFailsWith<ArchiveException> { readAll(enc, null) }.kind)
        assertEquals(ArchiveException.Kind.WRONG_PASSWORD, assertFailsWith<ArchiveException> { readAll(enc, "wrong") }.kind)
        assertEquals(ArchiveException.Kind.NOT_AN_ARCHIVE, assertFailsWith<ArchiveException> { readAll("hello world".encodeToByteArray(), null) }.kind)

        // A flipped byte in an encrypted chunk fails its MAC.
        val big = archive("right", mapOf("a" to Random(1).nextBytes(5_000)))
        val tampered = big.copyOf().also { it[it.size - 200] = (it[it.size - 200].toInt() xor 1).toByte() }
        assertEquals(ArchiveException.Kind.DAMAGED, assertFailsWith<ArchiveException> { readAll(tampered, "right") }.kind)
        // A truncated file is reported as damaged, never read as complete.
        val plain = archive(null, mapOf("a" to Random(2).nextBytes(5_000)))
        assertEquals(ArchiveException.Kind.DAMAGED, assertFailsWith<ArchiveException> { readAll(plain.copyOf(plain.size - 40), null) }.kind)

        assertFalse(GhostArchive.safeName("../etc/passwd"))
        assertFalse(GhostArchive.safeName("/abs"))
        assertFalse(GhostArchive.safeName("media\\x"))
        assertFalse(GhostArchive.safeName("media//x"))
        assertTrue(GhostArchive.safeName("media/images/a.jpg"))
        assertFailsWith<IllegalArgumentException> { archive(null, mapOf("../x" to ByteArray(1))) }
    }

    // ── App lock ────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun lockPolicySlowsDownGuessingAndValidatesPins() {
        assertEquals(0, LockPolicy.lockoutAfter(4))
        assertEquals(30_000, LockPolicy.lockoutAfter(5))
        assertEquals(60_000, LockPolicy.lockoutAfter(6))
        assertEquals(120_000, LockPolicy.lockoutAfter(7))
        assertEquals(LockPolicy.MAX_LOCKOUT_MS, LockPolicy.lockoutAfter(40))
        assertNull(LockPolicy.pinProblem("2580"))
        assertNotNull(LockPolicy.pinProblem("123"))
        assertNotNull(LockPolicy.pinProblem("1111"))
        assertNotNull(LockPolicy.pinProblem("1234"))
        assertNotNull(LockPolicy.pinProblem("12a4"))
        assertNotNull(LockPolicy.pinProblem("1234567890123"))
        assertTrue(LockPolicy.mustRelock(0, 0))
        assertFalse(LockPolicy.mustRelock(10_000, 30_000))
        assertTrue(LockPolicy.mustRelock(30_000, 30_000))
    }

    private class MemoryStore : SecureStore {
        val values = HashMap<String, String>()
        override fun putString(key: String, value: String): AppResult<Unit> { values[key] = value; return AppResult.Ok(Unit) }
        override fun getString(key: String): AppResult<String?> = AppResult.Ok(values[key])
        override fun remove(key: String): AppResult<Unit> { values.remove(key); return AppResult.Ok(Unit) }
        override val backendDescription = "memory"
    }

    private class ScriptedBiometrics : BiometricAuthenticator {
        var next: BiometricOutcome<Unit> = BiometricOutcome.Success(Unit)
        val secrets = HashMap<String, ByteArray>()
        override fun status() = BiometricStatus.AVAILABLE
        override val label = "Fingerprint"
        @Suppress("UNCHECKED_CAST")
        override suspend fun seal(alias: String, secret: ByteArray, reason: String): BiometricOutcome<ByteArray> =
            if (next is BiometricOutcome.Success) { secrets[alias] = secret; BiometricOutcome.Success(byteArrayOf(1)) } else next as BiometricOutcome<ByteArray>
        @Suppress("UNCHECKED_CAST")
        override suspend fun open(alias: String, handle: ByteArray, reason: String): BiometricOutcome<ByteArray> =
            secrets[alias]?.let { s -> if (next is BiometricOutcome.Success) BiometricOutcome.Success(s) else next as BiometricOutcome<ByteArray> } ?: BiometricOutcome.KeyInvalidated
        override fun forget(alias: String) { secrets.remove(alias) }
    }

    private object NoDirs : AppDirectories {
        override val root = Path("/nonexistent-ghostnotes")
        override val media = Path(root, "media")
        override val logs = Path(root, "logs")
        override val cache = Path(root, "cache")
        override val databaseFile = Path(root, "db")
        override fun freeSpaceBytes(): Long? = null
    }

    private class Clock(var ms: Long = 1_000_000) : AppClock { override fun now() = Instant.fromEpochMilliseconds(ms) }

    @Test
    fun appLockVerifiesPinsBacksOffPersistsAndUsesBiometricKeys() = runTest {
        val store = MemoryStore()
        val bio = ScriptedBiometrics()
        val clock = Clock()
        val vault = VaultSession(NoDirs, null, null)
        fun service() = AppLockService(SecurePreferences(store), BiometricGate(bio), vault, null, null, clock, iterations = 1_000, work = Dispatchers.Unconfined)
        val lock = service()
        assertEquals(LockState.Disabled, lock.state.value)
        assertIs<AppResult.Err>(lock.enable("1234"))
        assertIs<AppResult.Ok<Unit>>(lock.enable("2580"))
        assertEquals(LockState.Unlocked, lock.state.value)
        // The PIN is never stored: only a PBKDF2 verifier.
        assertFalse(store.values.values.any { "2580" in it })

        // A new process starts locked.
        val again = service()
        assertIs<LockState.Locked>(again.state.value)
        repeat(4) { assertIs<UnlockResult.Wrong>(again.unlock("0000")) }
        val out = again.unlock("0000")
        assertIs<UnlockResult.LockedOut>(out)
        assertEquals(clock.ms + 30_000, out.untilMs)
        // Even the right PIN waits, and the pause survives a restart.
        assertIs<UnlockResult.LockedOut>(service().unlock("2580"))
        clock.ms += 30_001
        assertEquals(UnlockResult.Ok, again.unlock("2580"))
        assertEquals(LockState.Unlocked, again.state.value)

        // Biometrics: a sealed token, released only by a successful check; changed biometrics turn it off.
        assertIs<AppResult.Ok<Unit>>(again.enableBiometrics())
        again.lock()
        assertEquals(UnlockResult.Ok, again.unlockWithBiometrics())
        again.lock()
        bio.next = BiometricOutcome.Cancelled
        assertIs<UnlockResult.Error>(again.unlockWithBiometrics())
        assertIs<LockState.Locked>(again.state.value)
        bio.next = BiometricOutcome.Success(Unit)
        bio.secrets.clear() // new fingerprints enrolled: the key is gone
        val changed = again.unlockWithBiometrics()
        assertIs<UnlockResult.Error>(changed)
        assertTrue("changed" in changed.message)
        assertNull(again.settings.value.appBiometrics)

        // Turning the lock off needs the PIN.
        assertIs<AppResult.Err>(again.disable("9999"))
        assertEquals(UnlockResult.Ok, again.unlock("2580"))
        assertIs<AppResult.Ok<Unit>>(again.disable("2580"))
        assertEquals(LockState.Disabled, again.state.value)
        assertEquals(LockState.Disabled, service().state.value)
    }

    @Test
    fun lockingTheAppAlsoLocksProtectedContent() {
        val vault = VaultSession(NoDirs, null, null)
        vault.openCollection("c1")
        val lock = AppLockService(SecurePreferences(MemoryStore()), BiometricGate(ScriptedBiometrics()), vault, null, null, Clock(), iterations = 1_000, work = Dispatchers.Unconfined)
        lock.lock()
        assertTrue(vault.openCollections.value.isEmpty())
    }

    // ── Duplicate cleanup ───────────────────────────────────────────────────────────────────────────────────────

    private fun entry(id: String, created: Long, bytes: Long = 100, favorite: Boolean = false, tags: List<String> = emptyList()) = LibraryEntry(
        obj = GhostObject(GhostId(id), GhostObjectType.TEXT, "Note", "", content = GhostContent.PlainText("x"), createdAt = Instant.fromEpochMilliseconds(created), updatedAt = Instant.fromEpochMilliseconds(created), isFavorite = favorite),
        storageBytes = bytes, tags = tags,
    )

    @Test
    fun duplicateCleanupKeepsOneCopyPerGroupAndNeverAllCopies() {
        val a = entry("a", 1); val b = entry("b", 2, bytes = 300); val c = entry("c", 3, favorite = true, tags = listOf("x"))
        val exact = DuplicateGroup(DuplicateKind.EXACT, listOf(a, b, c))
        val title = DuplicateGroup(DuplicateKind.SAME_TITLE, listOf(entry("d", 1), entry("e", 2)))
        val oldest = DuplicateCleanup.plan(listOf(exact, title), KeepRule.OLDEST)
        assertEquals(listOf(GhostId("a")), oldest.keep)
        assertEquals(setOf(GhostId("b"), GhostId("c")), oldest.remove.toSet())
        assertEquals(400, oldest.reclaimBytes)
        assertEquals(1, oldest.groups) // same-title groups are not cleaned by default
        assertEquals(listOf(GhostId("c")), DuplicateCleanup.plan(listOf(exact), KeepRule.NEWEST).keep)
        assertEquals(listOf(GhostId("c")), DuplicateCleanup.plan(listOf(exact), KeepRule.MOST_ORGANISED).keep)
        // A ghost kept by one group is never removed because of another.
        val overlap = DuplicateGroup(DuplicateKind.EXACT, listOf(b, a))
        val p = DuplicateCleanup.plan(listOf(exact, overlap, DuplicateGroup(DuplicateKind.EXACT, listOf(c, b))), KeepRule.NEWEST)
        assertTrue(p.keep.none { it in p.remove })
        assertTrue(p.keep.isNotEmpty())
    }
}
