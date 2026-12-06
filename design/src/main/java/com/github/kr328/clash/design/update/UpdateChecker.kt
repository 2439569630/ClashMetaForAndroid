package com.github.kr328.clash.design.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub Release 里携带的版本信息。
 *
 * 全部字段来自仓库里的 version.json 资产，客户端不需要调用 GitHub API。
 */
data class UpdateInfo(
    val versionName: String,
    val versionCode: Long,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val apkSha256: String?,
)

/**
 * 从 GitHub Releases 拿最新版本，完全不碰 api.github.com。
 *
 * 为什么不用 API：
 * GitHub 未认证 API 的配额是 **60 次/小时/IP**。国内移动网络的出口 IP 由整段用户
 * 共享（CGNAT），配额几乎必然被别人先耗光，表现为
 * `HTTP 403 {"message":"API rate limit exceeded"}`。这不是偶发故障，是设计上的死路。
 *
 * 改用两条普通资产地址：
 *   /releases/latest/download/version.json            —— 版本、日志、大小、哈希
 *   /releases/latest/download/ClashMeta-arm64-v8a.apk —— APK 本体
 *
 * `/releases/latest/download/...` 是文件下载而非 API 调用，不计入那个配额，
 * 而且地址固定，永远指向最新一次发布。
 */
object UpdateChecker {
    private const val OWNER = "2439569630"
    private const val REPO = "ClashMetaForAndroid"

    private const val BASE = "https://github.com/$OWNER/$REPO/releases/latest/download"

    private const val VERSION_URL = "$BASE/version.json"
    private const val APK_URL = "$BASE/ClashMeta-arm64-v8a.apk"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    suspend fun fetchLatest(): UpdateInfo = withContext(Dispatchers.IO) {
        val json = JSONObject(readText(open(VERSION_URL)))

        val versionCode = json.optLong("versionCode")

        if (versionCode <= 0L) {
            throw IOException("version.json 缺少有效的 versionCode")
        }

        UpdateInfo(
            versionName = json.optString("versionName").ifEmpty { "?" },
            versionCode = versionCode,
            notes = json.optString("notes").trim(),
            apkUrl = APK_URL,
            apkSize = json.optLong("apkSize"),
            apkSha256 = json.optString("apkSha256")
                .takeIf { it.length == 64 },
        )
    }

    /**
     * 打开一个 GET 连接。
     *
     * 不用 HttpURLConnection 自带的自动重定向：GitHub 的资产地址会跳到
     * release-assets.githubusercontent.com，自动重定向在部分实现下会丢掉自定义头，
     * Range 一旦丢了，断点续传就退化成从头下载。
     */
    internal fun open(url: String, rangeStart: Long = -1L): HttpURLConnection {
        var current = URL(url)
        var hops = 0

        while (true) {
            val connection = (current.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "ClashMetaForAndroid")

                if (rangeStart > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStart-")
                }
            }

            when (val code = connection.responseCode) {
                301, 302, 303, 307, 308 -> {
                    val location = connection.getHeaderField("Location")
                    connection.disconnect()

                    if (location.isNullOrEmpty()) throw IOException("重定向缺少 Location")
                    if (++hops > 5) throw IOException("重定向次数过多")

                    current = URL(current, location)
                }

                in 200..299 -> return connection

                else -> {
                    val detail = runCatching {
                        connection.errorStream?.bufferedReader()?.use { it.readText() }?.take(160)
                    }.getOrNull()

                    connection.disconnect()

                    throw IOException(
                        "HTTP $code" + if (detail.isNullOrEmpty()) "" else " · $detail"
                    )
                }
            }
        }
    }

    internal fun readText(connection: HttpURLConnection): String = try {
        connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
        connection.disconnect()
    }
}
