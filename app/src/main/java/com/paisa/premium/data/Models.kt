package com.paisa.premium.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val emoji: String = "💰",
    val currency: String = "INR",
    val openingBalanceMinor: Long = 0,
    val archived: Boolean = false
)

@Entity(tableName = "transactions")
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    val type: String,
    val amountMinor: Long,
    val currency: String,
    val category: String,
    val note: String = "",
    val occurredAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "NULL") val transferGroupId: String? = null
)

@Entity(tableName = "recurring_rules")
data class RecurringRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val cadence: String,
    val category: String,
    val details: String = "",
    val enabled: Boolean = true,
    @ColumnInfo(defaultValue = "0") val amountMinor: Long = 0,
    @ColumnInfo(defaultValue = "'INR'") val currency: String = "INR",
    @ColumnInfo(defaultValue = "NULL") val accountId: Long? = null,
    @ColumnInfo(defaultValue = "1") val intervalCount: Int = 1,
    @ColumnInfo(defaultValue = "NULL") val nextDueAt: Long? = null,
    @ColumnInfo(defaultValue = "'EXPENSE'") val type: String = "EXPENSE",
    @ColumnInfo(defaultValue = "0") val autoPost: Boolean = false,
    @ColumnInfo(defaultValue = "0") val anchorDay: Int = 0
)

@Entity(tableName = "planned_expenses")
data class PlannedExpenseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val amountMinor: Long,
    val currency: String,
    val category: String,
    val dueAt: Long,
    @ColumnInfo(defaultValue = "NULL") val accountId: Long? = null,
    val note: String = "",
    val completed: Boolean = false
)

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val emoji: String = "🏷️",
    val parentId: Long? = null,
    val type: String = "BOTH",
    val archived: Boolean = false
)

// A durable occurrence ledger survives transaction edits/deletes and worker retries.
@Entity(tableName = "recurring_occurrences", primaryKeys = ["ruleId", "dueDay"])
data class RecurringOccurrenceEntity(val ruleId: Long, val dueDay: Long)

// Durable restore journal: preferences are replayed after the database commit.
@Entity(tableName = "backup_metadata")
data class BackupMetadataEntity(@PrimaryKey val name: String, val value: String)

@androidx.room.Database(
    entities = [AccountEntity::class, TransactionEntity::class, RecurringRuleEntity::class, PlannedExpenseEntity::class, CategoryEntity::class, RecurringOccurrenceEntity::class, BackupMetadataEntity::class],
    version = 4,
    exportSchema = true
)
abstract class PaisaDatabase : androidx.room.RoomDatabase() {
    abstract fun dao(): PaisaDao
    companion object {
        @Volatile private var INSTANCE: PaisaDatabase? = null
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN transferGroupId TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE recurring_rules ADD COLUMN amountMinor INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE recurring_rules ADD COLUMN currency TEXT NOT NULL DEFAULT 'INR'")
                db.execSQL("ALTER TABLE recurring_rules ADD COLUMN accountId INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE recurring_rules ADD COLUMN intervalCount INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE recurring_rules ADD COLUMN nextDueAt INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE recurring_rules ADD COLUMN type TEXT NOT NULL DEFAULT 'EXPENSE'")
                db.execSQL("CREATE TABLE IF NOT EXISTS planned_expenses (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, amountMinor INTEGER NOT NULL, currency TEXT NOT NULL, category TEXT NOT NULL, dueAt INTEGER NOT NULL, accountId INTEGER DEFAULT NULL, note TEXT NOT NULL, completed INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS categories (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, emoji TEXT NOT NULL, parentId INTEGER, type TEXT NOT NULL, archived INTEGER NOT NULL)")
            }
        }
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE recurring_rules ADD COLUMN autoPost INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE recurring_rules ADD COLUMN anchorDay INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS recurring_occurrences (ruleId INTEGER NOT NULL, dueDay INTEGER NOT NULL, PRIMARY KEY(ruleId, dueDay))")
            }
        }
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS backup_metadata (name TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(name))")
            }
        }
        fun get(context: android.content.Context): PaisaDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: androidx.room.Room.databaseBuilder(
                    context.applicationContext, PaisaDatabase::class.java, "paisa.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build().also { INSTANCE = it }
            }
    }
}