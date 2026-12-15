package com.paisa.premium

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import java.time.LocalDate
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.paisa.premium.data.AccountEntity
import com.paisa.premium.data.CategoryEntity
import com.paisa.premium.data.TransactionEntity
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

internal data class BudgetLimit(val currency: String, val category: String?, val limit: Long)
internal data class SavingsGoal(val id: String, val title: String, val currency: String, val target: Long, val saved: Long, val emoji: String = "🎯", val due: String = "")
internal data class InsightSettings(val budgets: List<BudgetLimit>, val goals: List<SavingsGoal>)
private val initialInsights = InsightSettings(listOf(BudgetLimit("INR", null, 300000)), emptyList())

internal fun readInsights(prefs: SharedPreferences): InsightSettings = decodeInsights(prefs.getString("settings", null))

internal fun decodeInsights(raw: String?): InsightSettings {
    if (raw == null) return initialInsights
    val root = JSONObject(raw)
    require(root.optInt("version", 1) == 1)
    val budgets = root.getJSONArray("budgets")
    val goals = root.getJSONArray("goals")
    return InsightSettings(
        List(budgets.length()) { i ->
            val x = budgets.getJSONObject(i)
            BudgetLimit(x.getString("currency"), if (x.isNull("category")) null else x.getString("category"), x.getLong("limit"))
        },
        List(goals.length()) { i ->
            val x = goals.getJSONObject(i)
            SavingsGoal(x.getString("id"), x.getString("title"), x.getString("currency"), x.getLong("target"), x.getLong("saved"), x.optString("emoji", "🎯"), x.optString("due", ""))
        }
    ).also { settings ->
        require(settings.budgets.all { it.limit > 0 && it.currency.isNotBlank() })
        require(settings.goals.all { it.target > 0 && it.saved >= 0 && it.currency.isNotBlank() })
    }
}

internal fun writeInsights(prefs: SharedPreferences, settings: InsightSettings) {
    val budgets = JSONArray()
    settings.budgets.forEach { b -> budgets.put(JSONObject().put("currency", b.currency)
        .put("category", b.category ?: JSONObject.NULL).put("limit", b.limit)) }
    val goals = JSONArray()
    settings.goals.forEach { g -> goals.put(JSONObject().put("id", g.id).put("title", g.title)
        .put("currency", g.currency).put("target", g.target).put("saved", g.saved).put("emoji", g.emoji).put("due", g.due)) }
    prefs.edit().putString("settings", JSONObject().put("version", 1).put("budgets", budgets).put("goals", goals).toString()).apply()
}

private fun monthLabel(month: YearMonth) = month.format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.getDefault()))
private fun amountText(value: Long) = BigDecimal.valueOf(value, 2).toPlainString()
private fun sameBudget(a: BudgetLimit, b: BudgetLimit) = a.currency == b.currency &&
    a.category?.let(::phase3CategoryKey) == b.category?.let(::phase3CategoryKey)

