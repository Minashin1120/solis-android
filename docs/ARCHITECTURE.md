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
        ALGO["Algorithm Layer<br/>PostAnalysisService / PostCategories / FeedRankingEngine / FeedPromptTuning /<br/>InteractionTracker / AlgorithmSelfImprovementEngine / WeightSafetyGuard"]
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
- `core/update/`: アプリ内更新のAndroid側処理（不明なアプリのインストール許可確認、APKのパッケージ名・バージョンコード・署名証明書の事前確認、FileProvider経由でシステムインストーラーへの引き渡し）。
- `data/local/`: Room SQLite データベース（スキーマバージョン7、24テーブル）のEntityおよびDAO、DataStore設定管理。
- `data/export/`: 秘密情報を除外したZIP／JSONバックアップおよび全置換／マージ復元。
- `data/update/`: GitHub Releases APIから最新リリースを取得し、`solis-v*.apk` をダウンロードして `SHA256SUMS.txt` で検証するクライアント（HTTPS・想定ホストのみ許可、サイズ上限・キャンセル対応）。
- `data/llm/`: 7社＋カスタム互換クライアント、モデレーションAPI、8用途モデルルーティング、事前トークン/コスト予測、並行予約方式予算管理、1回即停止ルーター。
- `domain/safety/`: プロバイダー規約ポリシー、不変安全憲法、公開前ローカル安全フィルタ、全著者共通の安全フラグ記録・通知・異議申し立て再審査（`SafetyFlagService`）、ブロック履歴の集計（`SafetyBlockHistory`）、アプリ内利用規約。
- `domain/algorithm/`: 全投稿LLM分析、固定22カテゴリ分類、人間＆AI向けランキング（in/outネットワーク混合・負シグナル重み付け）・拡散エンジン、行動追跡、信号数下限付き重み自己改善と安全ガード。
- `domain/simulation/`: 規模連動ペルソナ生成（実在者名回避ガード付き）、文体計画（常体デフォルト・ハッシュタグ抑制）、文脈組み立て、公開前生成テキストガード（拒否文・コピー・テンプレ検出）、画像付き投稿生成、遅延反応・拡散シミュレーション、WorkManagerワーカー。低確率＋人口連動上限で付く固定特性「即レス住民」（`InstantResponderPolicy`、特性と活動時間帯はペルソナ生成時に決めて `personaJson` / `activeHoursJson` に固定）もここで扱い、活動時間帯内のみ最大1人が約10秒前後でオーナー投稿・メンションに反応します（クールダウン付き、予算・安全経路は通常生成と共通）。
- `domain/mention/`: `@ハンドル` 解析・補完候補・メンション保存と通知、AI住民の優先反応確率ポリシー（連投・大量メンションで減衰）。AI住民の投稿への返信も明示メンションなしで同じ優先反応キュー（`post_mentions.kind = REPLY`）に入り、会話が続きます。生成失敗（予算・プロバイダ制限）時はキューに残して再試行し、反応確率の判定に外れた場合も消費せず、数十分〜数時間後に確率を下げて最大2回まで再訪します（`post_mentions.reactionAttempts` / `nextReactionAt`、v8→v9で追加）。24時間で失効します。
- `domain/settings/`: 全設定の単一レジストリ（キー・カテゴリ・名前・説明・型・範囲・選択肢・危険度・現在値の読み書き）、モデル向け設定ドキュメント生成、設定チャットの構造化応答プロトコル、変更案の型・範囲・選択肢検証。設定画面の検索・表示とモデルへの設定説明はこのレジストリから生成されます。
- `domain/update/`: セマンティックバージョン比較、GitHub Releases JSON解析、SHA-256チェックサム解析・検証。
- `domain/thread/`: 投稿詳細画面の祖先チェーン構築（ルート投稿からタップした投稿まで。安全非表示の祖先は開示せずそこで打ち切り）。
- `mcp/`: Streamable HTTP JSON-RPC 2.0 サーバー、Bearerトークン認証とtailnet Ed25519署名認証、スコープ制御、レート制限、冪等キャッシュ、ネットワーク監視。
- `ui/`: Jetpack Compose Material 3 によるモノクロX風ミニマルUIと各種カスタマイズ画面（カテゴリ別・検索対応の設定画面、モデル選択と差分確認付きの設定アシスタントチャットを含む）。`ui/theme/SolisTheme.kt` は通常テーマと、設定トグル `uiRefreshMode`（初期OFF）で切り替える視覚専用のモダン刷新テーマ（カード型タイムライン・角丸カード・余白・刷新パレット・`LocalSolisUiTokens` による条件付きmodifier）を提供し、OFFでは従来の表示・挙動を完全に維持します。タイムラインはスクロール中は表示順を固定し（再ランキングは先頭に戻ったときに反映、新着は末尾追加）、リスト項目アニメーションを使わず、画像は固定アスペクト比で表示してスクロールずれとガクガクを抑えます。

