//! The Mods page's state: which part is showing (installed / explore), the searches (debounced, paged, stale
//! answers dropped), filters and sorting of the installed list, select mode, and the detail being looked at.
//! Drawing lives in pages.rs; this file is the logic, so it can be tested without a window.

use crate::core::{Command, ModInfo, ModKind, ModOrigin, ModQuery, ModSort, ProjectView, SearchHit};
use std::collections::{BTreeSet, HashMap};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum Tab {
    #[default]
    Installed,
    Explore,
}

/// What the installed list shows (「全部／有更新／已停用／手動加入／不會載入／有問題」).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum Filter {
    #[default]
    All,
    Updates,
    Disabled,
    Manual,
    NotLoading,
    Problems,
}

impl Filter {
    pub const ALL: [Filter; 6] = [Filter::All, Filter::Updates, Filter::Disabled, Filter::Manual, Filter::NotLoading, Filter::Problems];
    pub fn name(self) -> &'static str {
        match self {
            Filter::All => "全部",
            Filter::Updates => "有更新",
            Filter::Disabled => "已停用",
            Filter::Manual => "手動加入",
            Filter::NotLoading => "不會載入",
            Filter::Problems => "有問題",
        }
    }
    pub fn keeps(self, m: &ModInfo) -> bool {
        match self {
            Filter::All => true,
            Filter::Updates => m.update.is_some(),
            Filter::Disabled => !m.enabled,
            Filter::Manual => m.origin == ModOrigin::Manual,
            Filter::NotLoading => m.enabled && !m.loads,
            Filter::Problems => !m.problems.is_empty() || m.copies > 1,
        }
    }
}

/// Order of the installed list (「名稱／最近加入／大小／有更新優先」).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum Order {
    #[default]
    Name,
    Recent,
    Size,
    UpdatesFirst,
}

impl Order {
    pub const ALL: [Order; 4] = [Order::Name, Order::Recent, Order::Size, Order::UpdatesFirst];
    pub fn name(self) -> &'static str {
        match self {
            Order::Name => "名稱",
            Order::Recent => "最近加入",
            Order::Size => "大小",
            Order::UpdatesFirst => "有更新優先",
        }
    }
}

pub fn kind_name(k: ModKind) -> &'static str {
    match k {
        ModKind::Mod => "模組",
        ModKind::ResourcePack => "資源包",
        ModKind::Shader => "光影",
    }
}

pub fn sort_name(s: ModSort) -> &'static str {
    match s {
        ModSort::Relevance => "相關性",
        ModSort::Downloads => "下載數",
        ModSort::Newest => "最新",
        ModSort::Updated => "最近更新",
    }
}

/// Modrinth categories by kind (id, 中文), the common ones first.
pub fn categories(k: ModKind) -> &'static [(&'static str, &'static str)] {
    match k {
        ModKind::Mod => &[
            ("optimization", "最佳化"),
            ("utility", "工具"),
            ("decoration", "裝飾"),
            ("adventure", "冒險"),
            ("technology", "科技"),
            ("magic", "魔法"),
            ("worldgen", "世界生成"),
            ("mobs", "生物"),
            ("storage", "儲存"),
            ("food", "食物"),
            ("equipment", "裝備"),
            ("transportation", "交通"),
            ("social", "社交"),
            ("library", "函式庫"),
        ],
        ModKind::ResourcePack => &[
            ("vanilla-like", "原版風格"),
            ("realistic", "寫實"),
            ("simplistic", "簡約"),
            ("combat", "PvP"),
            ("decoration", "裝飾"),
            ("themed", "主題"),
            ("tweaks", "微調"),
            ("utility", "實用"),
            ("16x", "16x"),
            ("32x", "32x"),
            ("64x", "64x"),
        ],
        ModKind::Shader => &[
            ("vanilla-like", "原版風格"),
            ("realistic", "寫實"),
            ("semi-realistic", "半寫實"),
            ("fantasy", "奇幻"),
            ("cartoon", "卡通"),
            ("potato", "低配電腦"),
            ("low", "低效能需求"),
            ("medium", "中效能需求"),
            ("high", "高效能需求"),
        ],
    }
}

