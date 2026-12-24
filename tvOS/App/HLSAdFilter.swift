import Foundation
import Network
import OSLog
import Security

/// HLS（.m3u8）在线片源插播广告识别与无感过滤（同步自 Mac 端 `hls_adfilter.py`）。
///
/// 采用五重高精度规则识别中插/片尾广告片段：
/// 1. 帧率网格异常与整数秒主网格异常（含 25/30fps 公倍网格高置信放宽与全整数正片防误判）；
/// 2. 重复时长指纹与重复切片 URI 路径指纹（识别同帧率多处插播，自动避开 Byte-Range 单文件流）；
/// 3. 稀疏不连续夹心块（常规线路里夹在长正片块之间的 4~45 秒短不连续片段）；
/// 4. 独立广告域名/路径特征块；
/// 5. 周期性伪造断点节拍异常（如 5 片倍数节拍中相邻拆分广告对、以及严格固定节拍下的时长突变块）。
///
/// 安全保护：
/// - 仅对点播清单（含 `#EXT-X-ENDLIST` 且时长 >= 3 分钟、切片数 >= 20）启用；
/// - 保留 `#EXT-X-KEY` / `#EXT-X-MAP` 并将所有保留切片及属性 URI 改写为绝对地址；
/// - 含独立音轨的主清单跳过过滤，确保多音轨完整；
/// - 总移除时长超过正片 15% 或 5 分钟时自动放弃过滤并回退原地址，避免误删正片。
enum HLSAdFilter {
    static let userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15"
    static let playlistByteLimit = 5_000_000
    static let fetchTimeout: TimeInterval = 5.5
    static let minVODSeconds = 180.0
    static let minVODSegments = 20
    static let maxAdSecondsPerBlock = 60.0
    static let maxRemovedRatio = 0.15
    static let maxRemovedTotalSeconds = 300.0

    private static let fpsGrid: [Double] = [24.0, 25.0, 30.0, 24000.0 / 1001.0, 30000.0 / 1001.0]
    private static let fpsTolerance = 0.035

