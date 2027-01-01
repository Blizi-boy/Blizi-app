package ai.blizi.feature.settings

import ai.blizi.core.common.BliziInfo
import ai.blizi.core.common.log.BliziLog
import ai.blizi.core.common.log.ConnectionResult
import ai.blizi.core.common.settings.ToolPermission
import ai.blizi.core.data.settings.SettingsRepository
import ai.blizi.core.ui.components.BliziTopBar
import ai.blizi.core.ui.components.StatusBadge
import ai.blizi.core.ui.theme.BliziPalette
import ai.blizi.feature.brain.NvidiaApi
import ai.blizi.feature.tools.ToolRegistry
import ai.blizi.feature.tools.control.PhoneControl
import ai.blizi.feature.voice.FishAudioApi
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory

@Composable
fun SettingsRoute(
    repository: SettingsRepository,
    toolRegistry: ToolRegistry,
    nvidiaApi: NvidiaApi,
    fishAudioApi: FishAudioApi,
    phoneControl: PhoneControl,
    log: BliziLog,
    onBack: () -> Unit,
) {
    val viewModel: SettingsViewModel = viewModel(
        factory = viewModelFactory {
            initializer { SettingsViewModel(repository, toolRegistry, nvidiaApi, fishAudioApi, log, phoneControl) }
        },
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val tools by viewModel.toolsUi.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.onMessageShown()
    }

    SettingsScreen(
        state = state,
        tools = tools,
        snackbarHostName = snackbarHostState,
        onBack = onBack,
        onNvidiaKeyChange = viewModel::onNvidiaKeyChange,
        onSaveNvidiaKey = viewModel::saveNvidiaKey,
        onTestNvidia = viewModel::testNvidiaConnection,
        onClearNvidiaKey = viewModel::clearNvidiaKey,
        onFishKeyChange = viewModel::onFishKeyChange,
        onVoiceIdChange = viewModel::onVoiceIdChange,
        onSaveFish = viewModel::saveFishSettings,
        onTestFish = viewModel::testFishConnection,
        onClearFishKey = viewModel::clearFishKey,
        onAddressChange = viewModel::onAddressChange,
        onSaveAddress = viewModel::saveAddress,
        onSetToolPermission = viewModel::setToolPermission,
    )
}

