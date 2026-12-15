package com.paisa.premium

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.paisa.premium.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PhaseFiveRegressionTest {
    private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
    private class IsolatedContext(base: Context) : ContextWrapper(base) {
        private val prefix = "backup-test-" + UUID.randomUUID()
        private val directory = File(base.noBackupFilesDir, prefix)
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            super.getSharedPreferences(prefix + "-" + name, mode)
        override fun getNoBackupFilesDir(): File = directory
        fun clean() {
            listOf("paisa_insights_v1", AUTOMATION_PREFS, BACKUP_PREFS).forEach { super.deleteSharedPreferences(prefix + "-" + it) }
            directory.deleteRecursively()
        }
    }

    private fun example(): PaisaSnapshot {
        val insights = """{"version":1,"budgets":[{"currency":"INR","category":null,"limit":300000}],"goals":[{"id":"g","title":"Trip","currency":"INR","target":50000,"saved":12000,"emoji":"T","due":"2027-01-01"}]}"""
        return PaisaSnapshot(
            createdAt = 1797292800000L,
            accounts = listOf(AccountEntity(7, "Wallet", "W", "INR", 300000), AccountEntity(9, "Old", "O", "USD", 10000, true)),
            transactions = listOf(TransactionEntity(11, 7, "EXPENSE", 12500, "INR", "Food", "=1+1", 1797292800000L)),
            rules = listOf(RecurringRuleEntity(id = 4, title = "Rent", cadence = "Monthly", category = "Home", amountMinor = 20000,
                accountId = 7, nextDueAt = 1799971200000L, autoPost = true, anchorDay = 31)),
            plans = listOf(PlannedExpenseEntity(5, "Trip", 9500, "INR", "Travel", 1799971200000L, 7, "Note", false)),
            categories = listOf(CategoryEntity(8, "Food", "F"), CategoryEntity(10, "Archived", "A", 8, archived = true)),
            occurrences = listOf(RecurringOccurrenceEntity(4, LocalDate.parse("2026-12-15").toEpochDay()),
                RecurringOccurrenceEntity(99, LocalDate.parse("2026-11-15").toEpochDay())),
            sequences = mapOf("accounts" to 9L, "transactions" to 25L, "recurring_rules" to 100L,
                "planned_expenses" to 5L, "categories" to 10L),
            insights = insights, automation = mapOf("daily" to true, "due" to true, "dailyHour" to 19, "leadDays" to 2, "showAmounts" to false))
    }

    @Test fun encryptedPortableRoundTripWrongPasswordAndTamper() {
        val expected = example()
        val data = encodeSnapshot(expected)
        assertEquals(expected, decodeSnapshot(data))
        val secret = "correct horse battery".toCharArray()
        val file = encryptPortable(data, secret)
        assertEquals(expected, decodeSnapshot(decryptPortable(file, secret)))
        assertFalse(file.contentEquals(encryptPortable(data, secret)))
        assertTrue(runCatching { decryptPortable(file, "incorrect password".toCharArray()) }.isFailure)
        val tampered = file.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        assertTrue(runCatching { decryptPortable(tampered, secret) }.isFailure)
        assertTrue(runCatching { decryptPortable(file.copyOf(file.size - 5), secret) }.isFailure)
        assertTrue(runCatching { encryptPortable(data, "short".toCharArray()) }.isFailure)
        secret.fill('\u0000')
    }

    @Test fun invalidSnapshotAndCsvFormulaSafety() {
        val s = example()
        assertTrue(runCatching { validateSnapshot(s.copy(accounts = s.accounts + s.accounts.first())) }.isFailure)
        assertTrue(runCatching { validateSnapshot(s.copy(transactions = s.transactions.map { it.copy(accountId = 999L) })) }.isFailure)
        assertTrue(runCatching { validateSnapshot(s.copy(sequences = s.sequences + ("recurring_rules" to 4L))) }.isFailure)
        assertTrue(runCatching { validateSnapshot(s.copy(insights = "invalid")) }.isFailure)
        assertTrue(runCatching { validateSnapshot(s.copy(automation = mapOf("dailyHour" to 24))) }.isFailure)
        assertEquals("\"'=1+1\"", csvCell("=1+1"))
        assertEquals("\"'  +1\"", csvCell("  +1"))
        assertEquals("\"a,\"\"b\"\"\"", csvCell("a,\"b\""))
        assertTrue(snapshotCsv(s).contains("125.00,\"INR\""))
        assertTrue(snapshotCsv(s).contains("\"'=1+1\""))
    }

    @Test fun fullRestoreAndRecoveryJournalPreserveHistoryAndSequences() = runBlocking {
        val context = IsolatedContext(target)
        val db = Room.inMemoryDatabaseBuilder(target, PaisaDatabase::class.java).build()
        try {
            val s = example()
            replaceSnapshotDatabase(db, s)
            // SQL replacement is committed; deliberately defer preference writes to simulate interruption.
            assertNotNull(db.dao().backupMetadata(PENDING_RESTORE))
            assertEquals(s.transactions, db.dao().backupTransactions())
            recoverPendingRestore(context, db)
            recoverPendingRestore(context, db) // replay is harmless
            assertNull(db.dao().backupMetadata(PENDING_RESTORE))
            assertTrue(context.getSharedPreferences(AUTOMATION_PREFS, 0).getBoolean("restoreHold", false))
            val restored = captureSnapshot(context, db)
            assertEquals(s.copy(createdAt = restored.createdAt), restored)
            assertEquals(-1L, db.dao().claimOccurrence(s.occurrences.first()))
            val rule = db.dao().addRule(RecurringRuleEntity(title = "New", cadence = "Daily", category = "Other"))
            assertTrue(rule > 100)
            val tx = db.dao().addTransaction(TransactionEntity(accountId = 7, type = "EXPENSE", amountMinor = 1, currency = "INR", category = "Other"))
            assertTrue(tx > 25)
        } finally { db.close(); context.clean() }
    }

    @Test fun failedSqlReplacementRollsBackAndKeepsOriginalData() = runBlocking {
        val context = IsolatedContext(target)
        val db = Room.inMemoryDatabaseBuilder(target, PaisaDatabase::class.java).build()
        try {
            replaceSnapshotDatabase(db, example())
            recoverPendingRestore(context, db)
            val before = captureSnapshot(context, db)
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_restore BEFORE INSERT ON transactions BEGIN SELECT RAISE(ABORT,'test failure'); END")
            val changed = example().copy(accounts = example().accounts.map { it.copy(name = "Changed") })
            assertTrue(runCatching { replaceSnapshotDatabase(db, changed) }.isFailure)
            val after = captureSnapshot(context, db)
            assertEquals(before.copy(createdAt = after.createdAt), after)
            assertNull(db.dao().backupMetadata(PENDING_RESTORE))
        } finally { db.close(); context.clean() }
    }

    @Test fun encryptedLocalRotationAndPreRestoreRollback() = runBlocking {
        val context = IsolatedContext(target)
        val db = Room.inMemoryDatabaseBuilder(target, PaisaDatabase::class.java).build()
        try {
            val first = example()
            replaceSnapshotDatabase(db, first); recoverPendingRestore(context, db)
            localBackupNow(context, db)
            val a = loadLocalSnapshot(context, "auto-a")
            assertEquals(first.copy(createdAt = a.createdAt), a)
            val next = first.copy(accounts = first.accounts.map { it.copy(name = "Restored") })
            restoreSnapshot(context, db, next)
            val rollback = loadLocalSnapshot(context, "before-restore")
            assertEquals(first.copy(createdAt = rollback.createdAt), rollback)
            assertEquals(next.accounts, db.dao().backupAccounts())
            localBackupNow(context, db)
            val b = loadLocalSnapshot(context, "auto-b")
            assertEquals(next.copy(createdAt = b.createdAt), b)
            assertEquals(a, loadLocalSnapshot(context, "auto-a"))
        } finally { db.close(); context.clean() }
    }

    @Test fun upgradeVersion3KeepsOccurrenceHistory() = runBlocking {
        val name = "paisa-v3-test-" + UUID.randomUUID() + ".db"
        val path = target.getDatabasePath(name)
        path.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
                db.execSQL("CREATE TABLE accounts (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, emoji TEXT NOT NULL, currency TEXT NOT NULL, openingBalanceMinor INTEGER NOT NULL, archived INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE transactions (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, accountId INTEGER NOT NULL, type TEXT NOT NULL, amountMinor INTEGER NOT NULL, currency TEXT NOT NULL, category TEXT NOT NULL, note TEXT NOT NULL, occurredAt INTEGER NOT NULL, transferGroupId TEXT DEFAULT NULL)")
                db.execSQL("CREATE TABLE recurring_rules (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, cadence TEXT NOT NULL, category TEXT NOT NULL, details TEXT NOT NULL, enabled INTEGER NOT NULL, amountMinor INTEGER NOT NULL DEFAULT 0, currency TEXT NOT NULL DEFAULT 'INR', accountId INTEGER DEFAULT NULL, intervalCount INTEGER NOT NULL DEFAULT 1, nextDueAt INTEGER DEFAULT NULL, type TEXT NOT NULL DEFAULT 'EXPENSE', autoPost INTEGER NOT NULL DEFAULT 0, anchorDay INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE TABLE planned_expenses (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, amountMinor INTEGER NOT NULL, currency TEXT NOT NULL, category TEXT NOT NULL, dueAt INTEGER NOT NULL, accountId INTEGER DEFAULT NULL, note TEXT NOT NULL, completed INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE categories (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, emoji TEXT NOT NULL, parentId INTEGER, type TEXT NOT NULL, archived INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE recurring_occurrences (ruleId INTEGER NOT NULL, dueDay INTEGER NOT NULL, PRIMARY KEY(ruleId,dueDay))")
                db.execSQL("INSERT INTO accounts VALUES(7,'Wallet','W','INR',300000,0)")
                db.execSQL("INSERT INTO transactions VALUES(9,7,'EXPENSE',1000,'INR','Food','Original',1797292800000,NULL)")
                db.execSQL("INSERT INTO recurring_rules VALUES(4,'Train','Daily','Travel','Original',1,1000,'INR',7,1,1799971200000,'EXPENSE',1,15)")
                db.execSQL("INSERT INTO recurring_occurrences VALUES(4,20802)")
                db.version = 3
            }
            repeat(2) {
                val room = Room.databaseBuilder(target, PaisaDatabase::class.java, name)
                    .addMigrations(PaisaDatabase.MIGRATION_3_4).build()
                try {
                    val dao = room.dao()
                    assertEquals(300000L, dao.backupAccounts().single().openingBalanceMinor)
                    assertEquals("Original", dao.backupTransactions().single().note)
                    assertTrue(dao.automationRules().single().autoPost)
                    assertEquals(RecurringOccurrenceEntity(4, 20802), dao.backupOccurrences().single())
                    assertEquals(-1L, dao.claimOccurrence(RecurringOccurrenceEntity(4, 20802)))
                    assertNull(dao.backupMetadata(PENDING_RESTORE))
                    assertEquals(4, room.openHelper.readableDatabase.version)
                } finally { room.close() }
            }
        } finally { target.deleteDatabase(name) }
    }
}
