package com.paisa.premium

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.paisa.premium.data.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PhaseFourRegressionTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun day(value: String) = LocalDate.parse(value)
    private fun millis(value: String) = phase4Millis(day(value), zone)

    @Test fun migrateVersion2AndPreserveAllTables() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "paisa-v2-test-" + UUID.randomUUID() + ".db"
        val path = context.getDatabasePath(name)
        path.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
                db.execSQL("CREATE TABLE accounts (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, emoji TEXT NOT NULL, currency TEXT NOT NULL, openingBalanceMinor INTEGER NOT NULL, archived INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE transactions (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, accountId INTEGER NOT NULL, type TEXT NOT NULL, amountMinor INTEGER NOT NULL, currency TEXT NOT NULL, category TEXT NOT NULL, note TEXT NOT NULL, occurredAt INTEGER NOT NULL, transferGroupId TEXT DEFAULT NULL)")
                db.execSQL("CREATE TABLE recurring_rules (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, cadence TEXT NOT NULL, category TEXT NOT NULL, details TEXT NOT NULL, enabled INTEGER NOT NULL, amountMinor INTEGER NOT NULL DEFAULT 0, currency TEXT NOT NULL DEFAULT 'INR', accountId INTEGER DEFAULT NULL, intervalCount INTEGER NOT NULL DEFAULT 1, nextDueAt INTEGER DEFAULT NULL, type TEXT NOT NULL DEFAULT 'EXPENSE')")
                db.execSQL("CREATE TABLE planned_expenses (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, amountMinor INTEGER NOT NULL, currency TEXT NOT NULL, category TEXT NOT NULL, dueAt INTEGER NOT NULL, accountId INTEGER DEFAULT NULL, note TEXT NOT NULL, completed INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE categories (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, emoji TEXT NOT NULL, parentId INTEGER, type TEXT NOT NULL, archived INTEGER NOT NULL)")
                db.execSQL("INSERT INTO accounts VALUES (7,'Wallet','W','INR',300000,0)")
                db.execSQL("INSERT INTO transactions VALUES (9,7,'EXPENSE',12500,'INR','Food','Original',1735689600000,NULL)")
                db.execSQL("INSERT INTO recurring_rules VALUES (4,'Train','Monthly','Travel','Original rule',1,1500,'INR',7,1,1735689600000,'EXPENSE')")
                db.execSQL("INSERT INTO planned_expenses VALUES (5,'Trip',9500,'INR','Travel',1735689600000,7,'Original plan',0)")
                db.execSQL("INSERT INTO categories VALUES (8,'Food','F',NULL,'BOTH',0)")
                db.version = 2
            }
            repeat(2) {
                val db = Room.databaseBuilder(context, PaisaDatabase::class.java, name)
                    .addMigrations(PaisaDatabase.MIGRATION_1_2, PaisaDatabase.MIGRATION_2_3, PaisaDatabase.MIGRATION_3_4).build()
                try {
                    val dao = db.dao()
                    assertEquals(300000L, dao.accounts().first().single().openingBalanceMinor)
                    assertEquals("Original", dao.transactions().first().single().note)
                    assertEquals(12500L, dao.transactions().first().single().amountMinor)
                    assertEquals(1500L, dao.rules().first().single().amountMinor)
                    assertFalse(dao.rules().first().single().autoPost)
                    assertEquals("Original plan", dao.plannedExpenses().first().single().note)
                    assertEquals("Food", dao.categories().first().single().name)
                    assertEquals(0, phase4ProcessDue(db, millis("2026-12-15"), zone))
                    assertEquals(0, dao.occurrenceCount())
                    assertEquals(4, db.openHelper.readableDatabase.version)
                } finally { db.close() }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun duePostingIsAtomicAndIdempotentEvenAfterDeletionAndStaleEdit() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, PaisaDatabase::class.java).build()
        try {
            val dao = db.dao()
            val account = dao.addAccount(AccountEntity(name = "Wallet"))
            val initial = RecurringRuleEntity(title = "Rent", cadence = "Monthly", category = "Home",
                amountMinor = 10000, accountId = account, nextDueAt = millis("2026-01-31"), autoPost = true, anchorDay = 31)
            val id = dao.addRule(initial)
            val stale = initial.copy(id = id)
            val posted = coroutineScope {
                val a = async { phase4ProcessDue(db, millis("2026-02-28"), zone) }
                val b = async { phase4ProcessDue(db, millis("2026-02-28"), zone) }
                a.await() + b.await()
            }
            assertEquals(2, posted)
            assertEquals(2, dao.occurrenceCount())
            assertEquals(millis("2026-03-31"), dao.ruleById(id)!!.nextDueAt)
            val updated = phase4PrepareEdit(stale.copy(title = "Updated"), stale, dao.ruleById(id), day("2026-02-28"), zone)
            assertEquals(millis("2026-03-31"), updated.nextDueAt)
            dao.updateRule(updated)
            val generated = dao.transactions().first()
            assertEquals(2, generated.size)
            assertTrue(generated.all { it.type == "EXPENSE" && it.transferGroupId == null && it.amountMinor == 10000L })
            dao.deleteTransaction(generated.first().id)
            dao.updateRule(updated.copy(nextDueAt = millis("2026-01-31")))
            assertEquals(0, phase4ProcessDue(db, millis("2026-02-28"), zone))
            assertEquals(1, dao.transactions().first().size)
            assertEquals(2, dao.occurrenceCount())
        } finally { db.close() }
    }

    @Test fun remindersPausedInvalidAccountsAndVariableAmountsNeverAutoPost() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, PaisaDatabase::class.java).build()
        try {
            val dao = db.dao()
            val account = dao.addAccount(AccountEntity(name = "Wallet"))
            val archived = dao.addAccount(AccountEntity(name = "Archived", archived = true))
            val template = RecurringRuleEntity(title = "Rule", cadence = "Daily", category = "Food",
                amountMinor = 1000, accountId = account, nextDueAt = millis("2026-12-15"), autoPost = true)
            listOf(template.copy(autoPost = false), template.copy(enabled = false),
                template.copy(amountMinor = 0), template.copy(accountId = archived), template.copy(accountId = null),
                template.copy(currency = "USD"), template.copy(type = "TRANSFER_OUT"), template.copy(cadence = "Unknown"),
                template.copy(nextDueAt = millis("2026-12-16"))).forEach { dao.addRule(it) }
            assertEquals(0, phase4ProcessDue(db, millis("2026-12-15"), zone))
            assertTrue(dao.transactions().first().isEmpty())
            assertEquals(0, dao.occurrenceCount())
        } finally { db.close() }
    }

    @Test fun calendarAndBudgetBoundaries() {
        assertEquals(day("2026-02-28"), phase4Advance(day("2026-01-31"), "Monthly", 1, 31))
        assertEquals(day("2026-03-31"), phase4Advance(day("2026-02-28"), "Monthly", 1, 31))
        assertEquals(day("2028-02-29"), phase4Advance(day("2027-02-28"), "Yearly", 1, 29))
        assertEquals(day("2026-12-17"), phase4FirstOnOrAfter(day("2026-12-01"), day("2026-12-15"), "Daily", 4, 1))
        assertEquals(day("2026-12-31"), phase4FirstOnOrAfter(day("2026-01-31"), day("2026-12-15"), "Monthly", 1, 31))
        assertNull(phase4Advance(day("2026-12-15"), "Daily", 0, 1))
        assertEquals(0, phase4Threshold(69, 100))
        assertEquals(70, phase4Threshold(70, 100))
        assertEquals(90, phase4Threshold(90, 100))
        assertEquals(90, phase4Threshold(100, 100))
        assertEquals(101, phase4Threshold(101, 100))
        assertEquals(90, phase4Threshold(Long.MAX_VALUE, Long.MAX_VALUE))
        assertEquals(0, phase4Threshold(100, 0))
        val old = RecurringRuleEntity(title = "Rule", cadence = "Monthly", category = "Food",
            nextDueAt = millis("2026-01-31"), autoPost = false)
        val enabled = phase4PrepareEdit(old.copy(autoPost = true), old, old, day("2026-12-15"), zone)
        assertEquals(millis("2026-12-31"), enabled.nextDueAt)
    }
}
