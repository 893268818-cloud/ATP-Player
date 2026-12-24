import Foundation

struct SearchShortcut: Identifiable {
    let label: String
    let title: String
    var otherNames: [String] = []

    var id: String { label }
    var searchNames: [String] { [title, label] + otherNames }

    static let favorites = [
        Self(label: "超级飞侠", title: "超级飞侠", otherNames: ["Super Wings"]),
        Self(label: "小砾工程队", title: "汪汪队之小砾与工程家族",
             otherNames: ["小砾与工程家族", "小砾和他的工程队", "Rubble & Crew"]),
        Self(label: "汪汪队", title: "汪汪队立大功", otherNames: ["汪汪队", "PAW Patrol"]),
        Self(label: "海底小纵队", title: "海底小纵队", otherNames: ["Octonauts", "Above & Beyond"])
    ]

    static func prefersEnglish(_ query: String) -> Bool {
        let folded = query.folding(options: [.caseInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
        let markers = ["英文", "英语", "英語", "原声", "原聲", "english"]
        if markers.contains(where: { folded.contains($0) }) {
            return true
        }
        let key = SearchTitleKey.compact(query)
        guard !key.isEmpty else { return false }
        let englishAliases = favorites.flatMap(\.otherNames).filter { TitleSearchIndex.isRomanized($0) }
        return englishAliases.contains { alias in
            let aliasKey = SearchTitleKey.compact(alias)
            return key == aliasKey || key.contains(aliasKey) || aliasKey.contains(key) && key.count >= 4
        }
    }

    /// 剥离查询里的语言提示词（如“超级飞侠 英文” → “超级飞侠”），用于向主源与补充源拉全量候选。
    static func strippedBaseQuery(_ query: String) -> String {
        let pattern = #"(?i)(?:英文版|英语版|英語版|原声版|原聲版|纯英文|英文|英语|英語|原声|原聲|english)"#
        let cleaned = query
            .replacingOccurrences(of: pattern, with: " ", options: .regularExpression)
            .split(whereSeparator: \.isWhitespace)
            .joined(separator: " ")
        return cleaned.isEmpty ? query : cleaned
    }

    static func canonicalQuery(_ query: String) -> String {
        let key = SearchTitleKey.compact(query)
        guard !key.isEmpty else { return query }
        return favoriteKeys.first { $0.keys.contains { $0.isExact(key) } }?.item.title ?? query
    }

    static func names(for title: String) -> [String] {
        let key = SearchTitleKey.compact(title)
        return favoriteKeys.first { favorite in
            favorite.keys.contains { key.hasPrefix($0.name) }
        }?.item.searchNames ?? []
    }

    private static let favoriteKeys = favorites.map { item in
        (item: item, keys: item.searchNames.map(SearchTitleKey.init))
    }
}

struct SearchDraft: Equatable, Sendable {
    var text: String
    var syllable = ""

    var remoteQuery: String? {
        guard syllable.isEmpty, text.count >= (TitleSearchIndex.isRomanized(text) ? 3 : 2) else {
            return nil
        }
        return SearchShortcut.canonicalQuery(text)
    }
}

/// 汉字、全拼、首字母共用一份片名键，浏览与联想复用相同的匹配规则。
struct SearchTitleKey {
    let name: String
    private let spelling: String
    private let initials: String
    private let alternateInitials: [Int: Set<Character>]
    private static let alternateReadings: [Character: Set<Character>] = [
        "重": ["c", "z"], "长": ["c", "z"], "乐": ["l", "y"], "行": ["h", "x"],
        "藏": ["c", "z"], "单": ["d", "s"], "柏": ["b", "p"], "朝": ["c", "z"],
        "传": ["c", "z"], "都": ["d", "z"], "降": ["j", "x"], "秘": ["m", "b"],
        "奇": ["q", "j"], "弹": ["d", "t"], "解": ["j", "x"], "校": ["x", "j"],
        "参": ["c", "s"], "阿": ["a", "e"], "宿": ["s", "x"], "强": ["q", "j"],
        "厦": ["x", "s"], "盛": ["s", "c"], "巷": ["x", "h"], "折": ["z", "s"],
        "仇": ["c", "q"], "查": ["c", "z"], "给": ["g", "j"], "薄": ["b", "p"]
    ]

    init(_ title: String) {
        name = Self.compact(title)
        let original = Self.simplified(title)
        let latin = original.applyingTransform(.mandarinToLatin, reverse: false) ?? original
        let words = Self.fold(latin).split { !$0.isASCII || (!$0.isLetter && !$0.isNumber) }
        spelling = words.joined()
        initials = String(words.compactMap(\.first))
        if name.count == words.count {
            alternateInitials = Dictionary(uniqueKeysWithValues: name.enumerated().compactMap { index, character in
                Self.alternateReadings[character].map { (index, $0) }
            })
        } else {
            alternateInitials = [:]
        }
    }

    func isExact(_ query: String) -> Bool {
        name == query || spelling == query || initials == query
    }

    func score(_ query: String, pending: String = "", romanized: Bool) -> Int {
        if !pending.isEmpty {
            guard query.isEmpty || name.hasPrefix(query) else { return 0 }
            if query.isEmpty { return score(pending, romanized: true) }
            let tail = SearchTitleKey(String(name.dropFirst(query.count)))
            return tail.spelling.hasPrefix(pending) ? 91 : 0
        }
        guard !query.isEmpty else { return 0 }
        if name == query { return 100 }
        if name.hasPrefix(query) { return 94 }
        if !romanized { return name.contains(query) ? 68 : 0 }
        if spelling == query { return 93 }
        if initials == query { return 92 }
        if spelling.hasPrefix(query) { return 84 }
        if initials.hasPrefix(query) { return 82 }
        guard query.count >= 3 else { return 0 }
        if !alternateInitials.isEmpty, query.count <= initials.count,
           zip(initials, query).enumerated().allSatisfy({ index, pair in
               pair.0 == pair.1 || alternateInitials[index]?.contains(pair.1) == true
           }) {
            return 76
        }
        if initials.contains(query) || spelling.contains(query) { return 69 }
        guard initials.first == query.first else { return 0 }
        var wanted = query.startIndex
        var skipped = 0
        for letter in initials {
            if letter == query[wanted] {
                wanted = query.index(after: wanted)
                if wanted == query.endIndex { return 58 }
            } else {
                skipped += 1
                if skipped > 2 { break }
            }
        }
        return 0
    }

    static func compact(_ value: String) -> String {
        fold(simplified(value)).filter { $0.isLetter || $0.isNumber }
    }

    private static func simplified(_ value: String) -> String {
        value.applyingTransform(StringTransform("Traditional-Simplified"), reverse: false) ?? value
    }

    private static func fold(_ value: String) -> String {
        value.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive],
                      locale: Locale(identifier: "en_US_POSIX"))
    }
}

