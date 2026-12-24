import SwiftUI

/// 为横向滚动条添加左右边缘柔化渐隐，同时保留聚焦放大外扩与安全区内的清晰显示。
struct EdgeFadeHorizontal: ViewModifier {
    var edgeWidth: CGFloat = 46

    func body(content: Content) -> some View {
        content
            .mask {
                HStack(spacing: 0) {
                    LinearGradient(
                        colors: [.clear, .black],
                        startPoint: .leading,
                        endPoint: .trailing
                    )
                    .frame(width: edgeWidth)
                    Rectangle().fill(Color.black)
                    LinearGradient(
                        colors: [.black, .clear],
                        startPoint: .leading,
                        endPoint: .trailing
                    )
                    .frame(width: edgeWidth)
                }
            }
    }
}

extension View {
    func horizontalEdgeFade(width: CGFloat = 46) -> some View {
        modifier(EdgeFadeHorizontal(edgeWidth: width))
    }
}

/// 线上「首页」（同步 Mac 端无框全景焦点图 + 继续观看 + 我的收藏 + 热播货架）。
struct OnlineHomeScreen: View {
    let history: [PlaybackHistoryEntry]
    let onOpenChannel: (Channel) -> Void
    let onOpenFavorites: () -> Void
    let onOpenHistory: () -> Void
    let onRemoveHistory: (Int) -> Void

    @ObservedObject private var watchStore = OnlineWatchStore.shared
    @ObservedObject private var favoritesStore = OnlineFavoritesStore.shared

    @State private var shelves: [(channel: Channel, title: String, items: [CatalogTitle])] = []
    @State private var isLoading = true
    @State private var failure: String?
    @State private var attempt = 0

    @State private var spotlightIndex = 0
    @State private var spotlightMeta: [Int: OnlineEnrichedMetadata] = [:]
    @State private var spotlightSynopses: [Int: String] = [:]
    @FocusState private var focusedPick: Int?

    private var spotlightItems: [CatalogTitle] {
        guard let movies = shelves.first(where: { $0.channel == .movies })?.items else { return [] }
        return Array(movies.prefix(3))
    }

    private var activeSpotlight: CatalogTitle? {
        let items = spotlightItems
        guard !items.isEmpty else { return nil }
        return items[min(spotlightIndex, items.count - 1)]
    }

    private var continueEntries: [(entry: PlaybackHistoryEntry, state: LocalWatchState?)] {
        Array(history.prefix(10)).map { entry in
            (entry, watchStore.state(titleID: entry.title.id, episode: entry.episode))
        }
    }

    private var visibleShelves: [(channel: Channel, title: String, items: [CatalogTitle])] {
        let spotlightIDs = Set(spotlightItems.map(\.id))
        return shelves.compactMap { shelf in
            let filtered = shelf.channel == .movies
                ? shelf.items.filter { !spotlightIDs.contains($0.id) }
                : shelf.items
            return filtered.isEmpty ? nil : (shelf.channel, shelf.title, Array(filtered.prefix(16)))
        }
    }