    private static let uriAttrRegex = try! NSRegularExpression(pattern: #"URI="([^"]+)""#)
    private static let resolutionRegex = try! NSRegularExpression(pattern: #"RESOLUTION=(\d+)x(\d+)"#, options: .caseInsensitive)
    private static let bandwidthRegex = try! NSRegularExpression(pattern: #"BANDWIDTH=(\d+)"#, options: .caseInsensitive)
    private static let adPathRegex = try! NSRegularExpression(
        pattern: #"(?:^|/)(?:ad|ads|advert|adverts|guanggao|promo|sponsor)(?:/|_|-|\.)"#,
        options: .caseInsensitive
    )

    struct Segment: Sendable {
        let duration: Double
        let uri: String
        let extinfLine: String
        let extraLines: [String]
        let keyLine: String?
        let mapLine: String?
    }

    struct QualityVariant: Sendable, Equatable {
        let url: URL
        let width: Int
        let height: Int
        let bandwidth: Int
        let tier: Int
    }

    struct AdRange: Sendable, Equatable {
        let start: Double
        let end: Double
    }

    struct AdFilterResult: Sendable, Equatable {
        let playlist: String
        let removedBlocks: Int
        let removedSegments: Int
        let removedSeconds: Double
        let adRanges: [AdRange]
        let mediaURL: URL

        var summaryText: String? {
            guard removedBlocks > 0, removedSegments > 0 else { return nil }
            let seconds = max(1, Int(removedSeconds.rounded()))
            if seconds >= 60 {
                let mins = seconds / 60
                let rem = seconds % 60
                let span = rem > 0 ? "\(mins) 分 \(rem) 秒" : "\(mins) 分钟"
                return "已跳过 \(removedBlocks) 段插播广告 · \(span)"
            }
            return "已跳过 \(removedBlocks) 段插播广告 · \(seconds) 秒"
        }
    }

    struct PreparedStream: Sendable {
        let playURL: URL
        let originalURL: URL
        let adResult: AdFilterResult?
        let hasSeparateAudio: Bool
    }

    // MARK: - Master Playlist

    static func parseMasterVariants(text: String, baseURL: URL) -> (variants: [QualityVariant], hasSeparateAudio: Bool) {
        let cleaned = stripBOM(text)
        let lines = cleaned
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        guard lines.contains(where: { $0.hasPrefix("#EXT-X-STREAM-INF:") }) else {
            return ([], false)
        }
        let hasAudio = lines.contains {
            $0.hasPrefix("#EXT-X-MEDIA:") && $0.contains("TYPE=AUDIO") && $0.contains("URI=\"")
        }

        var variants: [QualityVariant] = []
        var seen: Set<URL> = []
        var pendingInf: String?

        for line in lines {
            if line.hasPrefix("#EXT-X-STREAM-INF:") {
                pendingInf = line
            } else if let inf = pendingInf, !line.hasPrefix("#") {
                let width: Int
                let height: Int
                if let match = firstMatch(resolutionRegex, in: inf),
                   let wr = Range(match.range(at: 1), in: inf),
                   let hr = Range(match.range(at: 2), in: inf),
                   let w = Int(inf[wr]), let h = Int(inf[hr]) {
                    width = w
                    height = h
                } else {
                    width = 0
                    height = 0
                }
                let bandwidth: Int
                if let match = firstMatch(bandwidthRegex, in: inf),
                   let br = Range(match.range(at: 1), in: inf),
                   let bw = Int(inf[br]) {
                    bandwidth = bw
                } else {
                    bandwidth = 0
                }
                if let resolved = resolveURL(line, relativeTo: baseURL), seen.insert(resolved).inserted {
                    variants.append(QualityVariant(
                        url: resolved,
                        width: width,
                        height: height,
                        bandwidth: bandwidth,
                        tier: qualityTier(width: width, height: height)
                    ))
                }
                pendingInf = nil
            }
        }

        variants.sort { lhs, rhs in
            if lhs.tier != rhs.tier { return lhs.tier > rhs.tier }
            let la = lhs.width * lhs.height
            let ra = rhs.width * rhs.height
            if la != ra { return la > ra }
            return lhs.bandwidth > rhs.bandwidth
        }
        return (variants, hasAudio)
    }

    static func parseMasterBestVariant(text: String, baseURL: URL) -> URL? {
        let parsed = parseMasterVariants(text: text, baseURL: baseURL)
        guard !parsed.hasSeparateAudio, let best = parsed.variants.first else { return nil }
        return best.url
    }

    private static func qualityTier(width: Int, height: Int) -> Int {
        guard width > 0 || height > 0 else { return 0 }
        let effH = max(height, Int((Double(width) * 9.0 / 16.0).rounded()))
        if width >= 3400 || effH >= 1900 { return 4 }
        if width >= 2300 || effH >= 1300 { return 3 }
        if width >= 1700 || effH >= 960 { return 2 }
        if width >= 1150 || effH >= 660 { return 1 }
        return 0
    }

    // MARK: - Media Playlist Filtering

    static func filterM3U8(_ text: String, baseURL: URL) -> AdFilterResult {
        let parsed = parseMediaPlaylist(text, baseURL: baseURL)
        guard parsed.hasEndlist, !parsed.blocks.isEmpty else {
            return AdFilterResult(playlist: text, removedBlocks: 0, removedSegments: 0, removedSeconds: 0, adRanges: [], mediaURL: baseURL)
        }

        let adIndices = detectAdBlocks(parsed.blocks)
        guard !adIndices.isEmpty else {
            return AdFilterResult(playlist: text, removedBlocks: 0, removedSegments: 0, removedSeconds: 0, adRanges: [], mediaURL: baseURL)
        }

        var adRanges: [AdRange] = []
        var removedSegments = 0
        var removedSeconds = 0.0
        var cursor = 0.0
        for (index, block) in parsed.blocks.enumerated() {
            let dur = block.reduce(0.0) { $0 + $1.duration }
            if adIndices.contains(index) {
                removedSegments += block.count
                removedSeconds += dur
                if let last = adRanges.last, abs(last.end - cursor) < 0.05 {
                    adRanges[adRanges.count - 1] = AdRange(start: last.start, end: cursor + dur)
                } else {
                    adRanges.append(AdRange(start: cursor, end: cursor + dur))
                }
            }
            cursor += dur
        }

        var out: [String] = parsed.headers.isEmpty ? ["#EXTM3U", "#EXT-X-VERSION:3"] : parsed.headers
        if out.first?.hasPrefix("#EXTM3U") != true {
            out.insert("#EXTM3U", at: 0)
        }

        var emittedAny = false
        var lastBlockIndex: Int?
        var emittedKey: String?
        var emittedMap: String?

        for (index, block) in parsed.blocks.enumerated() {
            if adIndices.contains(index) { continue }
            if emittedAny, let last = lastBlockIndex, index != last {
                out.append("#EXT-X-DISCONTINUITY")
            }
            for seg in block {
                if seg.keyLine != emittedKey {
                    out.append(seg.keyLine ?? "#EXT-X-KEY:METHOD=NONE")
                    emittedKey = seg.keyLine
                }
                if let mapLine = seg.mapLine, mapLine != emittedMap {
                    out.append(mapLine)
                    emittedMap = mapLine
                }
                out.append(contentsOf: seg.extraLines)
                out.append(seg.extinfLine)
                out.append(seg.uri)
                emittedAny = true
            }
            lastBlockIndex = index
        }

        guard emittedAny else {
            return AdFilterResult(playlist: text, removedBlocks: 0, removedSegments: 0, removedSeconds: 0, adRanges: [], mediaURL: baseURL)
        }
        out.append("#EXT-X-ENDLIST")
        let roundedRanges = adRanges.map { AdRange(start: round2($0.start), end: round2($0.end)) }
        return AdFilterResult(
            playlist: out.joined(separator: "\n") + "\n",
            removedBlocks: roundedRanges.count,
            removedSegments: removedSegments,
            removedSeconds: round2(removedSeconds),
            adRanges: roundedRanges,
            mediaURL: baseURL
        )
    }

    static func parseMediaPlaylist(_ text: String, baseURL: URL) -> (headers: [String], blocks: [[Segment]], hasEndlist: Bool) {
        let lines = stripBOM(text).components(separatedBy: .newlines)
        var headers: [String] = []
        var blocks: [[Segment]] = [[]]
        var hasEndlist = false
        var seenSegment = false
        var activeKey: String?
        var activeMap: String?
        var pendingExtinf: String?
        var pendingDuration: Double?
        var pendingExtra: [String] = []

        for raw in lines {
            let line = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if line.isEmpty { continue }
            if line == "#EXT-X-ENDLIST" {
                hasEndlist = true
                continue
            }
            if line == "#EXT-X-DISCONTINUITY" {
                if let last = blocks.last, !last.isEmpty {
                    blocks.append([])
                }
                continue
            }
            if line.hasPrefix("#EXT-X-KEY:") {
                activeKey = resolveAttrURI(in: line, baseURL: baseURL)
                continue
            }
            if line.hasPrefix("#EXT-X-MAP:") {
                activeMap = resolveAttrURI(in: line, baseURL: baseURL)
                continue
            }
            if line.hasPrefix("#EXTINF:") {
                pendingExtinf = line
                let afterColon = line.dropFirst("#EXTINF:".count)
                let durPart = afterColon.split(separator: ",", maxSplits: 1, omittingEmptySubsequences: false).first ?? ""
                pendingDuration = Double(durPart.trimmingCharacters(in: .whitespaces)) ?? 0.0
                continue
            }
            if line.hasPrefix("#") {
                let isPerSegmentTag = line.hasPrefix("#EXT-X-BYTERANGE:") || line.hasPrefix("#EXT-X-PROGRAM-DATE-TIME:")
                if !seenSegment && !isPerSegmentTag {
                    headers.append(line)
                } else if pendingExtinf != nil || isPerSegmentTag {
                    pendingExtra.append(line)
                }
                continue
            }
            if let extinf = pendingExtinf {
                seenSegment = true
                let absURI = resolveURL(line, relativeTo: baseURL)?.absoluteString ?? line
                blocks[blocks.count - 1].append(Segment(
                    duration: max(0.0, pendingDuration ?? 0.0),
                    uri: absURI,
                    extinfLine: extinf,
                    extraLines: pendingExtra,
                    keyLine: activeKey,
                    mapLine: activeMap
                ))
                pendingExtinf = nil
                pendingDuration = nil
                pendingExtra = []
            }
        }

        let nonEmpty = blocks.filter { !$0.isEmpty }
        return (headers, nonEmpty, hasEndlist)
    }

    static func detectAdBlocks(_ blocks: [[Segment]]) -> Set<Int> {
        let allSegments = blocks.flatMap { $0 }
        let totalSegs = allSegments.count
        let totalDur = allSegments.reduce(0.0) { $0 + $1.duration }
        guard totalSegs >= minVODSegments, totalDur >= minVODSeconds, blocks.count >= 2 else {
            return []
        }

        let durations = allSegments.compactMap { $0.duration > 0 ? $0.duration : nil }
        guard !durations.isEmpty else { return [] }
        let medSegDur = median(durations)
        let (domFPS, domCoverage) = dominantFPS(durations)
        let intCoverage = Double(durations.reduce(0) { $0 + (abs($1 - $1.rounded()) <= 0.02 ? 1 : 0) }) / Double(durations.count)
        let blockDurs = blocks.map { $0.reduce(0.0) { $0 + $1.duration } }
        let blockCount = blocks.count

        var adIndices: Set<Int> = []

        // 规则 1：帧率网格异常（支持合并被伪造 DISCONTINUITY 拆成相邻 2~3 块的同一段广告；
        // 高置信度主帧率下同步识别 25/30fps 公倍网格导致的 45%~59% 偏离块）
        if domCoverage >= 0.88 && totalSegs >= 30 {
            let nonDomCounts = blocks.map { block in
                block.reduce(0) { $0 + (fitsFPS($1.duration, domFPS) ? 0 : 1) }
            }
            let anomalous = (0..<blockCount).map { i in
                let count = blocks[i].count
                let nonDom = nonDomCounts[i]
                let ratio = Double(nonDom) / Double(count)
                if ratio >= 0.60 { return true }
                if domCoverage >= 0.94 && count <= 12 && (4.0...maxAdSecondsPerBlock).contains(blockDurs[i]) {
                    if nonDom >= 3 && ratio >= 0.45 { return true }
                    let avgDur = blockDurs[i] / Double(count)
                    if nonDom >= 2 && ratio >= 0.40 && (avgDur <= medSegDur * 0.68 || avgDur >= medSegDur * 1.6) {
                        return true
                    }
                }
                return false
            }
            var i = 0
            while i < blockCount {
                guard anomalous[i] else { i += 1; continue }
                var j = i
                while j < blockCount && anomalous[j] { j += 1 }
                let runSegs = (i..<j).reduce(0) { $0 + blocks[$1].count }
                let runDur = (i..<j).reduce(0.0) { $0 + blockDurs[$1] }
                let runNonDom = (i..<j).reduce(0) { $0 + nonDomCounts[$1] }
                let avgDur = runDur / Double(max(1, runSegs))
                let isValidRun = runDur >= 4.0 && runDur <= maxAdSecondsPerBlock
                    && runSegs <= 16
                    && (runNonDom >= 2 || (runNonDom >= 1 && runDur >= 8.0 && avgDur >= medSegDur * 1.8))
                if isValidRun && !(i == 0 && runNonDom < 2) {
                    adIndices.formUnion(i..<j)
                }
                i = j
            }
        }

        // 规则 1b：整数秒主网格异常（对抗全 5.0s 等整数正片被少数 30fps 小数广告反夺主帧率的线路）
        if intCoverage >= 0.92 && totalSegs >= 30 {
            for i in 1..<blockCount where !adIndices.contains(i) {
                let block = blocks[i]
                let bDur = blockDurs[i]
                guard (4.0...maxAdSecondsPerBlock).contains(bDur), (2...16).contains(block.count) else { continue }
                let nonInt = block.reduce(0) { $0 + (abs($1.duration - $1.duration.rounded()) > 0.02 ? 1 : 0) }
                let avgDur = bDur / Double(block.count)
                if nonInt >= 3
                    && Double(nonInt) / Double(block.count) >= 0.60
                    && (avgDur <= medSegDur * 0.72 || avgDur >= medSegDur * 1.45) {
                    adIndices.insert(i)
                }
            }
        }

        // 规则 2：同一集内重复出现的非平凡时长指纹（含相邻短块拼接，可识别与正片同帧率的重复广告）
        // 先匹配单块指纹，再匹配未命中单块指纹的相邻块组合，防止把广告前后相同的正片块一并吞掉
        let denseBlocks = blockCount > 24
        var singleOccurrences: [[Int]: [(Int, Int)]] = [:]
        for i in 0..<blockCount {
            if (2...12).contains(blocks[i].count), (5.0...maxAdSecondsPerBlock).contains(blockDurs[i]) {
                let sig = blocks[i].map { Int(($0.duration * 100.0).rounded()) }
                if isNontrivialSignature(sig, denseBlocks: denseBlocks) {
                    singleOccurrences[sig, default: []].append((i, i + 1))
                }
            }
        }
        var repeatedSingleBlocks: Set<Int> = []
        for spans in singleOccurrences.values where spans.count >= 2 {
            for (start, end) in spans {
                repeatedSingleBlocks.formUnion(start..<end)
            }
        }
        adIndices.formUnion(repeatedSingleBlocks)

        var pairOccurrences: [[Int]: [(Int, Int)]] = [:]
        for i in 0..<(blockCount - 1) {
            guard !repeatedSingleBlocks.contains(i), !repeatedSingleBlocks.contains(i + 1) else { continue }
            guard blocks[i].count <= 8, blocks[i + 1].count <= 8 else { continue }
            let pairSegs = blocks[i].count + blocks[i + 1].count
            let pairDur = blockDurs[i] + blockDurs[i + 1]
            if (3...12).contains(pairSegs), (5.0...maxAdSecondsPerBlock).contains(pairDur) {
                let sig = (blocks[i] + blocks[i + 1]).map { Int(($0.duration * 100.0).rounded()) }
                if isNontrivialSignature(sig, denseBlocks: denseBlocks) {
                    pairOccurrences[sig, default: []].append((i, i + 2))
                }
            }
        }
        for spans in pairOccurrences.values {
            var nonOverlapping: [(Int, Int)] = []
            var lastEnd = -1
            for (start, end) in spans where start >= lastEnd {
                nonOverlapping.append((start, end))
                lastEnd = end
            }
            if nonOverlapping.count >= 2 {
                for (start, end) in nonOverlapping {
                    adIndices.formUnion(start..<end)
                }
            }
        }

        // 规则 2b：重复切片 URI 路径指纹（如 IK 线路同帧率多处插播完全相同的切片序列；排除 Byte-Range 单文件流）
        var uriSingleOccurrences: [[String]: [(Int, Int)]] = [:]
        for i in 0..<blockCount {
            let block = blocks[i]
            guard (2...15).contains(block.count), (4.0...maxAdSecondsPerBlock).contains(blockDurs[i]) else { continue }
            guard !hasByteRange(block), let paths = distinctPathSignature(block) else { continue }
            uriSingleOccurrences[paths, default: []].append((i, i + 1))
        }
        var repeatedURISingles: Set<Int> = []
        for spans in uriSingleOccurrences.values where spans.count >= 2 {
            for (start, end) in spans {
                repeatedURISingles.formUnion(start..<end)
            }
        }
        adIndices.formUnion(repeatedURISingles)

        var uriPairOccurrences: [[String]: [(Int, Int)]] = [:]
        for i in 0..<(blockCount - 1) {
            guard !repeatedURISingles.contains(i), !repeatedURISingles.contains(i + 1) else { continue }
            guard blocks[i].count <= 8, blocks[i + 1].count <= 8 else { continue }
            let pairSegs = blocks[i].count + blocks[i + 1].count
            let pairDur = blockDurs[i] + blockDurs[i + 1]
            guard (3...15).contains(pairSegs), (4.0...maxAdSecondsPerBlock).contains(pairDur) else { continue }
            let combined = blocks[i] + blocks[i + 1]
            guard !hasByteRange(combined), let paths = distinctPathSignature(combined) else { continue }
            uriPairOccurrences[paths, default: []].append((i, i + 2))
        }
        for spans in uriPairOccurrences.values {
            var nonOverlapping: [(Int, Int)] = []
            var lastEnd = -1
            for (start, end) in spans where start >= lastEnd {
                nonOverlapping.append((start, end))
                lastEnd = end
            }
            if nonOverlapping.count >= 2 {
                for (start, end) in nonOverlapping {
                    adIndices.formUnion(start..<end)
                }
            }
        }

        // 规则 3 & 4 共用主机/目录分布
        var groupCounts: [URLGroup: Int] = [:]
        for seg in allSegments {
            groupCounts[urlGroup(seg.uri), default: 0] += 1
        }
        let dominantGroupEntry = groupCounts.max { $0.value < $1.value }

        // 规则 3：稀疏不连续夹心块（常见资源站中插广告）
        let sortedBlockDurs = blockDurs.sorted()
        let upperMedianBlock = sortedBlockDurs[sortedBlockDurs.count / 2]
        if blockCount <= 24 && (upperMedianBlock >= 45.0 || blockDurs.filter({ $0 >= 90.0 }).count >= 2),
           let domGroup = dominantGroupEntry?.key {
            for i in 1..<(blockCount - 1) where !adIndices.contains(i) {
                let bSegs = blocks[i]
                let bDur = blockDurs[i]
                guard (4.0...45.0).contains(bDur), (1...15).contains(bSegs.count) else { continue }
                let prevDur = blockDurs[i - 1]
                let nextDur = blockDurs[i + 1]
                guard prevDur >= 45.0, nextDur >= 45.0 else { continue }
                let avgDur = bDur / Double(bSegs.count)
                let fpsMismatch = domCoverage >= 0.85 && bSegs.contains { !fitsFPS($0.duration, domFPS) }
                let durOutlier = avgDur >= medSegDur * 1.6 || avgDur <= medSegDur * 0.5
                let groupOutlier = bSegs.allSatisfy { urlGroup($0.uri) != domGroup }
                let keyOutlier = bSegs[0].keyLine != blocks[i - 1].last?.keyLine
                    && blocks[i - 1].last?.keyLine == blocks[i + 1].first?.keyLine
                let classicSandwich = bDur <= 35.0 && prevDur >= 90.0 && nextDur >= 90.0
                if fpsMismatch || durOutlier || groupOutlier || keyOutlier || classicSandwich {
                    adIndices.insert(i)
                }
            }
        }

        // 规则 4：独立广告域名/路径特征块
        if let dom = dominantGroupEntry, Double(dom.value) / Double(totalSegs) >= 0.90 {
            let domHost = dom.key.host
            for (i, block) in blocks.enumerated() where !adIndices.contains(i) {
                let bDur = blockDurs[i]
                guard (4.0...maxAdSecondsPerBlock).contains(bDur), (1...15).contains(block.count) else { continue }
                let diffHost = block.allSatisfy { urlGroup($0.uri).host != domHost }
                let adPath = block.allSatisfy { seg in
                    let path = URLComponents(string: seg.uri)?.path ?? ""
                    return firstMatch(adPathRegex, in: path) != nil
                }
                if diffHost || adPath {
                    adIndices.insert(i)
                }
            }
        }

        // 规则 5：高频周期性伪造断点节拍异常
        if blockCount >= 20 {
            let nInt = blockCount - 1
            let interiorSizes = (0..<nInt).map { blocks[$0].count }
            var sizeCounts: [Int: Int] = [:]
            for sz in interiorSizes { sizeCounts[sz, default: 0] += 1 }
            if let modeEntry = sizeCounts.max(by: { $0.value < $1.value }) {
                let modeK = modeEntry.key
                let modeCount = modeEntry.value

                // 5a：k 倍数节拍线路（如大陆专用 k=5），插播广告在连续短块末尾被拆成和为 k 的相邻两块 (2,3)/(3,2)；
                // 若前导多出 1 个被截断的正片短块（如 [4,2,3] 或 [1,2,3]），仅移除末尾广告对，绝不误删正片
                if (3...12).contains(modeK) && Double(modeCount) / Double(nInt) >= 0.50 {
                    let multCount = interiorSizes.reduce(0) { $0 + ($1 % modeK == 0 ? 1 : 0) }
                    if Double(multCount) / Double(nInt) >= 0.85 {
                        var candidatePairs: [(Int, Int)] = []
                        var i = 0
                        while i < nInt {
                            if interiorSizes[i] < modeK {
                                var j = i
                                while j < nInt && interiorSizes[j] < modeK { j += 1 }
                                if j - i >= 2 && (j == nInt || interiorSizes[j] % modeK == 0) {
                                    let a = j - 2
                                    let b = j - 1
                                    let pairSegs = blocks[a].count + blocks[b].count
                                    let pairDur = blockDurs[a] + blockDurs[b]
                                    if pairSegs == modeK && (8.0...45.0).contains(pairDur) {
                                        candidatePairs.append((a, b))
                                    }
                                }
                                i = j
                            } else {
                                i += 1
                            }
                        }
                        if (1...8).contains(candidatePairs.count) {
                            for (a, b) in candidatePairs {
                                adIndices.insert(a)
                                adIndices.insert(b)
                            }
                        }
                    }
                }

                // 5b：严格固定 k 节拍线路（如秒播 k=3，88%+ 正片块片数完全一致），识别片数跳变且切片均长异常的插播块
                if (2...8).contains(modeK) && Double(modeCount) / Double(nInt) >= 0.88 {
                    let nearMed = (0..<nInt).reduce(0) { acc, idx in
                        let avg = blockDurs[idx] / Double(blocks[idx].count)
                        return acc + ((avg >= medSegDur * 0.75 && avg <= medSegDur * 1.35) ? 1 : 0)
                    }
                    if Double(nearMed) / Double(nInt) >= 0.80 {
                        for i in 1..<nInt where !adIndices.contains(i) {
                            let block = blocks[i]
                            let bDur = blockDurs[i]
                            guard block.count != modeK,
                                  (4.0...45.0).contains(bDur),
                                  block.count <= 16 else { continue }
                            let avgDur = bDur / Double(block.count)
                            if avgDur <= medSegDur * 0.62 || avgDur >= medSegDur * 1.65 {
                                adIndices.insert(i)
                            }
                        }
                    }
                }
            }
        }

        // 全局安全上限：防止异常片源被误删正片
        let removedDur = adIndices.reduce(0.0) { $0 + blockDurs[$1] }
        if removedDur > min(maxRemovedTotalSeconds, totalDur * maxRemovedRatio) {
            return []
        }
        return adIndices
    }

    // MARK: - Network Preparation

    static func prepareCleanStream(for url: URL, skipAds: Bool) async -> PreparedStream {
        guard skipAds else {
            return PreparedStream(playURL: url, originalURL: url, adResult: nil, hasSeparateAudio: false)
        }
        let scheme = url.scheme?.lowercased() ?? ""
        let pathLower = url.path.lowercased()
        guard (scheme == "http" || scheme == "https"),
              pathLower.contains(".m3u8") || (url.query?.lowercased().contains("m3u8") == true) else {
            return PreparedStream(playURL: url, originalURL: url, adResult: nil, hasSeparateAudio: false)
        }

        do {
            let (rawText, finalURL) = try await fetchPlaylistText(url: url)
            guard stripBOM(rawText).hasPrefix("#EXTM3U") else {
                return PreparedStream(playURL: url, originalURL: url, adResult: nil, hasSeparateAudio: false)
            }
            let master = parseMasterVariants(text: rawText, baseURL: finalURL)
            if master.hasSeparateAudio {
                return PreparedStream(playURL: finalURL, originalURL: url, adResult: nil, hasSeparateAudio: true)
            }

            let mediaText: String
            let mediaURL: URL
            if let bestVariant = master.variants.first {
                let fetched = try await fetchPlaylistText(url: bestVariant.url)
                guard stripBOM(fetched.text).hasPrefix("#EXTM3U") else {
                    return PreparedStream(playURL: finalURL, originalURL: url, adResult: nil, hasSeparateAudio: false)
                }
                mediaText = fetched.text
                mediaURL = fetched.finalURL
            } else {
                mediaText = rawText
                mediaURL = finalURL
            }

            let result = filterM3U8(mediaText, baseURL: mediaURL)
            guard result.removedBlocks > 0 else {
                // 未命中插播广告时直接回传最高码率清单地址（无独立音轨），减少二次重定向
                return PreparedStream(playURL: mediaURL, originalURL: url, adResult: result, hasSeparateAudio: false)
            }
            let localURL = try await CleanPlaylistServer.shared.register(playlist: result.playlist)
            return PreparedStream(playURL: localURL, originalURL: url, adResult: result, hasSeparateAudio: false)
        } catch {
            logger.info("HLS 广告清单拉取或过滤失败（回退原地址）：\(error.localizedDescription, privacy: .public)")
            return PreparedStream(playURL: url, originalURL: url, adResult: nil, hasSeparateAudio: false)
        }
    }

    private static let logger = Logger(subsystem: "app.atp.player.tv", category: "HLSAdFilter")

    private static let sharedSession: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = fetchTimeout
        cfg.timeoutIntervalForResource = fetchTimeout + 2.0
        return URLSession(configuration: cfg)
    }()

    private static func fetchPlaylistText(url: URL) async throws -> (text: String, finalURL: URL) {
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: fetchTimeout)
        req.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("*/*", forHTTPHeaderField: "Accept")

        let (data, response) = try await sharedSession.data(for: req)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw URLError(.badServerResponse)
        }
        guard data.count <= playlistByteLimit else {
            throw URLError(.dataLengthExceedsMaximum)
        }
        let finalURL = response.url ?? url
        let text = String(decoding: data, as: UTF8.self)
        return (text, finalURL)
    }

