package com.solis.sns.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.solis.sns.data.DataCategory
import com.solis.sns.data.local.entity.ModelCapability
import com.solis.sns.data.export.ImportMode
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.settings.SettingCategory
import com.solis.sns.domain.settings.SettingDanger
import com.solis.sns.domain.settings.SettingDescriptor
import com.solis.sns.domain.settings.SettingType
import com.solis.sns.domain.settings.SettingValue
import com.solis.sns.domain.settings.SettingsRegistry
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.SolisSectionCard
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.ui.theme.LocalSolisUiTokens

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SolisViewModel,
    onBack: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenModelRouting: () -> Unit,
    onOpenEcosystem: () -> Unit,
    onOpenMcp: () -> Unit,
    onOpenAlgorithmInsight: () -> Unit,
    onOpenApiCostAnalytics: () -> Unit,
    onOpenModeration: () -> Unit,
    onOpenTerms: () -> Unit,
    onOpenSettingsChat: () -> Unit,
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val models by viewModel.models.collectAsState()
    val isRunningCycle by viewModel.isRunningCycle.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingImportEncrypted by remember { mutableStateOf(false) }
    var importPassword by remember { mutableStateOf("") }
    var showExportDialog by remember { mutableStateOf(false) }
    // Held only until the document picker returns; never persisted.
    var pendingExportPassword by remember { mutableStateOf<String?>(null) }
    var pendingExportCategories by remember { mutableStateOf<Set<DataCategory>>(DataCategory.ALL) }
    var showResetDialog by remember { mutableStateOf(false) }

    val encryptedExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val password = pendingExportPassword
        pendingExportPassword = null
        if (uri != null && password != null) {
            viewModel.exportAllData(context, uri, password.toCharArray(), pendingExportCategories)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.checkImportEncrypted(context, uri) { encrypted ->
                pendingImportEncrypted = encrypted
                importPassword = ""
                pendingImportUri = uri
            }
        }
    }

    val aiCount = remember(accounts) { accounts.count { !it.isHumanOwner && !it.isExternalAgent } }

    // Report-review model picker (moderation section). Eligible models are
    // enabled text models on enabled, keyed, non-circuit-broken providers;
    // "unselected" falls back to the post-text-analysis role model.
    var reportModelMenuExpanded by remember { mutableStateOf(false) }
    val providerById = remember(providers) { providers.associateBy { it.id } }
    val reportReviewModels = remember(models, providers) {
        val activeProviderIds = providers
            .filter { it.isEnabled && it.circuitBrokenReason == null && it.encryptedApiKey.isNotBlank() }
            .map { it.id }
            .toSet()
        models.filter {
            it.providerId in activeProviderIds && it.isEnabled &&
                it.modelCapability == ModelCapability.TEXT_VISION
        }
    }
    val selectedReportReviewModel =
        reportReviewModels.firstOrNull { it.id == settings.reportReviewModelConfigId }
    var moderationFallbackMenuExpanded by remember { mutableStateOf(false) }
    val moderationFallbackModels = remember(models, providers) {
        val activeProviderIds = providers
            .filter { it.isEnabled && it.circuitBrokenReason == null && it.encryptedApiKey.isNotBlank() }
            .map { it.id }
            .toSet()
        models.filter {
            it.providerId in activeProviderIds && it.isEnabled &&
                it.modelCapability == ModelCapability.MODERATION
        }
    }
    val selectedModerationFallbackModel =
        moderationFallbackModels.firstOrNull { it.id == settings.moderationFallbackModelConfigId }

    val filteredDescriptors = remember(searchQuery) { SettingsRegistry.filterSettings(searchQuery) }
    val filteredNavItems = remember(searchQuery) { SettingsRegistry.filterNavItems(searchQuery) }
    val dataKeywords = listOf("データ", "バックアップ", "エクスポート", "インポート", "初期化", "リセット", "backup", "export", "暗号化", "パスワード", "password")
    val dataQuery = searchQuery.trim().lowercase()
    val showDataSection = dataQuery.isBlank() || dataKeywords.any { dataQuery.contains(it) || it.contains(dataQuery) }
    val updateKeywords = listOf("更新", "アップデート", "バージョン", "github", "リリース", "apk", "update")
    val showUpdateSection = dataQuery.isBlank() || updateKeywords.any { dataQuery.contains(it) || it.contains(dataQuery) }
    val reportReviewKeywords = listOf("通報", "報告", "審査", "ai報告", "モデレーション", "report", "moderation")
    val showReportReviewSection = dataQuery.isBlank() ||
        reportReviewKeywords.any { dataQuery.contains(it) || it.contains(dataQuery) }

    val navCallback: (String) -> (() -> Unit) = { key ->
        when (key) {
            "providers" -> onOpenProviders
            "modelRouting" -> onOpenModelRouting
            "ecosystem" -> onOpenEcosystem
            "mcp" -> onOpenMcp
            "algorithm" -> onOpenAlgorithmInsight
            "apiCostAnalytics" -> onOpenApiCostAnalytics
            "moderation" -> onOpenModeration
            "terms" -> onOpenTerms
            else -> ({})
        }
    }

    val uiTokens = LocalSolisUiTokens.current

    Scaffold(
        topBar = {
            SolisTopAppBar(
                title = { Text("設定", fontWeight = uiTokens.topBarTitleWeight) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettingsChat) {
                        Icon(Icons.Filled.Chat, contentDescription = "設定アシスタント")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(if (uiTokens.refresh) 12.dp else 4.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        unfocusedBorderColor = Color.Transparent,
                    ),
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "クリア")
                            }
                        }
                    },
                    placeholder = { Text("設定を検索（名前・説明）") },
                )
                Surface(
                    shape = RoundedCornerShape(uiTokens.sectionCardCornerRadius),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenSettingsChat() },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Chat,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "設定アシスタントに相談する",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = "言葉で質問・設定提案・API費用の確認ができます",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                        )
                    }
                }
            }

            val anyShown = filteredDescriptors.isNotEmpty() || filteredNavItems.isNotEmpty() || showDataSection || showUpdateSection || showReportReviewSection
            if (!anyShown) {
                Text(
                    text = "「${searchQuery}」に一致する設定は見つかりませんでした。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }

            SettingCategory.entries.forEach { category ->
                val descriptors = filteredDescriptors.filter { it.category == category }
                val navItems = filteredNavItems.filter { it.category == category }
                val showDataHere = category == SettingCategory.DATA && showDataSection
                val showUpdateHere = category == SettingCategory.UPDATE && showUpdateSection
                val showReportReviewHere =
                    category == SettingCategory.MODERATION && showReportReviewSection
                if (descriptors.isEmpty() && navItems.isEmpty() && !showDataHere &&
                    !showUpdateHere && !showReportReviewHere
                ) return@forEach

                val sectionContent: @Composable () -> Unit = {
                    if (category == SettingCategory.SIMULATION) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Button(
                                onClick = { viewModel.runSimulationCycleNow() },
                                enabled = !isRunningCycle,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    if (isRunningCycle) {
                                        "AIサイクル実行中..."
                                    } else {
                                        "今すぐAIサイクル実行 (現在AI住人 $aiCount/${settings.maxAiResidents}人)"
                                    },
                                )
                            }
                        }
                    }


                    if (showReportReviewHere) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                "通報審査で使うモデル",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                "投稿通報（規約違反・AI報告）をAI審査するモデルです。" +
                                    "未選択の場合は投稿テキスト分析の役割モデルを使います。" +
                                    "遮断対象コンテンツはOpenAI系/Anthropic系へ送らず、" +
                                    "他プロバイダーへ迂回するか審査を保留します。" +
                                    "設定アシスタントからも変更できます。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Box(modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = { reportModelMenuExpanded = true },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        selectedReportReviewModel?.let { m ->
                                            val prov = providerById[m.providerId]?.displayName
                                                ?: m.providerId
                                            "${m.displayName} ($prov)"
                                        } ?: if (reportReviewModels.isEmpty()) {
                                            "利用可能なテキストモデルがありません"
                                        } else {
                                            "未選択（投稿分析モデルを使用）"
                                        },
                                    )
                                }
                                DropdownMenu(
                                    expanded = reportModelMenuExpanded,
                                    onDismissRequest = { reportModelMenuExpanded = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("未選択（投稿分析モデルを使用）") },
                                        onClick = {
                                            viewModel.selectReportReviewModel(null)
                                            reportModelMenuExpanded = false
                                        },
                                    )
                                    reportReviewModels.forEach { model ->
                                        val prov = providerById[model.providerId]?.displayName
                                            ?: model.providerId
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Text(model.displayName)
                                                    Text(
                                                        "$prov / ${model.modelId}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            },
                                            onClick = {
                                                viewModel.selectReportReviewModel(model.id)
                                                reportModelMenuExpanded = false
                                            },
                                        )
                                    }
                                }
                            }
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            Text(
                                "モデレーションのフォールバックモデル",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                "主のモデレーションAPIがHTTP 401/403（1-Strike停止）や通信失敗で使えないときに" +
                                    "切り替えるモデレーションモデルです。未選択の場合は他に有効な" +
                                    "モデレーションモデルがあれば自動でフォールバックします。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Box(modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = { moderationFallbackMenuExpanded = true },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        selectedModerationFallbackModel?.let { m ->
                                            val prov = providerById[m.providerId]?.displayName
                                                ?: m.providerId
                                            "${m.displayName} ($prov)"
                                        } ?: if (moderationFallbackModels.isEmpty()) {
                                            "利用可能なモデレーションモデルがありません"
                                        } else {
                                            "未選択（自動フォールバック）"
                                        },
                                    )
                                }
                                DropdownMenu(
                                    expanded = moderationFallbackMenuExpanded,
                                    onDismissRequest = { moderationFallbackMenuExpanded = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("未選択（自動フォールバック）") },
                                        onClick = {
                                            viewModel.selectModerationFallbackModel(null)
                                            moderationFallbackMenuExpanded = false
                                        },
                                    )
                                    moderationFallbackModels.forEach { model ->
                                        val prov = providerById[model.providerId]?.displayName
                                            ?: model.providerId
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Text(model.displayName)
                                                    Text(
                                                        "$prov / ${model.modelId}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            },
                                            onClick = {
                                                viewModel.selectModerationFallbackModel(model.id)
                                                moderationFallbackMenuExpanded = false
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (showUpdateHere) {
                        AppUpdateSection(viewModel = viewModel)
                    }

                    descriptors.forEachIndexed { idx, descriptor ->
                        if (idx > 0 && uiTokens.refresh) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                        SettingControlRow(
                            descriptor = descriptor,
                            settings = settings,
                            onApply = { value, confirmed ->
                                viewModel.applySettingValue(
                                    key = descriptor.key,
                                    value = value,
                                    confirmedDanger = confirmed,
                                )
                            },
                        )
                    }

                    navItems.forEachIndexed { idx, item ->
                        if ((idx > 0 || descriptors.isNotEmpty()) && uiTokens.refresh) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                        SettingsNavRow(
                            title = item.nameJa,
                            subtitle = item.descriptionJa,
                            showBottomDivider = !uiTokens.refresh,
                            onClick = navCallback(item.key),
                        )
                    }

                    if (showDataHere) {
                        DataSection(
                            onExport = { showExportDialog = true },
                            onImport = { importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                            onReset = { showResetDialog = true },
                        )
                    }
                }

                if (uiTokens.refresh) {
                    Column(
                        modifier = Modifier.padding(horizontal = uiTokens.timelineHorizontalMargin),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = category.labelJa,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                        SolisSectionCard(
                            contentPadding = PaddingValues(vertical = 6.dp),
                        ) {
                            sectionContent()
                        }
                    }
                } else {
                    HorizontalDivider()
                    Column(
                        modifier = Modifier.padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = category.labelJa,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                        sectionContent()
                    }
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }

    if (showExportDialog) {
        var exportPassword by remember { mutableStateOf("") }
        var exportPasswordConfirm by remember { mutableStateOf("") }
        var exportPasswordError by remember { mutableStateOf<String?>(null) }
        var exportCategories by remember { mutableStateOf<Set<DataCategory>>(DataCategory.ALL) }
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text("暗号化エクスポート") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "エクスポートはパスワード暗号化が必須です。含めるデータを選択してください。" +
                            "秘密情報を外すとAPIキー・MCP認証情報・リレーシークレットは含まれません。" +
                            "パスワードを忘れると復元できません。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    CategoryCheckboxList(
                        selected = exportCategories,
                        onSelectedChange = { exportCategories = it },
                    )
                    OutlinedTextField(
                        value = exportPassword,
                        onValueChange = {
                            exportPassword = it
                            exportPasswordError = null
                        },
                        label = { Text("暗号化パスワード（8文字以上）") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = exportPasswordConfirm,
                        onValueChange = {
                            exportPasswordConfirm = it
                            exportPasswordError = null
                        },
                        label = { Text("パスワード確認") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (exportPasswordError != null) {
                        Text(
                            exportPasswordError!!,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    when {
                        exportCategories.isEmpty() ->
                            exportPasswordError = "エクスポート対象を1つ以上選択してください"
                        exportPassword.length < 8 ->
                            exportPasswordError = "パスワードは8文字以上にしてください"
                        exportPassword != exportPasswordConfirm ->
                            exportPasswordError = "パスワードが一致しません"
                        else -> {
                            pendingExportPassword = exportPassword
                            pendingExportCategories = exportCategories
                            showExportDialog = false
                            encryptedExportLauncher.launch("solis_backup_encrypted.solisenc")
                        }
                    }
                }) { Text("暗号化エクスポート") }
            },
            dismissButton = {
                TextButton(onClick = { showExportDialog = false }) { Text("キャンセル") }
            },
        )
    }

    if (pendingImportUri != null) {
        val uri = pendingImportUri!!
        val importPasswordReady = !pendingImportEncrypted || importPassword.isNotEmpty()
        AlertDialog(
            onDismissRequest = {
                pendingImportUri = null
                importPassword = ""
            },
            title = { Text("インポート方式を選択") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("既存データをすべて置き換えるか、不足分のみ統合（マージ）するか選択してください。")
                    if (pendingImportEncrypted) {
                        Text(
                            "このファイルはパスワードで暗号化されています。APIキー・設定なども復元されます。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(
                            value = importPassword,
                            onValueChange = { importPassword = it },
                            label = { Text("パスワード") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.importAllData(
                            context,
                            uri,
                            ImportMode.MERGE,
                            if (pendingImportEncrypted) importPassword.toCharArray() else null,
                        )
                        pendingImportUri = null
                        importPassword = ""
                    },
                    enabled = importPasswordReady,
                ) { Text("統合 (MERGE)") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        pendingImportUri = null
                        importPassword = ""
                    }) { Text("キャンセル") }
                    OutlinedButton(
                        onClick = {
                            viewModel.importAllData(
                                context,
                                uri,
                                ImportMode.REPLACE_ALL,
                                if (pendingImportEncrypted) importPassword.toCharArray() else null,
                            )
                            pendingImportUri = null
                            importPassword = ""
                        },
                        enabled = importPasswordReady,
                    ) { Text("全置換") }
                }
            },
        )
    }

    if (showResetDialog) {
        var resetCategories by remember { mutableStateOf<Set<DataCategory>>(DataCategory.ALL) }
        val isFactoryReset = resetCategories.containsAll(DataCategory.ALL)
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text("データを初期化") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "消去するデータを選択してください。オーナーアカウントは全選択" +
                            "（完全初期化）のときだけ消えます。外部エージェントとMCP公開鍵・トークンは" +
                            "「秘密情報」を選択したときだけ消えます。この操作は取り消せません。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { resetCategories = DataCategory.ALL }) {
                            Text("全選択")
                        }
                        OutlinedButton(onClick = { resetCategories = DataCategory.SNS_RESET }) {
                            Text("SNSのみ")
                        }
                        OutlinedButton(onClick = { resetCategories = emptySet() }) {
                            Text("全解除")
                        }
                    }
                    CategoryCheckboxList(
                        selected = resetCategories,
                        onSelectedChange = { resetCategories = it },
                    )
                    if (isFactoryReset) {
                        Text(
                            "完全初期化：APIキー・MCP認証情報・全設定を含め、初回セットアップ画面に戻ります。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.resetSelectedData(resetCategories)
                        showResetDialog = false
                    },
                    enabled = resetCategories.isNotEmpty(),
                    colors = if (isFactoryReset) {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                ) { Text(if (isFactoryReset) "完全初期化" else "選択したデータを初期化") }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) { Text("キャンセル") }
            },
        )
    }
}

