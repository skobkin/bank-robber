package skobkin.bankrobber.ui.finance.sources

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.apps.AppPicker
import skobkin.bankrobber.ui.apps.InstalledApps
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.finance.describeInstitution
import skobkin.bankrobber.ui.finance.linkedAppNote
import skobkin.bankrobber.ui.finance.violationText

@Composable
fun LinkedAppsScreen(model: LinkedAppsViewModel, onBack: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val picker by model.picker.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val icons = remember(context) { InstalledApps(context.packageManager, context.packageName) }
    val ready = state as? FinanceState.Ready

    LaunchedEffect(ready) {
        if (ready != null && model.takeGone(ready)) onBack()
    }

    Screen(
        title = stringResource(R.string.linked_apps_title),
        onBack = onBack,
        actions = {
            IconButton(onClick = { adding = true }, enabled = ready != null && model.canChange(ready)) {
                Icon(painterResource(R.drawable.ic_add), stringResource(R.string.apps_add))
            }
        },
    ) { padding ->
        FinanceContent(model, padding) { content ->
            // Possible while records are unreadable; the warning above says why there is nothing here.
            if (model.institutionId !in content.catalog.institutions) return@FinanceContent
            AppPicker(
                apps = picker?.apps,
                selected = picker?.linked.orEmpty(),
                icons = icons,
                onToggle = model::setLinked,
                onAdd = model::addPackage,
                adding = adding,
                onAddingDone = { adding = false },
                modifier = Modifier.fillMaxSize(),
                // Not disabled during a change, which ignores further ones: a disabled row loses the focus.
                enabled = !content.readOnly,
                canAdd = model.canChange(content),
                header = { picker?.let { Header(it.institution) } },
                note = { app -> picker?.collection(app.packageName)?.let { linkedAppNote(it) } },
            )
        }
    }

    model.violation?.let {
        AlertDialog(
            onDismissRequest = model::clearViolation,
            text = { Text(violationText(it)) },
            confirmButton = { TextButton(onClick = model::clearViolation) { Text(stringResource(R.string.ok)) } },
        )
    }
}

@Composable
private fun Header(institution: Institution) {
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(describeInstitution(institution), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.linked_apps_explanation))
    }
}
