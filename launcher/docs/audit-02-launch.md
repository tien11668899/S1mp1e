# 舊啟動器稽核 02：安裝與啟動（2026-12-04）

這次只讀不寫，沒有改任何檔案，也沒有跑啟動器、遊戲、建置或測試。行號以 main 的 8a3d335 為準。標「實測」的項目是唯讀檢查本機 `.minecraft` 得到的結果，含 token 的內容都已遮蔽，沒有印出。模組資料夾、去重、推薦組合屬於 audit-01 的範圍，這裡不重複。

## 1. 這一區做什麼

- **C# 的 Play**（MainWindow.axaml.cs:410）：先跑啟動前檢查（MainWindow.Start.cs:47），再執行 `itest play <mc> <loader> <mcPath> <離線名> [--join 位址]`。之後逐行解析 itest 的 stdout/stderr：控制訊號（`AUTH_*`、`MOD_DUPLICATE`、`OPTIONS_SEEDED`、`JAVA_OVERRIDE_SKIPPED`、`[install] {json}`）和遊戲自己的 log 混在同一條管線裡。
- **itest play**（itest.rs:446-604），依序：
  1. 拿 `instances/<mc>/.s1mp1e.lock`。
  2. 找已安裝的 profile，沒有就安裝（Fabric、1.8.9 走 Ornithe、Forge）。
  3. 沒有完成標記就修復。
  4. 確認 Java 和函式庫。
  5. 刷新 MSA token，失敗就退回離線。
  6. 抓玻璃 jar、預設模組或推薦組合、Forge 前置、效能套件。
  7. 呼叫 `plan_launch`，啟動 JVM 並轉送輸出。
  8. 遊戲結束後記遊玩時間、判斷要不要關掉效能套件，然後以遊戲的結束碼退出。
- **plan_launch**（launch.rs:694-929）：
  - 合併 inheritsFrom 鏈，把 natives 解到 `versions/<id>/natives`。
  - 建 instance：saves、resourcepacks、shaderpacks 用 `mklink /J` 連回根目錄；第一次啟動沿用其他版本的 options.txt；26.x 寫入圖形 API。
  - 選 Java、組參數，把玻璃 jar、玩家模組、效能套件複製到 instance 的 mods/。
- **安裝**（install.rs）：manifest → version JSON → client jar → libraries → assets → Java（`s1mp1e-runtimes/<component>`），最後寫 `.s1mp1e-complete`。Fabric 走 meta.fabricmc.net（找不到改 LegacyFabric）；Forge 只支援 1.8.9 / 1.12.2 的舊式安裝器。
- **設定**：`%APPDATA%\S1mp1e\config.json` 由 C# 和 Rust 共寫，裡面有 token。playtime.json 由 Rust 寫、C# 讀。
- **其他**：`options-import`、`world-convert`、`plan`、`perf` 子命令；自我更新（UpdateChecker.cs）從 GitHub Releases 下載 Inno 安裝檔，以 `/SILENT` 執行。

## 2. 問題清單（最嚴重的在前）

### 1.【安全】選 Forge 1.8.9 會中 Log4Shell：伺服器上一句聊天就能在玩家電腦執行程式
- **位置**：
  - meta.rs:37-61：`VersionJson` 根本沒有 `logging` 欄位。
  - launch.rs:894-910：組參數時沒有 log4j 設定。
  - install.rs:338-352：安裝時不下載 logging 設定檔。
  - launch.rs:740-743：1.16.5 以前用 jre-legacy。
  - UI 允許 1.8.9 選 Forge（MainWindow.axaml.cs:3303-3319）。
- **實測**：
  - `versions/1.8.9/1.8.9.json` 有 Mojang 修補過的 `logging.client`（client-1.7.xml），log4j-core 是 2.0-beta9。
  - Forge 1.8.9 的 profile 沒有換掉 log4j。
  - `s1mp1e-runtimes/jre-legacy` 是 Java 1.8.0_51，這版 JNDI 遠端 codebase 預設是開的。
- **情境**：1.8.9 會把聊天以 `[CHAT]` 寫進 log。有人在聊天打 `${jndi:ldap://…}`，就會觸發 JNDI 載入遠端類別。官方啟動器靠 `-Dlog4j.configurationFile=<修補設定>` 擋掉這個，這裡整段被忽略。
- **範圍**：
  - 1.12.2 Forge 自帶 log4j 2.15.0。
  - Ornithe 換成 log4j 2.19。
  - Fabric Loader 0.20.1 內含 JNDI 相關處理（Log4jLogHandler），推定有自己的防護。
  - 所以確定中招的是 Forge 1.8.9；但沒有任何一個版本套用 Mojang 的設定。
- **正確做法**：下載並驗證 `logging.client.file`，加上它的 `argument`。log4j 低於 2.17 又沒有修補設定的組合一律不准啟動。

