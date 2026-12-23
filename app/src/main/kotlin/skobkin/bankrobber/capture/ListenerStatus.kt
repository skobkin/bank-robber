package skobkin.bankrobber.capture

import kotlinx.coroutines.flow.StateFlow

/**
 * There is deliberately no "reconnect": only the system binds a listener, and an app has no reliable
 * way to force it. Turning notification access off and on again is what makes it bind anew.
 */
interface ListenerStatus {
    /** Whether the user granted notification access in the system settings. */
    val accessGranted: StateFlow<Boolean>

    /** Whether the system is bound to our listener right now, in this process. */
    val connected: StateFlow<Boolean>

    /** Re-reads [accessGranted]; the platform does not announce changes to it. */
    fun refreshAccess()
}
