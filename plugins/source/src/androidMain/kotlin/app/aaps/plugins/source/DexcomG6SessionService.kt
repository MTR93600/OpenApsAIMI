package app.aaps.plugins.source

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import app.aaps.core.interfaces.notifications.NotificationHolder
import app.aaps.core.objects.workflow.MetroService
import dev.zacsweers.metro.Inject

/**
 * Keeps the Dexcom G6 Bluetooth driver alive while the screen is off.
 *
 * The same reason as [DexcomOnePlusSessionService]: since the app targets Android 14 the
 * foreground service **type** is what grants a privilege, and only `connectedDevice` covers a
 * Bluetooth link. Without such a service an aggressive phone stops the driver when it sleeps,
 * and the transmitter's window every five minutes is missed.
 *
 * The service holds no logic and owns no driver. It shows the app's permanent notification
 * ([NotificationHolder]), like the ONE+ and Libre 3 services, and it is stopped as soon as the
 * G6 radio is not wanted.
 */
class DexcomG6SessionService : MetroService() {

    @Inject lateinit var notificationHolder: NotificationHolder

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this,
            notificationHolder.notificationID,
            notificationHolder.notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            },
        )
        // The driver lives in the plugin. A restart by the platform must not start a session.
        return START_NOT_STICKY
    }

    companion object {

        /** Safe to call again. A failure is swallowed: the driver still runs, only less protected. */
        fun start(context: Context) {
            runCatching {
                val intent = Intent(context, DexcomG6SessionService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        /** Safe when the service is not running. */
        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, DexcomG6SessionService::class.java))
            }
        }
    }
}