    private static func hasByteRange(_ block: [Segment]) -> Bool {
        block.contains { seg in
            seg.extraLines.contains { $0.hasPrefix("#EXT-X-BYTERANGE:") }
        }
    }

    private static func distinctPathSignature(_ block: [Segment]) -> [String]? {
        var paths: [String] = []
        paths.reserveCapacity(block.count)
        for seg in block {
            let path = URLComponents(string: seg.uri)?.path ?? ""
            guard !path.isEmpty else { return nil }
            paths.append(path)
        }
        guard Set(paths).count >= 2 else { return nil }
        return paths
    }

    // MARK: - Helpers

    private struct URLGroup: Hashable {
        let host: String
        let parent: String
    }

    private static func urlGroup(_ uri: String) -> URLGroup {
        guard let comps = URLComponents(string: uri) else { return URLGroup(host: "", parent: "") }
        let host = (comps.host ?? "").lowercased()
        let port = comps.port.map { ":\($0)" } ?? ""
        let path = comps.path
        let parent: String
        if let slash = path.lastIndex(of: "/") {
            parent = String(path[..<slash])
        } else {
            parent = ""
        }
        return URLGroup(host: "\(host)\(port)", parent: parent)
    }

    private static func fitsFPS(_ duration: Double, _ fps: Double) -> Bool {
        guard duration > 0 else { return false }
        let frames = duration * fps
        return abs(frames - frames.rounded()) <= fpsTolerance
    }

