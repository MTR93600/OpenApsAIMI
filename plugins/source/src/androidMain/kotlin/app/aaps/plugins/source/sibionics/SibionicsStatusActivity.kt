package app.aaps.plugins.source.sibionics

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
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
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalPreferences
import java.lang.ref.WeakReference

class SibionicsStatusActivity : ComponentActivity() {

    companion object {
        private var pluginRef: WeakReference<SibionicsPlugin>? = null
        private var prefsRef: WeakReference<Preferences>? = null

        fun register(plugin: SibionicsPlugin, preferences: Preferences) {
            pluginRef = WeakReference(plugin)
            prefsRef = WeakReference(preferences)
        }

        fun launch(context: Context) {
            val intent = Intent(context, SibionicsStatusActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
        }

        fun launch(context: Context, plugin: SibionicsPlugin, preferences: Preferences) {
            register(plugin, preferences)
            launch(context)
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sibionicsPlugin = pluginRef?.get()
        val preferences = prefsRef?.get()

        if (sibionicsPlugin == null || preferences == null) {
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
                                                sibionicsPlugin.isQrScannerOpen -> "Ler QR Code Sibionics"
                                                sibionicsPlugin.isStartScreenOpen -> "Novo Sensor Sibionics"
                                                else -> "Sibionics Direct (BLE)"
                                            }
                                        )
                                    },
                                    navigationIcon = {
                                        IconButton(
                                            onClick = {
                                                when {
                                                    sibionicsPlugin.isQrScannerOpen -> sibionicsPlugin.closeQrScanner()
                                                    sibionicsPlugin.isStartScreenOpen -> sibionicsPlugin.closeStartScreen()
                                                    else -> finish()
                                                }
                                            }
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                                contentDescription = "Voltar",
                                            )
                                        }
                                    }
                                )
                            }
                        ) { innerPadding ->
                            SibionicsSettingsComposeContent(
                                plugin = sibionicsPlugin,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding),
                            )
                        }
                    }
                }
            }
        }
    }
}