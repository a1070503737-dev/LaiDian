package com.callerfloat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

data class BrandSpec(
    val key: String,
    val label: String,
    val subLabel: String = "",
    val bgStart: Int,
    val bgEnd: Int,
    val textColor: Int = Color.WHITE,
    val accentDot: Int = 0
)

object BrandLogoProvider {
    private const val REPO_OWNER = "a1070503737-dev"
    private const val REPO_NAME = "LaiDian"

    private val memoryCache = LruCache<String, Bitmap>(120)

    private val NON_BRAND_WORDS = listOf(
        "骚扰", "诈骗", "推销", "广告", "中介", "催收", "贷款", "响一声",
        "暂未查到", "异常", "未知", "虚拟运营商", "外呼号段", "企业/外呼",
        "通讯录联系人", "境外", "高危", "甄别", "固定电话"
    )

    private val NUMBER_BRANDS: Map<String, BrandSpec> = mapOf(
        // 通信运营商
        "10086" to BrandSpec("cmcc", "移动", "10086", 0xFF0085D0.toInt(), 0xFF00A8E8.toInt(), accentDot = 0xFF8CC63F.toInt()),
        "10085" to BrandSpec("cmcc", "移动", "10085", 0xFF0085D0.toInt(), 0xFF00A8E8.toInt(), accentDot = 0xFF8CC63F.toInt()),
        "10086999" to BrandSpec("cmcc", "移动", "", 0xFF0085D0.toInt(), 0xFF00A8E8.toInt(), accentDot = 0xFF8CC63F.toInt()),
        "10010" to BrandSpec("unicom", "联通", "10010", 0xFFE60012.toInt(), 0xFFC80010.toInt()),
        "10016" to BrandSpec("unicom", "联通", "10016", 0xFFE60012.toInt(), 0xFFC80010.toInt()),
        "10015" to BrandSpec("unicom", "联通", "", 0xFFE60012.toInt(), 0xFFC80010.toInt()),
        "10000" to BrandSpec("telecom", "电信", "10000", 0xFF005BAC.toInt(), 0xFF0077CC.toInt(), accentDot = 0xFF38BDF8.toInt()),
        "10001" to BrandSpec("telecom", "电信", "10001", 0xFF005BAC.toInt(), 0xFF0077CC.toInt(), accentDot = 0xFF38BDF8.toInt()),
        "10005" to BrandSpec("telecom", "电信", "", 0xFF005BAC.toInt(), 0xFF0077CC.toInt(), accentDot = 0xFF38BDF8.toInt()),
        "10006" to BrandSpec("telecom", "电信", "", 0xFF005BAC.toInt(), 0xFF0077CC.toInt(), accentDot = 0xFF38BDF8.toInt()),
        "10099" to BrandSpec("cbn", "广电", "5G", 0xFF1D4ED8.toInt(), 0xFFDC2626.toInt()),

        // 快递外卖
        "95338" to BrandSpec("sf", "SF", "顺丰", 0xFF1F2329.toInt(), 0xFF111317.toInt(), accentDot = 0xFFE11D48.toInt()),
        "4008111111" to BrandSpec("sf", "SF", "顺丰", 0xFF1F2329.toInt(), 0xFF111317.toInt(), accentDot = 0xFFE11D48.toInt()),
        "950616" to BrandSpec("jd", "JD", "物流", 0xFFE1251B.toInt(), 0xFFB91C1C.toInt()),
        "950618" to BrandSpec("jd_mall", "JD", "京东", 0xFFE1251B.toInt(), 0xFFB91C1C.toInt()),
        "11183" to BrandSpec("ems", "EMS", "邮政", 0xFF007A3D.toInt(), 0xFF005C2E.toInt(), accentDot = 0xFFF97316.toInt()),
        "95118" to BrandSpec("ems", "EMS", "邮政", 0xFF007A3D.toInt(), 0xFF005C2E.toInt(), accentDot = 0xFFF97316.toInt()),
        "11185" to BrandSpec("post", "邮政", "11185", 0xFF007A3D.toInt(), 0xFF005C2E.toInt()),
        "95311" to BrandSpec("zto", "ZTO", "中通", 0xFF0066CC.toInt(), 0xFF004C99.toInt()),
        "95554" to BrandSpec("yto", "YTO", "圆通", 0xFF5B21B6.toInt(), 0xFF3B0764.toInt()),
        "95543" to BrandSpec("sto", "STO", "申通", 0xFFF97316.toInt(), 0xFFEA580C.toInt()),
        "95546" to BrandSpec("yunda", "韵达", "快递", 0xFFFACC15.toInt(), 0xFFEAB308.toInt(), textColor = 0xFF18181B.toInt()),
        "95353" to BrandSpec("deppon", "德邦", "物流", 0xFF1E3A8A.toInt(), 0xFF172554.toInt(), accentDot = 0xFFFACC15.toInt()),
        "956025" to BrandSpec("jt", "J&T", "极兔", 0xFFE11D48.toInt(), 0xFFBE123C.toInt()),
        "9519666" to BrandSpec("cainiao", "菜鸟", "裹裹", 0xFF2563EB.toInt(), 0xFF1D4ED8.toInt()),
        "95324" to BrandSpec("kye", "跨越", "速运", 0xFF6D28D9.toInt(), 0xFF4C1D95.toInt()),
        "10107888" to BrandSpec("meituan", "美团", "", 0xFFFFD100.toInt(), 0xFFF5B800.toInt(), textColor = 0xFF18181B.toInt()),
        "10109777" to BrandSpec("meituan", "美团", "优选", 0xFFFFD100.toInt(), 0xFFF5B800.toInt(), textColor = 0xFF18181B.toInt()),
        "95172" to BrandSpec("meituan", "美团", "金融", 0xFFFFD100.toInt(), 0xFFF5B800.toInt(), textColor = 0xFF18181B.toInt()),
        "10105757" to BrandSpec("eleme", "饿了么", "", 0xFF0085FF.toInt(), 0xFF0066CC.toInt()),

        // 银行保险
        "95588" to BrandSpec("icbc", "工行", "ICBC", 0xFFC8102E.toInt(), 0xFF991B1B.toInt()),
        "95533" to BrandSpec("ccb", "建行", "CCB", 0xFF003B8F.toInt(), 0xFF002766.toInt()),
        "95599" to BrandSpec("abc", "农行", "ABC", 0xFF008866.toInt(), 0xFF00664D.toInt()),
        "95566" to BrandSpec("boc", "中行", "BOC", 0xFFA71930.toInt(), 0xFF7F1D1D.toInt()),
        "95559" to BrandSpec("bocom", "交行", "", 0xFF00338D.toInt(), 0xFF002266.toInt()),
        "95555" to BrandSpec("cmb", "招行", "CMB", 0xFFD91E2A.toInt(), 0xFFB91C1C.toInt()),
        "95580" to BrandSpec("psbc", "邮储", "", 0xFF007E47.toInt(), 0xFF005C34.toInt()),
        "95511" to BrandSpec("pingan", "平安", "", 0xFFFA541C.toInt(), 0xFFD4380D.toInt()),
        "955118" to BrandSpec("pingan", "平安", "", 0xFFFA541C.toInt(), 0xFFD4380D.toInt()),
        "95512" to BrandSpec("pingan", "平安", "产险", 0xFFFA541C.toInt(), 0xFFD4380D.toInt()),
        "95568" to BrandSpec("cmbc", "民生", "", 0xFF005BAC.toInt(), 0xFF007A5E.toInt()),
        "95528" to BrandSpec("spdb", "浦发", "", 0xFF0A2A66.toInt(), 0xFF1D4ED8.toInt()),
        "95561" to BrandSpec("cib", "兴业", "", 0xFF004B97.toInt(), 0xFF003366.toInt()),
        "95595" to BrandSpec("ceb", "光大", "", 0xFF6B21A8.toInt(), 0xFF581C87.toInt(), accentDot = 0xFFFACC15.toInt()),
        "95558" to BrandSpec("citic", "中信", "", 0xFFC8102E.toInt(), 0xFF991B1B.toInt()),
        "95508" to BrandSpec("cgb", "广发", "", 0xFFB91C1C.toInt(), 0xFF7F1D1D.toInt()),
        "95577" to BrandSpec("hxb", "华夏", "", 0xFFDC2626.toInt(), 0xFF991B1B.toInt()),
        "95516" to BrandSpec("unionpay", "银联", "云闪付", 0xFF007B84.toInt(), 0xFFDC2626.toInt()),
        "95518" to BrandSpec("picc", "人保", "PICC", 0xFFC8102E.toInt(), 0xFF991B1B.toInt()),
        "95519" to BrandSpec("chinalife", "国寿", "", 0xFF00843D.toInt(), 0xFF00612C.toInt()),
        "95500" to BrandSpec("cpic", "太保", "", 0xFF0052A5.toInt(), 0xFF003875.toInt()),

        // 互联网电商
        "95188" to BrandSpec("alipay", "支", "支付宝", 0xFF1677FF.toInt(), 0xFF0958D9.toInt()),
        "95017" to BrandSpec("wechat", "微信", "支付", 0xFF07C160.toInt(), 0xFF059669.toInt()),
        "9510211" to BrandSpec("taobao", "淘", "淘宝", 0xFFFF5000.toInt(), 0xFFEA580C.toInt()),
        "02153395288" to BrandSpec("pdd", "拼", "拼多多", 0xFFE02E24.toInt(), 0xFFB91C1C.toInt()),
        "95152" to BrandSpec("douyin", "抖音", "", 0xFF111827.toInt(), 0xFF030712.toInt(), accentDot = 0xFF22D3EE.toInt()),

        // 手机家电汽车
        "4008105858" to BrandSpec("samsung", "三星", "Galaxy", 0xFF1428A0.toInt(), 0xFF0C1A70.toInt()),
        "4006668800" to BrandSpec("apple", "Apple", "苹果", 0xFF27272A.toInt(), 0xFF09090B.toInt()),
        "950800" to BrandSpec("huawei", "华为", "HUAWEI", 0xFFCF0A2C.toInt(), 0xFF991B1B.toInt()),
        "950816" to BrandSpec("xiaomi", "MI", "小米", 0xFFFF6900.toInt(), 0xFFEA580C.toInt()),
        "95018" to BrandSpec("oppo", "OPPO", "", 0xFF008A50.toInt(), 0xFF046C42.toInt()),
        "4006789688" to BrandSpec("vivo", "vivo", "", 0xFF415FFF.toInt(), 0xFF2541CC.toInt()),
        "95179" to BrandSpec("haier", "海尔", "Haier", 0xFF005AAA.toInt(), 0xFF003D75.toInt()),
        "4008899315" to BrandSpec("midea", "美的", "Midea", 0xFF0092D8.toInt(), 0xFF006FA6.toInt()),
        "95082" to BrandSpec("gree", "格力", "GREE", 0xFF004EA2.toInt(), 0xFF003570.toInt()),
        "950858" to BrandSpec("byd", "BYD", "比亚迪", 0xFF18181B.toInt(), 0xFF09090B.toInt(), accentDot = 0xFFDC2626.toInt()),
        "4009100707" to BrandSpec("tesla", "T", "Tesla", 0xFFCC0000.toInt(), 0xFF990000.toInt()),
        "4006860900" to BrandSpec("lixiang", "理想", "LI", 0xFF0F3D3E.toInt(), 0xFF0A2A2B.toInt()),
        "4009996699" to BrandSpec("nio", "NIO", "蔚来", 0xFF0284C7.toInt(), 0xFF0369A1.toInt()),
        "4007836688" to BrandSpec("xpeng", "小鹏", "XPENG", 0xFF1E293B.toInt(), 0xFF0F172A.toInt(), accentDot = 0xFF38BDF8.toInt()),
        "4001826888" to BrandSpec("xiaomiev", "MI", "汽车", 0xFFFF6900.toInt(), 0xFFEA580C.toInt()),

        // 出行、能源、应急政务
        "12306" to BrandSpec("12306", "12306", "铁路", 0xFF00529B.toInt(), 0xFF00386B.toInt()),
        "95598" to BrandSpec("grid", "电网", "95598", 0xFF006B5B.toInt(), 0xFF004D40.toInt(), accentDot = 0xFFFACC15.toInt()),
        "96110" to BrandSpec("antifraud", "反诈", "96110", 0xFF1D4ED8.toInt(), 0xFF1E3A8A.toInt(), accentDot = 0xFFEF4444.toInt()),
        "110" to BrandSpec("110", "110", "报警", 0xFF1D4ED8.toInt(), 0xFF1E3A8A.toInt()),
        "120" to BrandSpec("120", "120", "急救", 0xFFDC2626.toInt(), 0xFF991B1B.toInt()),
        "119" to BrandSpec("119", "119", "火警", 0xFFEA580C.toInt(), 0xFFC2410C.toInt()),
        "122" to BrandSpec("122", "122", "交警", 0xFF0284C7.toInt(), 0xFF0369A1.toInt()),
        "12345" to BrandSpec("12345", "12345", "政务", 0xFFB91C1C.toInt(), 0xFF991B1B.toInt()),
        "12315" to BrandSpec("12315", "12315", "消协", 0xFF2563EB.toInt(), 0xFF1D4ED8.toInt()),
        "12123" to BrandSpec("12123", "12123", "交管", 0xFF0369A1.toInt(), 0xFF0C4A6E.toInt())
    )