    private static func dominantFPS(_ durations: [Double]) -> (fps: Double, coverage: Double) {
        guard !durations.isEmpty else { return (0, 0) }
        var bestFPS = 0.0
        var bestCount = -1
        for fps in fpsGrid {
            let count = durations.reduce(0) { $0 + (fitsFPS($1, fps) ? 1 : 0) }
            if count > bestCount {
                bestCount = count
                bestFPS = fps
            }
        }
        return (bestFPS, Double(bestCount) / Double(durations.count))
    }

    private static func median(_ values: [Double]) -> Double {
        let sorted = values.sorted()
        let mid = sorted.count / 2
        if sorted.count.isMultiple(of: 2) {
            return (sorted[mid - 1] + sorted[mid]) / 2.0
        }
        return sorted[mid]
    }

    private static func isNontrivialSignature(_ sig: [Int], denseBlocks: Bool) -> Bool {
        let distinct = Set(sig).count
        let nonInt = sig.reduce(0) { $0 + (abs($1 % 100) > 2 && abs($1 % 100) < 98 ? 1 : 0) }
        if denseBlocks {
            // 伪造高频 DISCONTINUITY 的线路要求至少 4 个互异非整数时长，杜绝相邻正常短块偶然撞签名
            return sig.count >= 4 && distinct >= 4 && nonInt >= 4
        }
        if sig.count >= 3 && distinct >= 2 { return true }
        return sig.count >= 2 && distinct >= 2 && nonInt >= 2
    }

