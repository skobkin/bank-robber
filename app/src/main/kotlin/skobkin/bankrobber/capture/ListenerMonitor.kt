package skobkin.bankrobber.capture

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Tracks the listener binding. Create it once per process, when the application starts. */
class ListenerMonitor(context: Context, private val onConnect: () -> Unit) : ListenerStatus {
    private val context = context.applicationContext
    private val component = ComponentName(this.context, NotificationCollectorService::class.java)

    private val access = MutableStateFlow(readAccess())
    private val bound = MutableStateFlow(false)

    override val accessGranted: StateFlow<Boolean> = access.asStateFlow()
    override val connected: StateFlow<Boolean> = bound.asStateFlow()

    // The system alone binds and rebinds listeners; this request only lifts a "snoozed" state left
    // by an earlier requestUnbind and does nothing otherwise. Kept as a safety net for that case.
    init {
        if (access.value) {
            try {
                NotificationListenerService.requestRebind(component)
            } catch (_: RuntimeException) {
                // Access was revoked in the meantime; [connected] stays false and says so.
            }
        }
    }

    override fun refreshAccess() {
        access.value = readAccess()
    }

    internal fun onConnected() {
        bound.value = true
        refreshAccess()
        onConnect()
    }

    internal fun onDisconnected() {
        bound.value = false
        refreshAccess()
    }

    private fun readAccess(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            context.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(component)
        } else {
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        }
    }.getOrDefault(false)
}
