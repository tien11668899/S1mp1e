# S1mp1e launcher core（`launcher/src/core/`）

UI 只透過 `core/mod.rs` 的 `Command` / `Event` / `Snapshot` 和核心溝通。核心是一條 engine 執行緒（持有全部狀態、依序處理 UI 指令與背景工作結果，每次狀態改變都送一份 `Snapshot` 並呼叫 `wake()`），加上一個 tokio runtime 做網路與磁碟工作。遊戲輸出只拿來記錄與診斷，從不用來控制流程（audit-02 §19）。

## 模組

| 模組 | 內容 |
|---|---|
| `engine` | 狀態機：指令、準備、執行、結束、登入、通知、快照 |
| `play` | Play 的各階段：Metadata → Java → Libraries → Assets → Mods → Loader → Starting，每個 await 都可取消 |
| `install` | Mojang 中繼資料（快取供離線用、sha1）、函式庫、資源（16 個並行）、log4j 設定、Java runtime（逐檔 sha1、完成標記、每個 component 一把跨程序鎖）、Fabric（只用 stable，模組需要時裝較新的；1.13.2 走 LegacyFabric）、Ornithe（釘死 sha1）、Forge 1.12.2（安裝檔以 maven `.sha1` 驗證） |
| `profile` | inheritsFrom 合併（最多 8 層、偵測迴圈）、Windows x64 的函式庫與 natives 選擇、log4j 版本判斷 |
| `launch` | `plan`（純函式，不寫檔）與 `apply`（instance、junction、options.txt、natives；持有版本鎖時執行） |
| `game` | 啟動 javaw（無主控台、job object）、以位元組讀輸出、log4j XML 轉純文字、遮蔽後寫入記錄、偵測視窗、結束分類、停止 |
| `mods` | 每個版本自己的 mods 資料夾、啟動器放的檔案紀錄、第一次使用時複製舊啟動器的模組、Fabric API 與推薦組合、啟用/停用 |
| `glass` | 液態玻璃 jar 的信任：開發者 pin 或 Ed25519 簽章清單；驗證過的 jar 與上一版 |
| `accounts` / `auth` / `dpapi` | 帳號（DPAPI 加密）、Microsoft 裝置碼登入與刷新、離線 UUID |
| `settings` / `import` | 設定（原子寫入）、第一次啟動時從舊啟動器匯入 |
| `redact` / `logs` / `shell` | 唯一的遮蔽模組、有大小上限與輪替的記錄、以遮蔽副本開啟檔案 |
| `junction` / `lock` / `net` / `java` / `options` / `perf` / `versions` / `paths` / `util` | 其餘工具 |

## 資料位置

