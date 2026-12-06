package com.aurorastudio.allaylauncher;

import android.content.Context;
import android.webkit.WebView;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

public class DownloadService {

    private static final int DEFAULT_CONCURRENCY = 4;   // 同时下载的文件数
    private static final int CONNECT_TIMEOUT = 30_000;
    private static final int READ_TIMEOUT = 60_000;
    private static final String USER_AGENT = "AllayLauncher/1.0";

    // ── 国内镜像源映射（按域名前缀最长匹配）───────────────────────
    // BMCLAPI2：Mojang API（路径不变）、libraries、maven、assets
    // 阿里云 Maven（mc/）：游戏本体 client.jar / server.jar
    private static final Map<String, String> MIRROR_MAP = new ConcurrentHashMap<>();
    static {
        // Mojang 官方 API（直接替换域名，保留路径）
        MIRROR_MAP.put("https://piston-meta.mojang.com/", "https://bmclapi2.bangbang93.com/");
        MIRROR_MAP.put("https://launchermeta.mojang.com/", "https://bmclapi2.bangbang93.com/");
        MIRROR_MAP.put("https://piston.data.mojang.com/",  "https://bmclapi2.bangbang93.com/");
        // 游戏本体 jar / 资源索引等实际下发地址（官方清单里写的是 piston-data）
        MIRROR_MAP.put("https://piston-data.mojang.com/",  "https://bmclapi2.bangbang93.com/");
        // Minecraft 依赖库（BMCLAPI2 Maven，路径 /maven/）
        MIRROR_MAP.put("https://libraries.minecraft.net/", "https://bmclapi2.bangbang93.com/maven/");
        // Maven 仓库（Fabric / Quilt / Forge / NeoForge → BMCLAPI2 Maven）
        MIRROR_MAP.put("https://maven.fabricmc.net/",        "https://bmclapi2.bangbang93.com/maven/");
        MIRROR_MAP.put("https://maven.quiltmc.org/",         "https://bmclapi2.bangbang93.com/maven/");
        MIRROR_MAP.put("https://maven.minecraftforge.net/",  "https://bmclapi2.bangbang93.com/maven/");
        MIRROR_MAP.put("https://maven.neoforged.net/",       "https://bmclapi2.bangbang93.com/maven/");
        // 资源文件（路径 /assets/{hash前2位}/{hash}）
        MIRROR_MAP.put("https://resources.download.minecraft.net/", "https://bmclapi2.bangbang93.com/assets/");
    }

    public static String resolveMirror(String url) {
        if (url == null) return url;
        String bestPrefix = null;
        for (String prefix : MIRROR_MAP.keySet()) {
            if (url.startsWith(prefix) && (bestPrefix == null || prefix.length() > bestPrefix.length())) {
                bestPrefix = prefix;
            }
        }
        if (bestPrefix != null) {
            return MIRROR_MAP.get(bestPrefix) + url.substring(bestPrefix.length());
        }
        return url;
    }

    public static void addUserOverride(String prefix, String mirror) {
        MIRROR_MAP.put(prefix, mirror);
    }

    private final Context context;
    private final WebView webView;
    private final ConcurrentHashMap<String, DownloadTask> tasks = new ConcurrentHashMap<>();
    private final ExecutorService executor;
    private final Semaphore semaphore;
    private int maxConcurrency = DEFAULT_CONCURRENCY;

