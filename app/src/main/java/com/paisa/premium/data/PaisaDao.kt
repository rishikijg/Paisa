package com.paisa.premium.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface PaisaDao {
    @Query("SELECT * FROM accounts ORDER BY id") suspend fun backupAccounts(): List<AccountEntity>
    @Query("SELECT * FROM categories ORDER BY id") suspend fun backupCategories(): List<CategoryEntity>
    @Query("SELECT * FROM transactions ORDER BY id") suspend fun backupTransactions(): List<TransactionEntity>
    @Query("SELECT * FROM planned_expenses ORDER BY id") suspend fun backupPlans(): List<PlannedExpenseEntity>
    @Query("SELECT * FROM recurring_occurrences ORDER BY ruleId, dueDay") suspend fun backupOccurrences(): List<RecurringOccurrenceEntity>
    @Query("SELECT value FROM backup_metadata WHERE name = :name") suspend fun backupMetadata(name: String): String?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putBackupMetadata(value: BackupMetadataEntity)
    @Query("DELETE FROM backup_metadata WHERE name = :name") suspend fun deleteBackupMetadata(name: String)
    @Query("DELETE FROM accounts") suspend fun clearAccounts()
    @Query("DELETE FROM transactions") suspend fun clearTransactions()
    @Query("DELETE FROM recurring_rules") suspend fun clearRules()
    @Query("DELETE FROM planned_expenses") suspend fun clearPlans()
    @Query("DELETE FROM categories") suspend fun clearCategories()
    @Query("DELETE FROM recurring_occurrences") suspend fun clearOccurrences()
    @Insert suspend fun restoreOccurrences(values: List<RecurringOccurrenceEntity>)
    @Insert suspend fun restoreAccounts(values: List<AccountEntity>)
    @Insert suspend fun restoreRules(values: List<RecurringRuleEntity>)
    @Insert suspend fun restorePlans(values: List<PlannedExpenseEntity>)
    @Insert suspend fun restoreCategories(values: List<CategoryEntity>)

    @Query("SELECT * FROM accounts WHERE archived = 0 ORDER BY id")
    fun accounts(): Flow<List<AccountEntity>>
    @Query("SELECT COUNT(*) FROM accounts")
    suspend fun accountCount(): Int
    @Insert suspend fun addAccount(account: AccountEntity): Long
    @Update suspend fun updateAccount(account: AccountEntity)
    @Query("UPDATE accounts SET archived = 1 WHERE id = :id")
    suspend fun archiveAccount(id: Long)

    @Query("SELECT * FROM transactions ORDER BY occurredAt DESC")
    fun transactions(): Flow<List<TransactionEntity>>
    @Insert suspend fun addTransaction(transaction: TransactionEntity): Long
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreTransaction(transaction: TransactionEntity)
    @Transaction suspend fun transfer(from: TransactionEntity, to: TransactionEntity) { addTransaction(from); addTransaction(to) }
    @Insert suspend fun addTransactions(transactions: List<TransactionEntity>): List<Long>
    @Update suspend fun updateTransaction(transaction: TransactionEntity)
    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteTransaction(id: Long)
    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun transactionById(id: Long): TransactionEntity?

    @Query("SELECT * FROM recurring_rules ORDER BY id")
    fun rules(): Flow<List<RecurringRuleEntity>>
    @Query("SELECT * FROM recurring_rules ORDER BY id")
    suspend fun automationRules(): List<RecurringRuleEntity>
    @Query("SELECT * FROM recurring_rules WHERE id = :id")
    suspend fun ruleById(id: Long): RecurringRuleEntity?
    @Query("SELECT * FROM accounts WHERE id = :id AND archived = 0")
    suspend fun activeAccount(id: Long): AccountEntity?
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun claimOccurrence(occurrence: RecurringOccurrenceEntity): Long
    @Query("SELECT COUNT(*) FROM recurring_occurrences")
    suspend fun occurrenceCount(): Int
    @Query("SELECT COUNT(*) FROM recurring_rules")
    suspend fun ruleCount(): Int
    @Insert suspend fun addRule(rule: RecurringRuleEntity): Long
    @Update suspend fun updateRule(rule: RecurringRuleEntity)
    @Query("DELETE FROM recurring_rules WHERE id = :id")
    suspend fun deleteRule(id: Long)

    @Query("SELECT * FROM planned_expenses ORDER BY dueAt")
    fun plannedExpenses(): Flow<List<PlannedExpenseEntity>>
    @Insert suspend fun addPlannedExpense(expense: PlannedExpenseEntity): Long
    @Update suspend fun updatePlannedExpense(expense: PlannedExpenseEntity)
    @Query("DELETE FROM planned_expenses WHERE id = :id")
    suspend fun deletePlannedExpense(id: Long)

    @Query("SELECT * FROM categories WHERE archived = 0 ORDER BY parentId, name")
    fun categories(): Flow<List<CategoryEntity>>
    @Insert suspend fun addCategory(category: CategoryEntity): Long
    @Update suspend fun updateCategory(category: CategoryEntity)
    @Query("UPDATE categories SET archived = 1 WHERE id = :id")
    suspend fun archiveCategory(id: Long)
}