/// 索引只给片源返回过的影片保存详情地址。常用词独立存放，只作搜索建议。
struct TitleSearchIndex {
    private struct Entry {
        let title: CatalogTitle
        let keys: [SearchTitleKey]
    }

    private static let starterTitles = (
        SearchShortcut.favorites.flatMap(\.searchNames) + [
            // 亲子动画与经典动画电影
            "汪汪队立大功", "小猪佩奇", "布鲁伊", "萌鸡小队", "宝宝巴士", "奇奇和蒂蒂",
            "熊出没", "喜羊羊与灰太狼", "猪猪侠", "大头儿子和小头爸爸", "大耳朵图图", "小马宝莉",
            "无敌鹿战队", "螺丝钉", "变形金刚", "蓝精灵", "哆啦A梦", "蜡笔小新", "名侦探柯南",
            "精灵宝可梦", "千与千寻", "龙猫", "疯狂动物城", "冰雪奇缘", "寻梦环游记", "玩具总动员",
            "狮子王", "海绵宝宝", "猫和老鼠", "小羊肖恩", "爱探险的朵拉",
            // 热门美剧 / 英剧 / 欧美剧
            "猎魔人", "无耻之徒", "权力的游戏", "龙之家族", "绝命毒师", "风骚律师",
            "怪奇物语", "黑袍纠察队", "黄石", "塔尔萨之王", "老友记", "生活大爆炸",
            "小谢尔顿", "摩登家庭", "破产姐妹", "办公室", "越狱", "纸钞屋", "纸房子",
            "毒枭", "行尸走肉", "西部世界", "黑镜", "神探夏洛克", "真探", "白莲花度假村",
            "最后生还者", "辐射", "斯巴达克斯", "洛基", "曼达洛人", "安多", "豺狼的日子",
            "浴血黑帮", "王冠", "唐顿庄园", "纸牌屋", "国土安全", "继承之战", "熊家餐馆",
            "人生切割术", "星期三", "汉尼拔", "嗜血法医", "冰血暴", "切尔诺贝利", "兄弟连",
            "幕府将军", "犯罪心理", "疑犯追踪", "豪斯医生", "良医", "硅谷", "邪恶力量",
            "吸血鬼日记", "绝望主妇", "迷失", "双城之战", "瑞克和莫蒂", "爱死亡和机器人", "万神殿",
            // 热门韩剧 / 日剧
            "模范出租车", "鱿鱼游戏", "黑暗荣耀", "请回答1988", "鬼怪", "重启人生", "半泽直树",
            "非自然死亡", "孤独的美食家", "今际之国的闯关者", "王国", "信号", "秘密森林",
            // 热门华语剧集与综艺
            "爸爸去哪儿", "庆余年", "琅琊榜", "甄嬛传", "武林外传", "87版红楼梦",
            "繁花", "漫长的季节", "知否知否应是绿肥红瘦", "狂飙", "隐秘的角落", "三体", "莲花楼",
            "爱情公寓", "西游记", "水浒传", "三国演义", "去有风的地方", "唐朝诡事录",
            "人民的名义", "沉默的真相", "白夜追凶", "大明王朝1566", "亮剑", "潜伏", "父母爱情",
            "觉醒年代", "山海情", "人世间", "开端", "苍兰诀", "长相思", "陈情令", "梦华录",
            "大奉打更人", "藏海传", "国色芳华", "九重紫", "永夜星河", "墨雨云间", "与凤行",
            "玫瑰的故事", "我的阿勒泰", "边水往事", "我是刑警", "难哄", "雪中悍刀行",
            "现在就出发", "声生不息", "乘风破浪的姐姐", "奔跑吧", "极限挑战",
            // 热门国漫 / 日漫
            "凡人修仙传", "斗破苍穹", "仙逆", "斗罗大陆", "牧神记", "画江湖之不良人",
            "沧元图", "吞噬星空", "诛仙", "灵笼", "时光代理人",
            "海贼王", "航海王", "火影忍者", "死神", "进击的巨人", "鬼灭之刃", "咒术回战",
            "间谍过家家", "葬送的芙莉莲", "新世纪福音战士", "电锯人", "一拳超人",
            "钢之炼金术师", "排球少年", "灌篮高手", "银魂", "龙珠", "死神千年血战篇",
            // 经典与热门电影
            "流浪地球", "哪吒之魔童降世", "哪吒之魔童闹海", "你好李焕英", "无间道", "霸王别姬",
            "长安三万里", "大圣归来", "让子弹飞", "功夫", "少林足球", "我不是药神",
            "沙丘", "星际穿越", "盗梦空间", "奥本海默", "肖申克的救赎", "教父", "黑客帝国",
            "指环王", "哈利波特", "复仇者联盟", "蜘蛛侠", "蝙蝠侠", "阿凡达", "速度与激情", "碟中谍"
        ]).map { (title: SearchShortcut.canonicalQuery($0), key: SearchTitleKey($0)) }

