package com.aurorastudio.allaylauncher;

import android.util.Log;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 版本安装器：解析版本 JSON（含 inheritsFrom 继承链合并），下载客户端 jar、
 * 依赖库（含 natives 解压）、资源文件、日志配置。
 *
 * 兼容 Android：不使用 ProcessBuilder，所有下载在后台线程完成。
 */
public class VersionInstaller {

    private static final String TAG = "VersionInstaller";
    private static final int MAX_CONCURRENCY = 6; // 同时下载的文件数（大文件另有分片并发）

    public interface InstallProgress {
        void onProgress(int stage, int stageIndex, int percent, String message);
    }

    /**
     * 合并版本 JSON（含 inheritsFrom 链）。
     */
    public static JsonObject resolveVersionJson(String versionId, VersionService versionService) throws Exception {
        File versionJson = new File(Paths.getVersionDir(versionService.getContext(), versionId), versionId + ".json");
        if (!versionJson.exists()) {
            // 版本 JSON 尚未落盘时，先向 BMCLAPI 拉取并写入本地，避免直接报“版本文件不存在”
            JsonObject fetched = versionService.getDetail(versionId);
            if (!versionJson.exists() || fetched == null || fetched.isEmpty()) {
                throw new Exception("版本文件不存在: " + versionId);
            }
        }

        String jsonStr = readAll(versionJson);
        JsonObject current = JsonParser.parseString(jsonStr).getAsJsonObject();

        if (!current.has("inheritsFrom")) return current;

        String parentId = current.get("inheritsFrom").getAsString();
        JsonObject parent = resolveVersionJson(parentId, versionService);

        // 合并：libraries 叠加，其余以子版本为准
        List<JsonObject> mergedLibs = mergeLibraries(parent, current);

        JsonObject merged = new JsonObject();
        merged.add("id", current.get("id"));
        merged.add("arguments", mergeArguments(parent, current));
        merged.add("assetIndex", current.has("assetIndex") ? current.get("assetIndex") : parent.get("assetIndex"));
        merged.add("assets", current.has("assets") ? current.get("assets") : parent.get("assets"));
        merged.add("downloads", mergeDownloads(parent, current));
        merged.add("libraries", mergeLibraryElements(mergedLibs));
        merged.add("mainClass", current.has("mainClass") ? current.get("mainClass") : parent.get("mainClass"));
        merged.add("javaVersion", current.has("javaVersion") ? current.get("javaVersion") : parent.get("javaVersion"));
        merged.add("type", current.has("type") ? current.get("type") : parent.get("type"));
        merged.add("releaseTime", current.has("releaseTime") ? current.get("releaseTime") : parent.get("releaseTime"));
        merged.add("time", current.has("time") ? current.get("time") : parent.get("time"));
        merged.add("logging", current.has("logging") ? current.get("logging") : parent.get("logging"));
        merged.add("inheritsFrom", current.has("inheritsFrom") ? current.get("inheritsFrom") : parent.get("inheritsFrom"));

        return merged;
    }

