package com.callerfloat

import android.content.Context
import java.io.File

object ThirdPartyConfig {
    private const val PREF_NAME = "third_party_cfg"
    private const val KEY_CUSTOM_SPAM_URL = "custom_spam_url"
    private const val KEY_CUSTOM_YP_URL = "custom_yp_url"
    private const val KEY_CUSTOM_API_URL = "custom_api_url"
    private const val KEY_ENABLE_CLOUD_LOGOS = "enable_cloud_logos"

    fun getCustomSpamDbUrl(context: Context): String =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_SPAM_URL, "").orEmpty().trim()

    fun getCustomYellowPagesUrl(context: Context): String =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_YP_URL, "").orEmpty().trim()

    fun getCustomLookupApiUrl(context: Context): String =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_API_URL, "").orEmpty().trim()

    fun isCloudLogosEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLE_CLOUD_LOGOS, true)

    fun save(
        context: Context,
        spamUrl: String,
        ypUrl: String,
        apiUrl: String,
        enableCloudLogos: Boolean
    ) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CUSTOM_SPAM_URL, spamUrl.trim())
            .putString(KEY_CUSTOM_YP_URL, ypUrl.trim())
            .putString(KEY_CUSTOM_API_URL, apiUrl.trim())
            .putBoolean(KEY_ENABLE_CLOUD_LOGOS, enableCloudLogos)
            .apply()
    }

    fun clearLogoCache(context: Context): Int {
        BrandLogoProvider.clearMemoryCache()
        val dir = File(context.filesDir, "logos")
        if (!dir.exists()) return 0
        val files = dir.listFiles().orEmpty()
        var deleted = 0
        for (f in files) {
            if (f.delete()) deleted++
        }
        return deleted
    }

    fun getSummaryLine(context: Context): String {
        val parts = mutableListOf<String>()
        if (isCloudLogosEnabled(context)) parts.add("真实Logo:开") else parts.add("真实Logo:关")
        if (getCustomSpamDbUrl(context).isNotEmpty()) parts.add("自定义骚扰库:已配")
        if (getCustomYellowPagesUrl(context).isNotEmpty()) parts.add("自定义黄页:已配")
        if (getCustomLookupApiUrl(context).isNotEmpty()) parts.add("自定义查号API:已配")
        return parts.joinToString(" · ")
    }
}