    private var entries: [Int: Entry] = [:]
    private(set) var titles: [CatalogTitle] = []

    mutating func insert(_ incoming: [CatalogTitle]) -> Bool {
        var changed: [CatalogTitle] = []
        var seen: Set<Int> = []
        var supersededIDs: Set<Int> = []
        for title in incoming where seen.insert(title.id).inserted {
            var mergedIncoming = title
            if let mergeKey = title.englishMergeKey {
                for (existingID, entry) in entries where existingID != title.id && entry.title.englishMergeKey == mergeKey {
                    mergedIncoming = mergedIncoming.merging(with: entry.title)
                    supersededIDs.insert(existingID)
                }
            }
            let known = entries[mergedIncoming.id]?.title
            let updated: CatalogTitle
            if let known {
                let combined = known.merging(with: mergedIncoming)
                let compactSources = combined.sources.count == 1 && combined.sources[0] == SourceRef(source: .keke, remoteID: String(mergedIncoming.id)) ? [] : combined.sources
                updated = CatalogTitle(
                    id: mergedIncoming.id,
                    name: mergedIncoming.name,
                    poster: mergedIncoming.poster ?? known.poster,
                    subtitle: mergedIncoming.subtitle.isEmpty ? known.subtitle : mergedIncoming.subtitle,
                    rating: mergedIncoming.rating ?? known.rating,
                    sources: compactSources
                )
            } else {
                updated = mergedIncoming
            }
            guard known != updated || !supersededIDs.isEmpty else { continue }
            let names = [updated.name] + SearchShortcut.names(for: updated.name)
            entries[updated.id] = Entry(title: updated, keys: names.map(SearchTitleKey.init))
            changed.append(updated)
        }
        for obsoleteID in supersededIDs {
            entries.removeValue(forKey: obsoleteID)
        }
        guard !changed.isEmpty || !supersededIDs.isEmpty else { return false }
        let updatedIDs = Set(changed.map(\.id)).union(supersededIDs)
        titles = Array((changed + titles.filter { !updatedIDs.contains($0.id) }).prefix(3600))
        if entries.count > titles.count {
            let retained = Set(titles.map(\.id))
            entries = entries.filter { retained.contains($0.key) }
        }
        return true
    }

    func matches(_ query: String) -> [CatalogTitle] {
        let canonical = onlineQuery(query)
        let wantsEnglish = SearchShortcut.prefersEnglish(query)
        let raw = Array(ranked(SearchDraft(text: query)).prefix(60).map(\.title))
        return SearchResultSorter.sort(raw, query: canonical, preferEnglish: wantsEnglish)
    }

    /// 有唯一内置片名或已索引片名能匹配完整的拼音缩写/全拼时，直接转成中文向片源查询。
    func onlineQuery(_ query: String) -> String {
        let base = SearchShortcut.strippedBaseQuery(query)
        let canonical = SearchShortcut.canonicalQuery(base)
        let key = SearchTitleKey.compact(base)
        guard canonical == base, key.count >= 2, Self.isRomanized(key) else { return canonical }

        let starterExact = Set(Self.starterTitles.lazy.filter { $0.key.isExact(key) }.map(\.title))
        if starterExact.count == 1, let only = starterExact.first {
            return only
        }
        if key.count >= 3 {
            let indexedExact = Set(entries.values.lazy.filter { entry in
                entry.keys.contains { $0.isExact(key) }
            }.map(\.title.name))
            if indexedExact.count == 1, let only = indexedExact.first {
                return only
            }
            // 容错漏打虚词（如 qlyx -> 权力的游戏）
            let starterFuzzy = Self.starterTitles.compactMap { item -> (String, Int)? in
                let score = item.key.score(key, romanized: true)
                return score >= 58 ? (item.title, score) : nil
            }
            let uniqueFuzzy = Set(starterFuzzy.map(\.0))
            if uniqueFuzzy.count == 1, let only = uniqueFuzzy.first {
                return only
            }
        }
        return canonical
    }

    func suggestions(_ draft: SearchDraft) -> [String] {
        let text = SearchTitleKey.compact(draft.text)
        let pending = SearchTitleKey.compact(draft.syllable)
        guard !text.isEmpty || !pending.isEmpty else { return [] }
        let romanized = Self.isRomanized(text)
        let canonical = pending.isEmpty ? onlineQuery(draft.text) : draft.text
        let wantsEnglish = pending.isEmpty && SearchShortcut.prefersEnglish(draft.text)

        let starterMatches = Self.starterTitles.compactMap { item -> (title: String, score: Int)? in
            let score = item.key.score(text, pending: pending, romanized: romanized)
            return score > 0 ? (item.title, score) : nil
        }.sorted { $0.score > $1.score }

        if pending.isEmpty {
            // 先对全部本地命中片目做结构化季序排序（主系列第1/2/3/4季严格排在衍生短剧之前），杜绝截断漏掉第三季！
            var rawMatched = ranked(draft).map(\.title)
            if romanized && canonical != draft.text {
                let extra = ranked(SearchDraft(text: canonical)).map(\.title)
                var seenIDs = Set(rawMatched.map(\.id))
                for item in extra where seenIDs.insert(item.id).inserted {
                    rawMatched.append(item)
                }
            }
            let sortedLocal = SearchResultSorter.sort(rawMatched, query: canonical, preferEnglish: wantsEnglish)
            let localNames = sortedLocal.prefix(10).map(\.name)
            let topStarters = starterMatches.filter { $0.score >= 82 }.map(\.title)
            let otherStarters = starterMatches.filter { $0.score < 82 }.map(\.title)
            return Self.mergeSuggestions(topStarters + localNames, otherStarters, limit: 10)
        }

        let local = ranked(draft).prefix(12).map { ($0.title.name, $0.score + 1) }
        let rankedNames = (local + starterMatches.map { ($0.title, $0.score) })
            .sorted { $0.1 > $1.1 }
            .map(\.0)
        return Self.mergeSuggestions(rankedNames, [], limit: 10)
    }