    public DownloadService(Context context, WebView webView) {
        this.context = context;
        this.webView = webView;
        this.executor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "download-worker");
            t.setDaemon(true);
            return t;
        });
        this.semaphore = new Semaphore(maxConcurrency);
    }

    public void setMaxConcurrency(int n) {
        this.maxConcurrency = Math.max(1, Math.min(8, n));
        semaphore.drainPermits();
        semaphore.tryAcquire(this.maxConcurrency);
    }

    public int getMaxConcurrency() { return maxConcurrency; }

    // ── 公共 API ──────────────────────────────────────────────────

    public JsonObject download(String urlStr, String dest, String sha1, long size) {
        String resolvedUrl = resolveMirror(urlStr);
        String taskId = "task_" + System.currentTimeMillis() + "_" + (int)(Math.random() * 100000);
        DownloadTask task = new DownloadTask(taskId, resolvedUrl, urlStr, dest, sha1, size);
        tasks.put(taskId, task);
        executor.execute(() -> runDownload(task));
        JsonObject result = new JsonObject();
        result.addProperty("taskId", taskId);
        result.addProperty("success", true);
        result.addProperty("mirrorUrl", resolvedUrl.equals(urlStr) ? null : resolvedUrl);
        return result;
    }

    public boolean pauseDownload(String taskId) {
        DownloadTask t = tasks.get(taskId);
        if (t == null || !"downloading".equals(t.status)) return false;
        synchronized (t) { t.paused = true; t.notifyAll(); }
        notifyProgress(t);
        return true;
    }

    public boolean resumeDownload(String taskId) {
        DownloadTask t = tasks.get(taskId);
        if (t == null || !"paused".equals(t.status)) return false;
        synchronized (t) { t.paused = false; t.notifyAll(); }
        executor.execute(() -> runDownload(t));
        return true;
    }

    public boolean cancelDownload(String taskId) {
        DownloadTask t = tasks.get(taskId);
        if (t == null) return false;
        synchronized (t) { t.cancelled = true; t.paused = false; t.notifyAll(); }
        File f = new File(t.dest);
        if (f.exists()) f.delete();
        t.status = "cancelled";
        notifyProgress(t);
        tasks.remove(taskId);
        return true;
    }

    public boolean retryDownload(String taskId) {
        DownloadTask t = tasks.get(taskId);
        if (t == null || (!"failed".equals(t.status) && !"cancelled".equals(t.status))) return false;
        t.downloaded = 0;
        t.error = null;
        t.status = "pending";
        executor.execute(() -> runDownload(t));
        return true;
    }

    public JsonArray getTasks() {
        JsonArray arr = new JsonArray();
        for (DownloadTask t : tasks.values()) {
            arr.add(toJson(t));
        }
        return arr;
    }

    public int clearFinishedTasks() {
        int removed = 0;
        for (java.util.Iterator<Map.Entry<String, DownloadTask>> it = tasks.entrySet().iterator(); it.hasNext(); ) {
            DownloadTask t = it.next().getValue();
            if ("completed".equals(t.status) || "failed".equals(t.status) || "cancelled".equals(t.status)) {
                it.remove();
                removed++;
            }
        }
        return removed;
    }

    // ── 下载执行（支持断点续传 + 暂停）───────────────────────────

    private void runDownload(DownloadTask task) {
        try { semaphore.acquire(); } catch (InterruptedException ignored) { return; }
        try {
            synchronized (task) {
                if (task.cancelled) return;
                task.status = "downloading";
            }
            notifyProgress(task);

            File destFile = new File(task.dest);
            destFile.getParentFile().mkdirs();

            long resumeFrom = destFile.exists() ? destFile.length() : 0;
            boolean supportsResume = resumeFrom > 0;
            HttpURLConnection conn = openConnection(task.resolvedUrl, supportsResume ? resumeFrom : -1);
            try {
                int code = conn.getResponseCode();
                if (code == 416 && resumeFrom > 0) {
                    // 断点已覆盖整个文件：上次其实已下载完（可能只差收尾）
                    if (task.total > 0 && resumeFrom >= task.total) {
                        task.downloaded = task.total;
                        task.status = "completed";
                        return;
                    }
                    // 残缺的断点无法续传，从头开始
                    destFile.delete();
                    conn.disconnect();
                    resumeFrom = 0;
                    supportsResume = false;
                    conn = openConnection(task.resolvedUrl, -1);
                    code = conn.getResponseCode();
                } else if (code == 200 && resumeFrom > 0) {
                    // 服务器不支持 Range：丢弃断点，从头覆盖下载
                    conn.disconnect();
                    resumeFrom = 0;
                    supportsResume = false;
                    conn = openConnection(task.resolvedUrl, -1);
                    code = conn.getResponseCode();
                }
                boolean ok = (code == 200 && resumeFrom == 0) || (code == 206 && resumeFrom > 0);
                if (!ok) throw new Exception("HTTP " + code);

                long total = task.total > 0 ? task.total : conn.getContentLengthLong();
                if (total <= 0) total = conn.getContentLengthLong();
                task.total = total;

                long bytesToRead = total > 0 ? (total - resumeFrom) : -1;
                long bytesWritten = 0;
                byte[] buf = new byte[65536];

                try (BufferedInputStream in = new BufferedInputStream(conn.getInputStream(), 65536);
                     FileOutputStream out = new FileOutputStream(destFile, resumeFrom > 0)) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        synchronized (task) {
                            if (task.cancelled) { task.status = "cancelled"; return; }
                            if (task.paused) {
                                out.flush();
                                task.status = "paused";
                                notifyProgress(task);
                                while (task.paused && !task.cancelled) {
                                    try { task.wait(200); } catch (InterruptedException ignored) { break; }
                                }
                                if (task.cancelled) { task.status = "cancelled"; return; }
                                // 重新建立连接继续下载
                                conn.disconnect();
                                long newResumeFrom = resumeFrom + bytesWritten;
                                try {
                                    conn = openConnection(task.resolvedUrl, newResumeFrom);
                                    if (conn.getResponseCode() != 206) {
                                        throw new Exception("服务器不支持断点续传，重新开始下载");
                                    }
                                } catch (Exception e) {
                                    task.status = "failed";
                                    task.error = e.getMessage();
                                    return;
                                }
                                in.close();
                                continue;
                            }
                        }
                        out.write(buf, 0, n);
                        task.downloaded = resumeFrom + bytesWritten + n;
                        bytesWritten += n;
                        if (total > 0 && bytesWritten >= total) break;
                    }
                }
                if (!task.cancelled) {
                    if (task.total > 0 && destFile.length() < task.total) {
                        // 连接提前断开：保留已下载部分，下次重试自动续传
                        task.status = "failed";
                        task.error = "下载不完整，已保留进度，可重试续传";
                    } else {
                        task.status = "completed";
                        task.downloaded = task.total;
                    }
                }
            } finally {
                conn.disconnect();
            }
        } catch (Exception e) {
            if (!task.cancelled) {
                task.status = "failed";
                task.error = e.getMessage();
            }
        } finally {
            semaphore.release();
        }
        notifyProgress(task);
    }

    private static HttpURLConnection openConnection(String urlStr, long resumeFrom) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT);
        conn.setReadTimeout(READ_TIMEOUT);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept-Encoding", "identity"); // 禁用压缩以支持断点续传
        if (resumeFrom > 0) {
            conn.setRequestProperty("Range", "bytes=" + resumeFrom + "-");
            conn.setInstanceFollowRedirects(false);
        }
        return conn;
    }

    // ── 进度回调 ──────────────────────────────────────────────────

    private void notifyProgress(DownloadTask task) {
        try {
            webView.post(() -> {
                try {
                    String js = "window.__bridgeEmit && window.__bridgeEmit('downloads:progress', "
                            + toJson(task).toString() + ")";
                    webView.evaluateJavascript(js, null);
                } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }

    private JsonObject toJson(DownloadTask t) {
        JsonObject o = new JsonObject();
        o.addProperty("id", t.id);
        o.addProperty("status", t.status);
        o.addProperty("url", t.originalUrl);
        o.addProperty("mirrorUrl", t.resolvedUrl.equals(t.originalUrl) ? null : t.resolvedUrl);
        o.addProperty("dest", t.dest);
        o.addProperty("downloaded", t.downloaded);
        o.addProperty("total", t.total);
        o.addProperty("progress", t.total > 0 ? (int)(t.downloaded * 100 / t.total) : 0);
        o.addProperty("percent", t.total > 0 ? (int)(t.downloaded * 100 / t.total) : 0);
        o.addProperty("speed", t.speed);
        o.addProperty("error", t.error);
        o.addProperty("controllable", true);
        return o;
    }

    // ── 任务模型 ──────────────────────────────────────────────────

    static class DownloadTask {
        final String id, resolvedUrl, originalUrl, dest, sha1;
        long total = 0, downloaded = 0, speed = 0;
        volatile String status = "pending";
        volatile boolean cancelled = false, paused = false;
        String error;
        long lastBytes = 0, lastTime = 0;

        DownloadTask(String id, String resolvedUrl, String originalUrl, String dest, String sha1, long total) {
            this.id = id;
            this.resolvedUrl = resolvedUrl;
            this.originalUrl = originalUrl;
            this.dest = dest;
            this.sha1 = sha1;
            this.total = total;
        }
    }
}