    /**
     * 安装一个版本（完整流程）：
     * 1. 下载/读取版本 JSON 并合并继承链
     * 2. 下载客户端主 jar
     * 3. 下载依赖库
     * 4. 下载资源索引与资源文件
     * 5. 解压 natives
     */
    public static void install(String versionId, VersionService versionService,
                                InstallProgress report, DownloadService downloadService) throws Exception {
        File versionDir = new File(Paths.getVersionDir(versionService.getContext(), versionId));
        versionDir.mkdirs();
        File versionJson = new File(versionDir, versionId + ".json");
        File gameJar = new File(versionDir, versionId + ".jar");

        // 1. 合并版本 JSON
        report.onProgress(0, 0, 2, "准备安装");
        JsonObject version = resolveVersionJson(versionId, versionService);
        try (FileWriter fw = new FileWriter(versionJson)) {
            fw.write(new Gson().toJson(version));
        }

        // 2. 下载客户端 jar
        report.onProgress(0, 0, 5, "下载游戏本体");
        if (version.has("downloads") && version.getAsJsonObject("downloads").has("client")) {
            JsonObject client = version.getAsJsonObject("downloads").getAsJsonObject("client");
            String jarUrl = client.get("url").getAsString();
            String sha1 = client.has("sha1") ? client.get("sha1").getAsString() : null;
            long size = client.has("size") ? client.get("size").getAsLong() : 0;
            downloadFileWithProgress(jarUrl, gameJar.getAbsolutePath(), sha1, size, report, 5, 20, "下载游戏本体");
        }

        // 3. 下载依赖库
        report.onProgress(0, 0, 22, "补全依赖库");
        List<JsonElement> libsRaw = version.has("libraries") ? version.getAsJsonArray("libraries").asList() : new ArrayList<>();
        List<JsonObject> libs = new ArrayList<>();
        for (JsonElement el : libsRaw) {
            if (el.isJsonObject()) libs.add(el.getAsJsonObject());
        }
        List<DownloadItem> libItems = new ArrayList<>();
        List<DownloadItem> nativeItems = new ArrayList<>();

        for (JsonObject lib : libs) {
            if (!rulesAllow(lib)) continue;
            if (lib.has("downloads")) {
                JsonObject downloads = lib.getAsJsonObject("downloads");
                // artifact
                if (downloads.has("artifact")) {
                    JsonObject artifact = downloads.getAsJsonObject("artifact");
                    String path = artifact.has("path") ? artifact.get("path").getAsString() : artifactPathFromName(lib.get("name").getAsString());
                    libItems.add(new DownloadItem(artifact.get("url").getAsString(),
                            pathInLibraries(path, versionService), artifact.has("sha1") ? artifact.get("sha1").getAsString() : null,
                            artifact.has("size") ? artifact.get("size").getAsLong() : 0));
                }
                // classifiers (natives)
                if (downloads.has("classifiers")) {
                    JsonObject classifiers = downloads.getAsJsonObject("classifiers");
                    String key = getClassifierKey(lib);
                    if (classifiers.has(key)) {
                        JsonObject nat = classifiers.getAsJsonObject(key);
                        nativeItems.add(new DownloadItem(nat.get("url").getAsString(),
                                nat.has("path") ? nat.get("path").getAsString() : nat.get("url").getAsString(),
                                nat.has("sha1") ? nat.get("sha1").getAsString() : null,
                                nat.has("size") ? nat.get("size").getAsLong() : 0, lib.has("extract") ? lib.getAsJsonArray("extract") : null));
                    }
                }
            } else if (lib.has("name") && lib.has("url")) {
                String rel = artifactPathFromName(lib.get("name").getAsString());
                String base = lib.get("url").getAsString().replace("$suffix", "");
                // 拼接 base URL + 相对路径，例如 https://maven.fabricmc.net/ + org/ow2/asm/asm/9.8/asm-9.8.jar
                String fullUrl = base.endsWith("/") ? base + rel : base + "/" + rel;
                libItems.add(new DownloadItem(fullUrl,
                        pathInLibraries(rel, versionService), null, 0));
            }
        }

        downloadWithProgress(libItems, downloadService, report, 22, 55, "补全依赖库");

        // 4. 下载资源
        if (version.has("assetIndex") && version.getAsJsonObject("assetIndex").has("url")) {
            report.onProgress(0, 0, 55, "读取资源索引");
            JsonObject assetIndexInfo = version.getAsJsonObject("assetIndex");
            String idxUrl = assetIndexInfo.get("url").getAsString();
            String idxSha1 = assetIndexInfo.has("sha1") ? assetIndexInfo.get("sha1").getAsString() : null;
            long idxSize = assetIndexInfo.has("size") ? assetIndexInfo.get("size").getAsLong() : 0;
            File indexDir = new File(Paths.getAssetsIndexDir(versionService.getContext()));
            indexDir.mkdirs();
            File indexPath = new File(indexDir, assetIndexInfo.get("id").getAsString() + ".json");
            downloadFileWithProgress(idxUrl, indexPath.getAbsolutePath(), idxSha1, idxSize, report, 55, 65, "读取资源索引");

            String indexStr = readAll(indexPath);
            JsonObject indexJson = JsonParser.parseString(indexStr).getAsJsonObject();
            JsonObject objects = indexJson.getAsJsonObject("objects");
            List<DownloadItem> assetItems = new ArrayList<>();
            for (String path : objects.keySet()) {
                JsonObject obj = objects.getAsJsonObject(path);
                String assetHash = obj.has("hash") ? obj.get("hash").getAsString() : path;
                // 资源对象必须放在 objects/<hash 前 2 位>/<hash>：
                // 游戏按索引里的 hash 前缀拼接路径，放在 objects/ 根下会找不到贴图（品红黑棋盘）
                String assetUrl = "https://resources.download.minecraft.net/"
                        + assetHash.substring(0, 2) + "/" + assetHash;
                assetItems.add(new DownloadItem(
                        assetUrl,
                        assetObjectPath(versionService.getContext(), assetHash),
                        assetHash, obj.has("size") ? obj.get("size").getAsLong() : 0));
            }
            downloadWithProgress(assetItems, downloadService, report, 65, 95, "补全资源文件");
        }

        // 5. 解压 natives
        report.onProgress(0, 0, 94, "解压原生库");
        File nativesDir = new File(Paths.getNativesDir(versionService.getContext(), versionId));
        nativesDir.mkdirs();
        for (DownloadItem item : nativeItems) {
            try {
                unzipNatives(item.localPath, nativesDir.getAbsolutePath(), item.excludeList);
            } catch (Exception ignored) {}
        }

        // 6. 创建 mods 目录
        new File(Paths.getModsDir(versionService.getContext(), versionId)).mkdirs();

        report.onProgress(0, 0, 100, "安装完成");
    }