    var body: some View {
        ZStack(alignment: .top) {
            TVTheme.background.ignoresSafeArea()

            if isLoading && shelves.isEmpty {
                homeSkeleton
            } else if let failure, shelves.isEmpty {
                ScreenMessage(symbol: "exclamationmark.circle", message: failure) {
                    attempt += 1
                }
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 26) {
                        if let active = activeSpotlight {
                            panoramicSpotlight(active: active, items: spotlightItems)
                        }

                        if !continueEntries.isEmpty {
                            continueSection
                        }

                        if !favoritesStore.items.isEmpty {
                            favoritesSection
                        }

                        ForEach(visibleShelves, id: \.channel) { shelf in
                            recommendationShelf(channel: shelf.channel, title: shelf.title, items: shelf.items)
                        }
                    }
                    .padding(.bottom, 76)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .ignoresSafeArea(.container, edges: .horizontal)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .onChange(of: focusedPick) { _, newValue in
            guard let newValue, newValue != spotlightIndex, newValue < spotlightItems.count else { return }
            withAnimation(.easeInOut(duration: 0.28)) {
                spotlightIndex = newValue
            }
        }
        .task(id: attempt) {
            await loadHome()
        }
        .task(id: activeSpotlight?.id) {
            if let active = activeSpotlight {
                await enrichSpotlight(active)
            }
        }
    }

    // MARK: - Borderless Panoramic Spotlight

    private func panoramicSpotlight(active: CatalogTitle, items: [CatalogTitle]) -> some View {
        let meta = spotlightMeta[active.id]
        let displayRating = active.rating ?? meta?.rating
        let synopsis = spotlightSynopses[active.id] ?? meta?.overview ?? ""
        let isFav = favoritesStore.isFavorited(titleID: active.id)

        return ZStack(alignment: .bottomLeading) {
            // 全屏无边框宽幅剧照（四边平滑融入纯净黑底，彻底消除卡片框感与硬切边）
            ZStack(alignment: .topTrailing) {
                if let fanart = meta?.backdropURL {
                    TVArtworkImage(url: fanart, contentMode: .fill, alignment: .top, maxPixelSize: 1600) {
                        TVCanvasBackground(ambientArtworkURL: active.poster)
                    }
                } else {
                    TVCanvasBackground(ambientArtworkURL: active.poster)
                }

                LinearGradient(
                    stops: [
                        .init(color: TVTheme.background, location: 0.0),
                        .init(color: TVTheme.background, location: 0.05),
                        .init(color: TVTheme.background.opacity(0.92), location: 0.16),
                        .init(color: TVTheme.background.opacity(0.68), location: 0.30),
                        .init(color: TVTheme.background.opacity(0.18), location: 0.56),
                        .init(color: .clear, location: 0.72),
                        .init(color: .clear, location: 0.80),
                        .init(color: TVTheme.background.opacity(0.55), location: 0.89),
                        .init(color: TVTheme.background, location: 0.95),
                        .init(color: TVTheme.background, location: 1.0)
                    ],
                    startPoint: .leading,
                    endPoint: .trailing
                )

                LinearGradient(
                    stops: [
                        .init(color: TVTheme.background, location: 0.0),
                        .init(color: TVTheme.background.opacity(0.45), location: 0.11),
                        .init(color: .clear, location: 0.28),
                        .init(color: TVTheme.background.opacity(0.42), location: 0.66),
                        .init(color: TVTheme.background.opacity(0.92), location: 0.88),
                        .init(color: TVTheme.background, location: 1.0)
                    ],
                    startPoint: .top,
                    endPoint: .bottom
                )
            }
            .frame(height: 468)
            .clipped()
            .allowsHitTesting(false)

            VStack(alignment: .leading, spacing: 16) {
                VStack(alignment: .leading, spacing: 10) {
                    if let logoURL = meta?.logoURL {
                        TVArtworkImage(url: logoURL, contentMode: .fit, alignment: .bottomLeading, maxPixelSize: 800) {
                            spotlightTitleText(active.name)
                        }
                        .frame(width: 460, height: 92, alignment: .bottomLeading)
                        .shadow(color: .black.opacity(0.75), radius: 18, y: 6)
                    } else {
                        spotlightTitleText(active.name)
                    }

                    HStack(spacing: 14) {
                        if let displayRating, displayRating > 0 {
                            HStack(spacing: 5) {
                                Image(systemName: "star.fill")
                                    .font(.system(size: 17, weight: .bold))
                                    .foregroundStyle(TVTheme.accent)
                                Text(active.rating != nil
                                     ? String(format: "豆瓣 %.1f", displayRating)
                                     : String(format: "%.1f", displayRating))
                                    .fontWeight(.bold)
                                    .monospacedDigit()
                                    .foregroundStyle(TVTheme.accent)
                            }
                        }
                        if !active.subtitle.isEmpty {
                            Text(active.subtitle)
                                .foregroundStyle(TVTheme.primaryText.opacity(0.86))
                                .lineLimit(1)
                        }
                        if let genres = meta?.genres, !genres.isEmpty {
                            Text(genres.prefix(3).joined(separator: " · "))
                                .foregroundStyle(TVTheme.secondaryText)
                                .lineLimit(1)
                        }
                    }
                    .font(.system(size: 22, weight: .medium))

                    if !synopsis.isEmpty {
                        Text(synopsis)
                            .font(.system(size: 22, weight: .regular))
                            .foregroundStyle(Color.white.opacity(0.82))
                            .lineSpacing(5)
                            .lineLimit(2)
                            .frame(maxWidth: 760, alignment: .leading)
                            .shadow(color: .black.opacity(0.55), radius: 8, y: 2)
                    }
                }

                HStack(spacing: 14) {
                    NavigationLink(value: active) {
                        HStack(spacing: 10) {
                            Image(systemName: "play.fill")
                                .font(.system(size: 22, weight: .bold))
                            Text("查看详情")
                        }
                    }
                    .buttonStyle(TVPillStyle(primary: true, compact: true))
                    .focusEffectDisabled()

                    Button {
                        favoritesStore.toggle(title: active, note: active.subtitle)
                    } label: {
                        Image(systemName: isFav ? "bookmark.fill" : "bookmark")
                            .font(.system(size: 23, weight: .semibold))
                            .foregroundStyle(isFav ? TVTheme.accent : TVTheme.primaryText)
                            .frame(width: 28, height: 28)
                    }
                    .buttonStyle(TVPillStyle(selected: isFav, compact: true))
                    .focusEffectDisabled()
                    .accessibilityLabel(isFav ? "已收藏，点击取消收藏" : "收藏")
                }

                if items.count > 1 {
                    HStack(spacing: 14) {
                        ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                            Button {
                                withAnimation(.easeInOut(duration: 0.25)) {
                                    spotlightIndex = index
                                }
                            } label: {
                                SpotlightPickCard(item: item, selected: index == spotlightIndex)
                            }
                            .buttonStyle(UnstyledButtonStyle())
                            .focusEffectDisabled()
                            .focused($focusedPick, equals: index)
                        }
                    }
                    .padding(.top, 2)
                }
            }
            .padding(.horizontal, TVNativeMetrics.fullBleedHorizontalInset)
            .padding(.bottom, 14)
        }
        .frame(maxWidth: .infinity, minHeight: 468, alignment: .bottomLeading)
        .focusSection()
    }

