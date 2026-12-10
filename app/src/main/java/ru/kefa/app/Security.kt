package ru.kefa.app

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

object Security {
    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun sha256(file: java.io.File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return hex(md.digest())
    }

    fun certSha256(context: Context): String? = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        }
        val bytes = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo!!.apkContentsSigners[0].toByteArray()
        } else {
            @Suppress("DEPRECATION")
            info.signatures!![0].toByteArray()
        }
        sha256(bytes)
    }.getOrNull()

    /** null — подпись не закреплена (debug), true/false — результат проверки. */
    fun signatureMatches(context: Context): Boolean? {
        val expected = BuildConfig.EXPECTED_CERT_SHA256.replace(":", "").lowercase()
        if (expected.isBlank()) return null
        return certSha256(context) == expected
    }

    fun verifyOrWarn(context: Context) {
        val ok = signatureMatches(context)
        when (ok) {
            true -> Log.info("security", "signature ok")
            false -> Log.error("security", "signature mismatch: ${certSha256(context)}")
            null -> Log.warn("security", "signature not pinned (debug build)")
        }
        if (BuildConfig.DEBUG) Log.warn("security", "debug build")
    }
}
