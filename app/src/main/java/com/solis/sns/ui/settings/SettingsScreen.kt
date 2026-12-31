package com.solis.sns.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.solis.sns.data.export.ImportMode
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.settings.SettingCategory
import com.solis.sns.domain.settings.SettingDanger
import com.solis.sns.domain.settings.SettingDescriptor
import com.solis.sns.domain.settings.SettingType
import com.solis.sns.domain.settings.SettingValue
import com.solis.sns.domain.settings.SettingsRegistry
import com.solis.sns.ui.SolisViewModel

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
    val isRunningCycle by viewModel.isRunningCycle.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var showResetSocialConfirm by remember { mutableStateOf(false) }
    var showFactoryResetConfirm by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) viewModel.exportAllData(context, uri)
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) pendingImportUri = uri
    }

    val aiCount = remember(accounts) { accounts.count { !it.isHumanOwner && !it.isExternalAgent } }

    val filteredDescriptors = remember(searchQuery) { SettingsRegistry.filterSettings(searchQuery) }
    val filteredNavItems = remember(searchQuery) { SettingsRegistry.filterNavItems(searchQuery) }
    val dataKeywords = listOf("データ", "バックアップ", "エクスポート", "インポート", "初期化", "リセット", "backup", "export")
    val dataQuery = searchQuery.trim().lowercase()
    val showDataSection = dataQuery.isBlank() || dataKeywords.any { dataQuery.contains(it) || it.contains(dataQuery) }
    val updateKeywords = listOf("更新", "アップデート", "バージョン", "github", "リリース", "apk", "update")
    val showUpdateSection = dataQuery.isBlank() || updateKeywords.any { dataQuery.contains(it) || it.contains(dataQuery) }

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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("設定") },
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
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    placeholder = { Text("設定を検索（名前・説明）") },
                )
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = onOpenSettingsChat) {
                    Icon(Icons.Filled.Chat, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("設定アシスタントに相談する")
                }
            }

            val anyShown = filteredDescriptors.isNotEmpty() || filteredNavItems.isNotEmpty() || showDataSection || showUpdateSection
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
                if (descriptors.isEmpty() && navItems.isEmpty() && !showDataHere && !showUpdateHere) return@forEach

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

                    if (category == SettingCategory.SIMULATION) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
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

                    if (showUpdateHere) {
                        AppUpdateSection(viewModel = viewModel)
                    }

                    descriptors.forEach { descriptor ->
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

                    navItems.forEach { item ->
                        SettingsNavRow(
                            title = item.nameJa,
                            subtitle = item.descriptionJa,
                            onClick = navCallback(item.key),
                        )
                    }

                    if (showDataHere) {
                        DataSection(
                            onExport = { exportLauncher.launch("solis_backup.zip") },
                            onImport = { importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                            onResetSocial = { showResetSocialConfirm = true },
                            onFactoryReset = { showFactoryResetConfirm = true },
                        )
                    }
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }

    if (pendingImportUri != null) {
        val uri = pendingImportUri!!
        AlertDialog(
            onDismissRequest = { pendingImportUri = null },
            title = { Text("インポート方式を選択") },
            text = { Text("既存データをすべて置き換えるか、不足分のみ統合（マージ）するか選択してください。") },
            confirmButton = {
                Button(onClick = {
                    viewModel.importAllData(context, uri, ImportMode.MERGE)
                    pendingImportUri = null
                }) { Text("統合 (MERGE)") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { pendingImportUri = null }) { Text("キャンセル") }
                    OutlinedButton(onClick = {
                        viewModel.importAllData(context, uri, ImportMode.REPLACE_ALL)
                        pendingImportUri = null
                    }) { Text("全置換") }
                }
            },
        )
    }

    if (showResetSocialConfirm) {
        AlertDialog(
            onDismissRequest = { showResetSocialConfirm = false },
            title = { Text("SNSデータをリセットしますか？") },
            text = { Text("全AI住人・全投稿・画像・学習履歴が消去され、空のタイムラインに戻ります。オーナーアカウント・APIキー・8ロール設定は保持されます。") },
            confirmButton = {
                Button(onClick = {
                    viewModel.resetSocialDataKeepKeys()
                    showResetSocialConfirm = false
                }) { Text("リセット実行") }
            },
            dismissButton = {
                TextButton(onClick = { showResetSocialConfirm = false }) { Text("キャンセル") }
            },
        )
    }

    if (showFactoryResetConfirm) {
        AlertDialog(
            onDismissRequest = { showFactoryResetConfirm = false },
            title = { Text("完全初期化しますか？") },
            text = { Text("すべてのSNSデータ・APIキー・MCPトークン・設定を削除し、初回セットアップ画面に戻ります。") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.factoryResetAll()
                        showFactoryResetConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text("完全初期化") }
            },
            dismissButton = {
                TextButton(onClick = { showFactoryResetConfirm = false }) { Text("キャンセル") }
            },
        )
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = descriptor.nameJa,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    if (descriptor.danger != SettingDanger.NORMAL) {
                        Text(
                            text = if (descriptor.danger == SettingDanger.DANGEROUS) " 危険" else " 要確認",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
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

            SettingType.BOOLEAN -> Unit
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
    onResetSocial: () -> Unit,
    onFactoryReset: () -> Unit,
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
                Text("全データエクスポート")
            }
            OutlinedButton(
                onClick = onImport,
                modifier = Modifier.weight(1f),
            ) {
                Text("ZIPインポート")
            }
        }
        Text(
            text = "エクスポートには投稿・住人・分析・検索履歴・画像が含まれ、APIキーとMCPトークンは安全のため除外されます。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        OutlinedButton(
            onClick = onResetSocial,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("SNSデータをリセット（APIキー・モデル設定は保持）")
        }
        OutlinedButton(
            onClick = onFactoryReset,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("完全初期化（全データ・APIキー・MCP設定を削除）")
        }
    }
}

@Composable
private fun SettingsNavRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(title, style = MaterialTheme.typography.titleSmall) },
        supportingContent = { Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
        modifier = Modifier.clickable { onClick() },
    )
    HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
}
