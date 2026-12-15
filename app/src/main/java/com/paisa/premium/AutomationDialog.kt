package com.paisa.premium

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun AutomationDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE) }
    val enabled = remember { mutableStateMapOf<String, Boolean>().apply {
        notificationOptions.forEach { (key, _) -> put(key, prefs.getBoolean(key, false)) }
    } }
    var hour by remember { mutableIntStateOf(prefs.getInt("dailyHour", 20).coerceIn(0, 23)) }
    var days by remember { mutableIntStateOf(prefs.getInt("leadDays", 3).coerceIn(0, 7)) }
    var showAmounts by remember { mutableStateOf(prefs.getBoolean("showAmounts", false)) }
    var restoreHold by remember { mutableStateOf(prefs.getBoolean("restoreHold", false)) }
    fun allowed(): Boolean = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
    var permission by remember { mutableStateOf(allowed()) }
    var status by remember { mutableStateOf("") }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission = allowed()
        status = if (permission) "Notifications enabled." else "Permission denied; enable notifications in Android app settings."
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Automation & reminders") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("Automatic entries are opt-in for each recurring schedule in Plans. Notifications are optional. Checks run approximately hourly, subject to Android battery restrictions.")
            if (restoreHold) {
                Text("Automation paused after restore. Review recurring schedules and past transactions before resuming. Previously enabled rules may catch up missed dates.", color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = {
                    if (prefs.edit().putBoolean("restoreHold", false).commit()) {
                        restoreHold = false
                        status = "Automation resumed. Use Check now to run a check."
                    } else status = "Unable to save automation preference."
                }) { Text("Resume automation") }
            }
            if (!permission) {
                Text("Android notification permission is disabled.", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = {
                    if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
                }) { Text("Enable notifications") }
            }
            notificationOptions.forEach { (key, label) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f))
                    Switch(checked = enabled[key] == true, onCheckedChange = { value ->
                        enabled[key] = value; prefs.edit().putBoolean(key, value).apply()
                    })
                }
            }
            HorizontalDivider()
            Text("Daily reminder: " + "%02d:00".format(hour))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = hour > 0, onClick = { hour--; prefs.edit().putInt("dailyHour", hour).apply() }) { Text("−") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(enabled = hour < 23, onClick = { hour++; prefs.edit().putInt("dailyHour", hour).apply() }) { Text("+") }
            }
            Text("Upcoming reminder lead: " + days + " days")
            Row {
                OutlinedButton(enabled = days > 0, onClick = { days--; prefs.edit().putInt("leadDays", days).apply() }) { Text("−") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(enabled = days < 7, onClick = { days++; prefs.edit().putInt("leadDays", days).apply() }) { Text("+") }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Show names and amounts in notifications", Modifier.weight(1f))
                Switch(checked = showAmounts, onCheckedChange = { showAmounts = it; prefs.edit().putBoolean("showAmounts", it).apply() })
            }
            OutlinedButton(onClick = {
                permission = allowed()
                status = if (runCatching { AutomationSchedule.checkNow(context) }.isSuccess) "Check requested. Review Activity and Plans for results." else "Unable to schedule a check."
            }) { Text("Check now") }
            if (status.isNotBlank()) Text(status)
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}
