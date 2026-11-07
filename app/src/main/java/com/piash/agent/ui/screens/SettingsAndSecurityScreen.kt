package com.piash.agent.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.piash.agent.BuildConfig
import com.piash.agent.data.local.AgentSettingsState
import com.piash.agent.data.local.AuditLogEntity
import com.piash.agent.data.local.ConversationEntity
import com.piash.agent.data.local.MemoryEntryEntity
import com.piash.agent.domain.model.ModelCatalog
import com.piash.agent.domain.model.PermissionPolicy
import com.piash.agent.domain.model.ProviderType
import com.piash.agent.ui.PiashAgentViewModel
import com.piash.agent.ui.theme.AccentPreset
import com.piash.agent.ui.theme.AmberAccent
import com.piash.agent.ui.theme.CyanAccent
import com.piash.agent.ui.theme.EmeraldAccent
import com.piash.agent.ui.theme.ErrorRed
import com.piash.agent.ui.theme.JetBrainsMonoFontFamily
import com.piash.agent.ui.theme.VioletAccent

@Composable
fun SettingsAndSecurityScreen(
    viewModel: PiashAgentViewModel,
    settings: AgentSettingsState,
    memories: List<MemoryEntryEntity>,
    auditLogs: List<AuditLogEntity>,
    conversations: List<ConversationEntity>,
    modifier: Modifier = Modifier
) {
    var selectedSubTab by remember { mutableIntStateOf(0) }
    // 0 = AI Providers, 1 = Security & Permissions, 2 = Memory System, 3 = Theme & Telemetry

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) viewModel.exportBackupToUri(uri)
    }
    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importBackupFromUri(uri)
    }

    Column(modifier = modifier.fillMaxSize()) {
        ScrollableTabRow(
            selectedTabIndex = selectedSubTab,
            edgePadding = 12.dp,
            containerColor = Color(0xFF08080C)
        ) {
            listOf("AI Providers", "Permissions & Audit", "3-Level Memory", "Theme & Costs").forEachIndexed { idx, label ->
                Tab(
                    selected = selectedSubTab == idx,
                    onClick = { selectedSubTab = idx },
                    text = { Text(label) }
                )
            }
        }

        when (selectedSubTab) {
            0 -> {
                // Modular AI Providers & Android Keystore Credential Vault
                LazyColumn(
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    item {
                        Surface(
                            color = Color(0xFF0C1218),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "Android Keystore Encrypted Credential Vault",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = CyanAccent
                                )
                                Text(
                                    text = "API keys are encrypted with AES-256-GCM inside Android Keystore. Secrets are never logged or exported in project backups.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    items(ProviderType.entries) { provider ->
                        var apiKeyInput by remember { mutableStateOf("") }
                        var manualModelInput by remember(provider) { mutableStateOf("") }
                        var endpointInput by remember(provider) {
                            mutableStateOf(viewModel.keyVault.getEndpointUrl(provider))
                        }
                        val hasKey = viewModel.keyVault.hasApiKey(provider)
                        val masked = remember(provider, apiKeyInput) {
                            if (provider == ProviderType.GOOGLE_GEMINI) {
                                if (hasKey) {
                                    "Configured in this build (Firebase AI Logic)"
                                } else {
                                    "Not configured in this build — use “Google Gemini (API Key)” or another provider below"
                                }
                            } else {
                                viewModel.keyVault.maskKey(viewModel.keyVault.getApiKey(provider))
                            }
                        }

                        Surface(
                            color = Color(0xFF101016),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Key, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Column {
                                            Text(provider.displayName, style = MaterialTheme.typography.titleMedium)
                                            Text(
                                                text = "Key Status: $masked",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (hasKey) EmeraldAccent else AmberAccent
                                            )
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { viewModel.testProviderConnection(provider) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.testTag("test_provider_${provider.name.lowercase()}")
                                    ) {
                                        Text("Test Connection", style = MaterialTheme.typography.labelSmall)
                                    }
                                }

                                if (provider != ProviderType.GOOGLE_GEMINI) {
                                    OutlinedTextField(
                                        value = endpointInput,
                                        onValueChange = { endpointInput = it },
                                        label = { Text("Base Endpoint URL") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    if (provider.requiresApiKey) {
                                        OutlinedTextField(
                                            value = apiKeyInput,
                                            onValueChange = { apiKeyInput = it },
                                            label = { Text("API Key (stored in Android Keystore)") },
                                            visualTransformation = PasswordVisualTransformation(),
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            viewModel.saveProviderCredentials(provider, apiKeyInput, endpointInput)
                                            apiKeyInput = ""
                                        },
                                        modifier = Modifier.align(Alignment.End)
                                    ) {
                                        Text("Save to Keystore")
                                    }

                                    // Models for this provider: catalog entries plus
                                    // ids fetched from the endpoint or typed in by
                                    // hand. The list is suggestions — any typed id
                                    // can be selected and is what Chat, the agent
                                    // roles and Test Connection actually use.
                                    val providerModelIds = (
                                        ModelCatalog.models.filter { it.provider == provider }.map { it.id } +
                                            (settings.providerCustomModels[provider] ?: emptyList())
                                        ).distinct()
                                    val chosenForProvider = (
                                        listOf(settings.selectedModelId) + settings.agentModels.values
                                        ).firstOrNull { ModelCatalog.providerOf(it) == provider }

                                    Spacer(Modifier.height(4.dp))
                                    Text("Models", style = MaterialTheme.typography.labelMedium, color = CyanAccent)
                                    Text(
                                        text = "Chosen for this provider: ${chosenForProvider ?: "none yet"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (providerModelIds.isNotEmpty()) {
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            items(providerModelIds, key = { it }) { mid ->
                                                FilterChip(
                                                    selected = mid == chosenForProvider,
                                                    onClick = { viewModel.selectModel(mid) },
                                                    label = {
                                                        Text(
                                                            mid,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            maxLines = 1
                                                        )
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    OutlinedTextField(
                                        value = manualModelInput,
                                        onValueChange = { manualModelInput = it },
                                        label = { Text("Model ID — type any model this endpoint serves") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = {
                                                viewModel.useCustomModel(provider, manualModelInput)
                                                manualModelInput = ""
                                            }
                                        ) {
                                            Text("Use typed model", style = MaterialTheme.typography.labelSmall)
                                        }
                                        if (viewModel.providerGateway.supportsModelFetch(provider)) {
                                            OutlinedButton(
                                                onClick = { viewModel.fetchProviderModels(provider) },
                                                modifier = Modifier.testTag("fetch_models_${provider.name.lowercase()}")
                                            ) {
                                                Text("Fetch models", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                    Text(
                                        text = "“Fetch models” reads the endpoint's live model list. “Use typed model” saves the typed ID and selects it — Chat, agent roles and Test Connection will use exactly that ID.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    item {
                        // Git Integration — real Git (JGit) identity + HTTPS token
                        var gitNameInput by remember(settings.gitAuthorName) { mutableStateOf(settings.gitAuthorName) }
                        var gitEmailInput by remember(settings.gitAuthorEmail) { mutableStateOf(settings.gitAuthorEmail) }
                        var gitTokenInput by remember { mutableStateOf("") }
                        val gitTokenMasked = viewModel.keyVault.maskKey(viewModel.keyVault.getGitToken())

                        Surface(
                            color = Color(0xFF101016),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("Git Integration (Real Git)", style = MaterialTheme.typography.titleMedium, color = CyanAccent)
                                Text(
                                    text = "Token Status: $gitTokenMasked",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (viewModel.keyVault.hasGitToken()) EmeraldAccent else AmberAccent
                                )
                                OutlinedTextField(
                                    value = gitNameInput,
                                    onValueChange = { gitNameInput = it },
                                    label = { Text("Commit Author Name") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = gitEmailInput,
                                    onValueChange = { gitEmailInput = it },
                                    label = { Text("Commit Author Email") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = gitTokenInput,
                                    onValueChange = { gitTokenInput = it },
                                    label = { Text("Git HTTPS Token (GitHub PAT — for push/pull)") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = "Used as author/committer for git_commit and as the credential for git_push / git_pull against HTTPS remotes only. The token is encrypted in the Keystore vault and is never exported in backups.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = {
                                        viewModel.saveGitSettings(gitNameInput, gitEmailInput, gitTokenInput)
                                        gitTokenInput = ""
                                    },
                                    modifier = Modifier.align(Alignment.End)
                                ) {
                                    Text("Save Git Settings")
                                }
                            }
                        }
                    }

                    item {
                        // Web Search Providers — optional keys; keyless DuckDuckGo otherwise
                        var tavilyInput by remember { mutableStateOf("") }
                        var braveInput by remember { mutableStateOf("") }
                        val tavilyMasked = viewModel.keyVault.maskKey(
                            viewModel.keyVault.getSearchApiKey(com.piash.agent.security.SecureKeyVault.SEARCH_SERVICE_TAVILY)
                        )
                        val braveMasked = viewModel.keyVault.maskKey(
                            viewModel.keyVault.getSearchApiKey(com.piash.agent.security.SecureKeyVault.SEARCH_SERVICE_BRAVE)
                        )

                        Surface(
                            color = Color(0xFF101016),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("Web Search Providers (Optional)", style = MaterialTheme.typography.titleMedium, color = CyanAccent)
                                Text(
                                    text = "Tavily: $tavilyMasked • Brave: $braveMasked",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedTextField(
                                    value = tavilyInput,
                                    onValueChange = { tavilyInput = it },
                                    label = { Text("Tavily API Key (optional)") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = braveInput,
                                    onValueChange = { braveInput = it },
                                    label = { Text("Brave Search API Key (optional)") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = "When a key is saved, web_search and docs_lookup use that API. With no keys, search uses the keyless DuckDuckGo HTML endpoint, which may rate-limit.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = {
                                        viewModel.saveSearchApiKeys(tavilyInput, braveInput)
                                        tavilyInput = ""
                                        braveInput = ""
                                    },
                                    modifier = Modifier.align(Alignment.End)
                                ) {
                                    Text("Save Search Keys")
                                }
                            }
                        }
                    }
                }
            }

            1 -> {
                // Per-Tool Permission Controls & Live Security Audit Log
                LazyColumn(
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    item {
                        Text("Per-Tool Permission Policies", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Control whether each tool runs automatically, prompts for confirmation, or is blocked.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    items(viewModel.toolRegistry.schemas, key = { it.name }) { schema ->
                        val activePolicy = viewModel.toolRegistry.getEffectivePolicy(schema.name, settings.toolPolicies)
                        Surface(
                            color = Color(0xFF101016),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(schema.name, style = MaterialTheme.typography.titleSmall, color = Color.White)
                                    Text(schema.category.label, style = MaterialTheme.typography.labelSmall, color = CyanAccent)
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(top = 6.dp)
                                ) {
                                    PermissionPolicy.entries.forEach { policy ->
                                        FilterChip(
                                            selected = activePolicy == policy,
                                            onClick = { viewModel.setToolPermissionPolicy(schema.name, policy) },
                                            label = { Text(policy.label, style = MaterialTheme.typography.labelSmall) }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Spacer(Modifier.height(10.dp))
                        Text("Security & Tool Execution Audit Log (${auditLogs.size})", style = MaterialTheme.typography.titleMedium)
                    }

                    items(auditLogs.take(25), key = { it.id }) { log ->
                        Surface(
                            color = Color(0xFF09090D),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "${log.toolName} (${log.agentRole})",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = CyanAccent
                                    )
                                    Text(
                                        text = "${log.decision} • ${log.durationMs}ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (log.decision == "FAILED" || log.decision == "USER_DENIED") ErrorRed else EmeraldAccent
                                    )
                                }
                                Text(
                                    text = log.resultSummary,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            2 -> {
                // 3-Level Memory System (Conversation, Project, User Preferences)
                var newLevel by remember { mutableStateOf("PROJECT") }
                var newKey by remember { mutableStateOf("") }
                var newValue by remember { mutableStateOf("") }

                LazyColumn(
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    item {
                        Surface(
                            color = Color(0xFF101016),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Memory, contentDescription = null, tint = VioletAccent)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Add Memory Entry", style = MaterialTheme.typography.titleMedium)
                                    }
                                    OutlinedButton(onClick = { viewModel.clearAllMemories() }) {
                                        Text("Clear All", color = ErrorRed, style = MaterialTheme.typography.labelSmall)
                                    }
                                }

                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf("CONVERSATION", "PROJECT", "USER_PREFERENCE").forEach { lvl ->
                                        FilterChip(
                                            selected = newLevel == lvl,
                                            onClick = { newLevel = lvl },
                                            label = { Text(lvl, style = MaterialTheme.typography.labelSmall) }
                                        )
                                    }
                                }

                                OutlinedTextField(
                                    value = newKey,
                                    onValueChange = { newKey = it },
                                    label = { Text("Memory Key (e.g. coding.convention)") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("memory_key_input")
                                )
                                OutlinedTextField(
                                    value = newValue,
                                    onValueChange = { newValue = it },
                                    label = { Text("Memory Value / Instruction") },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("memory_value_input")
                                )
                                Button(
                                    onClick = {
                                        viewModel.saveMemoryEntry(newLevel, newKey, newValue)
                                        newKey = ""
                                        newValue = ""
                                    },
                                    modifier = Modifier
                                        .align(Alignment.End)
                                        .testTag("save_memory_button")
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Save Memory")
                                }
                            }
                        }
                    }

                    items(memories, key = { it.id }) { mem ->
                        Surface(
                            color = Color(0xFF0C0C12),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.padding(12.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            color = VioletAccent.copy(alpha = 0.2f),
                                            shape = RoundedCornerShape(4.dp)
                                        ) {
                                            Text(
                                                text = mem.level,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = VioletAccent,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = mem.memoryKey,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = CyanAccent
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = mem.memoryValue,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White
                                    )
                                }
                                IconButton(onClick = { viewModel.deleteMemoryEntry(mem.id) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete memory", tint = ErrorRed)
                                }
                            }
                        }
                    }
                }
            }

            3 -> {
                // Theme Customizer, Agent Limits, Usage Costs & Backup
                val totalTokensAll = conversations.sumOf { it.totalTokens }
                val totalCostAll = conversations.sumOf { it.estimatedCostUsd }

                LazyColumn(
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    item {
                        Surface(
                            color = Color(0xFF101016),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Palette, contentDescription = null, tint = CyanAccent)
                                    Spacer(Modifier.width(8.dp))
                                    Text("AMOLED Theme & Accent Customization", style = MaterialTheme.typography.titleMedium)
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Dark Theme (Disable for Light Mode)", style = MaterialTheme.typography.bodyMedium)
                                    Switch(
                                        checked = settings.darkTheme,
                                        onCheckedChange = {
                                            viewModel.updateThemeSettings(it, settings.amoledMode, settings.accentPreset)
                                        },
                                        modifier = Modifier.testTag("dark_theme_switch")
                                    )
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Pure AMOLED Black (#000000)", style = MaterialTheme.typography.bodyMedium)
                                    Switch(
                                        checked = settings.amoledMode,
                                        onCheckedChange = {
                                            viewModel.updateThemeSettings(settings.darkTheme, it, settings.accentPreset)
                                        }
                                    )
                                }

                                Text("Accent Color Preset:", style = MaterialTheme.typography.labelMedium)
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    AccentPreset.entries.forEach { preset ->
                                        val isSelected = settings.accentPreset == preset
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(preset.primary)
                                                .clickable {
                                                    viewModel.updateThemeSettings(
                                                        settings.darkTheme,
                                                        settings.amoledMode,
                                                        preset
                                                    )
                                                }
                                        ) {
                                            if (isSelected) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(14.dp)
                                                        .clip(CircleShape)
                                                        .background(Color.Black)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Usage & Token Cost Telemetry
                    item {
                        Surface(
                            color = Color(0xFF101016),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text("Usage, Token Telemetry & Backup", style = MaterialTheme.typography.titleMedium)
                                Text("Total Conversations: ${conversations.size}", style = MaterialTheme.typography.bodySmall)
                                Text("Cumulative Tokens Processed: $totalTokensAll tokens", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    text = "Cumulative Estimated Cost: $${"%.5f".format(totalCostAll)} USD",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = EmeraldAccent,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Backup (.zip) includes conversations, messages, skills, project metadata and settings. API keys are never exported — re-enter them after restoring on a new install.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { exportBackupLauncher.launch("piashagent-backup.zip") },
                                        modifier = Modifier.testTag("export_backup_button")
                                    ) {
                                        Text("Export Backup")
                                    }
                                    OutlinedButton(
                                        onClick = { importBackupLauncher.launch(arrayOf("application/zip")) },
                                        modifier = Modifier.testTag("import_backup_button")
                                    ) {
                                        Text("Import Backup")
                                    }
                                }
                            }
                        }
                    }

                    // About PiashAgent Card
                    item {
                        Surface(
                            color = Color(0xFF0A0A0F),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Security, contentDescription = null, tint = EmeraldAccent)
                                    Spacer(Modifier.width(8.dp))
                                    Text("About PiashAgent v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
                                }
                                Text(
                                    text = "Tagline: Your Personal AI Development Agent",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CyanAccent
                                )
                                Text(
                                    text = "Architecture: Pure Native Android (Kotlin + Jetpack Compose + Room + DataStore + Android Keystore + SAF + Firebase AI Logic). Strictly zero Termux, zero Proot, zero Chroot, zero Root dependencies.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
