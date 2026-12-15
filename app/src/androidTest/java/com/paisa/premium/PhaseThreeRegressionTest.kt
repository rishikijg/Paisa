package com.paisa.premium

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.paisa.premium.data.PaisaDatabase
import com.paisa.premium.data.TransactionEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PhaseThreeRegressionTest {
    @Test fun migrationFromVersion1AndReopenVersion4PreserveRecords() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "paisa-migration-test-${UUID.randomUUID()}.db"
        val path = context.getDatabasePath(name)
        path.parentFile?.mkdirs()
        try {
            // Fixture mirrors the actual v1 entity schema. Never touch paisa.db.
            SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
                db.execSQL("CREATE TABLE accounts (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, emoji TEXT NOT NULL, currency TEXT NOT NULL, openingBalanceMinor INTEGER NOT NULL, archived INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE transactions (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, accountId INTEGER NOT NULL, type TEXT NOT NULL, amountMinor INTEGER NOT NULL, currency TEXT NOT NULL, category TEXT NOT NULL, note TEXT NOT NULL, occurredAt INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE recurring_rules (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, cadence TEXT NOT NULL, category TEXT NOT NULL, details TEXT NOT NULL, enabled INTEGER NOT NULL)")
                db.execSQL("INSERT INTO accounts VALUES (7, 'Test account', 'A', 'INR', 300000, 0)")
                db.execSQL("INSERT INTO transactions VALUES (9, 7, 'EXPENSE', 12500, 'INR', 'Food', 'Test record', 1735689600000)")
                db.execSQL("INSERT INTO recurring_rules VALUES (4, 'Train', 'Monthly', 'Travel', 'Test reminder', 1)")
                db.version = 1
            }
            repeat(2) {
                val room = Room.databaseBuilder(context, PaisaDatabase::class.java, name)
                    .addMigrations(PaisaDatabase.MIGRATION_1_2, PaisaDatabase.MIGRATION_2_3, PaisaDatabase.MIGRATION_3_4).build()
                try {
                    val dao = room.dao()
                    val account = dao.accounts().first().single()
                    assertEquals(7L, account.id)
                    assertEquals(300000L, account.openingBalanceMinor)
                    val tx = dao.transactions().first().single()
                    assertEquals(9L, tx.id)
                    assertEquals(12500L, tx.amountMinor)
                    assertEquals("Test record", tx.note)
                    assertEquals(1735689600000L, tx.occurredAt)
                    assertNull(tx.transferGroupId)
                    assertEquals(287500L, account.openingBalanceMinor - tx.amountMinor)
                    val rule = dao.rules().first().single()
                    assertEquals(4L, rule.id)
                    assertEquals("Train", rule.title)
                    assertEquals(0L, rule.amountMinor)
                    assertEquals("INR", rule.currency)
                    assertNull(rule.accountId)
                    assertTrue(dao.plannedExpenses().first().isEmpty())
                    assertTrue(dao.categories().first().isEmpty())
                    assertFalse(rule.autoPost)
                    assertEquals(0, rule.anchorDay)
                    assertEquals(0, dao.occurrenceCount())
                    assertEquals(4, room.openHelper.readableDatabase.version)
                } finally { room.close() }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun preferencesRoundTripAndCorruptDataIsNotOverwritten() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "paisa-insights-test-${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, 0)
        try {
            val expected = InsightSettings(listOf(BudgetLimit("INR", null, 300000), BudgetLimit("USD", "Food", 10000)),
                listOf(SavingsGoal("g1", "Travel", "INR", 50000, 12000, "✈️", "2027-01-01")))
            writeInsights(prefs, expected)
            assertEquals(expected, readInsights(context.getSharedPreferences(name, 0)))
            prefs.edit().putString("settings", "invalid").commit()
            assertTrue(runCatching { readInsights(prefs) }.isFailure)
            assertEquals("invalid", prefs.getString("settings", null))
        } finally { context.deleteSharedPreferences(name) }
    }

    @Test fun monthlyAnalyticsKeepCurrenciesAndTransfersSeparate() {
        val zone = ZoneId.of("Asia/Kolkata")
        val month = YearMonth.of(2026, 12)
        fun tx(type: String, amount: Long, code: String, date: String, cat: String = "Food") = TransactionEntity(
            accountId = 1, type = type, amountMinor = amount, currency = code, category = cat,
            occurredAt = Instant.parse(date).toEpochMilli()
        )
        val records = listOf(
            tx("EXPENSE", 10000, "INR", "2026-11-30T18:30:00Z"),
            tx("EXPENSE", 2500, "INR", "2026-12-15T00:00:00Z", " food "),
            tx("INCOME", 30000, "INR", "2026-12-15T00:00:00Z"),
            tx("TRANSFER_OUT", 50000, "INR", "2026-12-15T00:00:00Z"),
            tx("TRANSFER_IN", 50000, "INR", "2026-12-15T00:00:00Z"),
            tx("EXPENSE", 9000, "USD", "2026-12-15T00:00:00Z"),
            tx("EXPENSE", 9000, "INR", "2026-12-31T18:30:00Z"),
            tx("EXPENSE", 9000, "INR", "2026-11-30T18:29:59Z")
        )
        val result = phase3Summary(records, "INR", month, zone)
        assertEquals(12500L, result.expense)
        assertEquals(30000L, result.income)
        assertEquals(17500L, result.net)
        assertEquals(1, result.categories.size)
        assertEquals(12500L, result.categories.single().second)
        assertEquals(9000L, phase3Summary(records, "USD", month, zone).expense)
        assertEquals(0L, phase3Summary(records, "EUR", month, zone).expense)
        assertEquals(1234L, phase3Amount("12.34"))
        assertNull(phase3Amount("1.001"))
        assertNull(phase3Amount("-1"))
        assertNull(phase3Amount("NaN"))
        assertEquals("On track", phase3BudgetStatus(69, 100))
        assertEquals("Watch spending", phase3BudgetStatus(70, 100))
        assertEquals("Near limit", phase3BudgetStatus(100, 100))
        assertEquals("Over budget", phase3BudgetStatus(101, 100))
        assertEquals(Long.MAX_VALUE, phase3Total(listOf(Long.MAX_VALUE, 1)))
        assertEquals(1, phase3RemainingDays(YearMonth.of(2028, 2), java.time.LocalDate.of(2028, 2, 29)))
    }
}

@RunWith(AndroidJUnit4::class)
class PaisaStartupSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun startupAndInsightsNavigation() {
        compose.waitUntil(timeoutMillis = 15000) { compose.onAllNodesWithText("TOTAL BALANCE BY CURRENCY").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("TOTAL BALANCE BY CURRENCY").assertIsDisplayed()
        compose.onNodeWithText("Insights").performClick()
        compose.onNodeWithText("Monthly cash flow").assertIsDisplayed()
        compose.onNodeWithText("Accounts").performClick()
        compose.onNodeWithText("TOTAL BALANCE BY CURRENCY").assertIsDisplayed()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Backup & restore").performClick()
        compose.onNodeWithText("Create encrypted backup").assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
    }
}
