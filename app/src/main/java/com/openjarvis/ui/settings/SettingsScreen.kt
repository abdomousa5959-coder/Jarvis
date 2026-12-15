package com.openjarvis.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.openjarvis.bridge.BridgeAuth

@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    onSaveProvider: (String, String, String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    var provider by remember { mutableStateOf("Groq") }
    var baseUrl by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("llama-3.1-70b-versatile") }

    val context = LocalContext.current
    var bridgeEnabled by remember { mutableStateOf(BridgeAuth.isEnabled(context)) }
    var bridgeToken by remember {
        mutableStateOf(if (bridgeEnabled) BridgeAuth.token(context) else "")
    }
    val bridgePort = remember(bridgeEnabled) { BridgeAuth.port(context) }

    Column(
        modifier = modifier.padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Jarvis Settings")
        OutlinedTextField(provider, { provider = it }, label = { Text("Provider") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text("Base URL (optional)") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(apiKey, { apiKey = it }, label = { Text("API key") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(model, { model = it }, label = { Text("Model") }, modifier = Modifier.fillMaxWidth())
        Button(onClick = { onSaveProvider(provider, baseUrl, apiKey, model); onNavigateBack() }, modifier = Modifier.fillMaxWidth()) {
            Text("Save settings")
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text("Termux bridge")
        Text(
            "Off by default. When on, local apps with the token below can " +
                "send commands to Jarvis. Restart Jarvis after changing this."
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Enable bridge")
            Switch(
                checked = bridgeEnabled,
                onCheckedChange = { enabled ->
                    bridgeEnabled = enabled
                    BridgeAuth.setEnabled(context, enabled)
                    bridgeToken = if (enabled) BridgeAuth.token(context) else ""
                }
            )
        }
        if (bridgeEnabled) {
            SelectionContainer {
                Text("JARVIS_TOKEN=$bridgeToken")
            }
            if (bridgePort > 0) {
                SelectionContainer {
                    Text("JARVIS_PORT=$bridgePort")
                }
            } else {
                Text("Port appears here after Jarvis starts.")
            }
            Button(
                onClick = { bridgeToken = BridgeAuth.rotateToken(context) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Rotate token")
            }
        }
        Button(onClick = onNavigateBack, modifier = Modifier.fillMaxWidth()) {
            Text("Back")
        }
    }
}
