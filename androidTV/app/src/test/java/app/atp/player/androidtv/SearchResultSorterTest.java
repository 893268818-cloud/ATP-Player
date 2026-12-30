package app.atp.player.androidtv;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SearchResultSorterTest {

    private static Catalog.Title t(long id, String name) {
        return new Catalog.Title(id, name, "https://example.com/" + id + ".jpg", "", "");
    }

    private static Catalog.Title t(long id, String name, String poster, String sourceRef) {
        return new Catalog.Title(id, name, poster, "", "", sourceRef);
    }

    @Test
    public void pawPatrolSortsMainSeasons1To11ThenMoviesThenSpecialsThenSpinoffsGrouped() {
        List<Catalog.Title> input = Arrays.asList(
                t(1, "汪汪队立大功救援大冒险"),
                t(2, "汪汪队立大功大电影3勇闯恐龙岛"),
                t(3, "汪汪队立大功第十一季"),
                t(4, "汪汪队立大功第三季"),
                t(5, "汪汪队立大功之超能任务"),
                t(6, "汪汪队立大功第七季"),
                t(7, "汪汪队立大功第八季"),
                t(8, "汪汪队立大功第四季"),
                t(9, "汪汪队立大功第六季"),
                t(10, "汪汪队立大功第五季"),
                t(11, "汪汪队立大功第十季"),
                t(12, "汪汪队立大功大电影"),
                t(13, "汪汪队立大功第二季"),
                t(14, "汪汪队立大功第一季"),
                t(15, "汪汪队立大功第九季"),
                t(16, "汪汪队立大功大电影2超能大冒险"),
                t(17, "汪汪队之小砾与工程家族第三季"),
                t(18, "汪汪队之小砾与工程家族第二季国语"),
                t(19, "汪汪队之小砾与工程家族"),
                t(20, "汪汪队立大功第一季英文版"),
                t(21, "汪汪队立大功第二季 英文版"),
                t(22, "汪汪队立大功 特别篇")
        );

        List<Catalog.Title> sorted = SearchResultSorter.sort(input, "汪汪队立大功", false);

        // 1..11 国语正季严格按数字升序排最前
        assertEquals("汪汪队立大功第一季", sorted.get(0).name());
        assertEquals("汪汪队立大功第二季", sorted.get(1).name());
        assertEquals("汪汪队立大功第三季", sorted.get(2).name());
        assertEquals("汪汪队立大功第四季", sorted.get(3).name());
        assertEquals("汪汪队立大功第五季", sorted.get(4).name());
        assertEquals("汪汪队立大功第六季", sorted.get(5).name());
        assertEquals("汪汪队立大功第七季", sorted.get(6).name());
        assertEquals("汪汪队立大功第八季", sorted.get(7).name());
        assertEquals("汪汪队立大功第九季", sorted.get(8).name());
        assertEquals("汪汪队立大功第十季", sorted.get(9).name());
        assertEquals("汪汪队立大功第十一季", sorted.get(10).name());

        // 英文正季紧跟国语正季之后，同样按季升序
        assertEquals("汪汪队立大功第一季英文版", sorted.get(11).name());
        assertEquals("汪汪队立大功第二季 英文版", sorted.get(12).name());

        // 随后是主系列大电影（基准 -> 2 -> 3）
        assertEquals("汪汪队立大功大电影", sorted.get(13).name());
        assertEquals("汪汪队立大功大电影2超能大冒险", sorted.get(14).name());
        assertEquals("汪汪队立大功大电影3勇闯恐龙岛", sorted.get(15).name());

        // 特别篇在衍生剧之前
        assertEquals("汪汪队立大功 特别篇", sorted.get(16).name());

        // 多季衍生剧《小砾与工程家族》紧挨在一起按 基础 -> 第2季 -> 第3季 递增
        int rubbleIdx = -1;
        for (int i = 0; i < sorted.size(); i++) {
            if ("汪汪队之小砾与工程家族".equals(sorted.get(i).name())) {
                rubbleIdx = i;
                break;
            }
        }
        assertTrue(rubbleIdx >= 17);
        assertEquals("汪汪队之小砾与工程家族第二季国语", sorted.get(rubbleIdx + 1).name());
        assertEquals("汪汪队之小砾与工程家族第三季", sorted.get(rubbleIdx + 2).name());
    }

    @Test
    public void explicitEnglishQueryPrioritizesEnglishGroupWithSeasonOrder() {
        List<Catalog.Title> input = Arrays.asList(
                t(1, "海底小纵队 第一季"),
                t(2, "海底小纵队 第四季 英文版"),
                t(3, "海底小纵队 第二季"),
                t(4, "海底小纵队 第一季 英文版"),
                t(5, "海底小纵队 第二季 英文版")
        );

        List<Catalog.Title> sorted = SearchResultSorter.sort(input, "海底小纵队 英文");
        assertEquals("海底小纵队 第一季 英文版", sorted.get(0).name());
        assertEquals("海底小纵队 第二季 英文版", sorted.get(1).name());
        assertEquals("海底小纵队 第四季 英文版", sorted.get(2).name());
        assertEquals("海底小纵队 第一季", sorted.get(3).name());
        assertEquals("海底小纵队 第二季", sorted.get(4).name());
    }

    @Test
    public void englishTitleDetectionMatchesAppleTVRules() {
        assertTrue(Catalog.Title.isEnglishTitle("汪汪队立大功第一季英文版"));
        assertTrue(Catalog.Title.isEnglishTitle("汪汪队立大功第十一季英语"));
        assertTrue(Catalog.Title.isEnglishTitle("汪汪队立大功英语第十一季"));
        assertTrue(Catalog.Title.isEnglishTitle("海底小纵队 第一季 原声版"));
        assertFalse(Catalog.Title.isEnglishTitle("汪汪队立大功第一季 中文配音"));
        assertFalse(Catalog.Title.isEnglishTitle("汪汪队立大功第十一季国语"));
        assertFalse(Catalog.Title.isEnglishTitle("英语老师的秘密"));
    }

    @Test
    public void mergeCatalogTitlesSharesVerticalPosterAndDeduplicatesEnglish() {
        List<Catalog.Title> primary = Arrays.asList(
                t(10, "海底小纵队 第一季", "https://vres.jzxjlj.com/s1.jpg", ""),
                t(11, "海底小纵队 第二季", "https://vres.jzxjlj.com/s2.jpg", "")
        );
        List<Catalog.Title> supplemental = Arrays.asList(
                t(400_000_001L, "海底小纵队 第一季 英文版", "https://archive.org/services/img/octo", "archive:octo:S01"),
                t(100_000_099L, "海底小纵队第一季英语版", "", "maccms:modu:99"),
                t(200_000_088L, "海底小纵队 第二季 英文版", "", "maccms:guangsu:88"),
                t(400_000_005L, "海底小纵队：登陆冒险 第一季 英文版", "https://archive.org/services/img/above", "archive:above:ALL")
        );

        List<Catalog.Title> merged = Catalog.mergeCatalogTitles(primary, supplemental, false);
        // 两条第一季英文版去重为一条，且自动复用主源第一季竖版海报；无同季海报的 Archive 衍生季也自动继承主系列竖版海报
        assertEquals(5, merged.size());
        Catalog.Title s1En = merged.stream().filter(x -> x.name().contains("第一季") && !x.name().contains("登陆") && x.isEnglish()).findFirst().orElseThrow();
        Catalog.Title s2En = merged.stream().filter(x -> x.name().contains("第二季") && x.isEnglish()).findFirst().orElseThrow();
        Catalog.Title aboveEn = merged.stream().filter(x -> x.name().contains("登陆冒险")).findFirst().orElseThrow();
        assertEquals("https://vres.jzxjlj.com/s1.jpg", s1En.poster());
        assertEquals("https://vres.jzxjlj.com/s2.jpg", s2En.poster());
        assertEquals("https://vres.jzxjlj.com/s1.jpg", aboveEn.poster());
    }

    @Test
    public void parseArchiveMetadataSkipsIaMp4DuplicatesAndFormatsEpisodeNames() throws Exception {
        List<String> files = Arrays.asList(
                "S01E01 The Whale Shark.ia.mp4",
                "S01E01 The Whale Shark.mp4",
                "S01E02 The Undersea Storm.ia.mp4",
                "S01E02 The Undersea Storm.mp4",
                "S02E01 The Colossal Squid.mp4"
        );
        List<Catalog.Episode> eps = EnglishSources.buildArchiveEpisodesFromFileNames(files, EnglishSources.ARCHIVE_ENTRIES[0]);
        assertEquals(2, eps.size());
        assertEquals("E01 The Whale Shark", eps.get(0).name());
        assertEquals("E02 The Undersea Storm", eps.get(1).name());
    }

    @Test
    public void archiveDomesticFallbackMatchesExactSeasonAndIsolatesSpinoffs() {
        assertTrue(EnglishSources.matchesArchiveFallbackItem("海底小纵队第一季", "海底小纵队", 1, false));
        assertTrue(EnglishSources.matchesArchiveFallbackItem("海底小纵队 第一季", "海底小纵队", 1, false));
        assertFalse(EnglishSources.matchesArchiveFallbackItem("海底小纵队第二季", "海底小纵队", 1, false));
        assertFalse(EnglishSources.matchesArchiveFallbackItem("海底小纵队：登陆冒险 第一季", "海底小纵队", 1, false));
        assertFalse(EnglishSources.matchesArchiveFallbackItem("海底小纵队大电影", "海底小纵队", 1, false));
        assertTrue(EnglishSources.matchesArchiveFallbackItem("海底小纵队：登陆冒险 第一季", "海底小纵队", 1, true));
        assertFalse(EnglishSources.matchesArchiveFallbackItem("海底小纵队第一季", "海底小纵队", 1, true));
    }

    @Test
    public void archiveFallbackIgnoresUnreliableVodLangAndNeverReturnsMandarinDub() {
        String raw = "{\"list\":["
                + "{\"vod_id\":1,\"vod_name\":\"海底小纵队第一季\",\"vod_lang\":\"英语\",\"vod_play_from\":\"modum3u8\","
                + "\"vod_play_url\":\"第1集$https://a.example.com/cn1/index.m3u8#第2集$https://a.example.com/cn2/index.m3u8\"},"
                + "{\"vod_id\":2,\"vod_name\":\"海底小纵队第一季英文版\",\"vod_lang\":\"国语\",\"vod_play_from\":\"modum3u8\","
                + "\"vod_play_url\":\"第1集$https://a.example.com/en1/index.m3u8#第2集$https://a.example.com/en2/index.m3u8\"}"
                + "]}";
        EnglishSources.MatchedFallbackLines parsed = EnglishSources.parseMacCMSFallbackJson(
                EnglishSources.ENDPOINTS[0], raw, "海底小纵队", 1, false);
        assertEquals(1, parsed.englishLines().size());
        assertTrue(parsed.englishLines().get(0).episodes().get(0).address().toString().contains("/en1/"));
        assertTrue(parsed.backupLines().isEmpty());
    }

    @Test
    public void verifiedEnglishPawAndOctonautsEntriesAreSearchableAndDeduped() {
        List<Catalog.Title> paw = EnglishSources.matchLocalArchive("汪汪队");
        assertTrue(paw.stream().anyMatch(t -> t.name().equals("汪汪队立大功 第一季 英文版")));
        assertTrue(paw.stream().anyMatch(t -> t.name().equals("汪汪队立大功 第二季 英文版")));
        assertTrue(paw.stream().allMatch(Catalog.Title::isEnglish));
        assertTrue(EnglishSources.matchLocalArchive("wwd").size() >= 6);
        assertTrue(EnglishSources.matchLocalArchive("海底小纵队").stream()
                .anyMatch(t -> t.name().equals("海底小纵队 第十一季 英文版")));
        assertTrue(EnglishSources.isCuratedVod("modu", 83764L));
        assertTrue(EnglishSources.isCuratedVod("ikun", 68860L));
        assertFalse(EnglishSources.isCuratedVod("modu", 2281L));
    }

    @Test
    public void spinoffRubbleQueryDoesNotPullInMainPawPatrolEnglishEntries() {
        assertTrue(EnglishSources.matchLocalArchive("小砾工程队").isEmpty());
        assertTrue(EnglishSources.matchLocalArchive("汪汪队之小砾与工程家族").isEmpty());
        assertTrue(EnglishSources.matchLocalArchive("汪汪队 小砾").isEmpty());
        // 主系列多词检索依然精确命中对应季/大电影
        List<Catalog.Title> s1 = EnglishSources.matchLocalArchive("汪汪队 第一季");
        assertEquals(1, s1.size());
        assertEquals("汪汪队立大功 第一季 英文版", s1.get(0).name());
        assertTrue(EnglishSources.matchLocalArchive("汪汪队 英文").size() >= 6);
    }

    @Test
    public void macCmsOutOfOrderEpisodesAreSortedNumerically() {
        List<Catalog.Episode> eps = new java.util.ArrayList<>(Arrays.asList(
                new Catalog.Episode(java.net.URI.create("https://example.com/1.m3u8"), "第1集"),
                new Catalog.Episode(java.net.URI.create("https://example.com/3.m3u8"), "第3集"),
                new Catalog.Episode(java.net.URI.create("https://example.com/2.m3u8"), "第2集"),
                new Catalog.Episode(java.net.URI.create("https://example.com/10.m3u8"), "第10集")
        ));
        EnglishSources.sortEpisodesByNumberIfConsistent(eps);
        assertEquals("第1集", eps.get(0).name());
        assertEquals("第2集", eps.get(1).name());
        assertEquals("第3集", eps.get(2).name());
        assertEquals("第10集", eps.get(3).name());
    }

    @Test
    public void tmdbEnricherPrioritizesApiTmdbOrgAndCleansSeasonTitles() {
        OnlineMetadataEnricher enricher = new OnlineMetadataEnricher("dummy");
        List<String> bases = enricher.orderedApiBases();
        assertEquals("https://api.tmdb.org/3", bases.get(0));
        assertEquals("https://api.themoviedb.org/3", bases.get(1));
        assertEquals("猎魔人", OnlineMetadataEnricher.cleanOnlineTitle("猎魔人第三季"));
        assertEquals(3, OnlineMetadataEnricher.parseSeasonNumber("猎魔人第三季"));
        assertEquals("海底小纵队", OnlineMetadataEnricher.cleanOnlineTitle("海底小纵队 第一季 英文版"));
        assertEquals(1, OnlineMetadataEnricher.parseSeasonNumber("海底小纵队 第一季 英文版"));
    }

    @Test
    public void taxiDriverAndRelatedSeriesKeepSeasonsTogetherAndSpecialsAfter() {
        List<Catalog.Title> input = Arrays.asList(
                t(248771, "出租车"),
                t(26223, "出租车"),
                t(235491, "模范出租车2终映特辑"),
                t(312906, "模范出租车3"),
                t(37094, "模范出租车"),
                t(40823, "模范出租车2"),
                t(344545, "午夜出租车"),
                t(2411, "午夜出租车"),
                t(246169, "出租车司机的移民计划"),
                t(40980, "出租车司机"),
                t(240070, "出租车司机")
        );
        List<Catalog.Title> sorted = SearchResultSorter.sort(input, "出租车", false);
        int idx = -1;
        for (int i = 0; i < sorted.size(); i++) {
            if ("模范出租车".equals(sorted.get(i).name())) {
                idx = i;
                break;
            }
        }
        assertTrue(idx >= 0);
        assertEquals("模范出租车2", sorted.get(idx + 1).name());
        assertEquals("模范出租车3", sorted.get(idx + 2).name());
        assertEquals("模范出租车2终映特辑", sorted.get(idx + 3).name());
    }

    @Test
    public void subSeriesWithZhiAndSpecialEditionsStayGrouped() {
        List<Catalog.Title> qing = SearchResultSorter.sort(Arrays.asList(
                t(233399, "庆余年第一季特别版"),
                t(170530, "庆余年第二季"),
                t(27139, "庆余年第一季")
        ), "庆余年", false);
        assertEquals("庆余年第一季", qing.get(0).name());
        assertEquals("庆余年第二季", qing.get(1).name());
        assertEquals("庆余年第一季特别版", qing.get(2).name());

        List<Catalog.Title> witcher = SearchResultSorter.sort(Arrays.asList(
                t(340218, "猎魔女团之星光征程"),
                t(349084, "猎魔师"),
                t(345895, "猎魔女团之无畏同行"),
                t(355644, "猎魔女团之末世求生")
        ), "猎魔人", false);
        assertEquals("猎魔女团之无畏同行", witcher.get(0).name());
        assertEquals("猎魔女团之星光征程", witcher.get(1).name());
        assertEquals("猎魔女团之末世求生", witcher.get(2).name());
        assertEquals("猎魔师", witcher.get(3).name());
    }

    @Test
    public void curatedDirectFallbackAndCrossEndpointMatchingWorkCleanly() {
        // 核验条目追加 |direct: 直链兜底后，原有 maccms 去重仍精准命中且能解析出有效直链
        assertTrue(EnglishSources.isCuratedVod("360", 70703L));
        assertTrue(EnglishSources.isCuratedVod("360", 57458L));
        assertFalse(EnglishSources.isCuratedVod("direct", 0L));

        List<Catalog.Line> movie2Lines = EnglishSources.parseDirectFallbackLines(
                "maccms:360:57458|direct:https://vod2.maowushi.com/20240504/vAfLsqYl/index.m3u8|direct:https://play.modujx10.com/20240327/nte5wp2z/index.m3u8",
                "汪汪队立大功大电影2：超能大冒险 英文版");
        assertEquals(2, movie2Lines.size());
        assertEquals("https://vod2.maowushi.com/20240504/vAfLsqYl/index.m3u8",
                movie2Lines.get(0).episodes().get(0).address().toString());
        assertEquals("https://play.modujx10.com/20240327/nte5wp2z/index.m3u8",
                movie2Lines.get(1).episodes().get(0).address().toString());
        // 拒绝非 HTTPS 的非法直链
        assertTrue(EnglishSources.parseDirectFallbackLines("maccms:360:1|direct:http://insecure.example/a.m3u8", "测试").isEmpty());

        // 跨源兜底严格匹配同系列、同季且明确标注英文的条目，绝不混入国语或异季
        assertTrue(EnglishSources.matchesSameEnglishTitle("汪汪队立大功第12季英语", "汪汪队立大功 第十二季 英文版"));
        assertFalse(EnglishSources.matchesSameEnglishTitle("汪汪队立大功第12季", "汪汪队立大功 第十二季 英文版"));
        assertFalse(EnglishSources.matchesSameEnglishTitle("汪汪队立大功第11季英语", "汪汪队立大功 第十二季 英文版"));
        assertFalse(EnglishSources.matchesSameEnglishTitle("汪汪队立大功第12季国语", "汪汪队立大功 第十二季 英文版"));

        // 硬阻断错误与可重试超时区分
        assertTrue(EnglishSources.isHardBlockedError("ConnectException(Failed to connect)"));
        assertTrue(EnglishSources.isHardBlockedError("UnknownHostException(360zy.com)"));
        assertTrue(EnglishSources.isHardBlockedError("SSLHandshakeException(Connection reset)"));
        assertFalse(EnglishSources.isHardBlockedError("SocketTimeoutException(timeout)"));
    }

    @Test
    public void evaAndRemakePrefixFranchisesSortAndAliasCleanly() {
        // EVA 别名映射：不误触发英文偏好，且短 ASCII 词按词边界防误伤
        assertEquals("福音战士", SearchResultSorter.canonicalQuery("eva"));
        assertEquals("福音战士", SearchResultSorter.canonicalQuery("Evangelion"));
        assertEquals("福音战士", SearchResultSorter.canonicalQuery("新世纪福音战士"));
        assertFalse(SearchResultSorter.prefersEnglish("eva"));
        assertTrue(SearchResultSorter.prefersEnglish("PAW Patrol"));
        assertTrue(SearchResultSorter.namesMatch("EVA爆笑学园", "福音战士"));
        assertTrue(SearchResultSorter.namesMatch("新福音战士剧场版终", "福音战士"));
        assertFalse(SearchResultSorter.namesMatch("梦醒10分", "福音战士"));
        assertFalse(SearchResultSorter.namesMatch("Evangeline", "eva"));
        assertTrue(SearchResultSorter.namesFor("Evan").isEmpty());

        // 12 部 EVA 全版本排序：1995 TV → 2003 重制版 → 1997 旧剧场版 → 序/破/Q/终 → 30周年短片 → 衍生/纪录片
        List<Catalog.Title> evaInput = Arrays.asList(
                new Catalog.Title(108204L, "再见了所有的福音战士～庵野秀明的1214日～", "", "2021 / 日本 / 纪录片", ""),
                new Catalog.Title(180824L, "福音战士新剧场版破", "", "2009 / 日本 / 动画", ""),
                new Catalog.Title(329418L, "新世纪福音战士30周年纪念动画短片", "", "2026 / 日本 / 动画片", ""),
                new Catalog.Title(179831L, "新福音战士剧场版终", "", "2021 / 日本 / 动画", ""),
                new Catalog.Title(265362L, "新世纪福音战士2003重制版", "", "2003 / 日本 / 动画", ""),
                new Catalog.Title(20005L, "EVA爆笑学园", "", "2007 / 日本 / 短片", ""),
                new Catalog.Title(179949L, "福音战士新剧场版Q", "", "2012 / 日本 / 动画", ""),
                new Catalog.Title(179885L, "新世纪福音战士剧场版Air/真心为你", "", "1997 / 日本 / 动画", ""),
                new Catalog.Title(25306L, "新世纪福音战士", "", "1995 / 日本 / 动画", ""),
                new Catalog.Title(180823L, "福音战士新剧场版序", "", "2007 / 日本 / 动画", ""),
                new Catalog.Title(23622L, "新世纪福音战士剧场版死与新生", "", "1997 / 日本 / 动画", "")
        );
        List<Catalog.Title> sorted = SearchResultSorter.sort(evaInput, "福音战士", false);
        assertEquals("新世纪福音战士", sorted.get(0).name());
        assertEquals("新世纪福音战士2003重制版", sorted.get(1).name());
        assertEquals("新世纪福音战士剧场版Air/真心为你", sorted.get(2).name());
        assertEquals("新世纪福音战士剧场版死与新生", sorted.get(3).name());
        assertEquals("福音战士新剧场版序", sorted.get(4).name());
        assertEquals("福音战士新剧场版破", sorted.get(5).name());
        assertEquals("福音战士新剧场版Q", sorted.get(6).name());
        assertEquals("新福音战士剧场版终", sorted.get(7).name());
        assertEquals("新世纪福音战士30周年纪念动画短片", sorted.get(8).name());
        assertEquals("EVA爆笑学园", sorted.get(9).name());
        assertEquals("再见了所有的福音战士～庵野秀明的1214日～", sorted.get(10).name());

        // 同类其它「新」字开头重制番（新攻壳机动队 / 新狼与香辛料）自动进入主系列第一梯队，不再沉底
        List<Catalog.Title> gits = SearchResultSorter.sort(Arrays.asList(
                new Catalog.Title(133039L, "攻壳机动队塔奇克马的日常", "", "2002 / 日本", ""),
                new Catalog.Title(179980L, "攻壳机动队新剧场版", "", "2015 / 日本", ""),
                new Catalog.Title(311715L, "新攻壳机动队", "", "2026 / 日本", ""),
                new Catalog.Title(214535L, "攻壳机动队", "", "1995 / 日本", "")
        ), "攻壳机动队", false);
        assertEquals("攻壳机动队", gits.get(0).name());
        assertEquals("新攻壳机动队", gits.get(1).name());
        assertEquals("攻壳机动队新剧场版", gits.get(2).name());
        assertEquals("攻壳机动队塔奇克马的日常", gits.get(3).name());

        List<Catalog.Title> spice = SearchResultSorter.sort(Arrays.asList(
                new Catalog.Title(1L, "狼与笼中鸟", "", "2022 / 中国大陆", ""),
                new Catalog.Title(288615L, "新狼与香辛料", "", "2024 / 日本", ""),
                new Catalog.Title(2L, "狼与香辛料", "", "2008 / 日本", "")
        ), "狼与香辛料", false);
        assertEquals("狼与香辛料", spice.get(0).name());
        assertEquals("新狼与香辛料", spice.get(1).name());
        assertEquals("狼与笼中鸟", spice.get(2).name());
    }
}
