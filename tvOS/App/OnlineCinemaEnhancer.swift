import Foundation

/// 在线单集补充剧照与简介。
struct OnlineEpisodeArtwork: Hashable, Sendable {
    let episodeNumber: Int
    let title: String
    let overview: String
    let stillURL: URL?
    let runtimeMinutes: Int?
    let airDate: String?
}

/// 通过内置免费 TMDB + Bangumi 为在线详情页补齐的影院级元数据。
struct OnlineEnrichedMetadata: Hashable, Sendable {
    let backdropURL: URL?
    let logoURL: URL?
    let rating: Double?
    let runtimeMinutes: Int?
    let releaseDate: String?
    let contentRating: String?
    let genres: [String]
    let overview: String?
    let director: String?
    let cast: [LocalCastMember]
    let episodeArtwork: [Int: OnlineEpisodeArtwork]

    init(
        backdropURL: URL?,
        logoURL: URL?,
        rating: Double?,
        runtimeMinutes: Int?,
        releaseDate: String?,
        contentRating: String?,
        genres: [String],
        overview: String?,
        director: String? = nil,
        cast: [LocalCastMember],
        episodeArtwork: [Int: OnlineEpisodeArtwork]
    ) {
        self.backdropURL = backdropURL
        self.logoURL = logoURL
        self.rating = rating
        self.runtimeMinutes = runtimeMinutes
        self.releaseDate = releaseDate
        self.contentRating = contentRating
        self.genres = genres
        self.overview = overview
        self.director = director
        self.cast = cast
        self.episodeArtwork = episodeArtwork
    }

    var hasAnyEpisodeStill: Bool {
        episodeArtwork.values.contains { $0.stillURL != nil }
    }

    /// 将当前线路的所有单集解析到对应的 TMDB 单集剧照/元数据：
    /// 优先按提取出的集号精确匹配；若站源采用跨季累计集号（如第 5 季标为 第49集…第60集），
    /// 在精确匹配全部落空且归零偏移后可覆盖至少半数剧集时自动按偏移对齐到当季 `1...N`。
    func resolvedEpisodeArtwork(for episodes: [Episode]) -> [URL: OnlineEpisodeArtwork] {
        guard !episodeArtwork.isEmpty, !episodes.isEmpty else { return [:] }
        var direct: [URL: OnlineEpisodeArtwork] = [:]
        var extracted: [(episode: Episode, number: Int)] = []
        extracted.reserveCapacity(episodes.count)

        for ep in episodes {
            guard let num = OnlineMetadataEnricher.extractEpisodeNumber(from: ep.name) else { continue }
            extracted.append((ep, num))
            if let art = episodeArtwork[num] {
                direct[ep.id] = art
            }
        }
        if !direct.isEmpty {
            return direct
        }

        guard let minNum = extracted.map(\.number).min(), minNum > 1 else {
            return [:]
        }
        var shifted: [URL: OnlineEpisodeArtwork] = [:]
        for entry in extracted {
            let normalized = entry.number - minNum + 1
            if let art = episodeArtwork[normalized] {
                shifted[entry.episode.id] = art
            }
        }
        let threshold = max(1, (extracted.count + 1) / 2)
        return shifted.count >= threshold ? shifted : [:]
    }
}

/// 在线影片收藏条目（同步自 Mac 端「收藏」功能）。
struct OnlineFavoriteItem: Codable, Hashable, Identifiable, Sendable {
    let title: CatalogTitle
    let note: String
    let favoritedAt: Date

    var id: Int { title.id }
}

/// 在线影片收藏存储（持久化于 UserDefaults，按最近收藏倒序，上限 200 部）。
@MainActor
final class OnlineFavoritesStore: ObservableObject {
    static let shared = OnlineFavoritesStore()

    private let defaults: UserDefaults
    private let key: String
    private static let maxEntries = 200

    @Published private(set) var items: [OnlineFavoriteItem] = []

    init(defaults: UserDefaults = .standard, key: String = "atp.tv.online.favorites.v1") {
        self.defaults = defaults
        self.key = key
        if let data = defaults.data(forKey: key),
           let decoded = try? JSONDecoder().decode([OnlineFavoriteItem].self, from: data) {
            self.items = decoded.sorted { $0.favoritedAt > $1.favoritedAt }
        }
    }

    func isFavorited(titleID: Int) -> Bool {
        items.contains { $0.title.id == titleID }
    }

    @discardableResult
    func toggle(title: CatalogTitle, note: String = "") -> Bool {
        if let index = items.firstIndex(where: { $0.title.id == title.id }) {
            items.remove(at: index)
            persist()
            return false
        }
        let cleanedNote = note.trimmingCharacters(in: .whitespacesAndNewlines)
        let entry = OnlineFavoriteItem(title: title, note: cleanedNote, favoritedAt: Date())
        items.insert(entry, at: 0)
        if items.count > Self.maxEntries {
            items = Array(items.prefix(Self.maxEntries))
        }
        persist()
        return true
    }

    func remove(titleID: Int) {
        items.removeAll { $0.title.id == titleID }
        persist()
    }

    func clearAll() {
        items = []
        defaults.removeObject(forKey: key)
    }

    private func persist() {
        if let data = try? JSONEncoder().encode(items) {
            defaults.set(data, forKey: key)
        }
    }
}

/// 在线搜索历史存储（持久化于 UserDefaults，重启保留，上限 10 条）。
@MainActor
final class OnlineSearchHistoryStore: ObservableObject {
    static let shared = OnlineSearchHistoryStore()

    private let defaults: UserDefaults
    private let key: String
    private static let maxEntries = 10