    /**
     * 启动前自检：扫描客户端 jar、依赖库、资源对象，把缺失或大小不符的文件重新下载。
     * 用于修复首次安装被中断，或后续版本需要新资源时遗漏的文件。
     *
     * @return 需要补下载的文件数量
     */
    public static int repairMissing(String versionId, VersionService versionService,
                                    InstallProgress report) throws Exception {
        JsonObject version = resolveVersionJson(versionId, versionService);
        List<DownloadItem> missing = new ArrayList<>();

        // 1. 客户端主 jar
        if (version.has("downloads") && version.getAsJsonObject("downloads").has("client")) {
            JsonObject client = version.getAsJsonObject("downloads").getAsJsonObject("client");
            File jar = new File(Paths.getVersionDir(versionService.getContext(), versionId), versionId + ".jar");
            DownloadItem it = new DownloadItem(client.get("url").getAsString(), jar.getAbsolutePath(),
                    client.has("sha1") ? client.get("sha1").getAsString() : null,
                    client.has("size") ? client.get("size").getAsLong() : 0);
            if (isIncomplete(it)) missing.add(it);
        }

        // 2. 依赖库（只处理 artifact，natives 由安装流程负责解压）
        List<JsonElement> libsRaw = version.has("libraries")
                ? version.getAsJsonArray("libraries").asList() : new ArrayList<>();
        for (JsonElement el : libsRaw) {
            if (!el.isJsonObject()) continue;
            JsonObject lib = el.getAsJsonObject();
            if (!rulesAllow(lib) || !lib.has("downloads")) continue;
            JsonObject downloads = lib.getAsJsonObject("downloads");
            if (!downloads.has("artifact")) continue;
            JsonObject artifact = downloads.getAsJsonObject("artifact");
            String path = artifact.has("path") ? artifact.get("path").getAsString()
                    : artifactPathFromName(lib.get("name").getAsString());
            DownloadItem it = new DownloadItem(artifact.get("url").getAsString(),
                    pathInLibraries(path, versionService),
                    artifact.has("sha1") ? artifact.get("sha1").getAsString() : null,
                    artifact.has("size") ? artifact.get("size").getAsLong() : 0);
            if (isIncomplete(it)) missing.add(it);
        }

        // 3. 资源对象（全景图 / unifont 等缺失会导致主菜单变成品红棋盘）
        if (version.has("assetIndex") && version.getAsJsonObject("assetIndex").has("url")) {
            JsonObject assetIndexInfo = version.getAsJsonObject("assetIndex");
            File indexDir = new File(Paths.getAssetsIndexDir(versionService.getContext()));
            indexDir.mkdirs();
            File indexPath = new File(indexDir, assetIndexInfo.get("id").getAsString() + ".json");
            if (!indexPath.exists() || indexPath.length() == 0) {
                downloadFileWithProgress(assetIndexInfo.get("url").getAsString(), indexPath.getAbsolutePath(),
                        assetIndexInfo.has("sha1") ? assetIndexInfo.get("sha1").getAsString() : null,
                        assetIndexInfo.has("size") ? assetIndexInfo.get("size").getAsLong() : 0,
                        report, 0, 3, "读取资源索引");
            }
            JsonObject indexJson = JsonParser.parseString(readAll(indexPath)).getAsJsonObject();
            JsonObject objects = indexJson.has("objects")
                    ? indexJson.getAsJsonObject("objects") : new JsonObject();
            // 先把历史上错误放在 objects/ 根下的文件挪到 objects/<前2位>/
            migrateFlatObjects(versionService.getContext());
            for (String path : objects.keySet()) {
                JsonObject obj = objects.getAsJsonObject(path);
                String hash = obj.has("hash") ? obj.get("hash").getAsString() : path;
                DownloadItem it = new DownloadItem(
                        "https://resources.download.minecraft.net/" + hash.substring(0, 2) + "/" + hash,
                        assetObjectPath(versionService.getContext(), hash), hash,
                        obj.has("size") ? obj.get("size").getAsLong() : 0);
                if (isIncomplete(it)) missing.add(it);
            }
        }

        if (missing.isEmpty()) {
            Log.i(TAG, "资源自检通过，无缺失文件");
            return 0;
        }
        Log.w(TAG, "资源自检发现 " + missing.size() + " 个缺失文件，开始补下载");
        downloadWithProgress(missing, null, report, 0, 100, "补全缺失文件");
        return missing.size();
    }

