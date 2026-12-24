import AVFoundation
import AVKit
import OSLog
import SwiftUI

/// tvOS 播放通用偏好（在线与本地播放共享）。
@MainActor
final class TVPlaybackPreferences: ObservableObject {
    static let shared = TVPlaybackPreferences()

    private let defaults: UserDefaults
    private let autoPlayNextKey: String

    @Published var autoPlayNextEpisode: Bool {
        didSet { defaults.set(autoPlayNextEpisode, forKey: autoPlayNextKey) }
    }

    init(
        defaults: UserDefaults = .standard,
        autoPlayNextKey: String = "atp.tv.playback.autoPlayNextEpisode"
    ) {
        self.defaults = defaults
        self.autoPlayNextKey = autoPlayNextKey
        if defaults.object(forKey: autoPlayNextKey) == nil {
            self.autoPlayNextEpisode = true
        } else {
            self.autoPlayNextEpisode = defaults.bool(forKey: autoPlayNextKey)
        }
    }
}

/// 自动连播下一集的统一策略与倒计时时长。
enum AutoPlayNextPolicy {
    static let countdownSeconds: Int = 3

    enum LocalNextEpisodePromptState: Equatable {
        case hidden
        case manualPrompt
        case autoCountdown
    }

    static func localPromptState(
        hasNextEpisode: Bool,
        didReachEOF: Bool,
        autoPlayEnabled: Bool,
        autoNextCancelled: Bool,
        currentTime: Double,
        duration: Double
    ) -> LocalNextEpisodePromptState {
        guard hasNextEpisode else { return .hidden }
        if didReachEOF {
            return (autoPlayEnabled && !autoNextCancelled) ? .autoCountdown : .manualPrompt
        }
        guard duration > 120 else { return .hidden }
        let remaining = duration - currentTime
        return (remaining > 0 && remaining <= 90) ? .manualPrompt : .hidden
    }
}

/// 播放界面顶部剧集信息格式化工具（统一在线控制栏顶部与系统元数据展示）。
enum PlaybackTitleFormatter {
    static func onlineHeadline(
        title: String,
        episodeName: String,
        hasMultipleEpisodes: Bool
    ) -> String {
        let cleanTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanEp = episodeName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanEp.isEmpty else { return cleanTitle }
        guard !cleanTitle.isEmpty else { return cleanEp }
        if cleanEp == cleanTitle || cleanEp.hasPrefix(cleanTitle) {
            return cleanEp
        }
        let isEpisodeLabel = Episode(id: URL(string: "https://example.invalid")!, name: cleanEp).parsedEpisodeNumber != nil
            || cleanEp.contains("集") || cleanEp.contains("话") || cleanEp.contains("話")
            || cleanEp.range(of: #"(?i)^(?:ep|s\d+e\d+|第\s*\d+)"#, options: .regularExpression) != nil
        guard hasMultipleEpisodes || isEpisodeLabel else {
            return cleanTitle
        }
        return "\(cleanTitle) · \(cleanEp)"
    }
}

/// 在线与本地播放共用的右下角自动连播倒计时卡片。
struct AutoPlayNextCard<FocusValue: Hashable>: View {
    let countdown: Int
    let nextEpisodeLabel: String
    let focusBinding: FocusState<FocusValue?>.Binding
    let playNowFocus: FocusValue
    let cancelFocus: FocusValue
    let onPlayNow: () -> Void
    let onCancel: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 10) {
                Image(systemName: "forward.end.fill")
                    .font(.system(size: 22, weight: .semibold))
                    .foregroundStyle(TVTheme.accent)
                Text("即将播放下一集 · \(countdown) 秒")
                    .font(.system(size: 24, weight: .bold).monospacedDigit())
                    .foregroundStyle(TVTheme.accent)
            }

            Text(nextEpisodeLabel)
                .font(.system(size: 22, weight: .medium))
                .foregroundStyle(TVTheme.primaryText)
                .lineLimit(1)

            HStack(spacing: 12) {
                Button("立即播放", action: onPlayNow)
                    .buttonStyle(TVPillStyle(primary: true, compact: true))
                    .focused(focusBinding, equals: playNowFocus)
                Button("取消", action: onCancel)
                    .buttonStyle(TVPillStyle(compact: true))
                    .focused(focusBinding, equals: cancelFocus)
            }
            .focusEffectDisabled()

            Text("按返回键取消")
                .font(.system(size: 18, weight: .regular))
                .foregroundStyle(TVTheme.secondaryText)
        }
        .padding(.horizontal, 28)
        .padding(.vertical, 22)
        .frame(maxWidth: 460, alignment: .leading)
        .background(TVTheme.panel.opacity(0.95), in: RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 24, style: .continuous)
                .strokeBorder(TVTheme.outlineStrong, lineWidth: 1)
        }
        .shadow(color: .black.opacity(0.65), radius: 24, y: 12)
        .focusSection()
    }
}

struct PlaybackScreen: View {
    let title: String
    let request: PlaybackRequest
    var startPosition: Double = 0
    var startPositionProvider: ((Episode) -> Double)? = nil
    var nextRequestProvider: ((Episode) -> PlaybackRequest?)? = nil
    var hasMultipleEpisodes: Bool = false
    let onStart: (Episode) -> Void
    var onProgress: ((Episode, Double, Double) -> Void)? = nil

    @Environment(\.dismiss) private var dismiss
    @StateObject private var playback = TVPlayback()
    @ObservedObject private var adPrefs = OnlineAdShieldPreferences.shared
    @ObservedObject private var playbackPrefs = TVPlaybackPreferences.shared

    @State private var currentRequest: PlaybackRequest
    @State private var retryCount = 0
    @State private var autoNextCountdown: Int? = nil
    @State private var autoNextTask: Task<Void, Never>? = nil
    @State private var userCancelledAutoNextEpisodeID: URL? = nil
    @FocusState private var autoNextFocus: AutoNextFocus?

    private enum AutoNextFocus: Hashable {
        case playNow
        case cancel
    }

    private struct PlaybackTaskKey: Equatable {
        let episodeID: URL
        let retryCount: Int
    }

    init(
        title: String,
        request: PlaybackRequest,
        startPosition: Double = 0,
        startPositionProvider: ((Episode) -> Double)? = nil,
        nextRequestProvider: ((Episode) -> PlaybackRequest?)? = nil,
        hasMultipleEpisodes: Bool = false,
        onStart: @escaping (Episode) -> Void,
        onProgress: ((Episode, Double, Double) -> Void)? = nil
    ) {
        self.title = title
        self.request = request
        self.startPosition = startPosition
        self.startPositionProvider = startPositionProvider
        self.nextRequestProvider = nextRequestProvider
        self.hasMultipleEpisodes = hasMultipleEpisodes
        self.onStart = onStart
        self.onProgress = onProgress
        self._currentRequest = State(initialValue: request)
    }

    private var nextRequest: PlaybackRequest? {
        nextRequestProvider?(currentRequest.episode)
    }

    private var currentStartPosition: Double {
        if let startPositionProvider {
            return startPositionProvider(currentRequest.episode)
        }
        return currentRequest.id == request.id ? startPosition : 0
    }