    private func spotlightTitleText(_ name: String) -> some View {
        Text(name)
            .font(.system(size: 56, weight: .bold))
            .tracking(-0.8)
            .foregroundStyle(Color.white)
            .lineLimit(2)
            .frame(maxWidth: 760, alignment: .leading)
            .shadow(color: .black.opacity(0.76), radius: 20, y: 6)
            .accessibilityAddTraits(.isHeader)
    }

    // MARK: - Continue Watching Rail

    private var continueSection: some View {
        VStack(alignment: .leading, spacing: 14) {
            shelfHeader(title: "继续观看", actionTitle: "全部记录", action: onOpenHistory)

            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 26) {
                    ForEach(continueEntries, id: \.entry.id) { item in
                        NavigationLink(value: item.entry) {
                            OnlineContinueCard(entry: item.entry, state: item.state)
                        }
                        .buttonStyle(UnstyledButtonStyle())
                        .focusEffectDisabled()
                        .contextMenu {
                            let isFav = favoritesStore.isFavorited(titleID: item.entry.title.id)
                            Button {
                                favoritesStore.toggle(title: item.entry.title, note: item.entry.episode.name)
                            } label: {
                                Label(isFav ? "取消收藏" : "加入收藏", systemImage: isFav ? "bookmark.slash" : "bookmark")
                            }
                            Button(role: .destructive) {
                                onRemoveHistory(item.entry.title.id)
                            } label: {
                                Label("移除此条记录", systemImage: "trash")
                            }
                        }
                    }
                }
                .padding(.horizontal, TVNativeMetrics.fullBleedHorizontalInset)
                .padding(.vertical, 16)
            }
            .horizontalEdgeFade(width: 52)
            .focusSection()
        }
    }

    // MARK: - Favorites Rail

    private var favoritesSection: some View {
        VStack(alignment: .leading, spacing: 14) {
            shelfHeader(title: "我的收藏", actionTitle: "全部收藏", action: onOpenFavorites)

            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 23) {
                    ForEach(favoritesStore.items.prefix(16)) { fav in
                        NavigationLink(value: fav.title) {
                            PosterCard(title: fav.title, titleLines: 1, titleSize: 23, isFavoritedBadge: true)
                                .frame(width: 214)
                        }
                        .buttonStyle(UnstyledButtonStyle())
                        .focusEffectDisabled()
                        .contextMenu {
                            Button(role: .destructive) {
                                favoritesStore.remove(titleID: fav.title.id)
                            } label: {
                                Label("取消收藏", systemImage: "bookmark.slash")
                            }
                        }
                    }
                }
                .padding(.horizontal, TVNativeMetrics.fullBleedHorizontalInset)
                .padding(.vertical, 14)
            }
            .horizontalEdgeFade(width: 52)
            .focusSection()
        }
    }

    // MARK: - Hot Shelves

    private func recommendationShelf(channel: Channel, title: String, items: [CatalogTitle]) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            shelfHeader(title: title, actionTitle: "更多\(channel.title)") {
                onOpenChannel(channel)
            }

            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 23) {
                    ForEach(items) { item in
                        NavigationLink(value: item) {
                            PosterCard(title: item, titleLines: 1, titleSize: 23)
                                .frame(width: 214)
                        }
                        .buttonStyle(UnstyledButtonStyle())
                        .focusEffectDisabled()
                        .contextMenu {
                            let isFav = favoritesStore.isFavorited(titleID: item.id)
                            Button {
                                favoritesStore.toggle(title: item, note: item.subtitle)
                            } label: {
                                Label(isFav ? "取消收藏" : "加入收藏", systemImage: isFav ? "bookmark.slash" : "bookmark")
                            }
                        }
                    }
                }
                .padding(.horizontal, TVNativeMetrics.fullBleedHorizontalInset)
                .padding(.vertical, 14)
            }
            .horizontalEdgeFade(width: 52)
            .focusSection()
        }
    }

    private func shelfHeader(title: String, actionTitle: String, action: @escaping () -> Void) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 16) {
            Text(title)
                .font(TVTheme.sectionTitle)
                .foregroundStyle(TVTheme.primaryText)
                .accessibilityAddTraits(.isHeader)
            Button(action: action) {
                HStack(spacing: 4) {
                    Text(actionTitle)
                    Image(systemName: "chevron.right")
                        .font(.system(size: 16, weight: .semibold))
                }
                .font(.system(size: 21, weight: .medium))
                .foregroundStyle(TVTheme.secondaryText)
                .padding(.horizontal, 14)
                .padding(.vertical, 6)
            }
            .buttonStyle(ShelfActionButtonStyle())
            .focusEffectDisabled()
            Spacer()
        }
        .padding(.horizontal, TVNativeMetrics.fullBleedHorizontalInset)
    }

    // MARK: - Loading Skeleton

    private var homeSkeleton: some View {
        VStack(alignment: .leading, spacing: 36) {
            RoundedRectangle(cornerRadius: 0, style: .continuous)
                .fill(TVTheme.surface.opacity(0.45))
                .frame(height: 468)

            HStack(spacing: 23) {
                ForEach(0..<7, id: \.self) { _ in
                    VStack(alignment: .leading, spacing: 10) {
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .fill(TVTheme.surface)
                            .frame(width: 214, height: 321)
                        RoundedRectangle(cornerRadius: 6, style: .continuous)
                            .fill(TVTheme.surface)
                            .frame(width: 140, height: 18)
                    }
                }
            }
            .padding(.horizontal, TVNativeMetrics.fullBleedHorizontalInset)
        }
        .ignoresSafeArea(.container, edges: .horizontal)
        .accessibilityLabel("正在载入首页推荐")
    }

    // MARK: - Data Loading

    private func loadHome() async {
        isLoading = true
        failure = nil
        let loaded = await KekeCatalog.shared.homeShelves()
        guard !Task.isCancelled else { return }
        if loaded.isEmpty {
            failure = "推荐暂时无法加载，请检查网络后重试。"
        } else {
            shelves = loaded
            // 预热首屏 3 张焦点电影的 TMDB 背景图与 ClearLogo
            for item in Array(spotlightItems.prefix(3)) {
                Task { await enrichSpotlight(item) }
            }
        }
        isLoading = false
    }

    private func enrichSpotlight(_ item: CatalogTitle) async {
        if spotlightMeta[item.id] == nil {
            if let cached = await OnlineMetadataEnricher.shared.cached(titleID: item.id) {
                spotlightMeta[item.id] = cached
            } else {
                let meta = await OnlineMetadataEnricher.shared.enrich(
                    title: item,
                    detail: nil,
                    tmdbKeyOverride: LocalLibraryCoordinator.shared.durable.tmdbKeyOverride
                )
                if let meta, !Task.isCancelled {
                    spotlightMeta[item.id] = meta
                }
            }
        }
        if spotlightSynopses[item.id] == nil, (spotlightMeta[item.id]?.overview ?? "").isEmpty {
            if let detail = try? await KekeCatalog.shared.detail(item), !detail.synopsis.isEmpty, !Task.isCancelled {
                spotlightSynopses[item.id] = detail.synopsis
            }
        }
    }
}