/// What a row of the Mods page's menus does (the menu is built and read back by index).
#[derive(Clone, Debug, PartialEq)]
pub enum MenuAct {
    Filter(Filter),
    Order(Order),
    AllOn,
    AllOff,
    Dedupe,
    CheckUpdates,
    Sort(ModSort),
    CopyFrom(String),
    Refresh,
    Separator,
    /// 儲存為方案… / a profile to switch to / to forget
    SaveProfile,
    ApplyProfile(String),
    DeleteProfile(String),
}

#[derive(Default)]
pub struct ModsState {
    pub tab: Tab,
    /// the search field's text per part
    pub installed_query: String,
    pub explore_query: String,
    pub kind: ModKind,
    pub sort: ModSort,
    pub category: Option<String>,
    pub filter: Filter,
    pub order: Order,
    // ---- explore results
    pub hits: Vec<SearchHit>,
    pub total: u32,
    pub loading: bool,
    pub error: Option<String>,
    /// the query of the newest search sent (older answers are dropped)
    seq: u64,
    /// the query the shown results belong to (without seq / offset)
    shown: Option<ModQuery>,
    /// typed text waiting for the debounce: (text, when)
    typed: Option<(String, f32)>,
    // ---- select mode
    pub selecting: bool,
    pub selected: BTreeSet<String>,
    // ---- the detail sheet: the Modrinth project it shows, and what Modrinth said about it
    pub detail: Option<String>,
    pub project: Option<ProjectView>,
    /// translations by source text (None = asked, not back yet)
    pub translated: HashMap<String, Option<String>>,
    /// the open menu's rows
    pub menu: Vec<MenuAct>,
    /// the detail sheet's buttons, in order
    pub sheet_acts: Vec<SheetAct>,
}

/// What a detail sheet's button does.
#[derive(Clone, Debug, PartialEq)]
pub enum SheetAct {
    Cmd(Command),
    /// open a page in the browser (Modrinth, the source code)
    Url(String),
    Close,
}

/// Typing pauses this long before a search goes out.
pub const DEBOUNCE: f32 = 0.3;

impl ModsState {
    fn query(&self, offset: u32) -> ModQuery {
        ModQuery { seq: self.seq, text: self.explore_query.trim().to_string(), kind: self.kind, sort: self.sort, category: self.category.clone(), offset }
    }

    fn same(a: &ModQuery, b: &ModQuery) -> bool {
        a.text == b.text && a.kind == b.kind && a.sort == b.sort && a.category == b.category
    }

    /// A new search from the start (kind, sort or category changed, the explore part opened).
    pub fn search(&mut self) -> Command {
        self.seq += 1;
        self.loading = true;
        self.error = None;
        self.typed = None;
        Command::SearchMods(self.query(0))
    }

    /// The next page, when the list is scrolled near its end and there is more.
    pub fn more(&mut self) -> Option<Command> {
        if self.loading || self.hits.len() as u32 >= self.total || self.hits.is_empty() {
            return None;
        }
        self.loading = true;
        Some(Command::SearchMods(self.query(self.hits.len() as u32)))
    }

    /// The explore search field changed.
    pub fn typed(&mut self, text: String, now: f32) {
        if text != self.explore_query {
            self.explore_query = text.clone();
            self.typed = Some((text, now));
        }
    }

    /// Called every frame: a search once typing has paused.
    pub fn tick(&mut self, now: f32) -> Option<Command> {
        match &self.typed {
            Some((_, at)) if now - at >= DEBOUNCE => Some(self.search()),
            _ => None,
        }
    }

    /// Is a search waiting for its debounce (the UI keeps redrawing)?
    pub fn waiting(&self) -> bool {
        self.typed.is_some()
    }

