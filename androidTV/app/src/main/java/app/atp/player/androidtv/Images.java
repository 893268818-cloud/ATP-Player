package app.atp.player.androidtv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.TransitionDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import org.aomedia.avif.android.AvifDecoder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * 高性能异步影视图片引擎（对齐 Apple TV TVArtworkLoader）：
 * - 12 线程并发 + 内存 LRU + 磁盘持久化缓存 + 同 URL 并发请求合并，二次进入零等待；
 * - 原生集成 AOMedia libavif（org.aomedia.avif.android），彻底解决 Android 9 电视无法解码 .avif 剧照/海报的问题；
 * - 支持主图失败自动回退备用图（如跨源竖版海报 / TMDB 海报兜底）+ 顶部偏重 0.22 居中裁切。
 */
final class Images {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool;
    private final LruCache<String, Bitmap> cache;
    private final File diskDir;
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<Consumer<Bitmap>>> inFlight = new ConcurrentHashMap<>();

    Images(Context context) {
        this.pool = Executors.newFixedThreadPool(6);
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024L);
        int cacheKb = Math.max(24 * 1024, Math.min(64 * 1024, maxKb / 5));
        this.cache = new LruCache<>(cacheKb) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
        File dir = null;
        if (context != null && context.getCacheDir() != null) {
            dir = new File(context.getCacheDir(), "img_cache_v2");
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
        }
        this.diskDir = dir;
        if (this.diskDir != null) {
            pool.execute(this::pruneDiskCacheIfNeeded);
        }
    }

    void loadPoster(ImageView view, String url, Runnable onLoaded) {
        load(view, url, null, 360, 540, false, false, false, onLoaded);
    }

    void loadPosterWithFallback(ImageView view, String url, String fallbackUrl, Runnable onLoaded) {
        load(view, url, fallbackUrl, 360, 540, false, false, false, onLoaded);
    }

    void loadStill(ImageView view, String url, Runnable onLoaded) {
        load(view, url, null, 520, 300, false, false, false, onLoaded);
    }

    void loadStillWithFallback(ImageView view, String url, String fallbackUrl, boolean keepCurrent, Runnable onLoaded) {
        load(view, url, fallbackUrl, 520, 300, false, false, keepCurrent, onLoaded);
    }

    void loadAvatar(ImageView view, String url, Runnable onLoaded) {
        load(view, url, null, 180, 180, false, false, false, onLoaded);
    }

    void loadLogo(ImageView view, String url, Runnable onLoaded) {
        load(view, url, null, 720, 260, false, false, false, onLoaded);
    }

    /** 加载全幅背景图：支持备用图自动回退 + 保留当前图避免升级黑屏 + 顶部偏重居中裁切。 */
    void loadBackdrop(ImageView view, String url, boolean crossFade, Runnable onLoaded) {
        loadBackdrop(view, url, null, crossFade, onLoaded);
    }

    void loadBackdrop(ImageView view, String url, String fallbackUrl, boolean crossFade, Runnable onLoaded) {
        load(view, url, fallbackUrl, 1280, 720, true, crossFade, true, onLoaded);
    }

    void load(ImageView view, String url) {
        loadPoster(view, url, null);
    }

    void loadBackdrop(ImageView view, String url) {
        loadBackdrop(view, url, null, true, null);
    }

    private void load(ImageView view, String url, String fallbackUrl, int maxW, int maxH,
                      boolean topWeightedCrop, boolean crossFade, boolean keepCurrent, Runnable onLoaded) {
        String primary = (url != null && !url.isEmpty()) ? url : fallbackUrl;
        if (primary == null || primary.isEmpty()) {
            view.setTag(null);
            if (!keepCurrent) view.setImageDrawable(null);
            return;
        }
        String cacheKey = primary + "@" + maxW + "x" + maxH;
        if (cacheKey.equals(view.getTag()) && view.getDrawable() != null) {
            if (onLoaded != null) onLoaded.run();
            return;
        }
        view.setTag(cacheKey);

        Bitmap cached = cache.get(cacheKey);
        if (cached != null && !cached.isRecycled()) {
            applyBitmap(view, cached, topWeightedCrop, crossFade, true);
            if (onLoaded != null) onLoaded.run();
            return;
        }
        if (!keepCurrent && !crossFade) {
            view.setImageDrawable(null);
        }

        String secondary = (fallbackUrl != null && !fallbackUrl.isEmpty() && !fallbackUrl.equals(primary))
                ? fallbackUrl : null;

        fetchOrJoin(primary, maxW, maxH, bmp -> {
            if (bmp != null) {
                deliverBitmap(view, cacheKey, bmp, topWeightedCrop, crossFade, onLoaded);
            } else if (secondary != null) {
                fetchOrJoin(secondary, maxW, maxH, fbBmp -> {
                    if (fbBmp != null) {
                        deliverBitmap(view, cacheKey, fbBmp, topWeightedCrop, crossFade, onLoaded);
                    }
                });
            }
        });
    }

    private void deliverBitmap(ImageView view, String expectedTag, Bitmap bmp,
                               boolean topWeightedCrop, boolean crossFade, Runnable onLoaded) {
        main.post(() -> {
            if (!expectedTag.equals(view.getTag())) return;
            applyBitmap(view, bmp, topWeightedCrop, crossFade, false);
            if (onLoaded != null) onLoaded.run();
        });
    }

    private void fetchOrJoin(String rawUrl, int maxW, int maxH, Consumer<Bitmap> consumer) {
        String key = rawUrl + "@" + maxW + "x" + maxH;
        Bitmap hit = cache.get(key);
        if (hit != null && !hit.isRecycled()) {
            consumer.accept(hit);
            return;
        }
        CopyOnWriteArrayList<Consumer<Bitmap>> waiters = new CopyOnWriteArrayList<>();
        waiters.add(consumer);
        CopyOnWriteArrayList<Consumer<Bitmap>> existing = inFlight.putIfAbsent(key, waiters);
        if (existing != null) {
            existing.add(consumer);
            return;
        }
        pool.execute(() -> {
            Bitmap result = null;
            try {
                result = loadFromDiskOrNetwork(rawUrl, maxW, maxH);
                if (result != null) {
                    cache.put(key, result);
                }
            } finally {
                CopyOnWriteArrayList<Consumer<Bitmap>> list = inFlight.remove(key);
                if (list != null) {
                    for (Consumer<Bitmap> cb : list) {
                        cb.accept(result);
                    }
                }
            }
        });
    }

    private Bitmap loadFromDiskOrNetwork(String rawUrl, int maxW, int maxH) {
        File diskFile = diskFileFor(rawUrl);
        if (diskFile != null && diskFile.isFile() && diskFile.length() > 16) {
            byte[] cachedBytes = readFileBytes(diskFile);
            if (cachedBytes != null) {
                Bitmap bmp = decodeBytes(cachedBytes, maxW, maxH);
                if (bmp != null) return bmp;
                //noinspection ResultOfMethodCallIgnored
                diskFile.delete();
            }
        }
        byte[] downloaded = downloadBytes(rawUrl);
        if (downloaded == null) {
            // TMDB 主图床偶发抖动时自动回退官方次级图床 media.themoviedb.org，再做常规重试
            if (rawUrl.startsWith("https://image.tmdb.org/t/p/")) {
                downloaded = downloadBytes("https://media.themoviedb.org/t/p/"
                        + rawUrl.substring("https://image.tmdb.org/t/p/".length()));
            }
            if (downloaded == null) {
                downloaded = downloadBytes(rawUrl);
            }
        }
        if (downloaded == null) return null;
        Bitmap bmp = decodeBytes(downloaded, maxW, maxH);
        if (bmp != null && diskFile != null) {
            writeFileBytesAtomic(diskFile, downloaded);
        }
        return bmp;
    }

    private void applyBitmap(ImageView view, Bitmap bmp, boolean topWeightedCrop, boolean crossFade, boolean immediate) {
        if (topWeightedCrop) {
            view.setScaleType(ImageView.ScaleType.MATRIX);
            applyTopWeightedMatrix(view, bmp);
            view.post(() -> applyTopWeightedMatrix(view, bmp));
            Object prevListener = view.getTag(0x7f090001);
            if (prevListener instanceof android.view.View.OnLayoutChangeListener oldL) {
                view.removeOnLayoutChangeListener(oldL);
            }
            android.view.View.OnLayoutChangeListener listener = (v, l, t, r, b, ol, ot, or, ob) -> {
                if ((r - l) > 0 && (b - t) > 0) {
                    applyTopWeightedMatrix(view, bmp);
                }
            };
            view.setTag(0x7f090001, listener);
            view.addOnLayoutChangeListener(listener);
        }
        if (crossFade) {
            Drawable current = view.getDrawable();
            BitmapDrawable next = new BitmapDrawable(view.getResources(), bmp);
            if (current != null) {
                Drawable base = current instanceof TransitionDrawable td
                        ? td.getDrawable(td.getNumberOfLayers() - 1)
                        : current;
                TransitionDrawable transition = new TransitionDrawable(new Drawable[]{base, next});
                transition.setCrossFadeEnabled(true);
                view.setImageDrawable(transition);
                transition.startTransition(240);
                return;
            }
        }
        view.animate().cancel();
        if (immediate) {
            view.setAlpha(1f);
            view.setImageBitmap(bmp);
        } else {
            view.setAlpha(0.35f);
            view.setImageBitmap(bmp);
            view.animate().alpha(1f).setDuration(150).start();
        }
    }

    private static void applyTopWeightedMatrix(ImageView view, Bitmap bmp) {
        int vw = view.getWidth();
        int vh = view.getHeight();
        int bw = bmp.getWidth();
        int bh = bmp.getHeight();
        if (vw <= 0 || vh <= 0 || bw <= 0 || bh <= 0) return;

        float scale = Math.max((float) vw / bw, (float) vh / bh);
        float dx = (vw - bw * scale) * 0.5f;
        float dy = (vh - bh * scale) * 0.22f;
        Matrix matrix = new Matrix();
        matrix.setScale(scale, scale);
        matrix.postTranslate(dx, dy);
        view.setImageMatrix(matrix);
    }

    private static byte[] downloadBytes(String rawUrl) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(rawUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(7000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", Catalog.USER_AGENT);
            if (rawUrl.contains("jzxjlj.com") || rawUrl.contains("kkys")) {
                conn.setRequestProperty("Referer", Catalog.BASE.toString());
            }
            if (conn.getResponseCode() != 200) return null;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = in.read(buf)) >= 0) {
                    total += n;
                    if (total > 8 * 1024 * 1024) return null;
                    out.write(buf, 0, n);
                }
                return out.size() > 16 ? out.toByteArray() : null;
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static Bitmap decodeBytes(byte[] bytes, int maxW, int maxH) {
        if (bytes == null || bytes.length < 12) return null;
        // 1) AVIF 魔数快速识别：直接走原生 libavif 解码（完美支持 Android 9 / API 28）
        if (looksLikeAvif(bytes)) {
            Bitmap avif = decodeWithLibAvif(bytes, maxW, maxH);
            if (avif != null) return avif;
        }
        // 2) 标准 JPEG / PNG / WebP
        Bitmap bmp = decodeWithBitmapFactory(bytes, maxW, maxH);
        if (bmp != null) return bmp;
        // 3) Android 9+ ImageDecoder 兜底（HEIF / 特殊 WebP）
        if (Build.VERSION.SDK_INT >= 28) {
            bmp = decodeWithImageDecoder(bytes, maxW, maxH);
            if (bmp != null) return bmp;
        }
        // 4) 兜底再尝试一次 libavif（防止无标准 ftyp 偏移的 AVIF）
        return decodeWithLibAvif(bytes, maxW, maxH);
    }

    private static boolean looksLikeAvif(byte[] bytes) {
        if (bytes.length < 12) return false;
        // ISO BMFF box: bytes[4..7] == "ftyp"
        if (bytes[4] != 'f' || bytes[5] != 't' || bytes[6] != 'y' || bytes[7] != 'p') {
            return false;
        }
        int limit = Math.min(bytes.length - 4, 36);
        for (int i = 8; i <= limit; i++) {
            if (bytes[i] == 'a' && bytes[i + 1] == 'v' && bytes[i + 2] == 'i'
                    && (bytes[i + 3] == 'f' || bytes[i + 3] == 's')) {
                return true;
            }
        }
        return false;
    }

    private static Bitmap decodeWithLibAvif(byte[] bytes, int maxW, int maxH) {
        try {
            ByteBuffer direct = ByteBuffer.allocateDirect(bytes.length);
            direct.put(bytes);
            direct.rewind();
            if (!AvifDecoder.isAvifImage(direct)) return null;
            AvifDecoder.Info info = new AvifDecoder.Info();
            if (!AvifDecoder.getInfo(direct, bytes.length, info) || info.width <= 0 || info.height <= 0) {
                return null;
            }
            if (info.width > 4096 || info.height > 4096) return null;
            Bitmap full = Bitmap.createBitmap(info.width, info.height, Bitmap.Config.ARGB_8888);
            if (!AvifDecoder.decode(direct, bytes.length, full)) {
                full.recycle();
                return null;
            }
            return downsampleIfNeeded(full, maxW, maxH);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap downsampleIfNeeded(Bitmap bmp, int maxW, int maxH) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= maxW && h <= maxH) return bmp;
        float ratio = Math.min((float) maxW / Math.max(1, w), (float) maxH / Math.max(1, h));
        int tw = Math.max(1, Math.round(w * ratio));
        int th = Math.max(1, Math.round(h * ratio));
        Bitmap scaled = Bitmap.createScaledBitmap(bmp, tw, th, true);
        if (scaled != bmp) bmp.recycle();
        return scaled;
    }

    private static Bitmap decodeWithBitmapFactory(byte[] bytes, int maxW, int maxH) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= maxW && bounds.outHeight / (sample * 2) >= maxH) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    }

    private static Bitmap decodeWithImageDecoder(byte[] bytes, int maxW, int maxH) {
        if (Build.VERSION.SDK_INT < 28) return null;
        try {
            ImageDecoder.Source source = ImageDecoder.createSource(ByteBuffer.wrap(bytes));
            return ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
                int w = info.getSize().getWidth();
                int h = info.getSize().getHeight();
                if (w > maxW || h > maxH) {
                    float scale = Math.min((float) maxW / Math.max(1, w), (float) maxH / Math.max(1, h));
                    decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
                }
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        } catch (Exception ignored) {
            return null;
        }
    }

    private File diskFileFor(String rawUrl) {
        if (diskDir == null || rawUrl == null || rawUrl.isEmpty()) return null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(rawUrl.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                sb.append(String.format("%02x", dig[i] & 0xFF));
            }
            return new File(diskDir, sb.toString());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static byte[] readFileBytes(File file) {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(file.length(), 256 * 1024));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void writeFileBytesAtomic(File target, byte[] data) {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(data);
        } catch (Exception ignored) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(target)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private void pruneDiskCacheIfNeeded() {
        if (diskDir == null) return;
        File[] files = diskDir.listFiles();
        if (files == null || files.length <= 500) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        int toDelete = files.length - 360;
        for (int i = 0; i < toDelete; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    void close() {
        pool.shutdownNow();
        cache.evictAll();
    }
}
