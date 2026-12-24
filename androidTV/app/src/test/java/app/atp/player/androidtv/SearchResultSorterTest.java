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
}
