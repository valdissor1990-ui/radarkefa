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

object Updater {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    fun updateAvailable(m: OtaManifest?): Boolean = m != null && m.versionCode > BuildConfig.VERSION_CODE

    /** Уже скачанный ранее APK этой версии. */
    fun cached(context: Context, m: OtaManifest): File? {
        val f = File(File(context.cacheDir, "updates"), "app-${m.versionCode}.apk")
        return f.takeIf { it.exists() && (m.size <= 0 || it.length() == m.size) }
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun openInstallSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /** Скачивает APK в кэш, сверяет SHA-256 (если GitHub его отдал) и подпись. */
    fun download(context: Context, m: OtaManifest): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "app-${m.versionCode}.apk")
        if (m.sha256.isNotBlank() && out.exists() && Security.sha256(out.readBytes()) == m.sha256) return out

        val req = Request.Builder().url(m.url).get().build()
        try {
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw ApiException("download HTTP ${r.code}")
                val body = r.body ?: throw ApiException("empty body")
                out.outputStream().use { os -> body.byteStream().copyTo(os) }
            }
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        val got = Security.sha256(out.readBytes())
        if (m.sha256.isNotBlank() && got != m.sha256) {
            out.delete()
            throw ApiException("sha256 mismatch: $got != ${m.sha256}")
        }
        verifyArchiveSignature(context, out)
        Log.info("ota", "downloaded v${m.versionCode} ${m.size} bytes")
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

    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
