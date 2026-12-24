import AppKit
import ATPCore
import Darwin
import Foundation

/// 负责完整播放生命周期：本地与在线起播、多路画质/速度择优、HLS 去广告、跑马灯自动识别与遮罩、悬浮 HUD 自动隐藏与续播。
final class PlayerController: NSObject, MPVPlayerDelegate, NSMenuDelegate {
    private static let sliderSteps: Double = 10_000
    private static let autoLineLimit = 4
    private static let autoProbeLimit = 3
    private static let probeCollectDelay: TimeInterval = 0.85
    private static let probeFastGraceDelay: TimeInterval = 0.35
    private static let bufferSwitchDelay: TimeInterval = 10.0
    private static let hudHideDelay: TimeInterval = 2.5
    private static let nextEpisodeDelay: TimeInterval = 3.0
    private static let marqueeSampleDelays: [TimeInterval] = [0.9, 2.6, 5.5, 10.5, 18.5]
    private static let speedOptions: [Double] = [0.75, 1.0, 1.25, 1.5, 2.0]

    let view = NSView()
    private var videoView: MPVVideoView?
    let placeholderContainer = NSView()
    let placeholderLabel = NSTextField(labelWithString: "")
    let topHUD = PlayerTopHUDView()
    let bottomHUD = PlayerBottomHUDView()
    let statusPill = HUDStatusPillView()
    let hoverPill = HUDHoverPillView()

    private let backend: BackendProcess
    private let settings: PlayerSettings
    private let mpv = MPVPlayerEngine()

    private var topLeading: NSLayoutConstraint!
    private var topOffset: NSLayoutConstraint!
    private var botBottom: NSLayoutConstraint!

    // 外部回调（与 MainWindowController 通信）
    var onBackToLibrary: ((String?, String?) -> Void)?
    var onTitleChanged: ((String) -> Void)?
    var onToggleFullscreen: (() -> Void)?
    var onOpenDownload: ((String, String) -> Void)?
    var onHUDVisibilityChanged: ((Bool) -> Void)?
    var onWindowDrag: ((NSEvent) -> Void)?
    var onWindowZoom: (() -> Void)?
    var isPlayerActive: () -> Bool = { false }
    var isFullscreen: () -> Bool = { false }

    // 播放状态
    private var localEpisode: EpisodeInfo?
    private var onlineDetails: OnlineDetailsPayload?
    private var onlineLine: OnlineLinePayload?
    private var onlineIndex: Int = 0
    private var onlineSourceURL: String = ""
    private var currentURL: String = ""
    private var resumeKey: String = ""
    private var duration: Double = 0
    private var position: Double = 0
    private var positionKnown: Bool = false
    private var checkpoint: Double?
    private var savedCheckpoint: Double?
    private var loading: Bool = false
    private var playable: Bool = false
    private var seekable: Bool = false
    private var seeking: Bool = false
    private var paused: Bool = false
    private var buffering: Bool = false
    private var seekTarget: Double?
    private var seekTimer: Timer?
    private var saveTimer: Timer?
    private var nextTimer: Timer?

    // 在线多路探测与换线
    private var onlineStartAt: Double?
    private var onlinePaused: Bool = false
    private var onlineTriedLines: Set<String> = []
    private var onlineAutoSwitches: Int = 0
    private var activeResolvers: [ObjectIdentifier: (resolver: OnlineResolver, line: OnlineLinePayload, index: Int)] = [:]
    private var probeGeneration: Int = 0
    private var probeResults: [String: (line: OnlineLinePayload, index: Int, result: ProbeStreamResponse)] = [:]
    private var probeInflightStreams: Int = 0
    private var probePreferredLineID: String = ""
    private var probeCollectTimer: Timer?
    private var probeStartedAt: Date = .distantPast
    private var probeFailure: (message: String, canSwitch: Bool)?
    private var lineProbeHistory: [String: ProbeStreamResponse] = [:]
    private var lineHealth: [String: (balance: Int, bestTier: Int)] = [:]
    private var singleResolver: OnlineResolver?
    private var adFilterGeneration: Int = 0
    private var adFilterSummary: String = ""
    private var currentVariants: [QualityVariantPayload] = []
    private var currentVariantURL: String = ""
    private var currentQualitySummary: String = ""
    private var bufferSwitchTimer: Timer?

    // 跑马灯遮蔽
    private var marqueeDetection: MarqueeDetectionPayload?
    private var marqueeSummary: String = ""
    private var marqueeActionKind: String = "none"
    private var marqueeActionTopPct: Double = 0
    private var osdDims: OSDDimensions?
    private var marqueeSampleStep: Int = 0
    private var marqueeSeekChecks: Int = 0
    private var marqueeDetectTimer: Timer?
    private var marqueeGeneration: Int = 0

    // 音轨 / 字幕 / 音量 / 倍速
    private var volume: Int
    private var muted: Bool
    private var playbackSpeed: Double = 1.0
    private var tracks: [TrackInfo] = []
    private var audioID: Int?
    private var subID: Int?

    // 悬浮 HUD 与菜单状态
    private(set) var hudVisible: Bool = true
    private var openMenuCount: Int = 0
    private var hudTimer: Timer?
    private var lastPointerScreen: NSPoint?
    private var chromeHiddenAt: TimeInterval = 0
    private var cursorHidden: Bool = false

    init(backend: BackendProcess, settings: PlayerSettings) {
        self.backend = backend
        self.settings = settings
        self.volume = settings.volume
        self.muted = settings.muted
        super.init()
        mpv.delegate = self
        buildViewHierarchy()
        wireControls()
        syncVolumeUI()
        syncSettingsUI()
        syncLineUI()
        syncSkipAdsUI()

        saveTimer = Timer.scheduledTimer(withTimeInterval: 5.0, repeats: true) { [weak self] _ in
            self?.savePositionIfNeeded()
        }
    }

    deinit {
        shutdown()
    }

    // MARK: - 界面搭建

    private func buildViewHierarchy() {
        view.wantsLayer = true
        view.layer?.backgroundColor = NSColor(srgbRed: 6.0 / 255.0, green: 7.0 / 255.0, blue: 9.0 / 255.0, alpha: 1.0).cgColor

        placeholderContainer.wantsLayer = true
        placeholderContainer.layer?.backgroundColor = NSColor(srgbRed: 6.0 / 255.0, green: 7.0 / 255.0, blue: 9.0 / 255.0, alpha: 1.0).cgColor
        placeholderContainer.translatesAutoresizingMaskIntoConstraints = false

        placeholderLabel.font = NSFont.systemFont(ofSize: 15.0, weight: .medium)
        placeholderLabel.textColor = ATPTheme.textMuted
        placeholderLabel.alignment = .center
        placeholderLabel.drawsBackground = false
        placeholderLabel.translatesAutoresizingMaskIntoConstraints = false
        placeholderContainer.addSubview(placeholderLabel)

        view.addSubview(placeholderContainer)
        view.addSubview(topHUD)
        view.addSubview(statusPill)
        view.addSubview(bottomHUD)
        view.addSubview(hoverPill)

        topLeading = topHUD.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 78)
        topOffset = topHUD.topAnchor.constraint(equalTo: view.topAnchor, constant: 8)
        botBottom = bottomHUD.bottomAnchor.constraint(equalTo: view.bottomAnchor, constant: -28)
        let preferredBotWidth = bottomHUD.widthAnchor.constraint(equalToConstant: 500)
        preferredBotWidth.priority = .defaultHigh