---

## 2. データベース設計とマイグレーション方針

### 主要テーブル一覧（計24テーブル、スキーマバージョン7）
- ソーシャル系: `accounts`, `posts`, `post_analyses`, `follows`, `likes`, `bookmarks`, `notifications`（宛先 `recipientAccountId`、メタ情報 `detail`、安全フラグ参照 `safetyFlagId` 付き）, `post_mentions`（解決済みメンション／返信先住民の優先反応キュー状態。`kind` で `MENTION` / `REPLY` を区別。v2→v3マイグレーションで追加、`kind` はv7→v8、再訪状態 `reactionAttempts` / `nextReactionAt` はv8→v9で追加）, `search_history`
- モデレーション系: `safety_flags`（全著者共通の安全フラグ記録。対象投稿・著者・理由カテゴリ・判定経路・状態・異議申し立て回数・住民反応キュー状態。v6→v7マイグレーションで追加し、`notifications.detail` / `notifications.safetyFlagId` も同時追加）。フラグ通知・異議申し立て・設定のモデレーション履歴・アルゴリズム解析のブロック件数はこの記録を共通利用します。フラグ記録前の旧ブロックは `api_usage_logs.safetyBlocked` のみで、対象・理由・本文は残っていません
- アルゴリズム系: `user_interactions`, `user_topic_affinities`（自由トピック／固定カテゴリ／カテゴリ×トピック複合キー、正負証拠分離・信号種別回数付き）, `user_author_affinities`（同形式）, `not_interested_posts`（興味なし記録。露出減点とAI拡散低下に使用。v4→v5で追加）, `algorithm_weight_versions`
- LLM・予算系: `llm_providers`, `llm_model_configs`, `model_role_assignments`, `api_usage_logs`（用途 `purpose` 別にSNS生成／設定チャット等を記録。v6でキャッシュ読取/書込・推論トークンとプロバイダ種別/名前スナップショットを追加。過去分は復元不可）
- 設定アシスタント系: `settings_chat_messages`（設定チャットの会話履歴と未適用の変更案・アクションJSON。v3→v4マイグレーションで追加。旧形式の変更案配列も読める）
- MCP連携系: `mcp_agent_tokens`, `mcp_agent_keys`（tailnet署名認証用の登録済みEd25519公開鍵・スコープ・失効状態。v1→v2マイグレーションで追加）, `mcp_audit_logs`, `mcp_idempotency_keys`。v9→v10マイグレーションでは外部MCPエージェントの自己返信通知（旧NULL宛先REPLY行）を所有者宛てへ整理し、明示的自己REPLY通知を削除します（通知読み取り時にも自己REPLYを除外）。

