package com.mochyy.mochymusic.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.navigation.NavController
import com.mochyy.mochymusic.LocalPlayerAwareWindowInsets
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ai.AiConnectionTestResult
import com.mochyy.mochymusic.ai.AiKeyStore
import com.mochyy.mochymusic.ai.AiProvider
import com.mochyy.mochymusic.ai.AiUserConfig
import com.mochyy.mochymusic.ai.UnifiedAiClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AiApiKeysViewModel @Inject constructor(
    private val keyStore: AiKeyStore,
    private val aiClient: UnifiedAiClient,
) : ViewModel() {
    val config: StateFlow<AiUserConfig> = keyStore.config

    fun save(
        provider: AiProvider,
        apiKey: String,
        model: String,
        customBaseUrl: String,
        useBackendProxy: Boolean,
        backendProxyUrl: String,
    ) {
        keyStore.saveConfig(
            provider = provider,
            apiKey = apiKey,
            model = model,
            customBaseUrl = customBaseUrl,
            useBackendProxy = useBackendProxy,
            backendProxyUrl = backendProxyUrl,
        )
    }

    fun clearKey() {
        keyStore.clearKey()
    }

    suspend fun testConnection(candidate: AiUserConfig): AiConnectionTestResult =
        aiClient.testConnection(candidate)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AiApiKeysSettingsScreen(
    navController: NavController,
    viewModel: AiApiKeysViewModel = hiltViewModel(),
) {
    val savedConfig by viewModel.config.collectAsState()
    val scope = rememberCoroutineScope()

    var selectedProvider by remember(savedConfig.provider) { mutableStateOf(savedConfig.provider) }
    var apiKeyInput by remember(savedConfig.apiKey) { mutableStateOf(savedConfig.apiKey) }
    var modelInput by remember(savedConfig.model) { mutableStateOf(savedConfig.model) }
    var customBaseUrlInput by remember(savedConfig.customBaseUrl) { mutableStateOf(savedConfig.customBaseUrl) }
    var useBackendProxy by remember(savedConfig.useBackendProxy) { mutableStateOf(savedConfig.useBackendProxy) }
    var backendProxyUrlInput by remember(savedConfig.backendProxyUrl) { mutableStateOf(savedConfig.backendProxyUrl) }

    var showApiKey by remember { mutableStateOf(false) }
    var providerDropdownExpanded by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<AiConnectionTestResult?>(null) }

    fun currentDraftConfig(): AiUserConfig = AiUserConfig(
        provider = selectedProvider,
        apiKey = apiKeyInput.trim(),
        model = modelInput.trim().ifBlank { selectedProvider.defaultModel },
        customBaseUrl = customBaseUrlInput.trim(),
        useBackendProxy = useBackendProxy,
        backendProxyUrl = backendProxyUrlInput.trim(),
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AI & API Keys", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(
                        onClick = { navController.navigateUp() },
                        modifier = Modifier.testTag("ai_keys_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .windowInsetsPadding(LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Bottom))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Security & BYOK Status Card
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (savedConfig.hasKey) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    Icon(
                        painter = painterResource(if (savedConfig.hasKey) R.drawable.lock else R.drawable.key),
                        contentDescription = null,
                        tint = if (savedConfig.hasKey) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (savedConfig.hasKey) {
                                "BYOK Active · ${savedConfig.provider.displayName}"
                            } else {
                                "Bring Your Own API Key (BYOK)"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = if (savedConfig.hasKey) {
                                "Key saved securely on this device (${savedConfig.maskedKey()}) using Android Keystore encryption."
                            } else {
                                "ASL Beats does not use a shared API key. Enter your own key from any supported AI provider to enable AI DJ, AI Playlists, Song Insights, and AI Mastering. Music streaming and local playback work without a key."
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            // Optional BYOK AI Smart Picks toggle (uses user's configured key with song titles/artists only)
            val (aiSmartPicksEnabled, onAiSmartPicksEnabledChange) = com.mochyy.mochymusic.utils.rememberPreference(
                com.mochyy.mochymusic.constants.AiSmartPicksEnabledKey,
                defaultValue = false,
            )
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = androidx.compose.ui.res.stringResource(R.string.settings_ai_smart_picks),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = androidx.compose.ui.res.stringResource(R.string.settings_ai_smart_picks_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = aiSmartPicksEnabled && savedConfig.hasKey,
                        onCheckedChange = { onAiSmartPicksEnabledChange(it) },
                        enabled = savedConfig.hasKey,
                        modifier = Modifier.testTag("ai_smart_picks_switch"),
                    )
                }
            }

            // Provider Selector Dropdown
            ExposedDropdownMenuBox(
                expanded = providerDropdownExpanded,
                onExpandedChange = { providerDropdownExpanded = !providerDropdownExpanded },
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = selectedProvider.displayName,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("AI Provider") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = providerDropdownExpanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                        .testTag("ai_provider_selector"),
                )
                ExposedDropdownMenu(
                    expanded = providerDropdownExpanded,
                    onDismissRequest = { providerDropdownExpanded = false },
                ) {
                    AiProvider.entries.forEach { provider ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(provider.displayName, fontWeight = FontWeight.Medium)
                                    Text(
                                        text = if (provider.requiresCustomBaseUrl) "Custom endpoint URL + model" else provider.defaultModel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            onClick = {
                                selectedProvider = provider
                                modelInput = provider.defaultModel
                                if (!provider.requiresCustomBaseUrl) {
                                    customBaseUrlInput = ""
                                }
                                statusBanner = null
                                providerDropdownExpanded = false
                            },
                            modifier = Modifier.testTag("ai_provider_option_${provider.id}"),
                        )
                    }
                }
            }

            // Masked API Key Field with Show/Hide Toggle
            OutlinedTextField(
                value = apiKeyInput,
                onValueChange = {
                    apiKeyInput = it
                    statusBanner = null
                },
                label = { Text("${selectedProvider.displayName} API Key") },
                placeholder = { Text(selectedProvider.keyHint) },
                singleLine = true,
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    TextButton(
                        onClick = { showApiKey = !showApiKey },
                        modifier = Modifier.testTag("ai_key_visibility_toggle"),
                    ) {
                        Text(if (showApiKey) "Hide" else "Show")
                    }
                },
                supportingText = {
                    Text("Encrypted on-device via Android Keystore. Never logged or shared.")
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_api_key_input"),
            )

            // Model Input + Quick Suggestion Chips
            OutlinedTextField(
                value = modelInput,
                onValueChange = {
                    modelInput = it
                    statusBanner = null
                },
                label = { Text("Model Name") },
                placeholder = { Text(selectedProvider.defaultModel) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_model_input"),
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                selectedProvider.suggestedModels.forEach { suggested ->
                    FilterChip(
                        selected = modelInput.trim() == suggested,
                        onClick = { modelInput = suggested },
                        label = { Text(suggested) },
                    )
                }
            }

            // Custom Base URL (required for Custom OpenAI-Compatible, optional override for others)
            OutlinedTextField(
                value = customBaseUrlInput,
                onValueChange = {
                    customBaseUrlInput = it
                    statusBanner = null
                },
                label = {
                    Text(
                        if (selectedProvider.requiresCustomBaseUrl) {
                            "Custom Base URL (Required, HTTPS)"
                        } else {
                            "Custom Base URL (Optional override)"
                        },
                    )
                },
                placeholder = {
                    Text(
                        selectedProvider.defaultBaseUrl.ifBlank { "https://your-endpoint.example.com/v1" },
                    )
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_custom_base_url_input"),
            )

            // Optional Backend Proxy Routing
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Route via ASL Beats Backend Proxy",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Optional: sends your provider & key per request over HTTPS headers without storing keys on the server.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = useBackendProxy,
                            onCheckedChange = { useBackendProxy = it },
                            modifier = Modifier.testTag("ai_proxy_toggle"),
                        )
                    }
                    if (useBackendProxy) {
                        OutlinedTextField(
                            value = backendProxyUrlInput,
                            onValueChange = { backendProxyUrlInput = it },
                            label = { Text("Backend Proxy Base URL (HTTPS)") },
                            placeholder = { Text("https://your-asl-backend.example.com") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ai_proxy_url_input"),
                        )
                    }
                }
            }

            // Connection Test / Save Feedback Banner
            statusBanner?.let { result ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (result.success) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.errorContainer
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_status_banner"),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(14.dp),
                    ) {
                        Icon(
                            imageVector = if (result.success) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = if (result.success) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                        )
                        Text(
                            text = result.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (result.success) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                        )
                    }
                }
            }

            // Action Buttons: Save, Test Connection, Clear Key
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Button(
                    onClick = {
                        val draft = currentDraftConfig()
                        if (draft.apiKey.isBlank()) {
                            statusBanner = AiConnectionTestResult(false, "Please enter your API key before saving.")
                            return@Button
                        }
                        if (draft.provider.requiresCustomBaseUrl && draft.customBaseUrl.isBlank()) {
                            statusBanner = AiConnectionTestResult(false, "Custom Base URL is required for Custom OpenAI-Compatible providers.")
                            return@Button
                        }
                        viewModel.save(
                            provider = draft.provider,
                            apiKey = draft.apiKey,
                            model = draft.model,
                            customBaseUrl = draft.customBaseUrl,
                            useBackendProxy = draft.useBackendProxy,
                            backendProxyUrl = draft.backendProxyUrl,
                        )
                        statusBanner = AiConnectionTestResult(
                            true,
                            "Saved securely for ${draft.provider.displayName} (${draft.resolvedModel()}).",
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("ai_save_key_button"),
                ) {
                    Text("Save")
                }

                OutlinedButton(
                    enabled = !isTesting,
                    onClick = {
                        val draft = currentDraftConfig()
                        isTesting = true
                        statusBanner = null
                        scope.launch {
                            statusBanner = viewModel.testConnection(draft)
                            isTesting = false
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("ai_test_connection_button"),
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (isTesting) "Testing..." else "Test Connection")
                }
            }

            if (savedConfig.hasKey || apiKeyInput.isNotBlank()) {
                OutlinedButton(
                    onClick = {
                        viewModel.clearKey()
                        apiKeyInput = ""
                        statusBanner = AiConnectionTestResult(
                            true,
                            "API key cleared from this device. Music streaming and local playback remain fully available.",
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_clear_key_button"),
                ) {
                    Icon(painterResource(R.drawable.delete), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Clear Key")
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}