    var body: some View {
        let activeEpisode = currentRequest.episode
        let activeHeadline = PlaybackTitleFormatter.onlineHeadline(
            title: title,
            episodeName: activeEpisode.name,
            hasMultipleEpisodes: hasMultipleEpisodes
        )
        let upcoming = nextRequest
        let isAutoNextActive = autoNextCountdown != nil
        let taskKey = PlaybackTaskKey(episodeID: currentRequest.id, retryCount: retryCount)

        ZStack {
            Color.black.ignoresSafeArea()
            if let error = playback.error {
                VStack(spacing: 24) {
                    Image(systemName: "exclamationmark.triangle")
                        .font(.system(size: 46, weight: .light))
                        .foregroundStyle(TVTheme.accent)
                    Text(activeHeadline)
                        .font(.title2.weight(.bold))
                        .foregroundStyle(TVTheme.primaryText)
                    Text(error)
                        .font(.callout)
                        .foregroundStyle(TVTheme.secondaryText)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 680)
                    HStack(spacing: 16) {
                        Button("重试") { retryCount += 1 }
                            .buttonStyle(TVPillStyle(primary: true))
                            .focusEffectDisabled()
                        if let upcoming {
                            Button("播放下一集") {
                                advanceToEpisode(upcoming)
                            }
                            .buttonStyle(TVPillStyle())
                            .focusEffectDisabled()
                        }
                        Button("返回选集") { dismiss() }
                            .buttonStyle(TVPillStyle())
                            .focusEffectDisabled()
                    }
                    .padding(.top, 6)
                }
                .padding(52)
                .background(TVTheme.panel, in: RoundedRectangle(cornerRadius: 28, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 28, style: .continuous)
                        .strokeBorder(TVTheme.outline, lineWidth: 1)
                }
            } else {
                if playback.hasItem && playback.progress == nil {
                    AVKitPlayer(
                        player: playback.player,
                        headline: activeHeadline,
                        lineName: playback.activeLineName,
                        marqueeTopPct: playback.activeMarqueeTopPct,
                        videoSize: playback.videoPresentationSize,
                        skipHLSAds: adPrefs.skipHLSAds,
                        marqueeMode: adPrefs.marqueeMode,
                        autoPlayNext: playbackPrefs.autoPlayNextEpisode,
                        hasMultipleEpisodes: hasMultipleEpisodes,
                        nextEpisodeName: upcoming?.episode.name,
                        suppressControls: isAutoNextActive,
                        onToggleSkipHLSAds: {
                            let ep = currentRequest.episode
                            playback.toggleSkipHLSAds(
                                title: title,
                                onStart: { onStart(ep) },
                                onProgress: onProgress.map { callback in { pos, dur in callback(ep, pos, dur) } }
                            )
                        },
                        onSelectMarqueeMode: { mode in
                            playback.selectMarqueeMode(mode)
                        },
                        onToggleAutoPlayNext: {
                            let nextValue = !playbackPrefs.autoPlayNextEpisode
                            playbackPrefs.autoPlayNextEpisode = nextValue
                            if !nextValue {
                                cancelAutoNextCountdown(userInitiated: true)
                            }
                            playback.showNotice(nextValue ? "已开启自动播放下一集" : "已关闭自动播放下一集")
                        },
                        onPlayNextEpisode: {
                            guard let upcoming = nextRequest else { return }
                            let ep = currentRequest.episode
                            playback.saveCurrentProgress(onProgress: onProgress.map { callback in
                                { pos, dur in callback(ep, pos, dur) }
                            })
                            advanceToEpisode(upcoming)
                        }
                    )
                    .allowsHitTesting(!isAutoNextActive)
                    .disabled(isAutoNextActive)
                    .ignoresSafeArea()
                    .transition(.opacity)
                }
                if let message = playback.progress {
                    HStack(spacing: 18) {
                        ProgressView()
                            .tint(TVTheme.accent)
                        Text(message)
                            .font(.system(size: 26, weight: .medium))
                            .foregroundStyle(TVTheme.primaryText)
                    }
                    .padding(.horizontal, 34)
                    .padding(.vertical, 22)
                    .background(TVTheme.panel.opacity(0.95), in: Capsule(style: .continuous))
                    .overlay {
                        Capsule(style: .continuous).strokeBorder(TVTheme.outline, lineWidth: 1)
                    }
                    .shadow(color: .black.opacity(0.6), radius: 24, y: 10)
                    .allowsHitTesting(false)
                    .transition(.opacity)
                }
            }
        }
        .overlay(alignment: .topTrailing) {
            if let notice = playback.shieldNotice, playback.progress == nil, playback.error == nil {
                HStack(spacing: 10) {
                    Image(systemName: "shield.lefthalf.filled")
                        .font(.system(size: 21, weight: .semibold))
                        .foregroundStyle(TVTheme.accent)
                    Text(notice)
                        .font(.system(size: 22, weight: .medium))
                        .foregroundStyle(TVTheme.primaryText)
                }
                .padding(.horizontal, 22)
                .padding(.vertical, 12)
                .background(Color(white: 0.08, opacity: 0.88), in: Capsule(style: .continuous))
                .overlay {
                    Capsule(style: .continuous).strokeBorder(TVTheme.accent.opacity(0.32), lineWidth: 0.9)
                }
                .shadow(color: .black.opacity(0.55), radius: 16, y: 8)
                .padding(.top, 52)
                .padding(.trailing, 64)
                .allowsHitTesting(false)
                .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .overlay(alignment: .bottomTrailing) {
            if let countdown = autoNextCountdown, let upcoming, playback.error == nil {
                AutoPlayNextCard(
                    countdown: countdown,
                    nextEpisodeLabel: upcoming.episode.name,
                    focusBinding: $autoNextFocus,
                    playNowFocus: .playNow,
                    cancelFocus: .cancel,
                    onPlayNow: { advanceToEpisode(upcoming) },
                    onCancel: { cancelAutoNextCountdown(userInitiated: true) }
                )
                .defaultFocus($autoNextFocus, .playNow)
                .onPlayPauseCommand {
                    advanceToEpisode(upcoming)
                }
                .padding(.trailing, 64)
                .padding(.bottom, 64)
                .transition(.move(edge: .trailing).combined(with: .opacity))
            }
        }
        .animation(.easeOut(duration: 0.2), value: playback.progress == nil)
        .animation(.easeOut(duration: 0.25), value: playback.shieldNotice)
        .animation(.easeOut(duration: 0.22), value: autoNextCountdown != nil)
        .onExitCommand {
            if autoNextCountdown != nil {
                cancelAutoNextCountdown(userInitiated: true)
            } else {
                dismiss()
            }
        }
        .onChange(of: playback.endedEpisodeID) { _, endedID in
            guard let endedID,
                  endedID == currentRequest.episode.id,
                  userCancelledAutoNextEpisodeID != endedID,
                  autoNextCountdown == nil else { return }
            guard playbackPrefs.autoPlayNextEpisode,
                  let upcoming = nextRequest,
                  upcoming.id != currentRequest.id else { return }
            startAutoNextCountdown(to: upcoming)
        }
        .onChange(of: playbackPrefs.autoPlayNextEpisode) { _, enabled in
            if !enabled {
                cancelAutoNextCountdown(userInitiated: true)
            }
        }
        .task(id: taskKey) {
            cancelAutoNextCountdown(userInitiated: false)
            let req = currentRequest
            let ep = req.episode
            let startPos = currentStartPosition
            await playback.open(
                req,
                title: title,
                startPosition: startPos,
                onStart: { onStart(ep) },
                onProgress: onProgress.map { callback in { pos, dur in callback(ep, pos, dur) } }
            )
        }
        .onDisappear {
            cancelAutoNextCountdown(userInitiated: false)
            let ep = currentRequest.episode
            playback.stop(onProgress: onProgress.map { callback in
                { pos, dur in callback(ep, pos, dur) }
            })
        }
    }

    private func startAutoNextCountdown(to next: PlaybackRequest) {
        autoNextTask?.cancel()
        autoNextCountdown = AutoPlayNextPolicy.countdownSeconds
        DispatchQueue.main.async {
            self.autoNextFocus = .playNow
        }
        autoNextTask = Task { @MainActor in
            // 待 UIKit AVPlayerViewController 禁用交互完成后再次确认焦点落至「立即播放」按钮
            try? await Task.sleep(for: .milliseconds(80))
            guard !Task.isCancelled, autoNextCountdown != nil else { return }
            self.autoNextFocus = .playNow
            var remaining = AutoPlayNextPolicy.countdownSeconds
            while remaining > 0 {
                try? await Task.sleep(for: .seconds(1))
                guard !Task.isCancelled else { return }
                if playback.hasResumedBeforeEnd() {
                    playback.clearEndedState()
                    autoNextCountdown = nil
                    autoNextFocus = nil
                    return
                }
                guard playbackPrefs.autoPlayNextEpisode else {
                    autoNextCountdown = nil
                    autoNextFocus = nil
                    return
                }
                remaining -= 1
                if remaining > 0 {
                    autoNextCountdown = remaining
                }
            }
            guard !Task.isCancelled else { return }
            advanceToEpisode(next)
        }
    }

    private func cancelAutoNextCountdown(userInitiated: Bool) {
        autoNextTask?.cancel()
        autoNextTask = nil
        autoNextCountdown = nil
        autoNextFocus = nil
        if userInitiated {
            userCancelledAutoNextEpisodeID = currentRequest.episode.id
        }
    }

    private func advanceToEpisode(_ next: PlaybackRequest) {
        guard next.id != currentRequest.id else { return }
        cancelAutoNextCountdown(userInitiated: false)
        userCancelledAutoNextEpisodeID = nil
        retryCount = 0
        playback.prepareForEpisodeSwitch(nextEpisodeName: next.episode.name)
        currentRequest = next
    }
}

private final class MarqueeMaskOverlayView: UIView {
    private let maskBar = UIView()
    private var topPct: Double = 0
    private var videoSize: CGSize = .zero

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .clear
        maskBar.backgroundColor = .black
        maskBar.isUserInteractionEnabled = false
        maskBar.isHidden = true
        addSubview(maskBar)
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func update(topPct: Double, videoSize: CGSize) {
        let clamped = max(0, min(0.25, topPct))
        guard self.topPct != clamped || self.videoSize != videoSize else { return }
        self.topPct = clamped
        self.videoSize = videoSize
        setNeedsLayout()
        layoutIfNeeded()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard topPct > 0.001, bounds.width > 1, bounds.height > 1 else {
            maskBar.isHidden = true
            return
        }
        let videoRect: CGRect
        if videoSize.width > 1 && videoSize.height > 1 {
            videoRect = AVMakeRect(aspectRatio: videoSize, insideRect: bounds)
        } else {
            videoRect = bounds
        }
        let x0 = max(0, videoRect.minX - 2)
        let y0 = max(0, videoRect.minY - 1)
        let width = min(bounds.width - x0, videoRect.width + 4)
        let height = min(videoRect.height, ceil(videoRect.height * topPct))
        guard width > 0, height > 0 else {
            maskBar.isHidden = true
            return
        }
        maskBar.frame = CGRect(x: x0, y: y0, width: width, height: height)
        maskBar.isHidden = false
    }
}

/// 跟随原生 AVPlayerViewController 控制栏同步显隐的顶部剧集信息栏（与本地播放 HUD 保持一致影院视觉）。
final class PlaybackEpisodeHeaderOverlayView: UIView {
    private let gradientLayer = CAGradientLayer()
    private let contentStack = UIStackView()
    private let titleLabel = UILabel()
    private let metaStack = UIStackView()
    private let lineBadgeContainer = UIView()
    private let lineBadgeLabel = UILabel()
    private let nextHintLabel = UILabel()