private struct SpotlightPickCard: View {
    let item: CatalogTitle
    let selected: Bool
    @Environment(\.isFocused) private var focused
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        HStack(spacing: 12) {
            TVArtworkImage(url: item.poster, contentMode: .fill, alignment: .top, maxPixelSize: 120) {
                RoundedRectangle(cornerRadius: 8, style: .continuous).fill(TVTheme.surfaceElevated)
            }
            .frame(width: 44, height: 62)
            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))

            Text(item.name)
                .font(.system(size: 21, weight: focused || selected ? .semibold : .medium))
                .foregroundStyle(focused ? TVTheme.focusInk : (selected ? TVTheme.primaryText : TVTheme.secondaryText))
                .lineLimit(1)
        }
        .padding(.leading, 8)
        .padding(.trailing, 20)
        .padding(.vertical, 8)
        .frame(maxWidth: 270, alignment: .leading)
        .background {
            if focused {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(TVTheme.focusSurface)
                    .shadow(color: .black.opacity(0.6), radius: 16, y: 8)
            } else if selected {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(Color(white: 0.20, opacity: 0.86))
            } else {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(Color(white: 0.11, opacity: 0.72))
            }
        }
        .overlay {
            if !focused {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .strokeBorder(selected ? Color.white.opacity(0.32) : Color.white.opacity(0.11), lineWidth: 0.9)
            }
        }
        .scaleEffect(focused && !reduceMotion ? 1.045 : 1.0)
        .animation(.spring(response: 0.16, dampingFraction: 0.86), value: focused)
    }
}