    @Published private(set) var queries: [String] = []

    init(defaults: UserDefaults = .standard, key: String = "atp.tv.online.searchHistory.v1") {
        self.defaults = defaults
        self.key = key
        self.queries = defaults.stringArray(forKey: key) ?? []
    }

    func record(_ rawQuery: String) {
        let query = rawQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return }
        queries.removeAll { $0.caseInsensitiveCompare(query) == .orderedSame }
        queries.insert(query, at: 0)
        if queries.count > Self.maxEntries {
            queries = Array(queries.prefix(Self.maxEntries))
        }
        defaults.set(queries, forKey: key)
    }

    func remove(_ query: String) {
        queries.removeAll { $0 == query }
        defaults.set(queries, forKey: key)
    }

    func clearAll() {
        queries = []
        defaults.removeObject(forKey: key)
    }
}

/// 在线播放秒级进度与已看状态存储（独立压缩存于 UserDefaults，预算严格控制，与本地片库共享总空间）。
@MainActor
final class OnlineWatchStore: ObservableObject {
    static let shared = OnlineWatchStore()

    private let defaults: UserDefaults
    private let key: String
    private static let maxEntries = 400

    @Published private(set) var states: [String: CompactWatchEntry] = [:]

    init(defaults: UserDefaults = .standard, key: String = "atp.tv.online.watchStates.v1") {
        self.defaults = defaults
        self.key = key
        if let data = defaults.data(forKey: key),
           let decoded = try? JSONDecoder().decode([String: CompactWatchEntry].self, from: data) {
            self.states = decoded
        }
    }

    static func progressKey(titleID: Int, episodeMatchingName: String) -> String {
        StableFileHash.shortKey(for: "online:\(titleID):\(episodeMatchingName)")
    }

    func state(titleID: Int, episode: Episode) -> LocalWatchState? {
        states[Self.progressKey(titleID: titleID, episodeMatchingName: episode.matchingName)]?.expanded
    }

    func recordProgress(titleID: Int, episode: Episode, position: Double, duration: Double) {
        let k = Self.progressKey(titleID: titleID, episodeMatchingName: episode.matchingName)
        let existing = states[k]?.expanded
        let reachedEnd = LocalWatchState.shouldMarkWatched(position: position, duration: duration)
        let isWatched = reachedEnd || (existing?.isWatched == true && position < 5)
        let updated = LocalWatchState(
            positionSeconds: reachedEnd ? 0 : position,
            durationSeconds: max(duration, existing?.durationSeconds ?? 0),
            isWatched: isWatched,
            updatedAt: Date()
        )
        states[k] = CompactWatchEntry(from: updated)
        persist()
    }

    func toggleWatched(titleID: Int, episode: Episode) {
        let k = Self.progressKey(titleID: titleID, episodeMatchingName: episode.matchingName)
        let current = states[k]?.expanded
        let updated = LocalWatchState(
            positionSeconds: 0,
            durationSeconds: current?.durationSeconds ?? 0,
            isWatched: !(current?.isWatched ?? false),
            updatedAt: Date()
        )
        states[k] = CompactWatchEntry(from: updated)
        persist()
    }

    func clearAll() {
        states = [:]
        defaults.removeObject(forKey: key)
    }

    private func persist() {
        if states.count > Self.maxEntries {
            let trimmed = states.sorted { $0.value.t > $1.value.t }.prefix(Self.maxEntries)
            states = Dictionary(uniqueKeysWithValues: trimmed.map { ($0.key, $0.value) })
        }
        if let data = try? JSONEncoder().encode(states) {
            defaults.set(data, forKey: key)
        }
    }
}

