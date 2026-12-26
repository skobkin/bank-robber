package skobkin.bankrobber

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner
import kotlinx.coroutines.flow.MutableStateFlow
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.LookupState

/** Starts the application with a source that the tests fill. */
class LookupTestRunner : AndroidJUnitRunner() {
    override fun newApplication(loader: ClassLoader?, className: String?, context: Context?): Application =
        super.newApplication(loader, LookupTestApp::class.java.name, context)
}

/** Not configured, like production, until a test says otherwise; that test sets it back. */
class TestLookupSource : LookupSource {
    override val state = MutableStateFlow<LookupState>(LookupState.NotConfigured)
}

class LookupTestApp : BankRobberApp() {
    val lookups = TestLookupSource()

    override fun lookupSource(): LookupSource = lookups
}
