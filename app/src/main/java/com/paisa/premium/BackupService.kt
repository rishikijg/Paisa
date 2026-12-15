package com.paisa.premium

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import androidx.room.withTransaction
import androidx.work.*
import com.paisa.premium.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

// Shared by automation, restore, and backups; the Room transaction additionally serializes ledger writes.
internal val backupMutex = Mutex()
internal const val BACKUP_PREFS = "paisa_backup_v1"
internal const val PENDING_RESTORE = "pending_restore"
internal const val INITIALIZED = "initialized"
private const val INSIGHTS_PREFS = "paisa_insights_v1"
internal val localBackupNames = listOf("auto-a", "auto-b", "before-restore")

internal suspend fun captureSnapshot(context: Context, db: PaisaDatabase): PaisaSnapshot = db.withTransaction {
    val dao = db.dao()
    val sequences = backupSequenceTables.associateWith { 0L }.toMutableMap()
    db.openHelper.writableDatabase.query("SELECT name, seq FROM sqlite_sequence").use { c ->
        while (c.moveToNext()) if (c.getString(0) in sequences) sequences[c.getString(0)] = c.getLong(1)
    }
    val insights = context.getSharedPreferences(INSIGHTS_PREFS, 0).getString("settings", null)
    val all = context.getSharedPreferences(AUTOMATION_PREFS, 0).all
    val keys = notificationOptions.map { it.first } + listOf("showAmounts", "dailyHour", "leadDays")
    val automation = keys.mapNotNull { key -> all[key]?.let { key to it } }.toMap()
    PaisaSnapshot(System.currentTimeMillis(), dao.backupAccounts(), dao.backupTransactions(),
        dao.automationRules(), dao.backupPlans(), dao.backupCategories(), dao.backupOccurrences(),
        sequences, insights, automation).also(::validateSnapshot)
}

internal fun restoreJournal(snapshot: PaisaSnapshot): String = JSONObject()
    .put("insights", snapshot.insights ?: JSONObject.NULL)
    .put("automation", JSONObject(snapshot.automation)).toString()

// Must be called under backupMutex, before any UI or automation uses restored settings.
// A crash after the SQL commit but before both preferences commit leaves the journal for replay.
internal suspend fun recoverPendingRestore(context: Context, db: PaisaDatabase) {
    val dao = db.dao()
    val raw = dao.backupMetadata(PENDING_RESTORE) ?: return
    val journal = JSONObject(raw)
    val insights = if (journal.isNull("insights")) null else journal.getString("insights")
    decodeInsights(insights)
    val automation = decodeAutomation(journal.getJSONObject("automation"))
    val insightEditor = context.getSharedPreferences(INSIGHTS_PREFS, 0).edit()
    if (insights == null) insightEditor.remove("settings") else insightEditor.putString("settings", insights)
    check(insightEditor.commit()) { "Unable to persist restored insights" }
    val editor = context.getSharedPreferences(AUTOMATION_PREFS, 0).edit().clear()
    automation.forEach { (key, value) ->
        when (value) {
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
        }
    }
    // Preserve per-rule opt-ins but require review before any automatic recording or notifications.
    editor.putBoolean("restoreHold", true)
    check(editor.commit()) { "Unable to persist restored automation settings" }
    dao.deleteBackupMetadata(PENDING_RESTORE)
}

internal suspend fun replaceSnapshotDatabase(db: PaisaDatabase, snapshot: PaisaSnapshot) {
    validateSnapshot(snapshot)
    db.withTransaction {
        val dao = db.dao()
        dao.clearOccurrences()
        dao.clearTransactions()
        dao.clearRules()
        dao.clearPlans()
        dao.clearCategories()
        dao.clearAccounts()
        dao.restoreAccounts(snapshot.accounts)
        dao.addTransactions(snapshot.transactions)
        dao.restoreRules(snapshot.rules)
        dao.restorePlans(snapshot.plans)
        dao.restoreCategories(snapshot.categories)
        dao.restoreOccurrences(snapshot.occurrences)
        // AUTOINCREMENT high-water marks matter for deleted rule IDs retained by occurrence claims.
        // Keep the greater of source and destination so no previously allocated ID is reused.
        val sql = db.openHelper.writableDatabase
        snapshot.sequences.forEach { (table, seq) ->
            require(table in backupSequenceTables)
            sql.execSQL("INSERT INTO sqlite_sequence(name,seq) SELECT ?,? WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name=?)", arrayOf(table, seq, table))
            sql.execSQL("UPDATE sqlite_sequence SET seq = MAX(seq, ?) WHERE name = ?", arrayOf(seq, table))
        }
        dao.putBackupMetadata(BackupMetadataEntity(INITIALIZED, "1"))
        dao.putBackupMetadata(BackupMetadataEntity(PENDING_RESTORE, restoreJournal(snapshot)))
    }
}

internal fun InputStream.readBackupBounded(): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        if (n == 0) continue
        require(output.size() <= BACKUP_FILE_MAX - n) { "Backup exceeds 32 MB" }
        output.write(buffer, 0, n)
    }
    return output.toByteArray()
}

