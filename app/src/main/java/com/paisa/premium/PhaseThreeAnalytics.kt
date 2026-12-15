package com.paisa.premium

import com.paisa.premium.data.TransactionEntity
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

// The existing app stores every monetary amount as hundredths of a currency unit.
// Retain that convention, including for currencies with different ISO minor units.
internal fun phase3Amount(text: String): Long? = try {
    text.trim().takeIf { it.matches(Regex("[0-9]{1,17}(\\.[0-9]{1,2})?")) }
        ?.let { BigDecimal(it).movePointRight(2).longValueExact() }?.takeIf { it >= 0 }
} catch (_: Exception) { null }

internal fun phase3Currency(value: String) = value.trim().uppercase(Locale.ROOT)
internal fun phase3Category(value: String) = value.trim().ifBlank { "Other" }
internal fun phase3CategoryKey(value: String) = phase3Category(value).lowercase(Locale.ROOT)
internal fun phase3Month(timestamp: Long, zone: ZoneId): YearMonth =
    YearMonth.from(Instant.ofEpochMilli(timestamp).atZone(zone))

internal fun phase3Total(values: Iterable<Long>): Long = values.fold(BigInteger.ZERO) { sum, value ->
    sum + BigInteger.valueOf(value.coerceAtLeast(0L))
}.min(BigInteger.valueOf(Long.MAX_VALUE)).toLong()

internal fun phase3RemainingDays(month: YearMonth, today: LocalDate): Int =
    if (YearMonth.from(today) == month) month.lengthOfMonth() - today.dayOfMonth + 1 else 0

internal fun phase3BudgetStatus(spent: Long, limit: Long): String {
    if (limit <= 0) return "No limit"
    val percent = BigInteger.valueOf(spent).multiply(BigInteger.valueOf(100))
    val cap = BigInteger.valueOf(limit)
    return when {
        percent > cap.multiply(BigInteger.valueOf(100)) -> "Over budget"
        percent >= cap.multiply(BigInteger.valueOf(90)) -> "Near limit"
        percent >= cap.multiply(BigInteger.valueOf(70)) -> "Watch spending"
        else -> "On track"
    }
}

internal data class Phase3Month(
    val income: Long,
    val expense: Long,
    val categories: List<Pair<String, Long>>,
    val entries: List<TransactionEntity>
) { val net: Long get() = income - expense }

internal fun phase3Summary(
    transactions: List<TransactionEntity>, currency: String, month: YearMonth, zone: ZoneId
): Phase3Month {
    val entries = transactions.filter {
        it.amountMinor >= 0 &&
        phase3Currency(it.currency) == phase3Currency(currency) &&
            phase3Month(it.occurredAt, zone) == month &&
            (it.type == "INCOME" || it.type == "EXPENSE")
    }
    val expenses = entries.filter { it.type == "EXPENSE" }
    val categories = expenses.groupBy { phase3CategoryKey(it.category) }.values.map { group ->
        phase3Category(group.first().category) to phase3Total(group.map { it.amountMinor })
    }.sortedByDescending { it.second }
    return Phase3Month(phase3Total(entries.filter { it.type == "INCOME" }.map { it.amountMinor }),
        phase3Total(expenses.map { it.amountMinor }), categories, entries)
}

