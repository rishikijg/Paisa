package com.paisa.premium

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import androidx.compose.material.icons.filled.MoreVert
import com.paisa.premium.data.*
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import androidx.room.withTransaction
import java.time.LocalDate
import java.time.ZoneId
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Currency
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val db = PaisaDatabase.get(this)
        setContent { MaterialTheme { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() } } }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    backupMutex.withLock { recoverPendingRestore(applicationContext, db) }
                }
                val vm = ViewModelProvider(this@MainActivity, object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(c: Class<T>): T = PaisaViewModel(db) as T
                })[PaisaViewModel::class.java]
                AutomationSchedule.start(applicationContext)
                runCatching { LocalBackupSchedule.apply(applicationContext) }
                setContent { PaisaApp(vm, onRestored = { recreate() }) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                setContent {
                    MaterialTheme {
                        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
                            Text("Paisa could not finish recovery. Your database has not been cleared.")
                            Button(onClick = { recreate() }) { Text("Retry recovery") }
                        }
                    }
                }
            }
        }
    }
}

class PaisaViewModel(private val db: PaisaDatabase) : ViewModel() {
    private val dao = db.dao()
    val accounts = dao.accounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val transactions = dao.transactions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val rules = dao.rules().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val plannedExpenses = dao.plannedExpenses().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val categories = dao.categories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch {
            db.withTransaction {
            if (dao.backupMetadata(INITIALIZED) != null) return@withTransaction
            val fresh = dao.accountCount() == 0 && dao.backupTransactions().isEmpty() && dao.ruleCount() == 0
            if (fresh) {
                dao.addAccount(AccountEntity(name = "Pocket Money", emoji = "💵", openingBalanceMinor = 300000))
                dao.addAccount(AccountEntity(name = "Side Income", emoji = "💻", openingBalanceMinor = 0))
            }
            if (fresh) {
                listOf(
                    RecurringRuleEntity(title="Dinner outside — 1st Sunday", cadence="Monthly", category="🍽️ Food", details="Variable amount; enter actual spend."),
                    RecurringRuleEntity(title="Dinner outside — 3rd Sunday", cadence="Monthly", category="🍽️ Food", details="Variable amount; enter actual spend."),
                    RecurringRuleEntity(title="Hostel to home — 2nd Friday", cadence="Monthly", category="🚆 Travel", details="Second class ₹15 / First class ₹95; edit actual fare."),
                    RecurringRuleEntity(title="Hostel to home — 4th Friday", cadence="Monthly", category="🚆 Travel", details="Second class ₹15 / First class ₹95; edit actual fare."),
                    RecurringRuleEntity(title="Return to hostel — 2nd Sunday", cadence="Monthly", category="🚆 Travel", details="Evening return; enter actual fare."),
                    RecurringRuleEntity(title="Return to hostel — 4th Sunday", cadence="Monthly", category="🚆 Travel", details="Evening return; enter actual fare.")
                ).forEach { dao.addRule(it) }
            }
            dao.putBackupMetadata(BackupMetadataEntity(INITIALIZED, "1"))
            }
        }
    }

    fun addAccount(name: String, emoji: String, currency: String) = viewModelScope.launch {
        if (name.isNotBlank() && currency.length == 3) dao.addAccount(AccountEntity(name=name.trim(), emoji=emoji.ifBlank{"💰"}, currency=currency.uppercase()))
    }
    fun addTransaction(accountId: Long, type: String, amount: Double, currency: String, category: String, note: String) = viewModelScope.launch {
        if (amount > 0) dao.addTransaction(TransactionEntity(accountId=accountId, type=type, amountMinor=(amount*100).toLong(), currency=currency, category=category.ifBlank{"Other"}, note=note))
    }
    fun updateTransaction(transaction: TransactionEntity) = viewModelScope.launch { dao.updateTransaction(transaction) }
    fun deleteTransaction(transaction: TransactionEntity, onDeleted: () -> Unit = {}) = viewModelScope.launch {
        dao.deleteTransaction(transaction.id)
        onDeleted()
    }
    fun undoDelete(transaction: TransactionEntity) = viewModelScope.launch { dao.restoreTransaction(transaction) }
    fun updateAccount(account: AccountEntity) = viewModelScope.launch { dao.updateAccount(account) }
    fun archiveAccount(id: Long) = viewModelScope.launch { dao.archiveAccount(id) }
    fun addRule(rule: RecurringRuleEntity) = viewModelScope.launch {
        val zone = ZoneId.systemDefault()
        dao.addRule(phase4PrepareEdit(rule, null, null, LocalDate.now(zone), zone))
    }
    fun updateRule(rule: RecurringRuleEntity, original: RecurringRuleEntity) = viewModelScope.launch {
        db.withTransaction {
            val current = dao.ruleById(rule.id) ?: return@withTransaction
            val zone = ZoneId.systemDefault()
            dao.updateRule(phase4PrepareEdit(rule, original, current, LocalDate.now(zone), zone))
        }
    }
    fun advanceReminder(original: RecurringRuleEntity) = viewModelScope.launch {
        db.withTransaction {
            val current = dao.ruleById(original.id) ?: return@withTransaction
            val due = current.nextDueAt ?: return@withTransaction
            if (current.autoPost || !current.enabled || due != original.nextDueAt) return@withTransaction
            val zone = ZoneId.systemDefault()
            val date = phase4Date(due, zone)
            val anchor = current.anchorDay.takeIf { it in 1..31 } ?: date.dayOfMonth
            val next = phase4Advance(date, current.cadence, current.intervalCount, anchor) ?: return@withTransaction
            dao.updateRule(current.copy(nextDueAt = phase4Millis(next, zone), anchorDay = anchor))
        }
    }
    fun deleteRule(id: Long) = viewModelScope.launch { dao.deleteRule(id) }
    fun addPlannedExpense(expense: PlannedExpenseEntity) = viewModelScope.launch { dao.addPlannedExpense(expense) }
    fun updatePlannedExpense(expense: PlannedExpenseEntity) = viewModelScope.launch { dao.updatePlannedExpense(expense) }
    fun deletePlannedExpense(id: Long) = viewModelScope.launch { dao.deletePlannedExpense(id) }
    fun addCategory(category: CategoryEntity) = viewModelScope.launch { dao.addCategory(category) }
    fun archiveCategory(id: Long) = viewModelScope.launch { dao.archiveCategory(id) }
    fun transfer(from: AccountEntity, to: AccountEntity, amount: Double, note: String) = viewModelScope.launch {
        if (from.id != to.id && from.currency == to.currency && amount > 0) {
            val group = "transfer-" + System.currentTimeMillis() + "-" + from.id + "-" + to.id
            val minor = (amount * 100).toLong()
            dao.transfer(
                TransactionEntity(accountId=from.id, type="TRANSFER_OUT", amountMinor=minor, currency=from.currency, category="Transfer", note=note, transferGroupId=group),
                TransactionEntity(accountId=to.id, type="TRANSFER_IN", amountMinor=minor, currency=to.currency, category="Transfer", note=note, transferGroupId=group)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaisaApp(vm: PaisaViewModel, onRestored: () -> Unit = {}) {
    val accounts by vm.accounts.collectAsState()
    val tx by vm.transactions.collectAsState()
    val rules by vm.rules.collectAsState()
    val planned by vm.plannedExpenses.collectAsState()
    val categories by vm.categories.collectAsState()
    var page by remember { mutableIntStateOf(0) }
    var addTx by remember { mutableStateOf(false) }
    var addAcc by remember { mutableStateOf(false) }
    var editingTransaction by remember { mutableStateOf<TransactionEntity?>(null) }
    var showTransfer by remember { mutableStateOf(false) }
    var showAutomation by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var editingAccount by remember { mutableStateOf<AccountEntity?>(null) }
    var archivingAccount by remember { mutableStateOf<AccountEntity?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = androidx.compose.ui.graphics.Color(0xFF20C997),
        onPrimary = androidx.compose.ui.graphics.Color(0xFF06251B),
        secondary = androidx.compose.ui.graphics.Color(0xFF83E6C2),
        background = androidx.compose.ui.graphics.Color(0xFF080C0A),
        surface = androidx.compose.ui.graphics.Color(0xFF111916),
        surfaceVariant = androidx.compose.ui.graphics.Color(0xFF1B2822),
        onBackground = androidx.compose.ui.graphics.Color(0xFFEAF5EF),
        onSurface = androidx.compose.ui.graphics.Color(0xFFEAF5EF),
        onSurfaceVariant = androidx.compose.ui.graphics.Color(0xFFAAC0B5)
    )) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.background,
            topBar = { TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                title = { Column {
                    Text("PAISA", fontWeight=FontWeight.ExtraBold, letterSpacing=2.sp)
                    Text("YOUR MONEY, IN CONTROL", style=MaterialTheme.typography.labelSmall, color=MaterialTheme.colorScheme.onSurfaceVariant)
                } },
                actions = { IconButton(onClick = { showAutomation = true }) { Icon(Icons.Default.Notifications, "Automation & reminders") }; TextButton(onClick = { showTransfer = true }) { Text("⇄ Transfer") }; Box {
                    IconButton(onClick = { showMore = true }) { Icon(Icons.Default.MoreVert, "More options") }
                    DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                        DropdownMenuItem(text = { Text("Add account") }, onClick = { showMore = false; addAcc = true })
                        DropdownMenuItem(text = { Text("Backup & restore") }, onClick = { showMore = false; showBackup = true })
                    }
                } }
            ) },
            floatingActionButton = { FloatingActionButton(onClick={addTx=true}) { Icon(Icons.Default.Add, "Add transaction") } },
            bottomBar = { NavigationBar {
                NavigationBarItem(selected=page==0,onClick={page=0},icon={Icon(Icons.Default.AccountBalanceWallet,null)},label={Text("Accounts")})
                NavigationBarItem(selected=page==1,onClick={page=1},icon={Icon(Icons.Default.ReceiptLong,null)},label={Text("Activity")})
                NavigationBarItem(selected=page==2,onClick={page=2},icon={Icon(Icons.Default.EventRepeat,null)},label={Text("Plans")})
                NavigationBarItem(selected=page==3,onClick={page=3},icon={Text("🏷️")},label={Text("Categories")})
                NavigationBarItem(selected=page==4,onClick={page=4},icon={Text("📊")},label={Text("Insights")})
            } }
        ) { pad ->
            when(page) {
                0 -> AccountsPage(accounts, tx, Modifier.padding(pad), onEditAccount = { editingAccount = it }, onArchiveAccount = { archivingAccount = it }, onOpenInsights = { page = 4 })
                1 -> ActivityPage(tx, accounts, vm, onEdit = { editingTransaction = it }, snackbarHostState = snackbarHostState, modifier = Modifier.padding(pad))
                2 -> ExpensePlansPage(rules, planned, accounts, { vm.addRule(it) }, { value, original -> vm.updateRule(value, original) }, { vm.deleteRule(it) }, { vm.addPlannedExpense(it) }, { vm.updatePlannedExpense(it) }, { vm.deletePlannedExpense(it) }, Modifier.padding(pad), onAdvanceReminder = { vm.advanceReminder(it) })
                3 -> CategoriesPage(categories, { vm.addCategory(it) }, { vm.archiveCategory(it) }, Modifier.padding(pad))
                else -> InsightsPage(accounts, tx, categories, Modifier.padding(pad))
            }
        }
        if(addTx) TransactionDialog(accounts, categories, {addTx=false}) { a,t,v,c,cat,n -> vm.addTransaction(a,t,v,c,cat,n); addTx=false }
        if(addAcc) AccountDialog({addAcc=false}) { n,e,c -> vm.addAccount(n,e,c); addAcc=false }
        editingTransaction?.let { transaction ->
            EditTransactionDialog(transaction, accounts, categories, onDismiss = { editingTransaction = null }) { updated ->
                vm.updateTransaction(updated)
                editingTransaction = null
            }
        }
        if (showAutomation) AutomationDialog { showAutomation = false }
        if (showBackup) BackupDialog(onDismiss = { showBackup = false }, onRestored = onRestored)
        if (showTransfer) TransferDialog(accounts, onDismiss = { showTransfer = false }) { from, to, amount, note -> vm.transfer(from, to, amount, note); showTransfer = false }
        editingAccount?.let { account -> EditAccountDialog(account, { editingAccount = null }) { updated -> vm.updateAccount(updated); editingAccount = null } }
        archivingAccount?.let { account -> AlertDialog(onDismissRequest = { archivingAccount = null }, title = { Text("Archive account?") }, text = { Text("This hides " + account.name + " from active accounts. Transactions and balance history remain saved.") }, confirmButton = { TextButton(onClick = { vm.archiveAccount(account.id); archivingAccount = null }) { Text("Archive") } }, dismissButton = { TextButton(onClick = { archivingAccount = null }) { Text("Cancel") } }) }
    }
}