    private(set) var headlineText: String = ""
    private(set) var lineNameText: String?
    private(set) var nextEpisodeText: String?
    private(set) var isBannerVisible: Bool = false

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .clear
        alpha = 0

        gradientLayer.colors = [
            UIColor.black.withAlphaComponent(0.84).cgColor,
            UIColor.black.withAlphaComponent(0.54).cgColor,
            UIColor.black.withAlphaComponent(0.18).cgColor,
            UIColor.clear.cgColor
        ]
        gradientLayer.locations = [0.0, 0.42, 0.76, 1.0]
        gradientLayer.startPoint = CGPoint(x: 0.5, y: 0.0)
        gradientLayer.endPoint = CGPoint(x: 0.5, y: 1.0)
        layer.addSublayer(gradientLayer)

        titleLabel.font = .systemFont(ofSize: 34, weight: .bold)
        titleLabel.textColor = .white
        titleLabel.numberOfLines = 1
        titleLabel.lineBreakMode = .byTruncatingTail
        titleLabel.layer.shadowColor = UIColor.black.cgColor
        titleLabel.layer.shadowOpacity = 0.55
        titleLabel.layer.shadowRadius = 6
        titleLabel.layer.shadowOffset = CGSize(width: 0, height: 2)

        lineBadgeContainer.backgroundColor = UIColor.black.withAlphaComponent(0.52)
        lineBadgeContainer.layer.cornerRadius = 8
        lineBadgeContainer.layer.cornerCurve = .continuous
        lineBadgeContainer.layer.borderWidth = 0.8
        lineBadgeContainer.layer.borderColor = UIColor.white.withAlphaComponent(0.18).cgColor
        lineBadgeContainer.translatesAutoresizingMaskIntoConstraints = false

        lineBadgeLabel.font = .systemFont(ofSize: 18, weight: .semibold)
        lineBadgeLabel.textColor = UIColor.white.withAlphaComponent(0.92)
        lineBadgeLabel.translatesAutoresizingMaskIntoConstraints = false
        lineBadgeContainer.addSubview(lineBadgeLabel)
        NSLayoutConstraint.activate([
            lineBadgeLabel.leadingAnchor.constraint(equalTo: lineBadgeContainer.leadingAnchor, constant: 12),
            lineBadgeLabel.trailingAnchor.constraint(equalTo: lineBadgeContainer.trailingAnchor, constant: -12),
            lineBadgeLabel.topAnchor.constraint(equalTo: lineBadgeContainer.topAnchor, constant: 5),
            lineBadgeLabel.bottomAnchor.constraint(equalTo: lineBadgeContainer.bottomAnchor, constant: -5)
        ])

        nextHintLabel.font = .systemFont(ofSize: 19, weight: .medium)
        nextHintLabel.textColor = UIColor.white.withAlphaComponent(0.76)
        nextHintLabel.numberOfLines = 1
        nextHintLabel.lineBreakMode = .byTruncatingTail

        metaStack.axis = .horizontal
        metaStack.alignment = .center
        metaStack.spacing = 12
        metaStack.addArrangedSubview(lineBadgeContainer)
        metaStack.addArrangedSubview(nextHintLabel)

        contentStack.axis = .vertical
        contentStack.alignment = .leading
        contentStack.spacing = 10
        contentStack.translatesAutoresizingMaskIntoConstraints = false
        contentStack.addArrangedSubview(titleLabel)
        contentStack.addArrangedSubview(metaStack)
        addSubview(contentStack)

        NSLayoutConstraint.activate([
            contentStack.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 80),
            contentStack.trailingAnchor.constraint(lessThanOrEqualTo: trailingAnchor, constant: -80),
            contentStack.topAnchor.constraint(equalTo: topAnchor, constant: 48)
        ])

