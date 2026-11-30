package app.aaps.plugins.source.anytime

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.ui.compose.MetroAppCompatActivity
import app.aaps.plugins.source.R
import javax.inject.Inject

class AnytimeStatusActivity : MetroAppCompatActivity() {

    @Inject
    lateinit var activePlugin: ActivePlugin

    @Inject
    lateinit var preferences: Preferences

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val anytimePlugin = activePlugin.activeBgSource as? AnytimePlugin
            ?: activePlugin.getPluginsList().filterIsInstance<AnytimePlugin>().firstOrNull()

        if (anytimePlugin == null) {
            finish()
            return
        }

        setContent {
            CompositionLocalProvider(LocalPreferences provides preferences) {
                AapsTheme {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        Scaffold(
                            topBar = {
                                TopAppBar(
                                    title = {
                                        Text(
                                            when {
                                                anytimePlugin.isQrScannerOpen -> "Ler QR Code Anytime"
                                                anytimePlugin.isStartScreenOpen -> "Iniciar Sensor Anytime"
                                                else -> getString(R.string.anytime)
                                            }
                                        )
                                    },
                                    navigationIcon = {
                                        IconButton(
                                            onClick = {
                                                when {
                                                    anytimePlugin.isQrScannerOpen -> anytimePlugin.closeQrScanner()
                                                    anytimePlugin.isStartScreenOpen -> anytimePlugin.closeStartScreen()
                                                    else -> finish()
                                                }
                                            }
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                                contentDescription = "Voltar"
                                            )
                                        }
                                    }
                                )
                            }
                        ) { innerPadding ->
                            AnytimeSettingsComposeContent(
                                plugin = anytimePlugin,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                            )
                        }
                    }
                }
            }
        }
    }
}