        NSLayoutConstraint.activate([
            placeholderContainer.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            placeholderContainer.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            placeholderContainer.topAnchor.constraint(equalTo: view.topAnchor),
            placeholderContainer.bottomAnchor.constraint(equalTo: view.bottomAnchor),

            placeholderLabel.centerXAnchor.constraint(equalTo: placeholderContainer.centerXAnchor),
            placeholderLabel.centerYAnchor.constraint(equalTo: placeholderContainer.centerYAnchor),
            placeholderLabel.leadingAnchor.constraint(greaterThanOrEqualTo: placeholderContainer.leadingAnchor, constant: 32),
            placeholderLabel.trailingAnchor.constraint(lessThanOrEqualTo: placeholderContainer.trailingAnchor, constant: -32),

            topLeading, topOffset,
            topHUD.trailingAnchor.constraint(lessThanOrEqualTo: view.trailingAnchor, constant: -20),

            bottomHUD.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            preferredBotWidth,
            bottomHUD.leadingAnchor.constraint(greaterThanOrEqualTo: view.leadingAnchor, constant: 20),
            bottomHUD.trailingAnchor.constraint(lessThanOrEqualTo: view.trailingAnchor, constant: -20),
            botBottom,

            statusPill.centerXAnchor.constraint(equalTo: bottomHUD.centerXAnchor),
            statusPill.bottomAnchor.constraint(equalTo: bottomHUD.topAnchor, constant: -10),
        ])
    }

    /// 仅在真正播放时挂载 OpenGL 视频表面，退回片库后彻底销毁，归还全部显存与驱动缓存。
    @discardableResult
    private func ensureVideoView() -> MPVVideoView {
        if let existing = videoView {
            mpv.videoView = existing
            return existing
        }
        let vv = MPVVideoView(frame: view.bounds)
        vv.translatesAutoresizingMaskIntoConstraints = false
        vv.onDoubleClick = { [weak self] in self?.onToggleFullscreen?() }
        view.addSubview(vv, positioned: .below, relativeTo: placeholderContainer)
        NSLayoutConstraint.activate([
            vv.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            vv.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            vv.topAnchor.constraint(equalTo: view.topAnchor),
            vv.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        self.videoView = vv
        mpv.videoView = vv
        return vv
    }

    private func teardownVideoView() {
        mpv.videoView = nil
        if let vv = videoView {
            vv.detachMPV()
            vv.removeFromSuperview()
            videoView = nil
        }
    }

    private func wireControls() {
        topHUD.backButton.onClick = { [weak self] in self?.returnToLibrary() }
        topHUD.onDragWindow = { [weak self] ev in self?.onWindowDrag?(ev) }
        topHUD.onZoomWindow = { [weak self] in self?.onWindowZoom?() }
        topHUD.backButton.onHoverChanged = { [weak self] btn, entering in
            self?.handleButtonHover(btn, entering: entering, below: true)
        }

        bottomHUD.pauseButton.onClick = { [weak self] in self?.togglePause() }
        bottomHUD.prevButton.onClick = { [weak self] in self?.playSibling(next: false) }
        bottomHUD.nextButton.onClick = { [weak self] in self?.playSibling(next: true) }
        bottomHUD.muteButton.onClick = { [weak self] in self?.toggleMute() }
        bottomHUD.lineButton.onClick = { [weak self] in self?.showLineMenu() }
        bottomHUD.skipAdsButton.onClick = { [weak self] in self?.showSkipAdsMenu() }
        bottomHUD.settingsButton.onClick = { [weak self] in self?.showSettingsMenu() }
        bottomHUD.downloadButton.onClick = { [weak self] in self?.downloadCurrent() }
        bottomHUD.fullscreenButton.onClick = { [weak self] in self?.onToggleFullscreen?() }

        for btn in bottomHUD.allHoverButtons {
            btn.onHoverChanged = { [weak self] button, entering in
                self?.handleButtonHover(button, entering: entering, below: false)
            }
        }

        bottomHUD.seekSlider.onDragBegan = { [weak self] in
            self?.hoverPill.hide()
            self?.updateBufferSwitchTimer()
            self?.scheduleChromeHide()
        }
        bottomHUD.seekSlider.onValueChanged = { [weak self] val in
            self?.updateClockLabel(forSliderValue: val)
        }
        bottomHUD.seekSlider.onCommit = { [weak self] val in
            self?.commitSeek(sliderValue: val)
            self?.updateBufferSwitchTimer()
            self?.scheduleChromeHide()
        }

        bottomHUD.volumeSlider.onCommit = { [weak self] val in
            self?.setVolumeFromSlider(Int(val.rounded()))
        }
    }

    private func handleButtonHover(_ button: LiquidGlassButton, entering: Bool, below: Bool) {
        if entering && hudVisible && openMenuCount == 0 && !button.isHidden,
           let label = button.hoverLabel, !label.isEmpty {
            hoverPill.show(text: label, anchor: button, in: view, below: below)
        } else {
            hoverPill.hide()
        }
    }

    private func setTransientStatus(_ text: String?) {
        let trimmed = text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        statusPill.text = trimmed.isEmpty ? nil : trimmed
        statusPill.alphaValue = (hudVisible && !trimmed.isEmpty) ? 1.0 : 0.0
    }

    // MARK: - 外部入口

    func syncFullscreenLayout(_ fullscreen: Bool) {
        topLeading.constant = fullscreen ? 20 : 78
        topOffset.constant = fullscreen ? 16 : 8
        botBottom.constant = fullscreen ? -36 : -28
        bottomHUD.setFullscreen(fullscreen)
        hoverPill.hide()
        scheduleChromeHide()
    }

    func playLocalEpisode(id: Int) {
        Task { @MainActor in
            do {
                let info = try await backend.fetchEpisode(id: id)
                startLocalEpisode(info)
            } catch {
                showStatusError(error.localizedDescription)
            }
        }
    }

    func playOnline(ref: String, lineID: String, index: Int) {
        Task { @MainActor in
            do {
                let details = try await backend.fetchPlaybackTitle(ref: ref)
                guard let line = details.lines.first(where: { $0.id == lineID }),
                      index >= 0, index < line.episodes.count else {
                    showStatusError("这条线路上没有找到所选剧集。")
                    return
                }
                self.onlineDetails = details
                self.playOnlineEpisode(line: line, index: index)
            } catch {
                showStatusError(error.localizedDescription)
            }
        }
    }

    func returnToLibrary() {
        nextTimer?.invalidate()
        nextTimer = nil
        hudTimer?.invalidate()
        hudTimer = nil
        resetMarqueeState()
        osdDims = nil
        setChromeVisible(true)
        restoreCursorIfNeeded()
        cancelOnlineProbes()
        bufferSwitchTimer?.invalidate()
        bufferSwitchTimer = nil
        savePositionIfNeeded()
        singleResolver?.reset()
        mpv.releaseIdle()
        teardownVideoView()
        malloc_zone_pressure_relief(nil, 0)

        loading = false
        resetTimeline()
        placeholderLabel.stringValue = ""
        placeholderContainer.isHidden = false
        setTransientStatus(nil)
        hoverPill.hide()

        let selTitleID = onlineDetails?.title.id
        let selLineID = onlineLine?.id
        localEpisode = nil
        onlineDetails = nil
        onlineLine = nil
        onlineSourceURL = ""
        currentURL = ""
        adFilterGeneration += 1
        adFilterSummary = ""
        cleanupPlaybackCaches()
        onBackToLibrary?(selTitleID, selLineID)
    }

    func shutdown() {
        saveTimer?.invalidate()
        saveTimer = nil
        nextTimer?.invalidate()
        hudTimer?.invalidate()
        marqueeDetectTimer?.invalidate()
        bufferSwitchTimer?.invalidate()
        seekTimer?.invalidate()
        cancelOnlineProbes()
        singleResolver?.close()
        singleResolver = nil
        savePositionIfNeeded()
        restoreCursorIfNeeded()
        mpv.close()
    }

    // MARK: - 快捷键与指针事件

    func togglePause() {
        guard playable else { return }
        mpv.setPaused(!paused)
        revealChrome()
    }

    func nudge(_ seconds: Double) {
        guard playable, seekable, duration > 0 else { return }
        let target = min(max(0, position + seconds), max(0, duration - 0.5))
        seekTarget = target
        seekTimer?.invalidate()
        seekTimer = Timer.scheduledTimer(withTimeInterval: 10.0, repeats: false) { [weak self] _ in
            self?.seekTarget = nil
            self?.updateStatusLabel()
        }
        mpv.seek(to: target)
        revealChrome()
    }

    func stepVolume(_ delta: Int) {
        if muted && delta > 0 { muted = false }
        let target = max(0, min(100, volume + delta))
        volume = target
        muted = (target == 0)
        settings.volume = volume
        settings.muted = muted
        mpv.setVolume(Double(volume))
        mpv.setMute(muted)
        syncVolumeUI()
        revealChrome()
    }

    func toggleMute() {
        muted.toggle()
        if !muted && volume == 0 {
            volume = 50
            settings.volume = volume
            mpv.setVolume(Double(volume))
        }
        settings.muted = muted
        mpv.setMute(muted)
        syncVolumeUI()
        revealChrome()
    }

    func playSibling(next: Bool) {
        if let line = onlineLine {
            let idx = onlineIndex + (next ? 1 : -1)
            if idx >= 0 && idx < line.episodes.count {
                playOnlineEpisode(line: line, index: idx)
            }
        } else if let ep = localEpisode {
            let targetID = next ? ep.next : ep.previous
            if let tid = targetID {
                playLocalEpisode(id: tid)
            }
        }
    }

    func handlePointerMove(screenPoint: NSPoint) {
        guard isPlayerActive() else { return }
        let elapsed = ProcessInfo.processInfo.systemUptime - chromeHiddenAt
        let shouldReveal = shouldRevealHUDOnPointerMove(
            previousX: lastPointerScreen.map { Double($0.x) },
            previousY: lastPointerScreen.map { Double($0.y) },
            currentX: Double(screenPoint.x),
            currentY: Double(screenPoint.y),
            hudVisible: hudVisible,
            secondsSinceHidden: elapsed
        )
        if shouldReveal {
            lastPointerScreen = screenPoint
            revealChrome()
        }
    }

    func handleUserInteraction(screenPoint: NSPoint) {
        guard isPlayerActive() else { return }
        lastPointerScreen = screenPoint
        revealChrome()
    }

    // MARK: - 本地与在线起播流程

    private func startLocalEpisode(_ info: EpisodeInfo) {
        nextTimer?.invalidate()
        cancelOnlineProbes()
        bufferSwitchTimer?.invalidate()
        savePositionIfNeeded()

        localEpisode = info
        onlineDetails = nil
        onlineLine = nil
        onlineSourceURL = ""
        adFilterGeneration += 1
        adFilterSummary = ""
        currentVariants = []
        currentVariantURL = ""
        currentQualitySummary = ""
        syncSettingsUI()
        resetMarqueeState()

        let label = info.label.isEmpty ? info.name : "\(info.name) · \(info.label)"
        preparePlayerChrome(label: label, hasPrevious: info.previous != nil, hasNext: info.next != nil)
        startMedia(url: info.address, title: label, resumeKey: info.address, previousKeys: [], forcedStart: nil)
    }

    private func playOnlineEpisode(
        line: OnlineLinePayload,
        index: Int,
        sameEpisode: Bool = false,
        probeBackups: Bool = false,
        message: String = ""
    ) {
        nextTimer?.invalidate()
        cancelOnlineProbes()
        bufferSwitchTimer?.invalidate()
        singleResolver?.reset()

        if sameEpisode {
            rememberOnlinePosition()
        } else {
            onlineStartAt = nil
            onlinePaused = false
            onlineTriedLines.removeAll()
            onlineAutoSwitches = 0
        }
        savePositionIfNeeded()

        localEpisode = nil
        onlineLine = line
        onlineIndex = index
        onlineSourceURL = ""
        adFilterGeneration += 1
        adFilterSummary = ""
        currentVariants = []
        currentVariantURL = ""
        currentQualitySummary = ""
        syncSettingsUI()
        resetMarqueeState()
        mpv.stop()
        resetTimeline()

        loading = true
        let ep = line.episodes[index]
        preparePlayerChrome(label: ep.label, hasPrevious: index > 0, hasNext: index + 1 < line.episodes.count)
        placeholderLabel.stringValue = "正在加载在线剧集…"
        placeholderContainer.isHidden = false

        if settings.autoLine && (!sameEpisode || probeBackups) {
            let alts = backupEpisodes().filter { !onlineTriedLines.contains($0.line.id) }
            if !alts.isEmpty {
                let candidates = selectProbeCandidates(primary: (line, index), alternatives: alts)
                startOnlineProbes(candidates, preferredLineID: line.id)
                return
            }
        }

        onlineTriedLines.insert(line.id)
        openSingleOnlineEpisode(ep)
        if !message.isEmpty {
            setTransientStatus(message)
        }
    }

    private func preparePlayerChrome(label: String, hasPrevious: Bool, hasNext: Bool) {
        bottomHUD.downloadButton.isHidden = true
        bottomHUD.downloadButton.isEnabled = false
        topHUD.titleLabel.stringValue = label
        topHUD.titleLabel.toolTip = label
        bottomHUD.setEpisodeNavigation(hasPrevious: hasPrevious, hasNext: hasNext)

        let isOnline = (onlineLine != nil)
        bottomHUD.lineButton.isHidden = !isOnline
        bottomHUD.lineButton.isEnabled = isOnline
        syncLineUI()
        syncSkipAdsUI()
        syncSettingsUI()

        setChromeVisible(true)
        onTitleChanged?("\(label) · ATP")
        scheduleChromeHide()
    }

    private func openSingleOnlineEpisode(_ ep: OnlineEpisodePayload) {
        if singleResolver == nil {
            let r = OnlineResolver(backend: backend)
            r.onReady = { [weak self] episode, streamURL in
                self?.handleOnlineURLReady(episode: episode, address: streamURL, prefetched: nil, forcedVariantURL: "")
            }
            r.onFailed = { [weak self] msg, canSwitch in
                self?.handleFailure(msg, canSwitch: canSwitch)
            }
            singleResolver = r
        }
        setTransientStatus("正在打开 \(ep.label)…")
        singleResolver?.open(ep)
    }

    // MARK: - 多路并发测速选优

    private func selectProbeCandidates(
        primary: (line: OnlineLinePayload, index: Int),
        alternatives: [(line: OnlineLinePayload, index: Int)]
    ) -> [(line: OnlineLinePayload, index: Int)] {
        let ranked = alternatives.enumerated().sorted { a, b in
            let ha = lineHealth[a.element.line.name] ?? (0, 0)
            let hb = lineHealth[b.element.line.name] ?? (0, 0)
            let fa = ha.balance < 0 ? 1 : 0
            let fb = hb.balance < 0 ? 1 : 0
            if fa != fb { return fa < fb }
            if ha.bestTier != hb.bestTier { return ha.bestTier > hb.bestTier }
            if ha.balance != hb.balance { return ha.balance > hb.balance }
            if a.element.line.qualityHint != b.element.line.qualityHint {
                return a.element.line.qualityHint > b.element.line.qualityHint
            }
            return a.offset < b.offset
        }.map { $0.element }
        return [primary] + Array(ranked.prefix(max(0, Self.autoProbeLimit - 1)))
    }

    private func startOnlineProbes(_ choices: [(line: OnlineLinePayload, index: Int)], preferredLineID: String) {
        probeGeneration += 1
        probeResults.removeAll()
        probeInflightStreams = 0
        probePreferredLineID = preferredLineID
        probeCollectTimer?.invalidate()
        probeCollectTimer = nil
        probeStartedAt = Date()
        probeFailure = nil
        setTransientStatus("正在多路侦测清晰度与网速（\(choices.count) 路）…")

        for choice in choices {
            let resolver = OnlineResolver(backend: backend)
            let key = ObjectIdentifier(resolver)
            activeResolvers[key] = (resolver, choice.line, choice.index)
            resolver.onReady = { [weak self, weak resolver] _, address in
                guard let self, let resolver else { return }
                self.handleProbeResolved(resolver: resolver, address: address)
            }
            resolver.onFailed = { [weak self, weak resolver] msg, canSwitch in
                guard let self, let resolver else { return }
                self.handleProbeFailed(resolver: resolver, message: msg, canSwitch: canSwitch)
            }
            resolver.open(choice.line.episodes[choice.index])
        }
    }

    private func cancelOnlineProbes() {
        probeGeneration += 1
        probeCollectTimer?.invalidate()
        probeCollectTimer = nil
        probeResults.removeAll()
        probeInflightStreams = 0
        let resolvers = activeResolvers
        activeResolvers.removeAll()
        for entry in resolvers.values {
            entry.resolver.close()
        }
        if !resolvers.isEmpty {
            OnlineResolverPool.shared.clearCache()
        }
    }

    private func recordLineHealth(_ lineName: String, ok: Bool, qualityTier: Int = 0) {
        let cur = lineHealth[lineName] ?? (0, 0)
        let nextBal = ok ? min(3, cur.balance + 1) : max(-3, cur.balance - 1)
        lineHealth[lineName] = (nextBal, max(cur.bestTier, qualityTier))
        if lineHealth.count > 32, let first = lineHealth.keys.first {
            lineHealth.removeValue(forKey: first)
        }
    }

    private func handleProbeResolved(resolver: OnlineResolver, address: String) {
        let key = ObjectIdentifier(resolver)
        guard let entry = activeResolvers.removeValue(forKey: key) else { return }
        resolver.close() // 拿到地址立即销毁探测 WebView，压低峰值内存
        let gen = probeGeneration
        let line = entry.line
        let index = entry.index
        let isPreferred = (line.id == probePreferredLineID)
        let hasPending4K = activeResolvers.values.contains { $0.line.qualityHint >= 4 }
        let skipAds = settings.skipAds
        probeInflightStreams += 1

        Task { @MainActor in
            let res: ProbeStreamResponse
            do {
                res = try await backend.probeStream(
                    url: address,
                    skipAds: skipAds,
                    isPreferred: isPreferred,
                    hasPending4KHint: hasPending4K,
                    registerClean: true
                )
            } catch {
                self.onStreamProbed(generation: gen, line: line, index: index, result: nil, errorMsg: error.localizedDescription)
                return
            }
            self.onStreamProbed(generation: gen, line: line, index: index, result: res, errorMsg: res.error)
        }
    }

    private func onStreamProbed(
        generation: Int,
        line: OnlineLinePayload,
        index: Int,
        result: ProbeStreamResponse?,
        errorMsg: String
    ) {
        guard generation == probeGeneration else { return }
        probeInflightStreams = max(0, probeInflightStreams - 1)
        if let result {
            lineProbeHistory[line.id] = result
            recordLineHealth(line.name, ok: result.playable, qualityTier: result.qualityTier)
        } else {
            recordLineHealth(line.name, ok: false)
        }

        if let result, result.playable {
            probeResults[line.id] = (line, index, result)
            if !result.summary.isEmpty {
                setTransientStatus("已测得 \(line.name)（\(result.summary)），正在择优…")
            }
            let hasPending4K = activeResolvers.values.contains { $0.line.qualityHint >= 4 }
            let allDone = activeResolvers.isEmpty && probeInflightStreams == 0
            if allDone || (result.fastTopQuality && !hasPending4K) || (result.qualityTier >= 4 && result.fastTopQuality) {
                commitBestProbe()
            } else if hasPending4K && result.qualityTier >= 2 && result.ttfbMs <= 900.0 {
                if probeCollectTimer == nil {
                    probeCollectTimer = Timer.scheduledTimer(withTimeInterval: Self.probeFastGraceDelay, repeats: false) { [weak self] _ in
                        self?.commitBestProbe()
                    }
                }
            } else if probeCollectTimer == nil {
                probeCollectTimer = Timer.scheduledTimer(withTimeInterval: Self.probeCollectDelay, repeats: false) { [weak self] _ in
                    self?.commitBestProbe()
                }
            }
            return
        }

        onlineTriedLines.insert(line.id)
        if probeFailure == nil {
            probeFailure = (errorMsg.isEmpty ? "该线路流媒体不可用。" : errorMsg, true)
        }
        if activeResolvers.isEmpty && probeInflightStreams == 0 {
            if !probeResults.isEmpty {
                commitBestProbe()
            } else if let fail = probeFailure {
                handleFailure(fail.message, canSwitch: fail.canSwitch)
            }
        }
    }

    private func handleProbeFailed(resolver: OnlineResolver, message: String, canSwitch: Bool) {
        let key = ObjectIdentifier(resolver)
        guard let entry = activeResolvers.removeValue(forKey: key) else { return }
        resolver.close()
        onlineTriedLines.insert(entry.line.id)
        recordLineHealth(entry.line.name, ok: false)
        if probeFailure == nil || (canSwitch && !(probeFailure?.canSwitch ?? false)) {
            probeFailure = (message, canSwitch)
        }
        if activeResolvers.isEmpty && probeInflightStreams == 0 {
            if !probeResults.isEmpty {
                commitBestProbe()
            } else if let fail = probeFailure {
                handleFailure(fail.message, canSwitch: fail.canSwitch)
            }
        }
    }

    private func commitBestProbe() {
        guard !probeResults.isEmpty else { return }
        let candidates = Array(probeResults.values)
        guard let best = candidates.max(by: { compareProbeScores($0.result.score, $1.result.score) == .orderedAscending }) else {
            return
        }
        cancelOnlineProbes()
        onlineLine = best.line
        onlineIndex = best.index
        onlineTriedLines.insert(best.line.id)
        let ep = best.line.episodes[best.index]
        currentVariants = best.result.variants
        currentVariantURL = best.result.playURL
        currentQualitySummary = best.result.summary
        let elapsed = Date().timeIntervalSince(probeStartedAt)
        ATPLog.info("多路优选 \(best.line.name)（\(currentQualitySummary.isEmpty ? "默认画质" : currentQualitySummary)），总耗时 \(String(format: "%.2f", elapsed)) 秒")
        preparePlayerChrome(label: ep.label, hasPrevious: best.index > 0, hasNext: best.index + 1 < best.line.episodes.count)
        syncSettingsUI()
        handleOnlineURLReady(episode: ep, address: best.result.sourceURL, prefetched: best.result, forcedVariantURL: "")
    }

    private func handleOnlineURLReady(
        episode: OnlineEpisodePayload,
        address: String,
        prefetched: ProbeStreamResponse?,
        forcedVariantURL: String
    ) {
        guard let line = onlineLine, onlineIndex < line.episodes.count, line.episodes[onlineIndex] == episode else {
            return
        }
        onlineSourceURL = address
        adFilterGeneration += 1
        adFilterSummary = ""

        if let prefetched, forcedVariantURL.isEmpty {
            var playURL = prefetched.playURL
            if settings.skipAds && !prefetched.cleanPlaylistPath.isEmpty {
                playURL = backend.absoluteURL(forCleanPath: prefetched.cleanPlaylistPath)
                adFilterSummary = prefetched.adSummary
            }
            startOnlineMedia(episode: episode, playURL: playURL)
            return
        }

        let targetURL = forcedVariantURL.isEmpty ? address : forcedVariantURL
        let isRemoteHLS = targetURL.lowercased().contains(".m3u8") && !targetURL.contains("127.0.0.1")
        if isRemoteHLS {
            let gen = adFilterGeneration
            let skipAds = settings.skipAds
            setTransientStatus(skipAds ? "正在解析清晰度并过滤插播广告…" : "正在解析清晰度与播放地址…")
            Task { @MainActor in
                var playURL = targetURL
                if let probed = try? await backend.probeStream(
                    url: address,
                    skipAds: skipAds,
                    forcedVariantURL: forcedVariantURL,
                    isPreferred: true,
                    registerClean: true
                ) {
                    guard self.adFilterGeneration == gen else { return }
                    if probed.playable {
                        self.lineProbeHistory[line.id] = probed
                        self.recordLineHealth(line.name, ok: true, qualityTier: probed.qualityTier)
                        if self.currentVariants.isEmpty && !probed.variants.isEmpty {
                            self.currentVariants = probed.variants
                        }
                        self.currentVariantURL = probed.playURL
                        self.currentQualitySummary = probed.summary
                        playURL = probed.playURL
                        self.syncLineUI()
                        self.syncSettingsUI()
                    }
                    if skipAds && !probed.cleanPlaylistPath.isEmpty {
                        playURL = self.backend.absoluteURL(forCleanPath: probed.cleanPlaylistPath)
                        self.adFilterSummary = probed.adSummary
                    }
                }
                guard self.adFilterGeneration == gen else { return }
                self.startOnlineMedia(episode: episode, playURL: playURL)
            }
            return
        }
        startOnlineMedia(episode: episode, playURL: targetURL)
    }

    private func startOnlineMedia(episode: OnlineEpisodePayload, playURL: String) {
        let key = episode.progressKey.isEmpty ? episode.address : episode.progressKey
        startMedia(
            url: playURL,
            title: episode.label,
            resumeKey: key,
            previousKeys: episode.previousAddresses,
            forcedStart: onlineStartAt
        )
        onTitleChanged?("\(episode.label) · ATP")
    }

    private func startMedia(
        url: String,
        title: String,
        resumeKey: String,
        previousKeys: [String],
        forcedStart: Double?
    ) {
        currentURL = url
        self.resumeKey = resumeKey
        let canDownload = detectLinkKind(onlineSourceURL.isEmpty ? url : onlineSourceURL) != .invalid
        bottomHUD.downloadButton.isHidden = !canDownload
        bottomHUD.downloadButton.isEnabled = canDownload
        resetTimeline()
        loading = true
        placeholderLabel.stringValue = "正在缓冲视频…"
        placeholderContainer.isHidden = false
        setTransientStatus("正在打开 \(title)…")

        let loadTag = adFilterGeneration
        Task { @MainActor in
            let startPos: Double
            if let forcedStart {
                startPos = max(0, forcedStart)
            } else {
                startPos = await backend.queryResume(key: resumeKey, previousKeys: previousKeys)
            }
            guard self.adFilterGeneration == loadTag, self.currentURL == url else { return }
            self.ensureVideoView()
            self.mpv.load(url: url, start: startPos)
        }
    }

    // MARK: - MPVPlayerDelegate

    func mpvLoaded() {
        loading = false
        playable = true
        placeholderContainer.isHidden = true
        bottomHUD.pauseButton.isEnabled = true
        mpv.setVolume(Double(volume))
        mpv.setMute(muted)
        mpv.setSpeed(playbackSpeed)
        if onlineLine != nil && onlinePaused {
            mpv.setPaused(true)
        }
        marqueeDetection = nil
        marqueeSampleStep = 0
        marqueeSeekChecks = 0
        applyMarqueeShield(updateStatus: false)
        scheduleMarqueeDetection(reset: true)
        updateStatusLabel()
        updateBufferSwitchTimer()
        scheduleChromeHide()
    }

    func mpvPropertyChanged(_ name: String, value: MPVValue) {
        let wasLocating = (seekTarget != nil)
        switch name {
        case "osd-dimensions":
            if case .map(let dict) = value {
                osdDims = OSDDimensions(
                    w: dict["w"]?.doubleValue ?? 0,
                    h: dict["h"]?.doubleValue ?? 0,
                    ml: dict["ml"]?.doubleValue ?? 0,
                    mr: dict["mr"]?.doubleValue ?? 0,
                    mt: dict["mt"]?.doubleValue ?? 0,
                    mb: dict["mb"]?.doubleValue ?? 0
                )
                if marqueeActionKind == "mask" {
                    applyMarqueeShield(updateStatus: false)
                }
            }
            return
        case "volume":
            if let v = value.doubleValue {
                volume = max(0, min(100, Int(v.rounded())))
                syncVolumeUI()
            }
            return
        case "mute":
            if let m = value.boolValue {
                muted = m
                syncVolumeUI()
            }
            return
            case "speed":
            if let s = value.doubleValue, s > 0 {
                playbackSpeed = s
                syncSettingsUI()
            }
            return
        case "track-list":
            if case .array(let items) = value {
                tracks = items.compactMap { item in
                    guard case .map(let d) = item,
                          let id = d["id"]?.intValue,
                          let type = d["type"]?.stringValue else { return nil }
                    return TrackInfo(
                        id: id,
                        type: type,
                        title: d["title"]?.stringValue ?? "",
                        lang: d["lang"]?.stringValue ?? "",
                        selected: d["selected"]?.boolValue ?? false
                    )
                }
                syncSettingsUI()
            }
            return
        case "aid":
            audioID = value.intValue
            syncSettingsUI()
            return
        case "sid":
            subID = value.intValue
            syncSettingsUI()
            return
        case "duration":
            duration = max(0, value.doubleValue ?? 0)
            updateSliderAndClock()
        case "time-pos":
            if let pos = value.doubleValue, pos.isFinite {
                position = max(0, pos)
                positionKnown = true
                if !seeking && seekTarget == nil {
                    checkpoint = position
                }
                updateSliderAndClock()
            }
        case "seekable":
            seekable = value.boolValue ?? false
            bottomHUD.seekSlider.isEnabled = playable && seekable && duration > 0
        case "seeking":
            let nowSeeking = value.boolValue ?? false
            seeking = nowSeeking
            if !nowSeeking && seekTarget != nil {
                seekTarget = nil
                seekTimer?.invalidate()
            }
            updateStatusLabel()
        case "pause":
            paused = value.boolValue ?? false
            bottomHUD.setPaused(paused)
            updateStatusLabel()
            scheduleChromeHide()
        case "paused-for-cache":
            buffering = value.boolValue ?? false
            updateStatusLabel()
        default:
            break
        }

        if wasLocating && seekTarget == nil {
            if playable && (settings.marqueeMode == "auto" || settings.marqueeMode == "auto_crop")
                && !(marqueeDetection?.detected ?? false) && marqueeSeekChecks < 3 {
                marqueeSeekChecks += 1
                marqueeDetectTimer?.invalidate()
                marqueeDetectTimer = Timer.scheduledTimer(withTimeInterval: 0.75, repeats: false) { [weak self] _ in
                    self?.runMarqueeSample()
                }
            }
        }
        if name == "paused-for-cache" || name == "pause" || name == "seeking" || (wasLocating && seekTarget == nil) {
            updateBufferSwitchTimer()
        }
    }

    func mpvEnded() {
        bufferSwitchTimer?.invalidate()
        guard playable else { return }
        let finishedDuration = duration
        playable = false
        loading = false
        bottomHUD.pauseButton.isEnabled = false
        bottomHUD.seekSlider.isEnabled = false

        if let ep = localEpisode, finishedDuration > 0 {
            Task { await backend.reportEpisodeProgress(episodeID: ep.id, seconds: finishedDuration, duration: finishedDuration) }
        } else if let details = onlineDetails, let line = onlineLine, onlineIndex < line.episodes.count, finishedDuration > 0 {
            let item = line.episodes[onlineIndex]
            let key = item.progressKey.isEmpty ? item.address : item.progressKey
            Task {
                await backend.saveResume(key: key, seconds: 0)
                await backend.reportOnlineHistory(
                    workID: details.title.id,
                    name: details.title.name,
                    poster: details.title.poster,
                    lineID: line.id,
                    episodeLabel: item.episode,
                    progressKey: key,
                    seconds: finishedDuration,
                    duration: finishedDuration
                )
            }
        }
        scheduleChromeHide()
        if !bottomHUD.nextButton.isHidden && bottomHUD.nextButton.isEnabled {
            setTransientStatus("即将播放下一集…")
            placeholderLabel.stringValue = "即将播放下一集…"
            placeholderContainer.isHidden = false
            nextTimer?.invalidate()
            nextTimer = Timer.scheduledTimer(withTimeInterval: Self.nextEpisodeDelay, repeats: false) { [weak self] _ in
                guard let self, self.isPlayerActive() else { return }
                self.playSibling(next: true)
            }
        } else {
            setTransientStatus("播放完毕")
        }
    }

    func mpvFailed(_ message: String, canSwitch: Bool) {
        handleFailure(message, canSwitch: canSwitch)
    }

    func mpvSeekFailed(_ message: String) {
        seekTarget = nil
        seekTimer?.invalidate()
        setTransientStatus(message)
        updateBufferSwitchTimer()
    }

    private func handleFailure(_ message: String, canSwitch: Bool) {
        bufferSwitchTimer?.invalidate()
        var finalMessage = message
        if let line = onlineLine {
            rememberOnlinePosition()
            let backups = backupEpisodes()
            if canSwitch && settings.autoLine && onlineAutoSwitches < Self.autoLineLimit {
                let untried = backups.filter { !onlineTriedLines.contains($0.line.id) }
                if !untried.isEmpty {
                    let ranked = selectProbeCandidates(primary: untried[0], alternatives: Array(untried.dropFirst()))
                    let nextChoice = ranked[0]
                    onlineAutoSwitches += 1
                    playOnlineEpisode(
                        line: nextChoice.line,
                        index: nextChoice.index,
                        sameEpisode: true,
                        probeBackups: true,
                        message: "\(line.name)播放失败，正在尝试 \(nextChoice.line.name)…"
                    )
                    return
                }
            }
            if canSwitch && !backups.isEmpty {
                finalMessage += " 可在控制条「线路」手动切换。"
            }
        }
        loading = false
        playable = false
        bottomHUD.pauseButton.isEnabled = false
        bottomHUD.seekSlider.isEnabled = false
        placeholderLabel.stringValue = finalMessage
        placeholderContainer.isHidden = false
        setTransientStatus(finalMessage)
        setChromeVisible(true)
    }

    // MARK: - 顶部跑马灯自动检测与 GPU 零拷贝屏蔽

    private func resetMarqueeState() {
        marqueeGeneration += 1
        marqueeDetectTimer?.invalidate()
        marqueeDetectTimer = nil
        marqueeDetection = nil
        marqueeSummary = ""
        marqueeActionKind = "none"
        marqueeActionTopPct = 0
        marqueeSampleStep = 0
        marqueeSeekChecks = 0
        mpv.setVideoCrop("")
        mpv.setOSDOverlay(MarqueeOverlayPayload(name: "osd-overlay", id: 91, format: "none", data: "", resX: nil, resY: nil))
        syncSkipAdsUI()
    }

    private func applyMarqueeShield(updateStatus: Bool) {
        let gen = marqueeGeneration
        let mode = settings.marqueeMode
        let det = marqueeDetection
        let dims = osdDims
        Task { @MainActor in
            guard let action = try? await backend.computeMarqueeAction(mode: mode, detection: det, osdDims: dims) else {
                return
            }
            guard self.marqueeGeneration == gen else { return }
            self.commitMarqueeAction(action, updateStatus: updateStatus)
        }
    }

    private func commitMarqueeAction(_ action: MarqueeActionPayload, updateStatus: Bool) {
        marqueeActionKind = action.actionKind
        marqueeActionTopPct = action.topPct
        marqueeSummary = action.summary
        if action.actionKind == "crop" {
            mpv.setOSDOverlay(action.clearOverlay)
            mpv.setVideoCrop(action.videoCrop)
        } else if action.actionKind == "mask" {
            mpv.setVideoCrop("")
            if let overlay = action.overlay {
                mpv.setOSDOverlay(overlay)
            }
        } else {
            mpv.setVideoCrop("")
            mpv.setOSDOverlay(action.clearOverlay)
        }
        syncSkipAdsUI()
        if updateStatus && playable && !seeking {
            updateStatusLabel()
        }
    }

    private func scheduleMarqueeDetection(reset: Bool) {
        let mode = settings.marqueeMode
        guard playable, (mode == "auto" || mode == "auto_crop"), !(marqueeDetection?.detected ?? false) else {
            return
        }
        if reset {
            marqueeSampleStep = 0
            marqueeDetectTimer?.invalidate()
            marqueeDetectTimer = Timer.scheduledTimer(withTimeInterval: Self.marqueeSampleDelays[0], repeats: false) { [weak self] _ in
                self?.runMarqueeSample()
            }
            return
        }
        if marqueeSampleStep < Self.marqueeSampleDelays.count {
            let prev = marqueeSampleStep > 0 ? Self.marqueeSampleDelays[marqueeSampleStep - 1] : 0
            let delta = max(0.6, Self.marqueeSampleDelays[marqueeSampleStep] - prev)
            marqueeDetectTimer?.invalidate()
            marqueeDetectTimer = Timer.scheduledTimer(withTimeInterval: delta, repeats: false) { [weak self] _ in
                self?.runMarqueeSample()
            }
        }
    }

    private func recheckMarqueeNow() {
        guard playable else { return }
        marqueeDetectTimer?.invalidate()
        marqueeDetection = nil
        marqueeSampleStep = 0
        marqueeSummary = ""
        marqueeActionKind = "none"
        marqueeActionTopPct = 0
        mpv.setVideoCrop("")
        mpv.setOSDOverlay(MarqueeOverlayPayload(name: "osd-overlay", id: 91, format: "none", data: "", resX: nil, resY: nil))
        syncSkipAdsUI()
        marqueeDetectTimer = Timer.scheduledTimer(withTimeInterval: 0.18, repeats: false) { [weak self] _ in
            self?.runMarqueeSample()
        }
    }

    private func runMarqueeSample() {
        let mode = settings.marqueeMode
        guard isPlayerActive(), playable, (mode == "auto" || mode == "auto_crop") else { return }
        if buffering || seeking || osdDims == nil {
            if marqueeSampleStep < Self.marqueeSampleDelays.count {
                marqueeDetectTimer = Timer.scheduledTimer(withTimeInterval: 1.0, repeats: false) { [weak self] _ in
                    self?.runMarqueeSample()
                }
            }
            return
        }
        let gen = marqueeGeneration
        let dims = osdDims
        guard let vv = videoView else { return }
        vv.captureVideoFrame(osdDims: dims) { [weak self] frame in
            guard let self, self.marqueeGeneration == gen else { return }
            guard let frame else {
                self.marqueeSampleStep += 1
                self.scheduleMarqueeDetection(reset: false)
                return
            }
            Task { @MainActor in
                guard let resp = try? await self.backend.detectMarquee(
                    rgbData: frame.data,
                    width: frame.width,
                    height: frame.height,
                    stride: frame.stride,
                    mode: mode,
                    osdDims: dims
                ) else {
                    self.marqueeSampleStep += 1
                    self.scheduleMarqueeDetection(reset: false)
                    return
                }
                guard self.marqueeGeneration == gen else { return }
                if resp.detection.detected {
                    self.marqueeDetection = resp.detection
                    self.marqueeDetectTimer?.invalidate()
                    self.commitMarqueeAction(resp.action, updateStatus: true)
                } else {
                    self.marqueeSampleStep += 1
                    self.scheduleMarqueeDetection(reset: false)
                }
            }
        }
    }

    // MARK: - 缓冲换线 & 进度保存

    private func shouldSwitchAfterBuffering() -> Bool {
        onlineLine != nil && settings.autoLine && onlineAutoSwitches < Self.autoLineLimit
            && playable && buffering && !paused && !seeking && seekTarget == nil && !bottomHUD.seekSlider.isDragging
    }

    private func updateBufferSwitchTimer() {
        let hasUntried = backupEpisodes().contains { !onlineTriedLines.contains($0.line.id) }
        if shouldSwitchAfterBuffering() && hasUntried {
            if bufferSwitchTimer == nil {
                bufferSwitchTimer = Timer.scheduledTimer(withTimeInterval: Self.bufferSwitchDelay, repeats: false) { [weak self] _ in
                    guard let self, self.shouldSwitchAfterBuffering() else { return }
                    self.handleFailure("视频持续缓冲。", canSwitch: true)
                }
            }
        } else {
            bufferSwitchTimer?.invalidate()
            bufferSwitchTimer = nil
        }
    }

    private func rememberOnlinePosition() {
        if let cp = checkpoint { onlineStartAt = cp }
        if playable { onlinePaused = paused }
    }

    private func backupEpisodes() -> [(line: OnlineLinePayload, index: Int)] {
        guard let details = onlineDetails, let currentLine = onlineLine else {
            return []
        }
        return matchBackupEpisodes(details: details, currentLine: currentLine, currentIndex: onlineIndex)
    }

    private func savePositionIfNeeded() {
        guard let cp = checkpoint, cp != savedCheckpoint, !resumeKey.isEmpty else { return }
        savedCheckpoint = cp
        let key = resumeKey
        let dur = duration > 0 ? duration : nil
        let localEp = localEpisode
        let details = onlineDetails
        let line = onlineLine
        let idx = onlineIndex

        Task {
            await backend.saveResume(key: key, seconds: cp)
            if let ep = localEp {
                await backend.reportEpisodeProgress(episodeID: ep.id, seconds: cp, duration: dur)
            } else if let details, let line, idx >= 0, idx < line.episodes.count {
                let item = line.episodes[idx]
                await backend.reportOnlineHistory(
                    workID: details.title.id,
                    name: details.title.name,
                    poster: details.title.poster,
                    lineID: line.id,
                    episodeLabel: item.episode,
                    progressKey: key,
                    seconds: cp,
                    duration: dur
                )
            }
        }
    }

    private func cleanupPlaybackCaches() {
        OnlineResolverPool.shared.clearCache()
        probeResults.removeAll()
        lineProbeHistory.removeAll()
        currentVariants = []
        currentVariantURL = ""
        currentQualitySummary = ""
        syncSettingsUI()
        Task { await backend.clearCleanPlaylists() }
    }

    // MARK: - HUD 自动隐藏与状态同步

    private func isPointerOverHUD() -> Bool {
        guard hudVisible, let win = view.window else { return false }
        let screenPt = NSEvent.mouseLocation
        let winPt = win.convertPoint(fromScreen: screenPt)
        for panel in [topHUD, bottomHUD] where !panel.isHidden && panel.alphaValue > 0.05 {
            let localPt = panel.convert(winPt, from: nil)
            if panel.bounds.contains(localPt) {
                return true
            }
        }
        return false
    }

    private func currentHUDState() -> HUDAutoHideState {
        HUDAutoHideState(
            inPlayer: isPlayerActive(),
            playable: playable,
            paused: paused,
            sliderDragging: bottomHUD.seekSlider.isDragging,
            menuOpen: openMenuCount > 0,
            pointerOverHUD: isPointerOverHUD()
        )
    }

    private func scheduleChromeHide() {
        hudTimer?.invalidate()
        hudTimer = nil
        if currentHUDState().shouldScheduleTimer {
            hudTimer = Timer.scheduledTimer(withTimeInterval: Self.hudHideDelay, repeats: false) { [weak self] _ in
                guard let self, self.currentHUDState().canHideNow else { return }
                self.setChromeVisible(false)
            }
        } else {
            setChromeVisible(true)
        }
    }

    func revealChrome() {
        guard isPlayerActive() else { return }
        setChromeVisible(true)
        scheduleChromeHide()
    }

    private func setChromeVisible(_ visible: Bool) {
        if hudVisible == visible { return }
        hudVisible = visible
        if visible {
            topHUD.isHidden = false
            bottomHUD.isHidden = false
            if statusPill.hasText { statusPill.isHidden = false }
            restoreCursorIfNeeded()
        } else {
            hoverPill.hide()
            chromeHiddenAt = ProcessInfo.processInfo.systemUptime
            lastPointerScreen = NSEvent.mouseLocation
            hideCursorIfNeeded()
        }
        NSAnimationContext.runAnimationGroup({ ctx in
            ctx.duration = 0.18
            topHUD.animator().alphaValue = visible ? 1.0 : 0.0
            bottomHUD.animator().alphaValue = visible ? 1.0 : 0.0
            if statusPill.hasText {
                statusPill.animator().alphaValue = visible ? 1.0 : 0.0
            }
        }, completionHandler: { [weak self] in
            guard let self, !self.hudVisible else { return }
            self.topHUD.isHidden = true
            self.bottomHUD.isHidden = true
            self.statusPill.isHidden = true
        })
        onHUDVisibilityChanged?(visible)
    }

    private func hideCursorIfNeeded() {
        guard !cursorHidden, canHideCursorNow() else { return }
        // 用系统原生的“移动即恢复”隐藏机制：不依赖引用计数，指针一旦移动会由 WindowServer 自动恢复显示。
        NSCursor.setHiddenUntilMouseMoves(true)
        cursorHidden = true
    }

    func restoreCursorIfNeeded() {
        guard cursorHidden else { return }
        NSCursor.setHiddenUntilMouseMoves(false)
        cursorHidden = false
    }

    private func canHideCursorNow() -> Bool {
        guard let win = view.window else { return false }
        let screenPt = NSEvent.mouseLocation
        let winPt = win.convertPoint(fromScreen: screenPt)
        let localPt = view.convert(winPt, from: nil)
        // 窗口模式下略微内缩，避免指针停在边框缩放热区时被隐藏。
        let hitBounds = isFullscreen() ? view.bounds : view.bounds.insetBy(dx: 4, dy: 4)
        let topmostWindowNumber = NSWindow.windowNumber(at: screenPt, belowWindowWithWindowNumber: 0)
        return canHideCursor(
            inPlayer: isPlayerActive(),
            appActive: NSApp.isActive,
            windowKey: win.isKeyWindow,
            windowVisible: win.isVisible,
            windowMiniaturized: win.isMiniaturized,
            windowOnActiveSpace: win.isOnActiveSpace,
            windowNumber: win.windowNumber,
            topmostWindowNumberAtPointer: topmostWindowNumber,
            pointerInsidePlayer: hitBounds.contains(localPt)
        )
    }

    // MARK: - 控件 UI 刷新与菜单

    private func resetTimeline() {
        duration = 0
        position = 0
        positionKnown = false
        checkpoint = nil
        savedCheckpoint = nil
        playable = false
        seekable = false
        seeking = false
        paused = false
        buffering = false
        seekTarget = nil
        seekTimer?.invalidate()
        tracks = []
        audioID = nil
        subID = nil
        bottomHUD.setPaused(false)
        bottomHUD.pauseButton.isEnabled = false
        bottomHUD.seekSlider.isEnabled = false
        bottomHUD.seekSlider.value = 0
        bottomHUD.setClock(elapsed: "00:00", total: "--:--")
        syncSettingsUI()
    }

    private func updateSliderAndClock() {
        bottomHUD.seekSlider.isEnabled = playable && seekable && duration > 0
        if !bottomHUD.seekSlider.isDragging && duration > 0 {
            let ratio = max(0, min(1, position / duration))
            bottomHUD.seekSlider.value = ratio * Self.sliderSteps
        }
        if !bottomHUD.seekSlider.isDragging {
            let totalText = duration > 0 ? formatClock(duration) : "--:--"
            bottomHUD.setClock(elapsed: formatClock(position), total: totalText)
        }
    }

    private func updateClockLabel(forSliderValue sliderVal: Double) {
        guard duration > 0 else { return }
        let sec = (sliderVal / Self.sliderSteps) * duration
        bottomHUD.setClock(elapsed: formatClock(sec), total: formatClock(duration))
    }

    private func commitSeek(sliderValue: Double) {
        guard playable, seekable, duration > 0 else { return }
        let target = max(0, min(duration - 0.5, (sliderValue / Self.sliderSteps) * duration))
        seekTarget = target
        seekTimer?.invalidate()
        seekTimer = Timer.scheduledTimer(withTimeInterval: 10.0, repeats: false) { [weak self] _ in
            self?.seekTarget = nil
            self?.updateStatusLabel()
        }
        mpv.seek(to: target)
    }

    private func updateStatusLabel() {
        guard playable else { return }
        if seekTarget != nil || seeking {
            setTransientStatus("正在定位…")
        } else if buffering {
            setTransientStatus("正在缓冲…")
        } else {
            setTransientStatus(nil)
        }
    }

    private func showStatusError(_ msg: String) {
        placeholderLabel.stringValue = msg
        placeholderContainer.isHidden = false
        setTransientStatus(msg)
    }

    private func setVolumeFromSlider(_ val: Int) {
        volume = max(0, min(100, val))
        muted = (volume == 0)
        settings.volume = volume
        settings.muted = muted
        mpv.setVolume(Double(volume))
        mpv.setMute(muted)
        syncVolumeUI()
    }

    private func syncVolumeUI() {
        bottomHUD.setVolume(volume, muted: muted)
        if !bottomHUD.volumeSlider.isDragging {
            bottomHUD.volumeSlider.value = Double(muted ? 0 : volume)
        }
        bottomHUD.volumeSlider.toolTip = muted ? "已静音 (M)" : "音量 \(volume)% (↑/↓)"
    }

    private func formattedSpeed(_ rate: Double) -> String {
        let formatted = String(format: "%.2f", rate)
            .replacingOccurrences(of: "0+$", with: "", options: .regularExpression)
            .replacingOccurrences(of: "\\.$", with: "", options: .regularExpression)
        return "\(formatted)x"
    }

    private func syncLineUI() {
        guard let line = onlineLine else {
            bottomHUD.lineButton.isHidden = true
            return
        }
        let probed = lineProbeHistory[line.id]
        let qBadge = (probed?.playable == true && !(probed?.qualityLabel.isEmpty ?? true)) ? " · \(probed!.qualityLabel)" : ""
        let autoText = settings.autoLine ? " · 自动选线开" : ""
        bottomHUD.lineButton.hoverLabel = "线路 · \(line.name)\(qBadge)\(autoText)"
        bottomHUD.lineButton.isActiveHighlight = settings.autoLine
        bottomHUD.lineButton.isHidden = false
    }

    private func syncSkipAdsUI() {
        let hlsOn = (onlineLine != nil) && settings.skipAds
        let mode = settings.marqueeMode
        let active = (marqueeActionKind != "none" || hlsOn || mode != "off")
        bottomHUD.skipAdsButton.symbolName = active ? "shield.lefthalf.filled" : "shield"
        bottomHUD.skipAdsButton.isActiveHighlight = active
        if marqueeActionKind == "mask" {
            bottomHUD.skipAdsButton.hoverLabel = "去广告 · 已遮罩跑马灯"
        } else if marqueeActionKind == "crop" {
            bottomHUD.skipAdsButton.hoverLabel = "去广告 · 已裁黑边"
        } else if active {
            bottomHUD.skipAdsButton.hoverLabel = "去广告 · 已开启"
        } else {
            bottomHUD.skipAdsButton.hoverLabel = "去广告 · 已关闭"
        }
    }

    private func syncSettingsUI() {
        let subs = tracks.filter { $0.type == "sub" }
        let subOn = !subs.isEmpty && (subID ?? 0) > 0
        let speedChanged = abs(playbackSpeed - 1.0) > 0.01
        let nonDefaultQuality = currentVariants.count > 1 && currentVariantURL != currentVariants[0].url
        bottomHUD.settingsButton.isActiveHighlight = speedChanged || subOn || nonDefaultQuality

        var notes: [String] = []
        if speedChanged { notes.append(formattedSpeed(playbackSpeed)) }
        if currentVariants.count > 1, let active = currentVariants.first(where: { $0.url == currentVariantURL }) {
            notes.append(active.label)
        }
        if subOn { notes.append("字幕开") }
        bottomHUD.settingsButton.hoverLabel = notes.isEmpty ? "播放设置" : "播放设置 · \(notes.joined(separator: " · "))"
    }

    private func toggleAutoLine() {
        let next = !settings.autoLine
        settings.autoLine = next
        syncLineUI()
        if !next && !activeResolvers.isEmpty, let line = onlineLine {
            playOnlineEpisode(line: line, index: onlineIndex, sameEpisode: true)
        }
        updateBufferSwitchTimer()
    }

    private func downloadCurrent() {
        let target = onlineSourceURL.isEmpty ? currentURL : onlineSourceURL
        guard detectLinkKind(target) != .invalid else { return }
        onOpenDownload?(target, topHUD.titleLabel.stringValue)
    }

    // MARK: - 原生深色弹出菜单

    private func presentMenu(_ menu: NSMenu, from button: NSView) {
        hoverPill.hide()
        menu.delegate = self
        menu.appearance = NSAppearance(named: .darkAqua)
        menu.popUp(positioning: nil, at: NSPoint(x: 0, y: button.bounds.height + 6), in: button)
    }

    func menuWillOpen(_ menu: NSMenu) {
        hoverPill.hide()
        openMenuCount += 1
        scheduleChromeHide()
    }

    func menuDidClose(_ menu: NSMenu) {
        openMenuCount = max(0, openMenuCount - 1)
        scheduleChromeHide()
    }

    private func showLineMenu() {
        let menu = NSMenu()
        let curInfo = onlineLine.flatMap { lineProbeHistory[$0.id] }
        let curNote = (curInfo?.playable == true && !(curInfo?.summary.isEmpty ?? true)) ? "（\(curInfo!.summary)）" : ""
        menu.addItem(makeActionItem("重试当前线路\(curNote)") { [weak self] in
            guard let self, let line = self.onlineLine else { return }
            self.playOnlineEpisode(line: line, index: self.onlineIndex, sameEpisode: true)
        })
        menu.addItem(.separator())
        let backups = backupEpisodes()
        if backups.isEmpty {
            let empty = NSMenuItem(title: "本集暂无备用线路", action: nil, keyEquivalent: "")
            empty.isEnabled = false
            menu.addItem(empty)
        } else {
            for (line, index) in backups {
                let label: String
                if let probed = lineProbeHistory[line.id] {
                    if probed.playable {
                        label = probed.summary.isEmpty ? line.name : "\(line.name) · \(probed.summary)"
                    } else {
                        label = "\(line.name) · 不可用"
                    }
                } else {
                    label = line.name
                }
                menu.addItem(makeActionItem(label) { [weak self] in
                    self?.playOnlineEpisode(line: line, index: index, sameEpisode: true, message: "正在切换到 \(line.name)…")
                })
            }
        }
        menu.addItem(.separator())
        let autoItem = makeActionItem("自动选线（多路测速择优）") { [weak self] in
            self?.toggleAutoLine()
        }
        autoItem.state = settings.autoLine ? .on : .off
        autoItem.isEnabled = !backups.isEmpty
        menu.addItem(autoItem)
        presentMenu(menu, from: bottomHUD.lineButton)
    }

    private func showSkipAdsMenu() {
        let menu = NSMenu()
        if onlineLine != nil {
            let item = makeActionItem("过滤插播广告片段") { [weak self] in
                guard let self else { return }
                self.settings.skipAds.toggle()
                self.syncSkipAdsUI()
                if let line = self.onlineLine, !self.onlineSourceURL.isEmpty, self.onlineIndex < line.episodes.count {
                    self.rememberOnlinePosition()
                    let forced = self.currentVariants.count > 1 ? self.currentVariantURL : ""
                    self.handleOnlineURLReady(
                        episode: line.episodes[self.onlineIndex],
                        address: self.onlineSourceURL,
                        prefetched: nil,
                        forcedVariantURL: forced
                    )
                }
            }
            item.state = settings.skipAds ? .on : .off
            menu.addItem(item)
            menu.addItem(.separator())
        }
        let header = NSMenuItem(title: "顶部黑边跑马灯屏蔽（GPU 零开销）", action: nil, keyEquivalent: "")
        header.isEnabled = false
        menu.addItem(header)
        let curMode = settings.marqueeMode
        for desc in MarqueeModes.all {
            var title = desc.title
            if desc.id == curMode, (desc.id == "auto" || desc.id == "auto_crop"),
               let det = marqueeDetection, det.detected {
                title += "（已检出 \(Int((det.topPct * 100).rounded()))%）"
            }
            let item = makeActionItem(title) { [weak self] in
                guard let self else { return }
                self.settings.marqueeMode = desc.id
                self.marqueeDetectTimer?.invalidate()
                self.applyMarqueeShield(updateStatus: true)
                if (desc.id == "auto" || desc.id == "auto_crop") && self.playable && !(self.marqueeDetection?.detected ?? false) {
                    self.recheckMarqueeNow()
                }
            }
            item.state = (desc.id == curMode) ? .on : .off
            menu.addItem(item)
        }
        if playable && (curMode == "auto" || curMode == "auto_crop") {
            menu.addItem(.separator())
            menu.addItem(makeActionItem("立即重新检测当前画面") { [weak self] in
                self?.recheckMarqueeNow()
            })
        }
        presentMenu(menu, from: bottomHUD.skipAdsButton)
    }

    private func showSettingsMenu() {
        let menu = NSMenu()

        // 倍速
        let speedItem = NSMenuItem(title: "倍速（\(formattedSpeed(playbackSpeed))）", action: nil, keyEquivalent: "")
        let speedMenu = NSMenu()
        for rate in Self.speedOptions {
            let item = makeActionItem(formattedSpeed(rate)) { [weak self] in
                guard let self else { return }
                self.playbackSpeed = rate
                self.mpv.setSpeed(rate)
                self.syncSettingsUI()
            }
            item.state = abs(playbackSpeed - rate) < 0.01 ? .on : .off
            speedMenu.addItem(item)
        }
        speedItem.submenu = speedMenu
        menu.addItem(speedItem)

        // 画质（多清晰度时显示）
        if currentVariants.count > 1 {
            let active = currentVariants.first(where: { $0.url == currentVariantURL }) ?? currentVariants[0]
            let qItem = NSMenuItem(title: "画质（\(active.label)）", action: nil, keyEquivalent: "")
            let qMenu = NSMenu()
            for v in currentVariants {
                let res = (v.width > 0 && v.height > 0) ? " (\(v.width)×\(v.height))" : ""
                let item = makeActionItem("\(v.label)\(res)") { [weak self] in
                    guard let self, let line = self.onlineLine, !self.onlineSourceURL.isEmpty,
                          self.onlineIndex < line.episodes.count, v.url != self.currentVariantURL else { return }
                    self.rememberOnlinePosition()
                    self.currentVariantURL = v.url
                    self.syncSettingsUI()
                    self.handleOnlineURLReady(
                        episode: line.episodes[self.onlineIndex],
                        address: self.onlineSourceURL,
                        prefetched: nil,
                        forcedVariantURL: v.url
                    )
                }
                item.state = (v.url == currentVariantURL) ? .on : .off
                qMenu.addItem(item)
            }
            qItem.submenu = qMenu
            menu.addItem(qItem)
        }

        // 音轨
        let audioTracks = tracks.filter { $0.type == "audio" }
        let audioItem = NSMenuItem(title: audioTracks.count > 1 ? "音轨" : "音轨（默认）", action: nil, keyEquivalent: "")
        if audioTracks.count > 1 {
            let audioMenu = NSMenu()
            for t in audioTracks {
                let item = makeActionItem(t.displayLabel(fallbackPrefix: "音轨")) { [weak self] in
                    self?.mpv.setAudioTrack(t.id)
                }
                item.state = (t.selected || t.id == audioID) ? .on : .off
                audioMenu.addItem(item)
            }
            audioItem.submenu = audioMenu
        } else {
            audioItem.isEnabled = false
        }
        menu.addItem(audioItem)

        // 字幕
        let subTracks = tracks.filter { $0.type == "sub" }
        let subItem = NSMenuItem(title: subTracks.isEmpty ? "字幕（无内封）" : "字幕", action: nil, keyEquivalent: "")
        if !subTracks.isEmpty {
            let subMenu = NSMenu()
            let off = (subID ?? 0) <= 0
            let closeItem = makeActionItem("关闭字幕") { [weak self] in
                self?.mpv.setSubtitleTrack(nil)
            }
            closeItem.state = off ? .on : .off
            subMenu.addItem(closeItem)
            subMenu.addItem(.separator())
            for t in subTracks {
                let item = makeActionItem(t.displayLabel(fallbackPrefix: "字幕")) { [weak self] in
                    self?.mpv.setSubtitleTrack(t.id)
                }
                item.state = (!off && (t.selected || t.id == subID)) ? .on : .off
                subMenu.addItem(item)
            }
            subItem.submenu = subMenu
        } else {
            subItem.isEnabled = false
        }
        menu.addItem(subItem)

        menu.addItem(.separator())

        // 快捷键说明
        let shortcutsItem = NSMenuItem(title: "播放快捷键", action: nil, keyEquivalent: "")
        let shortcutsMenu = NSMenu()
        let lines = [
            "空格：暂停 / 继续",
            "← / →：快退 / 快进 10 秒",
            "↑ / ↓：音量 +5% / -5%",
            "M：静音开关",
            "⌃← / ⌃→：上一集 / 下一集",
            "双击画面 / ⌃⌘F / F11：全屏开关",
            "Esc：退出全屏或返回片库",
        ]
        for line in lines {
            let item = NSMenuItem(title: line, action: nil, keyEquivalent: "")
            item.isEnabled = false
            shortcutsMenu.addItem(item)
        }
        shortcutsItem.submenu = shortcutsMenu
        menu.addItem(shortcutsItem)

        presentMenu(menu, from: bottomHUD.settingsButton)
    }

    private func makeActionItem(_ title: String, handler: @escaping () -> Void) -> NSMenuItem {
        let box = MenuActionBox(handler)
        let item = NSMenuItem(title: title, action: #selector(MenuActionBox.invoke), keyEquivalent: "")
        item.target = box
        item.representedObject = box
        return item
    }
}

private final class MenuActionBox: NSObject {
    let handler: () -> Void
    init(_ handler: @escaping () -> Void) { self.handler = handler }
    @objc func invoke() { handler() }
}