    private static func resolveAttrURI(in line: String, baseURL: URL) -> String {
        let nsRange = NSRange(line.startIndex..<line.endIndex, in: line)
        let matches = uriAttrRegex.matches(in: line, range: nsRange)
        guard !matches.isEmpty else { return line }
        var result = line
        for match in matches.reversed() {
            guard match.numberOfRanges >= 2,
                  let innerRange = Range(match.range(at: 1), in: result) else { continue }
            let raw = String(result[innerRange])
            if let resolved = resolveURL(raw, relativeTo: baseURL)?.absoluteString {
                result.replaceSubrange(innerRange, with: resolved)
            }
        }
        return result
    }

    static func resolveURL(_ raw: String, relativeTo baseURL: URL) -> URL? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        return URL(string: trimmed, relativeTo: baseURL)?.absoluteURL
    }

    private static func stripBOM(_ text: String) -> String {
        text.hasPrefix("\u{FEFF}") ? String(text.dropFirst()) : text
    }

    private static func round2(_ value: Double) -> Double {
        (value * 100.0).rounded() / 100.0
    }

    private static func firstMatch(_ regex: NSRegularExpression, in text: String) -> NSTextCheckingResult? {
        let range = NSRange(text.startIndex..<text.endIndex, in: text)
        return regex.firstMatch(in: text, range: range)
    }
}

