package com.github.kr328.clash.design.update

import com.github.kr328.clash.common.log.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub Release 里携带的版本信息。
 *
 * versionCode 用来判断"是否更新"。tag 里只有 2.11.37 这种名字，
 * 靠它比较容易出现同等版本重复提示，所以构建时会额外上传一个
 * version.json，里面写明 versionCode。
 */
data class UpdateInfo(
    val versionName: String,
    val versionCode: Long,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val apkSha256: String?,
)

internal class GithubAsset(
    val name: String,
    val url: String,
    val size: Long,
    val sha256: String?,
)

/**
 * 直接从 GitHub Releases 拿最新版本，不需要任何自建服务器。
 *
 * 每次检查会发两个请求：
 *   1. /releases/latest       —— 拿到 tag、更新日志、资产列表
 *   2. version.json 资产      —— 拿到 versionCode 和准确的版本名
 *
 * GitHub 未认证调用限流是每小时 60 次，所以调用方必须做缓存
 * （见 [UpdateCache]），不要每次进应用都无脑请求。
 */
object UpdateChecker {
    private const val OWNER = "2439569630"
    private const val REPO = "ClashMetaForAndroid"

    private const val RELEASE_API = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"

    private const val ASSET_VERSION = "version.json"
    private const val ASSET_APK_FIXED = "ClashMeta-arm64-v8a.apk"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    suspend fun fetchLatest(): UpdateInfo = withContext(Dispatchers.IO) {
        val release = JSONObject(readText(open(RELEASE_API)))
        val assets = release.optJSONArray("assets") ?: JSONArray()

        // 固定名的那个优先，它才是 /releases/latest/download/ 指向的文件；
        // 万一没传，退回带版本号的同名 APK。
        val apk = findAsset(assets) { it == ASSET_APK_FIXED }
            ?: findAsset(assets) { it.startsWith("ClashMeta-") && it.endsWith("-arm64-v8a.apk") }
            ?: throw IOException("发布包里找不到 arm64-v8a 的 APK")

        val version = findAsset(assets) { it == ASSET_VERSION }?.let { asset ->
            runCatching { JSONObject(readText(open(asset.url))) }
                .onFailure { Log.w("读取 version.json 失败，退回解析 tag", it) }
                .getOrNull()
        }

        val tag = release.optString("tag_name").removePrefix("v")

        UpdateInfo(
            versionName = version?.optString("versionName")?.takeIf { it.isNotEmpty() }
                ?: tag.substringBefore('-'),
            versionCode = version?.optLong("versionCode") ?: 0L,
            notes = release.optString("body").trim(),
            apkUrl = apk.url,
            apkSize = apk.size,
            apkSha256 = apk.sha256,
        )
    }

    /**
     * 打开一个 GET 连接。
     *
     * 不用 HttpURLConnection 自带的自动重定向：GitHub 的资产地址会跳到
     * release-assets.githubusercontent.com，而自动重定向在部分实现下会丢掉
     * 自定义头，Range 一旦丢了断点续传就变成从头下载。
     * 这里手动跟跳转，每一跳都重新带上 Range 和 UA。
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
                setRequestProperty("Accept", "application/vnd.github+json")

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

    private fun findAsset(array: JSONArray, predicate: (String) -> Boolean): GithubAsset? {
        for (index in 0 until array.length()) {
            val asset = parseAsset(array.getJSONObject(index))

            if (predicate(asset.name)) return asset
        }

        return null
    }

    private fun parseAsset(json: JSONObject): GithubAsset = GithubAsset(
        name = json.optString("name"),
        url = json.optString("browser_download_url"),
        size = json.optLong("size"),
        // GitHub 返回形如 "sha256:abc..."，只保留摘要部分
        sha256 = json.optString("digest")
            .takeIf { it.startsWith("sha256:") }
            ?.removePrefix("sha256:")
            ?.takeIf { it.isNotEmpty() },
    )
}
