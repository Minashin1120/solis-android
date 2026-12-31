# Solis アーキテクチャ設計書

Solis はバックエンドサーバーを一切持たない **ローカルファースト（端末内完結）** のAndroidアプリケーションです。

---

## 1. レイヤー構成

```mermaid
flowchart TD
    UI["UI Layer (Jetpack Compose Material 3)<br/>Onboarding / Home / Explore / Notifications / Profile / Settings"]
    VM["ViewModels & StateFlow"]
    
    subgraph Domain["Domain Layer"]
        SAFE["Safety Layer<br/>ProviderSafetyPolicy / SafetyConstitution / OutputSafetyFilter"]
        ALGO["Algorithm Layer<br/>PostAnalysisService / PostCategories / FeedRankingEngine /<br/>InteractionTracker / AlgorithmSelfImprovementEngine / WeightSafetyGuard"]
        SIM["Simulation Layer<br/>PersonaArchetypes / AiAccountGenerator / AiContentGenerator /<br/>PostStylePlanner / GeneratedTextGuard / PersonaNameGuard /<br/>AiImageGenerator / SimulationEngine / SimulationWorker"]
    end

    subgraph Data["Data & Infra Layer"]
        ROOM["Room SQLite DB (exportSchema=true)"]
        PREFS["DataStore + AndroidKeyStore (AES-256-GCM)"]
        MEDIA["MediaStorage (Human EXIF Strip / AI Provenance Keep)"]
        EXPORT["DataExportManager (ZIP/JSON Replace & Merge)"]
        ROUTER["LlmRouter / ModelRoleRoutingManager / ApiQuotaManager / TokenEstimator"]
        PROV["Providers: Gemini / OpenAI / Anthropic / DeepSeek / Z.AI / SpaceXSI Grok / OpenRouter / Custom / Moderation"]
    end

    MCP["Embedded MCP Server (2026-07-28)<br/>McpForegroundService / Auth / RateLimit / Audit / Idempotency"]

    UI <--> VM
    VM --> ALGO
    VM --> SIM
    MCP --> SAFE
    MCP --> ALGO
    SIM --> SAFE
    SIM --> ALGO
    ALGO --> SAFE
    SAFE --> ROUTER
    ROUTER --> PROV
    ROUTER --> PREFS
    ALGO --> ROOM
    SIM --> ROOM
    EXPORT --> ROOM
    EXPORT --> MEDIA
```

### パッケージ構成 (`com.solis.sns`)
- `core/crypto/`: `AndroidKeyStore` AES-256-GCM 暗号化、SHA-256ハッシュ、定数時間比較、暗号論的乱数トークン生成。
- `core/media/`: 人間写真のEXIF除去保存と、AI生成画像の来歴メタデータ／透かし無改変保存を分離。
- `core/notification/`: SNS通知・セキュリティ（1回即停止サーキットブレーカー）通知・MCP常駐通知。
- `core/time/`: テスト容易性のための `Clock` 抽象化。
- `data/local/`: Room SQLite データベース（スキーマバージョン2、20テーブル）のEntityおよびDAO、DataStore設定管理。
- `data/export/`: 秘密情報を除外したZIP／JSONバックアップおよび全置換／マージ復元。
- `data/llm/`: 7社＋カスタム互換クライアント、モデレーションAPI、8用途モデルルーティング、事前トークン/コスト予測、並行予約方式予算管理、1回即停止ルーター。
- `domain/safety/`: プロバイダー規約ポリシー、不変安全憲法、公開前ローカル安全フィルタ、アプリ内利用規約。
- `domain/algorithm/`: 全投稿LLM分析、固定22カテゴリ分類、人間＆AI向けランキング（in/outネットワーク混合・負シグナル重み付け）・拡散エンジン、行動追跡、信号数下限付き重み自己改善と安全ガード。
- `domain/simulation/`: 規模連動ペルソナ生成（実在者名回避ガード付き）、文体計画（常体デフォルト・ハッシュタグ抑制）、文脈組み立て、公開前生成テキストガード（拒否文・コピー・テンプレ検出）、画像付き投稿生成、遅延反応・拡散シミュレーション、WorkManagerワーカー。
- `domain/thread/`: 投稿詳細画面の祖先チェーン構築（ルート投稿からタップした投稿まで。安全非表示の祖先は開示せずそこで打ち切り）。
- `mcp/`: Streamable HTTP JSON-RPC 2.0 サーバー、Bearerトークン認証とtailnet Ed25519署名認証、スコープ制御、レート制限、冪等キャッシュ、ネットワーク監視。
- `ui/`: Jetpack Compose Material 3 によるモノクロX風ミニマルUIと各種カスタマイズ画面。

---

## 2. データベース設計とマイグレーション方針

### 主要テーブル一覧（計20テーブル、スキーマバージョン2）
- ソーシャル系: `accounts`, `posts`, `post_analyses`, `follows`, `likes`, `bookmarks`, `notifications`, `search_history`
- アルゴリズム系: `user_interactions`, `user_topic_affinities`, `user_author_affinities`, `algorithm_weight_versions`
- LLM・予算系: `llm_providers`, `llm_model_configs`, `model_role_assignments`, `api_usage_logs`
- MCP連携系: `mcp_agent_tokens`, `mcp_agent_keys`（tailnet署名認証用の登録済みEd25519公開鍵・スコープ・失効状態。v1→v2マイグレーションで追加）, `mcp_audit_logs`, `mcp_idempotency_keys`

### 不変条件とマイグレーション原則
1. **人間アカウント1名制約**: `accounts` テーブルに SQLite の `BEFORE INSERT` / `BEFORE UPDATE` トリガーを設置し、`isHumanOwner = 1` のレコードが2件以上登録されることをデータベース層で防止します。
2. **非破壊マイグレーション**: Room の `exportSchema = true` を有効化し、`app/schemas/` へスキーマJSONを出力・管理します。`fallbackToDestructiveMigration()` は一切使用せず、バージョンアップ時は明示的な `Migration(from, to)` を記述します（v1→v2は `mcp_agent_keys` テーブル追加の明示マイグレーション）。生成スキーマJSONはローカルで生成せず、CIがビルド時に再生成して同一ブランチへ自動コミットします。
3. **AIアカウント完全削除**: 非人間アカウントの削除時は Room トランザクション内で対象アカウントの投稿・分析孤立レコード・フォロー・いいね・通知・MCPトークンを整合的に削除します（人間所有者のアカウント・投稿は保護されます）。

---

## 3. バックグラウンド実行モデル (WorkManager)

- `SimulationWorker` は Android WorkManager の `PeriodicWorkRequest` としてスケジュールされます。
- 初期制約は `NetworkType.UNMETERED`（Wi-Fi接続）かつ `setRequiresBatteryNotLow(true)`（バッテリー残量十分時）です。設定画面からモバイル回線許可へ切り替えることも可能です。
- アプリをフォアグラウンドで開いた際には、前回実行時刻からの経過時間に応じたキャッチアップ処理を実行し、バックグラウンド制約で待機していた間の自然なタイムライン進行を補完します。
