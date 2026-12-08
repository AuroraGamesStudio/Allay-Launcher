package com.aurorastudio.allaylauncher;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 系统文件选择器（SAF，ACTION_OPEN_DOCUMENT）。
 *
 * 作用：让安卓端也能选投影文件。选中的 content:// URI 会被复制到应用缓存目录，
 * 再返回真实文件路径——这样后续解析（readFileBase64）和 PC 端走同一套逻辑。
 *
 * JsBridge 的调用线程是后台线程，这里用 CountDownLatch 阻塞等结果；
 * 结果通过 MainActivity.onActivityResult → FilePicker.onActivityResult 回填。
 */
public class FilePicker {

    private static final String TAG = "FilePicker";
    public static final int REQUEST_CODE = 4101;

    private static volatile Activity activityRef;
    private static volatile ResultWaiter waiter;

    private interface ResultWaiter {
        void onPicked(String path);
    }

    /** 打开系统文件选择器并阻塞等待（调用方在后台线程） */
    public static String pickBlocking(Activity activity, String[] extensions) {
        if (activity == null) return null;
        final Object lock = new Object();
        final String[] result = new String[]{null};
        final boolean[] done = new boolean[]{false};

        activityRef = activity;
        waiter = path -> {
            synchronized (lock) {
                result[0] = path;
                done[0] = true;
                lock.notifyAll();
            }
        };

        activity.runOnUiThread(() -> {
            try {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                if (extensions != null && extensions.length > 0) {
                    String[] mimes = toMimeTypes(extensions);
                    if (mimes.length > 0) intent.putExtra(Intent.EXTRA_MIME_TYPES, mimes);
                }
                activity.startActivityForResult(intent, REQUEST_CODE);
            } catch (Exception e) {
                Log.e(TAG, "打开文件选择器失败", e);
                synchronized (lock) {
                    done[0] = true;
                    lock.notifyAll();
                }
            }
        });

        synchronized (lock) {
            long deadline = System.currentTimeMillis() + 10 * 60 * 1000L;
            while (!done[0]) {
                long wait = deadline - System.currentTimeMillis();
                if (wait <= 0) break;
                try {
                    lock.wait(Math.min(wait, 5000L));
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
        waiter = null;
        activityRef = null;
        return result[0];
    }

    /** MainActivity.onActivityResult 转发到这里；返回是否消费了该请求码 */
    public static boolean onActivityResult(Activity activity, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_CODE) return false;
        String path = null;
        try {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                path = copyToCache(activity, data.getData());
            }
        } catch (Exception e) {
            Log.e(TAG, "读取所选文件失败", e);
        }
        ResultWaiter w = waiter;
        if (w != null) w.onPicked(path);
        return true;
    }

    /** 把 content:// 复制到缓存目录，返回真实路径 */
    private static String copyToCache(Activity activity, Uri uri) throws Exception {
        ContentResolver resolver = activity.getContentResolver();
        String name = queryDisplayName(resolver, uri);
        if (name == null || name.isEmpty()) name = "schematic_" + System.currentTimeMillis();
        String safe = name.replaceAll("[^\\w.\\-\\u4e00-\\u9fa5]", "_");
        File dir = new File(activity.getCacheDir(), "schematics");
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建缓存目录");
        File out = new File(dir, safe);
        try (InputStream in = resolver.openInputStream(uri);
             FileOutputStream fos = new FileOutputStream(out)) {
            if (in == null) throw new Exception("无法读取所选文件");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) fos.write(buf, 0, n);
        }
        Log.d(TAG, "已复制到 " + out.getAbsolutePath() + " (" + out.length() + " bytes)");
        return out.getAbsolutePath();
    }

    private static String queryDisplayName(ContentResolver resolver, Uri uri) {
        try (Cursor c = resolver.query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return last == null ? null : last.substring(last.lastIndexOf('/') + 1);
    }

    private static String[] toMimeTypes(String[] extensions) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String raw : extensions) {
            String ext = raw == null ? "" : raw.trim().toLowerCase();
            if (ext.startsWith(".")) ext = ext.substring(1);
            switch (ext) {
                case "litematic": out.add("application/octet-stream"); break;
                case "schematic":
                case "schem": out.add("application/octet-stream"); break;
                case "nbt": out.add("application/octet-stream"); break;
                case "snbt": out.add("text/plain"); break;
                case "zip": out.add("application/zip"); break;
                case "jar": out.add("application/java-archive"); break;
                case "apk": out.add("application/vnd.android.package-archive"); break;
                case "png": out.add("image/png"); break;
                case "jpg":
                case "jpeg": out.add("image/jpeg"); break;
                default: break;
            }
        }
        // 只给 octet-stream 时部分设备会灰掉 .litematic，这里补一个通配避免选不了
        out.add("application/octet-stream");
        return out.toArray(new String[0]);
    }

    /** 读取文件并做 Base64（给渲染进程解析投影文件用） */
    public static String readBase64(String path, long maxBytes) throws Exception {
        File f = new File(path);
        if (!f.isFile()) throw new Exception("文件不存在：" + path);
        if (f.length() > maxBytes) throw new Exception("文件过大（超过 " + (maxBytes / 1024 / 1024) + "MB），无法预览");
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            return Base64.encodeToString(buf, Base64.NO_WRAP);
        }
    }
}
