package app.atp.player.androidtv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HLS（.m3u8）在线片源插播广告识别与无感过滤（完整对齐 Apple TV 端 HLSAdFilter.swift）。
 *
 * 四重规则：
 * 1. 帧率网格异常（对抗高频伪造 #EXT-X-DISCONTINUITY）；
 * 2. 重复时长指纹（含单块及相邻双块，识别同帧率重复广告）；
 * 3. 稀疏不连续夹心块（长正片间的 4~45 秒短片段）；
 * 4. 独立广告域名/路径特征块。
 */
final class HLSAdFilter {
    static final int PLAYLIST_BYTE_LIMIT = 5_000_000;
    static final int FETCH_TIMEOUT_MS = 4500;
    static final double MIN_VOD_SECONDS = 180.0;
    static final int MIN_VOD_SEGMENTS = 20;
    static final double MAX_AD_SECONDS_PER_BLOCK = 60.0;
    static final double MAX_REMOVED_RATIO = 0.15;
    static final double MAX_REMOVED_TOTAL_SECONDS = 300.0;

    private static final double[] FPS_GRID = {24.0, 25.0, 30.0, 24000.0 / 1001.0, 30000.0 / 1001.0};
    private static final double FPS_TOLERANCE = 0.035;

    private static final Pattern URI_ATTR = Pattern.compile("URI=\"([^\"]+)\"");
    private static final Pattern RESOLUTION = Pattern.compile("RESOLUTION=(\\d+)x(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern BANDWIDTH = Pattern.compile("BANDWIDTH=(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern AD_PATH = Pattern.compile(
            "(?:^|/)(?:ad|ads|advert|adverts|guanggao|promo|sponsor)(?:/|_|-|\\.)",
            Pattern.CASE_INSENSITIVE);

    record Segment(double duration, String uri, String extinfLine, List<String> extraLines,
                   String keyLine, String mapLine) {}

    record QualityVariant(URI url, int width, int height, int bandwidth, int tier) {}

    record MasterResult(List<QualityVariant> variants, boolean hasSeparateAudio) {}

    record AdRange(double start, double end) {}

    record ParsedMedia(List<String> headers, List<List<Segment>> blocks, boolean hasEndlist) {}

    record AdFilterResult(String playlist, int removedBlocks, int removedSegments,
                          double removedSeconds, List<AdRange> adRanges, URI mediaURL) {
        String summaryText() {
            if (removedBlocks <= 0 || removedSegments <= 0) return null;
            int seconds = Math.max(1, (int) Math.round(removedSeconds));
            if (seconds >= 60) {
                int mins = seconds / 60;
                int rem = seconds % 60;
                String span = rem > 0 ? (mins + " 分 " + rem + " 秒") : (mins + " 分钟");
                return "已跳过 " + removedBlocks + " 段插播广告 · " + span;
            }
            return "已跳过 " + removedBlocks + " 段插播广告 · " + seconds + " 秒";
        }
    }

    record PreparedStream(URI playURL, URI originalURL, AdFilterResult adResult, boolean hasSeparateAudio) {}

    private record UrlGroup(String host, String dirPrefix) {}

    private HLSAdFilter() {}

    static MasterResult parseMasterVariants(String text, URI baseURL) {
        String cleaned = stripBOM(text);
        List<String> lines = new ArrayList<>();
        for (String raw : cleaned.split("\\r?\\n")) {
            String t = raw.trim();
            if (!t.isEmpty()) lines.add(t);
        }
        boolean hasStreamInf = false;
        boolean hasAudio = false;
        for (String line : lines) {
            if (line.startsWith("#EXT-X-STREAM-INF:")) hasStreamInf = true;
            if (line.startsWith("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO") && line.contains("URI=\"")) {
                hasAudio = true;
            }
        }
        if (!hasStreamInf) {
            return new MasterResult(Collections.emptyList(), false);
        }
        List<QualityVariant> variants = new ArrayList<>();
        Set<URI> seen = new HashSet<>();
        String pendingInf = null;
        for (String line : lines) {
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pendingInf = line;
            } else if (pendingInf != null && !line.startsWith("#")) {
                int width = 0, height = 0, bw = 0;
                Matcher rm = RESOLUTION.matcher(pendingInf);
                if (rm.find()) {
                    width = parseIntSafe(rm.group(1));
                    height = parseIntSafe(rm.group(2));
                }
                Matcher bm = BANDWIDTH.matcher(pendingInf);
                if (bm.find()) {
                    bw = parseIntSafe(bm.group(1));
                }
                URI resolved = resolveURI(line, baseURL);
                if (resolved != null && seen.add(resolved)) {
                    variants.add(new QualityVariant(resolved, width, height, bw, qualityTier(width, height)));
                }
                pendingInf = null;
            }
        }
        variants.sort((a, b) -> {
            if (a.tier != b.tier) return Integer.compare(b.tier, a.tier);
            int la = a.width * a.height;
            int ra = b.width * b.height;
            if (la != ra) return Integer.compare(ra, la);
            return Integer.compare(b.bandwidth, a.bandwidth);
        });
        return new MasterResult(variants, hasAudio);
    }

    private static int qualityTier(int width, int height) {
        if (width <= 0 && height <= 0) return 0;
        int effH = Math.max(height, (int) Math.round(width * 9.0 / 16.0));
        if (width >= 3400 || effH >= 1900) return 4;
        if (width >= 2300 || effH >= 1300) return 3;
        if (width >= 1700 || effH >= 960) return 2;
        if (width >= 1150 || effH >= 660) return 1;
        return 0;
    }

    static ParsedMedia parseMediaPlaylist(String text, URI baseURL) {
        String[] lines = stripBOM(text).split("\\r?\\n");
        List<String> headers = new ArrayList<>();
        List<List<Segment>> blocks = new ArrayList<>();
        blocks.add(new ArrayList<>());
        boolean hasEndlist = false;
        boolean seenSegment = false;
        String activeKey = null;
        String activeMap = null;
        String pendingExtinf = null;
        double pendingDuration = 0.0;
        List<String> pendingExtra = new ArrayList<>();

        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if ("#EXT-X-ENDLIST".equals(line)) {
                hasEndlist = true;
                continue;
            }
            if ("#EXT-X-DISCONTINUITY".equals(line)) {
                if (!blocks.get(blocks.size() - 1).isEmpty()) {
                    blocks.add(new ArrayList<>());
                }
                continue;
            }
            if (line.startsWith("#EXT-X-KEY:")) {
                activeKey = resolveAttrURI(line, baseURL);
                continue;
            }
            if (line.startsWith("#EXT-X-MAP:")) {
                activeMap = resolveAttrURI(line, baseURL);
                continue;
            }
            if (line.startsWith("#EXTINF:")) {
                pendingExtinf = line;
                String after = line.substring("#EXTINF:".length());
                int comma = after.indexOf(',');
                String durPart = comma >= 0 ? after.substring(0, comma) : after;
                try {
                    pendingDuration = Math.max(0.0, Double.parseDouble(durPart.trim()));
                } catch (NumberFormatException e) {
                    pendingDuration = 0.0;
                }
                continue;
            }
            if (line.startsWith("#")) {
                boolean perSeg = line.startsWith("#EXT-X-BYTERANGE:") || line.startsWith("#EXT-X-PROGRAM-DATE-TIME:");
                if (!seenSegment && !perSeg) {
                    headers.add(line);
                } else if (pendingExtinf != null || perSeg) {
                    pendingExtra.add(line);
                }
                continue;
            }
            if (pendingExtinf != null) {
                seenSegment = true;
                URI resolved = resolveURI(line, baseURL);
                String absURI = resolved != null ? resolved.toString() : line;
                blocks.get(blocks.size() - 1).add(new Segment(
                        pendingDuration, absURI, pendingExtinf, new ArrayList<>(pendingExtra), activeKey, activeMap));
                pendingExtinf = null;
                pendingDuration = 0.0;
                pendingExtra.clear();
            }
        }
        List<List<Segment>> nonEmpty = new ArrayList<>();
        for (List<Segment> b : blocks) {
            if (!b.isEmpty()) nonEmpty.add(b);
        }
        return new ParsedMedia(headers, nonEmpty, hasEndlist);
    }