@Composable
private fun CategoryCheckboxList(
    selected: Set<DataCategory>,
    onSelectedChange: (Set<DataCategory>) -> Unit,
) {
    Column(
        modifier = Modifier
            .heightIn(max = 300.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        DataCategory.entries.forEach { category ->
            val checked = category in selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onSelectedChange(
                            if (checked) selected - category else selected + category,
                        )
                    }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = { on ->
                        onSelectedChange(
                            if (on) selected + category else selected - category,
                        )
                    },
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(category.labelJa, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        category.descriptionJa,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SettingControlRow(
    descriptor: SettingDescriptor,
    settings: SolisSettings,
    onApply: (SettingValue, Boolean) -> Unit,
) {
    var showNumberDialog by remember { mutableStateOf(false) }
    var numberInput by remember { mutableStateOf("") }
    var numberError by remember { mutableStateOf<String?>(null) }
    var pendingDangerValue by remember(descriptor.key) { mutableStateOf<SettingValue?>(null) }
    val requestApply: (SettingValue) -> Unit = { value ->
        if (descriptor.danger != SettingDanger.NORMAL) {
            pendingDangerValue = value
        } else {
            onApply(value, false)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = descriptor.nameJa,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    if (descriptor.danger != SettingDanger.NORMAL) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                            contentColor = MaterialTheme.colorScheme.error,
                        ) {
                            Text(
                                text = if (descriptor.danger == SettingDanger.DANGEROUS) "危険" else "要確認",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    text = descriptor.descriptionJa,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (descriptor.type == SettingType.BOOLEAN) {
                val checked = (descriptor.read(settings) as SettingValue.Bool).value
                Switch(
                    checked = checked,
                    onCheckedChange = { on -> requestApply(SettingValue.Bool(on)) },
                )
            }
        }

        when (descriptor.type) {
            SettingType.ENUM -> {
                val current = (descriptor.read(settings) as SettingValue.EnumVal).value
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    descriptor.options.forEach { option ->
                        FilterChip(
                            selected = current == option.value,
                            onClick = { requestApply(SettingValue.EnumVal(option.value)) },
                            label = { Text(option.labelJa, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
            }

            SettingType.INT, SettingType.DOUBLE -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = descriptor.format(settings),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    OutlinedButton(onClick = {
                        numberInput = when (val v = descriptor.read(settings)) {
                            is SettingValue.IntVal -> v.value.toString()
                            is SettingValue.DoubleVal -> v.value.toString()
                            else -> ""
                        }
                        numberError = null
                        showNumberDialog = true
                    }) {
                        Text("変更")
                    }
                }
            }

            SettingType.BOOLEAN, SettingType.STRING, SettingType.STRING_LIST -> Unit
        }
    }

    if (showNumberDialog) {
        AlertDialog(
            onDismissRequest = { showNumberDialog = false },
            title = { Text("${descriptor.nameJa} を変更") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(descriptor.descriptionJa, style = MaterialTheme.typography.bodySmall)
                    val rangeHint = when (descriptor.type) {
                        SettingType.INT -> descriptor.intRange?.let { "${it.first}〜${it.last}" }.orEmpty()
                        SettingType.DOUBLE -> descriptor.doubleRange?.let { "${it.start}〜${it.endInclusive}" }.orEmpty()
                        else -> ""
                    }
                    if (rangeHint.isNotEmpty()) {
                        Text("許可範囲: $rangeHint", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedTextField(
                        value = numberInput,
                        onValueChange = {
                            numberInput = it
                            numberError = null
                        },
                        singleLine = true,
                        isError = numberError != null,
                    )
                    if (numberError != null) {
                        Text(
                            text = numberError!!,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val raw = numberInput.trim()
                    if (descriptor.type == SettingType.INT) {
                        val parsed = raw.toIntOrNull()
                        val range = descriptor.intRange
                        when {
                            parsed == null -> numberError = "整数を入力してください"
                            range != null && parsed !in range ->
                                numberError = "許可範囲 ${range.first}〜${range.last} の外です"
                            else -> {
                                requestApply(SettingValue.IntVal(parsed))
                                showNumberDialog = false
                            }
                        }
                    } else {
                        val parsed = raw.toDoubleOrNull()
                        val range = descriptor.doubleRange
                        when {
                            parsed == null -> numberError = "数値を入力してください"
                            range != null && parsed !in range ->
                                numberError = "許可範囲 ${range.start}〜${range.endInclusive} の外です"
                            else -> {
                                requestApply(SettingValue.DoubleVal(parsed))
                                showNumberDialog = false
                            }
                        }
                    }
                }) { Text("適用") }
            },
            dismissButton = {
                TextButton(onClick = { showNumberDialog = false }) { Text("キャンセル") }
            },
        )
    }

    val pendingValue = pendingDangerValue
    if (pendingValue != null) {
        val dangerLabel = if (descriptor.danger == SettingDanger.DANGEROUS) "危険" else "要確認"
        AlertDialog(
            onDismissRequest = { pendingDangerValue = null },
            title = { Text("${descriptor.nameJa} を変更しますか？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "危険度「$dangerLabel」の設定です。内容を確認し、意図した変更である場合のみ適用してください。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(descriptor.descriptionJa, style = MaterialTheme.typography.bodySmall)
                    Text(
                        text = "${descriptor.format(settings)} → ${descriptor.formatValue(pendingValue)}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    onApply(pendingValue, true)
                    pendingDangerValue = null
                }) { Text("内容を確認して適用") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDangerValue = null }) { Text("キャンセル") }
            },
        )
    }
}

@Composable
private fun DataSection(
    onExport: () -> Unit,
    onImport: () -> Unit,
    onReset: () -> Unit,
) {
    Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onExport,
                modifier = Modifier.weight(1f),
            ) {
                Text("暗号化エクスポート")
            }
            OutlinedButton(
                onClick = onImport,
                modifier = Modifier.weight(1f),
            ) {
                Text("バックアップをインポート")
            }
        }
        Text(
            text = "エクスポートはパスワード暗号化が必須で、含めるデータをカテゴリごとに選択できます。旧形式の平文ZIPバックアップもインポートできます。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        OutlinedButton(
            onClick = onReset,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("データを初期化（対象を選択）")
        }
    }
}

@Composable
private fun SettingsNavRow(
    title: String,
    subtitle: String,
    showBottomDivider: Boolean = true,
    onClick: () -> Unit,
) {
    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        headlineContent = { Text(title, style = MaterialTheme.typography.titleSmall) },
        supportingContent = { Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
        modifier = Modifier.clickable { onClick() },
    )
    if (showBottomDivider) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
    }
}