    /** 文件缺失、为空或大小不符时视为需要重新下载 */
    private static boolean isIncomplete(DownloadItem item) {
        File f = new File(item.localPath);
        if (!f.exists() || f.length() == 0) return true;
        return item.size > 0 && f.length() != item.size;
    }

    /** 资源对象的规范路径：assets/objects/<hash 前2位>/<hash> */
    private static String assetObjectPath(android.content.Context context, String hash) {
        File base = new File(Paths.getAssetsObjectsDir(context));
        File sub = new File(base, hash.substring(0, 2));
        sub.mkdirs();
        return new File(sub, hash).getAbsolutePath();
    }

    /**
     * 早期版本的下载逻辑把资源对象写到了 assets/objects/ 根目录下，
     * 而游戏只会去 objects/<hash 前2位>/ 里找，导致全部贴图缺失（品红黑棋盘）。
     * 这里把根目录下合法的 40 位 hash 文件搬进对应子目录，避免重新下载几个 GB。
     */
    private static void migrateFlatObjects(android.content.Context context) {
        File base = new File(Paths.getAssetsObjectsDir(context));
        File[] files = base.listFiles();
        if (files == null) return;
        int moved = 0;
        for (File f : files) {
            if (!f.isFile()) continue;
            String name = f.getName();
            if (!name.matches("[0-9a-f]{40}")) continue; // 跳过 .part 等临时文件
            File sub = new File(base, name.substring(0, 2));
            sub.mkdirs();
            File target = new File(sub, name);
            if (target.exists()) {
                f.delete();
            } else if (f.renameTo(target)) {
                moved++;
            }
        }
        if (moved > 0) Log.i(TAG, "已将 " + moved + " 个资源对象迁移到 objects/<前2位>/ 子目录");
    }

    // ─────────── 规则判定 ───────────

    private static boolean rulesAllow(JsonObject lib) {
        if (!lib.has("rules")) return true;
        JsonArray rules = lib.getAsJsonArray("rules");
        boolean allowed = false;
        for (JsonElement ruleEl : rules) {
            JsonObject rule = ruleEl.getAsJsonObject();
            boolean action = !"disallow".equals(rule.get("action") != null ? rule.get("action").getAsString() : "");
            boolean matched = true;

            if (rule.has("os")) {
                JsonObject os = rule.getAsJsonObject("os");
                String osName = os.has("name") ? os.get("name").getAsString() : null;
                // Android 视为 linux
                if (osName != null && !"linux".equalsIgnoreCase(osName) && !"android".equalsIgnoreCase(osName)) matched = false;
                String arch = os.has("arch") ? os.get("arch").getAsString() : null;
                if (arch != null && !arch.contains("arm64") && !arch.contains("aarch64") && !arch.contains("x86_64")) matched = false;
            }
            if (matched) allowed = action;
        }
        return allowed;
    }

    // ─────────── 辅助方法 ───────────

    private static String artifactPathFromName(String name) {
        String[] parts = name.split(":");
        String group = parts[0].replace('.', '/');
        String artifact = parts[1];
        String version = parts[2];
        String classifier = parts.length > 3 ? "-" + parts[3] : "";
        return group + "/" + artifact + "/" + version + "/" + artifact + "-" + version + classifier + ".jar";
    }

