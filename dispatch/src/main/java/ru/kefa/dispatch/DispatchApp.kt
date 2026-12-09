package ru.kefa.dispatch

import android.app.Application
import java.io.File

class DispatchApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Logs.init(filesDir)
        importSeed()
        Log.info("app", "старт диспетчера")
    }

    /** Первичная настройка без ручного ввода: файлы кладутся в filesDir (adb run-as) и удаляются. */
    private fun importSeed() {
        runCatching {
            val cookieFile = File(filesDir, "cookie.txt")
            if (Store.cookie.isBlank() && cookieFile.exists()) {
                Store.cookie = cookieFile.readText().trim()
                cookieFile.delete()
                Log.info("app", "cookie импортирован из файла")
            }
            val userFile = File(filesDir, "userid.txt")
            if (Store.userId.isBlank() && userFile.exists()) {
                Store.userId = userFile.readText().trim()
                userFile.delete()
                Log.info("app", "userId импортирован из файла")
            }
        }.onFailure { Log.warn("app", "импорт настроек: ${it.message}") }
    }
}
