package skobkin.bankrobber.ui.apps

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/** Blocking. Visibility comes from the launcher intent declared under `<queries>` in the manifest. */
fun queryLaunchableApps(packageManager: PackageManager, ownPackage: String): List<AppEntry> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
    } else {
        packageManager.queryIntentActivities(intent, 0)
    }
    val entries = activities.map {
        val app = it.activityInfo.applicationInfo
        AppEntry(app.packageName, app.loadLabel(packageManager).toString())
    }
    return dedupeApps(entries, ownPackage)
}