- 遊戲資料夾（`Settings.game_dir`，預設 `%APPDATA%\.minecraft`）：`versions\`、`libraries\`、`assets\` 與官方啟動器共用；Java 在 `s1mp1e-runtimes\<component>\`；本啟動器的 instance 在 `s1mp1e\instances\<mc>\`（mods、options、crash-reports；saves / resourcepacks / shaderpacks 以 junction 共用）。舊啟動器的 `instances\` 與 `s1mp1e-mods\<mc>\` 只讀：第一次使用某版本時複製它的模組，以及同版本 instance 的 options.txt、servers.dat、config（不覆蓋、只做一次）；沒有同版本設定時，options.txt 從最近玩過的同家族版本播種。
- 啟動器資料（`%LOCALAPPDATA%\S1mp1e\launcher\`）：`settings.json`、`accounts.dat`、`cache\`、`logs\`（`launcher.log` 2 MB×3，`game.log` 每次啟動一份、32 MB 上限、保留 4 份）、`redacted\`、`glass\`、`perf.json`。JVM 暫存在 `%LOCALAPPDATA%\S1mp1e\jvmtmp`。
- 「已驗證」＝`versions\<id>\.s1mp1e-verified`（記錄它驗過的 JSON sha1）。有標記時啟動只比對大小，沒有就逐檔驗雜湊、壞的重抓。

## 安全

- **自動更新**：只裝 GitHub release 裡同時附上 `<安裝檔>.sig` 的版本。簽章涵蓋安裝檔的 SHA-256 和版本號，被盜用的 GitHub 帳號簽不出來，舊的安裝檔也不能冒充新版。下載內容另外比對 GitHub 公布的 SHA-256。
- **登入 App**：正式版以 `S1MP1E_MSA_CLIENT_ID` 建置，使用 S1mp1e 自己的 Azure App（見 release.md）。
- **Token**：refresh token、Minecraft access token 與到期時間只存在 `accounts.dat`，整檔以 DPAPI（`CRYPTPROTECT_UI_FORBIDDEN`、額外 entropy）加密；設定檔、記錄、事件、錯誤文字都不含 token。舊 `config.json` 只讀，refresh token 直接匯入加密檔。
- **遮蔽**：`--accessToken <值>`、`token:<…>:<…>`、JWT 形狀字串、`Authorization:` / `Bearer`、JSON 裡名稱以 token 結尾的值，以及目前使用中的 token 原字串。遊戲輸出、啟動器記錄、通知都先遮蔽；遊戲結束後 hs_err、latest.log、debug.log 就地遮蔽（逐位元組，不改其他內容）；「開啟記錄／報告」一律開 `redacted\` 裡的副本。
- **會執行的程式碼**：玻璃 jar 只接受開發者 pin（`<game>\s1mp1e-mods\glass-<key>.jar` + `.jar.pin`）或 `glass-mods/manifest.json` 列出的 sha256＋大小，清單由 `launcher/keys/glass.pub` 的 Ed25519 公鑰驗簽（`verify_strict`），`sequence` 只能往上（防重播舊清單）。推薦組合 `modset-<mc>.json` 也必須列在簽章清單裡，模組檔再以 sha512 驗證、只接受 cdn.modrinth.com。沒有有效清單也沒有 pin：沿用上次驗證過的 jar；從來沒有就不載入玻璃並通知玩家。
- **log4j**：一律套用 Mojang 的 `logging.client` 設定；classpath 上有 2.17 以下的 log4j-core 又沒有設定檔就拒絕啟動（另加 `-Dlog4j2.formatMsgNoLookups=true`）。1.8.9 只走 Ornithe（log4j 2.19）。
- **玩家的檔案**：mods 資料夾裡不是啟動器放的檔案從不取代、刪除；只有玩家要求時改名 `.jar` ⇄ `.jar.disabled`，而且該版本執行或準備中時拒絕。舊啟動器的模組只複製、不搬移。
- **其他**：下載一律「暫存檔 → 驗雜湊 → rename」，JSON 一律原子寫入，下載前檢查剩餘空間；reqwest + rustls、連線逾時 5 秒、讀取 30 秒、只接受 https、User-Agent `S1mp1e-Launcher/<版本>`。版本鎖記錄啟動器與遊戲 PID，啟動器關掉後再開能接回仍在執行的遊戲。

## 簽章工具

```
s1mp1e-sign keygen              # 私鑰以 DPAPI 加密存到 %USERPROFILE%\.s1mp1e\glass-signing.key，印出公鑰
s1mp1e-sign manifest ..\glass-mods   # 每次改了 glass-*.jar 或 modset-*.json 都要重簽
s1mp1e-sign verify ..\glass-mods     # 資料夾和簽章清單一致嗎（發佈前 build-release.ps1 會跑）
s1mp1e-sign update <安裝檔> <版本>     # 安裝檔的開發者簽章 <安裝檔>.sig（自動更新只裝有簽章的）
```

發佈流程：更新 jar／modset → `s1mp1e-sign manifest` → 把 jar、`manifest.json`、`manifest.json.sig` 一起推上 main。只推 jar 不重簽，啟動器會拒絕新 jar 並沿用舊的。