    static AdFilterResult filterM3U8(String text, URI baseURL) {
        ParsedMedia parsed = parseMediaPlaylist(text, baseURL);
        if (!parsed.hasEndlist || parsed.blocks.isEmpty()) {
            return new AdFilterResult(text, 0, 0, 0.0, Collections.emptyList(), baseURL);
        }
        Set<Integer> adIndices = detectAdBlocks(parsed.blocks);
        if (adIndices.isEmpty()) {
            return new AdFilterResult(text, 0, 0, 0.0, Collections.emptyList(), baseURL);
        }

        List<AdRange> adRanges = new ArrayList<>();
        int removedSegments = 0;
        double removedSeconds = 0.0;
        double cursor = 0.0;
        for (int idx = 0; idx < parsed.blocks.size(); idx++) {
            List<Segment> block = parsed.blocks.get(idx);
            double dur = sumDurations(block);
            if (adIndices.contains(idx)) {
                removedSegments += block.size();
                removedSeconds += dur;
                if (!adRanges.isEmpty() && Math.abs(adRanges.get(adRanges.size() - 1).end - cursor) < 0.05) {
                    AdRange prev = adRanges.get(adRanges.size() - 1);
                    adRanges.set(adRanges.size() - 1, new AdRange(prev.start, cursor + dur));
                } else {
                    adRanges.add(new AdRange(cursor, cursor + dur));
                }
            }
            cursor += dur;
        }

        List<String> out = new ArrayList<>(parsed.headers.isEmpty()
                ? Arrays.asList("#EXTM3U", "#EXT-X-VERSION:3")
                : parsed.headers);
        if (out.isEmpty() || !out.get(0).startsWith("#EXTM3U")) {
            out.add(0, "#EXTM3U");
        }

        boolean emittedAny = false;
        Integer lastBlockIndex = null;
        String emittedKey = null;
        String emittedMap = null;

        for (int idx = 0; idx < parsed.blocks.size(); idx++) {
            if (adIndices.contains(idx)) continue;
            if (emittedAny && lastBlockIndex != null && idx != lastBlockIndex) {
                out.add("#EXT-X-DISCONTINUITY");
            }
            for (Segment seg : parsed.blocks.get(idx)) {
                if (!equalsNullable(seg.keyLine, emittedKey)) {
                    out.add(seg.keyLine != null ? seg.keyLine : "#EXT-X-KEY:METHOD=NONE");
                    emittedKey = seg.keyLine;
                }
                if (seg.mapLine != null && !seg.mapLine.equals(emittedMap)) {
                    out.add(seg.mapLine);
                    emittedMap = seg.mapLine;
                }
                out.addAll(seg.extraLines);
                out.add(seg.extinfLine);
                out.add(seg.uri);
                emittedAny = true;
            }
            lastBlockIndex = idx;
        }

        if (!emittedAny) {
            return new AdFilterResult(text, 0, 0, 0.0, Collections.emptyList(), baseURL);
        }
        out.add("#EXT-X-ENDLIST");
        List<AdRange> rounded = new ArrayList<>(adRanges.size());
        for (AdRange r : adRanges) {
            rounded.add(new AdRange(round2(r.start), round2(r.end)));
        }
        return new AdFilterResult(
                String.join("\n", out) + "\n",
                rounded.size(),
                removedSegments,
                round2(removedSeconds),
                rounded,
                baseURL);
    }