    private static String pathInLibraries(String rel, VersionService vs) {
        return new File(Paths.getLibrariesDir(vs.getContext()), rel).getAbsolutePath();
    }

    private static String getClassifierKey(JsonObject lib) {
        // Android arm64: 优先 linux-arm64，其次 natives-linux
        if (lib.has("name")) {
            String name = lib.get("name").getAsString();
            if (name.contains("lwjgl") || name.contains("lwjgl-opencl") || name.contains("lwjgl-opengl")) {
                return "natives-linux-arm64";
            }
            if (name.contains("llvm")) return "natives-linux-arm64";
        }
        return "natives-linux";
    }

    private static JsonObject mergeArguments(JsonObject parent, JsonObject child) {
        JsonObject merged = new JsonObject();
        merged.add("game", mergeList(parent, child, "arguments", "game"));
        merged.add("jvm", mergeList(parent, child, "arguments", "jvm"));
        return merged;
    }

    private static JsonArray mergeList(JsonObject parent, JsonObject child, String parentKey, String childKey) {
        // 简化版：取 child 的全部 + parent 中去重的
        JsonArray result = new JsonArray();
        JsonElement childArg = child.getAsJsonObject("arguments").get(childKey);
        JsonElement parentArg = parent.getAsJsonObject("arguments").get(childKey);
        if (parentArg != null && parentArg.isJsonArray()) {
            for (JsonElement el : parentArg.getAsJsonArray()) result.add(el);
        }
        if (childArg != null && childArg.isJsonArray()) {
            for (JsonElement el : childArg.getAsJsonArray()) result.add(el);
        }
        return result;
    }

    private static List<JsonObject> mergeLibraries(JsonObject parent, JsonObject child) {
        ConcurrentHashMap<String, JsonObject> map = new ConcurrentHashMap<>();
        JsonArray parentLibs = parent.has("libraries") ? parent.getAsJsonArray("libraries") : null;
        JsonArray childLibs = child.has("libraries") ? child.getAsJsonArray("libraries") : null;
        if (parentLibs != null) {
            for (JsonElement el : parentLibs) {
                JsonObject lib = el.getAsJsonObject();
                String key = lib.has("name") ? lib.get("name").getAsString() : lib.toString();
                map.putIfAbsent(key, lib);
            }
        }
        if (childLibs != null) {
            for (JsonElement el : childLibs) {
                JsonObject lib = el.getAsJsonObject();
                String key = lib.has("name") ? lib.get("name").getAsString() : lib.toString();
                map.put(key, lib); // child overrides
            }
        }
        return new ArrayList<>(map.values());
    }

    private static JsonArray mergeLibraryElements(List<JsonObject> libs) {
        JsonArray arr = new JsonArray();
        for (JsonObject lib : libs) arr.add(lib);
        return arr;
    }

    private static JsonObject mergeDownloads(JsonObject parent, JsonObject child) {
        JsonObject merged = new JsonObject();
        if (parent.has("downloads")) merged.add("client", parent.getAsJsonObject("downloads").get("client"));
        if (child.has("downloads")) {
            JsonObject childDl = child.getAsJsonObject("downloads");
            if (childDl.has("client")) merged.add("client", childDl.get("client"));
        }
        return merged;
    }

