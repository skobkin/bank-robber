package skobkin.bankrobber.ui.about

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import skobkin.bankrobber.R
import skobkin.bankrobber.ui.Screen

@Composable
fun AboutScreen(onBack: () -> Unit, onLicence: (Licence) -> Unit) {
    val context = LocalContext.current
    val version = remember(context) { versionName(context) }
    Screen(title = stringResource(R.string.about_title), onBack = onBack) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
            version?.let { Text(stringResource(R.string.about_version, it)) }
            Text(stringResource(R.string.about_summary))
            Text(
                stringResource(R.string.about_libraries),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
            )
            Column {
                libraries.forEach { library ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { onLicence(library.licence) }
                            .heightIn(min = 48.dp)
                            .padding(vertical = 8.dp),
                    ) {
                        Text(library.name, style = MaterialTheme.typography.bodyLarge)
                        Text(library.holder, style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(library.licence.title), style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

/** The full text of the licence with [key]; a key of no licence, as from an old saved route, shows a failure. */
@Composable
fun LicenceScreen(key: String?, onBack: () -> Unit) {
    val licence = Licence.entries.find { it.key == key }
    val resources = LocalResources.current
    val text = remember(licence, resources) {
        licence?.let { runCatching { resources.openRawResource(it.text).bufferedReader().use { r -> r.readText() } } }
            ?.getOrNull()
    }
    Screen(title = stringResource(licence?.title ?: R.string.licence_title), onBack = onBack) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            SelectionContainer {
                Text(text ?: stringResource(R.string.licence_failed), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun versionName(context: Context): String? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
} else {
    context.packageManager.getPackageInfo(context.packageName, 0)
}.versionName