    static Set<Integer> detectAdBlocks(List<List<Segment>> blocks) {
        List<Segment> allSegments = new ArrayList<>();
        for (List<Segment> b : blocks) allSegments.addAll(b);
        int totalSegs = allSegments.size();
        double totalDur = sumDurations(allSegments);
        int blockCount = blocks.size();
        if (totalSegs < MIN_VOD_SEGMENTS || totalDur < MIN_VOD_SECONDS || blockCount < 2) {
            return Collections.emptySet();
        }

        List<Double> durations = new ArrayList<>();
        for (Segment s : allSegments) {
            if (s.duration > 0) durations.add(s.duration);
        }
        if (durations.isEmpty()) return Collections.emptySet();
        double medSegDur = median(durations);
        double[] domFpsCov = dominantFPS(durations);
        double domFPS = domFpsCov[0];
        double domCoverage = domFpsCov[1];
        int intHits = 0;
        for (double d : durations) {
            if (Math.abs(d - Math.rint(d)) <= 0.02) intHits++;
        }
        double intCoverage = (double) intHits / durations.size();

        double[] blockDurs = new double[blockCount];
        for (int i = 0; i < blockCount; i++) {
            blockDurs[i] = sumDurations(blocks.get(i));
        }

        Set<Integer> adIndices = new HashSet<>();

        // 规则 1：帧率网格异常（支持高置信度 25/30fps 公倍网格放宽）
        if (domCoverage >= 0.88 && totalSegs >= 30) {
            int[] nonDomCounts = new int[blockCount];
            boolean[] anomalous = new boolean[blockCount];
            for (int i = 0; i < blockCount; i++) {
                int nd = 0;
                for (Segment s : blocks.get(i)) {
                    if (!fitsFPS(s.duration, domFPS)) nd++;
                }
                nonDomCounts[i] = nd;
                int sz = blocks.get(i).size();
                double ratio = (double) nd / sz;
                boolean ok = ratio >= 0.60;
                if (!ok && domCoverage >= 0.94 && sz <= 12 && blockDurs[i] >= 4.0 && blockDurs[i] <= MAX_AD_SECONDS_PER_BLOCK) {
                    if (nd >= 3 && ratio >= 0.45) {
                        ok = true;
                    } else {
                        double avgDur = blockDurs[i] / sz;
                        if (nd >= 2 && ratio >= 0.40 && (avgDur <= medSegDur * 0.68 || avgDur >= medSegDur * 1.6)) {
                            ok = true;
                        }
                    }
                }
                anomalous[i] = ok;
            }
            int i = 0;
            while (i < blockCount) {
                if (!anomalous[i]) {
                    i++;
                    continue;
                }
                int j = i;
                while (j < blockCount && anomalous[j]) j++;
                int runSegs = 0, runNonDom = 0;
                double runDur = 0.0;
                for (int k = i; k < j; k++) {
                    runSegs += blocks.get(k).size();
                    runDur += blockDurs[k];
                    runNonDom += nonDomCounts[k];
                }
                double avgDur = runDur / Math.max(1, runSegs);
                boolean validRun = runDur >= 4.0 && runDur <= MAX_AD_SECONDS_PER_BLOCK
                        && runSegs <= 16
                        && (runNonDom >= 2 || (runNonDom >= 1 && runDur >= 8.0 && avgDur >= medSegDur * 1.8));
                if (validRun && !(i == 0 && runNonDom < 2)) {
                    for (int k = i; k < j; k++) adIndices.add(k);
                }
                i = j;
            }
        }

        // 规则 1b：整数秒主网格异常（对抗全 5.0s 整数正片被少数 30fps 小数广告反夺主帧率）
        if (intCoverage >= 0.92 && totalSegs >= 30) {
            for (int i = 1; i < blockCount; i++) {
                if (adIndices.contains(i)) continue;
                List<Segment> block = blocks.get(i);
                double bDur = blockDurs[i];
                if (bDur < 4.0 || bDur > MAX_AD_SECONDS_PER_BLOCK || block.size() < 2 || block.size() > 16) continue;
                int nonInt = 0;
                for (Segment s : block) {
                    if (Math.abs(s.duration - Math.rint(s.duration)) > 0.02) nonInt++;
                }
                double avgDur = bDur / block.size();
                if (nonInt >= 3 && ((double) nonInt / block.size()) >= 0.60
                        && (avgDur <= medSegDur * 0.72 || avgDur >= medSegDur * 1.45)) {
                    adIndices.add(i);
                }
            }
        }

        // 规则 2：重复时长指纹（单块 + 相邻双块）
        boolean denseBlocks = blockCount > 24;
        Map<List<Integer>, List<int[]>> singleOcc = new HashMap<>();
        for (int i = 0; i < blockCount; i++) {
            int sz = blocks.get(i).size();
            if (sz >= 2 && sz <= 12 && blockDurs[i] >= 5.0 && blockDurs[i] <= MAX_AD_SECONDS_PER_BLOCK) {
                List<Integer> sig = signatureOf(blocks.get(i));
                if (isNontrivialSignature(sig, denseBlocks)) {
                    singleOcc.computeIfAbsent(sig, k -> new ArrayList<>()).add(new int[]{i, i + 1});
                }
            }
        }
        Set<Integer> repeatedSingles = new HashSet<>();
        for (List<int[]> spans : singleOcc.values()) {
            if (spans.size() >= 2) {
                for (int[] sp : spans) {
                    for (int k = sp[0]; k < sp[1]; k++) repeatedSingles.add(k);
                }
            }
        }
        adIndices.addAll(repeatedSingles);

        Map<List<Integer>, List<int[]>> pairOcc = new HashMap<>();
        for (int i = 0; i < blockCount - 1; i++) {
            if (repeatedSingles.contains(i) || repeatedSingles.contains(i + 1)) continue;
            int s1 = blocks.get(i).size();
            int s2 = blocks.get(i + 1).size();
            if (s1 > 8 || s2 > 8) continue;
            int pairSegs = s1 + s2;
            double pairDur = blockDurs[i] + blockDurs[i + 1];
            if (pairSegs >= 3 && pairSegs <= 12 && pairDur >= 5.0 && pairDur <= MAX_AD_SECONDS_PER_BLOCK) {
                List<Segment> merged = new ArrayList<>(pairSegs);
                merged.addAll(blocks.get(i));
                merged.addAll(blocks.get(i + 1));
                List<Integer> sig = signatureOf(merged);
                if (isNontrivialSignature(sig, denseBlocks)) {
                    pairOcc.computeIfAbsent(sig, k -> new ArrayList<>()).add(new int[]{i, i + 2});
                }
            }
        }
        for (List<int[]> spans : pairOcc.values()) {
            List<int[]> nonOverlapping = new ArrayList<>();
            int lastEnd = -1;
            for (int[] sp : spans) {
                if (sp[0] >= lastEnd) {
                    nonOverlapping.add(sp);
                    lastEnd = sp[1];
                }
            }
            if (nonOverlapping.size() >= 2) {
                for (int[] sp : nonOverlapping) {
                    for (int k = sp[0]; k < sp[1]; k++) adIndices.add(k);
                }
            }
        }

        // 规则 2b：重复切片 URI 路径指纹（自动排除 Byte-Range 单文件流）
        Map<List<String>, List<int[]>> uriSingleOcc = new HashMap<>();
        for (int i = 0; i < blockCount; i++) {
            List<Segment> b = blocks.get(i);
            if (b.size() >= 2 && b.size() <= 15 && blockDurs[i] >= 4.0 && blockDurs[i] <= MAX_AD_SECONDS_PER_BLOCK
                    && !hasByteRange(b)) {
                List<String> paths = distinctPathSignature(b);
                if (paths != null) {
                    uriSingleOcc.computeIfAbsent(paths, k -> new ArrayList<>()).add(new int[]{i, i + 1});
                }
            }
        }
        Set<Integer> repeatedUriSingles = new HashSet<>();
        for (List<int[]> spans : uriSingleOcc.values()) {
            if (spans.size() >= 2) {
                for (int[] sp : spans) {
                    for (int k = sp[0]; k < sp[1]; k++) repeatedUriSingles.add(k);
                }
            }
        }
        adIndices.addAll(repeatedUriSingles);

        Map<List<String>, List<int[]>> uriPairOcc = new HashMap<>();
        for (int i = 0; i < blockCount - 1; i++) {
            if (repeatedUriSingles.contains(i) || repeatedUriSingles.contains(i + 1)) continue;
            int s1 = blocks.get(i).size();
            int s2 = blocks.get(i + 1).size();
            if (s1 > 8 || s2 > 8) continue;
            int pairSegs = s1 + s2;
            double pairDur = blockDurs[i] + blockDurs[i + 1];
            if (pairSegs >= 3 && pairSegs <= 15 && pairDur >= 4.0 && pairDur <= MAX_AD_SECONDS_PER_BLOCK) {
                List<Segment> merged = new ArrayList<>(pairSegs);
                merged.addAll(blocks.get(i));
                merged.addAll(blocks.get(i + 1));
                if (!hasByteRange(merged)) {
                    List<String> paths = distinctPathSignature(merged);
                    if (paths != null) {
                        uriPairOcc.computeIfAbsent(paths, k -> new ArrayList<>()).add(new int[]{i, i + 2});
                    }
                }
            }
        }
        for (List<int[]> spans : uriPairOcc.values()) {
            List<int[]> nonOverlapping = new ArrayList<>();
            int lastEnd = -1;
            for (int[] sp : spans) {
                if (sp[0] >= lastEnd) {
                    nonOverlapping.add(sp);
                    lastEnd = sp[1];
                }
            }
            if (nonOverlapping.size() >= 2) {
                for (int[] sp : nonOverlapping) {
                    for (int k = sp[0]; k < sp[1]; k++) adIndices.add(k);
                }
            }
        }

        // 规则 3 & 4：主机/目录分布
        Map<UrlGroup, Integer> groupCounts = new HashMap<>();
        for (Segment seg : allSegments) {
            UrlGroup g = urlGroup(seg.uri);
            groupCounts.put(g, groupCounts.getOrDefault(g, 0) + 1);
        }
        Map.Entry<UrlGroup, Integer> domEntry = null;
        for (Map.Entry<UrlGroup, Integer> e : groupCounts.entrySet()) {
            if (domEntry == null || e.getValue() > domEntry.getValue()) domEntry = e;
        }

        // 规则 3：稀疏不连续夹心块
        double[] sortedBlockDurs = Arrays.copyOf(blockDurs, blockCount);
        Arrays.sort(sortedBlockDurs);
        double upperMedianBlock = sortedBlockDurs[blockCount / 2];
        int longBlocks = 0;
        for (double d : blockDurs) if (d >= 90.0) longBlocks++;

        if (blockCount <= 24 && (upperMedianBlock >= 45.0 || longBlocks >= 2) && domEntry != null) {
            UrlGroup domGroup = domEntry.getKey();
            for (int i = 1; i < blockCount - 1; i++) {
                if (adIndices.contains(i)) continue;
                List<Segment> bSegs = blocks.get(i);
                double bDur = blockDurs[i];
                if (bDur < 4.0 || bDur > 45.0 || bSegs.isEmpty() || bSegs.size() > 15) continue;
                double prevDur = blockDurs[i - 1];
                double nextDur = blockDurs[i + 1];
                if (prevDur < 45.0 || nextDur < 45.0) continue;

                double avgDur = bDur / bSegs.size();
                boolean fpsMismatch = false;
                if (domCoverage >= 0.85) {
                    for (Segment s : bSegs) {
                        if (!fitsFPS(s.duration, domFPS)) {
                            fpsMismatch = true;
                            break;
                        }
                    }
                }
                boolean durOutlier = avgDur >= medSegDur * 1.6 || avgDur <= medSegDur * 0.5;
                boolean groupOutlier = true;
                for (Segment s : bSegs) {
                    if (urlGroup(s.uri).equals(domGroup)) {
                        groupOutlier = false;
                        break;
                    }
                }
                String prevKey = blocks.get(i - 1).get(blocks.get(i - 1).size() - 1).keyLine;
                String nextKey = blocks.get(i + 1).get(0).keyLine;
                boolean keyOutlier = !equalsNullable(bSegs.get(0).keyLine, prevKey) && equalsNullable(prevKey, nextKey);
                boolean classicSandwich = bDur <= 35.0 && prevDur >= 90.0 && nextDur >= 90.0;
                if (fpsMismatch || durOutlier || groupOutlier || keyOutlier || classicSandwich) {
                    adIndices.add(i);
                }
            }
        }

        // 规则 4：独立广告域名/路径特征块
        if (domEntry != null && ((double) domEntry.getValue() / totalSegs) >= 0.90) {
            String domHost = domEntry.getKey().host;
            for (int i = 0; i < blockCount; i++) {
                if (adIndices.contains(i)) continue;
                List<Segment> block = blocks.get(i);
                double bDur = blockDurs[i];
                if (bDur < 4.0 || bDur > MAX_AD_SECONDS_PER_BLOCK || block.isEmpty() || block.size() > 15) continue;
                boolean diffHost = true;
                boolean adPath = true;
                for (Segment seg : block) {
                    if (urlGroup(seg.uri).host.equals(domHost)) diffHost = false;
                    String path = "";
                    try {
                        path = URI.create(seg.uri).getPath();
                        if (path == null) path = "";
                    } catch (Exception ignored) {
                    }
                    if (!AD_PATH.matcher(path).find()) adPath = false;
                }
                if (diffHost || adPath) {
                    adIndices.add(i);
                }
            }
        }

        // 规则 5：高频周期性伪造断点节拍异常
        if (blockCount >= 20) {
            int nInt = blockCount - 1;
            int[] interiorSizes = new int[nInt];
            Map<Integer, Integer> sizeCounts = new HashMap<>();
            for (int i = 0; i < nInt; i++) {
                int sz = blocks.get(i).size();
                interiorSizes[i] = sz;
                sizeCounts.put(sz, sizeCounts.getOrDefault(sz, 0) + 1);
            }
            int modeK = 0, modeCount = 0;
            for (Map.Entry<Integer, Integer> e : sizeCounts.entrySet()) {
                if (e.getValue() > modeCount) {
                    modeK = e.getKey();
                    modeCount = e.getValue();
                }
            }

            // 5a：k 倍数节拍线路（如大陆专用 k=5），仅移除连续短块末尾和为 k 的相邻广告对
            if (modeK >= 3 && modeK <= 12 && ((double) modeCount / nInt) >= 0.50) {
                int multCount = 0;
                for (int sz : interiorSizes) {
                    if (sz % modeK == 0) multCount++;
                }
                if (((double) multCount / nInt) >= 0.85) {
                    List<int[]> candPairs = new ArrayList<>();
                    int i = 0;
                    while (i < nInt) {
                        if (interiorSizes[i] < modeK) {
                            int j = i;
                            while (j < nInt && interiorSizes[j] < modeK) j++;
                            if (j - i >= 2 && (j == nInt || interiorSizes[j] % modeK == 0)) {
                                int a = j - 2;
                                int b = j - 1;
                                int pairSegs = blocks.get(a).size() + blocks.get(b).size();
                                double pairDur = blockDurs[a] + blockDurs[b];
                                if (pairSegs == modeK && pairDur >= 8.0 && pairDur <= 45.0) {
                                    candPairs.add(new int[]{a, b});
                                }
                            }
                            i = j;
                        } else {
                            i++;
                        }
                    }
                    if (!candPairs.isEmpty() && candPairs.size() <= 8) {
                        for (int[] p : candPairs) {
                            adIndices.add(p[0]);
                            adIndices.add(p[1]);
                        }
                    }
                }
            }

            // 5b：严格固定 k 节拍线路（如秒播 k=3，88%+ 正片块片数完全一致）
            if (modeK >= 2 && modeK <= 8 && ((double) modeCount / nInt) >= 0.88) {
                int nearMed = 0;
                for (int idx = 0; idx < nInt; idx++) {
                    double avg = blockDurs[idx] / blocks.get(idx).size();
                    if (avg >= medSegDur * 0.75 && avg <= medSegDur * 1.35) nearMed++;
                }
                if (((double) nearMed / nInt) >= 0.80) {
                    for (int i = 1; i < nInt; i++) {
                        if (adIndices.contains(i)) continue;
                        List<Segment> block = blocks.get(i);
                        double bDur = blockDurs[i];
                        if (block.size() == modeK || bDur < 4.0 || bDur > 45.0 || block.size() > 16) continue;
                        double avgDur = bDur / block.size();
                        if (avgDur <= medSegDur * 0.62 || avgDur >= medSegDur * 1.65) {
                            adIndices.add(i);
                        }
                    }
                }
            }
        }

        // 全局安全上限
        double removedDur = 0.0;
        for (int idx : adIndices) removedDur += blockDurs[idx];
        if (removedDur > Math.min(MAX_REMOVED_TOTAL_SECONDS, totalDur * MAX_REMOVED_RATIO)) {
            return Collections.emptySet();
        }
        return adIndices;
    }

