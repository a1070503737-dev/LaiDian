package com.callerfloat

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class RiskLevel {
    DANGER,   // 诈骗 / 高危骚扰
    WARN,     // 推销 / 中介 / 虚拟运营商 / 95营销外呼
    SERVICE,  // 快递 / 外卖 / 银行 / 官方客服
    CUSTOM,   // 用户自定义备注 / 通讯录联系人
    NORMAL    // 普通归属地号码
}

data class CallerInfo(
    val rawNumber: String,
    val formattedNumber: String,
    val location: String,
    val carrier: String,
    val tag: String,
    val source: String,
    val risk: RiskLevel,
    val isLoadingOnline: Boolean = false
)

object PhoneGeoLookup {
    @Volatile
    private var dataBytes: ByteArray? = null
    private var indexOffset: Int = 0
    private var recordCount: Int = 0

    private val CARRIER_MAP = mapOf(
        1 to "中国移动",
        2 to "中国联通",
        3 to "中国电信",
        4 to "中国电信虚拟",
        5 to "中国联通虚拟",
        6 to "中国移动虚拟",
        7 to "中国广电",
        8 to "中国广电虚拟"
    )

    // 常见官方热线 / 快递 / 外卖 / 银行 / 运营商离线库
    private val OFFICIAL_YELLOW_PAGES = mapOf(
        "95338" to ("顺丰速运" to RiskLevel.SERVICE),
        "4008111111" to ("顺丰速运客服" to RiskLevel.SERVICE),
        "95311" to ("中通快递" to RiskLevel.SERVICE),
        "95554" to ("圆通速递" to RiskLevel.SERVICE),
        "95543" to ("申通快递" to RiskLevel.SERVICE),
        "95546" to ("韵达快递" to RiskLevel.SERVICE),
        "950616" to ("京东物流" to RiskLevel.SERVICE),
        "95118" to ("邮政EMS" to RiskLevel.SERVICE),
        "11183" to ("中国邮政EMS" to RiskLevel.SERVICE),
        "95353" to ("德邦快递" to RiskLevel.SERVICE),
        "956025" to ("极兔速递" to RiskLevel.SERVICE),
        "9519666" to ("菜鸟驿站/裹裹" to RiskLevel.SERVICE),
        "10105757" to ("美团外卖" to RiskLevel.SERVICE),
        "10109777" to ("美团客服" to RiskLevel.SERVICE),
        "10107888" to ("美团官方" to RiskLevel.SERVICE),
        "10105757" to ("美团外卖" to RiskLevel.SERVICE),
        "95105366" to ("饿了么客服" to RiskLevel.SERVICE),
        "10105757" to ("美团外卖" to RiskLevel.SERVICE),
        "950618" to ("京东客服" to RiskLevel.SERVICE),
        "9510211" to ("淘宝/天猫客服" to RiskLevel.SERVICE),
        "95188" to ("支付宝官方客服" to RiskLevel.SERVICE),
        "95017" to ("微信支付/财付通" to RiskLevel.SERVICE),
        "95588" to ("中国工商银行" to RiskLevel.SERVICE),
        "95533" to ("中国建设银行" to RiskLevel.SERVICE),
        "95599" to ("中国农业银行" to RiskLevel.SERVICE),
        "95566" to ("中国银行" to RiskLevel.SERVICE),
        "95559" to ("交通银行" to RiskLevel.SERVICE),
        "95555" to ("招商银行" to RiskLevel.SERVICE),
        "95580" to ("中国邮政储蓄银行" to RiskLevel.SERVICE),
        "95511" to ("中国平安" to RiskLevel.SERVICE),
        "95568" to ("中国民生银行" to RiskLevel.SERVICE),
        "95528" to ("浦发银行" to RiskLevel.SERVICE),
        "95561" to ("兴业银行" to RiskLevel.SERVICE),
        "95595" to ("中国光大银行" to RiskLevel.SERVICE),
        "95558" to ("中信银行" to RiskLevel.SERVICE),
        "95508" to ("广发银行" to RiskLevel.SERVICE),
        "95577" to ("华夏银行" to RiskLevel.SERVICE),
        "95518" to ("中国人保 PICC" to RiskLevel.SERVICE),
        "95519" to ("中国人寿" to RiskLevel.SERVICE),
        "95500" to ("太平洋保险" to RiskLevel.SERVICE),
        "10086" to ("中国移动客服" to RiskLevel.SERVICE),
        "10085" to ("中国移动营销外呼" to RiskLevel.WARN),
        "10010" to ("中国联通客服" to RiskLevel.SERVICE),
        "10016" to ("中国联通营销外呼" to RiskLevel.WARN),
        "10000" to ("中国电信客服" to RiskLevel.SERVICE),
        "10001" to ("中国电信自助服务" to RiskLevel.SERVICE),
        "10099" to ("中国广电客服" to RiskLevel.SERVICE),
        "96110" to ("国家反诈中心预警" to RiskLevel.SERVICE),
        "12306" to ("铁路12306客服" to RiskLevel.SERVICE),
        "12345" to ("政务服务便民热线" to RiskLevel.SERVICE),
        "12315" to ("消费者投诉举报" to RiskLevel.SERVICE),
        "12123" to ("交管12123服务热线" to RiskLevel.SERVICE),
        "95598" to ("国家电网供电服务" to RiskLevel.SERVICE),
        "95539" to ("中国南方航空" to RiskLevel.SERVICE),
        "95583" to ("中国国际航空" to RiskLevel.SERVICE),
        "95530" to ("中国东方航空" to RiskLevel.SERVICE),
        "95339" to ("海南航空" to RiskLevel.SERVICE),
        "4000000999" to ("滴滴出行客服" to RiskLevel.SERVICE)
    )

