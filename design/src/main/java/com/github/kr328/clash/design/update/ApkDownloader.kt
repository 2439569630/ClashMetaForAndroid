package com.github.kr328.clash.design.update

import android.content.Context
import com.github.kr328.clash.common.log.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * APK 下载器，支持断点续传、中途取消、哈希校验和残留清理。
 *
 * 文件布局（都在 cacheDir/update 下，系统空间不足时会自动回收）：
 *   cmfa-<versionCode>.apk.part   下载中的半成品，取消或失败后保留
 *   cmfa-<versionCode>.apk        校验通过后的成品，供安装器读取
 *
 * 取消是通过协程取消实现的：拷贝循环每 64 KB 检查一次 [ensureActive]，
 * 所以点"取消"后最多再写 64 KB 就会停，不会卡住。
 */
object ApkDownloader {
    private const val RETRY_LIMIT = 3
    private const val BUFFER_SIZE = 64 * 1024

    private fun directory(context: Context): File =
        File(context.cacheDir, "update").apply { mkdirs() }

    private fun partFile(context: Context, versionCode: Long): File =
        File(directory(context), "cmfa-$versionCode.apk.part")

    fun apkFile(context: Context, versionCode: Long): File =
        File(directory(context), "cmfa-$versionCode.apk")

    /**
     * 下载并校验，返回可安装的 APK 文件。
     *
     * @param onProgress 已下载字节 / 总字节（总字节未知时为 -1）
     */
    suspend fun download(
        context: Context,
        info: UpdateInfo,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val part = partFile(context, info.versionCode)
        val target = apkFile(context, info.versionCode)

        // 已经下完并且校验过，直接复用，不重复下载
        if (target.exists() && info.apkSha256 != null && sha256(target) == info.apkSha256) {
            onProgress(target.length(), target.length())
            return@withContext target
        }

        target.delete()

        var attempt = 0

        while (true) {
            currentCoroutineContext().ensureActive()

            try {
                fetchTo(part, info, onProgress)
                break
            } catch (e: CancellationException) {
                // 用户主动取消：保留 .part，下次从这里继续
                throw e
            } catch (e: IOException) {
                attempt++

                if (attempt >= RETRY_LIMIT) throw e

                Log.w("下载中断，第 $attempt 次重试", e)
            }
        }

        currentCoroutineContext().ensureActive()

        val expected = info.apkSha256

        if (expected != null && sha256(part) != expected) {
            part.delete()

            throw IOException("文件校验失败，已删除，请重新下载")
        }

        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }

        target
    }

    private suspend fun fetchTo(
        part: File,
        info: UpdateInfo,
        onProgress: (Long, Long) -> Unit,
    ) {
        val existing = if (part.exists()) part.length() else 0L

        // 半成品比目标文件还大，说明是别的版本残留，作废重下
        val offset = if (info.apkSize in 1 until existing) 0L else existing

        if (offset == 0L) part.delete()

        val connection = UpdateChecker.open(info.apkUrl, offset)

        // 只有服务器明确返回 206 才说明接受续传；返回 200 就是全量，得从头写
        val resuming = connection.responseCode == 206 && offset > 0L
        val startAt = if (resuming) offset else 0L

        if (!resuming && part.exists()) part.delete()

        val total = when {
            info.apkSize > 0L -> info.apkSize
            connection.contentLengthLong > 0L -> connection.contentLengthLong + startAt
            else -> -1L
        }

        try {
            RandomAccessFile(part, "rw").use { file ->
                file.seek(startAt)

                var written = startAt
                onProgress(written, total)

                connection.inputStream.use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)

                    while (true) {
                        currentCoroutineContext().ensureActive()

                        val read = input.read(buffer)

                        if (read < 0) break

                        file.write(buffer, 0, read)

                        written += read
                        onProgress(written, total)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    fun sha256(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")

        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)

            while (true) {
                val read = input.read(buffer)

                if (read < 0) break

                digest.update(buffer, 0, read)
            }
        }

        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /**
     * 清理残留。
     *
     * @param keepVersionCode 想保留的版本，其余全部删掉；传 null 表示全清。
     */
    fun cleanup(context: Context, keepVersionCode: Long?) {
        directory(context).listFiles()?.forEach { file ->
            val keep = keepVersionCode != null &&
                    file.name.startsWith("cmfa-$keepVersionCode.apk")

            if (!keep) {
                runCatching { file.delete() }
            }
        }
    }

    /** 当前占据的缓存大小，用于在界面上提示"已占用 xx MB"。 */
    fun cachedSize(context: Context): Long =
        directory(context).listFiles()?.sumOf { it.length() } ?: 0L
}