    private val KEYWORD_BRANDS: List<Pair<String, String>> = listOf(
        "顺丰" to "95338",
        "中国移动" to "10086",
        "中国联通" to "10010",
        "中国电信" to "10000",
        "中国广电" to "10099",
        "京东物流" to "950616",
        "京东" to "950618",
        "中通" to "95311",
        "圆通" to "95554",
        "申通" to "95543",
        "韵达" to "95546",
        "德邦" to "95353",
        "极兔" to "956025",
        "菜鸟" to "9519666",
        "跨越" to "95324",
        "邮政" to "11183",
        "EMS" to "11183",
        "美团" to "10107888",
        "饿了么" to "10105757",
        "支付宝" to "95188",
        "微信" to "95017",
        "淘宝" to "9510211",
        "天猫" to "9510211",
        "拼多多" to "02153395288",
        "抖音" to "95152",
        "工商银行" to "95588",
        "建设银行" to "95533",
        "农业银行" to "95599",
        "中国银行" to "95566",
        "交通银行" to "95559",
        "招商银行" to "95555",
        "邮储" to "95580",
        "平安" to "95511",
        "民生银行" to "95568",
        "浦发" to "95528",
        "兴业" to "95561",
        "光大" to "95595",
        "中信" to "95558",
        "广发" to "95508",
        "华夏" to "95577",
        "人保" to "95518",
        "中国人寿" to "95519",
        "太平洋保险" to "95500",
        "三星" to "4008105858",
        "苹果" to "4006668800",
        "Apple" to "4006668800",
        "华为" to "950800",
        "小米汽车" to "4001826888",
        "小米" to "950816",
        "OPPO" to "95018",
        "vivo" to "4006789688",
        "海尔" to "95179",
        "美的" to "4008899315",
        "格力" to "95082",
        "比亚迪" to "950858",
        "特斯拉" to "4009100707",
        "理想" to "4006860900",
        "蔚来" to "4009996699",
        "小鹏" to "4007836688",
        "国家电网" to "95598",
        "南方电网" to "95598",
        "反诈" to "96110",
        "12306" to "12306"
    )