    static func mergeSuggestions(_ initial: [String], _ additional: [String], limit: Int = 10) -> [String] {
        var seen: Set<String> = []
        var titles: [String] = []
        for name in initial + additional {
            let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
            let compact = SearchTitleKey.compact(trimmed)
            guard !compact.isEmpty else { continue }
            if seen.insert(compact).inserted {
                titles.append(trimmed)
                if titles.count == limit { break }
            }
        }
        return titles
    }

    private func ranked(_ draft: SearchDraft) -> [(title: CatalogTitle, score: Int)] {
        let text = SearchTitleKey.compact(draft.text)
        let pending = SearchTitleKey.compact(draft.syllable)
        guard !text.isEmpty || !pending.isEmpty else { return [] }
        let romanized = Self.isRomanized(text)
        let wantsEnglish = pending.isEmpty && SearchShortcut.prefersEnglish(draft.text)
        let stripped = wantsEnglish ? SearchTitleKey.compact(SearchShortcut.strippedBaseQuery(draft.text)) : ""
        let strippedRoman = wantsEnglish && !stripped.isEmpty ? Self.isRomanized(stripped) : false
        return titles.compactMap { title -> (title: CatalogTitle, score: Int)? in
            let keys = entries[title.id]?.keys ?? []
            var score = keys.map { $0.score(text, pending: pending, romanized: romanized) }.max() ?? 0
            if wantsEnglish && !stripped.isEmpty && stripped != text {
                let baseScore = keys.map { $0.score(stripped, romanized: strippedRoman) }.max() ?? 0
                if baseScore > 0 {
                    score = max(score, baseScore + (title.isEnglishEdition ? 15 : -5))
                }
            } else if wantsEnglish && score > 0 && title.isEnglishEdition {
                score += 10
            }
            return score > 0 ? (title, score) : nil
        }.sorted { $0.score > $1.score }
    }

    static func isRomanized(_ text: String) -> Bool {
        let folded = SearchTitleKey.compact(text)
        return folded.contains { $0.isASCII && $0.isLetter } &&
            folded.unicodeScalars.allSatisfy { $0.isASCII }
    }

    /// 中文片名可按末尾两字再查一次，返回结果仍按原片名筛选。
    static func lookupSuffix(for query: String) -> String? {
        guard query.count >= 3, query.range(of: #"^\p{Han}+$"#, options: .regularExpression) != nil else {
            return nil
        }
        return String(query.suffix(2))
    }
}

/// 简体拼音候选由常用字按 Apple 的普通话音译表分组，选字可完全用遥控器完成。
enum PinyinCharacters {
    private static let characters: [String: String] = {
        guard let url = Bundle.main.url(forResource: "PinyinCharacters", withExtension: "json"),
              let data = try? Data(contentsOf: url) else { return [:] }
        return (try? JSONDecoder().decode([String: String].self, from: data)) ?? [:]
    }()

    static func candidates(for syllable: String) -> [Character] {
        guard !syllable.isEmpty else { return [] }
        let key = syllable.replacingOccurrences(of: "v", with: "u")
        if let exact = characters[key] { return Array(exact) }
        return characters.keys.sorted().filter { $0.hasPrefix(key) }.compactMap { characters[$0]?.first }
    }
}

/// 搜索结果按剧集结构有序排列：
/// 主系列正季（第1季→第2季→…→第10季→第11季严格数字递增）→ 剧场版/大电影 → 特别篇/番外 → 衍生剧（按子系列分组且各自按季数递增）→ 其他相关。
enum SearchResultSorter {
    private enum ResultTier: Int, Comparable {
        case mainSeries = 0
        case mainMovie = 1
        case mainSpecial = 2
        case spinOff = 3
        case relatedContaining = 4
        case other = 5

        static func < (lhs: ResultTier, rhs: ResultTier) -> Bool {
            lhs.rawValue < rhs.rawValue
        }
    }

    private enum SubKind: Int, Comparable {
        case series = 0
        case movie = 1
        case special = 2

        static func < (lhs: SubKind, rhs: SubKind) -> Bool {
            lhs.rawValue < rhs.rawValue
        }
    }

    private struct ParsedEntry {
        let title: CatalogTitle
        let originalIndex: Int
        let tier: ResultTier
        let subKind: SubKind
        let groupKey: String
        let isEnglish: Bool
        let hasOrderNumber: Bool
        let orderNumber: Int
        let subPart: Int
        let year: Int?
    }