### 2.【安全】token 出現在崩潰檔和 1.8.9 的 log 裡，崩潰對話框還請玩家「傳給我們」
- **位置**：
  - token 必須走命令列（launch.rs:754），所以 JVM 當掉時，`hs_err_pid*.log` 的 Command Line 會含 `--accessToken`。
  - CrashDoctor.cs:85、88：沒有崩潰報告時，把 hs_err 當成報告。
  - MainWindow.Crash.cs:186-189：訊息要玩家「把崩潰報告傳給我們」；235-241 的「開啟報告」直接開原檔。
  - MainWindow.axaml.cs:5344-5357：「開啟記錄檔」直接開 latest.log。
  - launch.rs:976-993 只遮蔽 itest 自己印的命令列；遊戲輸出原樣轉送（1027-1032）。
- **實測**：
  - `instances/26.3/` 有 3 個 hs_err 檔，每個有 2 行含 token。
  - `instances/1.8.9/logs/latest.log` 有 `(Session ID is token:<JWT>:<uuid>)`，這行是 1.8.9 原版就會印的。
- **情境**：玩家把報告貼到 Discord 求救，別人在 token 有效的 24 小時內可以冒用帳號進伺服器、改皮膚、改名。
- **另外**：
  - config.json 明文存 `mc_token` 和 `msa_refresh`（config.rs:9-15、LauncherConfig.cs:51-58）。
  - `%APPDATA%\S1mp1e\` 裡有一份 `config.json.bak-before-vulkan`。程式裡沒有產生它的地方，推定同樣含 token；只確認它存在，沒有讀內容。
  - 沒有找到任何上傳 log 的程式碼，C# 也沒有把 itest 輸出存成檔。
- **正確做法**：
  - 所有給玩家看或分享的檔案，都先做一份遮蔽 token 的副本。
  - 用 `-XX:ErrorFile` 把 hs_err 導到啟動器管理的位置，遊戲結束後遮蔽。
  - 1.8.9 由我們自己的模組或 log4j 過濾器拿掉 Session ID 那一行。
  - token 改存 DPAPI 或 Windows 認證管理員。

### 3.【安全／崩潰】玻璃 jar 直接從 GitHub main 分支抓，每次啟動自動更新，沒有簽章也沒有雜湊
- **位置**：
  - install.rs:236-237：來源是 `raw.githubusercontent.com/…/main/glass-mods`。
  - install.rs:267-326：只檢查「看起來像 mod jar」（330-335）。
  - itest.rs:508-520：每次 Play 都呼叫；Forge 相容層（513）不管玻璃開關都會抓。
- **情境**：main 上任何一次推送——還在測的建置、壞掉的 jar、或帳號被盜——都會在每位玩家下一次按 Play 時自動載入遊戲，以玩家權限執行。沒有分階段發佈，也沒有回滾。效能套件和 Ornithe 堆疊都有釘死的 sha1，只有玻璃系列沒有。
- **正確做法**：由簽章的發佈清單提供（版本、sha256、相容約束，見 audit-01 §3），用內建公鑰驗簽後才替換。保留上一版可以退回。發佈走 release，不走分支。

### 4.【崩潰】自訂 Java 只要版本「夠新」就用，Forge 1.8.9 / 1.12.2 會被拿去用 Java 9 以上啟動
- **位置**：
  - launch.rs:613-626：主版本 `>= 需求` 就通過；讀不到 release 檔時直接相信。
  - launch.rs:728-744：選 Java 的流程。
  - `S1MP1E_JAVA` 環境變數完全不檢查（737-738）。
- **情境**：玩家為 26.x 設了自訂 Java 25，切到 Forge 1.12.2（mainClass 是 `net.minecraft.launchwrapper.Launch`）。25 ≥ 8 所以通過，LaunchWrapper 在 Java 9 以上直接 ClassCastException，每次都只顯示「啟動失敗」。
- **附帶**：自訂 Java 被跳過、實際用的是內建 Java 時，效能套件的 JVM 旗標還是被關掉（795 只看設定字串是不是空的）。
- **正確做法**：上下限依 loader 決定——LaunchWrapper 必須剛好是 8，其他是「≥ 需求且 ≤ 測過的最高版」。讀不到版本就不用並告訴玩家。JVM 旗標依「實際使用的 Java」決定。

### 5.【崩潰】Fabric Loader 裝一次就永遠不更新，啟動前檢查和崩潰診斷都不看 loader / Java 版本需求
- **位置**：
  - itest.rs:466-484：只有找不到 profile 才安裝。
  - itest.rs:223-258：永遠挑已安裝的最新版。
  - install.rs:354 的註解說挑「最新穩定版」，但 374 直接拿 `first()`；meta.rs:264-267 根本沒讀 `stable` 欄位。
  - ModCompat.cs:26-29、252：`fabricloader` 和 `java` 被當成內建，不檢查需求。
  - CrashDoctor.cs:43-47：`fabricloader` 在 NotMods 裡，崩潰時也不列為原因。
- **實測**：目前所有 Fabric profile 都是 loader 0.20.1。
- **情境**：推薦組合或「全部更新」裝進一個要求 `fabricloader >=0.21` 的模組，Fabric 就拒絕啟動。啟動前檢查不警告，崩潰對話框寫「沒有找到明確的元兇模組」，玩家沒有任何修復按鈕。模組要求的 Java 版本也是同樣情況。
- **正確做法**：整組要載入的模組（含玻璃）宣告的 `fabricloader` / `java` 範圍是硬條件。不足時自動安裝符合的 stable loader，舊 profile 保留可退回。啟動前檢查和崩潰診斷共用同一個解析器。

### 6.【資料遺失】只是「讀設定」的 itest 會把 config.json 改名搬走；讀不到時用預設值默默離線啟動
- **位置**：
  - config.rs:105-107：`load()` 就是 `load_for_update().unwrap_or_default()`。
  - config.rs:131-138：解析失敗就把檔案改名成 `.corrupt-<時間>`，回傳預設值。
  - 走這條路的呼叫者：itest.rs:183、279、354、504、727，以及 refresh（159）。
  - C# 端的 LauncherConfig.cs:130-134 也會搬。
  - 兩邊型別不一致：C# 用 `int`（LauncherConfig.cs:18、29-30），Rust 用 `u32`（config.rs:20、31-32）。
- **情境 A**：任一欄位 Rust 解不出（手改成負數或小數、日後兩邊型別改得不一致、config.rs:171-176 的非原子退路寫到一半）。按 Play 時 itest 把檔案搬走，介面下次讀到的是空設定：所有帳號和設定都消失，介面不提示。
- **情境 B**：檔案被防毒或其他程序佔住約 1 秒以上，`load()` 就回傳預設值。帳號變成 None，以離線身分、預設記憶體、預設 Java 啟動；itest 不印任何 `AUTH_*` 行（itest.rs:184 直接走到 218），介面完全不知道。
- **正確做法**：唯讀路徑絕不改檔；解析失敗就回報並中止。設定 schema 只有一份，由核心擁有。

### 7.【行為錯誤】讀遊戲輸出遇到第一個非 UTF-8 的行就停，之後啟動器完全聽不到遊戲
- **位置**：launch.rs:1027-1032 用 `BufReader::lines().map_while(Result::ok)`。遇到無效 UTF-8 時回傳 Err，迴圈結束，管線被關掉。
- **實測**：
  - 1.12.2、1.13.2–1.16.5（Java 8）、1.17.1（Java 16）、1.18.2–1.20.1（Java 17）的 latest.log 全部不是合法 UTF-8，是系統字碼頁 MS950。
  - 1.21.x、26.x、Ornithe 1.8.9（Java 21 以上）都是 UTF-8。
  - 第一個非 ASCII 的行就是玻璃模組自己的 `[S1mp1e] client init — liquid glass…`（破折號），出現在「Setting user / LWJGL」標記之後兩行左右。
- **後果**：
  - 這些版本每次啟動初期就斷線：C# 收不到「Crash report saved to」（MainWindow.axaml.cs:512），Discord 狀態也不再更新（533）。
  - 如果非 UTF-8 行出現在標記之前（例如離線名稱用中文，`Setting user: 小明` 這行本身就是 MS950）：不記遊玩時間（itest.rs:575、595-597），介面一直停在「啟動中…」，啟動後隱藏或關閉也不會執行（MainWindow.axaml.cs:513-531）。
- **正確做法**：以位元組讀行，無效位元組用替代字元，永遠不中斷。JVM 加上 `-Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Dsun.stdout.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8`。這同時解決 Forge 1.8.9（Java 8）和 Ornithe（Java 25）共用同一個 instance 時檔案編碼不同的問題。

### 8.【行為錯誤】world-convert / plan / perf 也會改 instance：26.3 開著時轉換不了，和 Play 同時跑會刪掉剛同步好的模組
- **位置**：
  - itest.rs:717-737：world-convert 只是要拿 classpath，卻呼叫完整的 `plan_launch`，而且不拿版本鎖。plan（341-370）、perf（271-310）也一樣。
  - `plan_launch` 會解 natives、建 junction、種 options、寫 options.txt、同步 mods/（launch.rs:694-704、841-892）。
  - 對原版 26.3 profile 來說 `is_fabric` 是 false，Fabric 模組會被 `jar_matches_loader` 濾掉（873），`sync_mods_dir` 就把它們從 `instances/26.3/mods` 刪掉（396-398）。
  - MainWindow.WorldConvert.cs:50-53 只檢查那個世界有沒有被開著。
- **情境 A**：開著 26.3 去轉換另一個世界：刪檔失敗，顯示「無法準備 26.3：…正在使用中」，轉換做不了。
- **情境 B**：Play 26.3 正在準備時按轉換：剛同步好的 Fabric 模組被刪掉，遊戲可能在缺 Fabric API 或玻璃的狀態下啟動。
- **正確做法**：「算出啟動計畫」做成不寫檔的純函式；「套用」是另一個步驟，而且必須持有版本鎖。

### 9.【崩潰（目前被掩蓋）】natives 把三種架構的 DLL 攤平到同一個資料夾，x64 電腦上 26.3 的 natives 全是 ARM64
- **位置**：
  - launch.rs:207-212：所有 `natives-windows*` 都收，包括 -arm64、-x86。
  - launch.rs:222：只取檔名，後寫的蓋掉先寫的。
  - legacy 的 `natives-windows-${arch}` 沒有替換（200、install.rs:66）。
  - 打不開的 natives jar 直接略過（215-216）。
- **實測**：`versions/fabric-loader-0.20.1-26.3/natives/` 裡 lwjgl、OpenAL、SDL3 等 10 個 DLL 的 PE 標頭都是 0xAA64（ARM64）。遊戲能跑，只是因為 LWJGL 自己從 classpath 另外解出正確的 x64 版到 `natives/lwjgl/3.4.3-snapshot/x64/`。
- **情境**：任何走 `java.library.path` 依名稱載入的程式（模組呼叫 `System.loadLibrary`、或 LWJGL 從 classpath 解壓失敗時的退路）都會載到 ARM64 DLL 而崩潰。natives jar 缺檔或損毀時也不報錯，要到遊戲裡才知道。
- **正確做法**：只解出本機架構的 classifier；名稱已含 classifier 的 LWJGL 3 natives 本來就不需要解壓；替換 `${arch}`；解壓失敗就當錯誤處理。

### 10.【安全／行為錯誤】自我更新：雜湊只有 GitHub 剛好提供時才驗，沒有簽章；「遊戲執行中」只看自己這個視窗
- **位置**：
  - UpdateChecker.cs:54-62：取第一個檔名含 setup 的 .exe；有 `digest` 欄位才記下雜湊。
  - UpdateChecker.cs:109-114：沒有 digest 就不驗。
  - MainWindow.axaml.cs:5290-5296：以 `/SILENT /NOCANCEL` 直接執行。
  - MainWindow.axaml.cs:5273、5378：`GameRunning` 只看本視窗的 `_game`。
  - S1mp1e.iss 設了 `CloseApplications=yes`。
- **情境 A（安全）**：資產沒有 digest 時，安裝檔完全沒驗就靜默執行。就算有 digest，也只證明「跟 GitHub 上的一樣」，帳號被盜時沒有防線。
- **情境 B（行為錯誤）**：設定為「啟動後關閉啟動器」→ 重開啟動器 → 按更新。這時 `GameRunning` 是 false，安裝程式要換掉正在跑的 itest.exe：關不掉就跳錯誤框；關得掉，那一場遊戲的遊玩時間和效能套件判斷就沒了。
- **正確做法**：用 Authenticode 或簽章清單，以內建公鑰驗證，沒驗過就不執行。更新前查詢所有版本鎖，有遊戲在跑就延後。

### 11.【行為錯誤】效能套件的崩潰保護會誤關套件，而且關了就回不來
- **位置**：
  - perf.rs:146-148：`has_jvm_flags()` 永遠回 true。因此 itest.rs:545-550 讓所有版本都被當成「有帶套件」，包括 Forge 和 Fabric 1.20.1 這些套件內容是空的版本。
  - perf.rs:441-448：90 秒內非 0 結束，又沒有崩潰報告，就停用。
  - itest.rs:589-593：JVM 根本沒起來也回 -1，被當成崩潰。
  - launch.rs:795-801：Ornithe 跑 Java 25 會加 ZGC，但 itest.rs:545 對 Ornithe 不做判斷。
  - C# 沒有任何地方顯示或重設 `.perf/state.json`；只有改版本表時才會重置（perf.rs:232-234）。
- **情境**：以下任一情況都會讓 26.3 從此沒有套件，只在失敗提示裡留下一行英文原因：
  - 載入中從工作管理員結束遊戲。
  - JVM 參數打錯（Unrecognized VM option）。
  - Fabric 相依錯誤畫面在 90 秒內被關掉。
  - 防毒隔離了 javaw.exe。

  之前 bench 被中止時 ZGC 被關掉，就是這條路徑。Forge 版本則會提示一個根本不存在的套件被暫停。
- **正確做法**：見第 3 節「效能套件」和「崩潰判斷」。

### 12.【行為錯誤】登入刷新失敗時的處理
- **位置**：
  - itest.rs:218：網路失敗時退回 `AuthInfo::offline(離線名)`。
  - auth.rs:305-307：token 端點非 2xx 一律 `bail!`，這不是 reqwest 錯誤，所以 itest.rs:127-133 判成 `AUTH_EXPIRED`。
  - `login_with_xbox` 回 429 也同樣被判成過期（`is_server_error` 不含 429）。
  - itest.rs:185 搭配 auth.rs:168：token 真正剩約一小時以上就直接用，不刷新。
- **情境 A**：沒網路、token 過期 → 遊戲以「Player」和另一個 UUID 進單人世界。統計、進度、配方書、皮膚全部變成另一份，介面仍顯示已登入。
- **情境 B**：Microsoft 回 503 或 429 → 介面寫「登入已過期，請重新登入」（MainWindow.axaml.cs:580-586），玩家重登也沒用。
- **情境 C**：token 剩一小時多時開遊戲，玩兩小時後重連伺服器 → Invalid session。

### 13.【行為錯誤】並行與單一實例
- **位置**：
  - itest.rs:432-444 的版本鎖只有 play（456）和 install（655）會拿；default-mods、forge-deps、options-import、plan、perf、world-convert 都不拿。
  - Program.cs:13-27：沒有單一實例的 mutex。
  - C# 不知道版本鎖存在。`GameRunning`（MainWindow.axaml.cs:5378）只認本視窗啟動的 itest，而匯入設定（MainWindow.Options.cs:66）、還原世界（MainWindow.Game.cs:256）、換資料夾（MainWindow.axaml.cs:3669）、更新（5273）都靠它。
  - playtime.rs:28-61：讀、改、寫之間沒有鎖。
  - 同一個 Java runtime 第一次被兩個版本同時安裝時會互搶（install.rs:191-233）。
- **情境**：
  - 兩個啟動器視窗同時開（今天就發生過）。B 可以在 A 的遊戲執行中匯入設定，結果被遊戲結束時寫回的 options.txt 蓋掉。
  - 兩邊的 `SaveUiOwned` 互相蓋掉對方的設定和模組紀錄（LauncherConfig.cs:151-167）。
  - 兩個新版本同時第一次啟動、共用 java-runtime-delta：後者 rename 到前者正在用的 DLL 會失敗，顯示「Java 準備失敗」。
  - 兩場遊戲同時結束，其中一場的遊玩時間被蓋掉。

### 14.【資料遺失（低機率）／行為錯誤】設定匯入
- **位置**：
  - options_sync.rs:396-410：目標檔讀取失敗一律當成「沒有檔」，用來源整份覆蓋；只有讀取成功的分支才做 .bak（399）。
  - options_sync.rs:223-228：舊家族一律寫 `zh_TW`，但同一處註解說 1.11 以後是小寫；測試 488-490 把錯的結果寫死了。
  - launch.rs:536：26.x 的 options.txt 讀不出來時，會寫回一個只剩一行的檔案。
  - options_sync.rs:24-26 說圖形 API「強制 OpenGL」的註解已經過時。
- **情境 A**：Forge 1.8.9（Java 8，MS950）寫進含中文資源包名的 options.txt，再匯入到 1.8.9：讀不成 UTF-8，整份被覆蓋，沒有備份。
- **情境 B**：匯入到 1.12.2 後語言碼被寫成大寫 `zh_TW`。照程式自己的註解，1.11 以後應該是小寫，所以語言可能退回英文。

### 15.【行為錯誤】共享資料夾的 junction 用 `cmd /c mklink` 建立，失敗不報、壞了不修
- **位置**：launch.rs:495-510。
  - 結果全部 `let _` 丟掉。
  - `link.exists()` 會跟隨連結，所以懸空的 junction 被當成不存在，但 mklink 又因為同名而失敗。
  - instance 裡已經是實體資料夾的話，就永遠不會再連。
  - 路徑含 `&` 或 `%` 又沒有空白時，Rust 不加引號，會被 cmd 拆開。
- **情境**：某次 junction 沒建成，遊戲在 instance 裡建了真的 saves 資料夾。從此存檔分家，玩家換版本時以為世界不見了。
- **正確做法**：用 FSCTL_SET_REPARSE_POINT 建立並讀回驗證目標；壞了就修；實體資料夾有內容時合併並提示；任何失敗在啟動前回報。

### 16.【行為錯誤】有些設定改了不會完整生效
- **高效能顯示卡**：launch.rs:945-965 只寫登錄值、從不刪。玩家關掉開關，Java 仍然固定用高效能顯示卡。
- **圖形 API**：launch.rs:702-704 每次啟動都把 options.txt 的圖形 API 改回啟動器的設定。玩家在遊戲內改成 Vulkan，下次啟動被默默改回。

### 17.【行為錯誤】安裝完整性
- **非原子寫入**：version JSON、asset index、各種 profile、Forge universal jar 都直接 write（install.rs:46、127、391、490、499，ornithe.rs:112）。
- **該驗的雜湊沒驗**：
  - manifest 裡 version JSON 的 sha1 沒讀進來（meta.rs:25-33）。
  - asset index 的 sha1 有讀進來但沒用（meta.rs:72、install.rs:124-128）。
  - Java manifest 的 sha1 有讀進來但沒用（meta.rs:226、install.rs:206）。
  - Forge 安裝檔不驗（install.rs:427-440）。
  - 沒有給雜湊的檔案只要存在就相信（download.rs:39-47）。
- **完成標記之後不再檢查**：Java 只看完成標記（install.rs:165-167、529）。有標記之後，client jar、assets、Java 都不再驗（itest.rs:488-493）。
- **其他**：
  - 修復時先讀本機 JSON（install.rs:175-178），本機 JSON 壞了修復就一直失敗。
  - inheritsFrom 迴圈沒有上限（launch.rs:59-67）；其他三處都有 8 層上限。
  - C# 沒有「驗證 / 修復」按鈕。
- **情境**：
  - profile 寫到一半被中斷：C# 顯示「已安裝」，但每次 Play 都修復失敗，只能手動刪資料夾。
  - 防毒刪了 runtime 裡的一個 DLL：從此 Java 永遠起不來，沒有修復路徑。
  - 其他啟動器裝的 profile 沒有完成標記，第一次啟動一定要連網。

### 18.【體驗】
- **安裝進度不動**：「下載此版本」按鈕的進度永遠不動。MainWindow.axaml.cs:3607-3616 在 stderr 找「%」，但進度是印在 stdout 的 `[install] {json}`（itest.rs:260-267）。
- **編碼沒指定**：play 和 install 沒有指定 UTF-8（MainWindow.axaml.cs:441-447、3594-3598）；login、options-import、world-convert 都有，3929-3932 的註解也寫了不指定會亂碼。
- **下載全部循序**：約 4000 個 assets 一個接一個下載（install.rs:136-146），首次安裝很慢，也沒有檢查剩餘空間。
- **網路卡住時無說明**：每次 Play 都要連網檢查（玻璃 ETag，Ornithe 要兩次），逾時設定是連線 15 秒、讀取 60 秒（download.rs:14-15）。網路卡住時「啟動中…」可以停一兩分鐘，畫面沒有任何說明。
- **Forge 啟動慢**：每次 Forge 啟動都把每個模組的每個 class 讀一遍找前置（forge_deps.rs:73-109）。
- **崩潰判定太粗**：被玩家關掉或殺掉的遊戲也會跳崩潰對話框（MainWindow.axaml.cs:554）。
- **沒有停止按鈕**：卡在載入時只能用工作管理員結束，而這又會觸發第 11 項。
- **離線名稱不檢查**（3896-3901）：中文、空白、超過 16 字都照送。
- **暫存路徑寫死**：`C:\Temp\s1mp1e-jvm`（launch.rs:806、1007）。C: 不可寫時，TEMP 會指向不存在的資料夾，反而觸發它本來要避免的 AF_UNIX 崩潰。
- **診斷命令失效**：`itest perf` 還在找 `-Dfabric.addMods`（itest.rs:296-300），改成複製到 instance 之後永遠印不出模組。

### 19.【設計面】
C# 和 Rust 各寫了一套，而且已經不一致：

| 主題 | C# | Rust | 不一致處 |
|---|---|---|---|
| 已安裝判斷 | IsVersionInstalled（3410-3436）只看 JSON 在不在 | resolve_version_id 加完成標記 | 壞掉的安裝在 C# 顯示「已安裝」 |
| 記憶體上限 | 滑桿 [1, 總 GB]，警告線「總量 −2 GB」 | [1 GB, 實體 −1 GB]（launch.rs:650-657） | 上限與警告標準不同 |
| 伺服器位址 | 會處理 IPv6 中括號 | join_args（itest.rs:401-412）不會 | 1.20 以前的 `[::1]:25570` 變成 `--server [::1]:25570 --port 25565` |
| 「遊戲已開起來」標記 | 多了 `LAUNCHING` | 沒有 | 介面與遊玩時間判斷不同 |
| 崩潰判斷 | 結束碼 ≠ 0 或有報告路徑 | 90 秒規則 | 同一次結束兩邊結論可能不同 |
| 版本表 | SupportedVersions | GLASS_SHARED | 加上沒人用的 `itest list-versions`，共三份 |
| loader 規則 | IsForgeOnly 等函式 | is_fabric_loader | Rust 把 "vanilla" 當成 Fabric |
| 設定 schema | 一份 | 一份 | 各自一套「壞掉就搬走」 |

其他設計問題：
- **控制訊號和遊戲 log 混在同一條 stdout**。CrashDoctor.cs:67-74 的 regex 沒錨定，伺服器聊天裡出現「Crash report saved to: …\x.txt」，正常結束就會被當成崩潰。
- **itest 的結束碼就是遊戲的結束碼**（itest.rs:603），「沒啟動成功」和「遊戲回傳 1」分不出來。
- **錯誤大量被吞掉**：`let _ =` 散落在 itest.rs:511-528、launch.rs:491-541 等處。

## 3. 新版（Rust）應有的行為規格

### 版本清單與安裝
- **一份支援表**：隨玻璃 jar 一起簽章發佈，內容是「mc → 允許的 loader、玻璃 jar 與 sha256、Fabric loader 範圍、Java 規則」。UI 和核心都只讀這一份。
- **快取與驗證**：manifest、version JSON、asset index、Java manifest 都存本地快取並驗 sha1；離線時用快取。
- **下載流程**：每個檔案用 per-process 暫存名，驗完雜湊才 rename。JSON 一律原子寫入。並行數有上限（8–16），開始前先檢查剩餘空間，進度用結構化事件回報。
- **雜湊來源**：Mojang 檔案一律驗；Maven 檔案用伴隨的 `.sha1` / `.sha256`，沒有就標記「未驗證」並在 UI 顯示。會被執行的東西（玻璃、啟動器更新）一律驗簽章。
- **完成標記不是永久信任**：啟動時做快速檢查（大小），另外提供「驗證並修復」。
- **Fabric**：只選 stable loader；需要的 loader 範圍不夠時自動安裝新版，舊 profile 保留。
- **Forge**：只支援 1.8.9 / 1.12.2，安裝檔要驗。
- **inheritsFrom 合併**：有深度上限和迴圈偵測；每個支援的 profile 做函式庫清單的快照測試。
- **log4j**：套用 `logging.client`；log4j 低於 2.17 又沒有修補設定就不准啟動。

### Java
- **受管 runtime**：依 `javaVersion.component` 選（子層優先），這部分現行邏輯正確。
- **上下限**：LaunchWrapper 必須剛好是 8；其他是「≥ 需求且 ≤ 測過上限」；模組宣告的 `java` 範圍也要滿足。
- **自訂 Java**：讀 release 檔，或執行 `java -XshowSettings:properties -version` 取得版本與架構；讀不到就不用。
- **安裝**：runtime 安裝持有該 component 的跨程序鎖，可以修復。
- **開發用覆寫**：環境變數覆寫只在開發建置有效。
- **JVM 旗標**：依實際用到的 Java 決定。

### 啟動參數
- **規則求值**：features 全部視為 false，除了我們真正實作的（quick play、自訂解析度）；os.name / arch / version 都正確比對，x86 規則只符合 32 位元。
- **變數替換**：只替換一次；`version_type` 用 manifest 裡的 type。
- **永遠加上**：UTF-8 編碼屬性、log4j 設定、`-XX:ErrorFile=<instance>/crash-reports/hs_err_pid%p.log`。
- **使用者 JVM 參數**：只有一個 tokenizer；存檔時用 `java <參數> -version` 試跑驗證。現行的 -Xmx/-Xms 和 GC 衝突規則可以保留。
- **命令列太長**（超過約 8K 字元）：Java 9 以上改用 @argfile，裡面不放 token，啟動後刪掉。
- **非 ASCII 路徑**：Java 啟動器用系統 ANSI 字碼頁解讀命令列。路徑含字碼頁以外的字元時改用 8.3 短路徑；不行就在啟動前說明。
- **natives**：只解出本機架構，名稱已含 classifier 的不解，解到依內容命名的資料夾，失敗就是錯誤。
- **暫存資料夾**：用 `%LOCALAPPDATA%\S1mp1e\jvmtmp`，不寫死 `C:\`。
- **Quick Play 位址**：解析函式和 UI 共用，支援 IPv6。

### instance 與設定同步
- **共享清單寫在一處**：saves、resourcepacks、shaderpacks 用 junction 共享；options、servers.dat、config、screenshots、logs 各版本獨立。
- **junction**：用 API 建立並驗證，壞了就修，失敗在啟動前回報。
- **首次啟動種子**：沿用現行規則，改用位元組處理。
- **匯入設定**：
  - 持有版本鎖，遊戲在跑就拒絕。
  - 目標讀不出來就中止。
  - 寫入前保留 N 代備份。
  - 語言碼依版本：1.11 以後小寫。
- **啟動器擁有的選項**（圖形 API）：遊戲結束後讀回 options.txt 同步，或在 UI 明示「由啟動器決定」。
- **高效能顯示卡開關**：記錄哪些登錄值是我們寫的，關閉時只刪我們寫的。

### 效能套件
- **資料來源**：套件內容和 JVM 旗標來自同一份量測資料，鍵是 (mc, loader, Java)；沒量測過就不加，包括 Ornithe 的 ZGC。
- **單一判斷函式**：由一個函式回傳 `{jars, jvm_flags}`；兩者都是空的就不做崩潰判斷。
- **狀態可見可恢復**：停用狀態和原因在 UI 顯示，一鍵就能恢復。

### 崩潰判斷
- **結構化結果**：核心回傳結束碼、執行時間、視窗是否開過，以及分類：
  - 正常結束
  - 玩家中止
  - JVM 沒起來
  - loader 相依錯誤
  - 遊戲崩潰
  - 原生崩潰
  - 記憶體不足

  附上證據檔路徑。
- **停用效能套件的條件**：只有分類是「遊戲崩潰／原生崩潰」，而且證據檔提到套件 id 或 ZGC 時才停用；沒有證據時，下一次不帶套件重試一次比較。
- **UI 依分類顯示**：玩家中止不跳對話框；「啟動失敗」只用在視窗沒開起來的情況。
- **證據檔一律先遮蔽 token**，再給玩家看或分享。

### 並行
- **單一實例**：具名 mutex，第二次開啟就喚醒原本的視窗。
- **版本鎖**：每個版本一把跨程序鎖，核心持有到遊戲結束；所有會寫 instance、模組、options 的命令都要拿。鎖檔旁記 PID，UI 向核心查詢哪些版本在跑。
- **共享資源**：Java runtime 和 loader 的安裝各自有鎖；playtime 只有單一寫入者。
- **遊戲 session 不依附 UI**：UI 關掉後核心仍監看遊戲；重開 UI 能接回目前狀態。
- **更新、換遊戲資料夾、匯入設定**：都查「任何版本在跑」，不只看本視窗。

### 離線
- **網路類刷新失敗**：用快取的名稱和 UUID 啟動，標示「無法進正版伺服器」，不要換成離線名稱和 UUID。
- **錯誤分類**：連線失敗、逾時、5xx、429 是網路類；invalid_grant、401、403、XSTS 錯誤才是需要重新登入。
- **提早刷新**：token 剩不到 6 小時就先刷新。
- **完全離線**：已完整安裝的版本可直接啟動；所有線上檢查用 2–5 秒的短逾時、並行執行，而且不阻擋啟動。
- **離線名稱**：驗證 `[A-Za-z0-9_]{3,16}`。
- **Azure client id**：用自己註冊的；auth.rs:19 目前借用 Prism 的。

### 自我更新
- **來源**：GitHub Release 加上簽章清單（版本、檔名、大小、sha256），用內建公鑰驗證；安裝檔另外做 Authenticode 簽章並檢查發行者。
- **下載**：放到 `%LOCALAPPDATA%\S1mp1e\update`，驗證過才執行；不准降版；沒有驗證資料時改為開網頁，不自動安裝。
- **時機**：有遊戲在跑就延後；安裝程式不得強制結束核心；失敗可以回滾。

### 日誌與隱私
- **token 存放**：只存在認證管理員或 DPAPI 加密檔；config.json 和任何備份都不含 token。
- **輸出過濾**：轉送的遊戲輸出和核心自己的輸出一律過濾 `--accessToken`、`token:…:`、JWT 樣式。
- **1.8.9 的 Session ID 行**：由我們的模組或 log4j 過濾器遮掉。
- **hs_err 處理**：遊戲結束後遮蔽；「開啟報告」和「傳給我們」只給遮蔽後的副本。
- **啟動器自己的 log**：設大小上限並輪替；不上傳任何東西，除非玩家看過內容後自己確認。
- **UI 與核心的協定**：走獨立通道上的結構化事件；遊戲輸出只用來顯示和診斷，不從中解析控制訊號。

## 4. 可以直接沿用 / 不要直接搬

**可以沿用（已確認正確）**
- **download.rs**：`client()` 和 `download_file`（52-121）。要改的地方：`already_have` 改成串流計算雜湊。
- **config.rs**：`save()` 的原子寫入加重試（142-170），拿掉 171-176 的非原子退路。
- **launch.rs**：
  - 純函式與測試：`split_jvm_args`（630-645）、`effective_ram_mb`（650-657）、`java_major_of`（601-609），測試在 1185-1218。
  - `with_graphics_backend`（546-574），純函式加測試。
  - `offline_uuid`（234-241），和原版一致。
  - `sync_mods_dir`（384-433）、`priority_class`（933-939）。
  - `prefer_high_performance_gpu`（945-965），要補上刪除。
  - `resolve` 的函式庫合併規則（83-144）：key 含 classifier 和版本、Fabric/Ornithe 子層取代父層。要加深度上限和快照測試。
- **meta.rs**：`Rule::allows` 對 features 的處理（166-169）正確，只要修 arch 判斷。
- **install.rs**：
  - 依 component 選 Java 的邏輯。
  - `install_java` 的逐檔 sha1 加完成標記（191-233）。
  - `install_forge` 解析舊式安裝器（456-486）。
  - `looks_like_mod_jar`（330-335）。
  - `GLASS_SHARED` 這份資料，併入支援表。
- **ornithe.rs**：釘死 sha1 的資料表（36-69）、profile 改寫（81-121）、`ensure_stack`。
- **options_sync.rs**：純函式 `convert_key` / `LEGACY_KEYS`、`seeded_text` / `merged_text` / `converted_text`、`merge_json` 和它們的測試。語言碼分支要修，I/O 層要改成位元組處理。
- **perf.rs**：`PACK` 資料、`fetch`、`ensure_pack`、`report_blames_pack`、`user_sets_gc`、`PackState` / `revision`。

  > 修正 audit-01 §4：它把 `judge_exit` 列為可沿用，但依第 11 項，觸發條件必須先改。
- **forge_deps.rs**：從 class 常數池偵測前置、CDN 主機檢查。要加依大小和修改時間的快取。
- **其他**：
  - playtime.rs 的 `record_at`，要加鎖。
  - itest.rs 的 `version_lock` 原型。
  - auth.rs 的裝置碼登入流程。

**不要直接搬**
- `plan_launch` 整體（計算和副作用混在一起）。
- `extract_natives`、`setup_instance` 裡的 `cmd mklink`。
- `run_blocking` 的讀行方式，以及寫死的 `C:\Temp`。
- `custom_java_fits`。
- `resolve_version_id` 加 `install_fabric` 的「裝一次永不更新、`first()`」。
- `config::load()`。
- `has_jvm_flags`、itest 裡算 `pack_on` 的判斷、`judge_exit` 的「沒有證據也停用」。
- `ensure_glass`。
- 非原子寫入的安裝程式碼。
- `is_network_error` 和 `resolve_auth` 的離線退回。
- `join_args` 的位址解析。
- C# 端的 itest 文字協定解析，以及 `IsVersionInstalled`、`SupportedVersions`、`LoaderAllowed` 這些重複規則。
- UpdateChecker 的「有 digest 才驗」。
