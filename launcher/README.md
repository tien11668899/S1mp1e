# S1mp1e 啟動器（Rust + wgpu）

S1mp1e 的 Minecraft 啟動器。介面與動畫照 iOS 26 的實際數值做出來；液態玻璃是自己寫的 WGSL。

> NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.

## 建置

需要 Rust stable，以及 Windows 10 SDK（`build.rs` 用 `rc.exe` 嵌入圖示、版本資訊和應用程式清單）。

```powershell
cargo build --release                      # target\release\s1mp1e.exe
cargo test --release                       # 全部測試
cargo build --release --features devtools  # 開發用：讀 S1MP1E_* 測試開關
```

正式版請用 `scripts\build-release.ps1`，詳見 [docs/release.md](docs/release.md)。

## 程式碼規範

- `rustfmt.toml`：寬度 160。提交前先跑 `cargo fmt`。
- `Cargo.toml` 的 `[lints]`：正式程式碼裡不能用 `unwrap` / `expect`、不能 print；每個 `unsafe` 都要寫 `// SAFETY:` 說明。`cargo clippy --all-targets` 必須零警告。
- 錯誤一律回傳給呼叫端，最後以中文訊息給玩家。真的發生 panic 時：
  - 寫入 `%LOCALAPPDATA%\S1mp1e\launcher\logs\crash-*.txt`（已遮蔽登入資料）。
  - 背景工作 panic：核心改送「失敗」訊息，不會卡在「準備中」。
  - 介面或核心執行緒 panic：顯示錯誤視窗後關閉。

## 測試開關（只在 `devtools` 版有效）

`S1MP1E_FAKE`（不用核心、用範例資料）、`S1MP1E_SHOT=<png>`（存下自己的畫面後結束）、`S1MP1E_PAGE=0..4`、`S1MP1E_OPEN=<狀態>`（例如 `world-sheet`、`explore-down`）、`S1MP1E_SIZE=寬x高`、`S1MP1E_LIGHT` / `S1MP1E_DARK`、`S1MP1E_SEQ`、`S1MP1E_SCRIPT`（逐幀錄製，用來和 iOS 比對）等等，完整清單在 `src/main.rs` 和 `src/dev.rs`。

正式版不讀任何 `S1MP1E_*` 開關。唯一的例外是 `S1MP1E_BACKEND=dx12|vulkan`，給顯示卡驅動有問題時用。

## 文件

- [docs/core.md](docs/core.md)：核心的架構、資料位置、安全設計
- [docs/mods-page.md](docs/mods-page.md)：模組頁
- [docs/release.md](docs/release.md)：發佈流程，以及只有開發者能做的步驟
- `docs/audit-*.md`：重寫前對舊啟動器的稽核

## 授權

MIT（見 `../LICENSE`）。第三方套件的授權由 `scripts\third-party-notices.ps1` 產生，會跟著安裝檔一起安裝，在「設定 → 關於 → 開放原始碼授權」可以打開。