@Composable
fun InsightsPage(accounts: List<AccountEntity>, transactions: List<TransactionEntity>, categories: List<CategoryEntity>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("paisa_insights_v1", 0) }
    val loaded = remember(prefs) { runCatching { readInsights(prefs) } }
    if (loaded.isFailure) {
        Column(modifier.fillMaxSize().padding(20.dp)) {
            Text("Insights settings could not be read.", style = MaterialTheme.typography.titleLarge)
            Text("Your transaction database is untouched. Settings have not been overwritten.")
        }
        return
    }
    var settings by remember(prefs) { mutableStateOf(loaded.getOrThrow()) }
    fun save(next: InsightSettings) { writeInsights(prefs, next); settings = next }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val current = YearMonth.from(today)
    var month by remember { mutableStateOf(current) }
    val currencies = (listOf("INR") + accounts.map { it.currency } + transactions.map { it.currency } +
        settings.budgets.map { it.currency } + settings.goals.map { it.currency }).map(::phase3Currency)
        .filter { it.isNotBlank() }.distinct().sorted()
    var currency by remember { mutableStateOf(accounts.firstOrNull()?.currency?.let(::phase3Currency) ?: "INR") }
    var currencyMenu by remember { mutableStateOf(false) }
    var selectedCategory by remember(month, currency) { mutableStateOf<String?>(null) }
    var selectedTrend by remember(month, currency) { mutableStateOf<YearMonth?>(null) }
    var budgetDialog by remember { mutableStateOf(false) }
    var editBudget by remember { mutableStateOf<BudgetLimit?>(null) }
    var deleteBudget by remember { mutableStateOf<BudgetLimit?>(null) }
    var goalDialog by remember { mutableStateOf(false) }
    var editGoal by remember { mutableStateOf<SavingsGoal?>(null) }
    var deleteGoal by remember { mutableStateOf<SavingsGoal?>(null) }
    val summary = remember(transactions, currency, month, zone) { phase3Summary(transactions, currency, month, zone) }
    val previous = remember(transactions, currency, month, zone) { phase3Summary(transactions, currency, month.minusMonths(1), zone) }
    val trend = remember(transactions, currency, month, zone) {
        (5 downTo 0).map { offset -> month.minusMonths(offset.toLong()).let { it to phase3Summary(transactions, currency, it, zone) } }
    }
    val budgetOptions = (categories.filter { it.type != "INCOME" }.map { it.name } +
        transactions.filter { it.type == "EXPENSE" && phase3Currency(it.currency) == currency }.map { it.category } +
        settings.budgets.filter { it.currency == currency }.mapNotNull { it.category })
        .map(::phase3Category).distinctBy(::phase3CategoryKey).sorted()
    val budgets = settings.budgets.filter { it.currency == currency }.sortedBy { it.category ?: "" }
    val totalBudget = budgets.firstOrNull { it.category == null }
    val goals = settings.goals.filter { it.currency == currency }

    LazyColumn(modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 16.dp)) {
        item {
            Text("Insights", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("Budgets, spending and savings", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { month = month.minusMonths(1) }) { Text("‹ Prev") }
                Text(monthLabel(month), fontWeight = FontWeight.SemiBold)
                TextButton(enabled = month < current, onClick = { month = month.plusMonths(1) }) { Text("Next ›") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    OutlinedButton(onClick = { currencyMenu = true }) { Text("Currency: $currency ▾") }
                    DropdownMenu(expanded = currencyMenu, onDismissRequest = { currencyMenu = false }) {
                        currencies.forEach { code -> DropdownMenuItem(text = { Text(code) }, onClick = { currency = code; currencyMenu = false }) }
                    }
                }
                TextButton(onClick = { month = current }) { Text("This month") }
            }
        }
        item {
            InsightCard("Monthly cash flow") {
                if (summary.income == Long.MAX_VALUE || summary.expense == Long.MAX_VALUE) {
                    Text("Totals exceed or reach the supported amount range; figures are capped.", color = MaterialTheme.colorScheme.error)
                }
                InsightValue("Income", formatMoney(summary.income, currency))
                InsightValue("Expenses", formatMoney(summary.expense, currency))
                InsightValue("Net income − expenses", formatMoney(summary.net, currency))
                Text("Transfers are excluded. Includes transaction history from archived accounts.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            InsightCard("Budget limits") {
                Text("Recurring monthly limits; historical months use today's limits. Category limits are not added to the overall limit.", style = MaterialTheme.typography.bodySmall)
                if (budgets.isEmpty()) Text("No budget set for $currency.")
                budgets.forEach { budget ->
                    val spent = if (budget.category == null) summary.expense else summary.categories.firstOrNull { phase3CategoryKey(it.first) == phase3CategoryKey(budget.category) }?.second ?: 0L
                    Text(budget.category ?: "Overall monthly budget", fontWeight = FontWeight.SemiBold)
                    BudgetProgress(spent, budget.limit)
                    InsightValue("Spent / limit", "${formatMoney(spent, currency)} / ${formatMoney(budget.limit, currency)}")
                    val difference = budget.limit - spent
                    val remainingDays = phase3RemainingDays(month, today)
                    if (budget.category == null && remainingDays > 0) {
                        InsightValue("Daily remaining allowance", formatMoney(difference.coerceAtLeast(0) / remainingDays, currency))
                    }
                    Text(if (difference >= 0) "Remaining: ${formatMoney(difference, currency)}" else "Over budget: ${formatMoney(-difference, currency)}", color = if (difference < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                    Row {
                        TextButton(onClick = { editBudget = budget; budgetDialog = true }) { Text("Edit") }
                        TextButton(onClick = { deleteBudget = budget }) { Text("Remove") }
                    }
                    HorizontalDivider()
                }
                Button(onClick = { editBudget = null; budgetDialog = true }) { Text("Set budget") }
            }
        }
        item {
            InsightCard("Category spending") {
                if (summary.expense <= 0 || summary.categories.isEmpty()) Text("No expenses for this month.")
                else {
                    CategoryDonut(summary.categories, selectedCategory)
                    summary.categories.forEachIndexed { index, (label, value) ->
                    val selected = selectedCategory == phase3CategoryKey(label)
                    Surface(color = if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth().clickable { selectedCategory = if (selected) null else phase3CategoryKey(label) }) {
                        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            InsightValue(label, formatMoney(value, currency))
                            InsightProgress(value, summary.expense, phase3ChartColors[index % phase3ChartColors.size])
                            Text("${(value.toDouble() / summary.expense * 100).toInt()}% of expenses", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                }
                selectedCategory?.let { key ->
                    val matching = summary.entries.filter { it.type == "EXPENSE" && phase3CategoryKey(it.category) == key }.sortedByDescending { it.occurredAt }
                    if (matching.isNotEmpty()) {
                        Text("${matching.size} matching expense(s) · latest 10", fontWeight = FontWeight.SemiBold)
                        matching.take(10).forEach { t ->
                            val day = Instant.ofEpochMilli(t.occurredAt).atZone(zone).toLocalDate().toString()
                            InsightValue("$day · ${t.note.ifBlank { t.category }}", formatMoney(t.amountMinor, currency))
                        }
                    }
                }
            }
        }
        item {
            InsightCard("Six-month income and spending") {
                val max = trend.maxOf { maxOf(it.second.expense, it.second.income) }.coerceAtLeast(1L)
                trend.forEach { (m, data) ->
                    val active = selectedTrend == m
                    Surface(color = if (active) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth().clickable { selectedTrend = if (active) null else m }) {
                        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            InsightValue(monthLabel(m), formatMoney(data.expense, currency))
                            InsightProgress(data.expense, max)
                            InsightValue("Income", formatMoney(data.income, currency))
                            InsightProgress(data.income, max, MaterialTheme.colorScheme.secondary)
                            if (active) {
                                InsightValue("Net", formatMoney(data.net, currency))
                            }
                        }
                    }
                }
                Text("Tap a month to expand net cash flow. Income and expense bars share a scale.", style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            InsightCard("Daily spending") {
                val daily = summary.entries.filter { it.type == "EXPENSE" }.groupBy {
                    Instant.ofEpochMilli(it.occurredAt).atZone(zone).dayOfMonth
                }.mapValues { (_, entries) -> phase3Total(entries.map { it.amountMinor }) }
                val days = if (month == current) today.dayOfMonth else month.lengthOfMonth()
                val maximum = daily.values.maxOrNull()?.coerceAtLeast(1L) ?: 1L
                val barColor = MaterialTheme.colorScheme.primary
                Canvas(Modifier.fillMaxWidth().height(84.dp)) {
                    val slot = size.width / month.lengthOfMonth()
                    (1..month.lengthOfMonth()).forEach { day ->
                        val h = ((daily[day] ?: 0L).toDouble() / maximum * size.height).toFloat()
                        if (h > 0f) drawRect(barColor, Offset((day - 1) * slot + slot * .15f, size.height - h), Size(slot * .7f, h))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("1"); Text("15"); Text(month.lengthOfMonth().toString())
                }
                InsightValue("Average per day", formatMoney(summary.expense / days.coerceAtLeast(1), currency))
                daily.toSortedMap().forEach { (day, spent) -> InsightValue("Day $day", formatMoney(spent, currency)) }
            }
        }
        item {
            InsightCard("Spending observations") {
                if (previous.expense > 0) {
                    val delta = (summary.expense.toDouble() - previous.expense) / previous.expense * 100
                    Text(if (delta == 0.0) "Recorded expenses match the previous calendar month." else "Expenses are ${String.format(Locale.getDefault(), "%.1f", kotlin.math.abs(delta))}% ${if (delta > 0) "higher" else "lower"} than the previous calendar month.")
                    if (month == current) Text("This month is incomplete; the comparison is not like-for-like.", style = MaterialTheme.typography.bodySmall)
                } else Text("No expenses in the previous month to calculate a percentage change.")
                summary.categories.firstOrNull()?.let { Text("Largest category: ${it.first} · ${formatMoney(it.second, currency)}") }
                if (totalBudget != null && totalBudget.limit > 0 && summary.expense >= totalBudget.limit) Text("Your overall monthly budget has been reached or exceeded.", color = MaterialTheme.colorScheme.error)
                else if (totalBudget != null && totalBudget.limit > 0 && summary.expense.toDouble() / totalBudget.limit >= 0.8) Text("You have used at least 80% of your overall monthly budget.")
                if (summary.net < 0) Text("Recorded expenses exceed recorded income for this month.")
            }
        }
        item {
            InsightCard("Savings goals") {
                Text("Manually tracked amounts. Goals do not move money or change account balances.", style = MaterialTheme.typography.bodySmall)
                if (goals.isEmpty()) Text("No savings goals for $currency.")
                goals.forEach { goal ->
                    Text("${goal.emoji} ${goal.title}", fontWeight = FontWeight.SemiBold)
                    if (goal.due.isNotBlank()) Text("Target date: ${goal.due}")
                    Text("${String.format(Locale.getDefault(), "%.0f", goal.saved.toDouble() / goal.target.coerceAtLeast(1) * 100)}% saved")
                    InsightProgress(goal.saved, goal.target)
                    InsightValue("Saved / target", "${formatMoney(goal.saved, currency)} / ${formatMoney(goal.target, currency)}")
                    Text(if (goal.saved >= goal.target) "Goal reached" else "Remaining: ${formatMoney(goal.target - goal.saved, currency)}")
                    Row {
                        TextButton(onClick = { editGoal = goal; goalDialog = true }) { Text("Edit / update saved") }
                        TextButton(onClick = { deleteGoal = goal }) { Text("Remove") }
                    }
                    HorizontalDivider()
                }
                Button(onClick = { editGoal = null; goalDialog = true }) { Text("New goal") }
            }
        }
    }
    if (budgetDialog) BudgetEditor(currency, editBudget, budgetOptions, onDismiss = { budgetDialog = false }) { budget ->
        val old = editBudget
        save(settings.copy(budgets = settings.budgets.filterNot { sameBudget(it, budget) || (old != null && sameBudget(it, old)) } + budget))
        budgetDialog = false
    }
    if (goalDialog) GoalEditor(currency, editGoal, onDismiss = { goalDialog = false }) { goal ->
        save(settings.copy(goals = settings.goals.filterNot { it.id == goal.id } + goal)); goalDialog = false
    }
    deleteBudget?.let { budget -> AlertDialog(onDismissRequest = { deleteBudget = null }, title = { Text("Remove budget?") }, text = { Text("Transactions are not affected.") }, confirmButton = { TextButton(onClick = { save(settings.copy(budgets = settings.budgets.filterNot { sameBudget(it, budget) })); deleteBudget = null }) { Text("Remove") } }, dismissButton = { TextButton(onClick = { deleteBudget = null }) { Text("Cancel") } }) }
    deleteGoal?.let { goal -> AlertDialog(onDismissRequest = { deleteGoal = null }, title = { Text("Remove savings goal?") }, text = { Text("Account balances are not affected.") }, confirmButton = { TextButton(onClick = { save(settings.copy(goals = settings.goals.filterNot { it.id == goal.id })); deleteGoal = null }) { Text("Remove") } }, dismissButton = { TextButton(onClick = { deleteGoal = null }) { Text("Cancel") } }) }
}

@Composable
private fun InsightCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun InsightValue(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun InsightProgress(value: Long, target: Long, color: Color = MaterialTheme.colorScheme.primary) {
    val fraction = if (target > 0) (value.toDouble() / target).coerceIn(0.0, 1.0).toFloat() else 0f
    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(8.dp), color = color)
}

@Composable
private fun BudgetProgress(spent: Long, limit: Long) {
    val status = phase3BudgetStatus(spent, limit)
    val color = when (status) {
        "Over budget" -> MaterialTheme.colorScheme.error
        "Near limit" -> Color(0xFFFFA06B)
        "Watch spending" -> Color(0xFFF2C66D)
        else -> MaterialTheme.colorScheme.primary
    }
    InsightProgress(spent, limit, color)
    val percent = if (limit > 0) spent.toDouble() / limit * 100 else 0.0
    Text("${String.format(Locale.getDefault(), "%.1f", percent)}% · $status", color = color)
}

private val phase3ChartColors = listOf(Color(0xFF20C997), Color(0xFFF2C66D), Color(0xFF76A9FA), Color(0xFFD8A5EE), Color(0xFFF28B82), Color(0xFF86DDD0))

@Composable
private fun CategoryDonut(categories: List<Pair<String, Long>>, selected: String?) {
    val total = categories.sumOf { it.second.toDouble() }
    if (total <= 0) return
    Canvas(Modifier.fillMaxWidth().height(136.dp)) {
        val diameter = minOf(size.width, size.height) * .80f
        val origin = Offset((size.width - diameter) / 2, (size.height - diameter) / 2)
        var start = -90f
        categories.forEachIndexed { index, (label, value) ->
            val sweep = (value.toDouble() / total * 360).toFloat()
            val active = selected == null || phase3CategoryKey(label) == selected
            drawArc(phase3ChartColors[index % phase3ChartColors.size].copy(alpha = if (active) 1f else .25f), start, sweep, false, origin, Size(diameter, diameter), style = Stroke(width = 16.dp.toPx()))
            start += sweep
        }
    }
    Text("Select a category below to highlight its segment and view expenses.", style = MaterialTheme.typography.bodySmall)
}

@Composable
fun DashboardBudgetPreview(accounts: List<AccountEntity>, transactions: List<TransactionEntity>, onOpenInsights: () -> Unit) {
    val context = LocalContext.current
    val settings = remember(context) { runCatching { readInsights(context.getSharedPreferences("paisa_insights_v1", 0)) }.getOrNull() }
    val zone = ZoneId.systemDefault()
    val currency = accounts.firstOrNull()?.currency?.let(::phase3Currency) ?: "INR"
    val limit = settings?.budgets?.firstOrNull { it.currency == currency && it.category == null }?.limit
    val currentMonth = YearMonth.now(zone)
    val spent = remember(transactions, currency, currentMonth, zone) { phase3Summary(transactions, currency, currentMonth, zone).expense }
    if (limit != null && limit > 0) {
        Text(formatMoney(limit, currency), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        BudgetProgress(spent, limit)
    } else Text(if (settings == null) "Settings unavailable" else "No $currency budget")
    TextButton(onClick = onOpenInsights) { Text("View budgets") }
}

@Composable
private fun BudgetEditor(currency: String, budget: BudgetLimit?, options: List<String>, onDismiss: () -> Unit, onSave: (BudgetLimit) -> Unit) {
    var category by remember { mutableStateOf(budget?.category ?: "") }
    var amount by remember { mutableStateOf(budget?.limit?.let(::amountText) ?: "") }
    var menu by remember { mutableStateOf(false) }
    val parsed = phase3Amount(amount)
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Monthly budget · $currency") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Leave category blank for the overall monthly limit. Use the saved transaction category name for a category limit.")
            OutlinedTextField(category, { category = it }, label = { Text("Category (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Box {
                TextButton(onClick = { menu = true }) { Text("Choose category ▾") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Overall budget") }, onClick = { category = ""; menu = false })
                    options.forEach { option -> DropdownMenuItem(text = { Text(option) }, onClick = { category = option; menu = false }) }
                }
            }
            OutlinedTextField(amount, { amount = it }, label = { Text("Monthly limit") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
            Text("Saving replaces any existing limit for this currency and category.", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(enabled = parsed != null && parsed > 0, onClick = { parsed?.let { onSave(BudgetLimit(currency, category.trim().takeIf { it.isNotBlank() }, it)) } }) { Text("Save") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun GoalEditor(currency: String, goal: SavingsGoal?, onDismiss: () -> Unit, onSave: (SavingsGoal) -> Unit) {
    var title by remember { mutableStateOf(goal?.title ?: "") }
    var target by remember { mutableStateOf(goal?.target?.let(::amountText) ?: "") }
    var saved by remember { mutableStateOf(goal?.saved?.let(::amountText) ?: "0") }
    var emoji by remember { mutableStateOf(goal?.emoji ?: "🎯") }
    var due by remember { mutableStateOf(goal?.due ?: "") }
    var adjustment by remember { mutableStateOf("") }
    val validDue = due.isBlank() || runCatching { LocalDate.parse(due.trim()) }.isSuccess
    val targetValue = phase3Amount(target)
    val savedValue = phase3Amount(saved)
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Savings goal · $currency") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(title, { title = it }, label = { Text("Goal name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(emoji, { emoji = it }, label = { Text("Goal icon / emoji") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(due, { due = it }, label = { Text("Target date (YYYY-MM-DD, optional)") }, isError = !validDue, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(target, { target = it }, label = { Text("Target amount") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(saved, { saved = it }, label = { Text("Total saved so far") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(adjustment, { adjustment = it }, label = { Text("Contribution amount") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
            val change = phase3Amount(adjustment)
            Row {
                TextButton(enabled = savedValue != null && change != null && change > 0 && savedValue <= Long.MAX_VALUE - change, onClick = {
                    if (savedValue != null && change != null) saved = amountText(savedValue + change)
                    adjustment = ""
                }) { Text("Add") }
                TextButton(enabled = savedValue != null && change != null && change > 0 && change <= savedValue, onClick = {
                    if (savedValue != null && change != null) saved = amountText(savedValue - change)
                    adjustment = ""
                }) { Text("Subtract") }
            }
            Text("Save to confirm. These changes never affect account balances.", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(enabled = title.isNotBlank() && targetValue != null && targetValue > 0 && savedValue != null && validDue, onClick = {
        if (targetValue != null && savedValue != null) onSave(SavingsGoal(goal?.id ?: UUID.randomUUID().toString(), title.trim(), currency, targetValue, savedValue, emoji.trim().ifBlank { "🎯" }, due.trim()))
    }) { Text("Save") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
