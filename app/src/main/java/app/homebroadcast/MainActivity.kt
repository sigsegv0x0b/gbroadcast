package app.homebroadcast

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import app.homebroadcast.ui.HomeBroadcastTheme
import app.homebroadcast.ui.HomeScreen

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.DEBUG) {
            // Debug/test hook: lets the emulator point speakers at a reachable host:port
            // (adb shell am start -n app.homebroadcast/.MainActivity --es media_authority host:port)
            val override = intent?.getStringExtra("media_authority")
            if (!override.isNullOrBlank()) vm.setDebugMediaAuthority(override)
        }
        setContent {
            HomeBroadcastTheme {
                HomeScreen(vm)
            }
        }
    }
}
