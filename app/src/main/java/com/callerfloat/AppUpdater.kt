package com.callerfloat

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseInfo(
    val versionName: String,
    val tagName: String,
    val title: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val htmlUrl: String
)

object AppUpdater {
    private const val REPO_OWNER = "a1070503737-dev"
    private const val REPO_NAME = "LaiDian"
    private const val RELEASES_API = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    private const val RELEASES_WEB_LATEST = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/latest"
    private const val USER_AGENT = "CallerFloat-Android"

    fun getCurrentVersionName(context: Context): String {
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty().ifBlank { "1.0.0" }
        } catch (_: Exception) {
            "1.0.0"
        }
    }

    fun isNewerVersion(remote: String, current: String): Boolean {
        val rParts = parseVersionParts(remote)
        val cParts = parseVersionParts(current)
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val rv = rParts.getOrElse(i) { 0 }
            val cv = cParts.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private fun parseVersionParts(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore("-")
        return cleaned.split(".").map { it.toIntOrNull() ?: 0 }
    }

    suspend fun checkLatestRelease(): Result<ReleaseInfo> = withContext(Dispatchers.IO) {
        // Primary: GitHub Releases REST API
        val apiResult = runCatching { fetchFromApi() }
        if (apiResult.isSuccess) return@withContext apiResult

        // Fallback: GitHub web redirect + expanded_assets HTML (bypasses unauthenticated API 403 rate limits)
        runCatching { fetchFromWebFallback() }
    }

    private fun fetchFromApi(): ReleaseInfo {
        val conn = openConnection(RELEASES_API, accept = "application/vnd.github+json")
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("GitHub API HTTP $code")
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val tagName = json.optString("tag_name").trim()
            if (tagName.isEmpty()) throw IllegalStateException("Empty tag_name")

            val title = json.optString("name").trim().ifEmpty { tagName }
            val notes = json.optString("body").trim().ifEmpty { "优化体验与功能更新" }
            val htmlUrl = json.optString("html_url").trim().ifEmpty {
                "https://github.com/$REPO_OWNER/$REPO_NAME/releases/tag/$tagName"
            }

            var apkUrl = ""
            var apkSize = 0L
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url")
                        apkSize = asset.optLong("size", 0L)
                        break
                    }
                }
            }
            if (apkUrl.isEmpty()) throw IllegalStateException("Release has no APK asset")

            return ReleaseInfo(
                versionName = tagName.removePrefix("v").removePrefix("V"),
                tagName = tagName,
                title = title,
                notes = notes,
                apkUrl = apkUrl,
                apkSize = apkSize,
                htmlUrl = htmlUrl
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchFromWebFallback(): ReleaseInfo {
        val finalUrl = resolveFinalUrl(RELEASES_WEB_LATEST)
        val tagRegex = Regex("/releases/tag/([^/?#]+)")
        val tagName = tagRegex.find(finalUrl)?.groupValues?.getOrNull(1)
            ?: throw IllegalStateException("无法解析最新发行版标签")

        val expandedUrl = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/expanded_assets/$tagName"
        val conn = openConnection(expandedUrl, accept = "text/html")
        val html = try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("GitHub Web HTTP ${conn.responseCode}")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }

        val apkPathRegex = Regex("""href="(/$REPO_OWNER/$REPO_NAME/releases/download/[^"]+\.apk)"""")
        val apkPath = apkPathRegex.find(html)?.groupValues?.getOrNull(1)
            ?: throw IllegalStateException("发行版 $tagName 未找到 APK 附件")

        return ReleaseInfo(
            versionName = tagName.removePrefix("v").removePrefix("V"),
            tagName = tagName,
            title = "来电浮窗 $tagName",
            notes = "发现新版本 $tagName，点击立即下载安装。",
            apkUrl = "https://github.com$apkPath",
            apkSize = 0L,
            htmlUrl = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/tag/$tagName"
        )
    }

    suspend fun downloadApk(
        context: Context,
        url: String,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val tempFile = File(dir, "CallerFloat-update.apk.tmp")
            val finalFile = File(dir, "CallerFloat-update.apk")
            if (tempFile.exists()) tempFile.delete()

            val conn = openFollowingRedirects(url)
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("下载失败 (HTTP $code)")
                }
                val total = conn.contentLengthLong
                var downloaded = 0L
                var lastReportAt = 0L

                conn.inputStream.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            if (!currentCoroutineContext().isActive) {
                                throw java.util.concurrent.CancellationException("已取消下载")
                            }
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastReportAt >= 120L || (total > 0 && downloaded >= total)) {
                                lastReportAt = now
                                onProgress(downloaded, total)
                            }
                        }
                        output.flush()
                    }
                }
            } finally {
                conn.disconnect()
            }

            if (tempFile.length() < 100_000L) {
                tempFile.delete()
                throw IllegalStateException("下载的 APK 文件不完整")
            }
            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }
            finalFile
        }
    }

    fun installApk(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(java.util.Locale.US, "%.2f MB", mb)
    }

    private fun openConnection(urlStr: String, accept: String): HttpURLConnection {
        return (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", accept)
        }
    }

    private fun resolveFinalUrl(urlStr: String): String {
        var current = urlStr
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return current
                    current = URL(URL(current), loc).toString()
                } else {
                    return conn.url.toString()
                }
            } finally {
                conn.disconnect()
            }
        }
        return current
    }

    private fun openFollowingRedirects(urlStr: String): HttpURLConnection {
        var current = urlStr
        repeat(8) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("重定向地址为空")
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("重定向次数过多")
    }
}