    static func sort(_ titles: [CatalogTitle], query: String, preferEnglish: Bool) -> [CatalogTitle] {
        guard titles.count > 1 else { return titles }
        let anchors = queryAnchors(for: query)
        let queryNorm = normalizeText(SearchShortcut.strippedBaseQuery(query))
        let queryWantsMovie = containsMovieKeyword(queryNorm)
        let queryWantsSpecial = containsSpecialKeyword(queryNorm)

        let parsed = titles.enumerated().map { index, title in
            parse(
                title: title,
                originalIndex: index,
                anchors: anchors,
                queryWantsMovie: queryWantsMovie,
                queryWantsSpecial: queryWantsSpecial
            )
        }

        // 记录每个衍生/子系列分组在原始结果中的首次出现位置与体量，让同一衍生剧的所有季稳稳聚在一起。
        var groupFirstIndex: [String: Int] = [:]
        var groupCount: [String: Int] = [:]
        for item in parsed where !item.groupKey.isEmpty {
            if groupFirstIndex[item.groupKey] == nil {
                groupFirstIndex[item.groupKey] = item.originalIndex
            }
            groupCount[item.groupKey, default: 0] += 1
        }

        let sorted = parsed.sorted { lhs, rhs in
            // 明确检索英文时，英文整组优先，内部仍严格按 主系列各季 → 电影 → 特别篇 → 衍生剧 排序。
            if preferEnglish && lhs.isEnglish != rhs.isEnglish {
                return lhs.isEnglish
            }
            if lhs.tier != rhs.tier {
                return lhs.tier < rhs.tier
            }
            // 同在衍生/子系列层级时，先按子系列分组（同一衍生剧的第1季、第2季紧挨一起）。
            if lhs.tier >= .spinOff && lhs.groupKey != rhs.groupKey {
                let lhsMulti = (groupCount[lhs.groupKey] ?? 0) > 1
                let rhsMulti = (groupCount[rhs.groupKey] ?? 0) > 1
                if lhsMulti != rhsMulti {
                    return lhsMulti
                }
                let lhsFirst = groupFirstIndex[lhs.groupKey] ?? lhs.originalIndex
                let rhsFirst = groupFirstIndex[rhs.groupKey] ?? rhs.originalIndex
                if lhsFirst != rhsFirst {
                    return lhsFirst < rhsFirst
                }
                return lhs.groupKey < rhs.groupKey
            }
            // 同一子系列内：正季 → 大电影 → 特别篇。
            if lhs.subKind != rhs.subKind {
                return lhs.subKind < rhs.subKind
            }
            // 普通中文搜索下，同一系列内国语正季连续排完（第1季…第11季），英文版紧跟在后也按季排齐。
            if !preferEnglish && lhs.isEnglish != rhs.isEnglish {
                return !lhs.isEnglish
            }
            // 季数/部数严格按数字递增（未标季号的基准作排第1季之前，例如「模范出租车」→「模范出租车第二季」）。
            if lhs.orderNumber != rhs.orderNumber {
                return lhs.orderNumber < rhs.orderNumber
            }
            if lhs.hasOrderNumber != rhs.hasOrderNumber {
                return !lhs.hasOrderNumber
            }
            if lhs.subPart != rhs.subPart {
                return lhs.subPart < rhs.subPart
            }
            // 无季号差异时（例如多部剧场版或年份版），按年份升序。
            if let ly = lhs.year, let ry = rhs.year, ly != ry {
                return ly < ry
            }
            if lhs.title.name != rhs.title.name {
                let cmp = lhs.title.name.localizedStandardCompare(rhs.title.name)
                if cmp != .orderedSame {
                    return cmp == .orderedAscending
                }
            }
            return lhs.originalIndex < rhs.originalIndex
        }

        return sorted.map(\.title)
    }

    /// 供本地片库搜索复用：按相关性分级 + 同系列/年份/部数自然序排列（例如 EVA TV → 剧场版按上映年代）。
    static func sortLocalMatches(_ scored: [(item: LocalMediaItem, score: Int)], query: String) -> [LocalMediaItem] {
        guard scored.count > 1 else { return scored.map(\.item) }
        let anchors = queryAnchors(for: query)

        return scored.sorted(by: { (lhs: (item: LocalMediaItem, score: Int), rhs: (item: LocalMediaItem, score: Int)) -> Bool in
            let lBucket = scoreBucket(lhs.score)
            let rBucket = scoreBucket(rhs.score)
            if lBucket != rBucket {
                return lBucket > rBucket
            }
            // 同档相关度内：主剧集（多季合集）优先于单部剧场版/衍生电影，再按年份升序、数字自然序。
            let lExact = anchors.contains(SearchTitleKey.compact(lhs.item.title))
            let rExact = anchors.contains(SearchTitleKey.compact(rhs.item.title))
            if lExact != rExact {
                return lExact
            }
            let lIsSeries = lhs.item.kind == .series
            let rIsSeries = rhs.item.kind == .series
            if lIsSeries != rIsSeries {
                return lIsSeries
            }
            if let ly = lhs.item.year, let ry = rhs.item.year, ly != ry {
                return ly < ry
            }
            let lNum = extractInstallmentNumber(from: normalizeText(lhs.item.title)) ?? Int.max
            let rNum = extractInstallmentNumber(from: normalizeText(rhs.item.title)) ?? Int.max
            if lNum != rNum {
                return lNum < rNum
            }
            if lhs.score != rhs.score {
                return lhs.score > rhs.score
            }
            return lhs.item.title.localizedStandardCompare(rhs.item.title) == .orderedAscending
        }).map(\.item)
    }

    private static func scoreBucket(_ score: Int) -> Int {
        if score >= 90 { return 3 }
        if score >= 68 { return 2 }
        return 1
    }

    // MARK: - Title Parsing

    private static func queryAnchors(for query: String) -> [String] {
        let base = SearchShortcut.strippedBaseQuery(query)
        let canonical = SearchShortcut.canonicalQuery(base)
        let rawCandidates = [canonical, base]
            + SearchShortcut.names(for: canonical)
            + SearchShortcut.names(for: base)
        var seen: Set<String> = []
        return rawCandidates
            .map(SearchTitleKey.compact)
            .filter { !$0.isEmpty && seen.insert($0).inserted }
            .sorted { $0.count > $1.count }
    }