    /// Results arrived: kept only if they answer the newest search.
    pub fn results(&mut self, query: ModQuery, hits: Vec<SearchHit>, total: u32, append: bool, error: Option<String>) -> bool {
        if query.seq != self.seq || !Self::same(&query, &self.query(0)) {
            return false;
        }
        self.loading = false;
        self.error = error;
        self.total = total;
        if append && self.shown.as_ref().is_some_and(|s| Self::same(s, &query)) {
            let have: BTreeSet<String> = self.hits.iter().map(|h| h.project.clone()).collect();
            self.hits.extend(hits.into_iter().filter(|h| !have.contains(&h.project)));
        } else if !append {
            self.hits = hits;
        }
        self.shown = Some(query);
        true
    }

    /// The installed list as shown: filtered by the filter and the search text, in the chosen order.
    pub fn visible<'a>(&self, mods: &'a [ModInfo]) -> Vec<&'a ModInfo> {
        let q = self.installed_query.trim().to_lowercase();
        let mut v: Vec<&ModInfo> = mods
            .iter()
            .filter(|m| self.filter.keeps(m))
            .filter(|m| {
                q.is_empty()
                    || m.name.to_lowercase().contains(&q)
                    || m.id.as_deref().is_some_and(|i| i.to_lowercase().contains(&q))
                    || m.file.to_lowercase().contains(&q)
            })
            .collect();
        match self.order {
            Order::Name => v.sort_by_cached_key(|m| m.name.to_lowercase()),
            Order::Recent => v.sort_by_key(|m| std::cmp::Reverse(m.added)),
            Order::Size => v.sort_by_key(|m| std::cmp::Reverse(m.size)),
            Order::UpdatesFirst => v.sort_by_cached_key(|m| (m.update.is_none(), m.name.to_lowercase())),
        }
        v
    }

    /// How many mods each filter would show (for the filter menu).
    pub fn counts(mods: &[ModInfo]) -> Vec<(Filter, usize)> {
        Filter::ALL.iter().map(|f| (*f, mods.iter().filter(|m| f.keeps(m)).count())).collect()
    }

    pub fn toggle_select(&mut self, file: &str) {
        if !self.selected.remove(file) {
            self.selected.insert(file.to_string());
        }
    }

    /// Leave select mode (and forget the selection).
    pub fn end_select(&mut self) {
        self.selecting = false;
        self.selected.clear();
    }

    /// The selection, keeping only files that are still there.
    pub fn selection(&self, mods: &[ModInfo]) -> Vec<String> {
        mods.iter().filter(|m| self.selected.contains(&m.file)).map(|m| m.file.clone()).collect()
    }
}

/// "1.2 MB", "860 KB".
pub fn size_text(bytes: u64) -> String {
    if bytes >= 1 << 20 {
        format!("{:.1} MB", bytes as f64 / (1u64 << 20) as f64)
    } else {
        format!("{} KB", bytes.div_ceil(1024))
    }
}

/// "1.2 萬", "350 萬", "1.3 億" (Modrinth download counts).
pub fn count_text(n: u64) -> String {
    match n {
        0..=9_999 => n.to_string(),
        10_000..=99_999_999 => {
            let w = n as f64 / 10_000.0;
            if w < 100.0 {
                format!("{:.1}萬", w).replace(".0萬", "萬")
            } else {
                format!("{}萬", w.round() as u64)
            }
        }
        _ => format!("{:.1}億", n as f64 / 100_000_000.0).replace(".0億", "億"),
    }
}

