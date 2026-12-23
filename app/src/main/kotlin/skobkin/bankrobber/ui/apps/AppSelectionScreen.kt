package skobkin.bankrobber.ui.apps

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.ui.MessageDialog
import skobkin.bankrobber.ui.Screen

private val packageKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Uri,
)

@Composable
fun AppSelectionScreen(model: AppSelectionViewModel, onBack: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var adding by rememberSaveable { mutableStateOf(false) }

    Screen(
        title = stringResource(R.string.nav_apps),
        onBack = onBack,
        actions = {
            IconButton(onClick = { adding = true }) {
                Icon(painterResource(R.drawable.ic_add), stringResource(R.string.apps_add))
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.apps_search)) },
                singleLine = true,
                keyboardOptions = packageKeyboard,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            val current = state
            if (current == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                val visible = remember(current.apps, query) { searchApps(current.apps, query) }
                if (visible.isEmpty()) Text(stringResource(R.string.apps_empty), Modifier.padding(16.dp))
                LazyColumn(Modifier.fillMaxSize()) {
                    items(visible, key = { it.packageName }) { app ->
                        AppRow(model, app, app.packageName in current.selected)
                    }
                }
            }
        }
    }

    // A search would hide the entry that was just added.
    if (adding) AddPackageDialog(model, onAdded = { query = "" }) { adding = false }
    MessageDialog(model.error, model::clearError)
}

@Composable
private fun AppRow(model: AppSelectionViewModel, app: AppEntry, selected: Boolean) {
    val sizePx = with(LocalDensity.current) { 40.dp.roundToPx() }
    val icon by produceState(model.cachedIcon(app.packageName), app.packageName) {
        value = model.loadIcon(app.packageName, sizePx)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = selected, role = Role.Checkbox) { model.setSelected(app.packageName, it) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp)) {
            icon?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize()) }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(app.label ?: stringResource(R.string.apps_unresolved))
            Text(app.packageName, style = MaterialTheme.typography.bodySmall)
        }
        Checkbox(checked = selected, onCheckedChange = null)
    }
}

@Composable
private fun AddPackageDialog(model: AppSelectionViewModel, onAdded: () -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.apps_add)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    invalid = false
                },
                label = { Text(stringResource(R.string.apps_add_label)) },
                isError = invalid,
                supportingText = if (invalid) {
                    { Text(stringResource(R.string.apps_add_invalid)) }
                } else {
                    null
                },
                keyboardOptions = packageKeyboard,
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (model.addPackage(name)) {
                        onAdded()
                        onDismiss()
                    } else {
                        invalid = true
                    }
                },
            ) {
                Text(stringResource(R.string.apps_add_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
