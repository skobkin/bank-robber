package skobkin.bankrobber.ui.apps

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import skobkin.bankrobber.R

/** More than any package name has. A huge paste would not fit into saved state. */
private const val MAX_INPUT = 500

private val packageKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Uri,
)

/**
 * Search, checkable list and, while [adding], the dialog for a package name.
 *
 * [apps] is null while loading. [onAdd] returns false for a name that cannot be added. Without [enabled]
 * nothing can be toggled, without [canAdd] nothing added; searching still works. [header] scrolls with the
 * list and shows once the apps are loaded, but not during a search: next to the keyboard it would leave no
 * room for the matches.
 */
@Composable
fun AppPicker(
    apps: List<AppEntry>?,
    selected: Set<String>,
    icons: InstalledApps,
    onToggle: (String, Boolean) -> Unit,
    onAdd: (String) -> Boolean,
    adding: Boolean,
    onAddingDone: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    canAdd: Boolean = enabled,
    header: (@Composable () -> Unit)? = null,
    note: @Composable (AppEntry) -> String? = { null },
) {
    var query by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    fun search(text: String) {
        query = text
        // By itself the list keeps its first visible row in place, with other matches out of sight above it.
        list.requestScrollToItem(0)
    }

    Column(modifier) {
        OutlinedTextField(
            value = query,
            // The field shows one line only and would hide what is searched for after a line break.
            onValueChange = { search(it.lines().joinToString(" ").take(MAX_INPUT)) },
            label = { Text(stringResource(R.string.apps_search)) },
            singleLine = true,
            keyboardOptions = packageKeyboard,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (apps == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            val visible = remember(apps, query) { searchApps(apps, query) }
            LazyColumn(Modifier.fillMaxSize(), state = list) {
                // No package name has a space, so the key cannot meet that of an app.
                if (header != null && query.isBlank()) item(key = "list header") { header() }
                if (visible.isEmpty()) {
                    item(key = "no match") { Text(stringResource(R.string.apps_empty), Modifier.padding(16.dp)) }
                }
                items(visible, key = { it.packageName }) { app ->
                    AppRow(app, app.packageName in selected, icons, onToggle, enabled, note(app))
                }
            }
        }
    }

    // A search would hide the entry that was just added.
    if (adding) AddPackageDialog(onAdd, canAdd, onAdded = { search("") }, onDismiss = onAddingDone)
}

@Composable
fun AppIcon(packageName: String, icons: InstalledApps) {
    val sizePx = with(LocalDensity.current) { 40.dp.roundToPx() }
    val icon by produceState(icons.cachedIcon(packageName), packageName) {
        value = icons.loadIcon(packageName, sizePx)
    }
    Box(Modifier.size(40.dp)) {
        icon?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
private fun AppRow(
    app: AppEntry,
    selected: Boolean,
    icons: InstalledApps,
    onToggle: (String, Boolean) -> Unit,
    enabled: Boolean,
    note: String?,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = selected, enabled = enabled, role = Role.Checkbox) {
                // The list still takes taps while it fades out above the screen they are meant for.
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) onToggle(app.packageName, it)
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app.packageName, icons)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(app.label ?: stringResource(R.string.apps_unresolved))
            Text(app.packageName, style = MaterialTheme.typography.bodySmall)
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall)
        }
        Checkbox(checked = selected, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun AddPackageDialog(
    onAdd: (String) -> Boolean,
    enabled: Boolean,
    onAdded: () -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.apps_add)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it.take(MAX_INPUT)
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
                enabled = enabled,
                onClick = {
                    if (onAdd(name)) {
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