    fun clearMemoryCache() {
        memoryCache.evictAll()
    }

    fun resolveBrandSpec(cleanNumber: String, tagOrName: String, category: String = ""): BrandSpec? {
        NUMBER_BRANDS[cleanNumber]?.let { return it }
        if (cleanNumber.startsWith("95092")) {
            return NUMBER_BRANDS["95338"]
        }
        if (tagOrName.isNotBlank()) {
            val upper = tagOrName.uppercase(Locale.US)
            for ((kw, mappedNum) in KEYWORD_BRANDS) {
                if (tagOrName.contains(kw) || upper.contains(kw.uppercase(Locale.US))) {
                    NUMBER_BRANDS[mappedNum]?.let { return it }
                }
            }
        }
        if (category.isNotBlank() && tagOrName.isNotBlank()) {
            val shortLabel = tagOrName.replace(Regex("[^\\u4e00-\\u9fa5A-Za-z0-9]"), "").take(2)
            if (shortLabel.isNotEmpty()) {
                val (c1, c2) = categoryColors(category)
                return BrandSpec("cat_${shortLabel}_$category", shortLabel, "", c1, c2)
            }
        }
        return null
    }

    /**
     * Synchronous instant circular brand bitmap:
     * 1) Real official HD logo from memory / local disk cache (if previously fetched)
     * 2) Instant crisp built-in brand-colored circular badge
     */
    fun getLogoSync(
        context: Context,
        cleanNumber: String,
        tagOrName: String,
        logoUrl: String = "",
        domain: String = "",
        category: String = "",
        sizePx: Int = 144
    ): Bitmap? {
        val realKey = buildRealCacheKey(logoUrl, domain, tagOrName)
        if (realKey != null && ThirdPartyConfig.isCloudLogosEnabled(context)) {
            val memKey = "real_${realKey}_$sizePx"
            memoryCache.get(memKey)?.let { return it }
            val diskFile = File(File(context.filesDir, "logos"), "$realKey.png")
            if (diskFile.exists()) {
                val decoded = runCatching { BitmapFactory.decodeFile(diskFile.absolutePath) }.getOrNull()
                if (decoded != null) {
                    val fullBleed = logoUrl.contains("mzstatic.com") || realKey.startsWith("itunes_")
                    val circular = toCircularLogo(decoded, sizePx, fullBleed = fullBleed)
                    memoryCache.put(memKey, circular)
                    return circular
                }
            }
        }

        val spec = resolveBrandSpec(cleanNumber, tagOrName, category) ?: return null
        val key = "spec_${spec.key}_${spec.label}_${spec.subLabel}_$sizePx"
        memoryCache.get(key)?.let { return it }
        val bmp = renderBrandBadge(spec, sizePx)
        memoryCache.put(key, bmp)
        return bmp
    }

