package skobkin.bankrobber.ui.apps

import android.content.pm.PackageManager
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Names and icons of installed apps. All suspending functions are main-safe. */
class InstalledApps(private val packageManager: PackageManager, private val ownPackage: String) {
    private val icons = LruCache<String, ImageBitmap>(200)

    /** The launchable apps, without our own. */
    suspend fun load(): List<AppEntry> =
        withContext(Dispatchers.IO) { queryLaunchableApps(packageManager, ownPackage) }

    fun cachedIcon(packageName: String): ImageBitmap? = icons.get(packageName)

    suspend fun loadIcon(packageName: String, sizePx: Int): ImageBitmap? =
        icons.get(packageName) ?: withContext(Dispatchers.IO) {
            try {
                packageManager.getApplicationIcon(packageName).toBitmap(sizePx, sizePx).asImageBitmap()
                    .also { icons.put(packageName, it) }
            } catch (_: PackageManager.NameNotFoundException) {
                null
            } catch (_: RuntimeException) {
                null
            }
        }

    /** Null for a package that is not installed or not visible to us. */
    suspend fun label(packageName: String): String? = withContext(Dispatchers.IO) {
        try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                packageManager.getApplicationInfo(packageName, 0)
            }
            info.loadLabel(packageManager).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }
}