    static PreparedStream prepareCleanStream(URI url, boolean skipAds) {
        if (!skipAds || url == null) {
            return new PreparedStream(url, url, null, false);
        }
        String scheme = url.getScheme() != null ? url.getScheme().toLowerCase(Locale.ROOT) : "";
        String pathLower = url.getPath() != null ? url.getPath().toLowerCase(Locale.ROOT) : "";
        String queryLower = url.getQuery() != null ? url.getQuery().toLowerCase(Locale.ROOT) : "";
        if ((!"http".equals(scheme) && !"https".equals(scheme))
                || (!pathLower.contains(".m3u8") && !queryLower.contains("m3u8"))) {
            return new PreparedStream(url, url, null, false);
        }
        try {
            FetchedText top = fetchPlaylistText(url);
            if (!stripBOM(top.text).startsWith("#EXTM3U")) {
                return new PreparedStream(url, url, null, false);
            }
            MasterResult master = parseMasterVariants(top.text, top.finalURL);
            if (master.hasSeparateAudio) {
                return new PreparedStream(top.finalURL, url, null, true);
            }
            String mediaText;
            URI mediaURL;
            if (!master.variants.isEmpty()) {
                FetchedText best = fetchPlaylistText(master.variants.get(0).url);
                if (!stripBOM(best.text).startsWith("#EXTM3U")) {
                    return new PreparedStream(top.finalURL, url, null, false);
                }
                mediaText = best.text;
                mediaURL = best.finalURL;
            } else {
                mediaText = top.text;
                mediaURL = top.finalURL;
            }

            AdFilterResult filtered = filterM3U8(mediaText, mediaURL);
            if (filtered.removedBlocks > 0 && filtered.removedSegments > 0) {
                URI localURI = LocalHlsProxy.shared().register(filtered.playlist);
                if (localURI != null) {
                    return new PreparedStream(localURI, url, filtered, false);
                }
            }
            return new PreparedStream(mediaURL, url, null, false);
        } catch (Exception ignored) {
            return new PreparedStream(url, url, null, false);
        }
    }

