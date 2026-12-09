package app.lavina.greta

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class GretaApp : Application() {

    companion object {
        /** Контекст приложения для платформенных утилит (Updater). */
        var instance: GretaApp? = null
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            if (mgr.getNotificationChannel("greta_breakout") == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        "greta_breakout",
                        "Пробои",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        description = "Ожидаемый выход цены из флэта"
                        enableVibration(true)
                        enableLights(true)
                    }
                )
            }
        }
    }
}
