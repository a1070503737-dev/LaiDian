package com.callerfloat

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SpamRuleMatch(
    val tag: String,
    val risk: RiskLevel,
    val isExact: Boolean,
    val category: String
)

data class SpamDbStatus(
    val version: String,
    val updatedAt: String,
    val exactCount: Int,
    val prefixCount: Int,
    val sourceLabel: String,
    val lastSyncTime: String
)

data class SpamDbUpdateResult(
    val updated: Boolean,
    val oldVersion: String,
    val newVersion: String,
    val exactCount: Int,
    val prefixCount: Int,
    val sourceUsed: String
)

object SpamDatabase {
    private const val REPO_OWNER = "a1070503737-dev"
    private const val REPO_NAME = "LaiDian"
    private const val DB_FILE_NAME = "spam_db.json"
    private const val CUSTOM_DB_FILE_NAME = "custom_spam_db.dat"
    private const val PREF_DB = "spam_db_meta"
    private const val KEY_LAST_SYNC_MS = "last_sync_ms"
    private const val KEY_SOURCE = "db_source"
    private const val AUTO_SYNC_INTERVAL_MS = 24L * 60 * 60 * 1000

    private val REMOTE_URLS = listOf(
        "GitHub 直连" to "https://raw.githubusercontent.com/$REPO_OWNER/$REPO_NAME/main/db/spam_db.json",
        "jsDelivr CDN" to "https://cdn.jsdelivr.net/gh/$REPO_OWNER/$REPO_NAME@main/db/spam_db.json"
    )

    private data class PrefixRule(
        val prefix: String,
        val tag: String,
        val category: String,
        val risk: RiskLevel,
        val minLen: Int
    )

    private data class ExactRule(
        val tag: String,
        val category: String,
        val risk: RiskLevel
    )

    private data class LoadedDb(
        val version: String,
        val updatedAt: String,
        val exactMap: Map<String, ExactRule>,
        val prefixRules: List<PrefixRule>
    )

    @Volatile
    private var loaded: LoadedDb? = null

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (loaded != null) return
        val localFile = File(context.filesDir, DB_FILE_NAME)
        val assetJson = runCatching {
            context.assets.open(DB_FILE_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()
        val assetDb = assetJson?.let { runCatching { parseDb(it) }.getOrNull() }

        val localDb = if (localFile.exists()) {
            runCatching { parseDb(localFile.readText(Charsets.UTF_8)) }.getOrNull()
        } else null

        val baseDb = when {
            localDb != null && assetDb != null -> {
                if (isNewerVersion(localDb.version, assetDb.version) || localDb.version == assetDb.version) {
                    localDb
                } else {
                    // App upgraded with a newer bundled DB than old local cache
                    localFile.delete()
                    assetDb
                }
            }
            localDb != null -> localDb
            assetDb != null -> assetDb
            else -> LoadedDb("0", "-", emptyMap(), emptyList())
        }
        loaded = mergeCustomSpamFile(context, baseDb)
    }

    private fun mergeCustomSpamFile(context: Context, base: LoadedDb): LoadedDb {
        val customFile = File(context.filesDir, CUSTOM_DB_FILE_NAME)
        if (!customFile.exists()) return base
        val extra = runCatching { parseFlexible(customFile.readText(Charsets.UTF_8)) }.getOrNull() ?: return base
        if (extra.exactMap.isEmpty() && extra.prefixRules.isEmpty()) return base
        val mergedExact = LinkedHashMap<String, ExactRule>(base.exactMap)
        mergedExact.putAll(extra.exactMap)
        val mergedPrefixes = (base.prefixRules + extra.prefixRules)
            .distinctBy { "${it.prefix}_${it.minLen}" }
            .sortedByDescending { it.prefix.length }
        return base.copy(exactMap = mergedExact, prefixRules = mergedPrefixes)
    }

    /**
     * Looks up a raw or normalized number against the updatable offline spam/scam/service DB.
     * Note: rawNumber preserves leading "+" or "00" so international scam prefixes like +95 / 0095 work accurately.
     */
    fun lookup(context: Context, rawNumber: String, normalizedClean: String): SpamRuleMatch? {
        ensureLoaded(context)
        val db = loaded ?: return null

        // Build international-aware candidate for prefix rules: convert leading "+" (non +86) to "00"
        val stripped = rawNumber.replace(Regex("[^0-9+]"), "")
        val intlCandidate = when {
            stripped.startsWith("+") && !stripped.startsWith("+86") -> "00" + stripped.substring(1)
            else -> normalizedClean
        }

        // 1. Exact number match (highest offline precision)
        db.exactMap[normalizedClean]?.let { rule ->
            return SpamRuleMatch(
                tag = rule.tag,
                risk = rule.risk,
                isExact = true,
                category = rule.category
            )
        }

        // 2. Prefix rule match (sorted longest-prefix first)
        for (rule in db.prefixRules) {
            val target = if (rule.prefix.startsWith("00")) intlCandidate else normalizedClean
            if (target.length >= rule.minLen && target.startsWith(rule.prefix)) {
                return SpamRuleMatch(
                    tag = rule.tag,
                    risk = rule.risk,
                    isExact = false,
                    category = rule.category
                )
            }
        }
        return null
    }

    fun getStatus(context: Context): SpamDbStatus {
        ensureLoaded(context)
        val db = loaded ?: LoadedDb("0", "-", emptyMap(), emptyList())
        val prefs = context.getSharedPreferences(PREF_DB, Context.MODE_PRIVATE)
        val lastSyncMs = prefs.getLong(KEY_LAST_SYNC_MS, 0L)
        val localExists = File(context.filesDir, DB_FILE_NAME).exists()
        val sourceLabel = if (localExists) {
            prefs.getString(KEY_SOURCE, "云端同步") ?: "云端同步"
        } else {
            "内置初始库"
        }
        val lastSyncStr = if (lastSyncMs > 0L) {
            SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(lastSyncMs))
        } else {
            "尚未云端同步"
        }
        return SpamDbStatus(
            version = db.version,
            updatedAt = db.updatedAt,
            exactCount = db.exactMap.size,
            prefixCount = db.prefixRules.size,
            sourceLabel = sourceLabel,
            lastSyncTime = lastSyncStr
        )
    }