@Composable
private fun SettingsScreen(
    state: SettingsUiState,
    tools: List<ToolUiItem>,
    snackbarHostName: SnackbarHostState,
    onBack: () -> Unit,
    onNvidiaKeyChange: (String) -> Unit,
    onSaveNvidiaKey: () -> Unit,
    onTestNvidia: () -> Unit,
    onClearNvidiaKey: () -> Unit,
    onFishKeyChange: (String) -> Unit,
    onVoiceIdChange: (String) -> Unit,
    onSaveFish: () -> Unit,
    onTestFish: () -> Unit,
    onClearFishKey: () -> Unit,
    onAddressChange: (String) -> Unit,
    onSaveAddress: () -> Unit,
    onSetToolPermission: (String, ToolPermission) -> Unit,
) {
    val context = LocalContext.current
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { BliziTopBar(title = "Settings", onBack = onBack) },
        snackbarHost = { SnackbarHost(snackbarHostName) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Credentials are encrypted with Android Keystore on this device. " +
                    "They are never written to logs, backups or files.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            NvidiaCard(
                state = state,
                onKeyChange = onNvidiaKeyChange,
                onSave = onSaveNvidiaKey,
                onTest = onTestNvidia,
                onClear = onClearNvidiaKey,
            )

            FishAudioCard(
                state = state,
                onKeyChange = onFishKeyChange,
                onVoiceIdChange = onVoiceIdChange,
                onSave = onSaveFish,
                onTest = onTestFish,
                onClear = onClearFishKey,
            )

            PhoneControlCard(
                connected = state.phoneControlConnected,
                onOpenSettings = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
            )

            AddressCard(
                state = state,
                onAddressChange = onAddressChange,
                onSaveAddress = onSaveAddress,
            )

            ToolsCard(
                tools = tools,
                onPermissionChange = onSetToolPermission,
            )

            AboutCard()

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun PhoneControlCard(
    connected: Boolean,
    onOpenSettings: () -> Unit,
) {
    SettingsCard(
        title = "Phone Control (Accessibility)",
        subtitle = "Connect Blizi's Accessibility service to inspect and control your phone.",
        badge = {
            StatusBadge(if (connected) "Enabled" else "Not enabled", active = connected)
        },
    ) {
        OutlinedButton(onClick = onOpenSettings) {
            Text("Open Accessibility settings")
        }
    }
}

@Composable
private fun NvidiaCard(
    state: SettingsUiState,
    onKeyChange: (String) -> Unit,
    onSave: () -> Unit,
    onTest: () -> Unit,
    onClear: () -> Unit,
) {
    val running = state.nvidiaTest == TestState.Running
    SettingsCard(
        title = "NVIDIA",
        subtitle = "The brain. Plans, chats and calls tools.",
        badge = { StatusBadge(if (state.hasNvidiaKey) "Key saved" else "Not set", active = state.hasNvidiaKey) },
    ) {
        SecretField(
            value = state.nvidiaKeyInput,
            onValueChange = onKeyChange,
            label = "NVIDIA API key",
            supporting = if (state.hasNvidiaKey) {
                "A key is saved. Enter a new key to replace it."
            } else {
                "Paste your NVIDIA API key (nvapi-…)."
            },
        )
        ActionRow(
            saveLabel = "Save key",
            saveEnabled = state.nvidiaKeyInput.isNotBlank(),
            onSave = onSave,
            testEnabled = !running,
            onTest = onTest,
        )
        if (state.hasNvidiaKey) {
            TextButton(onClick = onClear, enabled = !running) {
                Text("Remove saved key", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        TestResult(state.nvidiaTest, "NVIDIA")
    }
}

@Composable
private fun FishAudioCard(
    state: SettingsUiState,
    onKeyChange: (String) -> Unit,
    onVoiceIdChange: (String) -> Unit,
    onSave: () -> Unit,
    onTest: () -> Unit,
    onClear: () -> Unit,
) {
    val running = state.fishTest == TestState.Running
    SettingsCard(
        title = "Fish Audio",
        subtitle = "The voice. Turns Blizi's replies into speech.",
        badge = {
            when {
                state.hasFishKey && state.fishKeyWarning != null ->
                    StatusBadge("Check saved key", active = false)
                state.hasFishKey -> StatusBadge("Key saved", active = true)
                else -> StatusBadge("Not set", active = false)
            }
        },
    ) {
        SecretField(
            value = state.fishKeyInput,
            onValueChange = onKeyChange,
            label = "Fish Audio API key",
            supporting = if (state.hasFishKey) {
                "A key is saved. Enter a new Fish Audio key to replace it."
            } else {
                "Paste your Fish Audio API key. It starts with sk-fish-."
            },
        )
        if (state.hasFishKey && state.fishKeyWarning != null) {
            Text(
                text = "Saved key problem: ${state.fishKeyWarning}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        OutlinedTextField(
            value = state.voiceIdInput,
            onValueChange = onVoiceIdChange,
            label = { Text("Voice model ID") },
            supportingText = {
                Text(
                    when {
                        state.hasVoiceId && state.voiceIdInput.trim() == state.savedVoiceId ->
                            "Saved. Fish Audio voice model used for spoken replies."
                        state.hasVoiceId ->
                            "Saved. Clearing this field and saving removes the voice model ID."
                        else ->
                            "The Fish Audio voice model ID for Blizi's voice."
                    },
                )
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        ActionRow(
            saveLabel = "Save",
            saveEnabled = true,
            onSave = onSave,
            testEnabled = !running,
            onTest = onTest,
        )
        if (state.hasFishKey) {
            TextButton(onClick = onClear, enabled = !running) {
                Text("Remove saved key", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        TestResult(state.fishTest, "Fish Audio")
    }
}

@Composable
private fun AddressCard(
    state: SettingsUiState,
    onAddressChange: (String) -> Unit,
    onSaveAddress: () -> Unit,
) {
    SettingsCard(
        title = "Personality",
        subtitle = "How Blizi addresses you.",
    ) {
        OutlinedTextField(
            value = state.addressInput,
            onValueChange = onAddressChange,
            label = { Text("Form of address") },
            placeholder = { Text(SettingsRepository.DEFAULT_ADDRESS) },
            supportingText = { Text("Blizi addresses you as \"${state.savedAddress}\". Default is \"Sir\".") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = onSaveAddress,
            enabled = state.addressInput.trim() != state.savedAddress,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text("Save")
        }
    }
}

@Composable
private fun AboutCard() {
    SettingsCard(
        title = "${BliziInfo.NAME} ${BliziInfo.VERSION} · Phase ${BliziInfo.PHASE}",
        subtitle = "Photo-orb interface with six animated states, text chat with the NVIDIA brain, " +
            "voice replies, and phone tools through Android Accessibility when enabled.",
    ) {}
}

@Composable
private fun ToolsCard(
    tools: List<ToolUiItem>,
    onPermissionChange: (String, ToolPermission) -> Unit,
) {
    SettingsCard(
        title = "Tools",
        subtitle = "Set each tool to OFF (disabled), ASK (confirm before each run), or AUTO (run automatically).",
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            tools.forEachIndexed { index, tool ->
                ToolRow(tool = tool, onPermissionChange = onPermissionChange)
                if (index < tools.lastIndex) {
                    Spacer(modifier = Modifier.fillMaxWidth().height(4.dp))
                }
            }
        }
    }
}

@Composable
private fun ToolRow(
    tool: ToolUiItem,
    onPermissionChange: (String, ToolPermission) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 8.dp),
        ) {
            Text(
                text = tool.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Text(
                text = tool.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
        PermissionSelector(
            value = tool.permission,
            onChange = { onPermissionChange(tool.name, it) },
        )
    }
}

@Composable
private fun PermissionSelector(
    value: ToolPermission,
    onChange: (ToolPermission) -> Unit,
) {
    Row(
        modifier = Modifier.width(150.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolPermissionSegment(
            value = ToolPermission.OFF,
            selected = value == ToolPermission.OFF,
            label = "Off",
            onClick = { onChange(ToolPermission.OFF) },
        )
        ToolPermissionSegment(
            value = ToolPermission.ASK,
            selected = value == ToolPermission.ASK,
            label = "Ask",
            onClick = { onChange(ToolPermission.ASK) },
        )
        ToolPermissionSegment(
            value = ToolPermission.AUTO,
            selected = value == ToolPermission.AUTO,
            label = "Auto",
            onClick = { onChange(ToolPermission.AUTO) },
        )
    }
}

@Composable
private fun ToolPermissionSegment(
    value: ToolPermission,
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        enabled = true,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primary else Color.Unspecified,
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    ) {
        Text(text = label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun SettingsCard(
    title: String,
    subtitle: String,
    badge: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                badge()
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            content()
        }
    }
}

@Composable
private fun SecretField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    supporting: String,
) {
    var visible by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        supportingText = { Text(supporting) },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        trailingIcon = {
            TextButton(onClick = { visible = !visible }) {
                Text(if (visible) "Hide" else "Show")
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ActionRow(
    saveLabel: String,
    saveEnabled: Boolean,
    onSave: () -> Unit,
    testEnabled: Boolean,
    onTest: () -> Unit,
) {
    val padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Button(
            onClick = onSave,
            enabled = saveEnabled,
            contentPadding = padding,
            modifier = Modifier.weight(1f),
        ) {
            Text(saveLabel, maxLines = 1)
        }
        OutlinedButton(
            onClick = onTest,
            enabled = testEnabled,
            contentPadding = padding,
            modifier = Modifier.weight(1f),
        ) {
            Text("Test connection", maxLines = 1)
        }
    }
}

@Composable
private fun TestResult(test: TestState, serviceName: String) {
    when (test) {
        TestState.Idle -> Unit
        TestState.Running -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Contacting $serviceName…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is TestState.Done -> when (val result = test.result) {
            is ConnectionResult.Success -> Text(
                text = result.detail,
                style = MaterialTheme.typography.bodyMedium,
                color = BliziPalette.Success,
            )
            is ConnectionResult.Failure -> Text(
                text = result.reason,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