internal fun localBackupFile(context: Context, name: String): File {
    require(name in localBackupNames)
    return File(File(context.noBackupFilesDir, "paisa-backups"), "$name.paisa")
}

private fun saveLocal(context: Context, name: String, snapshot: PaisaSnapshot) {
    val file = localBackupFile(context, name)
    check(file.parentFile?.exists() == true || file.parentFile?.mkdirs() == true)
    val plain = encodeSnapshot(snapshot)
    val encrypted = try {
        check(decodeSnapshot(plain) == snapshot) { "Snapshot verification failed" }
        encryptLocal(plain)
    } finally { plain.fill(0) }
    val atomic = AtomicFile(file)
    val out = atomic.startWrite()
    try { out.write(encrypted); atomic.finishWrite(out) }
    catch (e: Exception) { atomic.failWrite(out); throw e }
}

internal suspend fun loadLocalSnapshot(context: Context, name: String): PaisaSnapshot =
    withContext(Dispatchers.IO) {
        backupMutex.withLock {
            val data = AtomicFile(localBackupFile(context, name)).openRead().use { it.readBackupBounded() }
            val plain = decryptLocal(data)
            try { decodeSnapshot(plain) } finally { plain.fill(0) }
        }
    }

internal suspend fun localBackupNow(context: Context, db: PaisaDatabase) = withContext(Dispatchers.IO) {
    backupMutex.withLock {
        recoverPendingRestore(context, db)
        val slot = listOf("auto-a", "auto-b").minByOrNull { localBackupFile(context, it).lastModified() }!!
        saveLocal(context, slot, captureSnapshot(context, db))
        context.getSharedPreferences(BACKUP_PREFS, 0).edit().putLong("lastBackup", System.currentTimeMillis()).commit()
        Unit
    }
}

internal suspend fun exportPortable(context: Context, db: PaisaDatabase, uri: Uri, password: CharArray) =
    withContext(Dispatchers.IO) {
        try {
            val snapshot = backupMutex.withLock {
                recoverPendingRestore(context, db)
                captureSnapshot(context, db)
            }
            val plain = encodeSnapshot(snapshot)
            val bytes = try {
                check(decodeSnapshot(plain) == snapshot) { "Snapshot verification failed" }
                encryptPortable(plain, password)
            } finally { plain.fill(0) }
            val resolver = context.contentResolver
            checkNotNull(resolver.openOutputStream(uri, "wt")) { "Cannot open destination" }.use { it.write(bytes); it.flush() }
        } finally { password.fill('\u0000') }
    }

internal suspend fun importPortable(context: Context, uri: Uri, password: CharArray): PaisaSnapshot =
    withContext(Dispatchers.IO) {
        try {
            val bytes = checkNotNull(context.contentResolver.openInputStream(uri)) { "Cannot open backup" }.use { it.readBackupBounded() }
            val plain = decryptPortable(bytes, password)
            try { decodeSnapshot(plain) } finally { plain.fill(0) }
        } finally { password.fill('\u0000') }
    }

internal suspend fun exportCsv(context: Context, db: PaisaDatabase, uri: Uri) = withContext(Dispatchers.IO) {
    val snapshot = backupMutex.withLock { recoverPendingRestore(context, db); captureSnapshot(context, db) }
    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "Cannot open destination" }
        .bufferedWriter(Charsets.UTF_8).use { it.write('\uFEFF'.toString()); it.write(snapshotCsv(snapshot)) }
}

internal suspend fun restoreSnapshot(context: Context, db: PaisaDatabase, snapshot: PaisaSnapshot) =
    withContext(Dispatchers.IO) {
        backupMutex.withLock {
            validateSnapshot(snapshot)
            recoverPendingRestore(context, db)
            // A verified device-encrypted rollback is mandatory before any replacement.
            val old = captureSnapshot(context, db)
            saveLocal(context, "before-restore", old)
            val encrypted = AtomicFile(localBackupFile(context, "before-restore")).openRead().use { it.readBackupBounded() }
            val plain = decryptLocal(encrypted)
            try { check(decodeSnapshot(plain) == old) { "Rollback verification failed" } } finally { plain.fill(0) }
            replaceSnapshotDatabase(db, snapshot)
            recoverPendingRestore(context, db)
        }
    }

internal object LocalBackupSchedule {
    fun apply(context: Context) {
        val wm = WorkManager.getInstance(context)
        if (context.getSharedPreferences(BACKUP_PREFS, 0).getBoolean("automatic", false)) {
            wm.enqueueUniquePeriodicWork("paisa-local-backup", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<PaisaBackupWorker>(1, TimeUnit.DAYS).build())
        } else wm.cancelUniqueWork("paisa-local-backup")
    }
}

class PaisaBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!applicationContext.getSharedPreferences(BACKUP_PREFS, 0).getBoolean("automatic", false)) return Result.success()
        return try {
            localBackupNow(applicationContext, PaisaDatabase.get(applicationContext))
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            android.util.Log.w("PaisaBackup", "Local backup failed", e)
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}