    /**
     * Async real HD official company logo loader:
     * 1) Explicit logo URL (Apple App Store HD artworkUrl / GitHub db/logos/<file>.png / custom HTTPS URL)
     * 2) Dynamic China App Store official app icon search (covers 1000s of Chinese brands automatically!)
     * 3) Domain HD favicon fallback (Google s2/favicons 128px + icon.horse, rejecting 16x16 generic globes)
     * Permanently cached to local disk so future calls display offline in < 2ms!
     */
    suspend fun loadRealLogoAsync(
        context: Context,
        cleanNumber: String,
        tagOrName: String,
        logoUrl: String = "",
        domain: String = "",
        sizePx: Int = 144
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (!ThirdPartyConfig.isCloudLogosEnabled(context)) return@withContext null

        val resolvedLogoUrl = logoUrl.ifBlank {
            YellowPagesRepository.lookupByNumber(context, cleanNumber)?.logo.orEmpty()
        }
        val resolvedDomain = domain.ifBlank {
            YellowPagesRepository.lookupByNumber(context, cleanNumber)?.domain.orEmpty()
        }
        val realKey = buildRealCacheKey(resolvedLogoUrl, resolvedDomain, tagOrName) ?: return@withContext null
        val memKey = "real_${realKey}_$sizePx"
        memoryCache.get(memKey)?.let { return@withContext it }

        val dir = File(context.filesDir, "logos").apply { mkdirs() }
        val diskFile = File(dir, "$realKey.png")
        if (diskFile.exists()) {
            val decoded = runCatching { BitmapFactory.decodeFile(diskFile.absolutePath) }.getOrNull()
            if (decoded != null) {
                val fullBleed = resolvedLogoUrl.contains("mzstatic.com") || realKey.startsWith("itunes_")
                val circular = toCircularLogo(decoded, sizePx, fullBleed = fullBleed)
                memoryCache.put(memKey, circular)
                return@withContext circular
            }
        }

        // Source 1: Explicit logo URL (Apple CDN / custom HTTPS / GitHub db/logos/)
        if (resolvedLogoUrl.isNotBlank()) {
            val candidates = if (resolvedLogoUrl.startsWith("http://") || resolvedLogoUrl.startsWith("https://")) {
                listOf(resolvedLogoUrl)
            } else {
                val cleanPath = resolvedLogoUrl.trimStart('/')
                listOf(
                    "https://raw.githubusercontent.com/$REPO_OWNER/$REPO_NAME/main/db/logos/$cleanPath",
                    "https://cdn.jsdelivr.net/gh/$REPO_OWNER/$REPO_NAME@main/db/logos/$cleanPath"
                )
            }
            for (u in candidates) {
                val bytes = downloadBytes(u) ?: continue
                val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                if (decoded.width >= 32 && decoded.height >= 32) {
                    runCatching { diskFile.writeBytes(bytes) }
                    val fullBleed = u.contains("mzstatic.com")
                    val circular = toCircularLogo(decoded, sizePx, fullBleed = fullBleed)
                    memoryCache.put(memKey, circular)
                    return@withContext circular
                }
            }
        }

        // Source 2: Dynamic Apple China App Store official icon lookup for ANY Chinese company/brand
        val queryBrand = extractCleanBrandQuery(tagOrName)
        if (queryBrand != null) {
            val artUrl = searchChinaAppStoreIcon(queryBrand)
            if (artUrl != null) {
                val bytes = downloadBytes(artUrl)
                if (bytes != null) {
                    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (decoded != null && decoded.width >= 48) {
                        runCatching { diskFile.writeBytes(bytes) }
                        val circular = toCircularLogo(decoded, sizePx, fullBleed = true)
                        memoryCache.put(memKey, circular)
                        return@withContext circular
                    }
                }
            }
        }

        // Source 3: Official domain HD favicon fallback (Google 128px -> icon.horse)
        if (resolvedDomain.isNotBlank()) {
            val favUrls = listOf(
                "https://www.google.com/s2/favicons?domain=${URLEncoder.encode(resolvedDomain, "UTF-8")}&sz=128",
                "https://icon.horse/icon/${URLEncoder.encode(resolvedDomain, "UTF-8")}"
            )
            for (u in favUrls) {
                val bytes = downloadBytes(u) ?: continue
                val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                if (decoded.width >= 32 && decoded.height >= 32) {
                    runCatching { diskFile.writeBytes(bytes) }
                    val circular = toCircularLogo(decoded, sizePx, fullBleed = false)
                    memoryCache.put(memKey, circular)
                    return@withContext circular
                }
            }
        }

        null
    }