### 不変条件とマイグレーション原則
1. **人間アカウント1名制約**: `accounts` テーブルに SQLite の `BEFORE INSERT` / `BEFORE UPDATE` トリガーを設置し、`isHumanOwner = 1` のレコードが2件以上登録されることをデータベース層で防止します。
2. **非破壊マイグレーション**: Room の `exportSchema = true` を有効化し、`app/schemas/` へスキーマJSONを出力・管理します。`fallbackToDestructiveMigration()` は一切使用せず、バージョンアップ時は明示的な `Migration(from, to)` を記述します（v1→v2は `mcp_agent_keys` 追加、v2→v3は `post_mentions` 追加と `notifications.recipientAccountId` 追加、v3→v4は `settings_chat_messages` 追加、v4→v5は親和性テーブルへの正負証拠・信号回数カラム追加（既存のネットスコアから振り分け）と `not_interested_posts` 追加、v5→v6は `api_usage_logs` へのキャッシュ/推論トークンとプロバイダ種別・名前スナップショット追加、v6→v7は `safety_flags` 追加と `notifications.detail` / `notifications.safetyFlagId` 追加、v7→v8は `post_mentions.kind` 追加、v8→v9は `post_mentions` への再訪状態カラム追加、v9→v10は旧NULL宛先のMCP自己返信通知を所有者宛てへ整理し明示的自己REPLY通知を削除するデータマイグレーション）。生成スキーマJSONはローカルで生成せず、CIがビルド時に再生成して同一ブランチへ自動コミットします。
3. **AIアカウント完全削除**: 非人間アカウントの削除時は Room トランザクション内で対象アカウントの投稿・分析孤立レコード・フォロー・いいね・通知・メンション・安全フラグ・MCPトークンを整合的に削除します（人間所有者のアカウント・投稿は保護されます）。SNSデータ初期化でも安全フラグ記録は削除されます。

---

## 2.5 設定レジストリと設定アシスタントチャット

- **単一の真実（`SettingsRegistry`）**: 各設定はキー・カテゴリ・日本語名・説明・型（真偽値／整数／小数／列挙）・範囲・選択肢・危険度（通常／要確認／危険）・現在値の読み取りと適用方法を登録します。設定画面のカテゴリ表示・検索結果と、モデルへ渡す設定ドキュメント（`SettingsDocument`）は同じレジストリから生成されるため、名称や説明が画面とプロンプトでずれません。単一キーで表せない動的設定（用途別モデル割り当て全8ロール、プロバイダーと予算、モデル個別、スパイス属性個別、アルゴリズム重みとロールバック、MCPエージェントのメタデータと上限）は、DBスナップショットから`ExtendedSettings` が動的記述子を生成し、同じ構造化変更→差分カード→適用の経路で参照・変更できます。方式はブラックリスト方式で、設定画面・詳細画面で見れるものはデフォルトで参照・変更可能、`SettingsBlacklist` に理由付きで登録した機密（APIキー・トークン・鍵・Instance ID）と違反内容だけを除外します。新しい設定を追加したら自動で対象に入り、除外したい場合だけブラックリスト登録が必要です。網羅テストが `SolisSettings` と各エンティティのフィールドをリフレクションで検査し、未登録（カバーもブラックリストもない）フィールドがあると失敗します。
- **設定チャットの分離**: 設定アシスタントは通常のSNS投稿生成とは別のシステムプロンプト・会話履歴・用途タグ（`SETTINGS_CHAT`）を使用します。登録済みの有効なテキストモデルをユーザーが自由に選択でき、選択は `SolisSettings.settingsChatModelConfigId` に保持されます。LLM呼び出しは既存のルーター・予算ガード・1ストライク保護を通ります。
- **構造化された変更手順**: モデルは `{"message": ..., "changes": [{"key": ..., "value": ...}]}` のJSONで応答します。アプリ側はレジストリと `SettingsChangeValidator` でキーの存在・型・範囲・選択肢を検証し、不正な項目は理由付きで表示します。有効な変更案は現在値→新しい値の差分カードとして表示され、ユーザーが「適用」を押すまで反映されません。危険度が「要確認」「危険」の項目は適用前に明示確認ダイアログを必須とします。APIキー・トークンなどの秘密情報と、安全フラグ本文・違反理由等のBANリスク内容はモデルへ渡さず、モデレーションは集計のみです。用途別モデル割り当ての選択肢は登録済み・有効・用途適合モデルだけに検証されます（画像生成にテキストモデル等は弾かれます）。
- **プロンプトキャッシュ形状**: システムプロンプト（指示＋設定リファレンス）は現在値を含まない完全固定とし、現在値は後続メッセージ、会話履歴は追記のみで送ります。固定プレフィックスがプロバイダのプレフィックスキャッシュに乗り、設定を1つ変えただけで全体が無効化されません（詳細は `docs/PROVIDERS_AND_SAFETY.md` のリクエスト互換・プロンプトキャッシュ節）。
- **予算の分離**: 設定では既定で全体共通の日次API上限（SNS生成と同じ枠）を使用します。`settingsChatBudgetSeparated` を有効にすると設定チャット専用の日次上限（1以上の有限値・初期値30、0以下は拒否）で独立して判定され、共通枠の残量とは別に停止します。逆にSNS生成側の全体枠は設定チャット用途の使用ログを除外して数えます。使用量は `api_usage_logs.purpose` で用途別に記録されます。

