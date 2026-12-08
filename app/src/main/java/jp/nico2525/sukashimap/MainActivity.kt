package jp.nico2525.sukashimap

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import jp.nico2525.sukashimap.ui.SukashiMapApp
import jp.nico2525.sukashimap.ui.SukashiViewModel
import jp.nico2525.sukashimap.ui.theme.SukashiTheme

class MainActivity : ComponentActivity() {
    private val vm: SukashiViewModel by viewModels()
    private var sharedUri by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        sharedUri = savedInstanceState?.getString(KEY_SHARED)?.let(Uri::parse) ?: intent.sharedStream()
        setContent {
            val prefs by vm.prefsState.collectAsState()
            SukashiTheme(prefs.settings.themeMode, prefs.settings.dynamicColor) {
                SukashiMapApp(vm, sharedUri) {
                    sharedUri = null
                    // A recreated activity must not re-open the same share.
                    intent.removeExtra(Intent.EXTRA_STREAM)
                    if (intent.action == Intent.ACTION_SEND) intent.action = Intent.ACTION_MAIN
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.sharedStream()?.let { sharedUri = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        sharedUri?.let { outState.putString(KEY_SHARED, it.toString()) }
    }

    private fun Intent?.sharedStream(): Uri? = when {
        this?.action != Intent.ACTION_SEND -> null
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else -> @Suppress("DEPRECATION") getParcelableExtra(Intent.EXTRA_STREAM)
    }

    private companion object {
        const val KEY_SHARED = "incoming_shared_uri"
    }
}