    private static func parse(
        title: CatalogTitle,
        originalIndex: Int,
        anchors: [String],
        queryWantsMovie: Bool,
        queryWantsSpecial: Bool
    ) -> ParsedEntry {
        let norm = normalizeText(title.name)
        let isEnglish = title.isEnglishEdition
        let year = extractYear(from: norm) ?? extractYear(from: normalizeText(title.subtitle))

        let cleaned = stripLanguageAndNoise(from: norm)
        let isMovie = !queryWantsMovie && containsMovieKeyword(cleaned)
        let isSpecial = !queryWantsSpecial && containsSpecialKeyword(cleaned)
        let subPart = extractSubPart(from: cleaned)

        let numberMatch = extractOrderNumber(from: cleaned, isMovie: isMovie)
        let prefixCompact: String
        if let prefix = numberMatch.prefixBeforeMarker {
            prefixCompact = SearchTitleKey.compact(prefix)
        } else {
            prefixCompact = SearchTitleKey.compact(stripSubPartAndYear(from: cleaned))
        }
        let fullCompact = SearchTitleKey.compact(cleaned)

        // 归类：严格区分为 主系列正剧 / 主系列大电影 / 主系列特别篇 / 衍生剧 / 相关
        let tier: ResultTier
        let subKind: SubKind
        let groupKey: String

        if isMovie {
            subKind = .movie
        } else if isSpecial {
            subKind = .special
        } else {
            subKind = .series
        }

        let matchedAnchor = anchors.first { anchor in
            prefixCompact == anchor || fullCompact == anchor
        }
        let startsWithAnchor = anchors.first { anchor in
            prefixCompact.hasPrefix(anchor) || fullCompact.hasPrefix(anchor)
        }
        let containsAnchor = anchors.first { anchor in
            fullCompact.contains(anchor)
        }

        if matchedAnchor != nil {
            if isMovie {
                tier = .mainMovie
            } else if isSpecial {
                tier = .mainSpecial
            } else {
                tier = .mainSeries
            }
            groupKey = ""
        } else if let anchor = startsWithAnchor {
            let remainderAfterAnchor = String(prefixCompact.dropFirst(anchor.count))
            let isSpinOffBranch = remainderAfterAnchor.hasPrefix("之")

            if isMovie && !isSpinOffBranch {
                tier = .mainMovie
                groupKey = ""
            } else if isSpecial && !isSpinOffBranch {
                tier = .mainSpecial
                groupKey = ""
            } else {
                // 例如「汪汪队之小砾与工程家族 第一季」→ prefixCompact = "汪汪队之小砾与工程家族"，
                // 季号前有独立子系列名，归入衍生剧并以 prefixCompact 分组，组内按正季/电影/特别篇及季数递增。
                tier = .spinOff
                groupKey = normalizedGroupKey(from: prefixCompact)
            }
        } else if containsAnchor != nil {
            tier = .relatedContaining
            groupKey = normalizedGroupKey(from: prefixCompact)
        } else {
            tier = .other
            groupKey = normalizedGroupKey(from: prefixCompact)
        }

        return ParsedEntry(
            title: title,
            originalIndex: originalIndex,
            tier: tier,
            subKind: subKind,
            groupKey: groupKey,
            isEnglish: isEnglish,
            hasOrderNumber: numberMatch.number != nil,
            orderNumber: numberMatch.number ?? 0,
            subPart: subPart,
            year: year
        )
    }

    private static func normalizedGroupKey(from prefixCompact: String) -> String {
        let stripped = stripSpecialWords(from: stripMovieWords(from: prefixCompact))
        return stripped.isEmpty ? prefixCompact : stripped
    }

