package com.paisa.premium.data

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
    val occurredAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "recurring_rules")
data class RecurringRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val cadence: String,
    val category: String,
    val details: String = "",
    val enabled: Boolean = true
)

@androidx.room.Database(
    entities = [AccountEntity::class, TransactionEntity::class, RecurringRuleEntity::class],
    version = 1,
    exportSchema = false
)
abstract class PaisaDatabase : androidx.room.RoomDatabase() {
    abstract fun dao(): PaisaDao
    companion object {
        @Volatile private var INSTANCE: PaisaDatabase? = null
        fun get(context: android.content.Context): PaisaDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: androidx.room.Room.databaseBuilder(
                    context.applicationContext, PaisaDatabase::class.java, "paisa.db"
                ).build().also { INSTANCE = it }
            }
    }
}
