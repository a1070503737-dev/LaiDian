package com.callerfloat

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class YellowPageEntry(
    val name: String,
    val number: String,
    val display: String,
    val category: String,
    val desc: String,
    val keywords: String,
    val logo: String = ""
)

data class YellowPagesStatus(
    val version: String,
    val updatedAt: String,
    val count: Int,
    val categories: List<String>
)

object YellowPagesRepository {
    private const val REPO_OWNER = "a1070503737-dev"
    private const val REPO_NAME = "LaiDian"
    private const val FILE_NAME = "yellow_pages.json"

    private val REMOTE_URLS = listOf(
        "GitHub 直连" to "https://raw.githubusercontent.com/$REPO_OWNER/$REPO_NAME/main/db/$FILE_NAME",
        "jsDelivr CDN" to "https://cdn.jsdelivr.net/gh/$REPO_OWNER/$REPO_NAME@main/db/$FILE_NAME"
    )

    private data class LoadedYellowPages(
        val version: String,
        val updatedAt: String,
        val items: List<YellowPageEntry>,
        val byNumber: Map<String, YellowPageEntry>,
        val categories: List<String>
    )

    @Volatile
    private var loaded: LoadedYellowPages? = null

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (loaded != null) return
        val localFile = File(context.filesDir, FILE_NAME)
        val assetJson = runCatching {
            context.assets.open(FILE_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()
        val assetDb = assetJson?.let { runCatching { parse(it) }.getOrNull() }

        val localDb = if (localFile.exists()) {
            runCatching { parse(localFile.readText(Charsets.UTF_8)) }.getOrNull()
        } else null

        loaded = when {
            localDb != null && assetDb != null -> {
                if (isNewerVersion(localDb.version, assetDb.version) || localDb.version == assetDb.version) {
                    localDb
                } else {
                    localFile.delete()
                    assetDb
                }
            }
            localDb != null -> localDb
            assetDb != null -> assetDb
            else -> LoadedYellowPages("0", "-", emptyList(), emptyMap(), emptyList())
        }
    }

    fun getAll(context: Context): List<YellowPageEntry> {
        ensureLoaded(context)
        return loaded?.items.orEmpty()
    }

    fun getStatus(context: Context): YellowPagesStatus {
        ensureLoaded(context)
        val db = loaded ?: LoadedYellowPages("0", "-", emptyList(), emptyMap(), emptyList())
        return YellowPagesStatus(
            version = db.version,
            updatedAt = db.updatedAt,
            count = db.items.size,
            categories = db.categories
        )
    }

    fun search(context: Context, query: String, category: String?): List<YellowPageEntry> {
        val all = getAll(context)
        val q = query.trim().lowercase(Locale.CHINA)
        val qDigits = q.replace(Regex("[^0-9]"), "")
        return all.filter { item ->
            val catOk = category.isNullOrBlank() || category == "全部" || item.category == category
            if (!catOk) return@filter false
            if (q.isEmpty()) return@filter true
            item.name.lowercase(Locale.CHINA).contains(q) ||
                item.desc.lowercase(Locale.CHINA).contains(q) ||
                item.keywords.lowercase(Locale.CHINA).contains(q) ||
                item.category.lowercase(Locale.CHINA).contains(q) ||
                item.display.lowercase(Locale.CHINA).contains(q) ||
                (qDigits.isNotEmpty() && item.number.contains(qDigits))
        }
    }

    fun lookupByNumber(context: Context, cleanNumber: String): YellowPageEntry? {
        ensureLoaded(context)
        return loaded?.byNumber?.get(cleanNumber)
    }

    suspend fun updateFromCloud(context: Context): Result<Pair<YellowPagesStatus, String>> =
        withContext(Dispatchers.IO) {
            ensureLoaded(context)
            var lastErr: Throwable? = null
            for ((srcName, url) in REMOTE_URLS) {
                try {
                    val raw = fetchText(url)
                    val parsed = parse(raw)
                    if (parsed.items.isEmpty()) throw IllegalStateException("黄页数据为空")
                    val localFile = File(context.filesDir, FILE_NAME)
                    val tmpFile = File(context.filesDir, "$FILE_NAME.tmp")
                    tmpFile.writeText(raw, Charsets.UTF_8)
                    if (!tmpFile.renameTo(localFile)) {
                        tmpFile.copyTo(localFile, overwrite = true)
                        tmpFile.delete()
                    }
                    synchronized(this@YellowPagesRepository) {
                        loaded = parsed
                    }
                    return@withContext Result.success(
                        YellowPagesStatus(parsed.version, parsed.updatedAt, parsed.items.size, parsed.categories) to srcName
                    )
                } catch (e: Throwable) {
                    lastErr = e
                }
            }
            Result.failure(lastErr ?: IllegalStateException("无法连接生活黄页云端库"))
        }

    private fun parse(jsonText: String): LoadedYellowPages {
        val root = JSONObject(jsonText)
        val version = root.optString("version").trim().ifEmpty { "1.0" }
        val updatedAt = root.optString("updated_at").trim().ifEmpty { "-" }
        val items = ArrayList<YellowPageEntry>()
        val byNumber = LinkedHashMap<String, YellowPageEntry>()
        val categories = LinkedHashSet<String>()

        val arr = root.optJSONArray("items")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name").trim()
                val num = o.optString("number").replace(Regex("[^0-9]"), "")
                if (name.isEmpty() || num.isEmpty()) continue
                val display = o.optString("display").trim().ifEmpty { num }
                val category = o.optString("category").trim().ifEmpty { "其他服务" }
                val desc = o.optString("desc").trim()
                val keywords = o.optString("keywords").trim()
                val logo = o.optString("logo").trim()
                val entry = YellowPageEntry(name, num, display, category, desc, keywords, logo)
                items.add(entry)
                if (!byNumber.containsKey(num)) {
                    byNumber[num] = entry
                }
                categories.add(category)
            }
        }
        return LoadedYellowPages(version, updatedAt, items, byNumber, categories.toList())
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
            if (code != HttpURLConnection.HTTP_OK) throw IllegalStateException("HTTP $code")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
