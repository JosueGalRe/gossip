// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat

/** Restarts [SyncForegroundService] after the device reboots or after Gossip itself is updated (an update kills the
 *  running service and nothing else would start it again), so sync resumes without the user opening the app, unless it
 *  was paused (see [MandoControl]). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // A paused Gossip stays paused across a reboot or an update.
        if (MandoControl.getInstance(context).isPaused) return
        val serviceIntent = Intent(context, SyncForegroundService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(context, serviceIntent)
        } else {
            context.startService(serviceIntent)
        }
    }
}