private struct ShelfActionButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        ShelfActionFace(label: configuration.label)
    }
}

private struct ShelfActionFace<Content: View>: View {
    let label: Content
    @Environment(\.isFocused) private var focused

    var body: some View {
        label
            .foregroundStyle(focused ? TVTheme.focusInk : TVTheme.secondaryText)
            .background {
                if focused {
                    Capsule(style: .continuous).fill(TVTheme.focusSurface)
                } else {
                    Capsule(style: .continuous).fill(Color.clear)
                }
            }
            .animation(.easeOut(duration: 0.15), value: focused)
    }
}

/// 线上「收藏」页（同步 Mac 端 `#/favorites` 独立视图）。
struct OnlineFavoritesScreen: View {
    @ObservedObject private var favoritesStore = OnlineFavoritesStore.shared
    @State private var confirmClear = false

    var body: some View {
        VStack(alignment: .leading, spacing: 24) {
            HStack(alignment: .center, spacing: 18) {
                Text("我的收藏")
                    .font(.system(size: 36, weight: .bold))
                    .foregroundStyle(TVTheme.primaryText)
                    .accessibilityAddTraits(.isHeader)
                if !favoritesStore.items.isEmpty {
                    Text("共 \(favoritesStore.items.count) 部")
                        .font(.system(size: 21, weight: .medium).monospacedDigit())
                        .foregroundStyle(TVTheme.secondaryText)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 6)
                        .background(TVTheme.surface, in: Capsule(style: .continuous))
                }
                Spacer()
                if !favoritesStore.items.isEmpty {
                    Button {
                        confirmClear = true
                    } label: {
                        Label("清空收藏", systemImage: "trash")
                    }
                    .buttonStyle(TVPillStyle(compact: true))
                    .focusEffectDisabled()
                }
            }
            .padding(.horizontal, 14)
            .zIndex(1)

            if favoritesStore.items.isEmpty {
                ScreenMessage(symbol: "bookmark", message: "还没有收藏影片，在详情页点击书签即可收藏想看的内容")
            } else {
                ScrollView {
                    let columns = Array(repeating: GridItem(.flexible(minimum: 200), spacing: 30, alignment: .top), count: 5)
                    LazyVGrid(columns: columns, alignment: .leading, spacing: 34) {
                        ForEach(favoritesStore.items) { fav in
                            NavigationLink(value: fav.title) {
                                PosterCard(title: fav.title, titleLines: 2, titleSize: 25, isFavoritedBadge: true)
                            }
                            .buttonStyle(UnstyledButtonStyle())
                            .focusEffectDisabled()
                            .contextMenu {
                                Button(role: .destructive) {
                                    favoritesStore.remove(titleID: fav.title.id)
                                } label: {
                                    Label("取消收藏", systemImage: "bookmark.slash")
                                }
                            }
                        }
                    }
                    .padding(.vertical, 16)
                    .padding(.horizontal, 14)
                }
                .padding(.horizontal, 14)
            }
        }
        .padding(.horizontal, TVTheme.pageInset)
        .padding(.top, 10)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .alert("清空全部收藏？", isPresented: $confirmClear) {
            Button("清空", role: .destructive) {
                favoritesStore.clearAll()
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("清空后不会影响播放记录与在线片源。")
        }
    }
}
