package br.edu.pulseirasos.android.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import br.edu.pulseirasos.android.presentation.navigation.SosRootApp
import br.edu.pulseirasos.android.presentation.theme.PulseiraSosTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val appContainer = (application as SosApplication).container
        setContent {
            PulseiraSosTheme {
                SosRootApp(container = appContainer)
            }
        }
    }
}