    private static func normalizeText(_ raw: String) -> String {
        let simplified = raw.applyingTransform(StringTransform("Traditional-Simplified"), reverse: false) ?? raw
        return simplified
            .folding(options: [.caseInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func stripLanguageAndNoise(from input: String) -> String {
        var text = input
        // 先去除括号内的语言/清晰度/年份标注
        let parenNoise = #"[\(\[（【]\s*(?:纯英文|英语原声|英文原声|英文版|英语版|原声版|国语版|中文版|中文配音|粤语版|日语版|韩语版|英配|中配|双语|普通话|英语|英文|原声|国语|粤语|日语|韩语|english|hd|4k|蓝光|修复版|未删减版|重制版|tv版|动画版|(?:19|20)\d{2})\s*[\)\]）】]"#
        text = text.replacingOccurrences(of: parenNoise, with: " ", options: .regularExpression)
        // 去除独立的语言后缀/前缀词
        let langWords = #"(?:纯英文|英语原声|英文原声|英文版|英语版|原声版|国语版|中文版|中文配音|粤语版|日语版|韩语版|英配|中配|双语版|普通话版|英语|英文|原声|国语|普通话|粤语|双语|\benglish\b)"#
        text = text.replacingOccurrences(of: langWords, with: " ", options: .regularExpression)
        // 去除末尾孤立年份（如「汪汪队立大功 2023」）
        text = text.replacingOccurrences(of: #"[\s·\-_/]+(?:19|20)\d{2}$"#, with: "", options: .regularExpression)
        return text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    private static func stripSubPartAndYear(from input: String) -> String {
        var text = input
        text = text.replacingOccurrences(of: #"[\(\[（【]?\s*(?:上篇|下篇|前篇|后篇|完结篇|上季|下季|[上中下])\s*[\)\]）】]?$"#, with: "", options: .regularExpression)
        text = text.replacingOccurrences(of: #"(?:19|20)\d{2}$"#, with: "", options: .regularExpression)
        return text.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func containsMovieKeyword(_ text: String) -> Bool {
        let keywords = ["大电影", "剧场版", "电影版", "the movie"]
        if keywords.contains(where: { text.contains($0) }) { return true }
        return text.range(of: #"(?:^|[\s:：·\-—])movie(?:$|[\s:：·\-—0-9])|电影$"#, options: .regularExpression) != nil
    }

    private static func containsSpecialKeyword(_ text: String) -> Bool {
        let keywords = [
            "特别篇", "特典", "番外", "前传", "后传", "彩蛋", "花絮",
            "合集", "精选", "儿歌", "绘本", "总集篇", "短片", "迷你剧", "小剧场", "玩具"
        ]
        if keywords.contains(where: { text.contains($0) }) { return true }
        return text.range(of: #"(?:^|[\s:：·\-—(（])(?:ova|oad|sp|special|shorts?)(?:$|[\s:：·\-—)）0-9])"#, options: .regularExpression) != nil
    }

    private static func stripMovieWords(from compact: String) -> String {
        compact.replacingOccurrences(of: #"大电影|剧场版|电影版|电影|themovie|movie"#, with: "", options: .regularExpression)
    }

    private static func stripSpecialWords(from compact: String) -> String {
        compact.replacingOccurrences(
            of: #"特别篇|特典|番外|前传|后传|彩蛋|花絮|合集|精选|儿歌|绘本|总集篇|短片|迷你剧|小剧场|玩具|ova|oad|special|sp"#,
            with: "",
            options: .regularExpression
        )
    }

    private static func extractYear(from text: String) -> Int? {
        guard let regex = try? NSRegularExpression(pattern: #"(?:^|[^\d])((?:19|20)\d{2})(?:$|[^\d])"#),
              let match = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
              let range = Range(match.range(at: 1), in: text) else {
            return nil
        }
        return Int(text[range])
    }

    private static func extractSubPart(from text: String) -> Int {
        if text.range(of: #"(?:上篇|前篇|part\s*1|[\(\[（【\s]上[\)\]）】]?$)"#, options: .regularExpression) != nil { return 1 }
        if text.range(of: #"(?:中篇|part\s*2|[\(\[（【\s]中[\)\]）】]?$)"#, options: .regularExpression) != nil { return 2 }
        if text.range(of: #"(?:下篇|后篇|part\s*3|[\(\[（【\s]下[\)\]）】]?$)"#, options: .regularExpression) != nil { return 3 }
        if text.range(of: #"(?:完结篇|终篇)"#, options: .regularExpression) != nil { return 4 }
        return 0
    }

    private static func extractOrderNumber(from text: String, isMovie: Bool) -> (number: Int?, prefixBeforeMarker: String?) {
        let nsText = text as NSString
        let fullRange = NSRange(location: 0, length: nsText.length)

        // 1. 显式季/部标记：「第1季」「第十一季」「第10部」「二季」「Season 2」「S03」
        let explicitPatterns = [
            #"第\s*([0-9一二三四五六七八九十百两]+)\s*[季辑部]"#,
            #"(?:^|[\s:：·\-—])([一二三四五六七八九十两]+)\s*季(?=$|[\s:：·\-—])"#,
            #"(?:^|[\s:：·\-—])(?:season\s*|s)0*([0-9]{1,2})(?=$|[\s:：·\-—])"#
        ]
        for pattern in explicitPatterns {
            if let regex = try? NSRegularExpression(pattern: pattern, options: .caseInsensitive),
               let match = regex.firstMatch(in: text, range: fullRange),
               match.range(at: 1).location != NSNotFound {
                let token = nsText.substring(with: match.range(at: 1))
                if let value = parseNumberToken(token), value > 0 {
                    let prefix = nsText.substring(to: match.range.location)
                    return (value, prefix)
                }
            }
        }

        // 2. 紧跟在片名后的阿拉伯数字续集/季号（1..30），如「庆余年2」「超级飞侠17史前大救援」「大电影2超能大冒险」
        //    （排除 4 位年份、4K/3D 清晰度标记以及「集/话/年」等单位词）
        if let regex = try? NSRegularExpression(pattern: #"(?<=[\p{Han}a-zA-Z])\s*([1-9][0-9]?)(?=$|[\s:：\-—·]|(?![集话話年分秒])[\p{Han}])"#),
           let match = regex.firstMatch(in: text, range: fullRange),
           match.range(at: 1).location != NSNotFound {
            let token = nsText.substring(with: match.range(at: 1))
            if let value = Int(token), (1...30).contains(value) {
                let prefix = nsText.substring(to: match.range.location)
                return (value, prefix)
            }
        }

        // 3. 罗马数字续集号（常见于电影/英文剧集，如 II / III / IV）
        if isMovie || text.contains(" ") {
            if let regex = try? NSRegularExpression(pattern: #"(?<=\s)(ii|iii|iv|v|vi|vii|viii|ix|x)(?=$|[\s:：\-—·])"#, options: .caseInsensitive),
               let match = regex.firstMatch(in: text, range: fullRange),
               let value = parseRomanToken(nsText.substring(with: match.range(at: 1))) {
                let prefix = nsText.substring(to: match.range.location)
                return (value, prefix)
            }
        }

        return (nil, nil)
    }

    private static func extractInstallmentNumber(from text: String) -> Int? {
        extractOrderNumber(from: text, isMovie: true).number
    }

    private static func parseNumberToken(_ token: String) -> Int? {
        if let digits = Int(token) { return digits }
        let digits: [Character: Int] = [
            "零": 0, "〇": 0, "一": 1, "二": 2, "两": 2, "三": 3, "四": 4,
            "五": 5, "六": 6, "七": 7, "八": 8, "九": 9
        ]
        var total = 0
        var current = 0
        for ch in token {
            if let value = digits[ch] {
                current = value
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

    private static func parseRomanToken(_ token: String) -> Int? {
        switch token.lowercased() {
        case "i": 1
        case "ii": 2
        case "iii": 3
        case "iv": 4
        case "v": 5
        case "vi": 6
        case "vii": 7
        case "viii": 8
        case "ix": 9
        case "x": 10
        default: nil
        }
    }
}

/// 影视拼音首字母 / 全拼在线智能联想解析器：
/// 当用户用遥控器只敲 3~8 位首字母（如 `lmr`、`wczt`、`blhdjc`、`zsdfll`）而本地片名索引尚未收录时，
/// 并发查询国内影视联想接口并用 `SearchTitleKey` + 跨源共识投票验真，快速还原精准中文片名。
actor PinyinSuggestionResolver {
    static let shared = PinyinSuggestionResolver()

    private let session: URLSession
    private var cache: [String: [String]] = [:]

    init() {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 2.5
        config.timeoutIntervalForResource = 3.5
        self.session = URLSession(configuration: config)
    }

    func resolve(_ rawQuery: String) async -> [String] {
        let key = SearchTitleKey.compact(rawQuery)
        guard key.count >= 2, TitleSearchIndex.isRomanized(key) else { return [] }
        if let cached = cache[key] {
            return cached
        }
        guard let encoded = key.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) else { return [] }

        let session = self.session
        let batches = await withTaskGroup(of: [String].self) { group in
            group.addTask {
                await Self.fetchYouku(encoded: encoded, session: session)
            }
            group.addTask {
                await Self.fetchIQIYI(encoded: encoded, session: session)
            }
            group.addTask {
                await Self.fetchBilibili(encoded: encoded, session: session)
            }
            var collected: [[String]] = []
            for await batch in group where !batch.isEmpty {
                collected.append(batch)
            }
            return collected
        }

        let ranked = Self.rankRemoteCandidates(batches, for: key)
        if cache.count >= 128 {
            cache.removeAll(keepingCapacity: true)
        }
        cache[key] = ranked
        return ranked
    }

    /// 对多源影视联想候选做 `SearchTitleKey` 拼音验真与跨平台共识打分，过滤乱码与无关词。
    static func rankRemoteCandidates(_ batches: [[String]], for rawQuery: String) -> [String] {
        let query = SearchTitleKey.compact(rawQuery)
        guard query.count >= 2, TitleSearchIndex.isRomanized(query) else { return [] }

        struct Bucket {
            var display: String
            var keyScore: Int
            var sourceCount: Int
            var rankBonus: Int
        }

        var buckets: [String: Bucket] = [:]
        for batch in batches {
            var seenInSource: Set<String> = []
            for (idx, rawItem) in batch.prefix(8).enumerated() {
                let candidates = Self.normalizedChineseCandidates(from: rawItem)
                for candidate in candidates {
                    let compact = SearchTitleKey.compact(candidate)
                    guard !compact.isEmpty, compact.count <= 18 else { continue }
                    let keyScore = SearchTitleKey(candidate).score(query, romanized: true)
                    guard keyScore >= 58 else { continue }
                    guard seenInSource.insert(compact).inserted else { continue }

                    let posBonus = max(0, 14 - idx * 2)
                    if var existing = buckets[compact] {
                        existing.sourceCount += 1
                        existing.rankBonus += posBonus
                        if candidate.count < existing.display.count {
                            existing.display = candidate
                        }
                        buckets[compact] = existing
                    } else {
                        buckets[compact] = Bucket(
                            display: candidate,
                            keyScore: keyScore,
                            sourceCount: 1,
                            rankBonus: posBonus
                        )
                    }
                }
            }
        }

        return buckets.values
            .sorted { lhs, rhs in
                let ls = lhs.keyScore + (lhs.sourceCount - 1) * 48 + lhs.rankBonus
                let rs = rhs.keyScore + (rhs.sourceCount - 1) * 48 + rhs.rankBonus
                if ls != rs { return ls > rs }
                if lhs.display.count != rhs.display.count { return lhs.display.count < rhs.display.count }
                return lhs.display < rhs.display
            }
            .prefix(6)
            .map(\.display)
    }

    private static func normalizedChineseCandidates(from raw: String) -> [String] {
        var text = raw.precomposedStringWithCanonicalMapping
            .applyingTransform(StringTransform("Traditional-Simplified"), reverse: false) ?? raw
        text = text.trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: ".。…《》「」【】()（）")))
        guard text.range(of: #"\p{Han}"#, options: .regularExpression) != nil else { return [] }

        let noise = #"(?i)\s*(?:免费观看|在线观看|完整版|全集|高清版?|未删减版?|中配版?|普通话版?|国语版?|粤语版?|日语版?|美剧|英剧|韩剧|日剧|电视剧|动漫|电影|视频)$"#
        text = text.replacingOccurrences(of: noise, with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return [] }

        var results = [text]
        let baseWithoutSeason = text
            .replacingOccurrences(of: #"\s*(?:第\s*[0-9一二两三四五六七八九十百]+\s*季|Season\s*\d+)$"#, with: "", options: [.regularExpression, .caseInsensitive])
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if !baseWithoutSeason.isEmpty && baseWithoutSeason != text {
            results.insert(baseWithoutSeason, at: 0)
        }
        return results
    }

    private static func fetchYouku(encoded: String, session: URLSession) async -> [String] {
        guard let url = URL(string: "https://tip.soku.com/search_tip_1?query=\(encoded)") else { return [] }
        var req = URLRequest(url: url)
        req.setValue("Mozilla/5.0", forHTTPHeaderField: "User-Agent")
        guard let (data, resp) = try? await session.data(for: req),
              let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let list = obj["r"] as? [[String: Any]] else { return [] }
        return list.compactMap { $0["w"] as? String }
    }

    private static func fetchIQIYI(encoded: String, session: URLSession) async -> [String] {
        guard let url = URL(string: "https://suggest.video.iqiyi.com/?if=mobile&key=\(encoded)") else { return [] }
        var req = URLRequest(url: url)
        req.setValue("Mozilla/5.0", forHTTPHeaderField: "User-Agent")
        guard let (data, resp) = try? await session.data(for: req),
              let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let list = obj["data"] as? [[String: Any]] else { return [] }
        return list.compactMap { $0["name"] as? String }
    }

    private static func fetchBilibili(encoded: String, session: URLSession) async -> [String] {
        guard let url = URL(string: "https://s.search.bilibili.com/main/suggest?term=\(encoded)") else { return [] }
        var req = URLRequest(url: url)
        req.setValue("Mozilla/5.0", forHTTPHeaderField: "User-Agent")
        guard let (data, resp) = try? await session.data(for: req),
              let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let result = obj["result"] as? [String: Any],
              let list = result["tag"] as? [[String: Any]] else { return [] }
        return list.compactMap { ($0["value"] as? String) ?? ($0["term"] as? String) }
    }
}
