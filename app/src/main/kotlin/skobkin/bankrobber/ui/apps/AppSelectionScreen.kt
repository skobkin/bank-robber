package skobkin.bankrobber.ui.apps

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.ui.MessageDialog
import skobkin.bankrobber.ui.Screen

@Composable
fun AppSelectionScreen(model: AppSelectionViewModel, onBack: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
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
        AppPicker(
            apps = state?.apps,
            selected = state?.selected.orEmpty(),
            icons = model.icons,
            onToggle = model::setSelected,
            onAdd = model::addPackage,
            adding = adding,
            onAddingDone = { adding = false },
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
        )
    }

    MessageDialog(model.error, model::clearError)
}