// MARK: - Loopback Clean Playlist Server

/// 仅绑定 `127.0.0.1` 的轻量本地清单服务，向 `AVPlayer` 提供已过滤广告的绝对地址 `.m3u8`；
/// 视频切片本身仍直连原 CDN，不占本机中继带宽，且附带随机令牌与 LRU 容量上限（最多 6 份）。
final class CleanPlaylistServer: @unchecked Sendable {
    static let shared = CleanPlaylistServer()

    private struct Entry {
        let id: String
        let token: String
        let data: Data
    }

    private let logger = Logger(subsystem: "app.atp.player.tv", category: "CleanPlaylist")
    private let queue = DispatchQueue(label: "app.atp.hls.clean.server", qos: .userInitiated)
    private let lock = NSLock()
    private var listener: NWListener?
    private var boundPort: UInt16 = 0
    private var entries: [Entry] = []
    private static let maxEntries = 6

    func register(playlist: String) async throws -> URL {
        let port = try await ensureListening()
        let id = randomToken(byteCount: 16)
        let token = randomToken(byteCount: 16)
        let data = Data(playlist.utf8)

        lock.withLock {
            entries.removeAll { $0.id == id }
            entries.append(Entry(id: id, token: token, data: data))
            if entries.count > Self.maxEntries {
                entries.removeFirst(entries.count - Self.maxEntries)
            }
        }
        return URL(string: "http://127.0.0.1:\(port)/clean/\(id).m3u8?token=\(token)")!
    }