        transform = CGAffineTransform(translationX: 0, y: -10)
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        gradientLayer.frame = bounds
        CATransaction.commit()
    }

    func update(headline: String, lineName: String?, nextEpisodeName: String?) {
        headlineText = headline
        lineNameText = lineName
        nextEpisodeText = nextEpisodeName

        titleLabel.text = headline

        let cleanLine = lineName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        lineBadgeLabel.text = cleanLine
        lineBadgeContainer.isHidden = cleanLine.isEmpty

        let cleanNext = nextEpisodeName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        nextHintLabel.text = cleanNext.isEmpty ? nil : "下一集 · \(cleanNext)"
        nextHintLabel.isHidden = cleanNext.isEmpty

        metaStack.isHidden = cleanLine.isEmpty && cleanNext.isEmpty
    }

    func setBannerVisible(_ visible: Bool) {
        isBannerVisible = visible
        alpha = visible ? 1 : 0
        transform = visible ? .identity : CGAffineTransform(translationX: 0, y: -10)
    }
}

private struct AVKitPlayer: UIViewControllerRepresentable {
    let player: AVPlayer
    let headline: String
    let lineName: String?
    let marqueeTopPct: Double
    let videoSize: CGSize
    let skipHLSAds: Bool
    let marqueeMode: MarqueeShieldMode
    let autoPlayNext: Bool
    let hasMultipleEpisodes: Bool
    let nextEpisodeName: String?
    let suppressControls: Bool
    let onToggleSkipHLSAds: () -> Void
    let onSelectMarqueeMode: (MarqueeShieldMode) -> Void
    let onToggleAutoPlayNext: () -> Void
    let onPlayNextEpisode: () -> Void

    final class Coordinator: NSObject, AVPlayerViewControllerDelegate {
        let maskOverlay = MarqueeMaskOverlayView()
        let headerOverlay = PlaybackEpisodeHeaderOverlayView()
        var isTransportBarVisible = false
        var suppressControls = false
        var lastSkipHLSAds: Bool?
        var lastMarqueeMode: MarqueeShieldMode?
        var lastAutoPlayNext: Bool?
        var lastHasMultipleEpisodes: Bool?
        var lastNextEpisodeName: String?
        var onToggleSkipHLSAds: () -> Void = {}
        var onSelectMarqueeMode: (MarqueeShieldMode) -> Void = { _ in }
        var onToggleAutoPlayNext: () -> Void = {}
        var onPlayNextEpisode: () -> Void = {}

        func playerViewController(
            _ playerViewController: AVPlayerViewController,
            willTransitionToVisibilityOfTransportBar visible: Bool,
            with coordinator: any AVPlayerViewControllerAnimationCoordinator
        ) {
            isTransportBarVisible = visible
            let shouldShow = visible && !suppressControls
            coordinator.addCoordinatedAnimations({ [weak self] in
                self?.headerOverlay.setBannerVisible(shouldShow)
            }, completion: nil)
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let controller = AVPlayerViewController()
        controller.player = player
        controller.delegate = context.coordinator
        if let overlay = controller.contentOverlayView {
            let maskView = context.coordinator.maskOverlay
            maskView.translatesAutoresizingMaskIntoConstraints = false
            overlay.addSubview(maskView)
            NSLayoutConstraint.activate([
                maskView.leadingAnchor.constraint(equalTo: overlay.leadingAnchor),
                maskView.trailingAnchor.constraint(equalTo: overlay.trailingAnchor),
                maskView.topAnchor.constraint(equalTo: overlay.topAnchor),
                maskView.bottomAnchor.constraint(equalTo: overlay.bottomAnchor)
            ])

            let headerView = context.coordinator.headerOverlay
            headerView.translatesAutoresizingMaskIntoConstraints = false
            overlay.addSubview(headerView)
            NSLayoutConstraint.activate([
                headerView.leadingAnchor.constraint(equalTo: overlay.leadingAnchor),
                headerView.trailingAnchor.constraint(equalTo: overlay.trailingAnchor),
                headerView.topAnchor.constraint(equalTo: overlay.topAnchor),
                headerView.heightAnchor.constraint(equalToConstant: 210)
            ])
        }
        applyVisualAndControlState(to: controller, coordinator: context.coordinator)
        updateMenusIfNeeded(on: controller, coordinator: context.coordinator)
        return controller
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {
        if controller.player !== player { controller.player = player }
        if controller.delegate !== context.coordinator { controller.delegate = context.coordinator }
        context.coordinator.onToggleSkipHLSAds = onToggleSkipHLSAds
        context.coordinator.onSelectMarqueeMode = onSelectMarqueeMode
        context.coordinator.onToggleAutoPlayNext = onToggleAutoPlayNext
        context.coordinator.onPlayNextEpisode = onPlayNextEpisode
        applyVisualAndControlState(to: controller, coordinator: context.coordinator)
        updateMenusIfNeeded(on: controller, coordinator: context.coordinator)
    }

    private func applyVisualAndControlState(to controller: AVPlayerViewController, coordinator: Coordinator) {
        coordinator.maskOverlay.update(topPct: marqueeTopPct, videoSize: videoSize)
        coordinator.headerOverlay.update(headline: headline, lineName: lineName, nextEpisodeName: nextEpisodeName)

        let wasSuppressed = coordinator.suppressControls
        coordinator.suppressControls = suppressControls
        let desiredShowsControls = !suppressControls
        if controller.showsPlaybackControls != desiredShowsControls {
            controller.showsPlaybackControls = desiredShowsControls
        }
        if controller.view.isUserInteractionEnabled != desiredShowsControls {
            controller.view.isUserInteractionEnabled = desiredShowsControls
        }
        if suppressControls {
            if coordinator.headerOverlay.isBannerVisible {
                UIView.animate(withDuration: 0.18) {
                    coordinator.headerOverlay.setBannerVisible(false)
                }
            }
            if !wasSuppressed {
                controller.setNeedsFocusUpdate()
                controller.view.window?.setNeedsFocusUpdate()
            }
        } else if wasSuppressed && coordinator.isTransportBarVisible {
            UIView.animate(withDuration: 0.18) {
                coordinator.headerOverlay.setBannerVisible(true)
            }
        }
    }

    private func updateMenusIfNeeded(on controller: AVPlayerViewController, coordinator: Coordinator) {
        guard coordinator.lastSkipHLSAds != skipHLSAds
            || coordinator.lastMarqueeMode != marqueeMode
            || coordinator.lastAutoPlayNext != autoPlayNext
            || coordinator.lastHasMultipleEpisodes != hasMultipleEpisodes
            || coordinator.lastNextEpisodeName != nextEpisodeName else {
            return
        }
        coordinator.lastSkipHLSAds = skipHLSAds
        coordinator.lastMarqueeMode = marqueeMode
        coordinator.lastAutoPlayNext = autoPlayNext
        coordinator.lastHasMultipleEpisodes = hasMultipleEpisodes
        coordinator.lastNextEpisodeName = nextEpisodeName

        let skipAction = UIAction(
            title: skipHLSAds ? "跳过插播广告 · 已开启" : "跳过插播广告 · 已关闭",
            image: UIImage(systemName: skipHLSAds ? "checkmark.shield.fill" : "shield.slash"),
            state: skipHLSAds ? .on : .off
        ) { _ in
            coordinator.onToggleSkipHLSAds()
        }

        let marqueeActions = MarqueeShieldMode.allCases.map { mode in
            UIAction(
                title: mode.menuTitle,
                state: marqueeMode == mode ? .on : .off
            ) { _ in
                coordinator.onSelectMarqueeMode(mode)
            }
        }
        let marqueeMenu = UIMenu(
            title: "顶部跑马灯屏蔽",
            subtitle: marqueeMode.shortLabel,
            image: UIImage(systemName: "rectangle.tophalf.inset.filled"),
            children: marqueeActions
        )
        let shieldMenu = UIMenu(
            title: "去广告",
            image: UIImage(systemName: (skipHLSAds || marqueeMode != .off) ? "shield.lefthalf.filled" : "shield"),
            children: [skipAction, marqueeMenu]
        )

        var items: [UIMenuElement] = [shieldMenu]
        if let nextEpisodeName {
            let nextAction = UIAction(
                title: "下一集 · \(nextEpisodeName)",
                image: UIImage(systemName: "forward.end.fill")
            ) { _ in
                coordinator.onPlayNextEpisode()
            }
            items.append(nextAction)
        }
        if hasMultipleEpisodes || nextEpisodeName != nil {
            let autoNextAction = UIAction(
                title: autoPlayNext ? "自动播放下一集 · 已开启" : "自动播放下一集 · 已关闭",
                image: UIImage(systemName: autoPlayNext ? "play.square.stack.fill" : "play.square.stack"),
                state: autoPlayNext ? .on : .off
            ) { _ in
                coordinator.onToggleAutoPlayNext()
            }
            items.append(autoNextAction)
        }
        controller.transportBarCustomMenuItems = items
    }
}

private struct ReadyLine: Sendable {
    let candidate: PlaybackCandidate
    let prepared: HLSAdFilter.PreparedStream
    let asset: AVURLAsset
}

private enum ProbeResult: Sendable {
    case ready(ReadyLine)
    case failed(URL)
    case deadline
}

private enum LineSelection: Sendable {
    case ready(ReadyLine, excluding: Set<URL>)
    case unavailable(timedOut: [PlaybackCandidate])
}

/// 每次只使用一个播放器。自动选线并行检查媒体可播放性，启用 HLS 去广告时在起播前完成无感过滤，并支持后台采样识别顶部跑马灯。
@MainActor
final class TVPlayback: ObservableObject {
    @Published private(set) var player: AVPlayer
    @Published private(set) var error: String? {
        didSet { syncIdleTimer() }
    }
    @Published private(set) var hasItem = false {
        didSet { syncIdleTimer() }
    }
    @Published private(set) var progress: String?
    @Published private(set) var shieldNotice: String?
    @Published private(set) var activeLineName: String?
    @Published private(set) var activeMarqueeTopPct: Double = 0
    @Published private(set) var videoPresentationSize: CGSize = .zero
    @Published private(set) var endedEpisodeID: URL? {
        didSet { syncIdleTimer() }
    }