## 2.6 アプリ内更新（GitHub Releases）

- **取得経路**: 設定画面の「アプリ更新」カテゴリから、`https://api.github.com/repos/Minashin1120/solis-android/releases/latest` で最新リリースを取得します。設定の「更新履歴」ボタンは同じリポジトリの `releases?per_page=20` から過去バージョンのリリースノートを取得して新しい順に表示し（下書きと解析できないタグは除外）、更新ダイアログにも最新リリースの更新内容を表示します。取得失敗時はエラーと再試行を表示します。リリースノートはMarkdown形式（絵文字禁止）の固定テンプレート（`## vX.Y.Z`／変更要約／`### 詳細`／箇条書き）でCIが生成し、`CHANGELOG.md`にも同じ内容を追記します。アプリ内では見出し・箇条書きとして整形表示します。認証情報は送らず、HTTPSかつGitHub系ホスト（`api.github.com` / `github.com` / `objects.githubusercontent.com` / `release-assets.githubusercontent.com`）のURLだけを許可します。
- **バージョン判定**: リリースタグ（`vX.Y.Z`）をセマンティックバージョンとして解析し、現在の `versionName` より新しい場合だけ更新として案内します。自動確認は設定レジストリの `appUpdateAutoCheckEnabled`（初期値ON）で制御され、プロセス開始時に毎回実行されます。プロセス単位のゲートにより、バックグラウンドからの復帰（resume）や設定画面の再表示では再確認しません。失敗時は無言で戻り、更新が見つかった場合はホーム画面の設定アイコンにバッジを表示します。ダウンロードとインストールは常に手動操作です。
- **ダウンロードと検証**: リリース資産の `solis-v*.apk` をキャッシュ配下（`cacheDir/updates/`）へダウンロードし、同じリリースの `SHA256SUMS.txt` とSHA-256を照合します。不一致・サイズ不一致・上限超過の場合は部分ファイルを削除して中止します。
- **インストール**: `REQUEST_INSTALL_PACKAGES` 権限と、ユーザーによる「不明なアプリのインストール」許可が必要です。APKはFileProvider経由でシステムインストーラーへ渡します。事前にパッケージ名・バージョンコード・署名証明書を確認し、署名が異なる場合はAndroidが上書き更新を拒否する旨を表示してインストーラーを開きません。

---

## 3. バックグラウンド実行モデル (WorkManager)

- `SimulationWorker` は Android WorkManager の `PeriodicWorkRequest` としてスケジュールされます。
- 初期制約は `NetworkType.UNMETERED`（Wi-Fi接続）かつ `setRequiresBatteryNotLow(true)`（バッテリー残量十分時）です。設定画面からモバイル回線許可へ切り替えることも可能です。
- アプリをフォアグラウンドで開いた際には、前回実行時刻からの経過時間に応じたキャッチアップ処理を実行し、バックグラウンド制約で待機していた間の自然なタイムライン進行を補完します。
