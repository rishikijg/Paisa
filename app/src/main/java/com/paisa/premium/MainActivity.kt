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
import com.paisa.premium.data.*
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dao = PaisaDatabase.get(this).dao()
        val vm = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(c: Class<T>): T = PaisaViewModel(dao) as T
        })[PaisaViewModel::class.java]
        setContent { PaisaApp(vm) }
    }
}

class PaisaViewModel(private val dao: PaisaDao) : ViewModel() {
    val accounts = dao.accounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val transactions = dao.transactions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val rules = dao.rules().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch {
            if (dao.accountCount() == 0) {
                dao.addAccount(AccountEntity(name = "Pocket Money", emoji = "💵", openingBalanceMinor = 300000))
                dao.addAccount(AccountEntity(name = "Side Income", emoji = "💻", openingBalanceMinor = 0))
            }
            if (dao.ruleCount() == 0) {
                listOf(
                    RecurringRuleEntity(title="Dinner outside — 1st Sunday", cadence="Monthly", category="🍽️ Food", details="Variable amount; enter actual spend."),
                    RecurringRuleEntity(title="Dinner outside — 3rd Sunday", cadence="Monthly", category="🍽️ Food", details="Variable amount; enter actual spend."),
                    RecurringRuleEntity(title="Hostel to home — 2nd Friday", cadence="Monthly", category="🚆 Travel", details="Second class ₹15 / First class ₹95; edit actual fare."),
                    RecurringRuleEntity(title="Hostel to home — 4th Friday", cadence="Monthly", category="🚆 Travel", details="Second class ₹15 / First class ₹95; edit actual fare."),
                    RecurringRuleEntity(title="Return to hostel — 2nd Sunday", cadence="Monthly", category="🚆 Travel", details="Evening return; enter actual fare."),
                    RecurringRuleEntity(title="Return to hostel — 4th Sunday", cadence="Monthly", category="🚆 Travel", details="Evening return; enter actual fare.")
                ).forEach { dao.addRule(it) }
            }
        }
    }

    fun addAccount(name: String, emoji: String, currency: String) = viewModelScope.launch {
        if (name.isNotBlank() && currency.length == 3) dao.addAccount(AccountEntity(name=name.trim(), emoji=emoji.ifBlank{"💰"}, currency=currency.uppercase()))
    }
    fun addTransaction(accountId: Long, type: String, amount: Double, currency: String, category: String, note: String) = viewModelScope.launch {
        if (amount > 0) dao.addTransaction(TransactionEntity(accountId=accountId, type=type, amountMinor=(amount*100).toLong(), currency=currency, category=category.ifBlank{"Other"}, note=note))
    }
    fun deleteTransaction(id: Long) = viewModelScope.launch { dao.deleteTransaction(id) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaisaApp(vm: PaisaViewModel) {
    val accounts by vm.accounts.collectAsState()
    val tx by vm.transactions.collectAsState()
    val rules by vm.rules.collectAsState()
    var page by remember { mutableIntStateOf(0) }
    var addTx by remember { mutableStateOf(false) }
    var addAcc by remember { mutableStateOf(false) }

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
                actions = { IconButton(onClick={addAcc=true}) { Icon(Icons.Default.AccountBalanceWallet, "Add account", tint=MaterialTheme.colorScheme.primary) } }
            ) },
            floatingActionButton = { FloatingActionButton(onClick={addTx=true}) { Icon(Icons.Default.Add, "Add transaction") } },
            bottomBar = { NavigationBar {
                NavigationBarItem(selected=page==0,onClick={page=0},icon={Icon(Icons.Default.AccountBalanceWallet,null)},label={Text("Accounts")})
                NavigationBarItem(selected=page==1,onClick={page=1},icon={Icon(Icons.Default.ReceiptLong,null)},label={Text("Activity")})
                NavigationBarItem(selected=page==2,onClick={page=2},icon={Icon(Icons.Default.EventRepeat,null)},label={Text("Plans")})
            } }
        ) { pad ->
            when(page) {
                0 -> AccountsPage(accounts, tx, Modifier.padding(pad))
                1 -> ActivityPage(tx, accounts, vm, Modifier.padding(pad))
                else -> PlansPage(rules, Modifier.padding(pad))
            }
        }
        if(addTx) TransactionDialog(accounts, {addTx=false}) { a,t,v,c,cat,n -> vm.addTransaction(a,t,v,c,cat,n); addTx=false }
        if(addAcc) AccountDialog({addAcc=false}) { n,e,c -> vm.addAccount(n,e,c); addAcc=false }
    }
}

