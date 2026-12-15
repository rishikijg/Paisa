package com.paisa.premium

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.paisa.premium.data.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesPage(categories: List<CategoryEntity>, onAdd: (CategoryEntity) -> Unit, onArchive: (Long) -> Unit, modifier: Modifier = Modifier) {
    var name by remember { mutableStateOf("") }
    var emoji by remember { mutableStateOf("🏷️") }
    var parentId by remember { mutableStateOf<Long?>(null) }
    var type by remember { mutableStateOf("BOTH") }
    var pendingArchive by remember { mutableStateOf<CategoryEntity?>(null) }
    LazyColumn(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Categories", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Create custom categories and subcategories. Existing transaction labels are preserved.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(name, { name = it }, label = { Text("Category name") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(emoji, { emoji = it }, label = { Text("Emoji") }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(type == "BOTH", { type = "BOTH" }, label = { Text("Both") })
                FilterChip(type == "EXPENSE", { type = "EXPENSE" }, label = { Text("Expense") })
                FilterChip(type == "INCOME", { type = "INCOME" }, label = { Text("Income") })
            }
            var expanded by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(expanded, { expanded = !expanded }) {
                OutlinedTextField(parentId?.let { id -> categories.firstOrNull { it.id == id }?.name } ?: "Top-level category", {}, readOnly = true, label = { Text("Parent (optional)") }, modifier = Modifier.menuAnchor().fillMaxWidth())
                ExposedDropdownMenu(expanded, { expanded = false }) {
                    DropdownMenuItem(text = { Text("Top-level category") }, onClick = { parentId = null; expanded = false })
                    categories.filter { it.parentId == null }.forEach { p -> DropdownMenuItem(text = { Text(p.emoji + " " + p.name) }, onClick = { parentId = p.id; expanded = false }) }
                }
            }
            Button(enabled = name.isNotBlank(), onClick = { onAdd(CategoryEntity(name = name.trim(), emoji = emoji, parentId = parentId, type = type)); name = ""; emoji = "🏷️"; parentId = null }) { Text("Add category") }
        }
        items(categories, key = { it.id }) { c ->
            Card {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(c.emoji + " " + c.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { pendingArchive = c }) { Text("Archive") }
                }
            }
        }
    }
    pendingArchive?.let { category ->
        AlertDialog(
            onDismissRequest = { pendingArchive = null },
            title = { Text("Archive category?") },
            text = { Text("Existing transactions keep their saved category text. This only hides the category from active choices.") },
            confirmButton = { TextButton(onClick = { onArchive(category.id); pendingArchive = null }) { Text("Archive") } },
            dismissButton = { TextButton(onClick = { pendingArchive = null }) { Text("Cancel") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpensePlansPage(
    rules: List<RecurringRuleEntity>, plans: List<PlannedExpenseEntity>, accounts: List<AccountEntity>,
    onAddRule: (RecurringRuleEntity) -> Unit, onUpdateRule: (RecurringRuleEntity, RecurringRuleEntity) -> Unit, onDeleteRule: (Long) -> Unit,
    onAddPlan: (PlannedExpenseEntity) -> Unit, onUpdatePlan: (PlannedExpenseEntity) -> Unit, onDeletePlan: (Long) -> Unit,
    modifier: Modifier = Modifier, onAdvanceReminder: (RecurringRuleEntity) -> Unit = {}
) {
    var ruleEdit by remember { mutableStateOf<RecurringRuleEntity?>(null) }
    var showRule by remember { mutableStateOf(false) }
    var planEdit by remember { mutableStateOf<PlannedExpenseEntity?>(null) }
    var showPlan by remember { mutableStateOf(false) }
    var pendingRuleDelete by remember { mutableStateOf<RecurringRuleEntity?>(null) }
    var pendingPlanDelete by remember { mutableStateOf<PlannedExpenseEntity?>(null) }
    LazyColumn(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("Your plans", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Recurring schedules and one-time planned expenses. Reminders by default. Enable automatic recording only for fixed amounts; no real bank payments are made.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { ruleEdit = null; showRule = true }) { Text("Add recurring") }
                OutlinedButton(onClick = { planEdit = null; showPlan = true }) { Text("Plan expense") }
            }
        }
        item { Text("RECURRING", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
        items(rules, key = { "r" + it.id }) { r ->
            Card {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(r.title, fontWeight = FontWeight.SemiBold)
                    Text(r.category + " · every " + r.intervalCount + " " + r.cadence.lowercase(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (r.amountMinor > 0) Text(formatMoney(r.amountMinor, r.currency), fontWeight = FontWeight.Bold)
                    Text(if (r.autoPost) "Automatic recording" else "Reminder only", color = MaterialTheme.colorScheme.primary)
                    r.nextDueAt?.let { Text("Next: " + SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(it))) }
                    if (r.details.isNotBlank()) Text(r.details)
                    if (!r.autoPost && r.enabled && r.nextDueAt != null) TextButton(onClick = { onAdvanceReminder(r) }) { Text("Mark occurrence handled") }
                    Row {
                        TextButton(onClick = { onUpdateRule(r.copy(enabled = !r.enabled), r) }) { Text(if (r.enabled) "Pause" else "Resume") }
                        TextButton(onClick = { ruleEdit = r; showRule = true }) { Text("Edit") }
                        TextButton(onClick = { pendingRuleDelete = r }) { Text("Delete") }
                    }
                }
            }
        }
        if (rules.isEmpty()) item { Text("No recurring schedules yet.") }
        item { Text("PLANNED EXPENSES", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
        items(plans, key = { "p" + it.id }) { p ->
            Card {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(p.title, fontWeight = FontWeight.SemiBold)
                    Text(p.category + " · " + SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(p.dueAt)))
                    Text(formatMoney(p.amountMinor, p.currency), fontWeight = FontWeight.Bold)
                    Row {
                        TextButton(onClick = { onUpdatePlan(p.copy(completed = !p.completed)) }) { Text(if (p.completed) "Reopen" else "Mark done") }
                        TextButton(onClick = { planEdit = p; showPlan = true }) { Text("Edit") }
                        TextButton(onClick = { pendingPlanDelete = p }) { Text("Delete") }
                    }
                }
            }
        }
        if (plans.isEmpty()) item { Text("No planned expenses yet.") }
    }
    if (showRule) RuleDialog(ruleEdit, accounts, { showRule = false }) { value ->
        if (ruleEdit == null) onAddRule(value) else onUpdateRule(value, ruleEdit!!)
        showRule = false
    }
    if (showPlan) PlannedDialog(planEdit, accounts, { showPlan = false }) { value ->
        if (planEdit == null) onAddPlan(value) else onUpdatePlan(value)
        showPlan = false
    }
    pendingRuleDelete?.let { item ->
        AlertDialog(onDismissRequest = { pendingRuleDelete = null }, title = { Text("Delete recurring schedule?") },
            text = { Text("This permanently removes this schedule. Existing transactions are unaffected.") },
            confirmButton = { TextButton(onClick = { onDeleteRule(item.id); pendingRuleDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { pendingRuleDelete = null }) { Text("Cancel") } })
    }
    pendingPlanDelete?.let { item ->
        AlertDialog(onDismissRequest = { pendingPlanDelete = null }, title = { Text("Delete planned expense?") },
            text = { Text("This permanently removes this planned expense.") },
            confirmButton = { TextButton(onClick = { onDeletePlan(item.id); pendingPlanDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { pendingPlanDelete = null }) { Text("Cancel") } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleDialog(existing: RecurringRuleEntity?, accounts: List<AccountEntity>, onDismiss: () -> Unit, onSave: (RecurringRuleEntity) -> Unit) {
    var title by remember(existing?.id) { mutableStateOf(existing?.title ?: "") }
    var category by remember(existing?.id) { mutableStateOf(existing?.category ?: "Other") }
    var amount by remember(existing?.id) { mutableStateOf(existing?.let { java.math.BigDecimal.valueOf(it.amountMinor, 2).toPlainString() } ?: "") }
    var cadence by remember(existing?.id) { mutableStateOf(existing?.cadence ?: "Monthly") }
    var interval by remember(existing?.id) { mutableStateOf((existing?.intervalCount ?: 1).toString()) }
    var dueDate by remember(existing?.id) { mutableStateOf(existing?.nextDueAt?.let { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(it)) } ?: SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())) }
    var details by remember(existing?.id) { mutableStateOf(existing?.details ?: "") }
    var accountId by remember(existing?.id) { mutableStateOf(existing?.accountId ?: accounts.firstOrNull()?.id) }
    var type by remember(existing?.id) { mutableStateOf(existing?.type ?: "EXPENSE") }
    var autoPost by remember(existing?.id) { mutableStateOf(existing?.autoPost ?: false) }
    var freqOpen by remember { mutableStateOf(false) }
    var accountOpen by remember { mutableStateOf(false) }
    val account = accounts.firstOrNull { it.id == accountId }
    val parsedDueDate = runCatching { phase4Millis(java.time.LocalDate.parse(dueDate), java.time.ZoneId.systemDefault()) }.getOrNull()
    val fixedAmount = phase3Amount(amount)
    val validAuto = account != null && fixedAmount != null && fixedAmount in 1..1_000_000_000_000L
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (existing == null) "New recurring schedule" else "Edit schedule") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(title, { title = it }, label = { Text("Name") })
            OutlinedTextField(category, { category = it }, label = { Text("Category") })
            OutlinedTextField(amount, { amount = it }, label = { Text("Expected amount (optional)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            OutlinedTextField(interval, { interval = it.filter(Char::isDigit).take(2) }, label = { Text("Repeat every") })
            OutlinedTextField(dueDate, { dueDate = it }, label = { Text("Next due date (YYYY-MM-DD)") })
            ExposedDropdownMenuBox(freqOpen, { freqOpen = !freqOpen }) {
                OutlinedTextField(cadence, {}, readOnly = true, label = { Text("Frequency") }, modifier = Modifier.menuAnchor())
                ExposedDropdownMenu(freqOpen, { freqOpen = false }) { listOf("Daily", "Weekly", "Monthly", "Yearly").forEach { DropdownMenuItem(text = { Text(it) }, onClick = { cadence = it; freqOpen = false }) } }
            }
            ExposedDropdownMenuBox(accountOpen, { accountOpen = !accountOpen }) {
                OutlinedTextField(account?.name ?: "No account", {}, readOnly = true, label = { Text("Account") }, modifier = Modifier.menuAnchor())
                ExposedDropdownMenu(accountOpen, { accountOpen = false }) { accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name + " · " + a.currency) }, onClick = { accountId = a.id; accountOpen = false }) } }
            }
            Row {
                FilterChip(type == "EXPENSE", { type = "EXPENSE" }, label = { Text("Expense") })
                FilterChip(type == "INCOME", { type = "INCOME" }, label = { Text("Income") })
            }
            OutlinedTextField(details, { details = it }, label = { Text("Notes") })
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(checked = autoPost, onCheckedChange = { autoPost = it }); Text("Automatically record fixed amount") }
            if (autoPost) Text("Paisa records due entries locally. No bank payment is made. Earlier dates are skipped when enabling or resuming; review past entries before choosing a date.", style = MaterialTheme.typography.bodySmall)
            if (autoPost && !validAuto) Text("Choose an active account and a valid fixed amount.", color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        TextButton(enabled = title.isNotBlank() && parsedDueDate != null && (amount.isBlank() || fixedAmount != null) && (!autoPost || validAuto), onClick = {
            onSave(RecurringRuleEntity(id = existing?.id ?: 0, title = title.trim(), cadence = cadence, category = category.ifBlank { "Other" }, details = details, enabled = existing?.enabled ?: true, amountMinor = fixedAmount ?: 0L, currency = account?.currency ?: existing?.currency ?: "INR", accountId = accountId, intervalCount = (interval.toIntOrNull() ?: 1).coerceIn(1, 99), nextDueAt = parsedDueDate, type = type, autoPost = autoPost, anchorDay = existing?.anchorDay ?: 0))
        }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlannedDialog(existing: PlannedExpenseEntity?, accounts: List<AccountEntity>, onDismiss: () -> Unit, onSave: (PlannedExpenseEntity) -> Unit) {
    var title by remember(existing?.id) { mutableStateOf(existing?.title ?: "") }
    var amount by remember(existing?.id) { mutableStateOf(existing?.let { (it.amountMinor / 100.0).toString() } ?: "") }
    var category by remember(existing?.id) { mutableStateOf(existing?.category ?: "Other") }
    var date by remember(existing?.id) { mutableStateOf(existing?.let { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(it.dueAt)) } ?: SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())) }
    var note by remember(existing?.id) { mutableStateOf(existing?.note ?: "") }
    var accountId by remember(existing?.id) { mutableStateOf(existing?.accountId ?: accounts.firstOrNull()?.id) }
    var accountOpen by remember { mutableStateOf(false) }
    val account = accounts.firstOrNull { it.id == accountId }
    val parsed = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }.parse(date)?.time }.getOrNull()
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (existing == null) "Plan an expense" else "Edit planned expense") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(title, { title = it }, label = { Text("Name") })
            OutlinedTextField(amount, { amount = it }, label = { Text("Amount") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            OutlinedTextField(category, { category = it }, label = { Text("Category") })
            OutlinedTextField(date, { date = it }, label = { Text("Due date (YYYY-MM-DD)") })
            ExposedDropdownMenuBox(accountOpen, { accountOpen = !accountOpen }) {
                OutlinedTextField(account?.name ?: "No account", {}, readOnly = true, label = { Text("Account (optional)") }, modifier = Modifier.menuAnchor())
                ExposedDropdownMenu(accountOpen, { accountOpen = false }) {
                    DropdownMenuItem(text = { Text("No account") }, onClick = { accountId = null; accountOpen = false })
                    accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name + " · " + a.currency) }, onClick = { accountId = a.id; accountOpen = false }) }
                }
            }
            OutlinedTextField(note, { note = it }, label = { Text("Notes") })
        }
    }, confirmButton = {
        TextButton(enabled = title.isNotBlank() && (amount.toDoubleOrNull() ?: 0.0) > 0 && parsed != null, onClick = {
            onSave(PlannedExpenseEntity(id = existing?.id ?: 0, title = title.trim(), amountMinor = ((amount.toDoubleOrNull() ?: 0.0) * 100).toLong(), currency = account?.currency ?: existing?.currency ?: "INR", category = category.ifBlank { "Other" }, dueAt = parsed!!, accountId = accountId, note = note, completed = existing?.completed ?: false))
        }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
fun TransferDialog(accounts: List<AccountEntity>, onDismiss: () -> Unit, onTransfer: (AccountEntity, AccountEntity, Double, String) -> Unit) {
    var fromId by remember { mutableStateOf(accounts.firstOrNull()?.id) }
    var toId by remember { mutableStateOf(accounts.getOrNull(1)?.id) }
    var amount by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    val from = accounts.firstOrNull { it.id == fromId }
    val to = accounts.firstOrNull { it.id == toId }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Transfer between accounts") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Transfers are stored as a linked debit and credit. Both accounts must share a currency.", style = MaterialTheme.typography.bodySmall)
            Text("FROM", style = MaterialTheme.typography.labelSmall)
            accounts.forEach { a -> Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(fromId == a.id, { fromId = a.id }); Text(a.name + " · " + a.currency) } }
            Text("TO", style = MaterialTheme.typography.labelSmall)
            accounts.forEach { a -> Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(toId == a.id, { toId = a.id }); Text(a.name + " · " + a.currency) } }
            OutlinedTextField(amount, { amount = it }, label = { Text("Amount") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            OutlinedTextField(note, { note = it }, label = { Text("Note") })
            if (from != null && to != null && from.currency != to.currency) Text("Currency must match.", color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        TextButton(enabled = from != null && to != null && from.id != to.id && from.currency == to.currency && (amount.toDoubleOrNull() ?: 0.0) > 0, onClick = { onTransfer(from!!, to!!, amount.toDoubleOrNull() ?: 0.0, note) }) { Text("Transfer") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
fun EditAccountDialog(account: AccountEntity, onDismiss: () -> Unit, onSave: (AccountEntity) -> Unit) {
    var name by remember(account.id) { mutableStateOf(account.name) }
    var emoji by remember(account.id) { mutableStateOf(account.emoji) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Edit account") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Account name") })
            OutlinedTextField(emoji, { emoji = it }, label = { Text("Emoji") })
            Text("Currency remains " + account.currency + " to protect existing transaction values.", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onSave(account.copy(name = name.trim(), emoji = emoji.ifBlank { "💰" })) }) { Text("Save") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
