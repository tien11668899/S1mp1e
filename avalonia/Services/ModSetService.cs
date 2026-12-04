using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Text.Json;
using System.Threading.Tasks;

namespace S1mp1e.Services;

/// <summary>
/// 推薦組合：repo 裡的 <c>glass-mods/modset-&lt;mc&gt;.json</c>（scripts/make-modset.ps1 產生），也就是液態玻璃 jar 實際測過的那一組模組和
/// 確切版本。開遊戲前，啟動核心（src-tauri/src/default_mods.rs）會照這份清單補齊模組、把版本對齊，並把清單快取成
/// <c>s1mp1e-mods/modset-&lt;mc&gt;.json</c>；這裡讀同一個檔案，讓模組列表的更新檢查和「全部更新」對這些模組只提供清單上的版本，
/// 不會再把它們升到 S1mp1e 沒測過的新版（2026-12-04：全部更新把 Sodium 換成 0.9.3，按過的人和複製這組模組的朋友一進世界就崩潰）。
/// </summary>
public static class ModSetService
{
    private const string BaseUrl = "https://raw.githubusercontent.com/tien11668899/S1mp1e/main/glass-mods";

    /// <summary>清單上的一個模組。<paramref name="Version"/> 是 Modrinth 的版本 id。</summary>
    public sealed record Entry(string Id, string Name, string Slug, string Project, string Version, string VersionNumber,
        string File, string Sha512);

    private static readonly HttpClient Http = CreateClient();

    private static HttpClient CreateClient()
    {
        var h = new HttpClient { Timeout = TimeSpan.FromSeconds(10) };
        h.DefaultRequestHeaders.UserAgent.ParseAdd("S1mp1e-Launcher");
        return h;
    }

    public static string CachePath(string mcDir, string mc) => Path.Combine(mcDir, "s1mp1e-mods", $"modset-{mc}.json");

    /// <summary>從 repo 更新快取（ETag，沒變只是一個 304）。離線或出錯時保留原本的快取；repo 沒有這個版本的清單（404）時刪掉快取。不會丟例外。</summary>
    public static async Task RefreshAsync(string mcDir, string mc)
    {
        try
        {
            var cache = CachePath(mcDir, mc);
            var etagPath = cache + ".etag";
            using var req = new HttpRequestMessage(HttpMethod.Get, $"{BaseUrl}/modset-{mc}.json");
            if (File.Exists(cache) && File.Exists(etagPath))
            {
                var tag = File.ReadAllText(etagPath).Trim();
                if (tag.Length > 0) req.Headers.TryAddWithoutValidation("If-None-Match", tag);
            }
            using var resp = await Http.SendAsync(req).ConfigureAwait(false);
            if (resp.StatusCode == HttpStatusCode.NotModified) return;
            if (resp.StatusCode == HttpStatusCode.NotFound)
            {
                TryDelete(cache);
                TryDelete(etagPath);
                return;
            }
            if (!resp.IsSuccessStatusCode) return;
            var body = await resp.Content.ReadAsByteArrayAsync().ConfigureAwait(false);
            if (Parse(body, mc) is null) return;
            Directory.CreateDirectory(Path.GetDirectoryName(cache)!);
            // 暫存檔名和啟動核心的（.json.part）不同：兩邊同時更新也不會寫到同一個暫存檔
            var tmp = cache + ".uipart";
            await File.WriteAllBytesAsync(tmp, body).ConfigureAwait(false);
            File.Move(tmp, cache, overwrite: true);
            var etag = resp.Headers.ETag?.ToString();
            if (!string.IsNullOrEmpty(etag)) File.WriteAllText(etagPath, etag);
            else TryDelete(etagPath);
        }
        catch { /* 離線、檔案被占用：沿用快取 */ }
    }

    /// <summary>快取的清單，以 Modrinth 專案 id 為鍵；沒有清單時 null。</summary>
    public static IReadOnlyDictionary<string, Entry>? Load(string mcDir, string mc)
    {
        try
        {
            var p = CachePath(mcDir, mc);
            return File.Exists(p) ? Parse(File.ReadAllBytes(p), mc) : null;
        }
        catch { return null; }
    }

    private static Dictionary<string, Entry>? Parse(byte[] json, string mc)
    {
        try
        {
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (!root.TryGetProperty("format", out var f) || f.GetInt32() != 1) return null;
            if (!root.TryGetProperty("mc", out var m) || m.GetString() != mc) return null;
            if (!root.TryGetProperty("mods", out var mods) || mods.ValueKind != JsonValueKind.Array) return null;
            var map = new Dictionary<string, Entry>(StringComparer.OrdinalIgnoreCase);
            foreach (var e in mods.EnumerateArray())
            {
                string S(string k) => e.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? "" : "";
                var project = S("project");
                if (project.Length == 0) continue;
                map[project] = new Entry(S("id"), S("name"), S("slug"), project, S("version"), S("version_number"), S("file"), S("sha512"));
            }
            return map.Count > 0 ? map : null;
        }
        catch { return null; }
    }

    private static void TryDelete(string p)
    {
        try { File.Delete(p); } catch { }
    }
}