    fun shouldAutoSync(context: Context): Boolean {
        val lastSync = context.getSharedPreferences(PREF_DB, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_SYNC_MS, 0L)
        return (System.currentTimeMillis() - lastSync) > AUTO_SYNC_INTERVAL_MS
    }

    suspend fun updateFromCloud(context: Context, force: Boolean = true): Result<SpamDbUpdateResult> =
        withContext(Dispatchers.IO) {
            ensureLoaded(context)
            val currentDb = loaded ?: LoadedDb("0", "-", emptyMap(), emptyList())

            var lastError: Throwable? = null
            for ((sourceName, url) in REMOTE_URLS) {
                try {
                    val rawJson = fetchText(url)
                    val remoteDb = parseDb(rawJson)
                    if (remoteDb.exactMap.isEmpty() && remoteDb.prefixRules.isEmpty()) {
                        throw IllegalStateException("云端号码库为空")
                    }

                    val prefs = context.getSharedPreferences(PREF_DB, Context.MODE_PRIVATE)
                    val isNewer = isNewerVersion(remoteDb.version, currentDb.version)
                    val localFile = File(context.filesDir, DB_FILE_NAME)

                    if (isNewer || force || !localFile.exists()) {
                        val tmpFile = File(context.filesDir, "$DB_FILE_NAME.tmp")
                        tmpFile.writeText(rawJson, Charsets.UTF_8)
                        if (!tmpFile.renameTo(localFile)) {
                            tmpFile.copyTo(localFile, overwrite = true)
                            tmpFile.delete()
                        }
                        synchronized(this@SpamDatabase) {
                            loaded = mergeCustomSpamFile(context, remoteDb)
                        }
                        prefs.edit()
                            .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
                            .putString(KEY_SOURCE, "云端同步 ($sourceName)")
                            .apply()
                    } else {
                        prefs.edit().putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis()).apply()
                    }

                    // Also sync user's custom third-party spam DB subscription if configured
                    val customUrl = ThirdPartyConfig.getCustomSpamDbUrl(context)
                    var finalSource = sourceName
                    if (customUrl.isNotBlank()) {
                        runCatching {
                            val customRaw = fetchText(customUrl)
                            val parsedCustom = parseFlexible(customRaw)
                            if (parsedCustom.exactMap.isNotEmpty() || parsedCustom.prefixRules.isNotEmpty()) {
                                File(context.filesDir, CUSTOM_DB_FILE_NAME).writeText(customRaw, Charsets.UTF_8)
                                synchronized(this@SpamDatabase) {
                                    loaded = mergeCustomSpamFile(context, remoteDb)
                                }
                                finalSource = "$sourceName + 第三方源"
                            }
                        }
                    } else {
                        val cf = File(context.filesDir, CUSTOM_DB_FILE_NAME)
                        if (cf.exists()) {
                            cf.delete()
                            synchronized(this@SpamDatabase) { loaded = remoteDb }
                        }
                    }

                    val active = loaded ?: remoteDb
                    return@withContext Result.success(
                        SpamDbUpdateResult(
                            updated = isNewer,
                            oldVersion = currentDb.version,
                            newVersion = active.version,
                            exactCount = active.exactMap.size,
                            prefixCount = active.prefixRules.size,
                            sourceUsed = finalSource
                        )
                    )
                } catch (e: Throwable) {
                    lastError = e
                }
            }
            Result.failure(lastError ?: IllegalStateException("无法连接号码库服务器"))
        }

    private fun parseFlexible(rawText: String): LoadedDb {
        val trimmed = rawText.trim()
        if (trimmed.startsWith("{")) return parseDb(trimmed)
        // Plain text / CSV format: "number,tag[,risk]" or "number tag" per line (# comments ignored)
        val exactMap = LinkedHashMap<String, ExactRule>()
        for (line in trimmed.lines()) {
            val l = line.trim()
            if (l.isEmpty() || l.startsWith("#") || l.startsWith("//")) continue
            val parts = if (l.contains(",")) l.split(",") else l.split(Regex("\\s+"), limit = 3)
            val num = parts.getOrNull(0).orEmpty().replace(Regex("[^0-9]"), "")
            val tag = parts.getOrNull(1).orEmpty().trim()
            if (num.length < 3 || tag.isEmpty()) continue
            val riskRaw = parts.getOrNull(2).orEmpty().trim()
            val risk = if (riskRaw.isNotEmpty()) {
                parseRisk(riskRaw)
            } else if (tag.contains("诈") || tag.contains("高危") || tag.contains("黑")) {
                RiskLevel.DANGER
            } else {
                RiskLevel.WARN
            }
            exactMap[num] = ExactRule(tag, "third_party", risk)
        }
        return LoadedDb("custom", "-", exactMap, emptyList())
    }

    private fun parseDb(jsonText: String): LoadedDb {
        val root = JSONObject(jsonText)
        val version = root.optString("version").trim().ifEmpty { "1.0" }
        val updatedAt = root.optString("updated_at").trim().ifEmpty { "-" }

        val exactMap = LinkedHashMap<String, ExactRule>()
        val exactArr = root.optJSONArray("exact")
        if (exactArr != null) {
            for (i in 0 until exactArr.length()) {
                val obj = exactArr.optJSONObject(i) ?: continue
                val num = obj.optString("number").replace(Regex("[^0-9]"), "")
                val tag = obj.optString("tag").trim()
                if (num.isEmpty() || tag.isEmpty()) continue
                val category = obj.optString("category", "spam")
                val risk = parseRisk(obj.optString("risk", "WARN"))
                exactMap[num] = ExactRule(tag, category, risk)
            }
        }

        val prefixes = ArrayList<PrefixRule>()
        val prefixArr = root.optJSONArray("prefixes")
        if (prefixArr != null) {
            for (i in 0 until prefixArr.length()) {
                val obj = prefixArr.optJSONObject(i) ?: continue
                val prefix = obj.optString("prefix").replace(Regex("[^0-9]"), "")
                val tag = obj.optString("tag").trim()
                if (prefix.isEmpty() || tag.isEmpty()) continue
                val category = obj.optString("category", "spam")
                val risk = parseRisk(obj.optString("risk", "WARN"))
                val minLen = obj.optInt("min_len", prefix.length)
                prefixes.add(PrefixRule(prefix, tag, category, risk, minLen))
            }
        }
        // Longest prefix matches first (e.g., 0095 before 00, 9521 before 952)
        prefixes.sortByDescending { it.prefix.length }

        return LoadedDb(version, updatedAt, exactMap, prefixes)
    }

    private fun parseRisk(raw: String): RiskLevel {
        return when (raw.uppercase(Locale.US)) {
            "DANGER" -> RiskLevel.DANGER
            "WARN" -> RiskLevel.WARN
            "SERVICE" -> RiskLevel.SERVICE
            "CUSTOM" -> RiskLevel.CUSTOM
            else -> RiskLevel.NORMAL
        }
    }

    private fun isNewerVersion(remote: String, current: String): Boolean {
        val r = remote.split(".").map { it.toIntOrNull() ?: 0 }
        val c = current.split(".").map { it.toIntOrNull() ?: 0 }
        val max = maxOf(r.size, c.size)
        for (i in 0 until max) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private fun fetchText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "CallerFloat-Android")
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("HTTP $code")
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
