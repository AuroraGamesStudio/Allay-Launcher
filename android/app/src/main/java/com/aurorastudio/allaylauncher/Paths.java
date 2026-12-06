package com.aurorastudio.allaylauncher;

import android.content.Context;
import android.os.Environment;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileReader;

/**
 * 统一的路径管理。Android 上游戏数据存放在外部存储的 Allay-Launcher 目录，
 * 用户可以在设置里改成别的目录（settings.json 的 minecraftRoot 字段）。
 */
public class Paths {

    private static File launcherRoot;
    private static volatile String customMinecraftRoot = null;

    public static String getLauncherRoot(Context context) {
        if (launcherRoot == null) {
            File external = context.getExternalFilesDir(null);
            if (external != null) {
                launcherRoot = new File(external, "Allay-Launcher");
            } else {
                launcherRoot = new File(context.getFilesDir(), "Allay-Launcher");
            }
        }
        ensureDir(launcherRoot);
        return launcherRoot.getAbsolutePath();
    }

    public static String getMinecraftRoot(Context context) {
        String custom = customMinecraftRoot;
        File f = (custom != null && !custom.isEmpty()) ? new File(custom) : new File(getLauncherRoot(context), ".minecraft");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    /** 默认游戏目录（用户没自定义时用的那个） */
    public static String getDefaultMinecraftRoot(Context context) {
        File f = new File(getLauncherRoot(context), ".minecraft");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    public static String getCustomMinecraftRoot() {
        return customMinecraftRoot;
    }

    /**
     * 设置游戏目录。传空字符串表示恢复默认。
     * @return 失败原因，null 表示成功
     */
    public static String setMinecraftRoot(Context context, String path) {
        String p = path == null ? "" : path.trim();
        if (p.isEmpty()) {
            customMinecraftRoot = null;
            return null;
        }
        File dir = new File(p);
        if (!dir.exists() && !dir.mkdirs()) return "目录不存在且无法创建：" + p;
        if (!dir.isDirectory()) return "不是文件夹：" + p;
        if (!dir.canWrite()) return "没有写入权限：" + p;
        customMinecraftRoot = dir.getAbsolutePath();
        return null;
    }

    /** 启动时从 settings.json 读取用户自定义的游戏目录 */
    public static void loadCustomRoot(Context context) {
        try (FileReader reader = new FileReader(getSettingsFile(context))) {
            JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
            if (obj.has("minecraftRoot")) {
                String p = obj.get("minecraftRoot").getAsString();
                if (p != null && !p.trim().isEmpty()) {
                    File dir = new File(p.trim());
                    if (dir.exists() || dir.mkdirs()) customMinecraftRoot = dir.getAbsolutePath();
                }
            }
        } catch (Exception ignored) {
            /* 没有设置文件或格式不对时用默认目录 */
        }
    }

    public static String getVersionsDir(Context context) {
        File f = new File(getMinecraftRoot(context), "versions");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    public static String getVersionDir(Context context, String versionId) {
        File f = new File(getVersionsDir(context), versionId);
        ensureDir(f);
        return f.getAbsolutePath();
    }

    public static String getModsDir(Context context, String versionId) {
        File f = new File(getVersionDir(context, versionId), "mods");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    public static String getResourcePacksDir(Context context, String versionId) {
        File f = new File(getVersionDir(context, versionId), "resourcepacks");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    public static String getShaderPacksDir(Context context, String versionId) {
        File f = new File(getVersionDir(context, versionId), "shaderpacks");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    public static String getDataPacksDir(Context context, String versionId) {
        File f = new File(getVersionDir(context, versionId), "datapacks");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    public static String getScreenshotsDir(Context context) {
        File f = new File(getMinecraftRoot(context), "screenshots");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    // ── Launcher 目录（Allay-Launcher 下）──

    public static String getThemesDir(Context context) {
        File f = new File(getLauncherRoot(context), "themes");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    public static String getSettingsFile(Context context) {
        return new File(getLauncherRoot(context), "settings.json").getAbsolutePath();
    }

    public static String getManifestCacheFile(Context context) {
        return new File(getMinecraftRoot(context), "version_manifest_v2.json").getAbsolutePath();
    }

    /** runtime/ 目录：存放 authlib-injector.jar、yggdrasil 密钥等运行时文件 */
    public static String getRuntimeDir(Context context) {
        File f = new File(getLauncherRoot(context), "runtime");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    /** avatars/ 目录：存放账户头像 / 皮肤缓存 */
    public static String getAvatarsDir(Context context) {
        File f = new File(getLauncherRoot(context), "avatars");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    /** skins/ 目录：本地皮肤库 + 离线皮肤 */
    public static String getSkinsDir(Context context) {
        File f = new File(getLauncherRoot(context), "skins");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    public static String getSkinsLibraryDir(Context context) {
        return new File(getSkinsDir(context), "library").getAbsolutePath();
    }

    public static String getSkinsOfflineDir(Context context) {
        return new File(getSkinsDir(context), "offline").getAbsolutePath();
    }

    public static String getCapeDir(Context context) {
        return new File(getSkinsDir(context), "library/capes").getAbsolutePath();
    }

    /** authlib-injector.jar 路径 */
    public static String getAuthlibInjectorJarPath(Context context) {
        return new File(getRuntimeDir(context), "authlib-injector.jar").getAbsolutePath();
    }

    /** yggdrasil 密钥目录 */
    public static String getYggdrasilKeyDir(Context context) {
        File f = new File(getRuntimeDir(context), "yggdrasil");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    // ── Minecraft 游戏子目录 ──

    public static String getAssetsDir(Context context) {
        File f = new File(getMinecraftRoot(context), "assets");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    public static String getAssetsIndexDir(Context context) {
        return new File(getAssetsDir(context), "indexes").getAbsolutePath();
    }

    public static String getAssetsObjectsDir(Context context) {
        return new File(getAssetsDir(context), "objects").getAbsolutePath();
    }

    public static String getLibrariesDir(Context context) {
        File f = new File(getMinecraftRoot(context), "libraries");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    /**
     * natives 目录。必须放在 App 私有存储：
     * Android linker 的 classloader-namespace 只允许 dlopen /data/data/<pkg> 下的 .so，
     * 外部存储(/storage/emulated/0)下的原生库会被拒绝加载（is not accessible for the namespace）。
     */
    public static String getNativesDir(Context context, String versionId) {
        File f = new File(getPrivateNativesRoot(context), versionId);
        ensureDir(f);
        return f.getAbsolutePath();
    }

    // ── 私有存储（可 dlopen 的路径）──

    /** 私有根目录：/data/data/<pkg>/files/Allay-Private */
    public static String getPrivateRoot(Context context) {
        File f = new File(context.getFilesDir(), "Allay-Private");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    /** JRE / 支撑库等需要被 dlopen 的组件目录 */
    public static String getPrivateComponentsDir(Context context) {
        File f = new File(getPrivateRoot(context), "components");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    /** 各版本 natives 的父目录 */
    public static String getPrivateNativesRoot(Context context) {
        File f = new File(getPrivateRoot(context), "natives");
        ensureDir(f);
        return f.getAbsolutePath();
    }

    /** 旧版本（不使用私有存储时）的外部根目录，仅用于迁移旧数据 */
    public static File getLegacyExternalRoot(Context context) {
        File external = context.getExternalFilesDir(null);
        return external == null ? null : new File(external, "Allay-Launcher");
    }

    public static String getRuntimeDirForVersion(Context context, String versionId) {
        return new File(getVersionDir(context, versionId), "runtime").getAbsolutePath();
    }

    // ── Instance 隔离模式 ──

    public static String getInstanceDir(Context context, String instanceId) {
        File f = new File(getMinecraftRoot(context), "instances");
        ensureDir(f);
        return new File(f, instanceId).getAbsolutePath();
    }

    public static String getInstanceModsDir(Context context, String instanceId) {
        return new File(getInstanceDir(context, instanceId), "mods").getAbsolutePath();
    }

    public static String getInstanceResourcePacksDir(Context context, String instanceId) {
        return new File(getInstanceDir(context, instanceId), "resourcepacks").getAbsolutePath();
    }

    // ── 工具方法 ──

    private static void ensureDir(File f) {
        if (!f.exists()) f.mkdirs();
    }

    private static void ensureDir(String path) {
        ensureDir(new File(path));
    }
}
