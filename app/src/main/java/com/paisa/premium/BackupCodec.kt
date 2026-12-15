package com.paisa.premium

import com.paisa.premium.data.*
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.Instant

internal const val BACKUP_MAX_BYTES = 32 * 1024 * 1024
internal val backupSequenceTables = listOf("accounts", "transactions", "recurring_rules", "planned_expenses", "categories")

internal data class PaisaSnapshot(
    val createdAt: Long,
    val accounts: List<AccountEntity>,
    val transactions: List<TransactionEntity>,
    val rules: List<RecurringRuleEntity>,
    val plans: List<PlannedExpenseEntity>,
    val categories: List<CategoryEntity>,
    val occurrences: List<RecurringOccurrenceEntity>,
    val sequences: Map<String, Long>,
    val insights: String?,
    val automation: Map<String, Any>
)

private fun obj(vararg values: Pair<String, Any?>) = JSONObject().apply {
    values.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
}
private fun <T> array(values: List<T>, encode: (T) -> JSONObject) = JSONArray().apply {
    values.forEach { put(encode(it)) }
}
private fun JSONObject.longExact(key: String): Long {
    val value = get(key)
    require(value is Number) { "Invalid number: " + key }
    return BigDecimal(value.toString()).longValueExact()
}
private fun JSONObject.intExact(key: String) = Math.toIntExact(longExact(key))
private fun JSONObject.nullLong(key: String): Long? = if (isNull(key) && has(key)) null else longExact(key)
private fun JSONObject.string(key: String): String {
    val value = get(key)
    require(value is String && value.length <= 100_000) { "Invalid text: " + key }
    return value
}
private fun JSONObject.nullString(key: String): String? = if (isNull(key) && has(key)) null else string(key)
private fun JSONObject.bool(key: String): Boolean = get(key) as? Boolean ?: error("Invalid flag: " + key)
private fun <T> JSONObject.rows(key: String, decode: (JSONObject) -> T): List<T> {
    val list = getJSONArray(key)
    require(list.length() <= 200_000) { "Too many records" }
    return List(list.length()) { decode(list.getJSONObject(it)) }
}

internal fun encodeSnapshot(s: PaisaSnapshot): ByteArray = obj(
    "format" to "paisa.snapshot", "version" to 1, "createdAt" to s.createdAt,
    "accounts" to array(s.accounts) { a -> obj("id" to a.id, "name" to a.name, "emoji" to a.emoji, "currency" to a.currency, "openingBalanceMinor" to a.openingBalanceMinor, "archived" to a.archived) },
    "transactions" to array(s.transactions) { t -> obj("id" to t.id, "accountId" to t.accountId, "type" to t.type, "amountMinor" to t.amountMinor, "currency" to t.currency, "category" to t.category, "note" to t.note, "occurredAt" to t.occurredAt, "transferGroupId" to t.transferGroupId) },
    "rules" to array(s.rules) { r -> obj("id" to r.id, "title" to r.title, "cadence" to r.cadence, "category" to r.category, "details" to r.details, "enabled" to r.enabled, "amountMinor" to r.amountMinor, "currency" to r.currency, "accountId" to r.accountId, "intervalCount" to r.intervalCount, "nextDueAt" to r.nextDueAt, "type" to r.type, "autoPost" to r.autoPost, "anchorDay" to r.anchorDay) },
    "plans" to array(s.plans) { p -> obj("id" to p.id, "title" to p.title, "amountMinor" to p.amountMinor, "currency" to p.currency, "category" to p.category, "dueAt" to p.dueAt, "accountId" to p.accountId, "note" to p.note, "completed" to p.completed) },
    "categories" to array(s.categories) { c -> obj("id" to c.id, "name" to c.name, "emoji" to c.emoji, "parentId" to c.parentId, "type" to c.type, "archived" to c.archived) },
    "occurrences" to array(s.occurrences) { o -> obj("ruleId" to o.ruleId, "dueDay" to o.dueDay) },
    "sequences" to JSONObject(s.sequences),
    "insights" to s.insights, "automation" to JSONObject(s.automation)
).toString().toByteArray(Charsets.UTF_8).also { require(it.size <= BACKUP_MAX_BYTES) { "Backup exceeds 32 MB" } }