@Composable
fun AccountsPage(accounts: List<AccountEntity>, tx: List<TransactionEntity>, modifier: Modifier = Modifier, onEditAccount: (AccountEntity) -> Unit = {}, onArchiveAccount: (AccountEntity) -> Unit = {}, onOpenInsights: () -> Unit = {}) {
    // Never add monetary amounts across currencies: keep every dashboard total currency-specific.
    val balancesByCurrency = accounts.groupBy { it.currency }.mapValues { (_, currencyAccounts) ->
        currencyAccounts.sumOf { account ->
            account.openingBalanceMinor + tx.filter { it.accountId == account.id }.sumOf {
                when (it.type) { "INCOME", "TRANSFER_IN" -> it.amountMinor; "EXPENSE", "TRANSFER_OUT" -> -it.amountMinor; else -> 0L }
            }
        }
    }.toSortedMap()
    val spentByCurrency = tx.filter { it.type == "EXPENSE" }
        .groupBy { it.currency }
        .mapValues { (_, expenses) -> expenses.sumOf { it.amountMinor } }
        .toSortedMap()

    LazyColumn(modifier.fillMaxSize().padding(16.dp), verticalArrangement=Arrangement.spacedBy(14.dp)) {
        item {
            Card(shape=RoundedCornerShape(26.dp), colors=CardDefaults.cardColors(containerColor=androidx.compose.ui.graphics.Color(0xFF123B2D))) {
                Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement=Arrangement.spacedBy(9.dp)) {
                    Text("TOTAL BALANCE BY CURRENCY", style=MaterialTheme.typography.labelMedium, color=androidx.compose.ui.graphics.Color(0xFFB4E9D2), letterSpacing=1.5.sp)
                    if (balancesByCurrency.isEmpty()) {
                        Text(formatMoney(0L, "INR"), style=MaterialTheme.typography.headlineLarge, fontWeight=FontWeight.ExtraBold, color=androidx.compose.ui.graphics.Color.White)
                    } else {
                        balancesByCurrency.forEach { (currency, balance) ->
                            Text(formatMoney(balance, currency), style=MaterialTheme.typography.headlineLarge, fontWeight=FontWeight.ExtraBold, color=androidx.compose.ui.graphics.Color.White)
                        }
                    }
                    Text("${accounts.size} accounts connected", color=androidx.compose.ui.graphics.Color(0xFFB4E9D2), style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Card(Modifier.weight(1f), colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(14.dp), verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        Text("TOTAL SPENT BY CURRENCY", style=MaterialTheme.typography.labelSmall, color=MaterialTheme.colorScheme.onSurfaceVariant)
                        if (spentByCurrency.isEmpty()) {
                            Text(formatMoney(0L, "INR"), fontWeight=FontWeight.Bold, color=androidx.compose.ui.graphics.Color(0xFFFF8A80))
                        } else {
                            spentByCurrency.forEach { (currency, spent) ->
                                Text(formatMoney(spent, currency), fontWeight=FontWeight.Bold, color=androidx.compose.ui.graphics.Color(0xFFFF8A80))
                            }
                        }
                    }
                }
                Card(Modifier.weight(1f), colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(14.dp), verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        Text("MONTHLY BUDGET", style=MaterialTheme.typography.labelSmall, color=MaterialTheme.colorScheme.onSurfaceVariant)
                        DashboardBudgetPreview(accounts, tx, onOpenInsights)
                    }
                }
            }
        }
        item {
            val cutoff = System.currentTimeMillis() - 30L * 24L * 60L * 60L * 1000L
            val recentExpenses = tx.filter { it.type == "EXPENSE" && it.occurredAt >= cutoff }
            val byCurrency = recentExpenses.groupBy { it.currency }.toSortedMap()
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("SPENDING BREAKDOWN", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.2.sp)
                        Text("Last 30 days · by category", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (recentExpenses.isEmpty()) {
                        Text("Your category breakdown will appear here as you record expenses.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        byCurrency.forEach { (currency, entries) ->
                            val categoryTotals = entries.groupBy { it.category }
                                .mapValues { (_, values) -> values.sumOf { it.amountMinor } }
                                .toList()
                                .sortedByDescending { it.second }
                            val maxAmount = categoryTotals.maxOfOrNull { it.second }?.coerceAtLeast(1L) ?: 1L
                            Text(currency, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            categoryTotals.forEach { (category, amount) ->
                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(category, style = MaterialTheme.typography.bodyMedium)
                                        Text(formatMoney(amount, currency), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    }
                                    LinearProgressIndicator(
                                        progress = { amount.toFloat() / maxAmount.toFloat() },
                                        modifier = Modifier.fillMaxWidth().height(7.dp),
                                        color = MaterialTheme.colorScheme.primary,
                                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        item { Text("MY ACCOUNTS", style=MaterialTheme.typography.labelLarge, color=MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing=1.3.sp) }
        items(accounts) { a ->
            val balance = a.openingBalanceMinor + tx.filter { it.accountId==a.id }.sumOf {
                when(it.type) { "INCOME", "TRANSFER_IN" -> it.amountMinor; "EXPENSE", "TRANSFER_OUT" -> -it.amountMinor; else -> 0L }
            }
            Card(shape=RoundedCornerShape(20.dp), colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment=Alignment.CenterVertically) {
                    Surface(shape=RoundedCornerShape(14.dp), color=MaterialTheme.colorScheme.surfaceVariant) {
                        Box(Modifier.size(46.dp), contentAlignment=Alignment.Center) { Text(a.emoji, style=MaterialTheme.typography.headlineSmall) }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(a.name, fontWeight=FontWeight.SemiBold)
                        Text(a.currency, style=MaterialTheme.typography.labelSmall, color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(formatMoney(balance, a.currency), fontWeight=FontWeight.Bold, color=MaterialTheme.colorScheme.primary)
                        Row { TextButton(onClick = { onEditAccount(a) }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Edit") }; TextButton(onClick = { onArchiveAccount(a) }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Archive") } }
                    }
                }
            }
        }
        item { Text("Transfer funds using ⇄ Transfer. Archived accounts remain in transaction history.", style=MaterialTheme.typography.bodySmall, color=MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
fun ActivityPage(tx: List<TransactionEntity>, accounts: List<AccountEntity>, vm: PaisaViewModel, onEdit: (TransactionEntity) -> Unit, snackbarHostState: SnackbarHostState, modifier: Modifier = Modifier) {
    var filter by remember { mutableStateOf("ALL") }
    var pendingDelete by remember { mutableStateOf<TransactionEntity?>(null) }
    val scope = rememberCoroutineScope()
    val filtered = tx.filter { filter == "ALL" || it.type == filter }
        .sortedByDescending { it.occurredAt }
    val totals = filtered.filter { it.type == "EXPENSE" }
        .groupBy { it.currency }
        .mapValues { (_, entries) -> entries.sumOf { it.amountMinor } }
        .toSortedMap()

    LazyColumn(
        modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Your activity", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("A clear view of money coming in and going out.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("EXPENSES IN THIS VIEW", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.sp)
                    if (totals.isEmpty()) {
                        Text(formatMoney(0L, "INR"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    } else {
                        totals.forEach { (currency, amount) ->
                            Text(formatMoney(amount, currency), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = androidx.compose.ui.graphics.Color(0xFFFF8A80))
                        }
                    }
                    Text("${filtered.size} transactions shown", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = filter == "ALL", onClick = { filter = "ALL" }, label = { Text("All") })
                FilterChip(selected = filter == "EXPENSE", onClick = { filter = "EXPENSE" }, label = { Text("Expenses") })
                FilterChip(selected = filter == "INCOME", onClick = { filter = "INCOME" }, label = { Text("Income") })
            }
        }
        if (filtered.isEmpty()) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (tx.isEmpty()) "Nothing here yet" else "No matching transactions", fontWeight = FontWeight.SemiBold)
                        Text(if (tx.isEmpty()) "Tap the + button to add your first transaction." else "Try another filter to see your activity.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else {
            item { Text("TRANSACTION HISTORY", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.2.sp) }
            items(filtered, key = { it.id }) { t ->
                val account = accounts.firstOrNull { it.id == t.accountId }
                val isExpense = t.type == "EXPENSE" || t.type == "TRANSFER_OUT" || t.type == "TRANSFER_OUT"
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(13.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                Text(if (isExpense) "↗" else "↙", fontSize = 22.sp, color = if (isExpense) androidx.compose.ui.graphics.Color(0xFFFF8A80) else MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(t.category, fontWeight = FontWeight.SemiBold)
                            Text(account?.name ?: "Account", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (t.note.isNotBlank()) Text(t.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(formatTransactionDate(t.occurredAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "${if (isExpense) "−" else "+"}${formatMoney(t.amountMinor, t.currency)}",
                                fontWeight = FontWeight.Bold,
                                color = if (isExpense) androidx.compose.ui.graphics.Color(0xFFFF8A80) else MaterialTheme.colorScheme.primary
                            )
                            if (t.transferGroupId == null) {
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    TextButton(onClick = { onEdit(t) }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) { Text("Edit", style = MaterialTheme.typography.labelSmall) }
                                    TextButton(onClick = { pendingDelete = t }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) { Text("Delete", style = MaterialTheme.typography.labelSmall) }
                                }
                            } else { Text("Linked transfer", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
        }
    }
    pendingDelete?.let { transaction ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete transaction?") },
            text = { Text("This removes the selected transaction. You can undo it immediately afterward.") },
            confirmButton = {
                TextButton(onClick = {
                    val deleted = transaction
                    pendingDelete = null
                    vm.deleteTransaction(deleted) {
                        scope.launch {
                            val result = snackbarHostState.showSnackbar(message = "Transaction deleted", actionLabel = "UNDO", withDismissAction = true)
                            if (result == SnackbarResult.ActionPerformed) vm.undoDelete(deleted)
                        }
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
        )
    }
}

@Composable
fun PlansPage(rules: List<RecurringRuleEntity>, modifier: Modifier = Modifier) {
    val activeCount = rules.count { it.enabled }
    val pausedCount = rules.size - activeCount
    LazyColumn(
        modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Your plans", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Keep an eye on the expenses that come around regularly.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color(0xFF123B2D))
            ) {
                Row(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("ACTIVE REMINDERS", style = MaterialTheme.typography.labelSmall, color = androidx.compose.ui.graphics.Color(0xFFB4E9D2), letterSpacing = 1.sp)
                        Text(activeCount.toString(), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.ExtraBold, color = androidx.compose.ui.graphics.Color.White)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("PAUSED", style = MaterialTheme.typography.labelSmall, color = androidx.compose.ui.graphics.Color(0xFFB4E9D2), letterSpacing = 1.sp)
                        Text(pausedCount.toString(), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.ExtraBold, color = androidx.compose.ui.graphics.Color.White)
                    }
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(16.dp)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("ⓘ", color = MaterialTheme.colorScheme.primary, fontSize = 18.sp)
                    Text("Plans are reminders only. Paisa will not deduct money automatically. Record the actual amount when you spend.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (rules.isEmpty()) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Text("No plans yet. Your recurring reminders will appear here.", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            item { Text("RECURRING REMINDERS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.2.sp) }
            items(rules, key = { it.id }) { rule ->
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(rule.title, fontWeight = FontWeight.SemiBold)
                                Text("${rule.category} · ${rule.cadence}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (rule.enabled) androidx.compose.ui.graphics.Color(0xFF123B2D) else MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Text(
                                    if (rule.enabled) "ACTIVE" else "PAUSED",
                                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (rule.enabled) androidx.compose.ui.graphics.Color(0xFF83E6C2) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (rule.details.isNotBlank()) Text(rule.details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

fun formatTransactionDate(timestamp: Long): String =
    SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(timestamp))


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditTransactionDialog(
    transaction: TransactionEntity,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onSave: (TransactionEntity) -> Unit
) {
    var selectedId by remember(transaction.id) { mutableLongStateOf(transaction.accountId) }
    var type by remember(transaction.id) { mutableStateOf(transaction.type) }
    var amount by remember(transaction.id) { mutableStateOf((transaction.amountMinor / 100.0).toString()) }
    var category by remember(transaction.id) { mutableStateOf(transaction.category) }
    var note by remember(transaction.id) { mutableStateOf(transaction.note) }
    var menu by remember { mutableStateOf(false) }
    val account = accounts.firstOrNull { it.id == selectedId }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit transaction") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ExposedDropdownMenuBox(expanded = menu, onExpandedChange = { menu = !menu }) {
                    OutlinedTextField(
                        value = account?.let { "${it.emoji} ${it.name}" } ?: "Choose account",
                        onValueChange = {}, readOnly = true, label = { Text("Account") },
                        modifier = Modifier.menuAnchor().fillMaxWidth()
                    )
                    ExposedDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        accounts.forEach { a ->
                            DropdownMenuItem(text = { Text("${a.emoji} ${a.name}") }, onClick = { selectedId = a.id; menu = false })
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = type == "EXPENSE", onClick = { type = "EXPENSE" }, label = { Text("Expense") })
                    FilterChip(selected = type == "INCOME", onClick = { type = "INCOME" }, label = { Text("Income") })
                }
                OutlinedTextField(amount, { amount = it }, label = { Text("Amount") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(category, { category = it }, label = { Text("Category") })
                if (categories.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        categories.take(4).forEach { item ->
                            FilterChip(selected = category == item.name, onClick = { category = item.name }, label = { Text(item.emoji + " " + item.name) })
                        }
                    }
                }
                OutlinedTextField(note, { note = it }, label = { Text("Note (optional)") })
                Text("Currency: ${account?.currency ?: transaction.currency}", style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = {
            TextButton(enabled = account != null && (amount.toDoubleOrNull() ?: 0.0) > 0, onClick = {
                onSave(transaction.copy(
                    accountId = selectedId,
                    type = type,
                    amountMinor = ((amount.toDoubleOrNull() ?: 0.0) * 100).toLong(),
                    currency = account!!.currency,
                    category = category.ifBlank { "Other" },
                    note = note
                ))
            }) { Text("Save changes") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionDialog(accounts: List<AccountEntity>, categories: List<CategoryEntity>, onDismiss:()->Unit, onSave:(Long,String,Double,String,String,String)->Unit) {
    var selectedId by remember { mutableLongStateOf(accounts.firstOrNull()?.id ?: 0L) }
    var type by remember { mutableStateOf("EXPENSE") }
    var amount by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("Food") }
    var note by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    val account = accounts.firstOrNull { it.id==selectedId }
    AlertDialog(onDismissRequest=onDismiss, title={Text("Add transaction")}, text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            ExposedDropdownMenuBox(expanded=menu,onExpandedChange={menu=!menu}) {
                OutlinedTextField(value=account?.let{"${it.emoji} ${it.name}"} ?: "Choose account",onValueChange={},readOnly=true,label={Text("Account")},modifier=Modifier.menuAnchor().fillMaxWidth())
                ExposedDropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                    accounts.forEach { a -> DropdownMenuItem(text={Text("${a.emoji} ${a.name}")},onClick={selectedId=a.id;menu=false}) }
                }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilterChip(selected=type=="EXPENSE",onClick={type="EXPENSE"},label={Text("Expense")})
                FilterChip(selected=type=="INCOME",onClick={type="INCOME"},label={Text("Income")})
            }
            OutlinedTextField(amount,{amount=it},label={Text("Amount")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
            OutlinedTextField(category,{category=it},label={Text("Category")})
            if (categories.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    categories.take(4).forEach { item ->
                        FilterChip(selected = category == item.name, onClick = { category = item.name }, label = { Text(item.emoji + " " + item.name) })
                    }
                }
            }
            OutlinedTextField(note,{note=it},label={Text("Note (optional)")})
            Text("Currency: ${account?.currency ?: "INR"}", style=MaterialTheme.typography.labelSmall)
        }
    },confirmButton={TextButton(enabled=account!=null && (amount.toDoubleOrNull()?:0.0)>0,onClick={onSave(selectedId,type,amount.toDoubleOrNull()?:0.0,account!!.currency,category,note)}){Text("Save")}},dismissButton={TextButton(onClick=onDismiss){Text("Cancel")}})
}

@Composable
fun AccountDialog(onDismiss:()->Unit,onSave:(String,String,String)->Unit) {
    var name by remember { mutableStateOf("") }
    var emoji by remember { mutableStateOf("💰") }
    var currency by remember { mutableStateOf("INR") }
    AlertDialog(onDismissRequest=onDismiss,title={Text("New account")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name,{name=it},label={Text("Account name")})
            OutlinedTextField(emoji,{emoji=it},label={Text("Emoji")})
            OutlinedTextField(currency,{currency=it.uppercase()},label={Text("Currency code, e.g. INR or USD")})
        }
    },confirmButton={TextButton(onClick={onSave(name,emoji,currency)}){Text("Create")}},dismissButton={TextButton(onClick=onDismiss){Text("Cancel")}})
}

fun formatMoney(minor: Long, code: String): String = try {
    NumberFormat.getCurrencyInstance(Locale("en","IN")).apply {
        currency = Currency.getInstance(code)
    }.format(minor / 100.0)
} catch (_: Exception) { "$code %.2f".format(minor/100.0) }
