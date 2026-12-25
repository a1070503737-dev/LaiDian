package com.callerfloat

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object OnlineTagLookup {
    private const val PREF_CUSTOM = "custom_notes"
    private const val PREF_CACHE = "online_tag_cache"
    private const val PREF_HISTORY = "call_history"
    private const val CACHE_TTL_MS = 7L * 24 * 60 * 60 * 1000
    private const val CACHE_SCHEMA_VERSION = 2
    private const val KEY_CACHE_SCHEMA = "_cache_schema_ver"

    fun saveCustomNote(context: Context, rawNumber: String, note: String) {
        val clean = PhoneGeoLookup.normalizeNumber(rawNumber)
        if (clean.isEmpty()) return
        context.getSharedPreferences(PREF_CUSTOM, Context.MODE_PRIVATE)
            .edit()
            .putString(clean, note.trim())
            .apply()
    }

    fun getCustomNote(context: Context, clean: String): String? {
        val v = context.getSharedPreferences(PREF_CUSTOM, Context.MODE_PRIVATE)
            .getString(clean, null)
        return if (v.isNullOrBlank()) null else v
    }

    fun appendHistory(context: Context, info: CallerInfo, isOutgoing: Boolean = false) {
        val prefs = context.getSharedPreferences(PREF_HISTORY, Context.MODE_PRIVATE)
        val ts = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date())
        val dir = if (isOutgoing) "↗去电" else "↙来电"
        val locPart = listOf(info.location, info.carrier).filter { it.isNotBlank() }.joinToString(" · ")
        val tagPart = if (info.tag.isNotBlank()) " [${info.tag}]" else ""
        val entry = "$ts $dir ${info.formattedNumber}  $locPart$tagPart"
        val existing = prefs.getString("list", "").orEmpty()
            .lines()
            .filter { it.isNotBlank() }
            .toMutableList()
        existing.removeAll { it.contains(info.formattedNumber) && it.startsWith(ts.substring(0, 5)) }
        existing.add(0, entry)
        val trimmed = existing.take(20).joinToString("\n")
        prefs.edit().putString("list", trimmed).apply()
    }

    fun getHistoryText(context: Context): String {
        val raw = context.getSharedPreferences(PREF_HISTORY, Context.MODE_PRIVATE)
            .getString("list", "").orEmpty()
        return if (raw.isBlank()) "暂无记录（测试或来电后会自动显示在这里）" else raw
    }

    fun lookupContactName(context: Context, rawNumber: String): String? {
        return try {
            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(rawNumber)
            )
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Step 1: Instant offline lookup (<5ms) combining:
     * Custom Note -> Contacts -> Updatable Spam/Scam DB -> Built-in Yellow Pages -> Cache -> phone.dat.
     */
    fun lookupInstant(context: Context, rawNumber: String): CallerInfo {
        val base = PhoneGeoLookup.lookupOffline(context, rawNumber)
        val clean = base.rawNumber

        // 1. User custom note takes top priority
        getCustomNote(context, clean)?.let { note ->
            val risk = classifyTextRisk(note, defaultRisk = RiskLevel.CUSTOM)
            return base.copy(
                tag = "备注：$note",
                source = "自定义备注",
                risk = risk,
                isLoadingOnline = false
            )
        }

        // 2. Local contact name
        lookupContactName(context, rawNumber)?.let { name ->
            return base.copy(
                tag = "通讯录联系人：$name",
                source = "本机通讯录",
                risk = RiskLevel.CUSTOM,
                isLoadingOnline = false
            )
        }

        // 3. Updatable offline spam/scam/service database
        val dbMatch = SpamDatabase.lookup(context, rawNumber, clean)
        val ypEntry = YellowPagesRepository.lookupByNumber(context, clean)
        if (dbMatch != null && dbMatch.isExact) {
            return base.copy(
                tag = dbMatch.tag,
                source = "防诈/服务号码库",
                risk = dbMatch.risk,
                isLoadingOnline = false,
                logoUrl = ypEntry?.logo.orEmpty(),
                brandDomain = ypEntry?.domain.orEmpty(),
                brandCategory = ypEntry?.category.orEmpty()
            )
        }

        // 3.5 Updatable Life Yellow Pages exact match
        ypEntry?.let { yp ->
            val detail = if (yp.desc.isNotBlank()) "${yp.name} · ${yp.desc}" else yp.name
            return base.copy(
                location = "官方生活黄页 · ${yp.category}",
                tag = detail,
                source = "生活黄页库",
                risk = RiskLevel.SERVICE,
                isLoadingOnline = false,
                logoUrl = yp.logo,
                brandDomain = yp.domain,
                brandCategory = yp.category
            )
        }

        // 4. Built-in official yellow pages already matched
        if (base.source == "内置官方黄页") {
            return base.copy(isLoadingOnline = false)
        }

        // 5. Local online cache (preserve higher risk if DB prefix already flagged DANGER/WARN)
        getCachedTag(context, clean)?.let { (cachedTag, cachedSource) ->
            val cachedRisk = classifyTextRisk(cachedTag, defaultRisk = base.risk)
            val mergedRisk = mergeHigherRisk(cachedRisk, dbMatch?.risk ?: base.risk)
            return base.copy(
                tag = cachedTag,
                source = "$cachedSource (缓存)",
                risk = mergedRisk,
                isLoadingOnline = false
            )
        }

        // 6. Updatable DB prefix rule match (e.g. 0095 scam, 170 virtual, 9521 telemarketing)
        if (dbMatch != null) {
            val shouldAlsoQueryWeb = !rawNumber.trim().startsWith("+") &&
                !rawNumber.trim().startsWith("00") &&
                clean.length >= 7
            return base.copy(
                tag = dbMatch.tag,
                source = "防诈号段库",
                risk = mergeHigherRisk(dbMatch.risk, base.risk),
                isLoadingOnline = shouldAlsoQueryWeb
            )
        }

        // Otherwise return offline geo immediately and mark online lookup pending
        return base.copy(isLoadingOnline = true)
    }

    /**
     * Step 2: Async live web lookup for spam / courier / delivery / company tags.
     */
    suspend fun enrichOnline(context: Context, instant: CallerInfo): CallerInfo = withContext(Dispatchers.IO) {
        if (!instant.isLoadingOnline || instant.rawNumber.length < 5) {
            return@withContext instant.copy(isLoadingOnline = false)
        }
        val clean = instant.rawNumber

        val found = queryCustomApi(context, clean)
            ?: querySogouMobile(clean)
            ?: queryBingCn(clean)
        if (found != null) {
            val (tagText, srcName) = found
            putCachedTag(context, clean, tagText, srcName)
            val onlineRisk = classifyTextRisk(tagText, defaultRisk = instant.risk)
            return@withContext instant.copy(
                tag = tagText,
                source = srcName,
                risk = mergeHigherRisk(onlineRisk, instant.risk),
                isLoadingOnline = false
            )
        }

        return@withContext instant.copy(
            tag = if (instant.tag.isNotBlank()) instant.tag else "暂未查到异常标记",
            isLoadingOnline = false
        )
    }

    private fun mergeHigherRisk(a: RiskLevel, b: RiskLevel): RiskLevel {
        fun weight(r: RiskLevel) = when (r) {
            RiskLevel.DANGER -> 4
            RiskLevel.WARN -> 3
            RiskLevel.CUSTOM -> 2
            RiskLevel.SERVICE -> 1
            RiskLevel.NORMAL -> 0
        }
        return if (weight(a) >= weight(b)) a else b
    }

    private fun queryCustomApi(context: Context, clean: String): Pair<String, String>? {
        val tpl = ThirdPartyConfig.getCustomLookupApiUrl(context)
        if (tpl.isBlank()) return null
        return try {
            val url = if (tpl.contains("{number}")) {
                tpl.replace("{number}", URLEncoder.encode(clean, "UTF-8"))
            } else {
                val sep = if (tpl.contains("?")) "&" else "?"
                "${tpl}${sep}number=${URLEncoder.encode(clean, "UTF-8")}"
            }
            val body = httpGet(url, 4000)?.trim() ?: return null
            if (body.isEmpty()) return null
            if (body.startsWith("{")) {
                val json = org.json.JSONObject(body)
                val extracted = extractTagFromJson(json)
                if (!extracted.isNullOrBlank()) return extracted to "第三方自定义API"
            } else if (body.length in 2..40 && !body.contains("<html", ignoreCase = true)) {
                return body to "第三方自定义API"
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun extractTagFromJson(json: org.json.JSONObject): String? {
        val directKeys = listOf("tag", "label", "mark", "type", "name", "company", "caller", "title", "desc")
        for (k in directKeys) {
            val v = json.optString(k).trim()
            if (v.length in 2..36 && v != "null" && v != "ok" && v != "success") return v
        }
        for (nestKey in listOf("data", "result", "info")) {
            val sub = json.optJSONObject(nestKey) ?: continue
            extractTagFromJson(sub)?.let { return it }
        }
        return null
    }

    private fun querySogouMobile(clean: String): Pair<String, String>? {
        return try {
            val url = "https://wap.sogou.com/web/searchList.jsp?keyword=${URLEncoder.encode(clean, "UTF-8")}"
            val html = httpGet(url, 3500) ?: return null
            if (html.contains("SourceVerifyCode") || html.length < 4000) return null
            val text = stripHtml(html)
            extractCallerTag(clean, text)?.let { it to "搜狗/电话邦" }
        } catch (_: Exception) {
            null
        }
    }

    private fun queryBingCn(clean: String): Pair<String, String>? {
        return try {
            val url = "https://cn.bing.com/search?q=${URLEncoder.encode("$clean 电话 标记", "UTF-8")}"
            val html = httpGet(url, 3500) ?: return null
            val text = stripHtml(html)
            extractCallerTag(clean, text)?.let { it to "全网公开标记" }
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(urlStr: String, timeoutMs: Int): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            instanceFollowRedirects = true
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 15; SM-S9480) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
            )
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
        }
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else null
        } finally {
            conn.disconnect()
        }
    }

    private fun stripHtml(html: String): String {
        val noScript = html.replace(Regex("<(script|style)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
        return noScript.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ")
    }

    private fun extractCallerTag(clean: String, text: String): String? {
        // Build formatted variants of the number so we only inspect snippets that actually mention this exact number
        val formattedDash = if (clean.length == 11 && clean.startsWith("1")) {
            "${clean.substring(0, 3)}-${clean.substring(3, 7)}-${clean.substring(7)}"
        } else clean
        val formattedSpace = if (clean.length == 11 && clean.startsWith("1")) {
            "${clean.substring(0, 3)} ${clean.substring(3, 7)} ${clean.substring(7)}"
        } else clean

        // Collect all occurrences of the exact number in the page (skip first hit if it's just the search box header)
        val windows = ArrayList<String>()
        val searchTokens = listOf(clean, formattedDash, formattedSpace).distinct()
        for (token in searchTokens) {
            var pos = text.indexOf(token)
            var hitIndex = 0
            while (pos >= 0 && windows.size < 8) {
                // Skip very early page header/search input echo (first 120 chars) when another hit exists
                if (pos > 80 || hitIndex > 0) {
                    val start = maxOf(0, pos - 40)
                    val end = minOf(text.length, pos + token.length + 140)
                    windows.add(text.substring(start, end))
                }
                hitIndex++
                pos = text.indexOf(token, pos + token.length)
            }
        }
        // If the exact phone number doesn't even appear in search results, never guess!
        if (windows.isEmpty()) return null

        val strictPatterns = listOf(
            // Pattern A: Crowd-sourced explicit count (Sogou / 360 / DianhuaBang / Tencent)
            Regex("""被\s*(\d{1,6})\s*(?:位|名|个)?(?:用户|网友|人)?标记为[“"：:\s]*([\u4e00-\u9fa5A-Za-z0-9/]{2,14})"""),
            // Pattern B: Provider name directly paired with explicit tag
            Regex("""(?:搜狗号码通|360手机卫士|腾讯手机管家|电话邦|泰迪熊|百度手机卫士)[^。！？\n]{0,20}?(诈骗电话|骚扰电话|广告推销|推销电话|房产中介|保险理财|贷款推销|金融贷款|快递送餐|快递外卖|外卖送餐|响一声|疑似诈骗|疑似骚扰|[\u4e00-\u9fa5]{2,10}(?:快递|速运|物流|外卖|银行|保险|有限公司))"""),
            // Pattern C: Explicit "标记为 / 号码标记" label right next to this number
            Regex("""(?:号码标记|标记为|标注为)[“"：:\s]*(诈骗电话|骚扰电话|广告推销|推销电话|房产中介|保险理财|贷款推销|金融贷款|快递送餐|快递外卖|外卖送餐|响一声|疑似诈骗|疑似骚扰|[\u4e00-\u9fa5]{2,10}(?:快递|速运|物流|外卖|银行|保险|有限公司))""")
        )

        val boilerplateBlacklist = listOf(
            "查询", "怎么", "如何", "取消", "申诉", "免费", "工具", "平台", "大全", "示例", "说明"
        )

        for (win in windows) {
            for (rx in strictPatterns) {
                val m = rx.find(win) ?: continue
                val candidate = if (m.groupValues.size >= 3 && m.groupValues[1].all { it.isDigit() }) {
                    val count = m.groupValues[1].toIntOrNull() ?: 0
                    val label = m.groupValues[2].trim()
                    if (count <= 0 || label.length < 2) continue
                    if (boilerplateBlacklist.any { label.contains(it) }) continue
                    "$label（${count}人标记）"
                } else {
                    val label = m.groupValues[1].trim()
                    if (label.length < 2) continue
                    if (boilerplateBlacklist.any { label.contains(it) }) continue
                    label
                }
                return candidate
            }
        }
        return null
    }

    private fun classifyTextRisk(text: String, defaultRisk: RiskLevel): RiskLevel {
        return when {
            listOf("诈骗", "高危", "黑名单", "骗子", "催收").any { text.contains(it) } -> RiskLevel.DANGER
            listOf("骚扰", "推销", "广告", "中介", "贷款", "理财", "营销", "保险", "外呼", "虚拟").any { text.contains(it) } -> RiskLevel.WARN
            listOf("快递", "外卖", "送餐", "顺丰", "京东", "美团", "饿了么", "银行", "客服", "官方", "反诈").any { text.contains(it) } -> RiskLevel.SERVICE
            else -> defaultRisk
        }
    }

    private fun ensureCacheSchema(context: Context) {
        val prefs = context.getSharedPreferences(PREF_CACHE, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_CACHE_SCHEMA, 0) < CACHE_SCHEMA_VERSION) {
            prefs.edit().clear().putInt(KEY_CACHE_SCHEMA, CACHE_SCHEMA_VERSION).apply()
        }
    }

    private fun getCachedTag(context: Context, clean: String): Pair<String, String>? {
        ensureCacheSchema(context)
        val raw = context.getSharedPreferences(PREF_CACHE, Context.MODE_PRIVATE).getString(clean, null) ?: return null
        val parts = raw.split("||")
        if (parts.size != 3) return null
        val ts = parts[0].toLongOrNull() ?: return null
        if (System.currentTimeMillis() - ts > CACHE_TTL_MS) return null
        return parts[1] to parts[2]
    }

    private fun putCachedTag(context: Context, clean: String, tag: String, src: String) {
        ensureCacheSchema(context)
        context.getSharedPreferences(PREF_CACHE, Context.MODE_PRIVATE)
            .edit()
            .putString(clean, "${System.currentTimeMillis()}||$tag||$src")
            .apply()
    }
}