    private nonisolated static let logger = Logger(subsystem: "app.atp.player.tv", category: "Playback")
    private static let marqueeSampleDelays: [TimeInterval] = [0.9, 2.6, 5.5, 10.5, 18.5]

    private let idleTimerToken = UUID()
    private let idleTimerGuard: PlaybackIdleTimerGuard
    private var timeControlObservation: NSKeyValueObservation?
    private var endObserver: NSObjectProtocol?

    private var stopped = false {
        didSet { syncIdleTimer() }
    }
    private var recordedStart = false
    private var activeCandidate: PlaybackCandidate?
    private var activeEpisode: Episode?
    private var activeOriginalURL: URL?
    private var activeVideoOutput: AVPlayerItemVideoOutput?
    private var marqueeDetection: MarqueeDetection?
    private var marqueeSampleStep = 0
    private var marqueeSeekChecks = 0
    private var marqueeSampleTask: Task<Void, Never>?
    private var noticeTask: Task<Void, Never>?
    private var reloadTask: Task<Void, Never>?
    private var playbackGeneration = 0
    private var lastObservedTime: Double = 0

    init(idleTimerGuard: PlaybackIdleTimerGuard = .shared) {
        self.idleTimerGuard = idleTimerGuard
        let initialPlayer = Self.makePlayer()
        self.player = initialPlayer
        observePlayer(initialPlayer)
    }

    deinit {
        timeControlObservation?.invalidate()
        if let endObserver {
            NotificationCenter.default.removeObserver(endObserver)
        }
        let token = idleTimerToken
        let timerGuard = idleTimerGuard
        Task { @MainActor in
            timerGuard.release(token: token)
        }
    }

    var shouldPreventIdleSleep: Bool {
        !stopped && error == nil && hasItem && endedEpisodeID == nil && player.timeControlStatus == .playing
    }

    func syncIdleTimer() {
        idleTimerGuard.setPreventSleep(shouldPreventIdleSleep, token: idleTimerToken)
    }

    private nonisolated static let audioSessionQueue = DispatchQueue(label: "app.atp.tv.audio-session", qos: .userInitiated)

    nonisolated static func configureAudioSession() {
        audioSessionQueue.async {
            let session = AVAudioSession.sharedInstance()
            try? session.setCategory(.playback, mode: .moviePlayback)
            try? session.setActive(true)
        }
    }

    private static func makePlayer() -> AVPlayer {
        let player = AVPlayer()
        player.preventsDisplaySleepDuringVideoPlayback = true
        return player
    }

    private func replacePlayerIfFailed() {
        guard player.status == .failed else { return }
        let replacement = Self.makePlayer()
        player = replacement
        observePlayer(replacement)
    }

    func loadStreamItem(
        _ stream: AVPlayerItem,
        episode: Episode? = nil,
        generation gen: Int? = nil,
        onProgress: ((Double, Double) -> Void)? = nil
    ) {
        Self.configureAudioSession()
        removeEndObserver()
        endedEpisodeID = nil
        replacePlayerIfFailed()
        player.replaceCurrentItem(with: stream)
        hasItem = true
        if let episode {
            let expectedGeneration = gen ?? playbackGeneration
            endObserver = NotificationCenter.default.addObserver(
                forName: .AVPlayerItemDidPlayToEndTime,
                object: stream,
                queue: .main
            ) { [weak self] _ in
                Task { @MainActor [weak self] in
                    self?.markCurrentItemFinished(stream, episode: episode, generation: expectedGeneration, onProgress: onProgress)
                }
            }
        }
    }

    func markCurrentItemFinished(
        _ stream: AVPlayerItem,
        episode: Episode,
        generation gen: Int,
        onProgress: ((Double, Double) -> Void)?
    ) {
        guard !stopped, playbackGeneration == gen, player.currentItem === stream, endedEpisodeID != episode.id else {
            return
        }
        player.pause()
        let duration = stream.duration.seconds
        if duration.isFinite && duration > 0 {
            onProgress?(duration, duration)
        }
        endedEpisodeID = episode.id
        syncIdleTimer()
    }

    /// 切集前同步暂停并摘除旧视频，杜绝切集瞬间旧集残余状态触发重播或二次结束回调。
    func prepareForEpisodeSwitch(nextEpisodeName: String) {
        _ = beginGeneration()
        reloadTask?.cancel()
        player.pause()
        player.replaceCurrentItem(with: nil)
        hasItem = false
        activeLineName = nil
        error = nil
        progress = "正在打开 \(nextEpisodeName)"
    }

    /// 判断当前进度是否已抵达片尾附近（用于区分片尾断流/末段异常与真正的片中卡顿，防止片尾误切线路重播当前集）。
    static func isNearEnd(current: Double, lastObserved: Double, duration: Double) -> Bool {
        guard duration.isFinite, duration > 10 else { return false }
        let furthest = max(current.isFinite ? current : 0, lastObserved.isFinite ? lastObserved : 0)
        guard furthest > 0 else { return false }
        let margin: Double = duration > 120 ? 5.0 : 1.5
        return furthest >= duration - margin || (furthest / duration) >= 0.995
    }

