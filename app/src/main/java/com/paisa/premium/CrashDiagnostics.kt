package com.paisa.premium

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PaisaApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            writeCrashReport(this, error, thread.name)
            previous?.uncaughtException(thread, error)
        }
    }

    companion object {
        fun crashFile(context: Context) = File(context.filesDir, "paisa-crash-report.txt")

        fun writeCrashReport(context: Context, error: Throwable, threadName: String = Thread.currentThread().name) {
            try {
                val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
                val report = buildString {
                    appendLine("Paisa startup diagnostic")
                    appendLine("App version: ${packageInfo.versionName} (${packageInfo.longVersionCode})")
                    appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("Thread: $threadName")
                    appendLine("Time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())}")
                    appendLine()
                    append(error.stackTraceToString())
                }
                crashFile(context).writeText(report)
            } catch (_: Throwable) {
                // Never let diagnostic logging cause another crash.
            }
        }
    }
}

@Composable
fun CrashReportScreen(report: String) {
    val context = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Paisa startup issue", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Paisa saved a technical error report. Your accounts and transactions have not been reset. Share this report with the developer so the startup problem can be fixed.")
            Button(onClick = {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Paisa startup crash report")
                    putExtra(Intent.EXTRA_TEXT, report)
                }
                context.startActivity(Intent.createChooser(intent, "Share crash report"))
            }) { Text("Share diagnostic report") }
            Text("Technical details", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(report, style = MaterialTheme.typography.bodySmall)
        }
    }
}
