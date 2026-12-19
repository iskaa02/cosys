package app.cosys.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.cosys.service.CosysService
import app.cosys.ui.theme.CosysTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        runCatching { CosysService.start(this) }
        setContent { CosysTheme { CosysRoot() } }
    }

    override fun onResume() {
        super.onResume()
        // Permissions may have changed in Settings: let the service retry Bluetooth.
        runCatching { CosysService.start(this, CosysService.ACTION_REFRESH) }
    }
}