internal fun decodeSnapshot(bytes: ByteArray): PaisaSnapshot {
    require(bytes.size in 1..BACKUP_MAX_BYTES) { "Invalid backup size" }
    val root = JSONObject(bytes.toString(Charsets.UTF_8))
    require(root.string("format") == "paisa.snapshot" && root.intExact("version") == 1) { "Unsupported backup format" }
    val seq = root.getJSONObject("sequences")
    val snapshot = PaisaSnapshot(
        root.longExact("createdAt"),
        root.rows("accounts") { AccountEntity(id = it.longExact("id"), name = it.string("name"), emoji = it.string("emoji"), currency = it.string("currency"), openingBalanceMinor = it.longExact("openingBalanceMinor"), archived = it.bool("archived")) },
        root.rows("transactions") { TransactionEntity(id = it.longExact("id"), accountId = it.longExact("accountId"), type = it.string("type"), amountMinor = it.longExact("amountMinor"), currency = it.string("currency"), category = it.string("category"), note = it.string("note"), occurredAt = it.longExact("occurredAt"), transferGroupId = it.nullString("transferGroupId")) },
        root.rows("rules") { RecurringRuleEntity(id = it.longExact("id"), title = it.string("title"), cadence = it.string("cadence"), category = it.string("category"), details = it.string("details"), enabled = it.bool("enabled"), amountMinor = it.longExact("amountMinor"), currency = it.string("currency"), accountId = it.nullLong("accountId"), intervalCount = it.intExact("intervalCount"), nextDueAt = it.nullLong("nextDueAt"), type = it.string("type"), autoPost = it.bool("autoPost"), anchorDay = it.intExact("anchorDay")) },
        root.rows("plans") { PlannedExpenseEntity(id = it.longExact("id"), title = it.string("title"), amountMinor = it.longExact("amountMinor"), currency = it.string("currency"), category = it.string("category"), dueAt = it.longExact("dueAt"), accountId = it.nullLong("accountId"), note = it.string("note"), completed = it.bool("completed")) },
        root.rows("categories") { CategoryEntity(id = it.longExact("id"), name = it.string("name"), emoji = it.string("emoji"), parentId = it.nullLong("parentId"), type = it.string("type"), archived = it.bool("archived")) },
        root.rows("occurrences") { RecurringOccurrenceEntity(it.longExact("ruleId"), it.longExact("dueDay")) },
        backupSequenceTables.associateWith { seq.longExact(it) },
        (if (root.has("insights") && root.isNull("insights")) null else (root.get("insights") as? String ?: error("Invalid insights"))), decodeAutomation(root.getJSONObject("automation"))
    )
    validateSnapshot(snapshot)
    return snapshot
}

internal fun decodeAutomation(root: JSONObject): Map<String, Any> {
    val result = mutableMapOf<String, Any>()
    val flags = notificationOptions.map { it.first } + "showAmounts"
    flags.forEach { key -> if (root.has(key)) result[key] = root.bool(key) }
    if (root.has("leadDays")) result["leadDays"] = root.intExact("leadDays").also { require(it in 0..7) }
    if (root.has("dailyHour")) result["dailyHour"] = root.intExact("dailyHour").also { require(it in 0..23) }
    return result
}

internal fun validateSnapshot(s: PaisaSnapshot) {
    require(s.createdAt > 0)
    fun ids(values: List<Long>): Set<Long> {
        require(values.size <= 200_000 && values.all { it in 1 until Long.MAX_VALUE })
        return values.toSet().also { require(it.size == values.size) { "Duplicate record ID" } }
    }
    fun currency(value: String) = value.isNotBlank() && value.length <= 16
    val accountIds = ids(s.accounts.map { it.id })
    val transactionIds = ids(s.transactions.map { it.id })
    val ruleIds = ids(s.rules.map { it.id })
    val planIds = ids(s.plans.map { it.id })
    val categoryIds = ids(s.categories.map { it.id })
    require(s.accounts.all { currency(it.currency) })
    require(s.transactions.all { it.accountId in accountIds && it.amountMinor >= 0 && currency(it.currency) && it.type in listOf("INCOME", "EXPENSE", "TRANSFER_IN", "TRANSFER_OUT") })
    require(s.rules.all { (it.accountId == null || it.accountId in accountIds) && it.amountMinor >= 0 && currency(it.currency) && it.intervalCount in 1..99 && it.anchorDay in 0..31 && it.type in listOf("INCOME", "EXPENSE") })
    require(s.plans.all { (it.accountId == null || it.accountId in accountIds) && it.amountMinor >= 0 && currency(it.currency) })
    require(s.categories.all { it.parentId == null || it.parentId in categoryIds })
    require(s.occurrences.size <= 200_000 && s.occurrences.toSet().size == s.occurrences.size && s.occurrences.all { it.ruleId in 1 until Long.MAX_VALUE && it.dueDay in -365_000_000_000L..365_000_000_000L })
    val maxIds = listOf(accountIds.maxOrNull(), transactionIds.maxOrNull(), (ruleIds + s.occurrences.map { it.ruleId }).maxOrNull(), planIds.maxOrNull(), categoryIds.maxOrNull())
    backupSequenceTables.forEachIndexed { i, table ->
        require((s.sequences[table] ?: -1) in (maxIds[i] ?: 0L) until Long.MAX_VALUE) { "Invalid record sequence" }
    }
    decodeInsights(s.insights)
    decodeAutomation(JSONObject(s.automation))
}

// CSV is for spreadsheets, not a restorable backup. Neutralize formula-like text cells.
internal fun csvCell(text: String): String {
    val trimmed = text.trimStart()
    val safe = if (trimmed.firstOrNull() in listOf('=', '+', '-', '@') || text.firstOrNull() in listOf('\t', '\r', '\n')) "'" + text else text
    return "\"" + safe.replace("\"", "\"\"") + "\""
}
internal fun snapshotCsv(s: PaisaSnapshot): String = buildString {
    append("id,account_id,account_name,type,amount,currency,category,note,occurred_at_utc,transfer_group\r\n")
    val accounts = s.accounts.associateBy { it.id }
    s.transactions.forEach { t ->
        append(t.id).append(',').append(t.accountId).append(',')
        append(csvCell(accounts[t.accountId]?.name.orEmpty())).append(',')
        append(csvCell(t.type)).append(',').append(BigDecimal.valueOf(t.amountMinor, 2).toPlainString()).append(',')
        append(csvCell(t.currency)).append(',').append(csvCell(t.category)).append(',').append(csvCell(t.note)).append(',')
        append(csvCell(Instant.ofEpochMilli(t.occurredAt).toString())).append(',').append(csvCell(t.transferGroupId.orEmpty())).append("\r\n")
    }
}
