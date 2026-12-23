package dev.metalcompose.platform.plugins

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import dev.metalcompose.platform.*

class NotificationsPlugin : AndroidCapabilityPlugin {
    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    override fun registerCapabilities(dispatcher: AndroidCapabilityDispatcher) {
        dispatcher.capability("notifications.channel") { request ->
            val importance = if (request.field("high")) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT
            manager(request.context).createNotificationChannel(NotificationChannel(request.field("id"), request.field<String>("name"), importance))
            request.success()
        }
        dispatcher.capability("notifications.post") { request ->
            val context = request.context
            val manager = manager(context)
            if (!manager.areNotificationsEnabled()) return@capability request.failure("denied", "Notifications are off")
            val icon = context.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info
            val builder = Notification.Builder(context, request.field<String>("channel")).setSmallIcon(icon)
                .setContentTitle(request.field<String>("title")).setContentText(request.field<String>("text")).setAutoCancel(true)
            // A tap brings the app back.
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                builder.setContentIntent(PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE))
            }
            manager.notify(request.field<Long>("id").toInt(), builder.build())
            request.success()
        }
        dispatcher.capability("notifications.cancel") { request ->
            manager(request.context).cancel((request.input as Long).toInt())
            request.success()
        }
    }
}