    /**
     * Silently pre-warms top frequent brand logos into local disk cache so they show in < 2ms offline.
     */
    suspend fun prewarmTopLogos(context: Context, limit: Int = 30) = withContext(Dispatchers.IO) {
        if (!ThirdPartyConfig.isCloudLogosEnabled(context)) return@withContext
        val entries = YellowPagesRepository.getAll(context)
        val priorityNums = listOf(
            "10086", "10010", "10000", "95338", "950616", "11183", "95311", "95554",
            "10107888", "10105757", "95588", "95533", "95599", "95566", "95555", "95511",
            "95188", "95017", "9510211", "950618", "95152", "4008105858", "4006668800",
            "950800", "950816", "95598", "96110", "12306", "950858", "4009100707"
        )
        val byNum = entries.associateBy { it.number }
        var count = 0
        for (num in priorityNums) {
            if (count >= limit) break
            val entry = byNum[num] ?: continue
            if (entry.logo.isNotBlank() || entry.domain.isNotBlank()) {
                val realKey = buildRealCacheKey(entry.logo, entry.domain, entry.name) ?: continue
                val diskFile = File(File(context.filesDir, "logos"), "$realKey.png")
                if (!diskFile.exists()) {
                    loadRealLogoAsync(context, entry.number, entry.name, entry.logo, entry.domain, 144)
                }
                count++
            }
        }
    }

