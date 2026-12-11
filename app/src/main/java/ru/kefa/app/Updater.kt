package ru.kefa.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.locks.ReentrantLock

object Updater {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private val lock = ReentrantLock()

    /** Идёт ли загрузка APK: второй запрос не должен ждать её в блокировке. */
    @Volatile
    var busy = false
        private set

    fun updateAvailable(m: OtaManifest?): Boolean = m != null && m.versionCode > BuildConfig.VERSION_CODE

    /** Уже скачанный ранее APK этой версии. */
    fun cached(context: Context, m: OtaManifest): File? {
        val f = File(File(context.cacheDir, "updates"), "app-${m.versionCode}.apk")
        if (!f.exists() || (m.size > 0 && f.length() != m.size)) return null
        if (m.sha256.isNotBlank() && Security.sha256(f) != m.sha256) return null
        return f
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun openInstallSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure { Log.warn("ota", "install settings: ${it.message}") }
        }
    }

    /** Скачивает APK в кэш, сверяет SHA-256 (если GitHub его отдал) и подпись. */
    fun download(context: Context, m: OtaManifest, onProgress: ((Long, Long) -> Unit)? = null): File {
        // Второй вызов (воркер + кнопка) не ждёт первый, а сразу говорит «уже идёт».
        if (!lock.tryLock()) throw ApiException("загрузка уже идёт")
        busy = true
        try {
            return downloadLocked(context, m, onProgress)
        } finally {
            busy = false
            lock.unlock()
        }
    }

    private fun downloadLocked(context: Context, m: OtaManifest, onProgress: ((Long, Long) -> Unit)?): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "app-${m.versionCode}.apk")
        cached(context, m)?.let { it ->
            if (runCatching { verifyArchiveSignature(context, it) }.isSuccess) return it
            it.delete()
        }

        // Докачка: .part переживает смерть процесса, Range продолжает с места обрыва.
        val part = File(dir, "app-${m.versionCode}.apk.part")
        var have = if (part.exists()) part.length() else 0L
        if (m.size > 0 && have > m.size) { part.delete(); have = 0 }

        val req = Request.Builder().url(m.url).apply {
            if (have > 0) header("Range", "bytes=$have-")
        }.get().build()
        try {
            if (m.size > 0 && have == m.size) {
                // Уже докачано ранее, осталось проверить.
            } else client.newCall(req).execute().use { r ->
                if (r.code == 416 && m.size > 0 && have == m.size) return@use
                val resume = r.code == 206 && have > 0
                if (!r.isSuccessful && r.code != 206) throw ApiException("download HTTP ${r.code}")
                val body = r.body ?: throw ApiException("empty body")
                if (!resume) have = 0
                val total = when {
                    m.size > 0 -> m.size
                    else -> have + (body.contentLength().takeIf { it > 0 } ?: -1L)
                }
                java.io.FileOutputStream(part, resume).use { os ->
                    val buf = ByteArray(64 * 1024)
                    body.byteStream().use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                            have += n
                            onProgress?.invoke(have, total)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // .part не удаляем: следующий запуск продолжит, а не начнёт с нуля.
            throw e
        }

        if (m.size > 0 && part.length() != m.size) {
            throw ApiException("size mismatch: ${part.length()} != ${m.size}")
        }
        if (m.sha256.isNotBlank()) {
            val got = Security.sha256(part)
            if (got != m.sha256) {
                part.delete()
                throw ApiException("sha256 mismatch: $got != ${m.sha256}")
            }
        }
        verifyArchiveSignature(context, part)
        if (!part.renameTo(out)) {
            part.copyTo(out, overwrite = true)
            part.delete()
        }
        Log.info("ota", "downloaded v${m.versionCode} ${out.length()} bytes")
        return out
    }

    private fun verifyArchiveSignature(context: Context, apk: File) {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES)
        } ?: throw ApiException("bad apk")

        if (info.packageName != context.packageName) throw ApiException("package mismatch: ${info.packageName}")
        val apkCert = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.firstOrNull()?.toByteArray()
        } ?: throw ApiException("unsigned apk")

        val current = Security.certSha256(context) ?: throw ApiException("current cert unknown")
        if (Security.sha256(apkCert) != current) throw ApiException("apk signed by another key")
    }

    /** Интент системного установщика: его же открывает тап по уведомлению «готово». */
    fun installIntent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun install(context: Context, apk: File) {
        runCatching { context.startActivity(installIntent(context, apk)) }
            .onFailure { throw ApiException("установщик не открылся: ${it.message}") }
    }
}
