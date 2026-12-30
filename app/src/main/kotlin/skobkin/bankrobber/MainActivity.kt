package skobkin.bankrobber

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import skobkin.bankrobber.ui.AppNavigation
import skobkin.bankrobber.ui.BankRobberTheme
import skobkin.bankrobber.ui.finance.transactions.ProvideLookups

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Any app can start this activity, and extras would become the initial state of view models.
        // The cast selects the overload that takes a bundle.
        intent.replaceExtras(null as Bundle?)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as BankRobberApp).container
        container.processor.opened()
        setContent {
            BankRobberTheme {
                ProvideLookups(container.lookups) { AppNavigation(container) }
            }
        }
    }
}