    func saveCurrentProgress(onProgress: ((Double, Double) -> Void)?) {
        guard endedEpisodeID == nil, let item = player.currentItem else { return }
        let current = player.currentTime().seconds
        let duration = item.duration.seconds
        if current.isFinite && duration.isFinite && duration > 10 && current > 1 {
            onProgress?(current, duration)
        }
    }

    func hasResumedBeforeEnd() -> Bool {
        guard player.timeControlStatus == .playing, let item = player.currentItem else { return false }
        let current = player.currentTime().seconds
        let duration = item.duration.seconds
        return duration.isFinite && duration > 2 && current.isFinite && current < duration - 1.5
    }

    func clearEndedState() {
        endedEpisodeID = nil
    }

    private func removeEndObserver() {
        if let endObserver {
            NotificationCenter.default.removeObserver(endObserver)
            self.endObserver = nil
        }
    }

    private func observePlayer(_ target: AVPlayer) {
        timeControlObservation?.invalidate()
        target.preventsDisplaySleepDuringVideoPlayback = true
        timeControlObservation = target.observe(\.timeControlStatus, options: [.initial, .new]) { [weak self] player, _ in
            let status = player.timeControlStatus
            Task { @MainActor [weak self] in
                guard let self else { return }
                if status != .paused, self.hasItem, !self.stopped {
                    Self.configureAudioSession()
                }
                self.syncIdleTimer()
            }
        }
    }

    func open(
        _ request: PlaybackRequest,
        title: String,
        startPosition: Double = 0,
        onStart: () -> Void,
        onProgress: ((Double, Double) -> Void)? = nil
    ) async {
        let gen = beginGeneration()
        reloadTask?.cancel()
        player.pause()
        player.replaceCurrentItem(with: nil)
        hasItem = false
        CleanPlaylistServer.shared.clearAll()
        Self.configureAudioSession()
        let skipAds = OnlineAdShieldPreferences.shared.skipHLSAds
        stopped = false
        recordedStart = false
        error = nil
        var remaining = request.candidates
        var timedOut: [PlaybackCandidate] = []
        var resume: (time: CMTime, duration: Double)?
        var appliedInitialSeek = startPosition < 5
        var triedMedia: Set<URL> = []
        var refreshedAfterStart: Set<URL> = []
        progress = request.automatic && remaining.count > 1 ? "正在检测播放线路" : "正在打开 \(request.episode.name)"

        while (!remaining.isEmpty || !timedOut.isEmpty) && !stopped && !Task.isCancelled && playbackGeneration == gen {
            let selected: ReadyLine
            if request.automatic && request.candidates.count > 1 && !remaining.isEmpty {
                let batch = Array(remaining.prefix(3))
                switch await Self.fastest(batch, skipAds: skipAds) {
                case .ready(let ready, let excluded):
                    selected = ready
                    remaining.removeAll { excluded.contains($0.episode.id) }
                case .unavailable(let late):
                    remaining.removeFirst(batch.count)
                    timedOut.append(contentsOf: late)
                    continue
                }
            } else {
                let candidate = remaining.isEmpty ? timedOut.removeFirst() : remaining.removeFirst()
                do {
                    selected = try await Self.resolve(candidate, skipAds: skipAds)
                } catch {
                    if request.automatic && request.candidates.count > 1 { continue }
                    if !stopped && !Task.isCancelled && playbackGeneration == gen {
                        self.error = (error as? CatalogError)?.localizedDescription ?? CatalogError.unavailable.localizedDescription
                    }
                    return
                }
            }

            remaining.removeAll { $0.episode.id == selected.candidate.episode.id }
            guard !stopped && !Task.isCancelled && playbackGeneration == gen else { return }
            guard triedMedia.insert(selected.prepared.originalURL).inserted else { continue }

            activeCandidate = selected.candidate
            activeEpisode = request.episode
            activeOriginalURL = selected.prepared.originalURL
            let line = selected.candidate.line
            activeLineName = line
            progress = resume == nil ? "正在打开 \(request.episode.name) · \(line)" : "正在切换到 \(line)"

            let stream = makePlayerItem(asset: selected.asset, title: title, episodeName: request.episode.name, line: line)
            resetMarqueeState(keepNotice: false)
            loadStreamItem(stream, episode: request.episode, generation: gen, onProgress: onProgress)

            if let resume, !(await restore(resume, in: stream, generation: gen)) {
                Self.logger.info("线路无法恢复原进度：\(line, privacy: .public)")
                continue
            } else if !appliedInitialSeek {
                let target = CMTime(seconds: startPosition, preferredTimescale: 600)
                if await restore((target, .nan), in: stream, generation: gen) {
                    appliedInitialSeek = true
                }
            }
            guard !stopped && !Task.isCancelled && playbackGeneration == gen else { return }
            let playbackTime = player.currentTime().seconds
            Self.logger.info("开始尝试线路：\(line, privacy: .public)，进度 \(playbackTime, privacy: .public) 秒")
            player.play()

            let adSummary = selected.prepared.adResult?.summaryText
            let startMark = resume?.time ?? (appliedInitialSeek && startPosition >= 5 ? CMTime(seconds: startPosition, preferredTimescale: 600) : .zero)
            guard await needsFallback(stream, line: line, from: startMark, generation: gen, adSummary: adSummary, onStart: onStart, onProgress: onProgress) else { return }
            guard playbackGeneration == gen else { return }
            Self.logger.info("线路起播失败或持续缓冲：\(line, privacy: .public)")
            let currentSeconds = player.currentTime().seconds
            let bestSeconds = max(currentSeconds.isFinite ? currentSeconds : 0, lastObservedTime.isFinite ? lastObservedTime : 0)
            if bestSeconds > (resume?.time.seconds ?? 0) {
                resume = (CMTime(seconds: bestSeconds, preferredTimescale: 600), stream.duration.seconds)
            }
            // 若该线路已正常播放过（如长时间暂停后 CDN 签名过期或连接断开），优先重新拉取一次当前线路最新地址并在原进度续播
            if bestSeconds >= 5, refreshedAfterStart.insert(selected.candidate.episode.id).inserted {
                triedMedia.remove(selected.prepared.originalURL)
                remaining.insert(selected.candidate, at: 0)
                player.pause()
                progress = "正在恢复播放…"
            } else {
                player.pause()
                progress = "正在切换播放线路"
            }
        }
        guard !stopped && !Task.isCancelled && playbackGeneration == gen else { return }
        error = request.automatic ? "没有可继续播放的线路，可返回选集手动换线。" : "当前线路无法播放，可返回选集使用自动选线。"
        stop()
    }

