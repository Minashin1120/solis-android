package com.solis.sns.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
import androidx.compose.ui.unit.dp
import com.solis.sns.data.export.ImportMode
import com.solis.sns.data.local.prefs.ThemeMode
import com.solis.sns.ui.SolisViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SolisViewModel,
    onBack: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenModelRouting: () -> Unit,
    onOpenEcosystem: () -> Unit,
    onOpenMcp: () -> Unit,
    onOpenAlgorithmInsight: () -> Unit,
    onOpenTerms: () -> Unit,
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val isRunningCycle by viewModel.isRunningCycle.collectAsState()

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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("設定") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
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
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("AI 稼働コントロール", style = MaterialTheme.typography.titleSmall)
                Button(
                    onClick = { viewModel.runSimulationCycleNow() },
                    enabled = !isRunningCycle,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (isRunningCycle) "AIサイクル実行中..." else "今すぐAIサイクル実行 (現在AI住人 $aiCount/${settings.maxAiResidents}人)")
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("全AI活動を一時停止", style = MaterialTheme.typography.bodyMedium)
                        Text("定期実行と自動生成をすべて停止します", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = settings.globalSimulationPaused,
                        onCheckedChange = { p -> viewModel.updateSettings { it.copy(globalSimulationPaused = p) } },
                    )
                }
            }

            HorizontalDivider()

            SettingsNavRow("AI プロバイダー・モデル・予算", "登録済み ${providers.size}件 / 予算上限・個別停止・1ストライク保護", onOpenProviders)
            SettingsNavRow("用途別モデル割り当て (全8ロール)", "投稿・スパイス・ペルソナ・分析・Vision・自己改善・画像・安全チェック", onOpenModelRouting)
            SettingsNavRow("SNS・AI エコシステム詳細設定", "上限人数・ペース・スパイス・閲覧割合・バズ上限・画像生成・検索反映", onOpenEcosystem)
            SettingsNavRow("MCP 外部エージェント連携", if (settings.mcpServerEnabled) "サーバー稼働中 (${settings.mcpBindMode.name})" else "停止中（Muse等の外部AI参加）", onOpenMcp)
            SettingsNavRow("アルゴリズム解析・バージョン管理", "学習済み重みの確認・ロールバック・使用統計", onOpenAlgorithmInsight)
            SettingsNavRow("利用規約・プロバイダーポリシー", "Solis利用規約と各LLM規約への準拠方針", onOpenTerms)

            HorizontalDivider()

            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("表示・通知", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        ThemeMode.SYSTEM to "端末連動",
                        ThemeMode.LIGHT to "ライト",
                        ThemeMode.DARK to "ダーク",
                    ).forEach { (mode, label) ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { viewModel.updateSettings { it.copy(themeMode = mode) } },
                            label = { Text(label) },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("SNS OS通知", style = MaterialTheme.typography.bodyMedium)
                        Text("返信・いいね・リポスト・フォローの通知（アルゴリズム更新は通知しません）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = settings.snsOsNotificationsEnabled,
                        onCheckedChange = { on -> viewModel.updateSettings { it.copy(snsOsNotificationsEnabled = on) } },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("デバッグモード（アルゴリズム可視化）", style = MaterialTheme.typography.bodyMedium)
                        Text("使用モデル・8特徴量スコア・外部MCPバッジ・ペルソナ情報を表示", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = settings.debugMode,
                        onCheckedChange = { on -> viewModel.updateSettings { it.copy(debugMode = on) } },
                    )
                }
            }

            HorizontalDivider()

            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("データバックアップ・初期化", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { exportLauncher.launch("solis_backup.zip") },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("全データエクスポート")
                    }
                    OutlinedButton(
                        onClick = { importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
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
                    onClick = { showResetSocialConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("SNSデータをリセット（APIキー・モデル設定は保持）")
                }
                OutlinedButton(
                    onClick = { showFactoryResetConfirm = true },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("完全初期化（全データ・APIキー・MCP設定を削除）")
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
