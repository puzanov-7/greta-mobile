package app.lavina.greta.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import app.lavina.greta.GretaApp
import java.io.File
import java.security.MessageDigest

/**
 * Android-реализация установщика обновлений.
 *
 * Угрозы и защита:
 *   1) Подмена APK по пути → сверяем SHA-256 из ответа сервера
 *      И сравниваем сертификат подписи с установленным приложением.
 *   2) Path traversal → имя файла фиксированное, папка — внутренний кэш.
 *   3) Чужое приложение читает APK → FileProvider даёт временное
 *      разрешение только системному установщику.
 *   4) Открытие браузера → исключено, файл ставится напрямую.
 */
actual object Updater {

    private const val APK_NAME = "greta-update.apk"
    private const val DIR = "updates"

    private fun ctx(): Context = GretaApp.instance
        ?: error("application context is not ready")

    private fun dir(): File {
        val d = File(ctx().cacheDir, DIR)
        if (!d.exists()) d.mkdirs()
        return d
    }

    actual fun canInstall(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        ctx().packageManager.canRequestPackageInstalls()
    } else true

    actual fun openInstallSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                ctx().startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${ctx().packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    actual fun saveApk(bytes: ByteArray): String? = runCatching {
        val f = File(dir(), APK_NAME)
        f.writeBytes(bytes)
        f.absolutePath
    }.getOrNull()

    actual fun verifySha256(path: String, expected: String): Boolean {
        if (expected.isBlank()) return false
        val f = File(path)
        if (!f.exists()) return false
        val actual = runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { ins ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull() ?: return false
        return actual.equals(expected, ignoreCase = true)
    }

    actual fun verifySignature(path: String): Boolean = runCatching {
        val pm = ctx().packageManager
        val installed = signaturesOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(ctx().packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                    .signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(ctx().packageName, PackageManager.GET_SIGNATURES).signatures
            }
        )
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val archive = pm.getPackageArchiveInfo(path, flags) ?: return false
        if (archive.packageName != ctx().packageName) return false
        val downloaded = signaturesOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                archive.signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION")
                archive.signatures
            }
        )
        installed.isNotEmpty() && downloaded.isNotEmpty() &&
            installed.intersect(downloaded).isNotEmpty()
    }.getOrDefault(false)

    private fun signaturesOf(sigs: Array<android.content.pm.Signature>?): Set<String> {
        if (sigs == null) return emptySet()
        return sigs.mapNotNull { s ->
            runCatching {
                MessageDigest.getInstance("SHA-256")
                    .digest(s.toByteArray())
                    .joinToString("") { "%02x".format(it) }
            }.getOrNull()
        }.toSet()
    }

    /**
     * Запуск системного установщика APK.
     *
     * ВАЖНО (исправлено): раньше при отсутствии разрешения
     * REQUEST_INSTALL_PACKAGES установщик молча не открывался —
     * приложение выглядело «забаненным», и пользователь удалял
     * его вручную.
     *
     * Теперь:
     *   1) проверяем canInstall() — есть ли разрешение;
     *   2) если нет — открываем страницу настроек, где
     *      пользователь включает «Установка неизвестных приложений»;
     *   3) пробуем оба способа (ACTION_VIEW и ACTION_INSTALL_PACKAGE)
     *      — на разных прошивках работает разный.
     */
    actual fun launchInstaller(path: String): Boolean = runCatching {
        val f = File(path)
        if (!f.exists()) {
            Log.e("GRETA-Updater", "APK не найден: $path")
            return false
        }
        // Без разрешения — сразу в настройки, не молчим
        if (!canInstall()) {
            Log.w("GRETA-Updater", "нет REQUEST_INSTALL_PACKAGES — открываю настройки")
            openInstallSettings()
            return false
        }
        val uri = FileProvider.getUriForFile(ctx(), "${ctx().packageName}.updates", f)

        // Способ 1: ACTION_VIEW
        val okView = runCatching {
            ctx().startActivity(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            true
        }.getOrDefault(false)
        if (okView) return true

        // Способ 2: ACTION_INSTALL_PACKAGE (старые прошивки)
        runCatching {
            ctx().startActivity(
                Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                    data = uri
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }.onFailure {
            Log.e("GRETA-Updater", "установщик недоступен: ${it.message}")
            // Последняя попытка — настройки разрешений
            runCatching { openInstallSettings() }
        }
        true
    }.getOrDefault(false)

    actual fun deleteApk(path: String) {
        runCatching { File(path).delete() }
    }
}
