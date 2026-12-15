package com.paisa.premium

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.paisa.premium.data.PaisaDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun BackupDialog(onDismiss: () -> Unit, onRestored: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val db = remember(app) { PaisaDatabase.get(app) }
    val prefs = remember(app) { app.getSharedPreferences(BACKUP_PREFS, Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var automatic by remember { mutableStateOf(prefs.getBoolean("automatic", false)) }
    var lastBackup by remember { mutableLongStateOf(prefs.getLong("lastBackup", 0L)) }
    var refresh by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var source by remember { mutableStateOf<Uri?>(null) }
    var preview by remember { mutableStateOf<PaisaSnapshot?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    fun clearPassword() { password = ""; confirmPassword = "" }
    fun failure(e: Exception) {
        error = true
        status = if (e is javax.crypto.AEADBadTagException) "Wrong password or damaged backup. No restore was performed."
        else "Operation failed: " + (e.message?.take(200) ?: "Unable to complete backup operation")
    }
    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true; status = ""; error = false
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure(e) }
            finally { busy = false; refresh++ }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            val secret = password.toCharArray()
            clearPassword(); mode = ""
            run {
                exportPortable(app, db, uri, secret)
                status = "Encrypted backup saved. Keep the file and password somewhere safe."
            }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { clearPassword(); source = uri; mode = "import"; preview = null; status = "" }
    }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) run { exportCsv(app, db, uri); status = "CSV exported. It is not encrypted and cannot restore the app." }
    }
    val files = remember(refresh) {
        localBackupNames.map { it to localBackupFile(app, it).lastModified() }.filter { it.second > 0 }.sortedByDescending { it.second }
    }
    fun filename(extension: String) = "Paisa-" + SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US).format(Date()) + extension
    fun dismiss() { if (!busy) { clearPassword(); preview = null; onDismiss() } }
    BackHandler(enabled = busy) { }
    AlertDialog(
        onDismissRequest = { dismiss() },
        title = { Text("Backup & restore") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Working… Keep Paisa open.") }
                if (status.isNotBlank()) Text(status, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                if (preview != null) {
                    val s = preview!!
                    Text("Confirm replacement", style = MaterialTheme.typography.titleLarge)
                    Text("Backup created: " + DateFormat.getDateTimeInstance().format(Date(s.createdAt)))
                    Text("Accounts: ${s.accounts.size} · Transactions: ${s.transactions.size}")
                    Text("Recurring schedules: ${s.rules.size} · Planned expenses: ${s.plans.size}")
                    Text("Categories: ${s.categories.size} · Occurrence history: ${s.occurrences.size}")
                    Text("This replaces ALL current financial records, budgets, savings goals and notification preferences. A verified encrypted recovery copy is saved first. Automatic recording and alerts will be suspended until you review them.", color = MaterialTheme.colorScheme.error)
                    Button(enabled = !busy, onClick = {
                        run {
                            try {
                                restoreSnapshot(app, db, s)
                                Toast.makeText(context, "Restore complete. Review automation before resuming.", Toast.LENGTH_LONG).show()
                                onRestored()
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                // A committed replacement may still have a pending settings journal.
                                if (runCatching { db.dao().backupMetadata(PENDING_RESTORE) != null }.getOrDefault(true)) {
                                    Toast.makeText(context, "Restore recovery required. Reopening Paisa.", Toast.LENGTH_LONG).show()
                                    onRestored()
                                } else throw e
                            }
                        }
                    }) { Text("Replace all data") }
                    TextButton(enabled = !busy, onClick = { preview = null; source = null; mode = "" }) { Text("Cancel restore") }
                } else if (mode == "export" || mode == "import") {
                    Text(if (mode == "export") "Create password-protected backup" else "Unlock selected backup", style = MaterialTheme.typography.titleMedium)
                    Text("Use at least 10 characters. Lost backup passwords cannot be recovered.")
                    OutlinedTextField(password, { password = it.take(1024) }, enabled = !busy, label = { Text("Backup password") },
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true)
                    if (mode == "export") {
                        OutlinedTextField(confirmPassword, { confirmPassword = it.take(1024) }, enabled = !busy, label = { Text("Confirm password") },
                            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true)
                        Button(enabled = !busy && password.length >= 10 && password == confirmPassword, onClick = {
                            export.launch(filename(".paisa"))
                        }) { Text("Choose save location") }
                    } else {
                        Button(enabled = !busy && password.length >= 10 && source != null, onClick = {
                            val uri = source!!; val secret = password.toCharArray(); clearPassword()
                            run { preview = importPortable(app, uri, secret); mode = ""; source = null }
                        }) { Text("Validate & preview") }
                    }
                    TextButton(enabled = !busy, onClick = { clearPassword(); mode = ""; source = null }) { Text("Cancel") }
                } else {
                    Text("Portable encrypted backup", style = MaterialTheme.typography.titleMedium)
                    Text("Includes archived records, transactions, categories, plans, recurring history, budgets, goals and alert preferences. Save to a folder or cloud provider of your choice.")
                    Button(enabled = !busy, onClick = { clearPassword(); mode = "export"; status = "" }) { Text("Create encrypted backup") }
                    OutlinedButton(enabled = !busy, onClick = { open.launch(arrayOf("*/*")) }) { Text("Restore encrypted backup") }
                    HorizontalDivider()
                    Text("Spreadsheet export", style = MaterialTheme.typography.titleMedium)
                    Text("Transactions only, with account, currency and date. CSV contains readable financial information.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(enabled = !busy, onClick = { csv.launch(filename(".csv")) }) { Text("Export CSV") }
                    HorizontalDivider()
                    Text("On-device recovery", style = MaterialTheme.typography.titleMedium)
                    Text("Two rotating encrypted local copies. They are tied to this installation and cannot recover data after uninstalling or losing the phone.")
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Automatic daily backup", Modifier.weight(1f))
                        Switch(checked = automatic, enabled = !busy, onCheckedChange = { value ->
                            val previous = automatic
                            try {
                                check(prefs.edit().putBoolean("automatic", value).commit())
                                LocalBackupSchedule.apply(app); automatic = value; status = "Backup preference saved."; error = false
                            } catch (e: Exception) { prefs.edit().putBoolean("automatic", previous).commit(); failure(e) }
                        })
                    }
                    if (lastBackup > 0) Text("Last local backup: " + DateFormat.getDateTimeInstance().format(Date(lastBackup)))
                    OutlinedButton(enabled = !busy, onClick = {
                        run { localBackupNow(app, db); lastBackup = prefs.getLong("lastBackup", 0L); status = "Local encrypted backup saved." }
                    }) { Text("Create local backup now") }
                    files.forEach { (name, date) ->
                        val label = if (name == "before-restore") "Before last restore" else "Local recovery copy"
                        OutlinedButton(enabled = !busy, onClick = {
                            run { preview = loadLocalSnapshot(app, name) }
                        }) { Text(label + " · " + DateFormat.getDateTimeInstance().format(Date(date))) }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = { dismiss() }) { Text("Done") } }
    )
}