/// 在线详情页静默元数据增强器：利用内置免费 TMDB Key（辅以 Bangumi）为可可影视/英文补充源补齐
/// 高清 Fanart 背景图、16:9 单集剧照、单集标题简介与演职员圆形头像。
actor OnlineMetadataEnricher {
    static let shared = OnlineMetadataEnricher()

    private struct CacheEntry {
        let metadata: OnlineEnrichedMetadata
        let hasDetailContext: Bool
        let cachedAt: Date
    }

    private var networkConfig = ScraperNetworkConfig()
    private var preferredTMDBBase: String?
    private var session: URLSession
    private var cache: [Int: CacheEntry] = [:]

    init() {
        self.session = URLSession(configuration: ScraperNetworkConfig().makeSessionConfiguration(
            requestTimeout: 8,
            resourceTimeout: 16,
            allowProxyFailover: true
        ))
    }

    func updateNetworkConfig(_ config: ScraperNetworkConfig) {
        guard networkConfig != config else { return }
        networkConfig = config
        preferredTMDBBase = nil
        cache.removeAll()
        session = URLSession(configuration: config.makeSessionConfiguration(
            requestTimeout: 8,
            resourceTimeout: 16,
            allowProxyFailover: true
        ))
    }

    func cached(titleID: Int) -> OnlineEnrichedMetadata? {
        cache[titleID]?.metadata
    }

    func clearCacheForTest() {
        cache.removeAll()
    }

    /// 测试辅助：模拟首页/播放记录预热阶段以 `detail: nil` 写入缓存，用于回归验证缓存不被电影条目污染。
    func seedCacheForTest(titleID: Int, metadata: OnlineEnrichedMetadata, hasDetailContext: Bool, cachedAt: Date = .now) {
        cache[titleID] = CacheEntry(metadata: metadata, hasDetailContext: hasDetailContext, cachedAt: cachedAt)
    }

    func enrich(title: CatalogTitle, detail: CatalogDetail?, tmdbKeyOverride: String? = nil) async -> OnlineEnrichedMetadata? {
        let hasDetail = (detail != nil)
        let tags = detail?.tags ?? []
        let parsed = Self.parseOnlineTitle(title.name, tags: tags)
        let episodeCount = detail?.lines.map(\.episodes.count).max() ?? 1
        let subtitleSuggestsSeries = Self.subtitleIndicatesSeries(title.subtitle)
        let isLikelySeries = parsed.season != nil || episodeCount > 1 || subtitleSuggestsSeries
        let preferredCountry = Self.extractPreferredCountryCode(from: title.name, tags: tags, subtitle: title.subtitle)

        if let entry = cache[title.id] {
            if !hasDetail {
                return entry.metadata
            }
            if !isLikelySeries {
                return entry.metadata
            }
            // 多集剧集必须优先拿到带单集剧照的结果：禁止 detail==nil 预热缓存的电影/空剧照条目阻断详情页补全
            if entry.metadata.hasAnyEpisodeStill {
                return entry.metadata
            }
            if entry.hasDetailContext && Date().timeIntervalSince(entry.cachedAt) < 90 {
                return entry.metadata
            }
        }

        let apiKey = MetadataScraper.resolvedTMDBKey(override: tmdbKeyOverride)
        guard !apiKey.isEmpty else { return nil }

        let primaryResult: OnlineEnrichedMetadata?
        if isLikelySeries {
            if let tv = await fetchTVEnrichment(
                query: parsed.cleanTitle,
                season: parsed.season ?? 1,
                year: parsed.year,
                preferredCountry: preferredCountry,
                apiKey: apiKey
            ) {
                primaryResult = tv
            } else {
                primaryResult = await fetchMovieEnrichment(query: parsed.cleanTitle, year: parsed.year, apiKey: apiKey)
            }
        } else {
            if let movie = await fetchMovieEnrichment(query: parsed.cleanTitle, year: parsed.year, apiKey: apiKey) {
                primaryResult = movie
            } else {
                primaryResult = await fetchTVEnrichment(
                    query: parsed.cleanTitle,
                    season: 1,
                    year: parsed.year,
                    preferredCountry: preferredCountry,
                    apiKey: apiKey
                )
            }
        }

        var result = primaryResult
        let needsSeriesFallback = isLikelySeries && !(result?.hasAnyEpisodeStill ?? false)
        if result == nil || needsSeriesFallback {
            let fallbacks = Self.fallbackSearchCandidates(for: title.name, tags: tags, parsed: parsed)
            for candidate in fallbacks {
                let targetSeason = candidate.season ?? parsed.season ?? 1
                let requireSeasonMatch = (candidate.season ?? 0) > 1
                if let tv = await fetchTVEnrichment(
                    query: candidate.query,
                    season: targetSeason,
                    year: parsed.year,
                    preferredCountry: preferredCountry,
                    apiKey: apiKey,
                    requireSeasonEpisodes: requireSeasonMatch
                ) {
                    if tv.hasAnyEpisodeStill || result == nil {
                        result = tv
                        if tv.hasAnyEpisodeStill {
                            break
                        }
                    }
                }
            }
        }

        if let result {
            // 若已有带剧照的完整缓存，不让无 detail 的降级结果反向覆盖
            if let existing = cache[title.id], existing.metadata.hasAnyEpisodeStill && !result.hasAnyEpisodeStill {
                return existing.metadata
            }
            cache[title.id] = CacheEntry(metadata: result, hasDetailContext: hasDetail, cachedAt: .now)
        }
        return result
    }

    static func subtitleIndicatesSeries(_ subtitle: String) -> Bool {
        guard !subtitle.isEmpty else { return false }
        let pattern = #"(?:更新至|全\s*\d+\s*[集话話]|\d+\s*[集话話]全|第\s*\d+\s*[集话話季]|美剧|英剧|韩剧|日剧|泰剧|国产剧|港剧|台剧|番剧|连载)"#
        return subtitle.range(of: pattern, options: .regularExpression) != nil
    }

    /// 从标题地域版本后缀（如「美版」「英版」「韩版」）或片源地区标签（如「美国」「英国」）提取 ISO-3166-1 国家码，用于精准区分同名翻拍剧。
    static func extractPreferredCountryCode(from raw: String, tags: [String] = [], subtitle: String = "") -> String? {
        let titleRules: [(pattern: String, code: String)] = [
            (#"(?:美版|美国版|北美版)"#, "US"),
            (#"(?:英版|英国版)"#, "GB"),
            (#"(?:日版|日本版)"#, "JP"),
            (#"(?:韩版|韩国版|韩国篇)"#, "KR"),
            (#"(?:港版|香港版)"#, "HK"),
            (#"(?:台版|台湾版)"#, "TW"),
            (#"(?:国产版|内地版|中国版|大陆版)"#, "CN"),
            (#"(?:泰版|泰国版)"#, "TH"),
            (#"(?:俄版|俄罗斯版)"#, "RU"),
            (#"(?:法版|法国版)"#, "FR"),
            (#"(?:德版|德国版)"#, "DE"),
            (#"(?:西版|西班牙版)"#, "ES"),
            (#"(?:澳版|澳洲版)"#, "AU"),
            (#"(?:加版|加拿大版)"#, "CA")
        ]
        let normalizedTitle = raw.precomposedStringWithCanonicalMapping
        for rule in titleRules where normalizedTitle.range(of: rule.pattern, options: .regularExpression) != nil {
            return rule.code
        }

        let tagRules: [(keywords: [String], code: String)] = [
            (["美国", "美剧"], "US"),
            (["英国", "英剧"], "GB"),
            (["日本", "日剧", "日漫"], "JP"),
            (["韩国", "韩剧"], "KR"),
            (["中国香港", "香港", "港剧"], "HK"),
            (["中国台湾", "台湾", "台剧"], "TW"),
            (["中国大陆", "大陆", "内地", "中国", "国产", "国漫"], "CN"),
            (["泰国", "泰剧"], "TH"),
            (["俄罗斯", "俄剧"], "RU"),
            (["法国", "法剧"], "FR"),
            (["德国", "德剧"], "DE"),
            (["西班牙", "西剧"], "ES"),
            (["加拿大"], "CA"),
            (["澳大利亚", "澳洲"], "AU"),
            (["印度"], "IN"),
            (["意大利"], "IT")
        ]
        let pool = tags + (subtitle.isEmpty ? [] : [subtitle])
        for entry in pool {
            let trimmed = entry.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }
            for rule in tagRules where rule.keywords.contains(where: { trimmed.contains($0) }) {
                return rule.code
            }
        }
        return nil
    }

    /// 剥离在线标题里的「第一季」「第二十季」「美版」「合集篇」「动画版」「英文版」等尾缀，提取干净片名与季号。
    static func parseOnlineTitle(_ raw: String, tags: [String]) -> (cleanTitle: String, season: Int?, year: Int?) {
        var name = raw.precomposedStringWithCanonicalMapping
        var season: Int?

        if let cnRegex = try? NSRegularExpression(pattern: #"[\(（\[]?\s*第\s*([零〇一二两三四五六七八九十百]+)\s*季\s*[\)）\]]?"#) {
            let ns = NSRange(name.startIndex..<name.endIndex, in: name)
            if let m = cnRegex.firstMatch(in: name, range: ns),
               let gr = Range(m.range(at: 1), in: name),
               let num = parseChineseNumber(String(name[gr])),
               num > 0, num <= 100 {
                season = num
                if let full = Range(m.range, in: name) {
                    name.removeSubrange(full)
                }
            }
        }
        if season == nil, let regex = try? NSRegularExpression(pattern: #"(?i)[\(（\[]?\s*(?:第\s*(\d{1,2})\s*季|season\s*(\d{1,2})|(?<![A-Za-z])S0?(\d{1,2})(?!\d))\s*[\)）\]]?"#) {
            let ns = NSRange(name.startIndex..<name.endIndex, in: name)
            if let m = regex.firstMatch(in: name, range: ns) {
                for g in 1...3 {
                    let rg = m.range(at: g)
                    if rg.location != NSNotFound, let sr = Range(rg, in: name), let val = Int(name[sr]), val > 0 {
                        season = val
                        break
                    }
                }
                if let full = Range(m.range, in: name) {
                    name.removeSubrange(full)
                }
            }
        }

        // 剥离地域版本、语言版本、合集与清晰度修饰后缀（避免「无耻之徒美版」「沧元图合集篇」在 TMDB 搜 0 条）
        let noise = #"(?i)[\(（\[]?\s*(?:美版|美国版|北美版|英版|英国版|日版|日本版|韩版|韩国版|韩国篇|港版|香港版|台版|台湾版|国产版|内地版|中国版|大陆版|泰版|泰国版|俄版|俄罗斯版|法版|法国版|德版|德国版|西版|西班牙版|澳版|澳洲版|加版|加拿大版|海外版|国际版|英文版|英语版|英語版|国语版|粤语版|日语版|韩语版|原声版|中字|双语|完整版|未删减版?|无删减版?|加长版|导演剪辑版|高清版|蓝光版|4K修复版|4K版|修复版|珍藏版|经典版|动画版|动漫版|真人版|合集篇|合集|年番|TV版|剧场版|全\s*\d+\s*集|更新至第?\s*\d+\s*集|english)\s*[\)）\]]?"#
        name = name.replacingOccurrences(of: noise, with: " ", options: .regularExpression)
        name = name.replacingOccurrences(of: #"\(\s*\)|（\s*）|\[\s*\]"#, with: " ", options: .regularExpression)
        name = name.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "-:：()（）[]【】")))

        let year = tags.compactMap { MediaNameParser.extractYear(from: $0) }.first
            ?? MediaNameParser.extractYear(from: raw)
        return (name.isEmpty ? raw : name, season, year)
    }

    /// 当主搜索词在 TMDB 无结果时生成兜底搜索词（覆盖「超级飞侠20之星核危机下」「超级飞侠18无限合体」「第十二季：电能超级飞侠」等系列命名）。
    static func fallbackSearchCandidates(
        for raw: String,
        tags: [String] = [],
        parsed existing: (cleanTitle: String, season: Int?, year: Int?)? = nil
    ) -> [(query: String, season: Int?)] {
        let parsed = existing ?? parseOnlineTitle(raw, tags: tags)
        let title = parsed.cleanTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        var candidates: [(query: String, season: Int?)] = []
        var seen: Set<String> = []

        func append(_ q: String, season: Int?) {
            let trimmed = q.trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "-:：·—()（）之")))
            guard trimmed.count >= 2, trimmed != title else { return }
            let key = "\(trimmed)|\(season ?? -1)"
            if seen.insert(key).inserted {
                candidates.append((trimmed, season))
            }
        }

        // 1. 季号已提取但带副标题（如「超级飞侠 第12季：电能超级飞侠」→ cleanTitle="超级飞侠 ：电能超级飞侠"）
        if let season = parsed.season,
           let sepRange = title.range(of: #"[:：·—]"#, options: .regularExpression) {
            append(String(title[..<sepRange.lowerBound]), season: season)
        } else if let season = parsed.season,
                  let spaceRange = title.range(of: #"\s+"#, options: .regularExpression) {
            append(String(title[..<spaceRange.lowerBound]), season: season)
        }

        // 2. 片名紧跟数字季号 + 副标题（如「超级飞侠20之星核危机下」「超级飞侠20星核危机下」「超级飞侠10：超级宠物」）
        if let regex = try? NSRegularExpression(pattern: #"^(.*?\D)\s*(\d{1,2})(?!\d)\s*(?:[之:：·\-—]\s*)?(.+)$"#) {
            let ns = NSRange(title.startIndex..<title.endIndex, in: title)
            if let m = regex.firstMatch(in: title, range: ns),
               let baseRange = Range(m.range(at: 1), in: title),
               let numRange = Range(m.range(at: 2), in: title),
               let tailRange = Range(m.range(at: 3), in: title),
               let num = Int(title[numRange]),
               (1...50).contains(num) {
                let tail = title[tailRange].trimmingCharacters(in: .whitespacesAndNewlines)
                if !tail.isEmpty {
                    append(String(title[baseRange]), season: num)
                }
            }
        }

        // 3. 片名末尾纯数字季号（如「超级飞侠2」），仅在原片名 TMDB 搜索 0 命中时尝试
        if let regex = try? NSRegularExpression(pattern: #"^(.*?\D)\s*(\d{1,2})$"#) {
            let ns = NSRange(title.startIndex..<title.endIndex, in: title)
            if let m = regex.firstMatch(in: title, range: ns),
               let baseRange = Range(m.range(at: 1), in: title),
               let numRange = Range(m.range(at: 2), in: title),
               let num = Int(title[numRange]),
               (2...50).contains(num) {
                append(String(title[baseRange]), season: num)
            }
        }

        // 4. 冒号/破折号副标题（如「超级飞侠：电能超级飞侠」）
        if let sepRange = title.range(of: #"[:：·—]"#, options: .regularExpression) {
            append(String(title[..<sepRange.lowerBound]), season: parsed.season)
        }

        return candidates
    }

    private static func parseChineseNumber(_ token: String) -> Int? {
        let digits: [Character: Int] = [
            "零": 0, "〇": 0, "一": 1, "二": 2, "两": 2, "三": 3, "四": 4,
            "五": 5, "六": 6, "七": 7, "八": 8, "九": 9
        ]
        var total = 0
        var current = 0
        for ch in token {
            if let val = digits[ch] {
                current = val
            } else if ch == "十" {
                total += (current == 0 ? 1 : current) * 10
                current = 0
            } else if ch == "百" {
                total += (current == 0 ? 1 : current) * 100
                current = 0
            } else {
                return nil
            }
        }
        let sum = total + current
        return sum > 0 ? sum : nil
    }

    /// 从在线单集名提取集号（支持「第01集」「01集」「第十二集」「S05E01」「EP03中字」「04 高清」等；日期期号如「第20261125期」返回 nil）。
    static func extractEpisodeNumber(from episodeName: String) -> Int? {
        let cleaned = episodeName.precomposedStringWithCanonicalMapping.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else { return nil }
        // 日期型综艺期号不做 TMDB 集号硬匹配
        if cleaned.range(of: #"\d{6,8}"#, options: .regularExpression) != nil {
            return nil
        }
        let digitPatterns = [
            #"第\s*0*(\d{1,4})\s*[集话話回]"#,
            #"(?i)S\d{1,2}\s*E0*(\d{1,4})(?!\d)"#,
            #"(?i)(?<![A-Za-z])EP?\s*0*(\d{1,4})(?!\d)"#,
            #"(?<!\d)0*(\d{1,4})\s*[集话話]"#,
            #"^0*(\d{1,4})(?:\s*(?:[-·.、]|中字|高清|超清|蓝光|HD|BD|抢先|完结|国语|粤语|英语|原声|双语|\(|（|\[).*)?$"#
        ]
        for pattern in digitPatterns {
            if let regex = try? NSRegularExpression(pattern: pattern) {
                let ns = NSRange(cleaned.startIndex..<cleaned.endIndex, in: cleaned)
                if let m = regex.firstMatch(in: cleaned, range: ns),
                   m.numberOfRanges >= 2,
                   let r = Range(m.range(at: 1), in: cleaned),
                   let num = Int(cleaned[r]), num > 0 && num <= 2000 {
                    return num
                }
            }
        }
        if let cnRegex = try? NSRegularExpression(pattern: #"第\s*([零〇一二两三四五六七八九十百]+)\s*[集话話回]"#) {
            let ns = NSRange(cleaned.startIndex..<cleaned.endIndex, in: cleaned)
            if let m = cnRegex.firstMatch(in: cleaned, range: ns),
               let r = Range(m.range(at: 1), in: cleaned),
               let num = parseChineseNumber(String(cleaned[r])),
               num > 0 && num <= 2000 {
                return num
            }
        }
        return nil
    }

    // MARK: - TMDB Helpers & Candidate Ranking

    private func orderedTMDBBases() -> [String] {
        var bases = networkConfig.resolvedTMDBAPIBases
        if let preferred = preferredTMDBBase, let idx = bases.firstIndex(of: preferred), idx > 0 {
            bases.remove(at: idx)
            bases.insert(preferred, at: 0)
        }
        return bases
    }

    private enum TMDBFetchOutcome<T> {
        case ok(T)
        case notFound
        case failed
    }

    private func tmdbFetchOutcome<T: Decodable>(_ type: T.Type, path: String, params: [String: String], apiKey: String) async -> TMDBFetchOutcome<T> {
        for base in orderedTMDBBases() {
            var comps = URLComponents(string: "\(base)\(path)")
            var items = params.map { URLQueryItem(name: $0.key, value: $0.value) }
            items.append(URLQueryItem(name: "api_key", value: apiKey))
            if params["language"] == nil {
                items.append(URLQueryItem(name: "language", value: "zh-CN"))
            }
            comps?.queryItems = items
            guard let url = comps?.url else { continue }
            guard let (data, resp) = try? await session.data(from: url),
                  let http = resp as? HTTPURLResponse else { continue }
            if http.statusCode == 404 {
                preferredTMDBBase = base
                return .notFound
            }
            guard (200...299).contains(http.statusCode),
                  let decoded = try? JSONDecoder().decode(T.self, from: data) else { continue }
            preferredTMDBBase = base
            return .ok(decoded)
        }
        return .failed
    }

    private func tmdbFetch<T: Decodable>(_ type: T.Type, path: String, params: [String: String], apiKey: String) async -> T? {
        if case .ok(let value) = await tmdbFetchOutcome(type, path: path, params: params, apiKey: apiKey) {
            return value
        }
        return nil
    }

    /// 对 TMDB 剧集候选做多维打分（精准片名 + 国家/地区匹配 + 播映年份合理性 + 票数置信度 - 合集/花絮惩罚），
    /// 解决「无耻之徒美版/英版」「纸钞屋0票重复条目」「斗罗大陆动态漫合集」等盲选第 1 条失准问题。
    static func rankTVCandidates(
        _ items: [OnlineTMDBSearchList.Item],
        query: String,
        preferredCountry: String?,
        year: Int?,
        season: Int
    ) -> [OnlineTMDBSearchList.Item] {
        guard items.count > 1 else { return items }
        let normQuery = normalizeForMatch(query)
        let maxVotes = items.compactMap(\.voteCount).max() ?? 0
        let junkKeywords = ["合集", "动态漫", "特别节目", "幕后", "花絮", "总集篇", "预告", "精编"]
        let queryHasJunk = junkKeywords.contains { query.contains($0) }

        func score(_ item: OnlineTMDBSearchList.Item, originalIndex: Int) -> Int {
            var s = max(0, 12 - originalIndex * 2)
            let name = item.name ?? item.title ?? ""
            let orig = item.originalName ?? ""
            let normName = normalizeForMatch(name)
            let normOrig = normalizeForMatch(orig)

            if !normQuery.isEmpty && (normName == normQuery || normOrig == normQuery) {
                s += 120
            } else if !normQuery.isEmpty && (normName.contains(normQuery) || normQuery.contains(normName)) && !normName.isEmpty {
                s += 40
            }

            if let preferredCountry {
                let countries = item.originCountry ?? []
                if countries.contains(preferredCountry) {
                    s += 140
                } else if !countries.isEmpty {
                    s -= 80
                }
            }

            if let year, let airYear = item.releaseYear {
                if season <= 1 {
                    let diff = abs(airYear - year)
                    if diff == 0 { s += 55 }
                    else if diff == 1 { s += 25 }
                    else if diff >= 5 { s -= 25 }
                } else {
                    if airYear <= year {
                        s += 25
                    } else if airYear > year + 1 {
                        s -= 65
                    }
                }
            }

            if !queryHasJunk && junkKeywords.contains(where: { name.contains($0) }) {
                s -= 95
            }

            let votes = item.voteCount ?? 0
            if votes > 0 {
                s += min(85, Int((log10(Double(votes) + 1.0) * 22.0).rounded()))
            } else if maxVotes >= 10 {
                s -= 45
            }
            return s
        }

        return items.enumerated()
            .sorted { lhs, rhs in
                let ls = score(lhs.element, originalIndex: lhs.offset)
                let rs = score(rhs.element, originalIndex: rhs.offset)
                return ls != rs ? ls > rs : lhs.offset < rhs.offset
            }
            .map(\.element)
    }

    private static func normalizeForMatch(_ raw: String) -> String {
        raw.precomposedStringWithCanonicalMapping
            .lowercased()
            .replacingOccurrences(of: #"[\s·:：\-—_()（）\[\]【】!！?？,，.。'\"‘’“”]"#, with: "", options: .regularExpression)
    }

    private func fetchTVEnrichment(
        query: String,
        season: Int,
        year: Int?,
        preferredCountry: String?,
        apiKey: String,
        requireSeasonEpisodes: Bool = false
    ) async -> OnlineEnrichedMetadata? {
        let cfg = self.networkConfig
        // 第 2 季及之后的页面年份是当季年份而非第 1 季首播年份，传 first_air_date_year 会误漏主剧
        let premiereYear = (season <= 1) ? year : nil
        var params = ["query": query, "include_adult": "false"]
        if let premiereYear { params["first_air_date_year"] = String(premiereYear) }
        var search = await tmdbFetch(OnlineTMDBSearchList.self, path: "/search/tv", params: params, apiKey: apiKey)
        if search?.results.isEmpty ?? true, premiereYear != nil {
            search = await tmdbFetch(OnlineTMDBSearchList.self, path: "/search/tv", params: ["query": query, "include_adult": "false"], apiKey: apiKey)
        }
        guard let results = search?.results, !results.isEmpty else { return nil }

        let ranked = Self.rankTVCandidates(
            results,
            query: query,
            preferredCountry: preferredCountry,
            year: year,
            season: season
        )

        var bestPartial: OnlineEnrichedMetadata?
        for candidate in ranked.prefix(3) {
            async let detailTask = tmdbFetch(
                OnlineTMDBTVDetail.self,
                path: "/tv/\(candidate.id)",
                params: ["append_to_response": "credits,content_ratings,images", "include_image_language": "zh,en,null"],
                apiKey: apiKey
            )
            async let seasonTask = tmdbFetchOutcome(OnlineTMDBSeasonDetail.self, path: "/tv/\(candidate.id)/season/\(season)", params: [:], apiKey: apiKey)
            let (detail, initialSeasonOutcome) = await (detailTask, seasonTask)
            guard let detail else { continue }

            var seasonDetail: OnlineTMDBSeasonDetail?
            switch initialSeasonOutcome {
            case .ok(let value):
                seasonDetail = value
            case .notFound:
                seasonDetail = nil
            case .failed:
                // 仅在网络波动失败时重试一次，避免把瞬时超时永久落为无剧照
                seasonDetail = await tmdbFetch(OnlineTMDBSeasonDetail.self, path: "/tv/\(candidate.id)/season/\(season)", params: [:], apiKey: apiKey)
            }
            if requireSeasonEpisodes && (seasonDetail?.episodes ?? []).isEmpty {
                continue
            }

            var artworkMap: [Int: OnlineEpisodeArtwork] = [:]
            for ep in seasonDetail?.episodes ?? [] {
                artworkMap[ep.episodeNumber] = OnlineEpisodeArtwork(
                    episodeNumber: ep.episodeNumber,
                    title: ep.name,
                    overview: ep.overview,
                    stillURL: MetadataScraper.tmdbImageURL(path: ep.stillPath, size: "w780", networkConfig: cfg),
                    runtimeMinutes: ep.runtime,
                    airDate: ep.airDate
                )
            }
            let cast = (detail.credits?.cast ?? []).prefix(16).map { m in
                LocalCastMember(
                    id: "online-cast-\(m.id)",
                    name: m.name,
                    role: m.character ?? "",
                    profileURL: MetadataScraper.tmdbImageURL(path: m.profilePath, size: "w235_and_h235_face", networkConfig: cfg)
                )
            }
            let bestBackdrop = detail.images?.bestCleanBackdropPath ?? detail.backdropPath
            let meta = OnlineEnrichedMetadata(
                backdropURL: MetadataScraper.tmdbImageURL(path: bestBackdrop, size: "w1280", networkConfig: cfg),
                logoURL: MetadataScraper.tmdbImageURL(path: detail.images?.bestClearLogoPath, size: "w500", networkConfig: cfg),
                rating: detail.voteAverage > 0 ? detail.voteAverage : nil,
                runtimeMinutes: detail.episodeRunTime.first,
                releaseDate: detail.firstAirDate,
                contentRating: detail.ratingBadge,
                genres: detail.genres.map(\.name),
                overview: detail.overview.isEmpty ? nil : detail.overview,
                director: detail.credits?.directorName,
                cast: cast,
                episodeArtwork: artworkMap
            )
            if meta.hasAnyEpisodeStill {
                return meta
            }
            if bestPartial == nil {
                bestPartial = meta
            }
        }
        return bestPartial
    }

    private func fetchMovieEnrichment(query: String, year: Int?, apiKey: String) async -> OnlineEnrichedMetadata? {
        let cfg = self.networkConfig
        var params = ["query": query, "include_adult": "false"]
        if let year { params["year"] = String(year) }
        var search = await tmdbFetch(OnlineTMDBSearchList.self, path: "/search/movie", params: params, apiKey: apiKey)
        if search?.results.isEmpty ?? true, year != nil {
            search = await tmdbFetch(OnlineTMDBSearchList.self, path: "/search/movie", params: ["query": query, "include_adult": "false"], apiKey: apiKey)
        }
        guard let best = search?.results.first else { return nil }
        guard let detail = await tmdbFetch(
            OnlineTMDBMovieDetail.self,
            path: "/movie/\(best.id)",
            params: ["append_to_response": "credits,images", "include_image_language": "zh,en,null"],
            apiKey: apiKey
        ) else {
            return nil
        }
        let cast = (detail.credits?.cast ?? []).prefix(16).map { m in
            LocalCastMember(
                id: "online-cast-\(m.id)",
                name: m.name,
                role: m.character ?? "",
                profileURL: MetadataScraper.tmdbImageURL(path: m.profilePath, size: "w235_and_h235_face", networkConfig: cfg)
            )
        }
        let bestBackdrop = detail.images?.bestCleanBackdropPath ?? detail.backdropPath
        return OnlineEnrichedMetadata(
            backdropURL: MetadataScraper.tmdbImageURL(path: bestBackdrop, size: "w1280", networkConfig: cfg),
            logoURL: MetadataScraper.tmdbImageURL(path: detail.images?.bestClearLogoPath, size: "w500", networkConfig: cfg),
            rating: detail.voteAverage > 0 ? detail.voteAverage : nil,
            runtimeMinutes: detail.runtime,
            releaseDate: detail.releaseDate,
            contentRating: nil,
            genres: detail.genres.map(\.name),
            overview: detail.overview.isEmpty ? nil : detail.overview,
            director: detail.credits?.directorName,
            cast: cast,
            episodeArtwork: [:]
        )
    }
}

struct OnlineTMDBSearchList: Decodable {
    let results: [Item]
    struct Item: Decodable {
        let id: Int
        let name: String?
        let originalName: String?
        let title: String?
        let originCountry: [String]?
        let firstAirDate: String?
        let releaseDate: String?
        let voteCount: Int?
        let popularity: Double?

        init(
            id: Int,
            name: String? = nil,
            originalName: String? = nil,
            title: String? = nil,
            originCountry: [String]? = nil,
            firstAirDate: String? = nil,
            releaseDate: String? = nil,
            voteCount: Int? = nil,
            popularity: Double? = nil
        ) {
            self.id = id
            self.name = name
            self.originalName = originalName
            self.title = title
            self.originCountry = originCountry
            self.firstAirDate = firstAirDate
            self.releaseDate = releaseDate
            self.voteCount = voteCount
            self.popularity = popularity
        }

        var releaseYear: Int? {
            let raw = firstAirDate ?? releaseDate ?? ""
            guard raw.count >= 4 else { return nil }
            return Int(raw.prefix(4))
        }

        private enum CodingKeys: String, CodingKey {
            case id, name, title, popularity
            case originalName = "original_name"
            case originCountry = "origin_country"
            case firstAirDate = "first_air_date"
            case releaseDate = "release_date"
            case voteCount = "vote_count"
        }
    }
}

private struct OnlineTMDBCastItem: Decodable {
    let id: Int
    let name: String
    let character: String?
    let profilePath: String?
    private enum CodingKeys: String, CodingKey {
        case id, name, character
        case profilePath = "profile_path"
    }
}
private struct OnlineTMDBCrewItem: Decodable {
    let name: String
    let job: String?
}
private struct OnlineTMDBCredits: Decodable {
    let cast: [OnlineTMDBCastItem]
    let crew: [OnlineTMDBCrewItem]?

    var directorName: String? {
        let names = (crew ?? [])
            .filter { $0.job?.caseInsensitiveCompare("Director") == .orderedSame }
            .map { $0.name.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        var seen = Set<String>()
        let unique = names.filter { seen.insert($0).inserted }
        return unique.isEmpty ? nil : unique.prefix(2).joined(separator: "、")
    }
}
private struct OnlineTMDBGenre: Decodable { let name: String }

private struct OnlineTMDBImages: Decodable {
    let backdrops: [Asset]?
    let logos: [Asset]?
    struct Asset: Decodable {
        let filePath: String
        let iso6391: String?
        let voteAverage: Double?
        private enum CodingKeys: String, CodingKey {
            case filePath = "file_path"
            case iso6391 = "iso_639_1"
            case voteAverage = "vote_average"
        }
    }
    var bestCleanBackdropPath: String? {
        guard let backdrops, !backdrops.isEmpty else { return nil }
        let clean = backdrops.filter { $0.iso6391 == nil }
        return (clean.isEmpty ? backdrops : clean).max(by: { ($0.voteAverage ?? 0) < ($1.voteAverage ?? 0) })?.filePath
    }
    var bestClearLogoPath: String? {
        guard let logos, !logos.isEmpty else { return nil }
        let pngs = logos.filter { !$0.filePath.lowercased().hasSuffix(".svg") }
        let pool = pngs.isEmpty ? logos : pngs
        func rank(_ lang: String?) -> Int {
            switch lang?.lowercased() {
            case "zh": return 3
            case "en": return 2
            case nil: return 1
            default: return 0
            }
        }
        return pool.max { lhs, rhs in
            let lr = rank(lhs.iso6391), rr = rank(rhs.iso6391)
            return lr != rr ? lr < rr : (lhs.voteAverage ?? 0) < (rhs.voteAverage ?? 0)
        }?.filePath
    }
}

private struct OnlineTMDBTVDetail: Decodable {
    let overview: String
    let firstAirDate: String?
    let episodeRunTime: [Int]
    let backdropPath: String?
    let voteAverage: Double
    let genres: [OnlineTMDBGenre]
    let credits: OnlineTMDBCredits?
    let contentRatings: CRWrap?
    let images: OnlineTMDBImages?
    struct CRWrap: Decodable { let results: [CRItem] }
    struct CRItem: Decodable {
        let iso: String
        let rating: String
        private enum CodingKeys: String, CodingKey { case iso = "iso_3166_1"; case rating }
    }
    var ratingBadge: String? {
        contentRatings?.results.first { $0.iso == "US" && !$0.rating.isEmpty }?.rating
            ?? contentRatings?.results.first { !$0.rating.isEmpty }?.rating
    }
    private enum CodingKeys: String, CodingKey {
        case overview, genres, credits, images
        case firstAirDate = "first_air_date"
        case episodeRunTime = "episode_run_time"
        case backdropPath = "backdrop_path"
        case voteAverage = "vote_average"
        case contentRatings = "content_ratings"
    }
}

private struct OnlineTMDBMovieDetail: Decodable {
    let overview: String
    let releaseDate: String?
    let runtime: Int?
    let backdropPath: String?
    let voteAverage: Double
    let genres: [OnlineTMDBGenre]
    let credits: OnlineTMDBCredits?
    let images: OnlineTMDBImages?
    private enum CodingKeys: String, CodingKey {
        case overview, runtime, genres, credits, images
        case releaseDate = "release_date"
        case backdropPath = "backdrop_path"
        case voteAverage = "vote_average"
    }
}

private struct OnlineTMDBSeasonDetail: Decodable {
    let episodes: [Ep]
    struct Ep: Decodable {
        let episodeNumber: Int
        let name: String
        let overview: String
        let stillPath: String?
        let runtime: Int?
        let airDate: String?
        private enum CodingKeys: String, CodingKey {
            case name, overview, runtime
            case episodeNumber = "episode_number"
            case stillPath = "still_path"
            case airDate = "air_date"
        }
    }
}
