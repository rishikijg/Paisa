package com.paisa.premium.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface PaisaDao {
    @Query("SELECT * FROM accounts WHERE archived = 0 ORDER BY id")
    fun accounts(): Flow<List<AccountEntity>>
    @Query("SELECT COUNT(*) FROM accounts")
    suspend fun accountCount(): Int
    @Insert suspend fun addAccount(account: AccountEntity): Long
    @Query("SELECT * FROM transactions ORDER BY occurredAt DESC")
    fun transactions(): Flow<List<TransactionEntity>>
    @Insert suspend fun addTransaction(transaction: TransactionEntity): Long
    @Update suspend fun updateTransaction(transaction: TransactionEntity)
    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteTransaction(id: Long)
    @Query("SELECT * FROM recurring_rules ORDER BY id")
    fun rules(): Flow<List<RecurringRuleEntity>>
    @Query("SELECT COUNT(*) FROM recurring_rules")
    suspend fun ruleCount(): Int
    @Insert suspend fun addRule(rule: RecurringRuleEntity): Long
}