/// "剛剛", "5 分鐘前", "3 天前", "2 個月前", "1 年前".
pub fn ago_text(secs: u64, now: u64) -> String {
    let d = now.saturating_sub(secs);
    match d {
        0..=59 => "剛剛".into(),
        60..=3599 => format!("{} 分鐘前", d / 60),
        3600..=86_399 => format!("{} 小時前", d / 3600),
        86_400..=2_591_999 => format!("{} 天前", d / 86_400),
        2_592_000..=31_535_999 => format!("{} 個月前", d / 2_592_000),
        _ => format!("{} 年前", d / 31_536_000),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn m(name: &str, enabled: bool, update: bool, origin: ModOrigin, added: u64, size: u64) -> ModInfo {
        ModInfo {
            file: format!("{name}.jar"),
            name: name.into(),
            enabled,
            loads: enabled,
            update: update.then(|| "2".into()),
            origin,
            added,
            size,
            ..Default::default()
        }
    }

    #[test]
    fn searches_debounce_page_and_drop_stale_answers() {
        let mut s = ModsState::default();
        let Command::SearchMods(q0) = s.search() else { panic!() };
        assert!(s.loading && q0.offset == 0);
        s.typed("sod".into(), 1.0);
        assert!(s.tick(1.1).is_none(), "still typing");
        s.typed("sodium".into(), 1.2);
        let Some(Command::SearchMods(q1)) = s.tick(1.6) else { panic!() };
        assert_eq!(q1.text, "sodium");
        // the first search's answer arrives late: dropped
        assert!(!s.results(q0, vec![SearchHit::default()], 1, false, None));
        let hit = |p: &str| SearchHit { project: p.into(), ..Default::default() };
        assert!(s.results(q1.clone(), vec![hit("a"), hit("b")], 3, false, None));
        assert_eq!(s.hits.len(), 2);
        let Some(Command::SearchMods(q2)) = s.more() else { panic!() };
        assert_eq!(q2.offset, 2);
        assert!(s.more().is_none(), "one page at a time");
        assert!(s.results(q2, vec![hit("b"), hit("c")], 3, true, None));
        assert_eq!(s.hits.iter().map(|h| h.project.as_str()).collect::<Vec<_>>(), ["a", "b", "c"], "duplicates across pages dropped");
        assert!(s.more().is_none(), "all there");
    }

    #[test]
    fn installed_list_filters_searches_and_orders() {
        let mods = vec![
            m("Zeta", true, true, ModOrigin::Modrinth, 10, 5),
            m("alpha", false, false, ModOrigin::Manual, 30, 50),
            m("Beta", true, false, ModOrigin::Launcher, 20, 500),
        ];
        let mut s = ModsState::default();
        assert_eq!(s.visible(&mods).iter().map(|m| m.name.as_str()).collect::<Vec<_>>(), ["alpha", "Beta", "Zeta"]);
        s.order = Order::Recent;
        assert_eq!(s.visible(&mods)[0].name, "alpha");
        s.order = Order::Size;
        assert_eq!(s.visible(&mods)[0].name, "Beta");
        s.order = Order::UpdatesFirst;
        assert_eq!(s.visible(&mods)[0].name, "Zeta");
        s.filter = Filter::Disabled;
        assert_eq!(s.visible(&mods).len(), 1);
        s.filter = Filter::Manual;
        assert_eq!(s.visible(&mods)[0].name, "alpha");
        s.filter = Filter::All;
        s.installed_query = "ET".into();
        assert_eq!(s.visible(&mods).iter().map(|m| m.name.as_str()).collect::<Vec<_>>(), ["Zeta", "Beta"]);
        let c = ModsState::counts(&mods);
        assert_eq!(c[0], (Filter::All, 3));
        assert_eq!(c[1], (Filter::Updates, 1));
        s.toggle_select("Beta.jar");
        s.toggle_select("gone.jar");
        assert_eq!(s.selection(&mods), vec!["Beta.jar".to_string()]);
        s.end_select();
        assert!(s.selected.is_empty() && !s.selecting);
    }

    #[test]
    fn numbers_read_like_ios() {
        assert_eq!(size_text(3_400_000), "3.2 MB");
        assert_eq!(size_text(64_000), "63 KB");
        assert_eq!(count_text(9_999), "9999");
        assert_eq!(count_text(12_000), "1.2萬");
        assert_eq!(count_text(3_500_000), "350萬");
        assert_eq!(count_text(130_000_000), "1.3億");
        assert_eq!(count_text(200_000_000), "2億");
        assert_eq!(ago_text(100, 130), "剛剛");
        assert_eq!(ago_text(0, 7_200), "2 小時前");
        assert_eq!(ago_text(0, 3 * 86_400), "3 天前");
    }
}
