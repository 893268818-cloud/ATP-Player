package app.atp.player.androidtv;

import org.jsoup.Jsoup;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class CatalogTest {
    @Test
    public void varietyVersionsStayDistinctAcrossLines() throws Exception {
        Catalog.Detail detail = Catalog.parseDetail(Jsoup.parse("""
                <a class="source-item"><span class="source-item-label">线路甲</span></a>
                <a class="source-item"><span class="source-item-label">线路乙</span></a>
                <div class="episode-list">
                  <a class="episode-item" href="/play/8-1-1.html">第20261125期 加更</a>
                  <a class="episode-item" href="/play/8-1-2.html">第20261125期 日落老友局</a>
                  <a class="episode-item" href="/play/9-1-1.html">其他节目</a>
                </div>
                <div class="episode-list">
                  <a class="episode-item" href="/play/8-2-1.html">第20261125期 日落老友局</a>
                  <a class="episode-item" href="/play/8-2-2.html">第20261125期 加更</a>
                </div>
                """), 8);
        assertEquals(2, detail.lines().get(0).episodes().size());
        Catalog.Episode episode = detail.lines().get(0).episodes().get(0);
        assertEquals("第20261125期 加更", episode.name());
        List<Catalog.Candidate> automatic = detail.candidates(episode, -1);
        assertEquals(2, automatic.size());
        assertEquals("/play/8-2-2.html", automatic.get(1).episode().address().getPath());
        assertEquals(Arrays.asList(automatic.get(1)), detail.candidates(episode, 1));
    }

    @Test
    public void alternateLineMustHaveExactlyOneMatchingEpisode() throws Exception {
        Catalog.Detail detail = Catalog.parseDetail(Jsoup.parse("""
                <div class="episode-list">
                  <a class="episode-item" href="/play/8-1-1.html">第０１集</a>
                </div>
                <div class="episode-list">
                  <a class="episode-item" href="/play/8-2-2.html">Episode 1</a>
                </div>
                <div class="episode-list">
                  <a class="episode-item" href="/play/8-3-1.html">第1集</a>
                  <a class="episode-item" href="/play/8-3-2.html">EP01</a>
                </div>
                """), 8);
        Catalog.Episode episode = detail.lines().get(0).episodes().get(0);
        assertEquals(2, detail.candidates(episode, -1).size());
        assertTrue(detail.candidates(episode, 2).isEmpty());
    }

    @Test
    public void mergeCatalogTitlesDoesNotOverwriteCrossSeriesPosters() {
        Catalog.Title rubble = new Catalog.Title(247689L, "汪汪队之小砾与工程家族",
                "https://vres.jzxjlj.com/rubble.jpg", "26集", "7.1");
        Catalog.Title pawEn = new Catalog.Title(400000101L, "汪汪队立大功 第一季 英文版",
                "https://www.mdzypic.com/paw.jpg", "23集 · 英文原声", "", "archive:verified:paw-s01");
        Catalog.Title rubbleEnNoPoster = new Catalog.Title(400000999L, "汪汪队之小砾与工程家族 第一季 英文版",
                "https://archive.org/services/img/rubble", "26集 · 英文原版", "", "archive:rubble:S01");

        List<Catalog.Title> merged = Catalog.mergeCatalogTitles(
                List.of(rubble), List.of(pawEn, rubbleEnNoPoster), false);

        assertEquals(3, merged.size());
        assertEquals("https://www.mdzypic.com/paw.jpg", merged.get(1).poster());
        assertEquals("https://vres.jzxjlj.com/rubble.jpg", merged.get(2).poster());
    }

    @Test
    public void detailMetaLineDeduplicatesYearsAndGenres() {
        OnlineMetadataEnricher.Metadata meta = new OnlineMetadataEnricher.Metadata(
                "", "", "", "2023", "动画 / 儿童", "7.1",
                List.of(), java.util.Map.of(), true);
        Catalog.Detail detail = new Catalog.Detail("", "2026  ·  加拿大  ·  欧美动漫", List.of());
        assertEquals("2026  ·  动画 / 儿童  ·  加拿大", DetailPane.buildMetaLine(meta, detail, ""));

        Catalog.Detail sameYear = new Catalog.Detail("", "2023  ·  美国  ·  动画", List.of());
        assertEquals("2023  ·  动画 / 儿童  ·  美国", DetailPane.buildMetaLine(meta, sameYear, ""));
    }

    @Test
    public void spotlightPicksPreferHighRatedFamilySafeAndRotateAcrossRounds() {
        Catalog.Title thriller = new Catalog.Title(1L, "以他人之名", "p1", "HD中字", "8.4");
        Catalog.Title goodMovie = new Catalog.Title(2L, "人生来点甜", "p2", "HD", "7.5");
        Catalog.Title lowMovie = new Catalog.Title(3L, "普通的爱", "p3", "HD", "5.0");
        Catalog.Title series1 = new Catalog.Title(10L, "云初令", "p10", "全24集", "7.8");
        Catalog.Title series2 = new Catalog.Title(11L, "山河月明", "p11", "全40集", "8.2");
        Catalog.Title anime1 = new Catalog.Title(20L, "凡人修仙传", "p20", "更新至205集", "8.5");
        Catalog.Title anime2 = new Catalog.Title(21L, "仙逆", "p21", "更新至172集", "8.1");

        List<Catalog.HomeShelf> shelves = List.of(
                new Catalog.HomeShelf(Catalog.Channel.MOVIES, "电影", List.of(thriller, lowMovie, goodMovie)),
                new Catalog.HomeShelf(Catalog.Channel.SERIES, "电视剧", List.of(series1, series2)),
                new Catalog.HomeShelf(Catalog.Channel.ANIMATION, "动漫", List.of(anime1, anime2))
        );
        OnlineMetadataEnricher.Metadata thrillerMeta = new OnlineMetadataEnricher.Metadata(
                "", "", "", "2026", "悬疑 / 惊悚 / 犯罪", "8.4",
                List.of(), java.util.Map.of(), false);

        List<Catalog.Title> round0 = OnlineHomePane.selectSpotlightPicks(
                shelves, 0, java.util.Set.of(), java.util.Map.of(1L, thrillerMeta));
        List<Catalog.Title> round1 = OnlineHomePane.selectSpotlightPicks(
                shelves, 1, java.util.Set.of(1L), java.util.Map.of());
        List<Catalog.Title> round2 = OnlineHomePane.selectSpotlightPicks(
                shelves, 2, java.util.Set.of(1L), java.util.Map.of());

        assertEquals(3, round0.size());
        // 惊悚片被跳过，首张为高分合家欢电影（而非 5.0 低分片）
        assertTrue(round0.stream().noneMatch(t -> t.id() == 1L));
        assertEquals(2L, round0.get(0).id());
        // 不同轮次领衔首图自动轮换，不再长期死绑同一部片
        assertTrue(round0.get(0).id() != round1.get(0).id());
        assertTrue(round1.get(0).id() != round2.get(0).id());
        assertTrue(round1.stream().noneMatch(t -> t.id() == 1L));
    }

    @Test
    public void season2PlusUsesSeasonBackdropAndSeasonCastInsteadOfSeason1() throws Exception {
        org.json.JSONObject s4Json = new org.json.JSONObject("{"
                + "\"episodes\":[{\"episode_number\":1,\"still_path\":\"/ihhPrHJhamp5iGu6LACWMzTT94r.jpg\"}],"
                + "\"credits\":{\"cast\":[{\"name\":\"利亚姆·海姆斯沃斯\",\"character\":\"Geralt of Rivia\",\"profile_path\":\"/liam.jpg\"}]}"
                + "}");
        String seriesBg = "https://image.tmdb.org/t/p/w1280/foGkPxpw9h8zln81j63mix5B7m8.jpg";

        // 第 4 季切换为当季高清横幅剧照（新演员利亚姆·海姆斯沃斯），第 1 季保留官方剧集总背景
        assertEquals("https://image.tmdb.org/t/p/w1280/ihhPrHJhamp5iGu6LACWMzTT94r.jpg",
                OnlineMetadataEnricher.resolveBackdropUrl(seriesBg, s4Json, 4));
        assertEquals(seriesBg, OnlineMetadataEnricher.resolveBackdropUrl(seriesBg, s4Json, 1));

        List<OnlineMetadataEnricher.CastMember> cast = OnlineMetadataEnricher.parseCastList(s4Json.getJSONObject("credits"));
        assertEquals(1, cast.size());
        assertEquals("利亚姆·海姆斯沃斯", cast.get(0).name());
    }

    @Test
    public void fallbackSearchStripsCollectionAndNianfanSuffixesAndSpotlightRequiresBackdrop() {
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("沧元图合集篇").contains("沧元图"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("仙逆合集").contains("仙逆"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("斗破苍穹年番").contains("斗破苍穹"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("吞噬星空合集篇").contains("吞噬星空"));

        Catalog.Title noBg = new Catalog.Title(100L, "无横幅动漫", "p100", "更新至100集", "8.9");
        Catalog.Title withBg = new Catalog.Title(101L, "沧元图合集篇", "p101", "更新至109集", "8.6");
        List<Catalog.HomeShelf> shelves = List.of(
                new Catalog.HomeShelf(Catalog.Channel.ANIMATION, "动漫", List.of(noBg, withBg))
        );
        OnlineMetadataEnricher.Metadata bgMeta = new OnlineMetadataEnricher.Metadata(
                "https://image.tmdb.org/t/p/w1280/8q3gk6H8LzUQJgsB2oefF3cVAxG.jpg",
                "", "简介", "2023", "动画", "8.6",
                List.of(), java.util.Map.of(), false);

        List<Catalog.Title> picks = OnlineHomePane.selectSpotlightPicks(
                shelves, 0, java.util.Set.of(), java.util.Map.of(101L, bgMeta), true);
        assertEquals(101L, picks.get(0).id());
    }

    @Test
    public void browseCacheKeyDistinguishesChannelFiltersOrderAndPage() {
        String k1 = Catalog.browseCacheKey(Catalog.Channel.SERIES, java.util.Map.of(), Catalog.Order.POPULAR, 1);
        String k2 = Catalog.browseCacheKey(Catalog.Channel.MOVIES, java.util.Map.of(), Catalog.Order.POPULAR, 1);
        String k3 = Catalog.browseCacheKey(Catalog.Channel.SERIES,
                java.util.Map.of(Catalog.Facet.YEAR, "2026"), Catalog.Order.POPULAR, 1);
        String k4 = Catalog.browseCacheKey(Catalog.Channel.SERIES, java.util.Map.of(), Catalog.Order.RATING, 1);
        assertTrue(!k1.equals(k2) && !k1.equals(k3) && !k1.equals(k4));
    }

    @Test
    public void posterGridDeduplicatesCrossPageTitlesAndChecksNearEndBoundary() {
        java.util.Set<Long> seen = new java.util.HashSet<>();
        Catalog.Title a = new Catalog.Title(1001L, "云初令", "p1", "全24集", "7.8");
        Catalog.Title b = new Catalog.Title(1002L, "新聊斋", "p2", "全26集", "7.2");
        Catalog.Title dupA = new Catalog.Title(1001L, "云初令", "p1", "全24集", "7.8");
        Catalog.Title c = new Catalog.Title(1003L, "心诉", "p3", "全18集", "7.5");

        List<Catalog.Title> page1 = PosterGrid.filterUniqueTitles(List.of(a, b, dupA), seen);
        assertEquals(2, page1.size());
        assertEquals(1001L, page1.get(0).id());
        assertEquals(1002L, page1.get(1).id());

        List<Catalog.Title> page2 = PosterGrid.filterUniqueTitles(List.of(dupA, c), seen);
        assertEquals(1, page2.size());
        assertEquals(1003L, page2.get(0).id());

        assertTrue(!PosterGrid.shouldTriggerNearEnd(0, 0, 6));
        assertTrue(!PosterGrid.shouldTriggerNearEnd(11, 24, 6));
        assertTrue(PosterGrid.shouldTriggerNearEnd(12, 24, 6));
    }

    @Test
    public void detailEpisodeLabelSuppressesDuplicateGenericEpisodeNames() {
        assertEquals("第1集", DetailPane.formatEpisodeLabel("第1集", "第 1 集", "汪汪队之小砾与工程家族"));
        assertEquals("第01集", DetailPane.formatEpisodeLabel("第01集", "第 1 集", "汪汪队之小砾与工程家族"));
        assertEquals("第2集", DetailPane.formatEpisodeLabel("第2集", "Episode 2", "汪汪队之小砾与工程家族"));
        assertEquals("第3集", DetailPane.formatEpisodeLabel("第3集", "第三集", "汪汪队之小砾与工程家族"));
        assertEquals("第1集", DetailPane.formatEpisodeLabel("第1集", "汪汪队之小砾与工程家族", "汪汪队之小砾与工程家族"));
        assertEquals("第1集 · 狗狗建造大桥", DetailPane.formatEpisodeLabel("第1集", "第 1 集：狗狗建造大桥", "汪汪队之小砾与工程家族"));
        assertEquals("第1集 · 狗狗建造大桥", DetailPane.formatEpisodeLabel("第1集", "狗狗建造大桥", "汪汪队之小砾与工程家族"));
    }

    @Test
    public void legacyPosterHostRewritesAndHistoryArtworkFallsBackCleanly() {
        assertEquals(
                "https://vres.crw279.com/vod1/vod/cover/20260626/10/31/38/demo.webp",
                Images.rewritePosterUrl("https://vres.jzxjlj.com/vod1/vod/cover/20260626/10/31/38/demo.webp"));
        assertEquals(
                "https://vres.crw279.com/vod1/a.jpg",
                Images.rewritePosterUrl("http://vres.jzxjlj.com/vod1/a.jpg"));
        assertEquals(
                "https://image.tmdb.org/t/p/w500/abc.jpg",
                Images.rewritePosterUrl("https://image.tmdb.org/t/p/w500/abc.jpg"));

        Catalog.Title title = new Catalog.Title(247689L, "汪汪队之小砾与工程家族",
                "https://vres.jzxjlj.com/vod1/demo.jpg", "26集", "7.1");
        OnlineMetadataEnricher.Metadata meta = new OnlineMetadataEnricher.Metadata(
                "https://image.tmdb.org/t/p/w1280/bg.jpg",
                "https://image.tmdb.org/t/p/w500/poster.jpg",
                "", "", "2023", "动画", "7.1",
                List.of(), java.util.Map.of(), false);

        String primary = HistoryPane.resolveContinuePrimaryArt(title, meta);
        String fallback = HistoryPane.resolveContinueFallbackArt(title, meta, primary);
        assertEquals("https://image.tmdb.org/t/p/w1280/bg.jpg", primary);
        assertEquals("https://vres.jzxjlj.com/vod1/demo.jpg", fallback);

        Catalog.Title archiveTitle = new Catalog.Title(400000001L, "海底小纵队 第一季 英文版",
                "https://archive.org/services/img/octonauts-2010-episodes", "50集", "");
        OnlineMetadataEnricher.Metadata posterOnly = new OnlineMetadataEnricher.Metadata(
                "", "https://image.tmdb.org/t/p/w500/octo.jpg",
                "", "", "2010", "动画", "8.0",
                List.of(), java.util.Map.of(), false);
        assertEquals("https://image.tmdb.org/t/p/w500/octo.jpg",
                HistoryPane.resolveContinuePrimaryArt(archiveTitle, posterOnly));
    }

    @Test
    public void detailSeasonBadgeAndEpisodeHeadingShowSeasonNumber() {
        assertEquals("第 1 季", DetailPane.resolveSeasonBadgeText("汪汪队立大功第一季"));
        assertEquals("第 10 季", DetailPane.resolveSeasonBadgeText("汪汪队立大功 第十季"));
        assertEquals("第 11 季", DetailPane.resolveSeasonBadgeText("汪汪队立大功第十一季"));
        assertEquals("第 2 季", DetailPane.resolveSeasonBadgeText("汪汪队立大功 第二季 英文版"));
        assertEquals("第 4 季", DetailPane.resolveSeasonBadgeText("猎魔人 第四季"));
        assertEquals("第 5 季", DetailPane.resolveSeasonBadgeText("PAW Patrol Season 5"));
        assertEquals("第 3 季", DetailPane.resolveSeasonBadgeText("汪汪队 S03"));
        assertEquals("", DetailPane.resolveSeasonBadgeText("汪汪队之小砾与工程家族"));
        assertEquals("", DetailPane.resolveSeasonBadgeText("汪汪队立大功大电影2：超能大冒险"));

        assertEquals("第 10 季 · 选集（共 26 集）",
                DetailPane.formatEpisodeSectionTitle("汪汪队立大功第十季", 26));
        assertEquals("选集（共 24 集）",
                DetailPane.formatEpisodeSectionTitle("云初令", 24));
    }

    @Test
    public void emptySearchResultsAreNotCached() {
        assertTrue(!Catalog.shouldCacheSearchResults(null));
        assertTrue(!Catalog.shouldCacheSearchResults(List.of()));
        assertTrue(Catalog.shouldCacheSearchResults(List.of(
                new Catalog.Title(1L, "模范出租车", "p", "16集全", "8.2"))));
    }

    @Test
    public void tmdbStubRejectionAndCompoundSuffixFallbackCoverAllCollectionPatterns() throws Exception {
        // 0 票无图占位条目（如「仙逆合集篇」「吞噬星空 合集篇」）不得截断回退
        org.json.JSONObject stub = new org.json.JSONObject(
                "{\"id\":292307,\"name\":\"仙逆合集篇\",\"vote_count\":0,\"popularity\":0.8,\"backdrop_path\":null}");
        org.json.JSONObject main = new org.json.JSONObject(
                "{\"id\":223911,\"name\":\"仙逆\",\"vote_count\":50,\"popularity\":49.2,\"backdrop_path\":\"/crn53sSGWRZ8wAtEGso52nepEkz.jpg\"}");
        assertTrue(!OnlineMetadataEnricher.isStrongTmdbMatch(stub));
        assertTrue(OnlineMetadataEnricher.isStrongTmdbMatch(main));
        assertTrue(OnlineMetadataEnricher.candidateQualityScore(main) > OnlineMetadataEnricher.candidateQualityScore(stub) + 80.0);

        // 复合后缀与尾缀年份剥离覆盖整类动漫/综艺条目
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("仙逆合集").contains("仙逆"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("吞噬星空合集篇").contains("吞噬星空"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("大主宰年番合集篇").contains("大主宰"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("雪中悍刀行动画版").contains("雪中悍刀行"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("遮天2023").contains("遮天"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("哈哈哈哈哈特别篇").contains("哈哈哈哈哈"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("史密斯夫妇剧版第一季").contains("史密斯夫妇"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("三体电视版第一季").contains("三体"));

        // 重制番/翻拍剧「新 / 新版 / 全新」前缀兜底与原生词防误伤
        List<String> ranma = OnlineMetadataEnricher.fallbackSearchCandidates("新乱马1/2");
        assertEquals("新乱马1/2", ranma.get(0));
        assertTrue(ranma.contains("乱马1/2"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("新福星小子2022").contains("福星小子"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("新狼与香辛料").contains("狼与香辛料"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("新版流星花园").contains("流星花园"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("新版三体").contains("三体"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("全新猫眼三姐妹").contains("猫眼三姐妹"));
        assertTrue(!OnlineMetadataEnricher.fallbackSearchCandidates("新闻女王").contains("闻女王"));
        assertTrue(!OnlineMetadataEnricher.fallbackSearchCandidates("新世纪福音战士").contains("世纪福音战士"));
        assertTrue(!OnlineMetadataEnricher.fallbackSearchCandidates("新娘大作战").contains("娘大作战"));

        // 未标「第一季」的多季剧（小砾工程队 / 模范出租车）与尾缀数字季（模范出租车2/3 / 超级飞侠17）统一识别季号，电影/合集/单季剧不误标
        assertEquals(1, OnlineMetadataEnricher.resolveEffectiveSeasonNumber("汪汪队之小砾与工程家族", "tv", 6));
        assertEquals(1, OnlineMetadataEnricher.resolveEffectiveSeasonNumber("模范出租车", "tv", 3));
        assertEquals(2, OnlineMetadataEnricher.resolveEffectiveSeasonNumber("模范出租车2", "tv", 3));
        assertEquals(3, OnlineMetadataEnricher.resolveEffectiveSeasonNumber("模范出租车3", "tv", 3));
        assertEquals(17, OnlineMetadataEnricher.resolveEffectiveSeasonNumber("超级飞侠17史前大救援", "tv", 21));
        assertEquals(0, OnlineMetadataEnricher.resolveEffectiveSeasonNumber("云初令", "tv", 1));
        assertEquals(0, OnlineMetadataEnricher.resolveEffectiveSeasonNumber("汪汪队立大功大电影2", "movie", 0));
        assertEquals(0, OnlineMetadataEnricher.resolveEffectiveSeasonNumber("仙逆合集", "tv", 4));
        assertEquals(0, OnlineMetadataEnricher.resolveEffectiveSeasonNumber("模范出租车2终映特辑", "tv", 3));
        assertEquals(0, OnlineMetadataEnricher.parseTrailingSeasonNumber("遮天2023"));
        assertEquals(1, OnlineMetadataEnricher.resolveEffectiveSeasonNumber("遮天2023", "tv", 2));

        OnlineMetadataEnricher.Metadata rubbleMeta = new OnlineMetadataEnricher.Metadata(
                "", "", "", "", "2023", "动画", "7.1", List.of(), java.util.Map.of(), true, 1, 6);
        assertEquals("第 1 季", DetailPane.resolveSeasonBadgeText("汪汪队之小砾与工程家族", rubbleMeta));
        assertEquals("第 1 季 · 选集（共 26 集）",
                DetailPane.formatEpisodeSectionTitle("汪汪队之小砾与工程家族", rubbleMeta, 26));
    }

    @Test
    public void seasonBadgesWorkWithoutLogoAndOnTruncatedPosterCards() {
        // 无 ClearLogo 时：片名未显式写季号才在文字标题旁补徽标，已写季号不重复
        assertTrue(DetailPane.shouldShowSeasonBesideText("汪汪队之小砾与工程家族", "第 1 季"));
        assertTrue(DetailPane.shouldShowSeasonBesideText("模范出租车3", "第 3 季"));
        assertTrue(!DetailPane.shouldShowSeasonBesideText("汪汪队立大功第十二季", "第 12 季"));
        assertTrue(!DetailPane.shouldShowSeasonBesideText("云初令", ""));

        // 海报左下角徽标：覆盖历史页、长片名截断、未标季号多季剧与防杂乱反向样本
        assertEquals("第 1 季 · 第1集",
                PosterCardView.resolveCornerBadge("汪汪队之小砾与工程家族", "第1集", "第 1 季", true));
        assertEquals("第 12 季 · 第3集",
                PosterCardView.resolveCornerBadge("汪汪队立大功第十二季英语", "第3集", "第 12 季", true));
        assertEquals("第 3 季 · 第8集",
                PosterCardView.resolveCornerBadge("猎魔人第三季", "第8集", "第 3 季", false));
        assertEquals("第1集",
                PosterCardView.resolveCornerBadge("哈利波特与魔法石", "第1集", "", false));

        assertEquals("第 12 季",
                PosterCardView.resolveCornerBadge("汪汪队立大功第十二季", "", "第 12 季", true));
        assertEquals("第 1 季",
                PosterCardView.resolveCornerBadge("汪汪队之小砾与工程家族", "", "第 1 季", false));
        assertEquals("第 3 季",
                PosterCardView.resolveCornerBadge("模范出租车3", "", "第 3 季", false));
        assertEquals("",
                PosterCardView.resolveCornerBadge("猎魔人第三季", "", "第 3 季", false));
        assertEquals("",
                PosterCardView.resolveCornerBadge("仙逆合集", "", "", true));
    }

    @Test
    public void transientNetworkErrorsRetryAndShowFriendlyChineseMessages() {
        assertTrue(Catalog.isTransientNetworkError(new java.net.SocketTimeoutException("timeout")));
        assertTrue(Catalog.isTransientNetworkError(new javax.net.ssl.SSLHandshakeException("handshake failed")));
        assertTrue(Catalog.isTransientNetworkError(new java.io.EOFException("unexpected end of stream")));
        assertTrue(Catalog.isTransientNetworkError(new java.io.IOException("片源暂时无法访问（HTTP 503）。")));
        assertTrue(!Catalog.isTransientNetworkError(new java.io.IOException("片源暂时无法访问（HTTP 404）。")));
        assertTrue(!Catalog.isTransientNetworkError(new java.io.IOException("片源请求过多，请稍后再试。")));
        assertTrue(!Catalog.isTransientNetworkError(new java.io.IOException("片源页面结构发生变化")));

        assertEquals("网络连接超时，请重试",
                Catalog.friendlyErrorMessage(new java.net.SocketTimeoutException("timeout")));
        assertEquals("暂时无法解析片源地址，请检查网络",
                Catalog.friendlyErrorMessage(new java.net.UnknownHostException("www.kkys20.com")));
        assertEquals("无法连接片源服务器，请稍后重试",
                Catalog.friendlyErrorMessage(new java.net.ConnectException("failed to connect")));
        assertEquals("安全连接中断，请重试",
                Catalog.friendlyErrorMessage(new javax.net.ssl.SSLException("Connection reset by peer")));
        assertEquals("片源请求过多，请稍后再试。",
                Catalog.friendlyErrorMessage(new java.io.IOException("片源请求过多，请稍后再试。")));
        assertEquals("网络暂时不稳定，请稍后重试",
                Catalog.friendlyErrorMessage(new java.io.IOException("weird opaque error")));
    }

    @Test
    public void posterGridSkipsRedundantFullRebindWhenTitlesUnchanged() {
        Catalog.Title a = new Catalog.Title(1L, "模范出租车", "p1", "16集全", "8.2");
        Catalog.Title b = new Catalog.Title(2L, "模范出租车2", "p2", "16集全", "8.5");
        Catalog.Title bUpdated = new Catalog.Title(2L, "模范出租车2", "p2", "16集全", "8.6");
        assertTrue(PosterGrid.sameTitleList(List.of(a, b), List.of(a, b)));
        assertTrue(!PosterGrid.sameTitleList(List.of(a, b), List.of(a, bUpdated)));
        assertTrue(!PosterGrid.sameTitleList(List.of(a, b), List.of(a)));
        assertEquals(0, PosterGrid.findPositionById(List.of(a, b), 1L));
        assertEquals(1, PosterGrid.findPositionById(List.of(a, b), 2L));
        assertEquals(-1, PosterGrid.findPositionById(List.of(a, b), 999L));
    }

    @Test
    public void seriesDetectionAndYearAwareCrossTypeScoringPreventMovieMisclassification() throws Exception {
        java.net.URI u1 = java.net.URI.create("https://www.kkys20.com/play/333699-1-1.html");
        java.net.URI u2 = java.net.URI.create("https://www.kkys20.com/play/333699-1-2.html");

        // 正向样本：2026 剧版《哈利波特与魔法石》、单集首播、综艺日期期号、欧美剧副标题均识别为剧集
        Catalog.Detail hp2026Detail = new Catalog.Detail("", "2026 · 美国 · 英国 · 奇幻 · 冒险",
                List.of(new Catalog.Line("4K", List.of(
                        new Catalog.Episode(u1, "第1集"),
                        new Catalog.Episode(u2, "第2集")))));
        Catalog.Title hp2026Title = new Catalog.Title(333699L, "哈利波特与魔法石", "", "2026 / 美国,英国 / 奇幻,冒险", "");
        assertTrue(OnlineMetadataEnricher.hasSeriesEpisodes(hp2026Detail));
        assertTrue(OnlineMetadataEnricher.inferSeries(hp2026Title, hp2026Detail, 0));
        assertTrue(OnlineMetadataEnricher.inferSeries(
                new Catalog.Title(1L, "哈利波特与魔法石", "", "2026 / 中国大陆 / 欧美剧", ""), null, 0));
        assertTrue(OnlineMetadataEnricher.inferSeries(
                new Catalog.Title(2L, "新剧首播", "", "", ""),
                new Catalog.Detail("", "2026", List.of(new Catalog.Line("4K", List.of(new Catalog.Episode(u1, "第1集"))))),
                0));
        assertTrue(OnlineMetadataEnricher.hasSeriesEpisodes(new Catalog.Detail("", "2026", List.of(
                new Catalog.Line("4K", List.of(
                        new Catalog.Episode(u1, "第20261125期"),
                        new Catalog.Episode(u2, "第20261202期")))))));

        // 反向防误伤样本：2001 电影版（双音轨 ['HD中字','HD国语'] 或单集 'HD全集'）不得误判为剧集
        Catalog.Detail hp2001MovieDetail = new Catalog.Detail("", "2001 · 美国 · 英国 · 奇幻 · 冒险",
                List.of(new Catalog.Line("FF线路", List.of(
                        new Catalog.Episode(u1, "HD中字"),
                        new Catalog.Episode(u2, "HD国语")))));
        Catalog.Title hp2001MovieTitle = new Catalog.Title(16069L, "哈利波特与魔法石", "", "2001 / 美国,英国 / 奇幻,冒险", "");
        assertTrue(!OnlineMetadataEnricher.hasSeriesEpisodes(hp2001MovieDetail));
        assertTrue(!OnlineMetadataEnricher.inferSeries(hp2001MovieTitle, hp2001MovieDetail, 0));
        assertTrue(!OnlineMetadataEnricher.hasSeriesEpisodes(new Catalog.Detail("", "2021", List.of(
                new Catalog.Line("4K", List.of(new Catalog.Episode(u1, "HD全集")))))));

        // 跨类型年份校验与打分：2026 新剧（即使刚开播 0 票）绝不被 3 万票的 2001 老电影截断或反杀
        org.json.JSONObject movie2001 = new org.json.JSONObject(
                "{\"id\":671,\"title\":\"哈利·波特与魔法石\",\"release_date\":\"2001-11-16\",\"vote_count\":30938,\"popularity\":124.5,\"backdrop_path\":\"/lvOLivVeX3DVVcwfVkxKf0R22D8.jpg\"}");
        org.json.JSONObject tv2026 = new org.json.JSONObject(
                "{\"id\":224377,\"name\":\"哈利·波特\",\"first_air_date\":\"2026-12-25\",\"vote_count\":326,\"popularity\":640.8,\"backdrop_path\":\"/wqN3ZqCQfVYuLFowJ0vBFijcpQH.jpg\"}");
        org.json.JSONObject tv2026DayOne = new org.json.JSONObject(
                "{\"id\":224377,\"name\":\"哈利·波特\",\"first_air_date\":\"2026-12-25\",\"vote_count\":0,\"popularity\":50.0,\"backdrop_path\":\"/wqN3ZqCQfVYuLFowJ0vBFijcpQH.jpg\"}");

        assertTrue(!OnlineMetadataEnricher.isStrongTmdbMatch(movie2001, "movie", 2026, 0));
        assertTrue(OnlineMetadataEnricher.isStrongTmdbMatch(tv2026, "tv", 2026, 0));
        assertTrue(OnlineMetadataEnricher.candidateCrossTypeScore(tv2026, "tv", 2026, 0, false)
                > OnlineMetadataEnricher.candidateCrossTypeScore(movie2001, "movie", 2026, 0, true));
        assertTrue(OnlineMetadataEnricher.candidateCrossTypeScore(tv2026DayOne, "tv", 2026, 0, false)
                > OnlineMetadataEnricher.candidateCrossTypeScore(movie2001, "movie", 2026, 0, true));

        // 同类其它同名重启剧：2024《史密斯夫妇》剧版 vs 2005 电影版
        org.json.JSONObject mrMrsMovie2005 = new org.json.JSONObject(
                "{\"id\":787,\"title\":\"史密斯夫妇\",\"release_date\":\"2005-06-07\",\"vote_count\":11825,\"popularity\":42.0,\"backdrop_path\":\"/bg.jpg\"}");
        org.json.JSONObject mrMrsTv2024 = new org.json.JSONObject(
                "{\"id\":118642,\"name\":\"史密斯夫妇\",\"first_air_date\":\"2024-02-02\",\"vote_count\":450,\"popularity\":60.0,\"backdrop_path\":\"/bg2.jpg\"}");
        assertTrue(!OnlineMetadataEnricher.isStrongTmdbMatch(mrMrsMovie2005, "movie", 2024, 0));
        assertTrue(OnlineMetadataEnricher.candidateCrossTypeScore(mrMrsTv2024, "tv", 2024, 0, false)
                > OnlineMetadataEnricher.candidateCrossTypeScore(mrMrsMovie2005, "movie", 2024, 0, true));

        // 反向样本：2001 老电影匹配自身、2026 播出但首播于 2013 的多季剧第 12 季均不受年份误杀
        assertTrue(OnlineMetadataEnricher.isStrongTmdbMatch(movie2001, "movie", 2001, 0));
        assertTrue(OnlineMetadataEnricher.candidateCrossTypeScore(movie2001, "movie", 2001, 0, true)
                > OnlineMetadataEnricher.candidateCrossTypeScore(tv2026, "tv", 2001, 0, false));
        org.json.JSONObject pawTv2013 = new org.json.JSONObject(
                "{\"id\":57532,\"name\":\"汪汪队立大功\",\"first_air_date\":\"2013-08-12\",\"vote_count\":800,\"popularity\":120.0,\"backdrop_path\":\"/paw.jpg\"}");
        assertTrue(OnlineMetadataEnricher.isStrongTmdbMatch(pawTv2013, "tv", 2026, 12));

        // 缓存核验修正：无 detail 阶段错配的 2001 电影缓存必须触发修正；已核验或已命中分集剧照/匹配年份的正常电影不重复请求
        OnlineMetadataEnricher.Metadata unverifiedWrongMovie = new OnlineMetadataEnricher.Metadata(
                "bg", "", "logo", "ov", "2001", "冒险 / 奇幻", "7.9",
                List.of(), java.util.Map.of(), true, 0, 0, false);
        assertTrue(OnlineMetadataEnricher.needsDetailRefinement(hp2026Title, hp2026Detail, unverifiedWrongMovie));
        assertTrue(!OnlineMetadataEnricher.needsDetailRefinement(hp2001MovieTitle, hp2001MovieDetail, unverifiedWrongMovie));

        OnlineMetadataEnricher.Metadata verifiedNoStillTv = new OnlineMetadataEnricher.Metadata(
                "bg", "", "logo", "ov", "2026", "剧情", "7.5",
                List.of(), java.util.Map.of(), true, 1, 1, true);
        assertTrue(!OnlineMetadataEnricher.needsDetailRefinement(hp2026Title, hp2026Detail, verifiedNoStillTv));

        java.util.Map<Integer, OnlineMetadataEnricher.EpisodeArt> hpEps = java.util.Map.of(
                1, new OnlineMetadataEnricher.EpisodeArt(1, "大难不死的男孩", "", "https://image.tmdb.org/t/p/w500/e1.jpg", 62),
                2, new OnlineMetadataEnricher.EpisodeArt(2, "分院帽", "", "https://image.tmdb.org/t/p/w500/e2.jpg", 63));
        OnlineMetadataEnricher.Metadata matchedTv = new OnlineMetadataEnricher.Metadata(
                "bg", "", "logo", "ov", "2026", "Sci-Fi & Fantasy", "7.9",
                List.of(), hpEps, true, 0, 1, false);
        assertTrue(!OnlineMetadataEnricher.needsDetailRefinement(hp2026Title, hp2026Detail, matchedTv));

        // 重制版条目：高票有横幅的原版主条目（1995）必须压过无图低票的 2003 重制占位条目
        assertTrue(OnlineMetadataEnricher.isRemasterTitle("新世纪福音战士2003重制版"));
        assertTrue(!OnlineMetadataEnricher.isRemasterTitle("哈利波特与魔法石"));
        org.json.JSONObject evaRemasterStub = new org.json.JSONObject(
                "{\"id\":322037,\"name\":\"新世纪福音战士 2003重制版\",\"first_air_date\":\"2003-01-01\",\"vote_count\":3,\"popularity\":1.2,\"backdrop_path\":null}");
        org.json.JSONObject evaOrig1995 = new org.json.JSONObject(
                "{\"id\":890,\"name\":\"新世纪福音战士\",\"first_air_date\":\"1995-10-04\",\"vote_count\":2245,\"popularity\":48.0,\"backdrop_path\":\"/eva.jpg\"}");
        assertTrue(OnlineMetadataEnricher.isStrongTmdbMatch(evaOrig1995, "tv", 2003, 0, true));
        assertTrue(OnlineMetadataEnricher.candidateCrossTypeScore(evaOrig1995, "tv", 2003, 0, true, true)
                > OnlineMetadataEnricher.candidateCrossTypeScore(evaRemasterStub, "tv", 2003, 0, true, true));
    }

    @Test
    public void appOnlyGateDetectionAndGeneralFallbackScoringWorkPrecisely() throws Exception {
        // 识别主片源「请下载安装手机APP观看」拦截页
        org.jsoup.nodes.Document appOnlyDoc = org.jsoup.Jsoup.parse(
                "<html><body><div>温馨提示... 你访问的影视请下载安装手机APP观看</div></body></html>");
        boolean caughtAppOnly = false;
        try {
            Catalog.parseDetail(appOnlyDoc, 265362L);
        } catch (Catalog.AppOnlyGateException ex) {
            caughtAppOnly = true;
            assertTrue(ex.getMessage().contains("手机 App"));
        }
        assertTrue(caughtAppOnly);

        // 普通空页面不误判为 App 拦截
        org.jsoup.nodes.Document emptyDoc = org.jsoup.Jsoup.parse("<html><body><div>404</div></body></html>");
        boolean caughtGeneric = false;
        try {
            Catalog.parseDetail(emptyDoc, 999L);
        } catch (Catalog.AppOnlyGateException ex) {
            throw new AssertionError("Should not throw AppOnlyGateException for generic 404");
        } catch (java.io.IOException ex) {
            caughtGeneric = true;
        }
        assertTrue(caughtGeneric);

        // 2003 重制版精确匹配 2003 重制版，胜过 1995 原版，且严格拒绝剧场版与衍生剧
        Catalog.Title eva2003 = new Catalog.Title(265362L, "新世纪福音战士2003重制版", "", "2003 / 日本 / 动画", "");
        int s2003Exact = EnglishSources.scoreGeneralFallbackCandidate("新世纪福音战士 2003重制版", "2003", eva2003, 26);
        int s1995Backup = EnglishSources.scoreGeneralFallbackCandidate("新世纪福音战士", "1995", eva2003, 26);
        assertTrue(s2003Exact > s1995Backup + 100);
        assertTrue(EnglishSources.scoreGeneralFallbackCandidate("新世纪福音战士剧场版：死与新生", "1997", eva2003, 1) < 0);
        assertTrue(EnglishSources.scoreGeneralFallbackCandidate("EVA爆笑学园", "2007", eva2003, 24) < 0);

        // 1995 原版匹配自身，且拒绝相差 8 年的 2003 重制版与剧场版
        Catalog.Title eva1995 = new Catalog.Title(25306L, "新世纪福音战士", "", "1995 / 日本 / 动画", "");
        assertTrue(EnglishSources.scoreGeneralFallbackCandidate("新世纪福音战士", "1995", eva1995, 26) > 150);
        assertTrue(EnglishSources.scoreGeneralFallbackCandidate("新世纪福音战士 2003重制版", "2003", eva1995, 26) < 0);
        assertTrue(EnglishSources.scoreGeneralFallbackCandidate("新世纪福音战士剧场版：Air/真心为你", "1997", eva1995, 1) < 0);

        // 反向防误伤：不同季、不同语种严格隔离
        Catalog.Title pawS1 = new Catalog.Title(100L, "汪汪队立大功第一季", "", "2013 / 加拿大", "");
        assertTrue(EnglishSources.scoreGeneralFallbackCandidate("汪汪队立大功第一季", "2013", pawS1, 26) > 100);
        assertTrue(EnglishSources.scoreGeneralFallbackCandidate("汪汪队立大功第二季", "2014", pawS1, 26) < 0);
        assertTrue(EnglishSources.scoreGeneralFallbackCandidate("汪汪队立大功第一季英文版", "2013", pawS1, 26) < 0);

        // 带详情页标签年份时，拒绝跨年代同名剧（如 2002《极速青春》拒绝 2018 同名剧）
        Catalog.Title racing2002 = new Catalog.Title(436131L, "极速青春", "", "", "");
        assertTrue(EnglishSources.scoreGeneralFallbackCandidate("极速青春", "2018", racing2002, 36, "2002 · 中国台湾 · 爱情") < 0);
        assertTrue(EnglishSources.scoreGeneralFallbackCandidate("极速青春", "2002", racing2002, 20, "2002 · 中国台湾 · 爱情") > 100);
    }

    @Test
    public void movieMultiTrackLinesFallBackAcrossLinesWhileSeriesStayStrict() {
        Catalog.Episode e4kEn = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/19906-1-1.html"), "英语");
        Catalog.Episode e4kCn = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/19906-1-2.html"), "国语");
        Catalog.Episode dlCn = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/19906-2-1.html"), "HD国语");
        Catalog.Episode dlSub = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/19906-2-2.html"), "HD中字");
        Catalog.Episode sllMain = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/19906-3-1.html"), "正片");
        Catalog.Detail movie = new Catalog.Detail("", "2019 · 美国 · 动作", List.of(
                new Catalog.Line("4K", List.of(e4kEn, e4kCn)),
                new Catalog.Line("大陆专用", List.of(dlCn, dlSub)),
                new Catalog.Line("SLL线路", List.of(sllMain))));

        // 首线 4K 为双音轨电影时，自动选线必须能跨线兜底其余线路，且按英语/中字倾向排序
        List<Catalog.Candidate> enCands = movie.candidates(e4kEn, -1);
        assertEquals(3, enCands.size());
        assertEquals("4K", enCands.get(0).line());
        assertEquals("HD中字", enCands.get(1).episode().name());
        assertEquals("正片", enCands.get(2).episode().name());

        List<Catalog.Candidate> cnCands = movie.candidates(e4kCn, -1);
        assertEquals(3, cnCands.size());
        assertEquals("HD国语", cnCands.get(1).episode().name());

        // 手动锁线仍只返回该线
        assertEquals(1, movie.candidates(e4kEn, 0).size());
        assertTrue(movie.candidates(e4kEn, 1).isEmpty());

        // 反向防误伤：真实分集剧绝不跨集乱匹配
        Catalog.Episode s1 = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/99-1-1.html"), "第1集");
        Catalog.Episode s2 = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/99-1-2.html"), "第2集");
        Catalog.Episode l2s2 = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/99-2-2.html"), "第2集");
        Catalog.Detail series = new Catalog.Detail("", "2026 · 国产剧", List.of(
                new Catalog.Line("线路1", List.of(s1, s2)),
                new Catalog.Line("线路2", List.of(l2s2))));
        assertEquals(1, series.candidates(s1, -1).size());
    }

    @Test
    public void majorityConsensusHasSeriesEpisodesResistsPollutedMovieLines() {
        Catalog.Episode hd = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/1-1-1.html"), "1080P");
        Catalog.Episode sub = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/1-2-1.html"), "HD中字");
        Catalog.Episode main = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/1-3-1.html"), "正片");
        Catalog.Episode rogueEp1 = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/1-4-1.html"), "第01集");
        Catalog.Episode rogueEp2 = new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/1-4-2.html"), "第02集");

        // 电影多条正片线路中混入 1 条误标「第01集」（如《奥德赛》）或 1 条串采多集（如《小鬼当家》），必须仍判为电影
        Catalog.Detail movieWithSingleNumberedRogue = new Catalog.Detail("", "2026 · 美国 · 动作", List.of(
                new Catalog.Line("4K", List.of(hd)),
                new Catalog.Line("大陆专用", List.of(sub)),
                new Catalog.Line("FF线路", List.of(main)),
                new Catalog.Line("蓝光1-1", List.of(rogueEp1))));
        assertTrue(!OnlineMetadataEnricher.hasSeriesEpisodes(movieWithSingleNumberedRogue));

        Catalog.Detail movieWithMultiEpRogue = new Catalog.Detail("", "1990 · 美国 · 喜剧", List.of(
                new Catalog.Line("4K", List.of(hd)),
                new Catalog.Line("大陆专用", List.of(sub)),
                new Catalog.Line("FF线路", List.of(main)),
                new Catalog.Line("JY线路-1", List.of(rogueEp1, rogueEp2))));
        assertTrue(!OnlineMetadataEnricher.hasSeriesEpisodes(movieWithMultiEpRogue));

        // 电影若在无 detail 预查阶段因副标题污染误配成剧集，needsDetailRefinement 必须触发纠偏
        Catalog.Title pollutedMovieTitle = new Catalog.Title(54268L, "小鬼当家", "", "更新第16集", "8.4");
        OnlineMetadataEnricher.Metadata wrongTvCache = new OnlineMetadataEnricher.Metadata(
                "bg", "", "logo", "ov", "2010", "动画", "7.4",
                List.of(), java.util.Map.of(1, new OnlineMetadataEnricher.EpisodeArt(1, "ep1", "", "s1", 24)),
                true, 1, 2, false);
        assertTrue(OnlineMetadataEnricher.needsDetailRefinement(pollutedMovieTitle, movieWithMultiEpRogue, wrongTvCache));

        // 反向防误伤：真实单集首播新剧与正常多集剧集必须稳定判为剧集
        Catalog.Detail premiere = new Catalog.Detail("", "2026", List.of(new Catalog.Line("线路1", List.of(rogueEp1))));
        assertTrue(OnlineMetadataEnricher.hasSeriesEpisodes(premiere));
        Catalog.Detail normalSeries = new Catalog.Detail("", "2026", List.of(
                new Catalog.Line("线路1", List.of(rogueEp1, rogueEp2)),
                new Catalog.Line("线路2", List.of(main))));
        assertTrue(OnlineMetadataEnricher.hasSeriesEpisodes(normalSeries));
    }

    @Test
    public void sanitizeDescriptionAndMetaLineAndVarietyLabelsAreClean() throws Exception {
        // 清理二次转义的 <br>、&nbsp;、HTML 标签
        String dirty = "第一段。<br>第二段&lt;br/&gt;&nbsp;&nbsp;第三段&lt;p&gt;第四段&lt;/p&gt;";
        assertEquals("第一段。 第二段 第三段 第四段", Catalog.sanitizeDescription(dirty));

        org.jsoup.nodes.Document htmlDoc = org.jsoup.Jsoup.parse(
                "<div class='detail-desc'><p>前世羁绊。&lt;br&gt;今生复仇。</p></div>"
                        + "<a class='detail-tags-item'>2026</a><a class='detail-tags-item'>中国大陆</a>");
        Catalog.Detail parsed = Catalog.parseDetail(htmlDoc, 431409L);
        assertEquals("前世羁绊。 今生复仇。", parsed.description());

        // TMDB 英文复合类型统一汉化 + 过滤垃圾占位符/片名自重复/剧情片重复/超长 SEO 标签
        assertEquals("科幻 / 奇幻", OnlineMetadataEnricher.localizeGenres("Sci-Fi & Fantasy"));
        assertEquals("喜剧 / 战争 / 政治", OnlineMetadataEnricher.localizeGenres("喜剧 / War & Politics"));

        OnlineMetadataEnricher.Metadata hpMeta = new OnlineMetadataEnricher.Metadata(
                "", "", "", "2026", "Sci-Fi & Fantasy / 动作冒险", "7.9",
                List.of(), java.util.Map.of(), true);
        Catalog.Detail hpDetail = new Catalog.Detail("", "2026  ·  美国  ·  英国  ·  奇幻", List.of());
        assertEquals("2026  ·  科幻 / 奇幻 / 动作冒险  ·  美国  ·  英国",
                DetailPane.buildMetaLine(hpMeta, hpDetail, "", "哈利波特与魔法石"));

        OnlineMetadataEnricher.Metadata missMeta = new OnlineMetadataEnricher.Metadata(
                "", "", "", "2016", "剧情", "5.4", List.of(), java.util.Map.of(), true);
        Catalog.Detail messyDetail = new Catalog.Detail("",
                "2016  ·  法国  ·  ......  ·  不可思议小姐  ·  剧情  ·  剧情片  ·  喜剧  ·  喜剧片  ·  学习  ·  格格不入  ·  留级",
                List.of());
        String cleanMeta = DetailPane.buildMetaLine(missMeta, messyDetail, "", "不可思议小姐");
        assertTrue(!cleanMeta.contains("..."));
        assertTrue(!cleanMeta.contains("不可思议小姐"));
        assertTrue(!cleanMeta.contains("剧情片"));
        assertTrue(!cleanMeta.contains("喜剧片"));
        assertTrue(cleanMeta.contains("法国") && cleanMeta.contains("喜剧"));
        assertTrue(cleanMeta.length() <= 55);

        // 综艺分上下期标题去重
        assertEquals("第1期上 · 喜人初亮相，马东黄渤互嘴",
                DetailPane.formatEpisodeLabel("第1期上", "第1期上：喜人初亮相，马东黄渤互嘴", "喜人奇妙夜"));
        assertEquals("第2期下 · 舞台竞演",
                DetailPane.formatEpisodeLabel("第2期下", "第 2 期（下）- 舞台竞演", "喜人奇妙夜"));
        assertEquals("第3期 · 决战之夜",
                DetailPane.formatEpisodeLabel("第3期", "决战之夜", "喜人奇妙夜"));

        // 2 行海报标题截断判断：完整展示的双行片名不误判截断，真正超长片名才判截断
        assertTrue(!PosterCardView.isTitleLikelyTruncated(180f, 126f, 2));
        assertTrue(PosterCardView.isTitleLikelyTruncated(260f, 126f, 2));
    }

    @Test
    public void tmdbRelevanceGuardAndSuffixFallbacksWork() throws Exception {
        // 拦截毫不相干的跨年代/弱相关候选（如「无常录」vs 1969「异常性爱记录」、「致命替身」vs「迷情山寨毒王」）
        assertTrue(!OnlineMetadataEnricher.isRelevantCandidateTitle("无常录", "异常性爱记录：不知廉耻", "異常性愛記録 ハレンチ"));
        assertTrue(!OnlineMetadataEnricher.isRelevantCandidateTitle("致命替身", "迷情山寨毒王", "El Cartel"));
        assertTrue(!OnlineMetadataEnricher.isRelevantCandidateTitle("国歌", "中国好歌曲", "Sing My Song"));

        // 反向防误伤：合法标点差异、子串包含、简繁微差、英文原名匹配全部放行
        assertTrue(OnlineMetadataEnricher.isRelevantCandidateTitle("是大臣", "是，大臣", "Yes Minister"));
        assertTrue(OnlineMetadataEnricher.isRelevantCandidateTitle("哈利波特与魔法石", "哈利·波特", "Harry Potter"));
        assertTrue(OnlineMetadataEnricher.isRelevantCandidateTitle("阿甘正传", "阿甘正傳", "Forrest Gump"));
        assertTrue(OnlineMetadataEnricher.isRelevantCandidateTitle("PAW Patrol", "汪汪队立大功", "PAW Patrol"));

        // rankCandidates 过滤无关候选并返回 null，绝不凑数返回错片
        org.json.JSONObject unrelated1969 = new org.json.JSONObject(
                "{\"id\":143629,\"title\":\"异常性爱记录：不知廉耻\",\"release_date\":\"1969-01-01\",\"vote_count\":4,\"popularity\":1.2,\"backdrop_path\":\"/x.jpg\"}");
        assertEquals(null, OnlineMetadataEnricher.rankCandidates(List.of(unrelated1969), "无常录", "movie", 2026, "CN"));

        // 常见后缀剥离（普通话版 / 年份+圣诞特辑 / TV未放送第13话）
        assertEquals("你却爱着一个他", OnlineMetadataEnricher.cleanOnlineTitle("你却爱着一个他 普通话版"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("是大臣1984圣诞特辑").contains("是大臣"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("我的曼啊2026圣诞特别篇").contains("我的曼啊"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("91天TV未放送第13话").contains("91天"));
    }

    @Test
    public void romanNumeralsDerivativePenaltyForeignAliasAndLandscapeBackdropGuardWork() throws Exception {
        // 罗马数字规范化：斗罗大陆2绝世唐门 必须精准匹配 斗罗大陆Ⅱ绝世唐门（高分有图正版），压过无图「动态漫(合集)」
        assertEquals("斗罗大陆2绝世唐门", OnlineMetadataEnricher.normalizeName("斗罗大陆Ⅱ绝世唐门"));
        assertEquals("斗罗大陆2绝世唐门", OnlineMetadataEnricher.normalizeName("斗罗大陆II绝世唐门"));
        assertEquals("斗罗大陆3龙王传说", OnlineMetadataEnricher.normalizeName("斗罗大陆Ⅲ·龙王传说"));
        assertTrue(OnlineMetadataEnricher.isRelevantCandidateTitle("斗罗大陆2绝世唐门", "斗罗大陆Ⅱ绝世唐门", "斗罗大陆Ⅱ绝世唐门"));

        org.json.JSONObject douluoDongtaiman = new org.json.JSONObject(
                "{\"id\":260780,\"name\":\"斗罗大陆2绝世唐门·动态漫(合集)\",\"first_air_date\":\"2018-01-01\",\"vote_count\":2,\"popularity\":2.4,\"backdrop_path\":null}");
        org.json.JSONObject douluoOfficial = new org.json.JSONObject(
                "{\"id\":228429,\"name\":\"斗罗大陆Ⅱ绝世唐门\",\"first_air_date\":\"2023-06-24\",\"vote_count\":17,\"popularity\":37.6,\"backdrop_path\":\"/w2DBa4lRn97uvZkshoCX8XVvieZ.jpg\"}");
        org.json.JSONObject chosen = OnlineMetadataEnricher.rankCandidates(
                List.of(douluoDongtaiman, douluoOfficial), "斗罗大陆2绝世唐门", "tv", 0, "CN");
        assertEquals(228429, chosen.getInt("id"));

        // 反向防误伤：用户显式搜「动态漫」时仍可匹配动态漫；普通英文词 Hawaii 不受罗马数字规则误伤
        assertEquals("hawaii", OnlineMetadataEnricher.normalizeName("Hawaii"));

        // 外文原名尚未录中文但被 TMDB 别名索引命中的高票大片（如「以他人之名」-> En nombre de otro）必须放行，
        // 同时仍拦截无关中文错片（如「无常录」-> 1969「异常性爱记录」）
        org.json.JSONObject foreignHit = new org.json.JSONObject(
                "{\"id\":1623160,\"title\":\"En nombre de otro\",\"original_title\":\"En nombre de otro\",\"release_date\":\"2026-12-11\",\"vote_count\":434,\"popularity\":80.0,\"backdrop_path\":\"/o8lwVSOsDpSrnxPi3C10lx1bPj3.jpg\"}");
        org.json.JSONObject pickedForeign = OnlineMetadataEnricher.rankCandidates(
                List.of(foreignHit), "以他人之名", "movie", 0, "");
        assertEquals(1623160, pickedForeign.getInt("id"));

        org.json.JSONObject unrelatedChinese = new org.json.JSONObject(
                "{\"id\":143629,\"title\":\"异常性爱记录：不知廉耻\",\"release_date\":\"1969-01-01\",\"vote_count\":40,\"popularity\":5.0,\"backdrop_path\":\"/x.jpg\"}");
        assertEquals(null, OnlineMetadataEnricher.rankCandidates(
                List.of(unrelatedChinese), "无常录", "movie", 2026, "CN"));

        // 横幅大图尺寸与比例把关：1280x720 / 800x450 通过，竖版海报（270x405 / 600x900）、正方形、极低清图全部拦截
        assertTrue(Images.isLandscapeBackdrop(1280, 720));
        assertTrue(Images.isLandscapeBackdrop(800, 450));
        assertTrue(!Images.isLandscapeBackdrop(270, 405));
        assertTrue(!Images.isLandscapeBackdrop(600, 900));
        assertTrue(!Images.isLandscapeBackdrop(500, 500));
        assertTrue(!Images.isLandscapeBackdrop(320, 180));
    }

    @Test
    public void cardRatingBackfillExtractionFallbackAndFormattingWork() throws Exception {
        // 卡片评分优先级：主片源豆瓣分优先，缺失时回退 TMDB 补全分
        assertEquals("8.4", PosterCardView.resolveDisplayRating("8.4", "7.9"));
        assertEquals("7.9", PosterCardView.resolveDisplayRating("", "7.9"));
        assertEquals("8.0", PosterCardView.resolveDisplayRating(null, " 8.0 "));
        assertEquals("", PosterCardView.resolveDisplayRating("", ""));

        // TMDB vote_average 提取校验：0 票或低于 1.0 不展示伪评分
        assertEquals("8.1", OnlineMetadataEnricher.extractFormattedVoteRating(
                new org.json.JSONObject("{\"vote_count\":29,\"vote_average\":8.06}")));
        assertEquals("", OnlineMetadataEnricher.extractFormattedVoteRating(
                new org.json.JSONObject("{\"vote_count\":0,\"vote_average\":8.5}")));
        assertEquals("", OnlineMetadataEnricher.extractFormattedVoteRating(
                new org.json.JSONObject("{\"vote_count\":5,\"vote_average\":0.0}")));

        // 综艺地区副篇后缀剥离（奔跑吧大湾区篇 -> 奔跑吧）且不误伤短片名
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("奔跑吧大湾区篇").contains("奔跑吧"));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("奔跑吧生态篇").contains("奔跑吧"));
        assertEquals("大湾区", OnlineMetadataEnricher.cleanOnlineTitle("大湾区"));
    }

    @Test
    public void shortDramaSeasonParsingHandlesRealPatternsAndGuardsAgainstFalseSplits() {
        // 1) 标准中文/阿拉伯季号与 3d/3D 大小写归一化
        ShortDramaSeriesGrouper.ParsedTitle s1 = ShortDramaSeriesGrouper.parse("序列吃神者3d版第一季");
        ShortDramaSeriesGrouper.ParsedTitle s0 = ShortDramaSeriesGrouper.parse("序列吃神者3D版");
        ShortDramaSeriesGrouper.ParsedTitle s4 = ShortDramaSeriesGrouper.parse("序列吃神者3d版第四季");
        assertEquals("序列吃神者3d版", s1.seriesKey());
        assertEquals(s1.seriesKey(), s0.seriesKey());
        assertEquals(s1.seriesKey(), s4.seriesKey());
        assertEquals(1, s1.seasonNumber());
        assertTrue(s1.explicitSeason());
        assertEquals(1, s0.seasonNumber());
        assertTrue(!s0.explicitSeason());
        assertEquals(4, s4.seasonNumber());
        assertEquals("第 4 季", s4.pillLabel());

        // 2) 带简短篇名 vs 超长副标题、第X部、省「第」字、尾缀数字、完结季、上下部
        ShortDramaSeriesGrouper.ParsedTitle arc = ShortDramaSeriesGrouper.parse("魏家逆子成首辅第九季始计篇");
        assertEquals("魏家逆子成首辅", arc.displayBaseName());
        assertEquals(9, arc.seasonNumber());
        assertEquals("第 9 季 · 始计篇", arc.pillLabel());

        ShortDramaSeriesGrouper.ParsedTitle longTail = ShortDramaSeriesGrouper.parse("贫道不好惹斩邪不隔夜第二季看我黑色人皇幡");
        assertEquals("贫道不好惹斩邪不隔夜", longTail.displayBaseName());
        assertEquals(2, longTail.seasonNumber());
        assertEquals("第 2 季", longTail.pillLabel());

        ShortDramaSeriesGrouper.ParsedTitle bu = ShortDramaSeriesGrouper.parse("春色韫韫美人替嫁祁王第三部");
        assertEquals("春色韫韫美人替嫁祁王", bu.displayBaseName());
        assertEquals(3, bu.seasonNumber());

        ShortDramaSeriesGrouper.ParsedTitle omitDi = ShortDramaSeriesGrouper.parse("全球死考刚下刑场你让我去考试二季");
        assertEquals("全球死考刚下刑场你让我去考试", omitDi.displayBaseName());
        assertEquals(2, omitDi.seasonNumber());

        ShortDramaSeriesGrouper.ParsedTitle trailingNum = ShortDramaSeriesGrouper.parse("下山挖井3");
        assertEquals("下山挖井", trailingNum.displayBaseName());
        assertEquals(3, trailingNum.seasonNumber());

        ShortDramaSeriesGrouper.ParsedTitle finalS = ShortDramaSeriesGrouper.parse("妖妃系列完结季之婉婉归矣");
        assertEquals("妖妃系列", finalS.displayBaseName());
        assertEquals(ShortDramaSeriesGrouper.FINAL_SEASON_ORDER, finalS.seasonNumber());
        assertEquals("完结季", finalS.pillLabel());

        ShortDramaSeriesGrouper.ParsedTitle partUp = ShortDramaSeriesGrouper.parse("凤鸣九州上部");
        ShortDramaSeriesGrouper.ParsedTitle partDown = ShortDramaSeriesGrouper.parse("凤鸣九州下部");
        assertEquals(partUp.seriesKey(), partDown.seriesKey());
        assertEquals("上部", partUp.pillLabel());
        assertEquals("下部", partDown.pillLabel());

        // 3) 反向防误伤：非季号数字、普通含「四季」「年」「天下」词条以及不同系列绝不误拆/误并
        assertTrue(!ShortDramaSeriesGrouper.parse("夫人走的第三年").explicitSeason());
        assertTrue(!ShortDramaSeriesGrouper.parse("花开四季").explicitSeason());
        assertTrue(!ShortDramaSeriesGrouper.parse("老祖等到99岁系统终于通信号").explicitSeason());
        assertTrue(!ShortDramaSeriesGrouper.parse("陛下请自重").explicitSeason());
        assertTrue(!ShortDramaSeriesGrouper.parse("序列吃神者3d版第一季").seriesKey()
                .equals(ShortDramaSeriesGrouper.parse("末世降临我成序列吃神者第二季").seriesKey()));
        assertTrue(!ShortDramaSeriesGrouper.parse("魏家逆子成首辅第九季始计篇").seriesKey()
                .equals(ShortDramaSeriesGrouper.parse("魏家逆子成首辅3D版第一季").seriesKey()));
        assertTrue(!ShortDramaSeriesGrouper.parse("春色韫韫第一季").seriesKey()
                .equals(ShortDramaSeriesGrouper.parse("春色韫韫美人归来第一季").seriesKey()));
    }

    @Test
    public void shortDramaIncrementalPaginationDuplicateDedupMixedSearchAndChannelParseWork() throws Exception {
        // 1) 跨分页增量归并 + 同季多源去重 + 锚点卡片 ID 恒定 + 徽标升级
        ShortDramaSeriesGrouper.Session session = new ShortDramaSeriesGrouper.Session();
        Catalog.Title seq1 = new Catalog.Title(430723L, "序列吃神者3d版第一季", "p1", "更新第1000集", "");
        Catalog.Title seq2 = new Catalog.Title(430724L, "序列吃神者3d版第二季", "p2", "更新第1000集", "");
        Catalog.Title seq3 = new Catalog.Title(431206L, "序列吃神者3d版第三季", "p3", "更新第1000集", "");
        Catalog.Title xy1 = new Catalog.Title(432845L, "逍遥王爷第一季", "px1", "更新第888集", "");
        Catalog.Title xy3 = new Catalog.Title(432847L, "逍遥王爷第三季", "px3", "更新第1000集", "");
        Catalog.Title standalone = new Catalog.Title(435685L, "花开时不要回头", "pf", "更新第2集", "");

        ShortDramaSeriesGrouper.MergeDelta p1 = session.addPage(List.of(seq1, seq2, seq3, xy1, xy3, standalone));
        assertEquals(3, p1.newCards().size());
        assertEquals(0, p1.updatedCards().size());
        assertEquals("序列吃神者3d版", p1.newCards().get(0).name());
        assertEquals(430723L, p1.newCards().get(0).id());
        assertEquals("共 3 季", session.cornerBadgeForCard(430723L));
        assertEquals("至第 3 季", session.cornerBadgeForCard(432845L));
        assertEquals("花开时不要回头", p1.newCards().get(2).name());
        assertEquals("", session.cornerBadgeForCard(435685L));

        // 第 2 页补齐 序列吃神者3d版第四季、逍遥王爷第二季，以及重复的序列吃神者3D版（无季号）
        Catalog.Title seq4 = new Catalog.Title(431552L, "序列吃神者3d版第四季", "p4", "更新第1000集", "");
        Catalog.Title seqDup = new Catalog.Title(395630L, "序列吃神者3D版", "p0", "更新第114集", "");
        Catalog.Title xy2 = new Catalog.Title(432846L, "逍遥王爷第二季", "px2", "更新第500集", "");

        ShortDramaSeriesGrouper.MergeDelta p2 = session.addPage(List.of(seq4, seqDup, xy2));
        assertEquals(0, p2.newCards().size());
        assertEquals(2, p2.updatedCards().size());
        assertEquals(3, p2.mergedIntoExisting());
        assertEquals("共 4 季", session.cornerBadgeForCard(430723L));
        assertEquals("共 3 季", session.cornerBadgeForCard(432845L));
        List<Catalog.Title> seqSeasons = session.seasonsForCard(430723L);
        assertEquals(4, seqSeasons.size());
        assertEquals(430723L, seqSeasons.get(0).id()); // 显式第1季胜过无季号114集重复条目
        assertEquals(431552L, seqSeasons.get(3).id());

        // 同季多条采集去重：集数更全的条目胜出，且被用户直接打开的 pinnedTitleId 永远保留
        Catalog.Title song6Small = new Catalog.Title(382534L, "持械入宋第六季", "ps1", "更新第100集", "");
        Catalog.Title song6Big = new Catalog.Title(395711L, "持械入宋第六季", "ps2", "更新第308集", "");
        Catalog.Title song1 = new Catalog.Title(374960L, "持械入宋第一季", "ps0", "更新第100集", "");
        List<ShortDramaSeriesGrouper.SeasonEntry> songMerged = ShortDramaSeriesGrouper.mergeAndSortSeasons(
                List.of(song6Small, song6Big, song1), "持械入宋", 0L);
        assertEquals(2, songMerged.size());
        assertEquals(374960L, songMerged.get(0).title().id());
        assertEquals(395711L, songMerged.get(1).title().id());
        List<ShortDramaSeriesGrouper.SeasonEntry> songPinned = ShortDramaSeriesGrouper.mergeAndSortSeasons(
                List.of(song6Small, song6Big, song1), "持械入宋", 382534L);
        assertEquals(382534L, songPinned.get(1).title().id());

        // 打开合集默认选季：有历史记录优先打开最近观看的季，否则打开第 1 季
        assertEquals(430723L, ShortDramaSeriesGrouper.pickInitialSeason(seqSeasons, id -> 0L).id());
        assertEquals(431206L, ShortDramaSeriesGrouper.pickInitialSeason(
                seqSeasons, id -> id == 431206L ? 5000L : (id == 430723L ? 1000L : 0L)).id());

        // 混合搜索列表归并：短剧归并，同名动漫保持独立不被误并
        Catalog.Title anime15 = new Catalog.Title(431743L, "万妖图录传第十五季", "pa", "更新第2集", "");
        Catalog.Title short15 = new Catalog.Title(431493L, "万妖图录传第十五季", "ps15", "更新第187集", "");
        Catalog.Title short1 = new Catalog.Title(340384L, "万妖图录传第一季", "ps1", "全81集完结", "");
        Catalog.Title eva = new Catalog.Title(10001L, "新世纪福音战士", "pe", "全26集", "9.4");
        ShortDramaSeriesGrouper.Session searchSession = new ShortDramaSeriesGrouper.Session();
        List<Catalog.Title> mixedOut = searchSession.groupMixedList(
                List.of(anime15, short15, short1, eva),
                t -> t.id() == 431493L || t.id() == 340384L);
        assertEquals(3, mixedOut.size());
        assertEquals(431743L, mixedOut.get(0).id());
        assertEquals("万妖图录传", mixedOut.get(1).name());
        assertEquals("至第 15 季", searchSession.cornerBadgeForCard(mixedOut.get(1).id()));
        assertEquals(10001L, mixedOut.get(2).id());

        // 详情页标签频道号识别（/show/6- 识别为短剧，/show/3- 非短剧）
        Catalog.Detail shortDetail = Catalog.parseDetail(Jsoup.parse("""
                <a class="detail-tags-item" href="/show/6----2026--.html">2026</a>
                <a class="detail-tags-item" href="/show/6--%E4%B8%AD%E5%9B%BD----.html">中国大陆</a>
                <div class="episode-list"><a class="episode-item" href="/play/430723-1-1.html">第1集</a></div>
                """), 430723L);
        assertTrue(shortDetail.isShortDrama());

        Catalog.Detail animeDetail = Catalog.parseDetail(Jsoup.parse("""
                <a class="detail-tags-item" href="/show/3----2026--.html">2026</a>
                <div class="episode-list"><a class="episode-item" href="/play/431743-1-1.html">第1集</a></div>
                """), 431743L);
        assertTrue(!animeDetail.isShortDrama());
    }

    @Test
    public void thousandSampleAuditSystemicFixesVerifyCorrectly() throws Exception {
        // 1) 合并区间集号识别（如「第01-05集」「第06-10集」「01-05集」）及 hasSeriesEpisodes 判定
        assertEquals(1, OnlineMetadataEnricher.extractEpisodeNumber("第01-05集"));
        assertEquals(6, OnlineMetadataEnricher.extractEpisodeNumber("第06-10集"));
        assertEquals(11, OnlineMetadataEnricher.extractEpisodeNumber("11-15集"));
        Catalog.Detail rangeSeries = new Catalog.Detail("", "2026 · 新加坡", List.of(
                new Catalog.Line("秒播", List.of(
                        new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/434084-1-1.html"), "第01-05集"),
                        new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/434084-1-2.html"), "第06-10集"),
                        new Catalog.Episode(java.net.URI.create("https://www.kkys20.com/play/434084-1-3.html"), "第11-15集")
                ))
        ));
        assertTrue(OnlineMetadataEnricher.hasSeriesEpisodes(rangeSeries));

        // 2) 贴邻汉字年份提取（妈妈别哭2015 -> 2015，不被标签错年误导）
        assertEquals(2015, OnlineMetadataEnricher.parseYear("妈妈别哭2015 1983"));
        assertEquals(2002, OnlineMetadataEnricher.parseYear("火影忍者2002"));

        // 3) 跨年代同名异片硬把关：2026 新片拒配 1970 老片、1987《红楼梦》拒配 2018 同名片；
        //    同时放行演唱会蓝光再版（皇后乐队蒙特利尔现场演唱会）与长播动画（喜羊羊与灰太狼）
        org.json.JSONObject oldWestern = new org.json.JSONObject(
                "{\"id\":999,\"title\":\"法外狂徒\",\"release_date\":\"1970-01-01\",\"vote_count\":80,\"popularity\":12.0,\"backdrop_path\":\"/w.jpg\"}");
        assertEquals(null, OnlineMetadataEnricher.rankCandidates(
                List.of(oldWestern), "法外狂徒", "movie", 2026, ""));

        org.json.JSONObject wrongRedChamber = new org.json.JSONObject(
                "{\"id\":888,\"title\":\"红楼梦\",\"release_date\":\"2018-10-19\",\"vote_count\":30,\"popularity\":8.0,\"backdrop_path\":\"/r.jpg\"}");
        assertEquals(null, OnlineMetadataEnricher.rankCandidates(
                List.of(wrongRedChamber), "红楼梦", "movie", 1987, "CN"));

        org.json.JSONObject queenConcert = new org.json.JSONObject(
                "{\"id\":777,\"title\":\"皇后乐队蒙特利尔现场演唱会\",\"release_date\":\"2007-10-29\",\"vote_count\":95,\"popularity\":15.0,\"backdrop_path\":\"/q.jpg\"}");
        assertEquals(777, OnlineMetadataEnricher.rankCandidates(
                List.of(queenConcert), "皇后乐队蒙特利尔现场演唱会", "movie", 2027, "").getInt("id"));

        org.json.JSONObject wrongShortTv = new org.json.JSONObject(
                "{\"id\":666,\"name\":\"骄傲\",\"first_air_date\":\"2018-05-03\",\"vote_count\":20,\"popularity\":6.0,\"origin_country\":[\"FR\"],\"genre_ids\":[18],\"backdrop_path\":\"/p.jpg\"}");
        assertEquals(null, OnlineMetadataEnricher.rankCandidates(
                List.of(wrongShortTv), "骄傲", "tv", 2026, "CN"));

        org.json.JSONObject longRunningAnime = new org.json.JSONObject(
                "{\"id\":555,\"name\":\"喜羊羊与灰太狼\",\"first_air_date\":\"2005-08-03\",\"vote_count\":45,\"popularity\":20.0,\"origin_country\":[\"CN\"],\"genre_ids\":[16,10762],\"backdrop_path\":\"/x.jpg\"}");
        assertEquals(555, OnlineMetadataEnricher.rankCandidates(
                List.of(longRunningAnime), "喜羊羊与灰太狼", "tv", 2026, "CN").getInt("id"));

        // 4) 短剧长标题季号前语气词「啊」归并（我合成了全世界啊第四季 -> 我合成了全世界），且不误伤短片名或「啦」
        assertEquals(ShortDramaSeriesGrouper.parse("我合成了全世界第一季").seriesKey(),
                ShortDramaSeriesGrouper.parse("我合成了全世界啊第四季").seriesKey());
        assertEquals("是王者啊", ShortDramaSeriesGrouper.parse("是王者啊").displayBaseName());
        assertEquals(ShortDramaSeriesGrouper.parse("家有五女穿越来的他连夜搞事业啦").seriesKey(),
                ShortDramaSeriesGrouper.parse("家有五女穿越来的他连夜搞事业啦第二季").seriesKey());

        // 5) 空格分隔的重复集号前缀清洗（第01话 / 第1集 / 第1期 + 空格 + 副标题），同时保留「上/下」半集标记
        assertEquals("第1集 · 游泳馆踢馆和机器老师诞生",
                DetailPane.formatEpisodeLabel("第1集", "第01话 游泳馆踢馆和机器老师诞生", "哈小浪上学记第一季"));
        assertEquals("第1集 · 太阳帝国",
                DetailPane.formatEpisodeLabel("第1集", "第1集  太阳帝国", "太阳系的奇迹"));
        assertEquals("第1期 · 广东徐闻雷子姜姜露营初体验",
                DetailPane.formatEpisodeLabel("第1期", "第1期 广东徐闻雷子姜姜露营初体验", "去野吧餐桌"));
        assertEquals("第1集 · 第1集 上",
                DetailPane.formatEpisodeLabel("第1集", "第1集 上", "某综艺"));
    }
}