@Composable
fun AccountsPage(accounts: List<AccountEntity>, tx: List<TransactionEntity>, modifier: Modifier = Modifier) {
    // Never add monetary amounts across currencies: keep every dashboard total currency-specific.
    val balancesByCurrency = accounts.groupBy { it.currency }.mapValues { (_, currencyAccounts) ->
        currencyAccounts.sumOf { account ->
            account.openingBalanceMinor + tx.filter { it.accountId == account.id }.sumOf {
                when (it.type) { "INCOME" -> it.amountMinor; "EXPENSE" -> -it.amountMinor; else -> 0L }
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
                        Text("₹3,000", fontWeight=FontWeight.Bold, color=MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        item { Text("MY ACCOUNTS", style=MaterialTheme.typography.labelLarge, color=MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing=1.3.sp) }
        items(accounts) { a ->
            val balance = a.openingBalanceMinor + tx.filter { it.accountId==a.id }.sumOf {
                when(it.type) { "INCOME" -> it.amountMinor; "EXPENSE" -> -it.amountMinor; else -> 0L }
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
                    Text(formatMoney(balance, a.currency), fontWeight=FontWeight.Bold, color=MaterialTheme.colorScheme.primary)
                }
            }
        }
        item { Text("Add accounts with the wallet icon above.", style=MaterialTheme.typography.bodySmall, color=MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
fun ActivityPage(tx: List<TransactionEntity>, accounts: List<AccountEntity>, vm: PaisaViewModel, modifier: Modifier = Modifier) {
    LazyColumn(modifier.fillMaxSize().padding(16.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item { Text("Transactions", style=MaterialTheme.typography.titleLarge, fontWeight=FontWeight.Bold) }
        items(tx) { t ->
            val account = accounts.firstOrNull { it.id==t.accountId }
            Card { Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t.category, fontWeight=FontWeight.SemiBold)
                    Text("${account?.name ?: "Account"} · ${t.note}", style=MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment=Alignment.End) {
                    Text("${if(t.type=="EXPENSE") "−" else "+"}${formatMoney(t.amountMinor,t.currency)}", fontWeight=FontWeight.Bold)
                    TextButton(onClick={vm.deleteTransaction(t.id)}) { Text("Delete") }
                }
            } }
        }
        if(tx.isEmpty()) item { Text("No transactions yet. Tap + to record one.") }
    }
}

@Composable
fun PlansPage(rules: List<RecurringRuleEntity>, modifier: Modifier = Modifier) {
    LazyColumn(modifier.fillMaxSize().padding(16.dp), verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item { Text("Recurring plans", style=MaterialTheme.typography.titleLarge, fontWeight=FontWeight.Bold) }
        item { Text("These are reminders, not automatic deductions. Record the actual fare or dinner amount when it happens.") }
        items(rules) { r ->
            Card { Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Text(r.title, fontWeight=FontWeight.SemiBold)
                Text("${r.category} · ${r.cadence}", style=MaterialTheme.typography.labelSmall)
                Text(r.details, style=MaterialTheme.typography.bodySmall)
            } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionDialog(accounts: List<AccountEntity>, onDismiss:()->Unit, onSave:(Long,String,Double,String,String,String)->Unit) {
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