    func clearAll() {
        lock.withLock {
            entries.removeAll()
        }
    }

    private func lookup(id: String, token: String) -> Data? {
        lock.withLock {
            guard let entry = entries.first(where: { $0.id == id }) else { return nil }
            guard constantTimeEquals(entry.token, token) else { return nil }
            return entry.data
        }
    }

    private func ensureListening() async throws -> UInt16 {
        if let port = lock.withLock({ (listener != nil && boundPort > 0) ? boundPort : nil }) {
            return port
        }
        return try await withCheckedThrowingContinuation { continuation in
            do {
                let params = NWParameters.tcp
                params.requiredLocalEndpoint = NWEndpoint.hostPort(host: .ipv4(.loopback), port: .any)
                let newListener = try NWListener(using: params)
                var resumed = false

                newListener.stateUpdateHandler = { [weak self] state in
                    guard let self else { return }
                    switch state {
                    case .ready:
                        if let port = newListener.port?.rawValue {
                            self.lock.withLock {
                                self.listener = newListener
                                self.boundPort = port
                            }
                            if !resumed {
                                resumed = true
                                continuation.resume(returning: port)
                            }
                        }
                    case .failed(let err):
                        self.lock.withLock {
                            self.listener = nil
                            self.boundPort = 0
                        }
                        if !resumed {
                            resumed = true
                            continuation.resume(throwing: err)
                        }
                    default:
                        break
                    }
                }
                newListener.newConnectionHandler = { [weak self] conn in
                    self?.handleConnection(conn)
                }
                newListener.start(queue: queue)
            } catch {
                continuation.resume(throwing: error)
            }
        }
    }

