package app.atp.player.androidtv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 仅绑定 127.0.0.1 的多线程轻量本地干净清单服务（对齐 Apple TV CleanPlaylistServer）：
 * - 并发线程池处理每个连接，彻底消除单线程阻塞；
 * - 支持 GET 与 HEAD 请求；
 * - 强制随机 128-bit ID + 令牌常量时间校验，LRU 上限 6 份，视频切片直连原 CDN 不占本机中继带宽。
 */
final class LocalHlsProxy {
    private static final int MAX_ENTRIES = 6;
    private static final LocalHlsProxy INSTANCE = new LocalHlsProxy();

    private record Entry(String token, byte[] data) {}

    private final SecureRandom random = new SecureRandom();
    private final Map<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private final ExecutorService workers = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "atp-hls-worker");
        t.setDaemon(true);
        return t;
    });
    private ServerSocket serverSocket;
    private int boundPort = 0;

    private LocalHlsProxy() {}

    static LocalHlsProxy shared() {
        return INSTANCE;
    }

    synchronized URI register(String playlist) {
        if (playlist == null || playlist.isEmpty()) return null;
        try {
            ensureStarted();
        } catch (IOException e) {
            return null;
        }
        String id = randomHex(16);
        String token = randomHex(16);
        byte[] data = playlist.getBytes(StandardCharsets.UTF_8);
        entries.put(id, new Entry(token, data));
        while (entries.size() > MAX_ENTRIES) {
            Iterator<String> it = entries.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        return URI.create("http://127.0.0.1:" + boundPort + "/clean/" + id + ".m3u8?token=" + token);
    }

    synchronized void clearAll() {
        entries.clear();
    }

    private synchronized Entry lookup(String id, String token) {
        if (id == null || token == null) return null;
        Entry e = entries.get(id);
        if (e == null) return null;
        byte[] a = e.token().getBytes(StandardCharsets.UTF_8);
        byte[] b = token.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(a, b) ? e : null;
    }

    private void ensureStarted() throws IOException {
        if (serverSocket != null && !serverSocket.isClosed() && boundPort > 0) return;
        ServerSocket ss = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        this.serverSocket = ss;
        this.boundPort = ss.getLocalPort();
        Thread acceptThread = new Thread(() -> acceptLoop(ss), "atp-hls-proxy");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private void acceptLoop(ServerSocket ss) {
        while (!ss.isClosed()) {
            try {
                Socket client = ss.accept();
                workers.execute(() -> handleClient(client));
            } catch (IOException e) {
                if (ss.isClosed()) break;
            }
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(3500);
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
            String requestLine = reader.readLine();
            if (requestLine == null) return;
            // 读完请求头直到空行
            String header;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                // ignore
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeResponse(s.getOutputStream(), "400 Bad Request", "text/plain", new byte[0], false);
                return;
            }
            String method = parts[0];
            String target = parts[1];
            boolean headOnly = "HEAD".equalsIgnoreCase(method);
            if (!"GET".equalsIgnoreCase(method) && !headOnly) {
                writeResponse(s.getOutputStream(), "405 Method Not Allowed", "text/plain", new byte[0], headOnly);
                return;
            }
            String path = target;
            String query = "";
            int qIdx = target.indexOf('?');
            if (qIdx >= 0) {
                path = target.substring(0, qIdx);
                query = target.substring(qIdx + 1);
            }
            if (!path.startsWith("/clean/") || !path.endsWith(".m3u8")) {
                writeResponse(s.getOutputStream(), "404 Not Found", "text/plain", new byte[0], headOnly);
                return;
            }
            String id = path.substring("/clean/".length(), path.length() - ".m3u8".length());
            String token = extractQueryParam(query, "token");
            Entry entry = lookup(id, token);
            if (entry == null) {
                writeResponse(s.getOutputStream(), "404 Not Found", "text/plain", new byte[0], headOnly);
                return;
            }
            writeResponse(s.getOutputStream(), "200 OK", "application/vnd.apple.mpegurl; charset=utf-8",
                    entry.data(), headOnly);
        } catch (Exception ignored) {
        }
    }

    private static String extractQueryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(pair.substring(0, eq))) {
                return pair.substring(eq + 1);
            }
        }
        return "";
    }

    private static void writeResponse(OutputStream out, String status, String contentType,
                                      byte[] body, boolean headOnly) throws IOException {
        String headers = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        if (!headOnly && body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    private String randomHex(int byteCount) {
        byte[] bytes = new byte[byteCount];
        random.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(byteCount * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }
}
