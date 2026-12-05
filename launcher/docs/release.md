# 發佈新版啟動器

`launcher\scripts\build-release.ps1` 會從檢查一路做到簽好章的安裝檔，**不會** commit、push 或上傳任何東西。
發佈之前有幾件事只有你能做（需要你的帳號）。

## 只做一次：S1mp1e 自己的 Microsoft 登入 App

目前的登入沿用舊啟動器的做法，用的是 **PrismLauncher 的公開 client id**。自己電腦上用沒問題，但公開發佈的啟動器不能用別的專案的 App：登入畫面會顯示 PrismLauncher，也違反 Microsoft 身分平台與 Prism 的使用條件。

1. 到 [Azure 入口網站](https://portal.azure.com) →「應用程式註冊」→「新增註冊」
   - 名稱：`S1mp1e`
   - 支援的帳戶類型：**僅限個人 Microsoft 帳戶**
   - 重新導向 URI：留空
2. 建好後到「驗證」，把「允許公用用戶端流程」設為**是**（裝置代碼登入需要）。
3. 複製「應用程式（用戶端）識別碼」，這是一個 GUID。
4. 向 Mojang 申請讓這個 App 使用 Minecraft 服務 API：[aka.ms/mce-reviewappid](https://aka.ms/mce-reviewappid)。核准前，登入會在最後一步收到 403（Invalid app registration）。
5. 核准後，建置時設定環境變數（不寫進程式碼）：
   ```powershell
   $env:S1MP1E_MSA_CLIENT_ID = '<剛剛的 GUID>'
   ```

已經登入的帳號：舊的登入是 Prism 的 App 發的，換成 S1mp1e 自己的 App 之後，第一次刷新會失敗，啟動器會請玩家重新登入一次。這是正常的。

## 每次發佈

1. 確認 `launcher\Cargo.toml` 的 `version` 已經提高。舊啟動器只會更新到更高的版本號，目前最新公開版是 0.2.13。
2. 液態玻璃 jar 或推薦組合有改過的話，先重簽清單：
   ```powershell
   launcher\target-release\release\s1mp1e-sign.exe manifest glass-mods
   ```
3. 建置：
   ```powershell
   $env:S1MP1E_MSA_CLIENT_ID = '<GUID>'
   powershell -File launcher\scripts\build-release.ps1
   ```
   腳本會依序：檢查 `glass-mods` 和簽章清單一致 → 跑全部測試 → clippy → 建置正式版（不含測試開關，警告視為錯誤）→ 產生 `THIRD-PARTY-NOTICES.txt` → 打包安裝檔 → 用你的開發者金鑰簽 `S1mp1e-Setup-<版本>.exe.sig`。
4. **先把 `glass-mods`（jar、`manifest.json`、`manifest.json.sig`）commit 並 push 到 main。** 新啟動器只信任簽過章的清單。清單不在 main 上，新玩家會沒有液態玻璃。
5. 在 GitHub 建立 release，tag 用 `v<版本>`，同時附上**兩個**檔案：
   - `S1mp1e-Setup-<版本>.exe`
   - `S1mp1e-Setup-<版本>.exe.sig`

   少了 `.sig`，新啟動器的自動更新會拒絕安裝。舊啟動器（0.2.x）看不到簽章，會直接更新到這一版。
6. Release 說明裡加上：
   > NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.

## 安裝檔做了什麼

- 安裝在使用者自己的資料夾（`%LOCALAPPDATA%\Programs\S1mp1e`），不需要系統管理員權限，所以自動更新可以安靜地升級。
- AppId 和舊啟動器相同，所以會直接取代舊版。舊版的 200 多個 .NET 檔案，會先由舊版自己的解除安裝程式移除。設定、帳號、遊玩時間、遊戲資料夾都不在程式資料夾裡，不會被動到。
- 一律透過 `explorer.exe` 啟動，避開 Redirection Guard。啟動器自己如果發現被 Redirection Guard 啟動，也會改由 Explorer 重開。
- 會一起安裝 `worldconv.jar`（世界版本轉換）、`THIRD-PARTY-NOTICES.txt`（設定 → 關於 → 開放原始碼授權）和 `LICENSE.txt`。

## 還沒有的

- **程式碼簽章（Authenticode）**：沒有憑證，SmartScreen 會先跳「Windows 已保護您的電腦」，要按「其他資訊 → 仍要執行」。這和舊版一樣。買了憑證以後，在打包安裝檔之後加上 `signtool sign`，並且同時簽 exe 和安裝檔。
- **Microsoft Store**：如果要上架商店，還需要 MSIX 包裝、Partner Center 帳號和隱私權政策，這份流程沒有涵蓋。
