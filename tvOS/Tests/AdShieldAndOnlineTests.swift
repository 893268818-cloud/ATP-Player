import AVFoundation
import Foundation
import UIKit
import XCTest
@testable import ATPTV

final class AdShieldAndOnlineTests: XCTestCase {
    // MARK: - HLS Ad Filter

    func testMasterPlaylistSelectsHighestVariantAndSkipsSeparateAudio() {
        let base = URL(string: "https://cdn.example.test/show/master.m3u8")!
        let master = """
        #EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720
        720p/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=3800000,RESOLUTION=1920x1080
        1080p/index.m3u8
        """
        XCTAssertEqual(
            HLSAdFilter.parseMasterBestVariant(text: master, baseURL: base)?.absoluteString,
            "https://cdn.example.test/show/1080p/index.m3u8"
        )

        let multiAudio = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",URI="audio/en.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=3800000,RESOLUTION=1920x1080,AUDIO="aud"
        1080p/index.m3u8
        """
        XCTAssertNil(HLSAdFilter.parseMasterBestVariant(text: multiAudio, baseURL: base))
    }

    func testHLSAdFilterRemovesFPSAnomalyAndPreservesKeysAndAbsoluteURIs() {
        var lines = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6", "#EXT-X-KEY:METHOD=AES-128,URI=\"enc.key\""]
        // 24fps grid: 4.0s exact frames -> 96 frames
        for i in 1...25 {
            lines.append("#EXTINF:4.000,")
            lines.append("seg_\(i).ts")
        }
        // Ad block: 25fps / irregular durations that break 24fps frame grid
        lines.append("#EXT-X-DISCONTINUITY")
        for (idx, dur) in [4.12, 3.84, 4.28, 3.76].enumerated() {
            lines.append("#EXTINF:\(dur),")
            lines.append("ad_\(idx).ts")
        }
        lines.append("#EXT-X-DISCONTINUITY")
        for i in 26...50 {
            lines.append("#EXTINF:4.000,")
            lines.append("seg_\(i).ts")
        }
        lines.append("#EXT-X-ENDLIST")

        let base = URL(string: "https://cdn.example.test/vod/index.m3u8")!
        let result = HLSAdFilter.filterM3U8(lines.joined(separator: "\n"), baseURL: base)
        XCTAssertEqual(result.removedBlocks, 1)
        XCTAssertEqual(result.removedSegments, 4)
        XCTAssertEqual(result.removedSeconds, 16.0, accuracy: 0.05)
        XCTAssertTrue(result.playlist.contains("#EXT-X-KEY:METHOD=AES-128,URI=\"https://cdn.example.test/vod/enc.key\""))
        XCTAssertTrue(result.playlist.contains("https://cdn.example.test/vod/seg_1.ts"))
        XCTAssertTrue(result.playlist.contains("https://cdn.example.test/vod/seg_50.ts"))
        XCTAssertFalse(result.playlist.contains("ad_0.ts"))
        XCTAssertNotNil(result.summaryText)
    }

    func testHLSAdFilterRemovesRepeatedSignatureAcrossDenseDiscontinuities() {
        var lines = ["#EXTM3U", "#EXT-X-VERSION:3"]
        // 28 short blocks to force denseBlocks = true (> 24)
        let adPattern = [3.13, 4.27, 2.89, 5.11]
        for b in 0..<28 {
            if b > 0 { lines.append("#EXT-X-DISCONTINUITY") }
            if b == 6 || b == 19 {
                for (i, d) in adPattern.enumerated() {
                    lines.append("#EXTINF:\(d),")
                    lines.append("promo_\(b)_\(i).ts")
                }
            } else {
                for i in 0..<2 {
                    lines.append("#EXTINF:6.000,")
                    lines.append("main_\(b)_\(i).ts")
                }
            }
        }
        lines.append("#EXT-X-ENDLIST")
        let base = URL(string: "https://cdn.example.test/dense/index.m3u8")!
        let result = HLSAdFilter.filterM3U8(lines.joined(separator: "\n"), baseURL: base)
        XCTAssertEqual(result.removedBlocks, 2)
        XCTAssertEqual(result.removedSegments, 8)
        XCTAssertFalse(result.playlist.contains("promo_6_0.ts"))
        XCTAssertFalse(result.playlist.contains("promo_19_0.ts"))
    }

    func testHLSAdFilterRemovesAdDomainAndRespectsSafetyCap() {
        var lines = ["#EXTM3U", "#EXT-X-VERSION:3"]
        for i in 1...40 {
            lines.append("#EXTINF:5.000,")
            lines.append("https://main.example.test/ep1/seg_\(i).ts")
        }
        lines.append("#EXT-X-DISCONTINUITY")
        for i in 1...3 {
            lines.append("#EXTINF:5.000,")
            lines.append("https://ads.other.test/guanggao/spot_\(i).ts")
        }
        lines.append("#EXT-X-ENDLIST")
        let base = URL(string: "https://main.example.test/ep1/index.m3u8")!
        let ok = HLSAdFilter.filterM3U8(lines.joined(separator: "\n"), baseURL: base)
        XCTAssertEqual(ok.removedBlocks, 1)
        XCTAssertFalse(ok.playlist.contains("ads.other.test"))

        // Safety cap: if removed duration > 15% of total, abort and keep original playlist untouched
        var unsafe = ["#EXTM3U", "#EXT-X-VERSION:3"]
        for i in 1...12 {
            unsafe.append("#EXTINF:10.000,")
            unsafe.append("https://main.example.test/ep1/seg_\(i).ts")
        }
        unsafe.append("#EXT-X-DISCONTINUITY")
        for i in 1...6 {
            unsafe.append("#EXTINF:10.000,")
            unsafe.append("https://ads.other.test/spot_\(i).ts")
        }
        unsafe.append("#EXT-X-DISCONTINUITY")
        for i in 13...24 {
            unsafe.append("#EXTINF:10.000,")
            unsafe.append("https://main.example.test/ep1/seg_\(i).ts")
        }
        unsafe.append("#EXT-X-ENDLIST")
        let aborted = HLSAdFilter.filterM3U8(unsafe.joined(separator: "\n"), baseURL: base)
        XCTAssertEqual(aborted.removedBlocks, 0)
        XCTAssertEqual(aborted.removedSegments, 0)
    }

    func testHLSAdFilterSkipsLivePlaylistsWithoutEndlist() {
        var lines = ["#EXTM3U", "#EXT-X-VERSION:3"]
        for i in 1...30 {
            lines.append("#EXTINF:6.000,")
            lines.append("live_\(i).ts")
        }
        let base = URL(string: "https://live.example.test/stream.m3u8")!
        let result = HLSAdFilter.filterM3U8(lines.joined(separator: "\n"), baseURL: base)
        XCTAssertEqual(result.removedBlocks, 0)
    }

    func testHLSAdFilterRemovesMultiplesOfFiveCadenceAdPairAndPreservesTruncatedMainBlock() {
        // 复现《汪汪队立大功》大陆专用（dibgrt.com）：25fps 正片每隔 5 片伪造断点，插播前出现 4 片截断正片 + (2,3) 拆分 25fps 广告
        var lines = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:7"]
        var segIdx = 0
        for b in 0..<50 {
            if b > 0 { lines.append("#EXT-X-DISCONTINUITY") }
            if b == 24 {
                // 4 片被截断的正片块（必须保留！）
                for k in 0..<4 {
                    lines.append("#EXTINF:4.040,")
                    lines.append("trunc_main_\(k).ts")
                }
                lines.append("#EXT-X-DISCONTINUITY")
                // 25fps 同帧率广告被拆成 (2, 3) 两块，总长 19.76s
                for (k, d) in [6.88, 3.44].enumerated() {
                    lines.append(String(format: "#EXTINF:%.3f,", d))
                    lines.append("ad_part1_\(k).ts")
                }
                lines.append("#EXT-X-DISCONTINUITY")
                for (k, d) in [2.76, 5.76, 0.92].enumerated() {
                    lines.append(String(format: "#EXTINF:%.3f,", d))
                    lines.append("ad_part2_\(k).ts")
                }
                continue
            }
            let count = (b == 10) ? 10 : 5
            for _ in 0..<count {
                lines.append(String(format: "#EXTINF:%.2f,", (segIdx % 2 == 0) ? 4.00 : 3.96))
                lines.append("main_\(segIdx).ts")
                segIdx += 1
            }
        }
        lines.append("#EXT-X-ENDLIST")

        let base = URL(string: "https://xgplay.example.test/show/index.m3u8")!
        let result = HLSAdFilter.filterM3U8(lines.joined(separator: "\n"), baseURL: base)
        XCTAssertEqual(result.removedBlocks, 1)
        XCTAssertEqual(result.removedSegments, 5)
        XCTAssertEqual(result.removedSeconds, 19.76, accuracy: 0.1)
        XCTAssertFalse(result.playlist.contains("ad_part1_0.ts"))
        XCTAssertFalse(result.playlist.contains("ad_part2_0.ts"))
        XCTAssertTrue(result.playlist.contains("trunc_main_0.ts"), "前导 4 片截断正片绝不能误删")
        XCTAssertTrue(result.playlist.contains("trunc_main_3.ts"))
    }

    func testHLSAdFilterRemovesIntegerGridAndRigidCadenceAdOnS10AndS11Miaobo() {
        // 复现《汪汪队》第十季秒播：正片 88 块全为 3 片×5.0s（整数秒），中插 1 块 6 片 30fps 广告（15.0s）
        var s10 = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6"]
        for b in 0..<80 {
            if b > 0 { s10.append("#EXT-X-DISCONTINUITY") }
            if b == 42 {
                for (k, d) in [2.033333, 2.033333, 2.7, 2.933333, 3.933333, 1.366667].enumerated() {
                    s10.append(String(format: "#EXTINF:%.6f,", d))
                    s10.append("ad_s10_\(k).ts")
                }
            } else {
                for k in 0..<3 {
                    s10.append("#EXTINF:5.000000,")
                    s10.append("s10_\(b)_\(k).ts")
                }
            }
        }
        s10.append("#EXT-X-ENDLIST")
        let base = URL(string: "https://cdn.example.test/s10/index.m3u8")!
        let r10 = HLSAdFilter.filterM3U8(s10.joined(separator: "\n"), baseURL: base)
        XCTAssertEqual(r10.removedBlocks, 1)
        XCTAssertEqual(r10.removedSegments, 6)
        XCTAssertFalse(r10.playlist.contains("ad_s10_0.ts"))
        XCTAssertTrue(r10.playlist.contains("s10_41_2.ts"))

        // 复现第十一季国语秒播：25fps 正片 + 30fps 广告恰有 3/6 落在 0.2s 公倍网格
        var s11 = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6"]
        for b in 0..<70 {
            if b > 0 { s11.append("#EXT-X-DISCONTINUITY") }
            if b == 35 {
                for (k, d) in [2.033333, 2.033333, 3.0, 2.4, 2.8, 2.733333].enumerated() {
                    s11.append(String(format: "#EXTINF:%.6f,", d))
                    s11.append("ad_s11_\(k).ts")
                }
            } else {
                for (k, d) in [4.96, 5.04, 5.00].enumerated() {
                    s11.append(String(format: "#EXTINF:%.2f,", d))
                    s11.append("s11_\(b)_\(k).ts")
                }
            }
        }
        s11.append("#EXT-X-ENDLIST")
        let r11 = HLSAdFilter.filterM3U8(s11.joined(separator: "\n"), baseURL: base)
        XCTAssertEqual(r11.removedBlocks, 1)
        XCTAssertEqual(r11.removedSegments, 6)
        XCTAssertFalse(r11.playlist.contains("ad_s11_0.ts"))
    }

    func testHLSAdFilterRemovesRepeatedURIPathAdsAndIgnoresByteRangeStreams() {
        // 复现《汪汪队》IK 线路：40 块高频断点中重复插播 3 次同路径切片序列（25fps 同帧率）
        var lines = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:6"]
        let adDurs = [3.0, 3.0, 5.0, 3.0, 3.0, 0.64]
        for b in 0..<36 {
            if b > 0 { lines.append("#EXT-X-DISCONTINUITY") }
            if b == 5 || b == 18 || b == 33 {
                for (k, d) in adDurs.enumerated() {
                    lines.append(String(format: "#EXTINF:%.2f,", d))
                    lines.append("tFQBHTJW_\(k).ts?sign=\(b)")
                }
            } else {
                for k in 0..<4 {
                    lines.append("#EXTINF:4.00,")
                    lines.append("ep_\(b)_\(k).ts")
                }
            }
        }
        lines.append("#EXT-X-ENDLIST")
        let base = URL(string: "https://ik.example.test/v/index.m3u8")!
        let res = HLSAdFilter.filterM3U8(lines.joined(separator: "\n"), baseURL: base)
        XCTAssertEqual(res.removedBlocks, 3)
        XCTAssertEqual(res.removedSegments, 18)
        XCTAssertFalse(res.playlist.contains("tFQBHTJW_0.ts"))

        // Byte-Range 单文件流所有切片路径相同，绝不能触发重复路径误杀
        var br = ["#EXTM3U", "#EXT-X-VERSION:4", "#EXT-X-TARGETDURATION:6"]
        for b in 0..<30 {
            if b > 0 { br.append("#EXT-X-DISCONTINUITY") }
            for k in 0..<3 {
                br.append("#EXT-X-BYTERANGE:10000@\(b * 30000 + k * 10000)")
                br.append("#EXTINF:4.00,")
                br.append("single_movie.ts")
            }
        }
        br.append("#EXT-X-ENDLIST")
        let brRes = HLSAdFilter.filterM3U8(br.joined(separator: "\n"), baseURL: base)
        XCTAssertEqual(brRes.removedBlocks, 0)
    }

    func testCleanPlaylistServerServesTokenAuthenticatedM3U8() async throws {
        let playlist = "#EXTM3U\n#EXT-X-ENDLIST\n"
        let url = try await CleanPlaylistServer.shared.register(playlist: playlist)
        let (data, response) = try await URLSession.shared.data(from: url)
        let http = try XCTUnwrap(response as? HTTPURLResponse)
        XCTAssertEqual(http.statusCode, 200)
        XCTAssertEqual(String(decoding: data, as: UTF8.self), playlist)

        var badComps = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false))
        badComps.queryItems = [URLQueryItem(name: "token", value: "wrong-token")]
        let (_, badResponse) = try await URLSession.shared.data(from: try XCTUnwrap(badComps.url))
        XCTAssertEqual((badResponse as? HTTPURLResponse)?.statusCode, 404)

        CleanPlaylistServer.shared.clearAll()
    }

    // MARK: - Marquee Shield

    func testMarqueeShieldDetectsLetterboxTextAndIgnoresCleanOrDarkScenes() {
        let width = 320
        let height = 180
        func makeFrame(fillCenter: (UInt8, UInt8, UInt8), drawTopText: Bool, barHeight: Int) -> [UInt8] {
            var rgb = [UInt8](repeating: 0, count: width * height * 3)
            for y in barHeight..<(height - barHeight) {
                for x in 0..<width {
                    let idx = (y * width + x) * 3
                    rgb[idx] = fillCenter.0
                    rgb[idx + 1] = fillCenter.1
                    rgb[idx + 2] = fillCenter.2
                }
            }
            if drawTopText {
                // Simulate high-contrast scrolling white/red strokes inside top letterbox bar
                for y in 4..<10 {
                    for x in 10..<(width - 10) where (x / 4) % 2 == 0 {
                        let idx = (y * width + x) * 3
                        if x % 3 == 0 {
                            rgb[idx] = 220; rgb[idx + 1] = 40; rgb[idx + 2] = 40
                        } else {
                            rgb[idx] = 235; rgb[idx + 1] = 235; rgb[idx + 2] = 235
                        }
                    }
                }
            }
            return rgb
        }

        let marqueeFrame = makeFrame(fillCenter: (90, 110, 130), drawTopText: true, barHeight: 16)
        let det = MarqueeShield.detectTopMarqueeRGB(marqueeFrame, width: width, height: height)
        XCTAssertTrue(det.detected)
        XCTAssertTrue(det.hasBottomBar)
        if case .mask(let topPct) = MarqueeShield.computeAction(mode: .auto, detection: det) {
            XCTAssertGreaterThan(topPct, 0.05)
            XCTAssertLessThan(topPct, 0.15)
        } else {
            XCTFail("Expected auto mask action")
        }

        let cleanFrame = makeFrame(fillCenter: (90, 110, 130), drawTopText: false, barHeight: 16)
        XCTAssertFalse(MarqueeShield.detectTopMarqueeRGB(cleanFrame, width: width, height: height).detected)

        let darkFrame = makeFrame(fillCenter: (3, 3, 3), drawTopText: true, barHeight: 16)
        let darkDet = MarqueeShield.detectTopMarqueeRGB(darkFrame, width: width, height: height)
        XCTAssertFalse(darkDet.detected)
        XCTAssertTrue(darkDet.sceneTooDark)
    }

    // MARK: - Favorites, Search History & History Removal

    @MainActor
    func testFavoritesAndSearchHistoryStoresPersistAndRemoveCleanly() {
        let suiteName = "app.atp.tests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let favStore = OnlineFavoritesStore(defaults: defaults, key: "favs")
        let titleA = CatalogTitle(id: 101, name: "测试电影", poster: nil, subtitle: "HD", rating: 8.5)
        let titleB = CatalogTitle(id: 102, name: "测试剧集", poster: nil, subtitle: "更新至8集", rating: 9.0)

        XCTAssertTrue(favStore.toggle(title: titleA, note: "HD"))
        XCTAssertTrue(favStore.toggle(title: titleB, note: "第1集"))
        XCTAssertEqual(favStore.items.map(\.title.id), [102, 101])
        XCTAssertTrue(favStore.isFavorited(titleID: 101))

        let reloadedFavs = OnlineFavoritesStore(defaults: defaults, key: "favs")
        XCTAssertEqual(reloadedFavs.items.map(\.title.id), [102, 101])

        XCTAssertFalse(favStore.toggle(title: titleA))
        XCTAssertFalse(favStore.isFavorited(titleID: 101))
        favStore.clearAll()
        XCTAssertTrue(favStore.items.isEmpty)

        let searchStore = OnlineSearchHistoryStore(defaults: defaults, key: "search")
        searchStore.record("猎魔人")
        searchStore.record("沙丘")
        searchStore.record("猎魔人")
        XCTAssertEqual(searchStore.queries, ["猎魔人", "沙丘"])
        searchStore.remove("沙丘")
        XCTAssertEqual(searchStore.queries, ["猎魔人"])

        let prefs = OnlineAdShieldPreferences(defaults: defaults, skipHLSAdsKey: "skip", marqueeModeKey: "mq")
        XCTAssertTrue(prefs.skipHLSAds)
        XCTAssertEqual(prefs.marqueeMode, .auto)
        prefs.skipHLSAds = false
        prefs.marqueeMode = .mask10
        let reloadedPrefs = OnlineAdShieldPreferences(defaults: defaults, skipHLSAdsKey: "skip", marqueeModeKey: "mq")
        XCTAssertFalse(reloadedPrefs.skipHLSAds)
        XCTAssertEqual(reloadedPrefs.marqueeMode, .mask10)
    }

    func testPlaybackHistoryRemovesSingleEntry() {
        let ep1 = Episode(id: URL(string: "https://www.kkys20.com/play/1-1-1.html")!, name: "第1集")
        let ep2 = Episode(id: URL(string: "https://www.kkys20.com/play/2-1-1.html")!, name: "第1集")
        let e1 = PlaybackHistoryEntry(title: CatalogTitle(id: 1, name: "甲", poster: nil, subtitle: "", rating: nil), episode: ep1, playedAt: .now)
        let e2 = PlaybackHistoryEntry(title: CatalogTitle(id: 2, name: "乙", poster: nil, subtitle: "", rating: nil), episode: ep2, playedAt: .now)
        XCTAssertEqual(PlaybackHistoryEntry.removing(titleID: 1, from: [e1, e2]), [e2])
    }

    // MARK: - TMDB Title Parsing & Season Fallback

    func testOnlineTitleParserAndFallbacksHandleEmbeddedSeasonAndSubtitles() {
        let cn20 = OnlineMetadataEnricher.parseOnlineTitle("超级飞侠第二十季", tags: ["2026"])
        XCTAssertEqual(cn20.cleanTitle, "超级飞侠")
        XCTAssertEqual(cn20.season, 20)
        XCTAssertEqual(cn20.year, 2026)

        let subtitled12 = OnlineMetadataEnricher.parseOnlineTitle("超级飞侠 第十二季：电能超级飞侠", tags: [])
        XCTAssertEqual(subtitled12.season, 12)
        let sub12Fallbacks = OnlineMetadataEnricher.fallbackSearchCandidates(for: "超级飞侠 第十二季：电能超级飞侠")
        XCTAssertEqual(sub12Fallbacks.first?.query, "超级飞侠")
        XCTAssertEqual(sub12Fallbacks.first?.season, 12)

        for sample in [
            ("超级飞侠20之星核危机下", 20),
            ("超级飞侠20星核危机下", 20),
            ("超级飞侠18无限合体", 18),
            ("超级飞侠17史前大救援", 17),
            ("超级飞侠10：超级宠物", 10),
            ("超级飞侠2", 2)
        ] {
            let fb = OnlineMetadataEnricher.fallbackSearchCandidates(for: sample.0, tags: ["2026"])
            XCTAssertTrue(
                fb.contains(where: { $0.query == "超级飞侠" && $0.season == sample.1 }),
                "Expected fallback (超级飞侠, \(sample.1)) for \(sample.0), got \(fb)"
            )
        }

        XCTAssertTrue(OnlineMetadataEnricher.fallbackSearchCandidates(for: "三体", tags: ["2023"]).isEmpty)
    }

    // MARK: - Playback Idle Timer / Screensaver Prevention

    @MainActor
    func testPlaybackIdleTimerGuardTracksTokensLifecycleAndSelfHeals() {
        let center = NotificationCenter()
        var actualDisabled = false
        var appliedHistory: [Bool] = []
        let timerGuard = PlaybackIdleTimerGuard(
            notificationCenter: center,
            initiallyActive: true,
            readIdleTimerDisabled: { actualDisabled },
            applyIdleTimerDisabled: { value in
                actualDisabled = value
                appliedHistory.append(value)
            }
        )

        let tokenA = UUID()
        let tokenB = UUID()

        timerGuard.setPreventSleep(true, token: tokenA)
        XCTAssertTrue(actualDisabled)
        XCTAssertTrue(timerGuard.isCurrentlyDisabled)

        // 第二个播放会话加入后，释放第一个仍保持防屏保
        timerGuard.setPreventSleep(true, token: tokenB)
        timerGuard.release(token: tokenA)
        XCTAssertTrue(actualDisabled)

        // 系统切到控制中心/后台时立即允许系统休眠与屏保，切回前台自动恢复防屏保
        center.post(name: UIApplication.willResignActiveNotification, object: nil)
        XCTAssertFalse(actualDisabled)
        XCTAssertFalse(timerGuard.isCurrentlyDisabled)

        center.post(name: UIApplication.didBecomeActiveNotification, object: nil)
        XCTAssertTrue(actualDisabled)
        XCTAssertTrue(timerGuard.isCurrentlyDisabled)

        // 若系统/外层视图在后台悄悄把 isIdleTimerDisabled 改回 false，下次同步会自动自愈
        actualDisabled = false
        timerGuard.setPreventSleep(true, token: tokenB)
        XCTAssertTrue(actualDisabled)

        // 释放全部会话后恢复系统默认闲置计时
        timerGuard.release(token: tokenB)
        XCTAssertFalse(actualDisabled)
        XCTAssertFalse(timerGuard.isCurrentlyDisabled)
        XCTAssertEqual(appliedHistory, [true, false, true, true, false])
    }

    @MainActor
    func testOnlineTVPlaybackPreventsIdleSleepWhilePlayingAndReleasesOnPauseOrStop() async throws {
        // 构造自包含 4 秒 44.1kHz PCM WAV，验证真实 AVPlayer 播放期防屏保与音频会话配置
        let sampleRate: UInt32 = 44_100
        let pcmBytes = Int(sampleRate) * 4 * 4
        var wav = Data()
        func appendLE<T: FixedWidthInteger>(_ v: T) {
            var le = v.littleEndian
            withUnsafeBytes(of: &le) { wav.append(contentsOf: $0) }
        }
        wav.append(contentsOf: "RIFF".utf8)
        appendLE(UInt32(36 + pcmBytes))
        wav.append(contentsOf: "WAVEfmt ".utf8)
        appendLE(UInt32(16))
        appendLE(UInt16(1))
        appendLE(UInt16(2))
        appendLE(sampleRate)
        appendLE(sampleRate * 4)
        appendLE(UInt16(4))
        appendLE(UInt16(16))
        wav.append(contentsOf: "data".utf8)
        appendLE(UInt32(pcmBytes))
        wav.append(Data(count: pcmBytes))

        let tempURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("atp-idle-timer-\(UUID().uuidString).wav")
        try wav.write(to: tempURL)
        defer { try? FileManager.default.removeItem(at: tempURL) }

        UIApplication.shared.isIdleTimerDisabled = false
        let playback = TVPlayback()
        defer { playback.stop() }

        XCTAssertTrue(playback.player.preventsDisplaySleepDuringVideoPlayback)
        XCTAssertFalse(UIApplication.shared.isIdleTimerDisabled)

        playback.loadStreamItem(AVPlayerItem(url: tempURL))

        playback.player.play()
        for _ in 0..<40 {
            if playback.player.timeControlStatus == .playing
                && UIApplication.shared.isIdleTimerDisabled
                && AVAudioSession.sharedInstance().category == .playback {
                break
            }
            try? await Task.sleep(for: .milliseconds(50))
        }
        XCTAssertEqual(AVAudioSession.sharedInstance().category, .playback)
        XCTAssertEqual(AVAudioSession.sharedInstance().mode, .moviePlayback)
        XCTAssertEqual(playback.player.timeControlStatus, .playing)
        XCTAssertTrue(playback.shouldPreventIdleSleep)
        XCTAssertTrue(UIApplication.shared.isIdleTimerDisabled, "在线播放期间必须禁用 tvOS 闲置屏保计时器")

        playback.player.pause()
        for _ in 0..<20 {
            if playback.player.timeControlStatus == .paused && !UIApplication.shared.isIdleTimerDisabled {
                break
            }
            try? await Task.sleep(for: .milliseconds(50))
        }
        XCTAssertFalse(playback.shouldPreventIdleSleep)
        XCTAssertFalse(UIApplication.shared.isIdleTimerDisabled, "在线视频暂停后必须恢复系统屏保计时")

        playback.player.play()
        for _ in 0..<40 {
            if playback.player.timeControlStatus == .playing && UIApplication.shared.isIdleTimerDisabled {
                break
            }
            try? await Task.sleep(for: .milliseconds(50))
        }
        XCTAssertTrue(UIApplication.shared.isIdleTimerDisabled, "恢复播放后必须重新抑制屏保")

        playback.stop()
        XCTAssertFalse(playback.shouldPreventIdleSleep)
        XCTAssertFalse(UIApplication.shared.isIdleTimerDisabled, "退出播放后必须立即释放防屏保锁")
    }

    // MARK: - Auto-Play Next Episode

    @MainActor
    func testTVPlaybackPreferencesDefaultEnabledAndPersists() {
        let suiteName = "app.atp.tests.autoplay.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let prefs = TVPlaybackPreferences(defaults: defaults, autoPlayNextKey: "autoNext")
        XCTAssertTrue(prefs.autoPlayNextEpisode)

        prefs.autoPlayNextEpisode = false
        let reloaded = TVPlaybackPreferences(defaults: defaults, autoPlayNextKey: "autoNext")
        XCTAssertFalse(reloaded.autoPlayNextEpisode)

        reloaded.autoPlayNextEpisode = true
        let reloadedAgain = TVPlaybackPreferences(defaults: defaults, autoPlayNextKey: "autoNext")
        XCTAssertTrue(reloadedAgain.autoPlayNextEpisode)
    }

    func testCatalogDetailNextEpisodeAutoManualAndCrossLineMatching() {
        let ep1LineA = Episode(id: URL(string: "https://example.test/play/1-1-1.html")!, name: "第01集")
        let ep2LineA = Episode(id: URL(string: "https://example.test/play/1-1-2.html")!, name: "第02集")
        let ep3LineA = Episode(id: URL(string: "https://example.test/play/1-1-3.html")!, name: "第03集")

        let ep1LineB = Episode(id: URL(string: "https://example.test/play/1-2-1.html")!, name: "第1集")
        let ep2LineB = Episode(id: URL(string: "https://example.test/play/1-2-2.html")!, name: "第2集")
        let epSpecialLineB = Episode(id: URL(string: "https://example.test/play/1-2-9.html")!, name: "番外篇")
        let epSpecialNextLineB = Episode(id: URL(string: "https://example.test/play/1-2-10.html")!, name: "特别花絮")

        let detail = CatalogDetail(
            synopsis: "",
            tags: [],
            lines: [
                PlaybackLine(id: 0, name: "主线路", episodes: [ep1LineA, ep2LineA, ep3LineA]),
                PlaybackLine(id: 1, name: "备用线路", episodes: [ep1LineB, ep2LineB, epSpecialLineB, epSpecialNextLineB])
            ]
        )

        // 自动选线：主线路顺序推进，末集返回 nil
        XCTAssertEqual(detail.nextEpisode(after: ep1LineA, manualLineID: nil), ep2LineA)
        XCTAssertEqual(detail.nextEpisode(after: ep2LineA, manualLineID: nil), ep3LineA)
        XCTAssertNil(detail.nextEpisode(after: ep3LineA, manualLineID: nil))

        // 手动选线：严格遵循指定线路，且不跨线路串集
        XCTAssertEqual(detail.nextEpisode(after: ep1LineB, manualLineID: 1), ep2LineB)
        XCTAssertNil(detail.nextEpisode(after: epSpecialNextLineB, manualLineID: 1))
        XCTAssertNil(detail.nextEpisode(after: epSpecialLineB, manualLineID: 0))

        // 跨线路唯一集名匹配：历史集来自备用线路（第1集），自动选线应优先在主线路匹配到第02集
        XCTAssertEqual(detail.nextEpisode(after: ep1LineB, manualLineID: nil), ep2LineA)
        // 主线路未收录的独有剧集：回退至所属备用线路推进
        XCTAssertEqual(detail.nextEpisode(after: epSpecialLineB, manualLineID: nil), epSpecialNextLineB)

        // 单集电影：无下一集
        let movie = CatalogDetail(
            synopsis: "",
            tags: [],
            lines: [PlaybackLine(id: 0, name: "主线路", episodes: [Episode(id: URL(string: "https://example.test/play/2-1-1.html")!, name: "HD")])]
        )
        XCTAssertNil(movie.nextEpisode(after: movie.lines[0].episodes[0], manualLineID: nil))
        XCTAssertNil(movie.nextEpisode(after: movie.lines[0].episodes[0], manualLineID: 0))
    }

    func testAutoPlayNextPolicyLocalPromptStates() {
        // 无下一集始终隐藏
        XCTAssertEqual(
            AutoPlayNextPolicy.localPromptState(hasNextEpisode: false, didReachEOF: true, autoPlayEnabled: true, autoNextCancelled: false, currentTime: 300, duration: 300),
            .hidden
        )

        // EOF + 开启 + 未取消：进入倒计时（含短片 duration <= 120）
        XCTAssertEqual(
            AutoPlayNextPolicy.localPromptState(hasNextEpisode: true, didReachEOF: true, autoPlayEnabled: true, autoNextCancelled: false, currentTime: 30, duration: 30),
            .autoCountdown
        )

        // EOF + 关闭自动连播：保留手动提示
        XCTAssertEqual(
            AutoPlayNextPolicy.localPromptState(hasNextEpisode: true, didReachEOF: true, autoPlayEnabled: false, autoNextCancelled: false, currentTime: 30, duration: 30),
            .manualPrompt
        )

        // EOF + 用户取消倒计时：回退手动提示
        XCTAssertEqual(
            AutoPlayNextPolicy.localPromptState(hasNextEpisode: true, didReachEOF: true, autoPlayEnabled: true, autoNextCancelled: true, currentTime: 1800, duration: 1800),
            .manualPrompt
        )

        // 未到 EOF：片尾 90 秒内提示手动跳过；正常播放中与短片不提前弹出
        XCTAssertEqual(
            AutoPlayNextPolicy.localPromptState(hasNextEpisode: true, didReachEOF: false, autoPlayEnabled: true, autoNextCancelled: false, currentTime: 1750, duration: 1800),
            .manualPrompt
        )
        XCTAssertEqual(
            AutoPlayNextPolicy.localPromptState(hasNextEpisode: true, didReachEOF: false, autoPlayEnabled: true, autoNextCancelled: false, currentTime: 600, duration: 1800),
            .hidden
        )
        XCTAssertEqual(
            AutoPlayNextPolicy.localPromptState(hasNextEpisode: true, didReachEOF: false, autoPlayEnabled: true, autoNextCancelled: false, currentTime: 50, duration: 90),
            .hidden
        )
    }

    @MainActor
    func testTVPlaybackMarksEpisodeEndedOnAVPlayerItemDidPlayToEndTime() async throws {
        // 构造约 0.4 秒自包含 PCM WAV 临时文件，验证自然播完后 endedEpisodeID、进度上报与防屏保释放
        let sampleRate: UInt32 = 44_100
        let pcmBytes = Int(Double(sampleRate) * 0.4) * 4
        var wav = Data()
        func appendLE<T: FixedWidthInteger>(_ v: T) {
            var le = v.littleEndian
            withUnsafeBytes(of: &le) { wav.append(contentsOf: $0) }
        }
        wav.append(contentsOf: "RIFF".utf8)
        appendLE(UInt32(36 + pcmBytes))
        wav.append(contentsOf: "WAVEfmt ".utf8)
        appendLE(UInt32(16))
        appendLE(UInt16(1))
        appendLE(UInt16(2))
        appendLE(sampleRate)
        appendLE(sampleRate * 4)
        appendLE(UInt16(4))
        appendLE(UInt16(16))
        wav.append(contentsOf: "data".utf8)
        appendLE(UInt32(pcmBytes))
        wav.append(Data(count: pcmBytes))

        let tempURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("atp-auto-next-\(UUID().uuidString).wav")
        try wav.write(to: tempURL)
        defer { try? FileManager.default.removeItem(at: tempURL) }

        let ep = Episode(id: URL(string: "https://example.test/play/auto-1-1.html")!, name: "第01集")
        var reported: [(Double, Double)] = []
        let playback = TVPlayback()
        defer { playback.stop() }

        playback.loadStreamItem(AVPlayerItem(url: tempURL), episode: ep) { pos, dur in
            reported.append((pos, dur))
        }
        playback.player.play()

        for _ in 0..<80 {
            if playback.endedEpisodeID == ep.id {
                break
            }
            try? await Task.sleep(for: .milliseconds(50))
        }

        XCTAssertEqual(playback.endedEpisodeID, ep.id, "播完应触发 endedEpisodeID")
        XCTAssertFalse(playback.shouldPreventIdleSleep, "播完后应恢复系统屏保计时")
        let last = try XCTUnwrap(reported.last, "播完应上报完整时长进度")
        XCTAssertEqual(last.0, last.1, accuracy: 0.05)
        XCTAssertGreaterThan(last.1, 0.2)

        playback.stop()
        XCTAssertNil(playback.endedEpisodeID)
        XCTAssertFalse(playback.shouldPreventIdleSleep)
    }

    // MARK: - Online Episode Stills Stability & TMDB Disambiguation

    func testOnlineTitleStripsRegionalAndEditionMarkersAndExtractsCountryCode() {
        let shamelessUS = OnlineMetadataEnricher.parseOnlineTitle("无耻之徒美版第五季", tags: ["2015", "美国", "剧情"])
        XCTAssertEqual(shamelessUS.cleanTitle, "无耻之徒")
        XCTAssertEqual(shamelessUS.season, 5)
        XCTAssertEqual(shamelessUS.year, 2015)
        XCTAssertEqual(
            OnlineMetadataEnricher.extractPreferredCountryCode(from: "无耻之徒美版第五季", tags: ["2015", "美国"]),
            "US"
        )

        let shamelessParenUK = OnlineMetadataEnricher.parseOnlineTitle("无耻之徒（英版） 第5季", tags: [])
        XCTAssertEqual(shamelessParenUK.cleanTitle, "无耻之徒")
        XCTAssertEqual(shamelessParenUK.season, 5)
        XCTAssertEqual(OnlineMetadataEnricher.extractPreferredCountryCode(from: "无耻之徒（英版） 第5季"), "GB")

        let compactSeason = OnlineMetadataEnricher.parseOnlineTitle("无耻之徒(美版)S05", tags: [])
        XCTAssertEqual(compactSeason.cleanTitle, "无耻之徒")
        XCTAssertEqual(compactSeason.season, 5)

        XCTAssertEqual(OnlineMetadataEnricher.parseOnlineTitle("沧元图合集篇", tags: []).cleanTitle, "沧元图")
        XCTAssertEqual(OnlineMetadataEnricher.parseOnlineTitle("仙逆合集", tags: []).cleanTitle, "仙逆")
        XCTAssertEqual(OnlineMetadataEnricher.parseOnlineTitle("雪中悍刀行动画版", tags: []).cleanTitle, "雪中悍刀行")
        XCTAssertEqual(OnlineMetadataEnricher.parseOnlineTitle("斗破苍穹年番", tags: []).cleanTitle, "斗破苍穹")
        XCTAssertEqual(OnlineMetadataEnricher.parseOnlineTitle("纸钞屋韩版", tags: []).cleanTitle, "纸钞屋")
        XCTAssertEqual(OnlineMetadataEnricher.extractPreferredCountryCode(from: "纸钞屋韩版"), "KR")
        // 宽泛标签「欧美」不应误判为美国，避免伤及英剧
        XCTAssertNil(OnlineMetadataEnricher.extractPreferredCountryCode(from: "黑镜", tags: ["欧美"]))
        XCTAssertTrue(OnlineMetadataEnricher.subtitleIndicatesSeries("更新至第12集"))
        XCTAssertTrue(OnlineMetadataEnricher.subtitleIndicatesSeries("12集全"))
        XCTAssertFalse(OnlineMetadataEnricher.subtitleIndicatesSeries("HD中字"))
    }

    func testTMDBCandidateRankingPrefersRegionVotesAndPenalizesJunkCompilations() {
        let shamelessCandidates = [
            OnlineTMDBSearchList.Item(id: 1906, name: "无耻之徒", originalName: "Shameless", originCountry: ["GB"], firstAirDate: "2004-01-13", voteCount: 166),
            OnlineTMDBSearchList.Item(id: 34307, name: "无耻之徒", originalName: "Shameless", originCountry: ["US"], firstAirDate: "2011-01-09", voteCount: 3640),
            OnlineTMDBSearchList.Item(id: 86005, name: "无耻之徒(俄版)", originalName: "Бесстыдники", originCountry: ["RU"], firstAirDate: "2017-09-24", voteCount: 7)
        ]
        XCTAssertEqual(
            OnlineMetadataEnricher.rankTVCandidates(shamelessCandidates, query: "无耻之徒", preferredCountry: "US", year: 2015, season: 5).first?.id,
            34307
        )
        XCTAssertEqual(
            OnlineMetadataEnricher.rankTVCandidates(shamelessCandidates, query: "无耻之徒", preferredCountry: "GB", year: 2008, season: 5).first?.id,
            1906
        )

        let moneyHeistCandidates = [
            OnlineTMDBSearchList.Item(id: 345514, name: "纸钞屋Netflix 国际版", originalName: "La casa de papel", originCountry: ["ES"], firstAirDate: "2017-05-02", voteCount: 0),
            OnlineTMDBSearchList.Item(id: 71446, name: "纸房子", originalName: "La casa de papel", originCountry: ["ES"], firstAirDate: "2017-05-02", voteCount: 19874)
        ]
        XCTAssertEqual(
            OnlineMetadataEnricher.rankTVCandidates(moneyHeistCandidates, query: "纸钞屋", preferredCountry: "ES", year: 2017, season: 1).first?.id,
            71446
        )

        let douluoCandidates = [
            OnlineTMDBSearchList.Item(id: 260780, name: "斗罗大陆2绝世唐门·动态漫(合集)", originalName: "斗罗大陆2绝世唐门·动态漫(合集)", originCountry: ["CN"], firstAirDate: "2018-01-01", voteCount: 2),
            OnlineTMDBSearchList.Item(id: 228429, name: "斗罗大陆Ⅱ绝世唐门", originalName: "斗罗大陆Ⅱ绝世唐门", originCountry: ["CN"], firstAirDate: "2023-06-24", voteCount: 17)
        ]
        XCTAssertEqual(
            OnlineMetadataEnricher.rankTVCandidates(douluoCandidates, query: "斗罗大陆2绝世唐门", preferredCountry: "CN", year: 2023, season: 1).first?.id,
            228429
        )
    }

    func testExtractEpisodeNumberAndOffsetAlignmentCoverAllOnlinePatterns() {
        XCTAssertEqual(OnlineMetadataEnricher.extractEpisodeNumber(from: "第1集"), 1)
        XCTAssertEqual(OnlineMetadataEnricher.extractEpisodeNumber(from: "01集"), 1)
        XCTAssertEqual(OnlineMetadataEnricher.extractEpisodeNumber(from: "12话"), 12)
        XCTAssertEqual(OnlineMetadataEnricher.extractEpisodeNumber(from: "S05E03"), 3)
        XCTAssertEqual(OnlineMetadataEnricher.extractEpisodeNumber(from: "EP04中字"), 4)
        XCTAssertEqual(OnlineMetadataEnricher.extractEpisodeNumber(from: "05 高清"), 5)
        XCTAssertEqual(OnlineMetadataEnricher.extractEpisodeNumber(from: "第十二集"), 12)
        XCTAssertNil(OnlineMetadataEnricher.extractEpisodeNumber(from: "第20261125期"))

        let still = URL(string: "https://image.tmdb.org/t/p/w780/sample.jpg")!
        var artwork: [Int: OnlineEpisodeArtwork] = [:]
        for n in 1...12 {
            artwork[n] = OnlineEpisodeArtwork(episodeNumber: n, title: "E\(n)", overview: "", stillURL: still, runtimeMinutes: 55, airDate: nil)
        }
        let meta = OnlineEnrichedMetadata(backdropURL: still, logoURL: nil, rating: 8.5, runtimeMinutes: 55, releaseDate: nil, contentRating: nil, genres: [], overview: nil, cast: [], episodeArtwork: artwork)

        // 1. 倒序长列表（最新第 24..13 集暂无剧照，第 12..1 集有剧照）依然能检出剧照
        let reversedEpisodes = (1...24).reversed().map { Episode(id: URL(string: "https://www.kkys20.com/play/1-1-\($0).html")!, name: "第\($0)集") }
        let revResolved = meta.resolvedEpisodeArtwork(for: reversedEpisodes)
        XCTAssertEqual(revResolved.count, 12)

        // 2. 跨季连续编号（第 49..60 集）自动归零偏移对齐到当季 1..12 集
        let continuousS5 = (49...60).map { Episode(id: URL(string: "https://www.kkys20.com/play/2-1-\($0).html")!, name: "第\($0)集") }
        let shiftedResolved = meta.resolvedEpisodeArtwork(for: continuousS5)
        XCTAssertEqual(shiftedResolved.count, 12)
        XCTAssertEqual(shiftedResolved[continuousS5[0].id]?.episodeNumber, 1)
        XCTAssertEqual(shiftedResolved[continuousS5[11].id]?.episodeNumber, 12)
    }

    func testLiveTMDBEnrichMatchesShamelessUSS5AndUpgradesPoisonedMovieCache() async {
        guard !MetadataScraper.resolvedTMDBKey(override: nil).isEmpty else { return }

        await OnlineMetadataEnricher.shared.clearCacheForTest()

        // 1. 真实复现「无耻之徒美版第五季」：必须命中美版 Shameless 第 5 季并补齐 12 集单集剧照
        let shamelessTitle = CatalogTitle(id: 33729, name: "无耻之徒美版第五季", poster: nil, subtitle: "12集全", rating: 9.2)
        let shamelessEpisodes = (1...12).map { Episode(id: URL(string: "https://www.kkys20.com/play/33729-1-\($0).html")!, name: "第\($0)集") }
        let shamelessDetail = CatalogDetail(
            synopsis: "",
            tags: ["2015", "美国", "剧情", "喜剧"],
            lines: [PlaybackLine(id: 1, name: "主线", episodes: shamelessEpisodes)]
        )
        let meta = await OnlineMetadataEnricher.shared.enrich(title: shamelessTitle, detail: shamelessDetail)
        XCTAssertNotNil(meta, "无耻之徒美版第五季应成功匹配 TMDB 元数据")
        XCTAssertTrue(meta?.hasAnyEpisodeStill == true, "无耻之徒美版第五季必须拿到单集剧照")
        let resolved = meta?.resolvedEpisodeArtwork(for: shamelessEpisodes) ?? [:]
        XCTAssertEqual(resolved.count, 12, "无耻之徒美版第五季 12 集应全部对齐单集剧照")
        XCTAssertNotNil(meta?.backdropURL)

        // 2. 缓存防污染回归：模拟首页预热（detail=nil）提前写入了空剧照电影缓存，进入详情页后必须自动升级为完整剧集剧照
        let poisonedID = 999_001
        let fakeMovie = OnlineEnrichedMetadata(
            backdropURL: URL(string: "https://image.tmdb.org/t/p/w1280/movie.jpg"),
            logoURL: nil,
            rating: 7.0,
            runtimeMinutes: 122,
            releaseDate: "2019-10-11",
            contentRating: nil,
            genres: ["剧情"],
            overview: "电影缓存",
            cast: [],
            episodeArtwork: [:]
        )
        await OnlineMetadataEnricher.shared.seedCacheForTest(titleID: poisonedID, metadata: fakeMovie, hasDetailContext: false)

        let bbTitle = CatalogTitle(id: poisonedID, name: "绝命毒师", poster: nil, subtitle: "全7集", rating: 9.6)
        let bbEpisodes = (1...7).map { Episode(id: URL(string: "https://www.kkys20.com/play/\(poisonedID)-1-\($0).html")!, name: "第\($0)集") }
        let bbDetail = CatalogDetail(
            synopsis: "",
            tags: ["2008", "美国", "剧情", "犯罪"],
            lines: [PlaybackLine(id: 1, name: "主线", episodes: bbEpisodes)]
        )
        let upgraded = await OnlineMetadataEnricher.shared.enrich(title: bbTitle, detail: bbDetail)
        XCTAssertTrue(upgraded?.hasAnyEpisodeStill == true, "详情页带真实选集调用 enrich 时必须穿透 detail=nil 的空剧照缓存升级为完整单集剧照")
        XCTAssertGreaterThanOrEqual(upgraded?.resolvedEpisodeArtwork(for: bbEpisodes).count ?? 0, 7)
    }

    // MARK: - Smart TV Search (Pinyin Initials + Season-Ordered Suggestions + Live Direct Matches)

    func testPinyinInitialsAndSeasonOrderedSuggestionsNeverDropSeasonThree() {
        var index = TitleSearchIndex()

        // 0ms 内置常用词直接还原高频美剧/动漫首字母缩写
        XCTAssertEqual(index.onlineQuery("lmr"), "猎魔人")
        XCTAssertEqual(index.onlineQuery("wczt"), "无耻之徒")
        XCTAssertEqual(index.onlineQuery("jmds"), "绝命毒师")
        XCTAssertEqual(index.onlineQuery("fsls"), "风骚律师")
        XCTAssertEqual(index.onlineQuery("qlyx"), "权力的游戏")
        XCTAssertEqual(index.onlineQuery("blhdjc"), "白莲花度假村")
        XCTAssertEqual(index.onlineQuery("zsdfll"), "葬送的芙莉莲")
        XCTAssertTrue(index.suggestions(SearchDraft(text: "lmr")).contains("猎魔人"))

        // 复现真实可可第 1 页乱序插入（4 部衍生短剧排在前面，猎魔人第三季排在第 14 位）
        let kekeRawOrder = [
            CatalogTitle(id: 395189, name: "猎魔人小姐我真不是血族啊第二季", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 393583, name: "猎魔人小姐我真不是血族的啊", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 391281, name: "猎魔人小姐我真不是血族啊", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 391278, name: "猎魔人小姐我真不是血族", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 303487, name: "猎魔人第四季", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 23531, name: "猎魔人血源", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 37299, name: "猎魔人第一季", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 41861, name: "猎魔人第二季", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 178657, name: "猎魔人狼之噩梦", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 18307, name: "猎魔人之幽冥号角", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 262124, name: "猎魔人深渊海妖", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 300188, name: "猎魔人剧集制作揭秘第一季", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 310113, name: "猎魔人老鼠盗贼团", poster: nil, subtitle: "", rating: nil),
            CatalogTitle(id: 173649, name: "猎魔人第三季", poster: nil, subtitle: "", rating: nil)
        ]
        XCTAssertTrue(index.insert(kekeRawOrder))

        // 无论输入「猎魔人」还是「lmr」，联想词都必须完整包含第一～四季且排在衍生短剧之前
        for input in ["猎魔人", "lmr"] {
            let sug = index.suggestions(SearchDraft(text: input))
            XCTAssertTrue(sug.contains("猎魔人第一季"), "输入 \(input) 联想缺少第一季：\(sug)")
            XCTAssertTrue(sug.contains("猎魔人第二季"), "输入 \(input) 联想缺少第二季：\(sug)")
            XCTAssertTrue(sug.contains("猎魔人第三季"), "输入 \(input) 联想缺少第三季：\(sug)")
            XCTAssertTrue(sug.contains("猎魔人第四季"), "输入 \(input) 联想缺少第四季：\(sug)")
            let idxS3 = sug.firstIndex(of: "猎魔人第三季")!
            if let idxSpin = sug.firstIndex(where: { $0.contains("血族") }) {
                XCTAssertLessThan(idxS3, idxSpin, "主系列第三季必须排在衍生短剧之前")
            }
        }
    }

    func testPinyinSuggestionResolverConsensusRankingFiltersNoise() {
        let batches = [
            ["猎魔人", "龙猫日语版完整", "浪漫人生"],
            ["李美人......", "猎美日记", "猎魔人"],
            ["梁某人", "猎魔人", "lmr123", "QlYxR0o0"]
        ]
        let ranked = PinyinSuggestionResolver.rankRemoteCandidates(batches, for: "lmr")
        XCTAssertEqual(ranked.first, "猎魔人", "三源共识且首字母精准匹配的「猎魔人」必须排首位")
        XCTAssertFalse(ranked.contains { $0.contains("lmr123") || $0.contains("QlYx") })

        let shamelessBatches = [
            ["无耻之徒", "无耻之徒美剧第一季"],
            ["我从诸天万界归来", "无齿之徒"],
            ["无耻之徒", "无耻之徒第一季"]
        ]
        XCTAssertEqual(PinyinSuggestionResolver.rankRemoteCandidates(shamelessBatches, for: "wczt").first, "无耻之徒")
    }

    func testLiveKekeLookupResolvesLMRAndIncludesWitcherSeasonThree() async {
        let live = await KekeCatalog.shared.onlineLiveLookup(SearchDraft(text: "lmr"))
        XCTAssertTrue(live.suggestions.contains("猎魔人第三季"), "实时搜 lmr 联想词应包含猎魔人第三季，实际：\(live.suggestions)")
        XCTAssertTrue(live.titles.contains { $0.name == "猎魔人第三季" }, "实时搜 lmr 直达海报列表应包含猎魔人第三季")
        if let s1 = live.titles.firstIndex(where: { $0.name == "猎魔人第一季" }),
           let s2 = live.titles.firstIndex(where: { $0.name == "猎魔人第二季" }),
           let s3 = live.titles.firstIndex(where: { $0.name == "猎魔人第三季" }),
           let s4 = live.titles.firstIndex(where: { $0.name == "猎魔人第四季" }) {
            XCTAssertTrue(s1 < s2 && s2 < s3 && s3 < s4, "猎魔人第 1~4 季必须按季数顺序紧挨排列")
        } else {
            XCTFail("猎魔人第 1~4 季未全部出现在直达海报列表中：\(live.titles.map(\.name))")
        }
    }

    // MARK: - Top Episode Banner & Auto-Play-Next Regression

    func testPlaybackTitleFormatterAndLocalPlaybackHeadline() {
        XCTAssertEqual(
            PlaybackTitleFormatter.onlineHeadline(title: "猎魔人第三季", episodeName: "第4集", hasMultipleEpisodes: true),
            "猎魔人第三季 · 第4集"
        )
        XCTAssertEqual(
            PlaybackTitleFormatter.onlineHeadline(title: "猎魔人第三季", episodeName: "猎魔人第三季第4集", hasMultipleEpisodes: true),
            "猎魔人第三季第4集"
        )
        XCTAssertEqual(
            PlaybackTitleFormatter.onlineHeadline(title: "沙丘2", episodeName: "HD", hasMultipleEpisodes: false),
            "沙丘2"
        )
        XCTAssertEqual(
            PlaybackTitleFormatter.onlineHeadline(title: "无耻之徒美版第五季", episodeName: "第04集", hasMultipleEpisodes: false),
            "无耻之徒美版第五季 · 第04集"
        )

        let dummyFile = LocalFileEntry(
            rawSharePath: "Media/The Witcher/The.Witcher.S03E04.mkv",
            normalizedRelativePath: "Media/The Witcher/The.Witcher.S03E04.mkv",
            fileName: "The.Witcher.S03E04.mkv",
            size: 1_000_000,
            modifiedAt: Date(),
            sidecarSubtitles: []
        )
        let epWithTitle = LocalEpisodeItem(
            id: dummyFile.fileKey,
            file: dummyFile,
            seasonNumber: 3,
            episodeNumber: 4,
            partLabel: nil,
            title: "沙伊拉韦德",
            overview: "",
            airDate: nil,
            runtimeMinutes: 55,
            stillURL: nil,
            localStillFileName: nil,
            specs: LocalTechSpecs(resolution: "4K")
        )
        XCTAssertEqual(
            epWithTitle.playbackHeadline(mediaTitle: "猎魔人", isSeriesLike: true),
            "猎魔人 · 第3季 第4集 · 沙伊拉韦德"
        )
        XCTAssertEqual(
            epWithTitle.playbackHeadline(mediaTitle: "猎魔人第三季", isSeriesLike: true),
            "猎魔人第三季 · 第4集 · 沙伊拉韦德"
        )
        XCTAssertEqual(
            epWithTitle.playbackHeadline(mediaTitle: "沙丘2", isSeriesLike: false),
            "沙丘2"
        )
    }

    @MainActor
    func testPlaybackEpisodeHeaderOverlayVisibilityAndUpdates() {
        let overlay = PlaybackEpisodeHeaderOverlayView(frame: CGRect(x: 0, y: 0, width: 1920, height: 210))
        XCTAssertFalse(overlay.isBannerVisible)
        XCTAssertEqual(overlay.alpha, 0, accuracy: 0.001)
        XCTAssertFalse(overlay.isUserInteractionEnabled)

        overlay.update(headline: "猎魔人第三季 · 第4集", lineName: "4K", nextEpisodeName: "第5集")
        XCTAssertEqual(overlay.headlineText, "猎魔人第三季 · 第4集")
        XCTAssertEqual(overlay.lineNameText, "4K")
        XCTAssertEqual(overlay.nextEpisodeText, "第5集")

        overlay.setBannerVisible(true)
        XCTAssertTrue(overlay.isBannerVisible)
        XCTAssertEqual(overlay.alpha, 1, accuracy: 0.001)

        overlay.update(headline: "猎魔人第三季 · 第5集", lineName: "无广告", nextEpisodeName: "第6集")
        XCTAssertEqual(overlay.headlineText, "猎魔人第三季 · 第5集")
        XCTAssertEqual(overlay.lineNameText, "无广告")

        overlay.setBannerVisible(false)
        XCTAssertFalse(overlay.isBannerVisible)
        XCTAssertEqual(overlay.alpha, 0, accuracy: 0.001)
    }

    @MainActor
    func testTVPlaybackNearEndDetectionAndEpisodeSwitchSafety() {
        // 片尾 5 秒内或完成度 >= 99.5% 应判定为已到片尾，禁止触发同集切线重播
        XCTAssertTrue(TVPlayback.isNearEnd(current: 3507.0, lastObserved: 3507.0, duration: 3510.0))
        XCTAssertTrue(TVPlayback.isNearEnd(current: 0.0, lastObserved: 3508.5, duration: 3510.0))
        XCTAssertTrue(TVPlayback.isNearEnd(current: 58.8, lastObserved: 58.8, duration: 60.0))

        // 片中正常位置不应误判为片尾
        XCTAssertFalse(TVPlayback.isNearEnd(current: 1200.0, lastObserved: 1200.0, duration: 3510.0))
        XCTAssertFalse(TVPlayback.isNearEnd(current: 0.0, lastObserved: 0.0, duration: 3510.0))
        XCTAssertFalse(TVPlayback.isNearEnd(current: 4.0, lastObserved: 4.0, duration: 8.0))

        // 切集前同步暂停并摘除旧视频与结束标记，避免旧集重播
        let playback = TVPlayback()
        defer { playback.stop() }
        let ep4 = Episode(id: URL(string: "https://example.test/play/173649-41-294902.html")!, name: "第4集")
        let item = AVPlayerItem(url: URL(string: "https://example.invalid/ep4.m3u8")!)
        playback.loadStreamItem(item, episode: ep4)
        playback.markCurrentItemFinished(item, episode: ep4, generation: 0, onProgress: nil)
        XCTAssertEqual(playback.endedEpisodeID, ep4.id)
        XCTAssertEqual(playback.player.rate, 0)

        playback.prepareForEpisodeSwitch(nextEpisodeName: "第5集")
        XCTAssertNil(playback.endedEpisodeID)
        XCTAssertFalse(playback.hasItem)
        XCTAssertNil(playback.player.currentItem)
        XCTAssertEqual(playback.progress, "正在打开 第5集")
    }

    func testCatalogDetailNextEpisodeHandlesDescendingOrderAndFinaleSuffix() {
        let descEpisodes = (1...8).reversed().map { n in
            Episode(
                id: URL(string: "https://example.test/play/173649-9-\(n).html")!,
                name: n == 8 ? "第8集完结" : "第\(n)集"
            )
        }
        let ascEpisodes = (1...8).map { n in
            Episode(
                id: URL(string: "https://example.test/play/173649-41-\(n).html")!,
                name: "第\(n)集"
            )
        }
        let detail = CatalogDetail(
            synopsis: "",
            tags: [],
            lines: [
                PlaybackLine(id: 0, name: "倒序线路", episodes: descEpisodes),
                PlaybackLine(id: 1, name: "正序线路", episodes: ascEpisodes)
            ]
        )

        let ep4Desc = descEpisodes.first { $0.name == "第4集" }!
        let ep5Desc = descEpisodes.first { $0.name == "第5集" }!
        let ep8Desc = descEpisodes.first { $0.name == "第8集完结" }!
        let ep8Asc = ascEpisodes.first { $0.name == "第8集" }!

        XCTAssertEqual(detail.nextEpisode(after: ep4Desc, manualLineID: 0), ep5Desc, "倒序线路也必须正向推进到第5集")
        XCTAssertNil(detail.nextEpisode(after: ep8Desc, manualLineID: 0), "倒序线路的末集（第8集完结）不应再有下一集")
        XCTAssertEqual(ep8Desc.matchingName, ep8Asc.matchingName, "第8集完结与第8集应识别为同一集以支持跨线路切线")
    }
}
