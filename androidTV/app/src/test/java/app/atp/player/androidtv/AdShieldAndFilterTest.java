package app.atp.player.androidtv;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class AdShieldAndFilterTest {

    @Test
    public void hlsFilterRemovesSandwichAdAndKeepsEncryptedKey() {
        StringBuilder sb = new StringBuilder();
        sb.append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n");
        sb.append("#EXT-X-KEY:METHOD=AES-128,URI=\"keys/main.key\"\n");
        for (int i = 0; i < 20; i++) {
            sb.append("#EXTINF:6.000,\nseg_a_").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-DISCONTINUITY\n");
        sb.append("#EXT-X-KEY:METHOD=NONE\n");
        for (int i = 0; i < 3; i++) {
            sb.append("#EXTINF:5.000,\nhttps://ads.example.net/promo/ad_").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-DISCONTINUITY\n");
        sb.append("#EXT-X-KEY:METHOD=AES-128,URI=\"keys/main.key\"\n");
        for (int i = 0; i < 20; i++) {
            sb.append("#EXTINF:6.000,\nseg_b_").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-ENDLIST\n");

        URI base = URI.create("https://cdn.movie.test/ep1/index.m3u8");
        HLSAdFilter.AdFilterResult res = HLSAdFilter.filterM3U8(sb.toString(), base);
        assertEquals(1, res.removedBlocks());
        assertEquals(3, res.removedSegments());
        assertEquals(15.0, res.removedSeconds(), 0.1);
        assertNotNull(res.summaryText());
        assertFalse(res.playlist().contains("ads.example.net"));
        assertTrue(res.playlist().contains("https://cdn.movie.test/ep1/keys/main.key"));
        assertTrue(res.playlist().contains("https://cdn.movie.test/ep1/seg_a_0.ts"));
        assertTrue(res.playlist().contains("https://cdn.movie.test/ep1/seg_b_19.ts"));
    }

    @Test
    public void hlsFilterRemovesRepeatedAdFingerprintSameFps() {
        StringBuilder sb = new StringBuilder();
        sb.append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n");
        for (int i = 0; i < 25; i++) {
            sb.append("#EXTINF:4.000,\nmain1_").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-DISCONTINUITY\n");
        sb.append("#EXTINF:3.240,\nad1_0.ts\n#EXTINF:5.680,\nad1_1.ts\n#EXTINF:4.120,\nad1_2.ts\n");
        sb.append("#EXT-X-DISCONTINUITY\n");
        for (int i = 0; i < 25; i++) {
            sb.append("#EXTINF:4.000,\nmain2_").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-DISCONTINUITY\n");
        sb.append("#EXTINF:3.240,\nad2_0.ts\n#EXTINF:5.680,\nad2_1.ts\n#EXTINF:4.120,\nad2_2.ts\n");
        sb.append("#EXT-X-DISCONTINUITY\n");
        for (int i = 0; i < 20; i++) {
            sb.append("#EXTINF:4.000,\nmain3_").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-ENDLIST\n");

        HLSAdFilter.AdFilterResult res = HLSAdFilter.filterM3U8(
                sb.toString(), URI.create("https://cdn.movie.test/ep2/index.m3u8"));
        assertEquals(2, res.removedBlocks());
        assertEquals(6, res.removedSegments());
        assertFalse(res.playlist().contains("ad1_0.ts"));
        assertFalse(res.playlist().contains("ad2_0.ts"));
    }

    @Test
    public void hlsFilterSafetyCapAbortsExcessiveRemoval() {
        StringBuilder sb = new StringBuilder();
        sb.append("#EXTM3U\n#EXT-X-VERSION:3\n");
        for (int i = 0; i < 30; i++) {
            sb.append("#EXTINF:6.000,\nmain_").append(i).append(".ts\n");
        }
        // 3 huge fake ad blocks totalling > 15% of 180s
        for (int b = 0; b < 3; b++) {
            sb.append("#EXT-X-DISCONTINUITY\n");
            for (int k = 0; k < 4; k++) {
                sb.append("#EXTINF:5.000,\nhttps://ads.other.test/ad_").append(b).append("_").append(k).append(".ts\n");
            }
        }
        sb.append("#EXT-X-ENDLIST\n");

        HLSAdFilter.AdFilterResult res = HLSAdFilter.filterM3U8(
                sb.toString(), URI.create("https://cdn.movie.test/ep3/index.m3u8"));
        assertEquals(0, res.removedBlocks());
    }

    @Test
    public void hlsFilterRemovesCadencePairIntegerGridAndRepeatedUriAds() {
        // 1) 大陆专用 k=5 倍数节拍：保留前导 4 片截断正片，仅移除 (2,3) 拆分广告
        StringBuilder sb = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:7\n");
        int seg = 0;
        for (int b = 0; b < 50; b++) {
            if (b > 0) sb.append("#EXT-X-DISCONTINUITY\n");
            if (b == 24) {
                for (int k = 0; k < 4; k++) sb.append("#EXTINF:4.040,\ntrunc_main_").append(k).append(".ts\n");
                sb.append("#EXT-X-DISCONTINUITY\n#EXTINF:6.880,\nad_a_0.ts\n#EXTINF:3.440,\nad_a_1.ts\n");
                sb.append("#EXT-X-DISCONTINUITY\n#EXTINF:2.760,\nad_b_0.ts\n#EXTINF:5.760,\nad_b_1.ts\n#EXTINF:0.920,\nad_b_2.ts\n");
                continue;
            }
            int cnt = (b == 10) ? 10 : 5;
            for (int k = 0; k < cnt; k++) {
                sb.append(seg % 2 == 0 ? "#EXTINF:4.00,\n" : "#EXTINF:3.96,\n");
                sb.append("main_").append(seg++).append(".ts\n");
            }
        }
        sb.append("#EXT-X-ENDLIST\n");
        HLSAdFilter.AdFilterResult r1 = HLSAdFilter.filterM3U8(sb.toString(), URI.create("https://xg.test/ep/index.m3u8"));
        assertEquals(1, r1.removedBlocks());
        assertEquals(5, r1.removedSegments());
        assertFalse(r1.playlist().contains("ad_a_0.ts"));
        assertTrue(r1.playlist().contains("trunc_main_0.ts"));

        // 2) 秒播全 5.0s 整数正片 + 30fps 6 片广告
        StringBuilder s10 = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n");
        double[] ad10 = {2.033333, 2.033333, 2.7, 2.933333, 3.933333, 1.366667};
        for (int b = 0; b < 80; b++) {
            if (b > 0) s10.append("#EXT-X-DISCONTINUITY\n");
            if (b == 42) {
                for (int k = 0; k < ad10.length; k++) {
                    s10.append("#EXTINF:").append(ad10[k]).append(",\nad_s10_").append(k).append(".ts\n");
                }
            } else {
                for (int k = 0; k < 3; k++) {
                    s10.append("#EXTINF:5.000000,\ns10_").append(b).append("_").append(k).append(".ts\n");
                }
            }
        }
        s10.append("#EXT-X-ENDLIST\n");
        HLSAdFilter.AdFilterResult r2 = HLSAdFilter.filterM3U8(s10.toString(), URI.create("https://cdn.test/s10/index.m3u8"));
        assertEquals(1, r2.removedBlocks());
        assertEquals(6, r2.removedSegments());
        assertFalse(r2.playlist().contains("ad_s10_0.ts"));

        // 3) IK 线路重复路径指纹
        StringBuilder ik = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n");
        double[] ikAd = {3.0, 3.0, 5.0, 3.0, 3.0, 0.64};
        for (int b = 0; b < 36; b++) {
            if (b > 0) ik.append("#EXT-X-DISCONTINUITY\n");
            if (b == 5 || b == 18 || b == 33) {
                for (int k = 0; k < ikAd.length; k++) {
                    ik.append("#EXTINF:").append(ikAd[k]).append(",\ntFQBHTJW_").append(k).append(".ts?sign=").append(b).append("\n");
                }
            } else {
                for (int k = 0; k < 4; k++) {
                    ik.append("#EXTINF:4.00,\nep_").append(b).append("_").append(k).append(".ts\n");
                }
            }
        }
        ik.append("#EXT-X-ENDLIST\n");
        HLSAdFilter.AdFilterResult r3 = HLSAdFilter.filterM3U8(ik.toString(), URI.create("https://ik.test/v/index.m3u8"));
        assertEquals(3, r3.removedBlocks());
        assertEquals(18, r3.removedSegments());
        assertFalse(r3.playlist().contains("tFQBHTJW_0.ts"));
    }

    @Test
    public void localHlsProxyServesRegisteredPlaylistOverLoopback() throws Exception {
        String sample = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:6.0,\nhttps://cdn.test/0.ts\n#EXT-X-ENDLIST\n";
        URI uri = LocalHlsProxy.shared().register(sample);
        assertNotNull(uri);
        assertEquals("127.0.0.1", uri.getHost());

        HttpURLConnection conn = (HttpURLConnection) new URL(uri.toString()).openConnection();
        conn.setConnectTimeout(2000);
        conn.setReadTimeout(2000);
        assertEquals(200, conn.getResponseCode());
        try (InputStream in = conn.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            assertEquals(sample, out.toString(StandardCharsets.UTF_8.name()));
        } finally {
            conn.disconnect();
        }
    }

    @Test
    public void marqueeShieldDetectsTopLetterboxTextAndIgnoresCleanFrame() {
        int w = 320, h = 180;
        byte[] rgb = new byte[w * h * 3];

        // Fill middle picture area (12%..88%) with bright scene pixels
        for (int y = 22; y < 158; y++) {
            for (int x = 0; x < w; x++) {
                int idx = (y * w + x) * 3;
                rgb[idx] = (byte) 110;
                rgb[idx + 1] = (byte) 130;
                rgb[idx + 2] = (byte) 150;
            }
        }
        // Clean frame with symmetrical black bars (no text) -> must NOT detect
        MarqueeShield.Detection clean = MarqueeShield.detectTopMarqueeRGB(rgb, w, h);
        assertFalse(clean.detected());

        // Draw alternating vivid red/black strokes inside top black bar (rows 6..15)
        for (int y = 6; y <= 15; y++) {
            for (int x = 40; x < 280; x++) {
                if ((x / 4) % 2 == 0) {
                    int idx = (y * w + x) * 3;
                    rgb[idx] = (byte) 230;
                    rgb[idx + 1] = (byte) 20;
                    rgb[idx + 2] = (byte) 20;
                }
            }
        }
        MarqueeShield.Detection found = MarqueeShield.detectTopMarqueeRGB(rgb, w, h);
        assertTrue("Expected marquee detection: " + found, found.detected());
        assertTrue(found.topPct() >= 0.08 && found.topPct() <= 0.16);
        assertEquals(found.topPct(), MarqueeShield.computeAction(MarqueeShield.Mode.AUTO, found).topPct(), 0.001);
        assertEquals(0.0, MarqueeShield.computeAction(MarqueeShield.Mode.OFF, found).topPct(), 0.001);
    }

    @Test
    public void localHlsProxyRejectsWrongTokenAndSupportsHead() throws Exception {
        String sample = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:5.0,\nhttps://cdn.test/seg.ts\n#EXT-X-ENDLIST\n";
        URI uri = LocalHlsProxy.shared().register(sample);
        assertNotNull(uri);
        assertTrue(uri.getQuery().contains("token="));

        // HEAD succeeds with 200
        HttpURLConnection head = (HttpURLConnection) new URL(uri.toString()).openConnection();
        head.setRequestMethod("HEAD");
        assertEquals(200, head.getResponseCode());
        head.disconnect();

        // Wrong token returns 404
        String badUrl = uri.toString().replaceAll("token=[^&]+", "token=0000000000000000");
        HttpURLConnection bad = (HttpURLConnection) new URL(badUrl).openConnection();
        assertEquals(404, bad.getResponseCode());
        bad.disconnect();
    }

    @Test
    public void searchResultSorterOrdersSeasonsNaturally() {
        java.util.List<Catalog.Title> raw = java.util.Arrays.asList(
                new Catalog.Title(11, "汪汪队立大功第十一季", "", "", ""),
                new Catalog.Title(3, "汪汪队立大功第三季", "", "", ""),
                new Catalog.Title(10, "汪汪队立大功第十季", "", "", ""),
                new Catalog.Title(1, "汪汪队立大功第一季", "", "", "")
        );
        java.util.List<Catalog.Title> sorted = SearchResultSorter.sort(raw, "汪汪队");
        assertEquals(1L, sorted.get(0).id());
        assertEquals(3L, sorted.get(1).id());
        assertEquals(10L, sorted.get(2).id());
        assertEquals(11L, sorted.get(3).id());
    }

    @Test
    public void metadataEnricherParsesEpisodesCountriesAndCrossSeasonOffsets() {
        assertEquals(12, OnlineMetadataEnricher.extractEpisodeNumber("第十二集"));
        assertEquals(5, OnlineMetadataEnricher.extractEpisodeNumber("S02E05"));
        assertEquals(7, OnlineMetadataEnricher.extractEpisodeNumber("07 高清"));
        assertEquals(0, OnlineMetadataEnricher.extractEpisodeNumber("第20261125期"));
        assertEquals("US", OnlineMetadataEnricher.extractPreferredCountryCode("无耻之徒美版", ""));
        assertTrue(OnlineMetadataEnricher.fallbackSearchCandidates("超级飞侠20之星核危机下").contains("超级飞侠"));

        java.util.Map<Integer, OnlineMetadataEnricher.EpisodeArt> eps = new java.util.HashMap<>();
        eps.put(1, new OnlineMetadataEnricher.EpisodeArt(1, "首集", "", "still1.jpg", 22));
        eps.put(3, new OnlineMetadataEnricher.EpisodeArt(3, "第三集", "", "still3.jpg", 22));
        OnlineMetadataEnricher.Metadata m = new OnlineMetadataEnricher.Metadata(
                "", "", "", "2024", "", "", java.util.Collections.emptyList(), eps, true);
        assertEquals("still3.jpg", m.resolvedEpisodeArtwork(51, 49).stillUrl());
    }

    @Test
    public void findNextEpisodeSupportsAscendingAndDescendingLinesAndNearEndGuard() {
        java.util.List<Catalog.Episode> asc = java.util.Arrays.asList(
                new Catalog.Episode(URI.create("https://x/1"), "第01集"),
                new Catalog.Episode(URI.create("https://x/2"), "第02集"),
                new Catalog.Episode(URI.create("https://x/3"), "第03集")
        );
        Catalog.Detail dAsc = new Catalog.Detail("", "", java.util.Collections.singletonList(new Catalog.Line("L1", asc)));
        assertEquals("第02集", MainActivity.findNextEpisode(dAsc, asc.get(0), -1).name());

        java.util.List<Catalog.Episode> desc = java.util.Arrays.asList(
                new Catalog.Episode(URI.create("https://x/3"), "第03集"),
                new Catalog.Episode(URI.create("https://x/2"), "第02集"),
                new Catalog.Episode(URI.create("https://x/1"), "第01集")
        );
        Catalog.Detail dDesc = new Catalog.Detail("", "", java.util.Collections.singletonList(new Catalog.Line("L1", desc)));
        assertEquals("第02集", MainActivity.findNextEpisode(dDesc, desc.get(2), -1).name());
        assertEquals("第03集", MainActivity.findNextEpisode(dDesc, desc.get(1), -1).name());

        assertTrue(PlayerScreen.isNearEnd(1_315_000L, 1_315_000L, 1_320_000L));
        assertFalse(PlayerScreen.isNearEnd(120_000L, 120_000L, 1_320_000L));
    }
}
