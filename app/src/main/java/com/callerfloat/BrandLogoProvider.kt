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
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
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

    private val memoryCache = LruCache<String, Bitmap>(80)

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
        "95518" to BrandSpec("picc", "人保", "PICC", 0xFFC8102E.toInt(), 0xFF991B1B.toInt()),
        "95519" to BrandSpec("chinalife", "国寿", "", 0xFF00843D.toInt(), 0xFF00612C.toInt()),
        "95500" to BrandSpec("cpic", "太保", "", 0xFF0052A5.toInt(), 0xFF003875.toInt()),
        "95522" to BrandSpec("taikang", "泰康", "", 0xFFEA580C.toInt(), 0xFFC2410C.toInt()),
        "95510" to BrandSpec("sinosig", "阳光", "", 0xFFF59E0B.toInt(), 0xFFD97706.toInt()),
        "95303" to BrandSpec("zhongan", "众安", "", 0xFF10B981.toInt(), 0xFF059669.toInt()),

        // 互联网电商
        "95188" to BrandSpec("alipay", "支", "支付宝", 0xFF1677FF.toInt(), 0xFF0958D9.toInt()),
        "95017" to BrandSpec("wechat", "微信", "支付", 0xFF07C160.toInt(), 0xFF059669.toInt()),
        "9510211" to BrandSpec("taobao", "淘", "淘宝", 0xFFFF5000.toInt(), 0xFFEA580C.toInt()),
        "02153395288" to BrandSpec("pdd", "拼", "拼多多", 0xFFE02E24.toInt(), 0xFFB91C1C.toInt()),
        "95152" to BrandSpec("douyin", "抖音", "", 0xFF111827.toInt(), 0xFF030712.toInt(), accentDot = 0xFF22D3EE.toInt()),
        "950515" to BrandSpec("douyin", "抖音", "电商", 0xFF111827.toInt(), 0xFF030712.toInt(), accentDot = 0xFFF43F5E.toInt()),
        "950525" to BrandSpec("douyin", "抖音", "生活", 0xFF111827.toInt(), 0xFF030712.toInt(), accentDot = 0xFF22D3EE.toInt()),

        // 手机家电
        "4008105858" to BrandSpec("samsung", "三星", "Galaxy", 0xFF1428A0.toInt(), 0xFF0C1A70.toInt()),
        "4006668800" to BrandSpec("apple", "Apple", "苹果", 0xFF27272A.toInt(), 0xFF09090B.toInt()),
        "950800" to BrandSpec("huawei", "华为", "HUAWEI", 0xFFCF0A2C.toInt(), 0xFF991B1B.toInt()),
        "950816" to BrandSpec("xiaomi", "MI", "小米", 0xFFFF6900.toInt(), 0xFFEA580C.toInt()),
        "4001005678" to BrandSpec("xiaomi", "MI", "小米", 0xFFFF6900.toInt(), 0xFFEA580C.toInt()),
        "95018" to BrandSpec("oppo", "OPPO", "", 0xFF008A50.toInt(), 0xFF046C42.toInt()),
        "4006789688" to BrandSpec("vivo", "vivo", "", 0xFF415FFF.toInt(), 0xFF2541CC.toInt()),
        "95179" to BrandSpec("haier", "海尔", "Haier", 0xFF005AAA.toInt(), 0xFF003D75.toInt()),
        "4008899315" to BrandSpec("midea", "美的", "Midea", 0xFF0092D8.toInt(), 0xFF006FA6.toInt()),
        "95082" to BrandSpec("gree", "格力", "GREE", 0xFF004EA2.toInt(), 0xFF003570.toInt()),

        // 汽车服务
        "950858" to BrandSpec("byd", "BYD", "比亚迪", 0xFF18181B.toInt(), 0xFF09090B.toInt(), accentDot = 0xFFDC2626.toInt()),
        "4009100707" to BrandSpec("tesla", "T", "Tesla", 0xFFCC0000.toInt(), 0xFF990000.toInt()),
        "4006860900" to BrandSpec("lixiang", "理想", "LI", 0xFF0F3D3E.toInt(), 0xFF0A2A2B.toInt()),
        "4009996699" to BrandSpec("nio", "NIO", "蔚来", 0xFF0284C7.toInt(), 0xFF0369A1.toInt()),
        "4007836688" to BrandSpec("xpeng", "小鹏", "XPENG", 0xFF1E293B.toInt(), 0xFF0F172A.toInt(), accentDot = 0xFF38BDF8.toInt()),
        "4001826888" to BrandSpec("xiaomiev", "MI", "汽车", 0xFFFF6900.toInt(), 0xFFEA580C.toInt()),

        // 出行航空
        "12306" to BrandSpec("12306", "12306", "铁路", 0xFF00529B.toInt(), 0xFF00386B.toInt()),
        "12122" to BrandSpec("highway", "12122", "高速", 0xFF0284C7.toInt(), 0xFF0369A1.toInt()),
        "4000000999" to BrandSpec("didi", "滴滴", "出行", 0xFFFF7700.toInt(), 0xFFEA580C.toInt()),
        "95583" to BrandSpec("airchina", "国航", "CA", 0xFFC8102E.toInt(), 0xFF991B1B.toInt()),
        "95539" to BrandSpec("csair", "南航", "CZ", 0xFF0082CA.toInt(), 0xFF005C99.toInt(), accentDot = 0xFFEF4444.toInt()),
        "95530" to BrandSpec("ceair", "东航", "MU", 0xFFBE123C.toInt(), 0xFF1D4ED8.toInt()),
        "95339" to BrandSpec("hnair", "海航", "HU", 0xFFB91C1C.toInt(), 0xFFD97706.toInt()),
        "95557" to BrandSpec("xiamenair", "厦航", "MF", 0xFF0284C7.toInt(), 0xFF0369A1.toInt()),
        "95361" to BrandSpec("shenzhenair", "深航", "ZH", 0xFFC8102E.toInt(), 0xFF991B1B.toInt()),
        "95378" to BrandSpec("sichuanair", "川航", "3U", 0xFFDC2626.toInt(), 0xFF991B1B.toInt()),
        "95524" to BrandSpec("springair", "春秋", "9C", 0xFF16A34A.toInt(), 0xFF15803D.toInt()),
        "95010" to BrandSpec("ctrip", "携程", "", 0xFF2577E3.toInt(), 0xFF1D4ED8.toInt()),
        "95117" to BrandSpec("qunar", "去哪儿", "", 0xFF06B6D4.toInt(), 0xFF0891B2.toInt()),
        "95711" to BrandSpec("ly", "同程", "", 0xFF6366F1.toInt(), 0xFF4F46E5.toInt()),

        // 水电燃气
        "95598" to BrandSpec("grid", "电网", "95598", 0xFF006B5B.toInt(), 0xFF004D40.toInt(), accentDot = 0xFFFACC15.toInt()),
        "95158" to BrandSpec("enn", "新奥", "燃气", 0xFF0284C7.toInt(), 0xFFF97316.toInt()),
        "95777" to BrandSpec("crgas", "华润", "燃气", 0xFFF59E0B.toInt(), 0xFFD97706.toInt()),
        "95007" to BrandSpec("chinagas", "中燃", "燃气", 0xFF2563EB.toInt(), 0xFF1D4ED8.toInt()),
        "956100" to BrandSpec("kunlun", "昆仑", "燃气", 0xFFDC2626.toInt(), 0xFFEA580C.toInt()),

        // 紧急政务
        "96110" to BrandSpec("antifraud", "反诈", "96110", 0xFF1D4ED8.toInt(), 0xFF1E3A8A.toInt(), accentDot = 0xFFEF4444.toInt()),
        "110" to BrandSpec("110", "110", "报警", 0xFF1D4ED8.toInt(), 0xFF1E3A8A.toInt()),
        "120" to BrandSpec("120", "120", "急救", 0xFFDC2626.toInt(), 0xFF991B1B.toInt()),
        "119" to BrandSpec("119", "119", "火警", 0xFFEA580C.toInt(), 0xFFC2410C.toInt()),
        "122" to BrandSpec("122", "122", "交警", 0xFF0284C7.toInt(), 0xFF0369A1.toInt()),
        "12345" to BrandSpec("12345", "12345", "政务", 0xFFB91C1C.toInt(), 0xFF991B1B.toInt()),
        "12315" to BrandSpec("12315", "12315", "消协", 0xFF2563EB.toInt(), 0xFF1D4ED8.toInt()),
        "12123" to BrandSpec("12123", "12123", "交管", 0xFF0369A1.toInt(), 0xFF0C4A6E.toInt()),
        "12333" to BrandSpec("12333", "12333", "社保", 0xFF0F766E.toInt(), 0xFF115E59.toInt()),
        "12366" to BrandSpec("12366", "12366", "税务", 0xFF1E40AF.toInt(), 0xFF1E3A8A.toInt()),
        "12329" to BrandSpec("12329", "12329", "公积金", 0xFF047857.toInt(), 0xFF065F46.toInt()),
        "12328" to BrandSpec("12328", "12328", "交通", 0xFF0284C7.toInt(), 0xFF0369A1.toInt()),
        "12393" to BrandSpec("12393", "12393", "医保", 0xFF0D9488.toInt(), 0xFF0F766E.toInt()),
        "12321" to BrandSpec("12321", "12321", "举报", 0xFF4338CA.toInt(), 0xFF3730A3.toInt()),
        "12368" to BrandSpec("12368", "12368", "法院", 0xFF991B1B.toInt(), 0xFF7F1D1D.toInt()),
        "12309" to BrandSpec("12309", "12309", "检察", 0xFF1D4ED8.toInt(), 0xFF1E3A8A.toInt()),
        "12301" to BrandSpec("12301", "12301", "旅游", 0xFF059669.toInt(), 0xFF047857.toInt())
    )

    // Keyword fallback: matches even regular 11-digit courier/brand numbers tagged online!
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
        "泰康" to "95522",
        "阳光保险" to "95510",
        "众安" to "95303",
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
        "新奥燃气" to "95158",
        "华润燃气" to "95777",
        "中国燃气" to "95007",
        "昆仑燃气" to "956100",
        "滴滴" to "4000000999",
        "携程" to "95010",
        "去哪儿" to "95117",
        "反诈" to "96110",
        "12306" to "12306"
    )

    fun resolveBrandSpec(cleanNumber: String, tagOrName: String, category: String = ""): BrandSpec? {
        NUMBER_BRANDS[cleanNumber]?.let { return it }

        // Check SF Express privacy numbers like 95092xxxx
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

        // Generic branded circle for any custom Yellow Pages entry added by user on GitHub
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
     * Synchronous instant circular brand bitmap (checks memory -> local disk cache for cloud logo -> built-in vector/canvas badge).
     */
    fun getLogoSync(
        context: Context,
        cleanNumber: String,
        tagOrName: String,
        logoUrl: String = "",
        category: String = "",
        sizePx: Int = 144
    ): Bitmap? {
        if (logoUrl.isNotBlank()) {
            val cacheKey = "url_${hashKey(logoUrl)}_$sizePx"
            memoryCache.get(cacheKey)?.let { return it }
            val diskFile = File(File(context.filesDir, "logos"), "${hashKey(logoUrl)}.png")
            if (diskFile.exists()) {
                val decoded = runCatching { BitmapFactory.decodeFile(diskFile.absolutePath) }.getOrNull()
                if (decoded != null) {
                    val circular = toCircularLogo(decoded, sizePx)
                    memoryCache.put(cacheKey, circular)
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
     * Async loader for optional cloud PNG/JPG logos defined in yellow_pages.json ("logo" field).
     */
    suspend fun loadCloudLogoAsync(
        context: Context,
        logoField: String,
        sizePx: Int = 144
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (logoField.isBlank()) return@withContext null
        val cacheKey = "url_${hashKey(logoField)}_$sizePx"
        memoryCache.get(cacheKey)?.let { return@withContext it }

        val dir = File(context.filesDir, "logos").apply { mkdirs() }
        val diskFile = File(dir, "${hashKey(logoField)}.png")
        if (diskFile.exists()) {
            val decoded = runCatching { BitmapFactory.decodeFile(diskFile.absolutePath) }.getOrNull()
            if (decoded != null) {
                val circular = toCircularLogo(decoded, sizePx)
                memoryCache.put(cacheKey, circular)
                return@withContext circular
            }
        }

        val urls = if (logoField.startsWith("http://") || logoField.startsWith("https://")) {
            listOf(logoField)
        } else {
            val cleanPath = logoField.trimStart('/')
            listOf(
                "https://raw.githubusercontent.com/$REPO_OWNER/$REPO_NAME/main/db/logos/$cleanPath",
                "https://cdn.jsdelivr.net/gh/$REPO_OWNER/$REPO_NAME@main/db/logos/$cleanPath"
            )
        }

        for (urlStr in urls) {
            try {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 10_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "CallerFloat-Android")
                }
                val bytes = try {
                    if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                        conn.inputStream.use { it.readBytes() }
                    } else null
                } finally {
                    conn.disconnect()
                }
                if (bytes != null && bytes.size > 100) {
                    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (decoded != null) {
                        runCatching { diskFile.writeBytes(bytes) }
                        val circular = toCircularLogo(decoded, sizePx)
                        memoryCache.put(cacheKey, circular)
                        return@withContext circular
                    }
                }
            } catch (_: Exception) {
            }
        }
        null
    }

    private fun renderBrandBadge(spec: BrandSpec, sizePx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val r = sizePx / 2f

        // Smooth diagonal brand gradient circle
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, sizePx.toFloat(), sizePx.toFloat(),
                spec.bgStart, spec.bgEnd, Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(r, r, r, bgPaint)

        // Subtle inner glossy highlight at top
        val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, r * 1.15f,
                Color.argb(46, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(r, r, r - sizePx * 0.02f, glossPaint)

        // Optional iconic brand accent dot (e.g. SF Express red dot, China Mobile green dot, State Grid yellow spark)
        if (spec.accentDot != 0) {
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = spec.accentDot }
            val dotR = sizePx * 0.095f
            canvas.drawCircle(sizePx * 0.77f, sizePx * 0.25f, dotR, dotPaint)
        }

        // Primary brand mark text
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

    private fun toCircularLogo(src: Bitmap, sizePx: Int): Bitmap {
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val path = Path().apply {
            addCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(path)
        // Clean white backdrop so transparent PNG logos pop crisply on dark One UI cards
        canvas.drawColor(Color.WHITE)

        val pad = (sizePx * 0.08f)
        val avail = sizePx - pad * 2f
        val scale = minOf(avail / src.width.toFloat(), avail / src.height.toFloat())
        val dw = src.width * scale
        val dh = src.height * scale
        val left = (sizePx - dw) / 2f
        val top = (sizePx - dh) / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(src, null, RectF(left, top, left + dw, top + dh), paint)
        canvas.restore()
        return out
    }

    private fun categoryColors(category: String): Pair<Int, Int> {
        return when (category) {
            "紧急政务" -> 0xFFB91C1C.toInt() to 0xFF7F1D1D.toInt()
            "水电燃气" -> 0xFF0F766E.toInt() to 0xFF115E59.toInt()
            "快递外卖" -> 0xFFD97706.toInt() to 0xFFB45309.toInt()
            "银行保险" -> 0xFF1D4ED8.toInt() to 0xFF1E3A8A.toInt()
            "通信运营商" -> 0xFF0284C7.toInt() to 0xFF0369A1.toInt()
            "出行航空" -> 0xFF4F46E5.toInt() to 0xFF3730A3.toInt()
            "互联网电商" -> 0xFFEA580C.toInt() to 0xFFC2410C.toInt()
            "手机家电" -> 0xFF334155.toInt() to 0xFF1E293B.toInt()
            "汽车服务" -> 0xFF18181B.toInt() to 0xFF09090B.toInt()
            else -> 0xFF2563EB.toInt() to 0xFF1E40AF.toInt()
        }
    }

    private fun hashKey(raw: String): String {
        val md = MessageDigest.getInstance("MD5").digest(raw.toByteArray(Charsets.UTF_8))
        return md.joinToString("") { "%02x".format(it) }.take(16)
    }
}
