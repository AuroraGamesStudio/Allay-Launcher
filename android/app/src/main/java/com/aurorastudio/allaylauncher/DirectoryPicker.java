package com.aurorastudio.allaylauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.widget.EditText;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 简易目录选择器：从 /storage/emulated/0 开始逐级浏览，返回绝对路径。
 *
 * 用自绘 AlertDialog 而不是 SAF 的 ACTION_OPEN_DOCUMENT_TREE，是因为后者只能拿到
 * content:// URI，而启动器整套代码（JRE、natives、版本目录）都基于 File 路径。
 * 写入任意外部目录需要「所有文件访问权限」（MANAGE_EXTERNAL_STORAGE，已在清单里声明）。
 */
public class DirectoryPicker {

    public interface Callback {
        void onResult(String path);
    }

    /** 打开系统设置页，让用户给「所有文件访问权限」 */
    public static void requestAllFilesAccess(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Toast.makeText(context, "当前系统无需额外授权", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            intent.addCategory("android.intent.category.DEFAULT");
            intent.setData(Uri.parse("package:" + context.getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Exception e) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
            } catch (Exception e2) {
                Toast.makeText(context, "无法打开权限设置：" + e2.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    public static boolean hasAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true;
        return Environment.isExternalStorageManager();
    }

    public static String getDefaultStartPath(Context context) {
        File ext = Environment.getExternalStorageDirectory();
        if (ext != null && ext.exists()) return ext.getAbsolutePath();
        return Paths.getLauncherRoot(context);
    }

    /**
     * 弹出目录选择对话框（阻塞式，调用方应在后台线程）。
     * @return 选中的绝对路径；取消时返回 null
     */
    public static String showBlocking(Activity activity, String startPath) {
        if (activity == null) return null;
        final Object lock = new Object();
        final String[] result = new String[]{null};
        final boolean[] done = new boolean[]{false};

        activity.runOnUiThread(() -> openDialog(activity, startPath, path -> {
            synchronized (lock) {
                result[0] = path;
                done[0] = true;
                lock.notifyAll();
            }
        }));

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
        return result[0];
    }

    private static void openDialog(Activity activity, String startPath, Callback callback) {
        String start = (startPath == null || startPath.isEmpty()) ? getDefaultStartPath(activity) : startPath;
        File dir = new File(start);
        if (!dir.isDirectory()) dir = new File(getDefaultStartPath(activity));

        final File current = dir;
        List<String> names = new ArrayList<>();
        final File parent = current.getParentFile();
        if (parent != null && !parent.equals(current)) {
            names.add("⬆ 上级目录");
        }
        File[] children = current.listFiles(File::isDirectory);
        if (children != null) {
            Arrays.sort(children, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            for (File child : children) {
                String n = child.getName();
                if (n.startsWith(".")) continue; // 隐藏目录不列出来，避免误选
                names.add(n);
            }
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle("选择游戏目录：" + current.getName());
        builder.setAdapter(
                new android.widget.ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, names),
                (dialog, which) -> {
                    String picked = names.get(which);
                    File next;
                    if (picked.startsWith("⬆")) {
                        next = parent;
                    } else {
                        next = new File(current, picked);
                    }
                    if (next != null) openDialog(activity, next.getAbsolutePath(), callback);
                });
        builder.setPositiveButton("使用此目录", (d, w) -> callback.onResult(current.getAbsolutePath()));
        builder.setNeutralButton("新建文件夹", (d, w) -> askNewFolder(activity, current, callback));
        builder.setNegativeButton("取消", (d, w) -> callback.onResult(null));
        builder.setOnCancelListener(d -> callback.onResult(null));
        builder.show();
    }

    private static void askNewFolder(Activity activity, File parent, Callback callback) {
        EditText input = new EditText(activity);
        input.setHint("例如 AllayGame");
        new AlertDialog.Builder(activity)
                .setTitle("在 " + parent.getName() + " 下新建文件夹")
                .setView(input)
                .setPositiveButton("创建", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) {
                        openDialog(activity, parent.getAbsolutePath(), callback);
                        return;
                    }
                    File target = new File(parent, name);
                    if (!target.exists() && !target.mkdirs()) {
                        Toast.makeText(activity, "创建失败，请检查存储权限", Toast.LENGTH_LONG).show();
                        openDialog(activity, parent.getAbsolutePath(), callback);
                        return;
                    }
                    callback.onResult(target.getAbsolutePath());
                })
                .setNegativeButton("返回", (d, w) -> openDialog(activity, parent.getAbsolutePath(), callback))
                .show();
    }
}
