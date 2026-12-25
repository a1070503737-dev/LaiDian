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
    val logo: String = "",
    val domain: String = ""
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
    private const val CUSTOM_FILE_NAME = "custom_yellow_pages.dat"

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

        val baseDb = when {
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
        loaded = mergeCustomYellowPages(context, baseDb)
    }

    private fun mergeCustomYellowPages(context: Context, base: LoadedYellowPages): LoadedYellowPages {
        val customFile = File(context.filesDir, CUSTOM_FILE_NAME)
        if (!customFile.exists()) return base
        val extra = runCatching { parseFlexible(customFile.readText(Charsets.UTF_8)) }.getOrNull() ?: return base
        if (extra.items.isEmpty()) return base
        val mergedItems = ArrayList<YellowPageEntry>(base.items.size + extra.items.size)
        val mergedByNum = LinkedHashMap<String, YellowPageEntry>(base.byNumber)
        val mergedCats = LinkedHashSet<String>(base.categories)
        mergedItems.addAll(extra.items)
        mergedItems.addAll(base.items)
        for (e in extra.items) {
            mergedByNum[e.number] = e
            mergedCats.add(e.category)
        }
        return base.copy(items = mergedItems, byNumber = mergedByNum, categories = mergedCats.toList())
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
                        loaded = mergeCustomYellowPages(context, parsed)
                    }
                    var finalSrc = srcName
                    val customUrl = ThirdPartyConfig.getCustomYellowPagesUrl(context)
                    if (customUrl.isNotBlank()) {
                        runCatching {
                            val customRaw = fetchText(customUrl)
                            val parsedCustom = parseFlexible(customRaw)
                            if (parsedCustom.items.isNotEmpty()) {
                                File(context.filesDir, CUSTOM_FILE_NAME).writeText(customRaw, Charsets.UTF_8)
                                synchronized(this@YellowPagesRepository) {
                                    loaded = mergeCustomYellowPages(context, parsed)
                                }
                                finalSrc = "$srcName + 第三方黄页"
                            }
                        }
                    } else {
                        val cf = File(context.filesDir, CUSTOM_FILE_NAME)
                        if (cf.exists()) {
                            cf.delete()
                            synchronized(this@YellowPagesRepository) { loaded = parsed }
                        }
                    }
                    val active = loaded ?: parsed
                    return@withContext Result.success(
                        YellowPagesStatus(active.version, active.updatedAt, active.items.size, active.categories) to finalSrc
                    )
                } catch (e: Throwable) {
                    lastErr = e
                }
            }
            Result.failure(lastErr ?: IllegalStateException("无法连接生活黄页云端库"))
        }

    private fun parseFlexible(rawText: String): LoadedYellowPages {
        val trimmed = rawText.trim()
        if (trimmed.startsWith("{")) return parse(trimmed)
        // Plain text / CSV: "number,name[,category[,desc[,logo]]]"
        val items = ArrayList<YellowPageEntry>()
        val byNum = LinkedHashMap<String, YellowPageEntry>()
        val cats = LinkedHashSet<String>()
        for (line in trimmed.lines()) {
            val l = line.trim()
            if (l.isEmpty() || l.startsWith("#") || l.startsWith("//")) continue
            val parts = l.split(",")
            val num = parts.getOrNull(0).orEmpty().replace(Regex("[^0-9]"), "")
            val name = parts.getOrNull(1).orEmpty().trim()
            if (num.length < 3 || name.isEmpty()) continue
            val cat = parts.getOrNull(2).orEmpty().trim().ifEmpty { "第三方黄页" }
            val desc = parts.getOrNull(3).orEmpty().trim()
            val logo = parts.getOrNull(4).orEmpty().trim()
            val e = YellowPageEntry(name, num, num, cat, desc, "$name $cat $num", logo, "")
            items.add(e)
            byNum[num] = e
            cats.add(cat)
        }
        return LoadedYellowPages("custom", "-", items, byNum, cats.toList())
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
                val domain = o.optString("domain").trim()
                val entry = YellowPageEntry(name, num, display, category, desc, keywords, logo, domain)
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