    private record FetchedText(String text, URI finalURL) {}

    private static FetchedText fetchPlaylistText(URI uri) throws IOException {
        URI current = uri;
        for (int hops = 0; hops < 4; hops++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current.toString()).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(FETCH_TIMEOUT_MS);
            conn.setReadTimeout(FETCH_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", Catalog.USER_AGENT);
            conn.setRequestProperty("Referer", Catalog.BASE.toString());
            try {
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = conn.getHeaderField("Location");
                    URI next = loc != null ? resolveURI(loc, current) : null;
                    if (next == null) throw new IOException("Bad redirect");
                    current = next;
                    continue;
                }
                if (code != 200) throw new IOException("HTTP " + code);
                try (InputStream in = conn.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    int total = 0;
                    while ((n = in.read(buf)) >= 0) {
                        total += n;
                        if (total > PLAYLIST_BYTE_LIMIT) throw new IOException("Playlist too large");
                        out.write(buf, 0, n);
                    }
                    return new FetchedText(out.toString(StandardCharsets.UTF_8.name()), current);
                }
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("Too many redirects");
    }

    private static List<Integer> signatureOf(List<Segment> block) {
        List<Integer> sig = new ArrayList<>(block.size());
        for (Segment s : block) {
            sig.add((int) Math.round(s.duration * 100.0));
        }
        return sig;
    }

    private static boolean hasByteRange(List<Segment> block) {
        for (Segment s : block) {
            for (String extra : s.extraLines) {
                if (extra.startsWith("#EXT-X-BYTERANGE:")) return true;
            }
        }
        return false;
    }

    private static List<String> distinctPathSignature(List<Segment> block) {
        List<String> paths = new ArrayList<>(block.size());
        Set<String> unique = new HashSet<>();
        for (Segment s : block) {
            String path = "";
            try {
                path = URI.create(s.uri).getPath();
                if (path == null) path = "";
            } catch (Exception ignored) {
            }
            if (path.isEmpty()) return null;
            paths.add(path);
            unique.add(path);
        }
        return unique.size() >= 2 ? paths : null;
    }

    private static boolean isNontrivialSignature(List<Integer> sig, boolean denseBlocks) {
        Set<Integer> distinct = new HashSet<>(sig);
        int nonInt = 0;
        for (int v : sig) {
            int rem = Math.abs(v % 100);
            if (rem > 2 && rem < 98) nonInt++;
        }
        if (denseBlocks) {
            return sig.size() >= 4 && distinct.size() >= 4 && nonInt >= 4;
        }
        if (sig.size() >= 3 && distinct.size() >= 2) return true;
        return sig.size() >= 2 && distinct.size() >= 2 && nonInt >= 2;
    }

    private static double[] dominantFPS(List<Double> durations) {
        double bestFps = 24.0;
        double bestCov = 0.0;
        for (double fps : FPS_GRID) {
            int hits = 0;
            for (double d : durations) {
                if (fitsFPS(d, fps)) hits++;
            }
            double cov = (double) hits / durations.size();
            if (cov > bestCov) {
                bestCov = cov;
                bestFps = fps;
            }
        }
        return new double[]{bestFps, bestCov};
    }

    private static boolean fitsFPS(double duration, double fps) {
        if (duration <= 0) return true;
        double frames = duration * fps;
        return Math.abs(frames - Math.round(frames)) <= FPS_TOLERANCE;
    }

    private static double median(List<Double> values) {
        List<Double> copy = new ArrayList<>(values);
        Collections.sort(copy);
        int n = copy.size();
        if (n % 2 == 1) return copy.get(n / 2);
        return (copy.get(n / 2 - 1) + copy.get(n / 2)) / 2.0;
    }

    private static double sumDurations(List<Segment> segs) {
        double sum = 0.0;
        for (Segment s : segs) sum += s.duration;
        return sum;
    }

    private static UrlGroup urlGroup(String raw) {
        try {
            URI u = URI.create(raw);
            String host = u.getHost() != null ? u.getHost().toLowerCase(Locale.ROOT) : "";
            String path = u.getPath() != null ? u.getPath() : "";
            int slash = path.lastIndexOf('/');
            String dir = slash >= 0 ? path.substring(0, slash) : "";
            return new UrlGroup(host, dir);
        } catch (Exception e) {
            return new UrlGroup("", "");
        }
    }

    private static String resolveAttrURI(String line, URI baseURL) {
        Matcher m = URI_ATTR.matcher(line);
        if (!m.find()) return line;
        URI resolved = resolveURI(m.group(1), baseURL);
        if (resolved == null) return line;
        return line.substring(0, m.start(1)) + resolved + line.substring(m.end(1));
    }

    private static URI resolveURI(String raw, URI baseURL) {
        try {
            return baseURL.resolve(raw.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static String stripBOM(String s) {
        if (s == null) return "";
        return s.startsWith("\uFEFF") ? s.substring(1) : s;
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static boolean equalsNullable(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}