    private func handleConnection(_ connection: NWConnection) {
        connection.start(queue: queue)
        receiveRequest(connection, buffer: Data())
    }

    private func receiveRequest(_ connection: NWConnection, buffer: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 16 * 1024) { [weak self] data, _, isComplete, error in
            guard let self else { connection.cancel(); return }
            if error != nil {
                connection.cancel()
                return
            }
            var accumulated = buffer
            if let data { accumulated.append(data) }
            if let headerEnd = accumulated.range(of: Data("\r\n\r\n".utf8)) {
                let head = String(decoding: accumulated[..<headerEnd.lowerBound], as: UTF8.self)
                self.respond(to: head, on: connection)
                return
            }
            if isComplete || accumulated.count >= 32 * 1024 {
                self.sendResponse(status: "400 Bad Request", contentType: "text/plain", body: Data(), headOnly: false, on: connection)
                return
            }
            self.receiveRequest(connection, buffer: accumulated)
        }
    }

    private func respond(to head: String, on connection: NWConnection) {
        let firstLine = head.components(separatedBy: "\r\n").first ?? ""
        let parts = firstLine.split(separator: " ")
        guard parts.count >= 2 else {
            sendResponse(status: "400 Bad Request", contentType: "text/plain", body: Data(), headOnly: false, on: connection)
            return
        }
        let method = String(parts[0]).uppercased()
        let rawTarget = String(parts[1])
        guard method == "GET" || method == "HEAD" else {
            sendResponse(status: "405 Method Not Allowed", contentType: "text/plain", body: Data(), headOnly: false, on: connection)
            return
        }
        guard let comps = URLComponents(string: "http://127.0.0.1\(rawTarget)"),
              comps.path.hasPrefix("/clean/"),
              comps.path.hasSuffix(".m3u8") else {
            sendResponse(status: "404 Not Found", contentType: "text/plain", body: Data(), headOnly: method == "HEAD", on: connection)
            return
        }
        let file = comps.path.dropFirst("/clean/".count).dropLast(".m3u8".count)
        let token = comps.queryItems?.first(where: { $0.name == "token" })?.value ?? ""
        guard !file.isEmpty, let payload = lookup(id: String(file), token: token) else {
            sendResponse(status: "404 Not Found", contentType: "text/plain; charset=utf-8", body: Data(), headOnly: method == "HEAD", on: connection)
            return
        }
        sendResponse(
            status: "200 OK",
            contentType: "application/vnd.apple.mpegurl; charset=utf-8",
            body: payload,
            headOnly: method == "HEAD",
            on: connection
        )
    }

    private func sendResponse(status: String, contentType: String, body: Data, headOnly: Bool, on connection: NWConnection) {
        let header = [
            "HTTP/1.1 \(status)",
            "Content-Type: \(contentType)",
            "Content-Length: \(body.count)",
            "Cache-Control: no-store",
            "Connection: close",
            "",
            ""
        ].joined(separator: "\r\n")
        var packet = Data(header.utf8)
        if !headOnly && !body.isEmpty {
            packet.append(body)
        }
        connection.send(content: packet, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }

    private func randomToken(byteCount: Int) -> String {
        var bytes = [UInt8](repeating: 0, count: byteCount)
        _ = SecRandomCopyBytes(kSecRandomDefault, byteCount, &bytes)
        return bytes.map { String(format: "%02x", $0) }.joined()
    }

    private func constantTimeEquals(_ lhs: String, _ rhs: String) -> Bool {
        let a = Array(lhs.utf8)
        let b = Array(rhs.utf8)
        guard a.count == b.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<a.count { diff |= a[i] ^ b[i] }
        return diff == 0
    }
}

// MARK: - Persistent Ad Shield Settings

@MainActor
final class OnlineAdShieldPreferences: ObservableObject {
    static let shared = OnlineAdShieldPreferences()

    private let defaults: UserDefaults
    private let skipHLSAdsKey: String
    private let marqueeModeKey: String

    @Published var skipHLSAds: Bool {
        didSet { defaults.set(skipHLSAds, forKey: skipHLSAdsKey) }
    }

    @Published var marqueeMode: MarqueeShieldMode {
        didSet { defaults.set(marqueeMode.rawValue, forKey: marqueeModeKey) }
    }

    init(
        defaults: UserDefaults = .standard,
        skipHLSAdsKey: String = "atp.tv.adshield.skipHLSAds",
        marqueeModeKey: String = "atp.tv.adshield.marqueeMode"
    ) {
        self.defaults = defaults
        self.skipHLSAdsKey = skipHLSAdsKey
        self.marqueeModeKey = marqueeModeKey
        if defaults.object(forKey: skipHLSAdsKey) == nil {
            self.skipHLSAds = true
        } else {
            self.skipHLSAds = defaults.bool(forKey: skipHLSAdsKey)
        }
        let rawMode = defaults.string(forKey: marqueeModeKey) ?? MarqueeShieldMode.auto.rawValue
        self.marqueeMode = MarqueeShieldMode(rawValue: rawMode) ?? .auto
    }
}
