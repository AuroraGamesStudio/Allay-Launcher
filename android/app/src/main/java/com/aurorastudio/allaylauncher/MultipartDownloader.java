package com.aurorastudio.allaylauncher;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 多线程分片下载：对支持 Range 的服务器把大文件切成 N 段并发拉取，最后合并。
 *
 * 国内镜像（BMCLAPI2 / 阿里云）和 Mojang 的 jar 都支持 Range，单连接常常只有
 * 几百 KB/s，分片后能明显跑满带宽。服务器不支持 Range 或文件较小时抛
 * UnsupportedOperationException，调用方回退单连接即可。
 */
public class MultipartDownloader {

    public interface Progress {
        void onBytes(long downloaded, long total);
    }

    private static final int MIN_PART_SIZE = 1024 * 1024;      // 每段至少 1MB
    private static final int MIN_TOTAL_SIZE = 4 * 1024 * 1024; // 小于 4MB 没必要分片
    private static final int CONNECT_TIMEOUT = 8000;
    private static final int READ_TIMEOUT = 60000;

    public static class RangeInfo {
        public final boolean supported;
        public final long total;

        RangeInfo(boolean supported, long total) {
            this.supported = supported;
            this.total = total;
        }
    }

    /** 探测服务器是否支持 Range，并拿文件总大小 */
    public static RangeInfo probe(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT);
            conn.setReadTimeout(READ_TIMEOUT);
            conn.setRequestProperty("User-Agent", "AllayLauncher/1.0");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Range", "bytes=0-0");
            int code = conn.getResponseCode();
            if (code != 206) return new RangeInfo(false, 0);
            String cr = conn.getHeaderField("Content-Range");
            if (cr == null) return new RangeInfo(false, 0);
            int slash = cr.lastIndexOf('/');
            if (slash < 0) return new RangeInfo(false, 0);
            long total = Long.parseLong(cr.substring(slash + 1).trim());
            return new RangeInfo(true, total);
        } catch (Exception e) {
            return new RangeInfo(false, 0);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * 分片下载到 dest。
     *
     * @param expectedSize 期望大小（<=0 表示未知，用探测到的总大小）
     * @param parts        分片数
     * @return 实际下载的总大小
     * @throws UnsupportedOperationException 服务器不支持 Range / 文件太小
     */
    public static long download(String urlStr, File dest, long expectedSize, int parts, Progress progress)
            throws Exception {
        RangeInfo info = probe(urlStr);
        long total = info.total > 0 ? info.total : expectedSize;
        if (!info.supported || total < MIN_TOTAL_SIZE) {
            throw new UnsupportedOperationException("不支持分片下载");
        }
        dest.getParentFile().mkdirs();

        int count = Math.max(1, Math.min(parts, (int) (total / MIN_PART_SIZE)));
        if (count < 2) throw new UnsupportedOperationException("文件太小，无需分片");

        long partSize = total / count;
        List<File> partFiles = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        AtomicLong downloaded = new AtomicLong(0);
        final Exception[] failure = new Exception[1];

        for (int i = 0; i < count; i++) {
            long start = i * partSize;
            long end = (i == count - 1) ? total - 1 : (start + partSize - 1);
            File partFile = new File(dest.getAbsolutePath() + ".part" + i);
            partFiles.add(partFile);
            final long fStart = start;
            final long fEnd = end;
            final File fPart = partFile;
            Thread t = new Thread(() -> {
                try {
                    downloadRange(urlStr, fPart, fStart, fEnd, downloaded, total, progress, failure);
                } catch (Exception e) {
                    synchronized (failure) {
                        if (failure[0] == null) failure[0] = e;
                    }
                }
            }, "multipart-" + i);
            t.setDaemon(true);
            threads.add(t);
            t.start();
        }

        for (Thread t : threads) {
            try {
                t.join();
            } catch (InterruptedException ignored) {
            }
        }

        if (failure[0] != null) {
            for (File f : partFiles) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            throw failure[0];
        }

        // 合并分片
        try (FileOutputStream out = new FileOutputStream(dest)) {
            for (File f : partFiles) {
                try (InputStream in = new java.io.FileInputStream(f)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                }
            }
        } finally {
            for (File f : partFiles) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }

        if (expectedSize > 0 && dest.length() != expectedSize) {
            throw new Exception("分片合并后大小不符: " + dest.length() + " != " + expectedSize);
        }
        return dest.length();
    }

    private static void downloadRange(String urlStr, File partFile, long start, long end,
                                      AtomicLong downloaded, long total, Progress progress,
                                      Exception[] failure) throws Exception {
        HttpURLConnection conn = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                long before = partFile.exists() ? partFile.length() : 0;
                long expected = end - start + 1;
                if (before == expected) return;
                long from = start + before;
                URL url = new URL(urlStr);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(CONNECT_TIMEOUT);
                conn.setReadTimeout(READ_TIMEOUT);
                conn.setRequestProperty("User-Agent", "AllayLauncher/1.0");
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setRequestProperty("Range", "bytes=" + from + "-" + end);
                int code = conn.getResponseCode();
                if (code != 206) throw new Exception("分片请求返回 HTTP " + code);
                try (InputStream in = conn.getInputStream();
                     RandomAccessFile raf = new RandomAccessFile(partFile, "rw")) {
                    raf.seek(before);
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        raf.write(buf, 0, n);
                        long done = downloaded.addAndGet(n);
                        if (progress != null) progress.onBytes(done, total);
                        if (raf.length() >= expected) break;
                    }
                }
                if (partFile.length() < end - start + 1) {
                    throw new Exception("分片不完整: " + partFile.length() + " / " + (end - start + 1));
                }
                return;
            } catch (Exception e) {
                if (attempt == 3) throw e;
                try {
                    Thread.sleep(300L * attempt);
                } catch (InterruptedException ignored) {
                }
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
    }
}
