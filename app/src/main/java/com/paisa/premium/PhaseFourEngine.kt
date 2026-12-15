package com.paisa.premium

import androidx.room.withTransaction
import com.paisa.premium.data.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

internal fun phase4Date(millis: Long, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

internal fun phase4Millis(date: LocalDate, zone: ZoneId): Long =
    date.atStartOfDay(zone).toInstant().toEpochMilli()

// Maintain the original day of month, including Jan 31 -> Feb 28 -> Mar 31.
internal fun phase4Advance(date: LocalDate, cadence: String, interval: Int, anchor: Int, steps: Long = 1): LocalDate? {
    if (interval !in 1..99 || steps < 0) return null
    return runCatching {
        if (steps == 0L) return date
        val n = Math.multiplyExact(interval.toLong(), steps)
        when (cadence.lowercase(Locale.ROOT)) {
            "daily" -> date.plusDays(n)
            "weekly" -> date.plusWeeks(n)
            "monthly" -> date.plusMonths(n).let { it.withDayOfMonth(anchor.coerceIn(1, it.lengthOfMonth())) }
            "yearly" -> date.plusYears(n).let { it.withDayOfMonth(anchor.coerceIn(1, it.lengthOfMonth())) }
            else -> null
        }
    }.getOrNull()
}

internal fun phase4FirstOnOrAfter(date: LocalDate, today: LocalDate, cadence: String, interval: Int, anchor: Int): LocalDate? {
    if (interval !in 1..99) return null
    if (!date.isBefore(today)) return date
    val distance = when (cadence.lowercase(Locale.ROOT)) {
        "daily" -> ChronoUnit.DAYS.between(date, today)
        "weekly" -> ChronoUnit.WEEKS.between(date, today)
        "monthly" -> ChronoUnit.MONTHS.between(date.withDayOfMonth(1), today.withDayOfMonth(1))
        "yearly" -> (today.year - date.year).toLong()
        else -> return null
    }
    val steps = (distance / interval).coerceAtLeast(0)
    val candidate = phase4Advance(date, cadence, interval, anchor, steps) ?: return null
    return if (candidate.isBefore(today)) phase4Advance(date, cadence, interval, anchor, steps + 1) else candidate
}

internal fun phase4CanPost(rule: RecurringRuleEntity, account: AccountEntity?): Boolean =
    rule.autoPost && rule.enabled && rule.amountMinor in 1..1_000_000_000_000L &&
        account != null && !account.archived && account.id == rule.accountId &&
        account.currency == rule.currency && rule.type in listOf("EXPENSE", "INCOME") &&
        rule.intervalCount in 1..99 && rule.nextDueAt != null &&
        rule.cadence.lowercase(Locale.ROOT) in listOf("daily", "weekly", "monthly", "yearly")

// On explicit activation/resume, never backfill dates from before the user opted in.
internal fun phase4PrepareEdit(value: RecurringRuleEntity, previous: RecurringRuleEntity?, current: RecurringRuleEntity?, today: LocalDate, zone: ZoneId): RecurringRuleEntity {
    var next = value
    if (previous != null && current != null) {
        // The worker may have advanced a date while the edit dialog was open.
        if (value.nextDueAt == previous.nextDueAt) next = next.copy(nextDueAt = current.nextDueAt)
        if (value.enabled == previous.enabled) next = next.copy(enabled = current.enabled)
        if (value.autoPost == previous.autoPost) next = next.copy(autoPost = current.autoPost)
    }
    val due = next.nextDueAt?.let { phase4Date(it, zone) } ?: return next.copy(autoPost = false)
    val changedDate = previous == null || value.nextDueAt != previous.nextDueAt
    val anchor = if (changedDate) due.dayOfMonth else (current?.anchorDay ?: next.anchorDay).takeIf { it in 1..31 } ?: due.dayOfMonth
    next = next.copy(anchorDay = anchor)
    if (next.autoPost && next.enabled && (previous == null || current?.autoPost != true || current?.enabled != true || changedDate)) {
        val first = phase4FirstOnOrAfter(due, today, next.cadence, next.intervalCount, anchor)
        next = if (first == null) next.copy(autoPost = false) else next.copy(nextDueAt = phase4Millis(first, zone))
    }
    return next
}

internal suspend fun phase4ProcessDue(db: PaisaDatabase, now: Long, zone: ZoneId = ZoneId.systemDefault()): Int {
    val today = phase4Date(now, zone)
    val dao = db.dao()
    var posted = 0
    // A bounded batch per rule avoids long transactions. More missed dates are handled next run.
    for (id in dao.automationRules().filter { it.enabled && it.autoPost }.map { it.id }) {
        posted += db.withTransaction {
            var rule = dao.ruleById(id) ?: return@withTransaction 0
            val account = rule.accountId?.let { dao.activeAccount(it) }
            if (!phase4CanPost(rule, account)) return@withTransaction 0
            var due = phase4Date(rule.nextDueAt!!, zone)
            val anchor = rule.anchorDay.takeIf { it in 1..31 } ?: due.dayOfMonth
            var count = 0
            repeat(31) {
                if (due.isAfter(today)) return@withTransaction count
                val next = phase4Advance(due, rule.cadence, rule.intervalCount, anchor)
                    ?: return@withTransaction count
                if (!next.isAfter(due)) return@withTransaction count
                if (dao.claimOccurrence(RecurringOccurrenceEntity(rule.id, due.toEpochDay())) != -1L) {
                    dao.addTransaction(TransactionEntity(
                        accountId = account!!.id, type = rule.type, amountMinor = rule.amountMinor,
                        currency = rule.currency, category = rule.category,
                        note = "Recurring: " + rule.title + if (rule.details.isBlank()) "" else " — " + rule.details,
                        occurredAt = phase4Millis(due, zone)))
                    count++
                }
                rule = rule.copy(nextDueAt = phase4Millis(next, zone), anchorDay = anchor)
                dao.updateRule(rule)
                due = next
            }
            count
        }
    }
    return posted
}