    private fun buildRealCacheKey(logoUrl: String, domain: String, tagOrName: String): String? {
        return when {
            logoUrl.isNotBlank() -> "url_${hashKey(logoUrl)}"
            domain.isNotBlank() -> "dom_${hashKey(domain.lowercase(Locale.US))}"
            else -> {
                val brand = extractCleanBrandQuery(tagOrName) ?: return null
                "itunes_${hashKey(brand)}"
            }
        }
    }

    private fun extractCleanBrandQuery(raw: String): String? {
        if (raw.isBlank()) return null
        if (NON_BRAND_WORDS.any { raw.contains(it) }) return null
        var cleaned = raw
            .substringBefore("·")
            .substringBefore("（")
            .substringBefore("(")
            .substringBefore("/")
            .replace("备注：", "")
            .replace("官方客服", "")
            .replace("官方服务", "")
            .replace("客服热线", "")
            .replace("服务热线", "")
            .replace("消费者", "")
            .replace("客服", "")
            .replace("官方", "")
            .replace("电话", "")
            .trim()
        if (cleaned.length < 2 || cleaned.length > 14) return null
        if (cleaned.all { it.isDigit() }) return null
        return cleaned
    }

    private fun searchChinaAppStoreIcon(brandQuery: String): String? {
        val url = "https://itunes.apple.com/search?country=cn&entity=software&limit=2&term=${URLEncoder.encode(brandQuery, "UTF-8")}"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 6_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0")
        }
        return try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val results = json.optJSONArray("results") ?: return null
            val qChars = brandQuery.lowercase(Locale.CHINA).filter { !it.isWhitespace() }.toSet()
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val trackName = item.optString("trackName").lowercase(Locale.CHINA)
                val sellerName = item.optString("sellerName").lowercase(Locale.CHINA)
                val combined = "$trackName $sellerName"
                val overlap = qChars.count { combined.contains(it) }
                val minNeed = if (qChars.size <= 2) qChars.size else 2
                if (overlap >= minNeed) {
                    val art = item.optString("artworkUrl100").trim()
                    if (art.isNotEmpty()) {
                        return art.replace("100x100bb.jpg", "180x180bb.jpg")
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadBytes(urlStr: String): ByteArray? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6_000
            readTimeout = 8_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15)")
        }
        return try {
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.use { it.readBytes() }.takeIf { it.size > 200 }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun renderBrandBadge(spec: BrandSpec, sizePx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val r = sizePx / 2f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, sizePx.toFloat(), sizePx.toFloat(),
                spec.bgStart, spec.bgEnd, Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(r, r, r, bgPaint)

        val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, r * 1.15f,
                Color.argb(46, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(r, r, r - sizePx * 0.02f, glossPaint)

        if (spec.accentDot != 0) {
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = spec.accentDot }
            canvas.drawCircle(sizePx * 0.77f, sizePx * 0.25f, sizePx * 0.095f, dotPaint)
        }

        val mainLen = spec.label.length
        val mainSizeFactor = when {
            mainLen <= 1 -> 0.48f
            mainLen == 2 -> 0.34f
            mainLen == 3 -> 0.27f
            mainLen == 4 -> 0.23f
            else -> 0.19f
        }
        val mainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = spec.textColor
            textSize = sizePx * mainSizeFactor
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val mainBounds = Rect()
        mainPaint.getTextBounds(spec.label, 0, spec.label.length, mainBounds)

        if (spec.subLabel.isBlank()) {
            val baselineY = r - (mainBounds.top + mainBounds.bottom) / 2f
            canvas.drawText(spec.label, r, baselineY, mainPaint)
        } else {
            val mainCenterY = sizePx * 0.43f
            val mainBaseline = mainCenterY - (mainBounds.top + mainBounds.bottom) / 2f
            canvas.drawText(spec.label, r, mainBaseline, mainPaint)

            val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(
                    215,
                    Color.red(spec.textColor),
                    Color.green(spec.textColor),
                    Color.blue(spec.textColor)
                )
                textSize = sizePx * if (spec.subLabel.length <= 3) 0.16f else 0.135f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val subBounds = Rect()
            subPaint.getTextBounds(spec.subLabel, 0, spec.subLabel.length, subBounds)
            val subCenterY = sizePx * 0.74f
            val subBaseline = subCenterY - (subBounds.top + subBounds.bottom) / 2f
            canvas.drawText(spec.subLabel, r, subBaseline, subPaint)
        }

        return bmp
    }

    private fun toCircularLogo(src: Bitmap, sizePx: Int, fullBleed: Boolean): Bitmap {
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val path = Path().apply {
            addCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(path)
        canvas.drawColor(Color.WHITE)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (fullBleed) {
            // Center-crop edge-to-edge so full-bleed App Store icons look like native circular orbs
            val scale = maxOf(sizePx / src.width.toFloat(), sizePx / src.height.toFloat())
            val dw = src.width * scale
            val dh = src.height * scale
            val left = (sizePx - dw) / 2f
            val top = (sizePx - dh) / 2f
            canvas.drawBitmap(src, null, RectF(left, top, left + dw, top + dh), paint)
        } else {
            val pad = sizePx * 0.10f
            val avail = sizePx - pad * 2f
            val scale = minOf(avail / src.width.toFloat(), avail / src.height.toFloat())
            val dw = src.width * scale
            val dh = src.height * scale
            val left = (sizePx - dw) / 2f
            val top = (sizePx - dh) / 2f
            canvas.drawBitmap(src, null, RectF(left, top, left + dw, top + dh), paint)
        }
        canvas.restore()
        return out
    }

    private fun categoryColors(category: String): Pair<Int, Int> {
        return when (category) {
            "紧急政务" -> 0xFFB91C1C.toInt() to 0xFF7F1D1D.toInt()
            "水电燃气" -> 0xFF0F766E.toInt() to 0xFF115E59.toInt()
            "快递外卖" -> 0xFFD97706.toInt() to 0xFFB45309.toInt()
            "银行信用" -> 0xFF1D4ED8.toInt() to 0xFF1E3A8A.toInt()
            "保险证券" -> 0xFF6D28D9.toInt() to 0xFF4C1D95.toInt()
            "通信运营商" -> 0xFF0284C7.toInt() to 0xFF0369A1.toInt()
            "出行航空" -> 0xFF4F46E5.toInt() to 0xFF3730A3.toInt()
            "互联网电商" -> 0xFFEA580C.toInt() to 0xFFC2410C.toInt()
            "手机数码" -> 0xFF334155.toInt() to 0xFF1E293B.toInt()
            "家电家居" -> 0xFF0369A1.toInt() to 0xFF0C4A6E.toInt()
            "汽车服务" -> 0xFF18181B.toInt() to 0xFF09090B.toInt()
            else -> 0xFF2563EB.toInt() to 0xFF1E40AF.toInt()
        }
    }

    private fun hashKey(raw: String): String {
        val md = MessageDigest.getInstance("MD5").digest(raw.toByteArray(Charsets.UTF_8))
        return md.joinToString("") { "%02x".format(it) }.take(16)
    }
}