    // 全国主要城市固话区号表
    private val AREA_CODES = mapOf(
        "010" to "北京", "020" to "广东广州", "021" to "上海", "022" to "天津",
        "023" to "重庆", "024" to "辽宁沈阳", "025" to "江苏南京", "027" to "湖北武汉",
        "028" to "四川成都", "029" to "陕西西安",
        "0310" to "河北邯郸", "0311" to "河北石家庄", "0312" to "河北保定", "0313" to "河北张家口",
        "0314" to "河北承德", "0315" to "河北唐山", "0316" to "河北廊坊", "0317" to "河北沧州",
        "0318" to "河北衡水", "0319" to "河北邢台", "0335" to "河北秦皇岛",
        "0351" to "山西太原", "0371" to "河南郑州", "0379" to "河南洛阳",
        "0411" to "辽宁大连", "0431" to "吉林长春", "0451" to "黑龙江哈尔滨", "0471" to "内蒙古呼和浩特",
        "0510" to "江苏无锡", "0512" to "江苏苏州", "0519" to "江苏常州", "0531" to "山东济南",
        "0532" to "山东青岛", "0551" to "安徽合肥", "0571" to "浙江杭州", "0574" to "浙江宁波",
        "0577" to "浙江温州", "0591" to "福建福州", "0592" to "福建厦门",
        "0731" to "湖南长沙", "0755" to "广东深圳", "0756" to "广东珠海", "0757" to "广东佛山",
        "0769" to "广东东莞", "0771" to "广西南宁", "0791" to "江西南昌",
        "0851" to "贵州贵阳", "0871" to "云南昆明", "0898" to "海南海口",
        "0931" to "甘肃兰州", "0951" to "宁夏银川", "0971" to "青海西宁", "0991" to "新疆乌鲁木齐",
        "0852" to "中国香港", "0853" to "中国澳门"
    )

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (dataBytes != null) return
        try {
            val bytes = context.assets.open("phone.dat").use { it.readBytes() }
            if (bytes.size >= 8) {
                val buf = ByteBuffer.wrap(bytes, 4, 4).order(ByteOrder.LITTLE_ENDIAN)
                indexOffset = buf.int
                recordCount = (bytes.size - indexOffset) / 9
                dataBytes = bytes
            }
        } catch (_: Exception) {
        }
    }

    fun normalizeNumber(raw: String): String {
        var digits = raw.replace(Regex("[^0-9+]"), "")
        if (digits.startsWith("+86")) digits = digits.substring(3)
        else if (digits.startsWith("0086")) digits = digits.substring(4)
        else if (digits.startsWith("86") && digits.length == 13 && digits[2] == '1') {
            digits = digits.substring(2)
        }
        return digits.replace("+", "")
    }

    fun formatNumber(clean: String): String {
        return when {
            clean.length == 11 && clean.startsWith("1") ->
                "${clean.substring(0, 3)} ${clean.substring(3, 7)} ${clean.substring(7)}"
            clean.length == 10 && clean.startsWith("400") ->
                "${clean.substring(0, 3)}-${clean.substring(3, 6)}-${clean.substring(6)}"
            else -> clean
        }
    }

    fun lookupOffline(context: Context, rawNumber: String): CallerInfo {
        ensureLoaded(context)
        val clean = normalizeNumber(rawNumber)
        val formatted = formatNumber(clean)

        // 1. Official built-in yellow pages exact match
        OFFICIAL_YELLOW_PAGES[clean]?.let { (label, risk) ->
            return CallerInfo(
                rawNumber = clean,
                formattedNumber = formatted,
                location = "官方认证号码",
                carrier = "",
                tag = label,
                source = "内置官方黄页",
                risk = risk
            )
        }

        // 2. Mainland 11-digit mobile lookup via phone.dat binary search
        if (clean.length == 11 && clean.startsWith("1")) {
            val prefix7 = clean.substring(0, 7).toIntOrNull()
            val geo = if (prefix7 != null) binarySearchPhoneDat(prefix7) else null
            val location = geo?.first ?: "中国大陆"
            val carrier = geo?.second ?: inferCarrierFallback(clean)

            // Virtual carrier heuristic
            val p3 = clean.substring(0, 3)
            val isVirtual = p3 in setOf("170", "171", "162", "165", "167") || carrier.contains("虚拟")
            return CallerInfo(
                rawNumber = clean,
                formattedNumber = formatted,
                location = location,
                carrier = carrier,
                tag = if (isVirtual) "虚拟运营商号段 · 注意甄别" else "",
                source = "离线号段库",
                risk = if (isVirtual) RiskLevel.WARN else RiskLevel.NORMAL
            )
        }

        // 3. 95xxx 8-digit telemarketing/call-center lines
        if (clean.startsWith("95") && clean.length >= 7) {
            return CallerInfo(
                rawNumber = clean,
                formattedNumber = formatted,
                location = "全国统一95号段",
                carrier = "",
                tag = "95 企业/外呼号段（常见推销/客服）",
                source = "号段规则",
                risk = RiskLevel.WARN
            )
        }

        // 4. 400 enterprise hotline
        if (clean.startsWith("400") && clean.length == 10) {
            return CallerInfo(
                rawNumber = clean,
                formattedNumber = formatted,
                location = "全国400企业热线",
                carrier = "",
                tag = "企业服务热线",
                source = "号段规则",
                risk = RiskLevel.SERVICE
            )
        }

        // 5. Landline area code (0xx / 0xxx)
        if (clean.startsWith("0") && clean.length >= 10) {
            val code3 = clean.substring(0, 3)
            val code4 = clean.substring(0, 4)
            val city = AREA_CODES[code3] ?: AREA_CODES[code4]
            if (city != null) {
                return CallerInfo(
                    rawNumber = clean,
                    formattedNumber = formatted,
                    location = "$city · 固定电话",
                    carrier = "",
                    tag = "",
                    source = "离线区号库",
                    risk = RiskLevel.NORMAL
                )
            }
        }

        val trimmedRaw = rawNumber.trim()
        val isIntl = (trimmedRaw.startsWith("+") && !trimmedRaw.startsWith("+86")) ||
            (trimmedRaw.startsWith("00") && !trimmedRaw.startsWith("0086") && clean.length >= 8)

        return CallerInfo(
            rawNumber = clean,
            formattedNumber = formatted,
            location = if (isIntl) "境外/国际来电" else "未知归属地",
            carrier = "",
            tag = if (isIntl) "境外号码 · 谨防诈骗" else "",
            source = "基础识别",
            risk = if (isIntl) RiskLevel.DANGER else RiskLevel.NORMAL
        )
    }

    private fun binarySearchPhoneDat(prefix7: Int): Pair<String, String>? {
        val bytes = dataBytes ?: return null
        if (recordCount <= 0) return null
        var left = 0
        var right = recordCount - 1
        while (left <= right) {
            val mid = (left + right) ushr 1
            val pos = indexOffset + mid * 9
            val cur = readIntLE(bytes, pos)
            when {
                cur < prefix7 -> left = mid + 1
                cur > prefix7 -> right = mid - 1
                else -> {
                    val recOff = readIntLE(bytes, pos + 4)
                    val cardType = bytes[pos + 8].toInt() and 0xFF
                    var end = recOff
                    while (end < bytes.size && bytes[end].toInt() != 0) end++
                    val rec = String(bytes, recOff, end - recOff, Charsets.UTF_8)
                    val parts = rec.split("|")
                    val prov = parts.getOrNull(0).orEmpty()
                    val city = parts.getOrNull(1).orEmpty()
                    val loc = if (prov == city || city.isEmpty()) prov else "$prov $city"
                    val isp = CARRIER_MAP[cardType] ?: ""
                    return loc to isp
                }
            }
        }
        return null
    }

    private fun readIntLE(b: ByteArray, off: Int): Int {
        return (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
    }

    private fun inferCarrierFallback(clean: String): String {
        val p3 = clean.substring(0, 3)
        return when (p3) {
            "192" -> "中国广电"
            "134", "135", "136", "137", "138", "139", "147", "150", "151", "152", "157", "158", "159", "178", "182", "183", "184", "187", "188", "195", "197", "198" -> "中国移动"
            "130", "131", "132", "145", "155", "156", "166", "175", "176", "185", "186", "196" -> "中国联通"
            "133", "149", "153", "173", "177", "180", "181", "189", "190", "191", "193", "199" -> "中国电信"
            else -> ""
        }
    }
}