    func toggleSkipHLSAds(title: String, onStart: @escaping () -> Void, onProgress: ((Double, Double) -> Void)?) {
        let prefs = OnlineAdShieldPreferences.shared
        let nextValue = !prefs.skipHLSAds
        prefs.skipHLSAds = nextValue
        guard let candidate = activeCandidate, let episode = activeEpisode, let originalURL = activeOriginalURL else {
            showNotice(nextValue ? "已开启跳过插播广告" : "已关闭跳过插播广告")
            return
        }
        let savedTime = max(0, player.currentTime().seconds.isFinite ? player.currentTime().seconds : 0)
        let savedDuration = player.currentItem?.duration.seconds ?? .nan
        if savedDuration.isFinite && savedDuration > 10 && savedTime > 1 {
            onProgress?(savedTime, savedDuration)
        }
        reloadTask?.cancel()
        let gen = beginGeneration()
        showNotice(nextValue ? "正在开启去广告并恢复播放…" : "正在切换回原始播放地址…")
        reloadTask = Task { @MainActor [weak self] in
            guard let self else { return }
            let prepared = await HLSAdFilter.prepareCleanStream(for: originalURL, skipAds: nextValue)
            guard !self.stopped, !Task.isCancelled, self.playbackGeneration == gen else { return }
            let asset = AVURLAsset(url: prepared.playURL)
            let stream = self.makePlayerItem(asset: asset, title: title, episodeName: episode.name, line: candidate.line)
            self.resetMarqueeState(keepNotice: true)
            self.loadStreamItem(stream, episode: episode, generation: gen, onProgress: onProgress)
            let resumeTime = CMTime(seconds: savedTime, preferredTimescale: 600)
            if savedTime >= 1 {
                _ = await self.restore((resumeTime, .nan), in: stream, generation: gen)
            }
            guard !self.stopped, !Task.isCancelled, self.playbackGeneration == gen else { return }
            self.player.play()
            let adNotice: String?
            if nextValue {
                adNotice = prepared.adResult?.summaryText ?? "已开启跳过插播广告（本集未检测到插播）"
            } else {
                adNotice = "已关闭跳过插播广告"
            }
            self.progress = nil
            self.showNotice(adNotice)
            let shouldFallback = await self.needsFallback(
                stream,
                line: candidate.line,
                from: savedTime >= 1 ? resumeTime : .zero,
                generation: gen,
                adSummary: nil,
                onStart: onStart,
                onProgress: onProgress
            )
            if shouldFallback && nextValue && prepared.playURL != originalURL && !self.stopped && self.playbackGeneration == gen {
                let fallbackStream = self.makePlayerItem(asset: AVURLAsset(url: originalURL), title: title, episodeName: episode.name, line: candidate.line)
                self.loadStreamItem(fallbackStream, episode: episode, generation: gen, onProgress: onProgress)
                if savedTime >= 1 {
                    _ = await self.restore((resumeTime, .nan), in: fallbackStream, generation: gen)
                }
                self.player.play()
                self.showNotice("过滤清单播放失败，已回退原始地址")
                _ = await self.needsFallback(
                    fallbackStream,
                    line: candidate.line,
                    from: savedTime >= 1 ? resumeTime : .zero,
                    generation: gen,
                    adSummary: nil,
                    onStart: onStart,
                    onProgress: onProgress
                )
            }
        }
    }

    func selectMarqueeMode(_ mode: MarqueeShieldMode) {
        OnlineAdShieldPreferences.shared.marqueeMode = mode
        switch mode {
        case .off:
            marqueeSampleTask?.cancel()
            activeMarqueeTopPct = 0
            showNotice("已关闭顶部跑马灯屏蔽")
        case .mask7, .mask10, .mask14:
            marqueeSampleTask?.cancel()
            if case .mask(let pct) = MarqueeShield.computeAction(mode: mode, detection: nil) {
                activeMarqueeTopPct = pct
                showNotice("已开启顶部遮罩 · \(mode.shortLabel)")
            }
        case .auto:
            if let det = marqueeDetection, det.detected,
               case .mask(let pct) = MarqueeShield.computeAction(mode: .auto, detection: det) {
                activeMarqueeTopPct = pct
                showNotice("已自动遮盖顶部跑马灯")
            } else {
                activeMarqueeTopPct = 0
                marqueeDetection = nil
                marqueeSampleStep = 0
                showNotice("已开启自动识别顶部跑马灯")
                scheduleMarqueeSampling(reset: true, generation: playbackGeneration)
            }
        }
    }

    private func beginGeneration() -> Int {
        playbackGeneration += 1
        marqueeSampleTask?.cancel()
        removeEndObserver()
        endedEpisodeID = nil
        return playbackGeneration
    }

    private func makePlayerItem(asset: AVURLAsset, title: String, episodeName: String, line: String) -> AVPlayerItem {
        let stream = AVPlayerItem(asset: asset)
        stream.externalMetadata = [
            metadata(.commonIdentifierTitle, "\(title) · \(episodeName)"),
            metadata(.commonIdentifierDescription, "播放线路：\(line)")
        ]
        let output = AVPlayerItemVideoOutput(pixelBufferAttributes: [
            kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_32BGRA)
        ])
        output.suppressesPlayerRendering = false
        stream.add(output)
        activeVideoOutput = output
        return stream
    }

    private func resetMarqueeState(keepNotice: Bool) {
        marqueeSampleTask?.cancel()
        marqueeDetection = nil
        marqueeSampleStep = 0
        marqueeSeekChecks = 0
        lastObservedTime = 0
        videoPresentationSize = .zero
        let mode = OnlineAdShieldPreferences.shared.marqueeMode
        if case .mask(let fixed) = MarqueeShield.computeAction(mode: mode, detection: nil) {
            activeMarqueeTopPct = fixed
        } else {
            activeMarqueeTopPct = 0
        }
        if !keepNotice {
            noticeTask?.cancel()
            shieldNotice = nil
        }
    }

