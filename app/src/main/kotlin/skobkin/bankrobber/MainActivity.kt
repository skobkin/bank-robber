package skobkin.bankrobber

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import skobkin.bankrobber.ui.AppNavigation
import skobkin.bankrobber.ui.BankRobberTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as BankRobberApp).container
        setContent {
            BankRobberTheme { AppNavigation(container) }
        }
    }
}
