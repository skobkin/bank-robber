package skobkin.bankrobber.ui.finance

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import skobkin.bankrobber.R
import skobkin.bankrobber.settings.AppSettings

/** Whether the notifications of a linked app are recorded. */
enum class LinkedAppCollection { COLLECTED, NOT_SELECTED, COLLECTION_OFF }

fun linkedAppCollection(packageName: String, settings: AppSettings): LinkedAppCollection = when {
    packageName !in settings.selectedPackages -> LinkedAppCollection.NOT_SELECTED
    !settings.collectionEnabled -> LinkedAppCollection.COLLECTION_OFF
    else -> LinkedAppCollection.COLLECTED
}

/** Null when there is nothing to point out. */
@Composable
fun linkedAppNote(collection: LinkedAppCollection): String? = when (collection) {
    LinkedAppCollection.COLLECTED -> null
    LinkedAppCollection.NOT_SELECTED -> stringResource(R.string.finance_app_not_selected)
    LinkedAppCollection.COLLECTION_OFF -> stringResource(R.string.finance_app_collection_off)
}