    private static void unzipNatives(String zipPath, String destDir, JsonArray exclude) throws Exception {
        File zipFile = new File(zipPath);
        if (!zipFile.exists()) return;
        try (ZipInputStream zis = new ZipInputStream(new java.io.FileInputStream(zipFile))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    new File(destDir, entry.getName()).mkdirs();
                } else {
                    // 检查排除列表
                    boolean excluded = false;
                    if (exclude != null) {
                        for (JsonElement el : exclude) {
                            if (entry.getName().startsWith(el.getAsString())) {
                                excluded = true;
                                break;
                            }
                        }
                    }
                    if (!excluded) {
                        File dest = new File(destDir, entry.getName());
                        dest.getParentFile().mkdirs();
                        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(dest)) {
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = zis.read(buf)) != -1) fos.write(buf, 0, n);
                        }
                    }
                }
                zis.closeEntry();
            }
        }
    }

    // ─────────── 下载工具 ───────────

    private static void downloadFileWithProgress(String url, String dest, String sha1, long size,
                                                  InstallProgress report, int startPct, int endPct, String label)
            throws Exception {
        File destFile = new File(dest);
        // 已存在且大小匹配则跳过，避免重装时重复下载 client.jar / 资源索引
        if (destFile.exists() && size > 0 && destFile.length() == size) {
            Log.d(TAG, "已存在，跳过: " + dest);
            report.onProgress(0, 0, endPct, label);
            return;
        }
        List<String> candidates = new ArrayList<>();
        String mirrorUrl = DownloadService.resolveMirror(url);
        if (mirrorUrl != null) candidates.add(mirrorUrl);
        if (url != null && !url.equals(mirrorUrl)) candidates.add(url);

        Exception last = null;
        for (String candidate : candidates) {
            // 大文件优先走多线程分片（客户端 jar / 资源索引），失败再回退单连接
            if (destFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                destFile.delete();
            }
            try {
                MultipartDownloader.download(candidate, destFile, size, 4, (done, totalBytes) -> {
                    if (totalBytes > 0) {
                        int pct = startPct + (int) ((endPct - startPct) * done / totalBytes);
                        report.onProgress(0, 0, Math.min(pct, endPct), label);
                    }
                });
                Log.d(TAG, "分片下载完成: " + dest);
                return;
            } catch (UnsupportedOperationException ignored) {
                /* 服务器不支持 Range，走下面的单连接 */
            } catch (Exception e) {
                Log.w(TAG, "分片下载失败，回退单连接: " + e.getMessage());
            }
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    Log.d(TAG, "下载文件: " + candidate + (attempt > 1 ? " 重试" + attempt : ""));
                    URL u = new URL(candidate);
                    HttpURLConnection conn = (HttpURLConnection) u.openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(60000);
                    conn.setRequestProperty("User-Agent", "AllayLauncher/1.0");
                    long total = size > 0 ? size : conn.getContentLengthLong();
                    destFile.getParentFile().mkdirs();
                    try (java.io.InputStream is = conn.getInputStream();
                         java.io.FileOutputStream fos = new java.io.FileOutputStream(destFile)) {
                        byte[] buf = new byte[16384];
                        int n, totalRead = 0;
                        while ((n = is.read(buf)) != -1) {
                            fos.write(buf, 0, n);
                            totalRead += n;
                            if (total > 0) {
                                int pct = startPct + (int) ((endPct - startPct) * (long) totalRead / total);
                                report.onProgress(0, 0, Math.min(pct, endPct), label);
                            }
                        }
                    }
                    if (size > 0 && destFile.length() != size) {
                        throw new Exception("文件大小不符: " + destFile.length() + " != " + size);
                    }
                    return;
                } catch (Exception e) {
                    last = e;
                    try { if (destFile.exists()) destFile.delete(); } catch (Exception ignored) {}
                    if (attempt < 3) {
                        try { Thread.sleep(300L * attempt); } catch (InterruptedException ignored) {}
                    }
                }
            }
        }
        throw last != null ? last : new Exception("下载失败: " + url);
    }

    private static void downloadWithProgress(List<DownloadItem> items, DownloadService ds,
                                               InstallProgress report, int startPct, int endPct, String label)
            throws Exception {
        int total = items.size();
        if (total == 0) {
            report.onProgress(0, 0, endPct, label);
            return;
        }
        java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger(0);
        List<Thread> threads = new ArrayList<>();
        java.util.concurrent.atomic.AtomicInteger index = new java.util.concurrent.atomic.AtomicInteger(0);
        List<DownloadItem> failedItems = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.atomic.AtomicReference<Exception> lastError = new java.util.concurrent.atomic.AtomicReference<>(null);

        for (int t = 0; t < Math.min(MAX_CONCURRENCY, total); t++) {
            Thread th = new Thread(() -> {
                while (true) {
                    int i = index.getAndIncrement();
                    if (i >= total) break;
                    DownloadItem item = items.get(i);
                    try {
                        downloadOne(item);
                        done.incrementAndGet();
                        final int pct = startPct + (int) ((endPct - startPct) * done.get() / total);
                        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
                        main.post(() -> report.onProgress(0, 0, pct, label + " " + done.get() + "/" + total));
                    } catch (Exception e) {
                        lastError.set(e);
                        failedItems.add(item);
                        Log.e(TAG, "下载失败 url=" + item.url + " local=" + item.localPath
                                + " msg=" + e.getMessage());
                    }
                }
            });
            th.start();
            threads.add(th);
        }
        for (Thread th : threads) {
            try { th.join(); } catch (InterruptedException ignored) {}
        }

        // 第二轮：对失败项逐一补漏（镜像与源站交替，慢速单线程，避免再次被 reset）
        if (!failedItems.isEmpty()) {
            Log.w(TAG, "首轮失败 " + failedItems.size() + " 个文件，开始补漏");
            report.onProgress(0, 0, Math.min(endPct - 1, startPct + (endPct - startPct) * done.get() / total),
                    label + " 补漏 " + failedItems.size() + " 个文件");
            List<DownloadItem> stillFailed = new ArrayList<>();
            for (DownloadItem item : failedItems) {
                try {
                    downloadOne(item);
                    done.incrementAndGet();
                } catch (Exception e) {
                    stillFailed.add(item);
                    Log.e(TAG, "补漏仍失败 url=" + item.url + " msg=" + e.getMessage());
                }
            }
            if (!stillFailed.isEmpty()) {
                Exception le = lastError.get();
                String detail = le == null ? "未知错误"
                        : le.getClass().getSimpleName() + ": " + le.getMessage();
                throw new Exception("部分文件下载失败(" + stillFailed.size() + "/" + total + ") " + detail);
            }
        }
        report.onProgress(0, 0, endPct, label + " 完成");
    }

    /**
     * 下载单个文件：
     * 1. 已存在且大小匹配则跳过（支持断点续传）
     * 2. 镜像地址失败自动重试，再回退原始地址，应对 Connection reset
     */
    private static void downloadOne(DownloadItem item) throws Exception {
        File dest = new File(item.localPath);
        if (dest.exists()) {
            if (item.size <= 0 || dest.length() == item.size) return; // 已完整下载，跳过
            dest.delete();
        }
        dest.getParentFile().mkdirs();

        List<String> urls = new ArrayList<>();
        String mirror = DownloadService.resolveMirror(item.url);
        // 一律镜像优先：国内直连 resources.download.minecraft.net 极慢（单个文件常超时 10s+），
        // 镜像失败再回退源站。
        if (mirror != null && !mirror.equals(item.url)) urls.add(mirror);
        if (item.url != null && !item.url.equals(mirror)) urls.add(item.url);

        Exception last = null;
        for (String urlStr : urls) {
            // 大文件（jar / 大资源）优先分片并发，提速明显
            if (item.size >= 4 * 1024 * 1024) {
                try {
                    MultipartDownloader.download(urlStr, dest, item.size, 4, null);
                    return;
                } catch (UnsupportedOperationException ignored) {
                    /* 不支持 Range，走单连接 */
                } catch (Exception e) {
                    Log.w(TAG, "分片下载失败，回退单连接: " + e.getMessage());
                }
            }
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    URL u = new URL(urlStr);
                    HttpURLConnection conn = (HttpURLConnection) u.openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(60000);
                    conn.setRequestProperty("User-Agent", "AllayLauncher/1.0");
                    conn.setRequestProperty("Accept-Encoding", "identity");
                    try (InputStream is = conn.getInputStream();
                         java.io.FileOutputStream fos = new java.io.FileOutputStream(dest)) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = is.read(buf)) != -1) fos.write(buf, 0, n);
                    }
                    if (item.size > 0 && dest.length() != item.size) {
                        throw new Exception("文件大小不符: " + dest.length() + " != " + item.size);
                    }
                    return;
                } catch (Exception e) {
                    last = e;
                    try { if (dest.exists()) dest.delete(); } catch (Exception ignored) {}
                    if (attempt < 3) {
                        try { Thread.sleep(300L * attempt); } catch (InterruptedException ignored) {}
                    }
                }
            }
        }
        throw last != null ? last : new Exception("下载失败");
    }

    private static String readAll(File f) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }

    // ─────────── 数据类 ───────────

    static class DownloadItem {
        String url, localPath, sha1;
        long size;
        JsonArray excludeList;

        DownloadItem(String url, String localPath, String sha1, long size) {
            this(url, localPath, sha1, size, null);
        }

        DownloadItem(String url, String localPath, String sha1, long size, JsonArray excludeList) {
            this.url = url;
            this.localPath = localPath;
            this.sha1 = sha1;
            this.size = size;
            this.excludeList = excludeList;
        }
    }
}
