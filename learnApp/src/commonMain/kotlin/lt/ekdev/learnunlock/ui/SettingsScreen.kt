package lt.ekdev.learnunlock.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import lt.ekdev.learnunlock.data.settings.CredentialStore
import lt.ekdev.learnunlock.domain.settings.SettingsField
import lt.ekdev.learnunlock.sync.SettingsResult
import lt.ekdev.learnunlock.sync.SyncEngine
import lt.ekdev.learnunlock.text.Strings

/**
 * Backend URL and device token (FR-19). The URL field starts with the stored URL; the
 * token field always starts empty (an empty token on Save keeps the stored one) and is
 * masked. Save validates, stores, requests a full sync and returns via [onDone].
 */
@Composable
fun SettingsScreen(
    engine: SyncEngine,
    credentials: CredentialStore,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var errors by remember { mutableStateOf<Map<SettingsField, String>>(emptyMap()) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        credentials.load()?.let { if (url.isEmpty()) url = it.url }
    }

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = Strings.settingsTitle,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text(text = Strings.settingsUrl) },
                placeholder = { Text(text = Strings.settingsUrlHint) },
                isError = SettingsField.URL in errors,
                supportingText = { errors[SettingsField.URL]?.let { Text(text = it) } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text(text = Strings.settingsToken) },
                isError = SettingsField.TOKEN in errors,
                supportingText = { Text(text = errors[SettingsField.TOKEN] ?: Strings.settingsTokenKeep) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        saving = true
                        scope.launch {
                            when (val result = engine.saveSettings(url, token)) {
                                SettingsResult.Saved -> {
                                    token = ""
                                    errors = emptyMap()
                                    engine.requestSync(pull = true)
                                    onDone()
                                }
                                is SettingsResult.Invalid -> errors = result.errors
                            }
                            saving = false
                        }
                    },
                    enabled = !saving,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = Strings.settingsSave)
                }
                OutlinedButton(onClick = onDone, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(text = Strings.settingsBack)
                }
            }
        }
    }
}
