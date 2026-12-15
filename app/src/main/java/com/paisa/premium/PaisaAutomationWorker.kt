package com.paisa.premium

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.*
import com.paisa.premium.data.PaisaDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import java.time.DayOfWeek
import java.math.BigInteger
import java.util.concurrent.TimeUnit

internal const val AUTOMATION_PREFS = "paisa_automation_v1"
internal val notificationOptions = listOf(
    "due" to "Upcoming expenses and payments",
    "budget" to "Budget threshold alerts",
    "daily" to "Daily expense recording reminder",
    "weekly" to "Weekly financial summary",
    "monthly" to "Monthly financial summary"
)

internal fun phase4Threshold(spent: Long, limit: Long): Int {
    if (limit <= 0 || spent < 0) return 0
    val percent = BigInteger.valueOf(spent).multiply(BigInteger.valueOf(100))
    val cap = BigInteger.valueOf(limit)
    return when {
        percent > cap.multiply(BigInteger.valueOf(100)) -> 101
        percent >= cap.multiply(BigInteger.valueOf(90)) -> 90
        percent >= cap.multiply(BigInteger.valueOf(70)) -> 70
        else -> 0
    }
}

internal object AutomationSchedule {
    fun start(context: Context) {
        runCatching {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("paisa-periodic-automation",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<PaisaAutomationWorker>(1, TimeUnit.HOURS).build())
            checkNow(context)
        }.onFailure { android.util.Log.w("PaisaAutomation", "Scheduling failed", it) }
    }

    fun checkNow(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork("paisa-automation-now",
            ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<PaisaAutomationWorker>().build())
    }
}

class PaisaAutomationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = backupMutex.withLock {
        try {
            val db = PaisaDatabase.get(applicationContext)
            recoverPendingRestore(applicationContext, db)
            val prefs = applicationContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean("restoreHold", false)) return@withLock Result.success()
            val now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            phase4ProcessDue(db, now, zone)
            if (notificationOptions.any { prefs.getBoolean(it.first, false) }) sendReminders(db, prefs, now, zone)
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            android.util.Log.w("PaisaAutomation", "Automation check failed", e)
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    private suspend fun sendReminders(db: PaisaDatabase, prefs: SharedPreferences, now: Long, zone: ZoneId) {
        val context = applicationContext
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        if (!manager.areNotificationsEnabled()) return
        notificationOptions.forEach { (key, title) ->
            manager.createNotificationChannel(NotificationChannel("paisa_" + key, title, NotificationManager.IMPORTANCE_DEFAULT))
        }
        val dateTime = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), zone)
        val today = dateTime.toLocalDate()
        val month = YearMonth.from(today)
        val dao = db.dao()
        val tx = dao.transactions().first()
        val showAmounts = prefs.getBoolean("showAmounts", false)
        fun notify(kind: String, key: String, bucket: String, title: String, message: String) {
            if (!prefs.getBoolean(kind, false)) return
            val marker = "sent:" + kind + ":" + key
            if (prefs.getString(marker, null) == bucket) return
            val channel = "paisa_" + kind
            if (manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) return
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(context, channel)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title)
                .setContentText(message).setStyle(Notification.BigTextStyle().bigText(message))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build()
            manager.notify(kind + ":" + key, 1, notification)
            prefs.edit().putString(marker, bucket).commit()
        }
        if (prefs.getBoolean("due", false)) {
            val upcoming = today.plusDays(prefs.getInt("leadDays", 3).coerceIn(0, 7).toLong())
            dao.automationRules().filter { it.enabled }.forEach { rule ->
                val due = rule.nextDueAt?.let { phase4Date(it, zone) } ?: return@forEach
                if (due <= upcoming) {
                    val status = if (due < today) "Overdue" else if (due == today) "Due today" else "Upcoming"
                    notify("due", "rule:" + rule.id, due.toString() + ":" + status, "Recurring reminder",
                        if (showAmounts) rule.title + " · " + status + if (rule.amountMinor > 0) " · " + formatMoney(rule.amountMinor, rule.currency) else ""
                        else "A recurring item is " + status.lowercase() + ". Open Paisa to review.")
                }
            }
            dao.plannedExpenses().first().filter { !it.completed }.forEach { plan ->
                val due = phase4Date(plan.dueAt, zone)
                if (due <= upcoming) {
                    val status = if (due < today) "Overdue" else if (due == today) "Due today" else "Upcoming"
                    notify("due", "plan:" + plan.id, due.toString() + ":" + status, "Planned expense",
                        if (showAmounts) plan.title + " · " + status + " · " + formatMoney(plan.amountMinor, plan.currency)
                        else "A planned expense is " + status.lowercase() + ". Open Paisa to review.")
                }
            }
        }
        if (prefs.getBoolean("budget", false)) {
            val settings = runCatching { readInsights(context.getSharedPreferences("paisa_insights_v1", 0)) }.getOrNull()
            settings?.budgets?.forEach { budget ->
                val summary = phase3Summary(tx, budget.currency, month, zone)
                val spent = if (budget.category == null) summary.expense else summary.categories
                    .firstOrNull { phase3CategoryKey(it.first) == phase3CategoryKey(budget.category) }?.second ?: 0L
                val level = phase4Threshold(spent, budget.limit)
                val key = budget.currency + ":" + (budget.category?.let(::phase3CategoryKey) ?: "<overall>")
                if (level > 0) {
                    val marker = "budget-level:" + key
                    val old = prefs.getString(marker, "") ?: ""
                    val oldLevel = if (old.startsWith(month.toString() + ":")) old.substringAfterLast(":").toIntOrNull() ?: 0 else 0
                    if (level > oldLevel) {
                        val status = if (level == 101) "Over budget" else if (level == 90) "Near budget limit" else "Budget at 70% or more"
                        notify("budget", key, month.toString() + ":" + level, status,
                            if (showAmounts) (budget.category ?: "Overall") + " · " + formatMoney(spent, budget.currency) + " / " + formatMoney(budget.limit, budget.currency)
                            else "Open Insights to review spending.")
                        if (prefs.getString("sent:budget:" + key, null) == month.toString() + ":" + level)
                            prefs.edit().putString(marker, month.toString() + ":" + level).commit()
                    }
                }
            }
        }
        val hour = prefs.getInt("dailyHour", 20).coerceIn(0, 23)
        if (dateTime.hour >= hour && tx.none { it.type == "EXPENSE" && phase4Date(it.occurredAt, zone) == today }) {
            notify("daily", "entry", today.toString(), "Record today's expenses", "No expense recorded today. Add one if needed.")
        }
        fun summary(kind: String, start: LocalDate, end: LocalDate) {
            if (!prefs.getBoolean(kind, false)) return
            val entries = tx.filter { it.type in listOf("INCOME", "EXPENSE") && phase4Date(it.occurredAt, zone) >= start && phase4Date(it.occurredAt, zone) < end }
            val lines = entries.groupBy { it.currency }.toSortedMap().map { (currency, records) ->
                val income = phase3Total(records.filter { it.type == "INCOME" }.map { it.amountMinor })
                val expense = phase3Total(records.filter { it.type == "EXPENSE" }.map { it.amountMinor })
                currency + ": in " + formatMoney(income, currency) + " · out " + formatMoney(expense, currency)
            }
            notify(kind, "summary", start.toString(), if (kind == "weekly") "Last week's summary" else "Last month's summary",
                if (showAmounts) lines.joinToString("\n").ifBlank { "No recorded income or expenses." } else "Open Paisa to review your financial activity.")
        }
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        summary("weekly", monday.minusWeeks(1), monday)
        summary("monthly", month.minusMonths(1).atDay(1), month.atDay(1))
    }
}