    func showNotice(_ text: String?) {
        noticeTask?.cancel()
        guard let text, !text.isEmpty else {
            shieldNotice = nil
            return
        }
        shieldNotice = text
        noticeTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(4.5))
            guard !Task.isCancelled else { return }
            self?.shieldNotice = nil
        }
    }

    private func scheduleMarqueeSampling(reset: Bool, generation gen: Int) {
        guard OnlineAdShieldPreferences.shared.marqueeMode == .auto,
              !(marqueeDetection?.detected ?? false),
              !stopped, playbackGeneration == gen else { return }
        if reset {
            marqueeSampleStep = 0
        }
        guard marqueeSampleStep < Self.marqueeSampleDelays.count else { return }
        let prev = marqueeSampleStep > 0 ? Self.marqueeSampleDelays[marqueeSampleStep - 1] : 0
        let delay = max(0.6, Self.marqueeSampleDelays[marqueeSampleStep] - prev)
        marqueeSampleTask?.cancel()
        marqueeSampleTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(delay))
            guard let self, !Task.isCancelled, self.playbackGeneration == gen else { return }
            await self.runMarqueeSample(generation: gen)
        }
    }

    private func runMarqueeSample(generation gen: Int) async {
        guard !stopped, playbackGeneration == gen,
              OnlineAdShieldPreferences.shared.marqueeMode == .auto,
              let output = activeVideoOutput,
              let item = player.currentItem else { return }
        guard player.timeControlStatus == .playing else {
            marqueeSampleStep += 1
            scheduleMarqueeSampling(reset: false, generation: gen)
            return
        }
        let itemTime = item.currentTime()
        guard itemTime.isValid, itemTime.isNumeric,
              let pixelBuffer = output.copyPixelBuffer(forItemTime: itemTime, itemTimeForDisplay: nil) else {
            marqueeSampleStep += 1
            scheduleMarqueeSampling(reset: false, generation: gen)
            return
        }
        let detection = await Task.detached(priority: .utility) {
            MarqueeShield.detectTopMarquee(pixelBuffer: pixelBuffer)
        }.value
        guard !stopped, !Task.isCancelled, playbackGeneration == gen,
              OnlineAdShieldPreferences.shared.marqueeMode == .auto else { return }
        if detection.detected,
           case .mask(let pct) = MarqueeShield.computeAction(mode: .auto, detection: detection) {
            marqueeDetection = detection
            activeMarqueeTopPct = pct
            Self.logger.info("已识别顶部跑马灯：\(detection.reason, privacy: .public)，遮罩高度 \(Int((pct * 100).rounded()), privacy: .public)%")
            showNotice("已自动遮盖顶部跑马灯")
        } else {
            marqueeSampleStep += 1
            scheduleMarqueeSampling(reset: false, generation: gen)
        }
    }

    private nonisolated static func resolve(_ candidate: PlaybackCandidate, skipAds: Bool) async throws -> ReadyLine {
        let address = try await KekeCatalog.shared.media(candidate.episode)
        let prepared = await HLSAdFilter.prepareCleanStream(for: address, skipAds: skipAds)
        return ReadyLine(candidate: candidate, prepared: prepared, asset: AVURLAsset(url: prepared.playURL))
    }

    private nonisolated static func fastest(_ candidates: [PlaybackCandidate], skipAds: Bool) async -> LineSelection {
        await withTaskGroup(of: ProbeResult.self) { group in
            for candidate in candidates {
                group.addTask {
                    let started = ContinuousClock.now
                    do {
                        let ready = try await resolve(candidate, skipAds: skipAds)
                        let playable = try await withTaskCancellationHandler {
                            try Task.checkCancellation()
                            return try await ready.asset.load(.isPlayable)
                        } onCancel: {
                            ready.asset.cancelLoading()
                        }
                        guard playable else { return .failed(candidate.episode.id) }
                        let elapsed = started.duration(to: ContinuousClock.now).components
                        let milliseconds = elapsed.seconds * 1_000 + elapsed.attoseconds / 1_000_000_000_000_000
                        logger.info("线路检测就绪：\(candidate.line, privacy: .public)，\(milliseconds, privacy: .public) 毫秒")
                        return .ready(ready)
                    } catch {
                        return .failed(candidate.episode.id)
                    }
                }
            }
            group.addTask {
                try? await Task.sleep(for: .seconds(7))
                return .deadline
            }
            defer { group.cancelAll() }
            var rejected: Set<URL> = []
            for await result in group {
                switch result {
                case .ready(let ready): return .ready(ready, excluding: rejected)
                case .failed(let id):
                    rejected.insert(id)
                    if rejected.count == candidates.count { return .unavailable(timedOut: []) }
                case .deadline:
                    return .unavailable(timedOut: candidates.filter { !rejected.contains($0.episode.id) })
                }
            }
            return .unavailable(timedOut: [])
        }
    }

    private func needsFallback(
        _ stream: AVPlayerItem,
        line: String,
        from start: CMTime,
        generation gen: Int,
        adSummary: String?,
        onStart: () -> Void,
        onProgress: ((Double, Double) -> Void)?
    ) async -> Bool {
        let clock = ContinuousClock()
        let openedAt = clock.now
        var waitingSince: ContinuousClock.Instant?
        var lastSavedAt = clock.now
        var started = false
        while !stopped && !Task.isCancelled && playbackGeneration == gen && player.currentItem === stream {
            if let ep = activeEpisode, endedEpisodeID == ep.id { return false }
            let current = player.currentTime().seconds
            let duration = stream.duration.seconds
            if stream.status == .failed || player.error != nil {
                if started && Self.isNearEnd(current: current, lastObserved: lastObservedTime, duration: duration) {
                    if let ep = activeEpisode {
                        markCurrentItemFinished(stream, episode: ep, generation: gen, onProgress: onProgress)
                    } else if duration.isFinite && duration > 0 {
                        onProgress?(duration, duration)
                    }
                    return false
                }
                return true
            }
            let presSize = stream.presentationSize
            if presSize.width > 1 && presSize.height > 1 && presSize != videoPresentationSize {
                videoPresentationSize = presSize
            }
            if started && duration.isFinite && duration > 0 && current >= duration - 0.2 {
                if let ep = activeEpisode {
                    markCurrentItemFinished(stream, episode: ep, generation: gen, onProgress: onProgress)
                } else {
                    onProgress?(duration, duration)
                }
                return false
            }
            if !started && current > start.seconds + 0.15 {
                started = true
                lastObservedTime = current
                progress = nil
                if !recordedStart {
                    recordedStart = true
                    onStart()
                }
                if let adSummary {
                    showNotice(adSummary)
                }
                syncIdleTimer()
                scheduleMarqueeSampling(reset: true, generation: gen)
                Self.logger.info("线路已经出画：\(line, privacy: .public)，进度 \(current, privacy: .public) 秒")
            } else if started && current.isFinite {
                if abs(current - lastObservedTime) >= 4.0,
                   OnlineAdShieldPreferences.shared.marqueeMode == .auto,
                   !(marqueeDetection?.detected ?? false),
                   marqueeSeekChecks < 3 {
                    marqueeSeekChecks += 1
                    scheduleMarqueeSampling(reset: true, generation: gen)
                }
                lastObservedTime = current
            }
            if started && lastSavedAt.duration(to: clock.now) >= .seconds(5) {
                lastSavedAt = clock.now
                syncIdleTimer()
                if current.isFinite && duration.isFinite && duration > 10 {
                    onProgress?(current, duration)
                }
            }
            if player.timeControlStatus == .waitingToPlayAtSpecifiedRate {
                if waitingSince == nil { waitingSince = clock.now }
                if let waitingSince, waitingSince.duration(to: clock.now) >= .seconds(started ? 10 : 12) {
                    if started && Self.isNearEnd(current: current, lastObserved: lastObservedTime, duration: duration) {
                        if let ep = activeEpisode {
                            markCurrentItemFinished(stream, episode: ep, generation: gen, onProgress: onProgress)
                        } else if duration.isFinite && duration > 0 {
                            onProgress?(duration, duration)
                        }
                        return false
                    }
                    return true
                }
            } else {
                waitingSince = nil
            }
            if !started && openedAt.duration(to: clock.now) >= .seconds(12) { return true }
            do { try await Task.sleep(for: .milliseconds(300)) } catch { return false }
        }
        return false
    }

    private func restore(_ resume: (time: CMTime, duration: Double), in stream: AVPlayerItem, generation gen: Int) async -> Bool {
        let clock = ContinuousClock()
        let deadline = clock.now + .seconds(8)
        while clock.now < deadline && !stopped && !Task.isCancelled && playbackGeneration == gen {
            if stream.status == .failed { return false }
            if stream.status == .readyToPlay {
                let duration = stream.duration.seconds
                if resume.duration.isFinite && duration.isFinite && abs(duration - resume.duration) > 15 { return false }
                if stream.seekableTimeRanges.contains(where: { $0.timeRangeValue.containsTime(resume.time) }) {
                    return await player.seek(to: resume.time, toleranceBefore: .zero, toleranceAfter: .zero)
                }
            }
            do { try await Task.sleep(for: .milliseconds(150)) } catch { return false }
        }
        return false
    }

    private func metadata(_ identifier: AVMetadataIdentifier, _ value: String) -> AVMetadataItem {
        let item = AVMutableMetadataItem()
        item.identifier = identifier
        item.value = value as NSString
        return item
    }

    func stop(onProgress: ((Double, Double) -> Void)? = nil) {
        if endedEpisodeID == nil, let item = player.currentItem {
            let current = player.currentTime().seconds
            let duration = item.duration.seconds
            if current.isFinite && duration.isFinite && duration > 10 && current > 1 {
                onProgress?(current, duration)
            }
        }
        stopped = true
        playbackGeneration += 1
        removeEndObserver()
        endedEpisodeID = nil
        marqueeSampleTask?.cancel()
        noticeTask?.cancel()
        reloadTask?.cancel()
        activeVideoOutput = nil
        activeLineName = nil
        player.pause()
        player.replaceCurrentItem(with: nil)
        hasItem = false
        idleTimerGuard.release(token: idleTimerToken)
        CleanPlaylistServer.shared.clearAll()
    }
}
