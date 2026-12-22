package de.xyourp.antigravitymobile.net

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import de.xyourp.antigravitymobile.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class ReleaseUpdateInfo(
    val versionTag: String,
    val versionName: String,
    val hasUpdate: Boolean,
    val apkUrl: String,
    val releaseUrl: String,
    val notes: String = "",
)

/**
 * Checks GitHub Releases for newer APKs (with HTML redirect fallback if GitHub API is rate-limited)
 * and downloads + triggers native Android package installation (with ghfast mirror fallback).
 */
object AppUpdater {
    private const val REPO = "hhsbjbsj/AntigravityMobile"
    private const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val WEB_LATEST_URL = "https://github.com/$REPO/releases/latest"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun checkLatest(): Result<ReleaseUpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            // 1) Try official GitHub Releases API
            val apiReq = Request.Builder()
                .url(API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "AntigravityMobile/${BuildConfig.VERSION_NAME}")
                .build()

            var tag: String? = null
            var apkUrl: String? = null
            var releaseUrl = WEB_LATEST_URL
            var notes = ""

            runCatching {
                client.newCall(apiReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        val obj = ApiClient.json.parseToJsonElement(body).jsonObject
                        tag = obj["tag_name"]?.jsonPrimitive?.content
                        releaseUrl = obj["html_url"]?.jsonPrimitive?.content ?: WEB_LATEST_URL
                        notes = obj["body"]?.jsonPrimitive?.content.orEmpty()
                        val assets = obj["assets"]?.jsonArray.orEmpty()
                        for (a in assets) {
                            val ao = a.jsonObject
                            val name = ao["name"]?.jsonPrimitive?.content.orEmpty()
                            if (name.endsWith(".apk", ignoreCase = true)) {
                                apkUrl = ao["browser_download_url"]?.jsonPrimitive?.content
                                break
                            }
                        }
                    }
                }
            }

            // 2) Fallback: follow /releases/latest redirect (immune to API 60/hr rate limits!)
            if (tag.isNullOrBlank()) {
                val webReq = Request.Builder()
                    .url(WEB_LATEST_URL)
                    .header("User-Agent", "AntigravityMobile/${BuildConfig.VERSION_NAME}")
                    .build()
                client.newCall(webReq).execute().use { resp ->
                    val finalUrl = resp.request.url.toString()
                    val m = Regex("/releases/tag/([^/?#]+)").find(finalUrl)
                    tag = m?.groupValues?.getOrNull(1)
                    if (!tag.isNullOrBlank()) {
                        releaseUrl = finalUrl
                        apkUrl = "https://github.com/$REPO/releases/download/$tag/AntigravityMobile-$tag-Android.apk"
                    }
                }
            }

            val finalTag = tag?.takeIf { it.isNotBlank() } ?: error("无法读取 GitHub 最新版本信息")
            val cleanVer = finalTag.removePrefix("v").removePrefix("V")
            val finalApk = apkUrl ?: "https://github.com/$REPO/releases/download/$finalTag/AntigravityMobile-$finalTag-Android.apk"
            val newer = isNewerVersion(cleanVer, BuildConfig.VERSION_NAME)

            ReleaseUpdateInfo(
                versionTag = finalTag,
                versionName = cleanVer,
                hasUpdate = newer,
                apkUrl = finalApk,
                releaseUrl = releaseUrl,
                notes = notes.take(400),
            )
        }
    }

    suspend fun downloadApk(
        context: Context,
        info: ReleaseUpdateInfo,
        onProgress: (Int) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(dir, "AntigravityMobile-${info.versionTag}.apk")
            val urls = listOf(info.apkUrl, "https://ghfast.top/${info.apkUrl}")

            var lastErr: Exception? = null
            for (url in urls) {
                try {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "AntigravityMobile/${BuildConfig.VERSION_NAME}")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val body = resp.body ?: error("空响应")
                        val total = body.contentLength()
                        body.byteStream().use { input ->
                            FileOutputStream(outFile).use { output ->
                                val buf = ByteArray(16 * 1024)
                                var downloaded = 0L
                                var lastPct = -1
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    output.write(buf, 0, n)
                                    downloaded += n
                                    if (total > 0) {
                                        val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                        if (pct != lastPct) {
                                            lastPct = pct
                                            onProgress(pct)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (outFile.exists() && outFile.length() > 500_000L) {
                        onProgress(100)
                        return@runCatching outFile
                    }
                } catch (e: Exception) {
                    lastErr = e
                }
            }
            throw (lastErr ?: IllegalStateException("APK 下载失败"))
        }
    }

    fun launchInstaller(context: Context, apkFile: File) {
        val uri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    private fun isNewerVersion(remote: String, local: String): Boolean {
        val r = remote.split(".").mapNotNull { it.filter(Char::isDigit).toIntOrNull() }
        val l = local.split(".").mapNotNull { it.filter(Char::isDigit).toIntOrNull() }
        val maxLen = maxOf(r.size, l.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }
}
