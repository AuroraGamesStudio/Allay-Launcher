package com.aurorastudio.allaylauncher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.WebView;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * JS Bridge：把前端 window.AndroidBridge.invoke() 桥接到 Android 原生实现。
 * 同时兼容 electron IPC 风格（如 'app:version'）和 camelCase 风格（如 'getAppVersion'）。
 */
public class JsBridge {

    private final Context context;
    private final WebView webView;
    private final Gson gson = new Gson();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newCachedThreadPool();

    private final SettingsService settingsService;
    private final VersionService versionService;
    private final LaunchService launchService;
    private final ThemeService themeService;
    private final DownloadService downloadService;
    private final AccountManager accountManager;
    private final AuthService authService;

    // 新增服务
    private final AuthlibInjectorService authlibInjectorService;
    private final AvatarService avatarService;
    private final SkinService skinService;
    private final YggdrasilSkinServer yggdrasilSkinServer;
    private final CurseForgeService curseForgeService;
    private final ComponentManager componentManager;
    private final TerracottaService terracottaService;
    private final UpdateService updateService;

    /** 供非 UI 线程组件（如 PojavLauncher 的资源自检）向 JS 推送事件 */
    public static volatile JsBridge instance;
    /** 上一次同步给前端的游戏运行状态（用于识别退出事件） */
    private volatile boolean lastGameRunning = false;

    public JsBridge(Context context, WebView webView) {
        this.context = context;
        this.webView = webView;
        this.settingsService = new SettingsService(context);
        this.versionService = new VersionService(context);
        this.launchService = new LaunchService(context, webView);
        this.themeService = new ThemeService(context, webView);
        this.downloadService = new DownloadService(context, webView);
        this.accountManager = new AccountManager(context);
        this.authService = new AuthService(context, accountManager, webView);

        this.authlibInjectorService = new AuthlibInjectorService(context);
        this.avatarService = new AvatarService(context);
        this.skinService = new SkinService(context);
        this.yggdrasilSkinServer = new YggdrasilSkinServer(context);
        this.curseForgeService = new CurseForgeService(context);
        this.componentManager = new ComponentManager(context);
        this.terracottaService = TerracottaService.get(context);
        this.updateService = new UpdateService(context);
        instance = this;
    }

    @android.webkit.JavascriptInterface
    public String invoke(final String method, final String argsJson, final String callbackId) {
        executor.execute(() -> {
            try {
                JsonArray args = argsJson != null
                        ? JsonParser.parseString(argsJson).getAsJsonArray()
                        : new JsonArray();
                Log.d("JsBridge", "[CALL] method=" + method + " args=" + argsJson);
                Object result = dispatch(method, args);
                Log.d("JsBridge", "[OK] callback=" + callbackId);
                resolve(callbackId, gson.toJson(result));
            } catch (Exception e) {
                Log.e("JsBridge", "[ERR] method=" + method + ": " + e.getMessage(), e);
                reject(callbackId, e.getMessage());
            }
        });
        return callbackId;
    }

    /**
     * 暴露给 JS 的诊断接口：返回当前调用栈和状态
     */
    @android.webkit.JavascriptInterface
    public String getDebugInfo() {
        return "bridge_ready=true";
    }

    /**
     * 主动从 JS 调用的方法（无需 callbackId），由 Java 侧直接触发。
     */
    @android.webkit.JavascriptInterface
    public void startMSALogin() {
        executor.execute(() -> authService.startLogin());
    }

    @android.webkit.JavascriptInterface
    public void completeMSAuth(String authCode) {
        executor.execute(() -> authService.completeLogin(authCode));
    }

    @android.webkit.JavascriptInterface
    public void refreshMSAccount() {
        executor.execute(() -> authService.refreshAccount());
    }

    /** 取陶瓦联机接口的 payload（第一个参数为对象时） */
    private JsonObject terracottaPayload(JsonArray args) {
        if (args != null && args.size() > 0 && args.get(0).isJsonObject()) {
            return args.get(0).getAsJsonObject();
        }
        return new JsonObject();
    }

    private Object dispatch(String method, JsonArray args) throws Exception {        Log.d("JsBridge", "dispatch: " + method);
        // ---- 窗口 / 系统 ----
        if (method.equals("getAppVersion") || method.equals("app:version")) {
            return BuildConfig.VERSION_NAME;
        }
        if (method.equals("getAppPath") || method.equals("get-app-path")) {
            return context.getFilesDir().getAbsolutePath();
        }
        if (method.equals("openExternal") || method.equals("app:open-external")) {
            return openExternal(args.get(0).getAsString());
        }
        if (method.equals("openPath") || method.equals("app:open-path")) {
            openExternal(args.get(0).getAsString());
            return true;
        }
        if (method.equals("showInFolder") || method.equals("app:show-in-folder")) {
            openExternal("file://" + args.get(0).getAsString());
            return true;
        }

        // ---- 设置 ----
        if (method.equals("loadSettings") || method.equals("settings:load")) {
            return settingsService.load();
        }
        if (method.equals("saveSettings") || method.equals("settings:save")) {
            JsonObject newSettings = args.get(0).getAsJsonObject();
            if (newSettings.has("downloadConcurrency")) {
                downloadService.setMaxConcurrency(newSettings.get("downloadConcurrency").getAsInt());
            }
            // 游戏目录：先校验可写，失败则不保存，让前端提示原因
            if (newSettings.has("minecraftRoot")) {
                String p = newSettings.get("minecraftRoot").isJsonNull()
                        ? "" : newSettings.get("minecraftRoot").getAsString();
                String err = Paths.setMinecraftRoot(context, p);
                if (err != null) throw new Exception(err);
            }
            return settingsService.save(args.get(0));
        }

        // ---- 目录选择 ----
        if (method.equals("pickDirectory") || method.equals("app:pick-directory")) {
            String start = args.size() > 0 && !args.get(0).isJsonNull() ? args.get(0).getAsString() : "";
            android.app.Activity act = (context instanceof android.app.Activity)
                    ? (android.app.Activity) context : null;
            return DirectoryPicker.showBlocking(act, start);
        }
        if (method.equals("requestAllFilesAccess") || method.equals("app:request-all-files-access")) {
            DirectoryPicker.requestAllFilesAccess(context);
            return true;
        }
        if (method.equals("hasAllFilesAccess") || method.equals("app:has-all-files-access")) {
            return DirectoryPicker.hasAllFilesAccess();
        }
        if (method.equals("setMinecraftRoot") || method.equals("game-paths:set-minecraft-root")) {
            String p = args.size() > 0 && !args.get(0).isJsonNull() ? args.get(0).getAsString() : "";
            String err = Paths.setMinecraftRoot(context, p);
            JsonObject r = new JsonObject();
            r.addProperty("success", err == null);
            if (err != null) r.addProperty("error", err);
            r.addProperty("path", Paths.getMinecraftRoot(context));
            return r;
        }

        // ---- 路径 ----
        String minecraftRoot = Paths.getMinecraftRoot(context);
        if (method.equals("getMinecraftRoot") || method.equals("game-paths:get-minecraft-root")) {
            return minecraftRoot;
        }
        if (method.equals("getDefaultMinecraftRoot") || method.equals("game-paths:get-default-minecraft-root")) {
            return Paths.getDefaultMinecraftRoot(context);
        }
        if (method.equals("getLauncherRoot") || method.equals("game-paths:get-launcher-root")) {
            return Paths.getLauncherRoot(context);
        }
        if (method.equals("getVersionDir") || method.equals("game-paths:get-version-dir")) {
            return Paths.getVersionDir(context, args.get(0).getAsString());
        }
        if (method.equals("getModsDir") || method.equals("game-paths:get-mods-dir")) {
            return Paths.getModsDir(context, args.get(0).getAsString());
        }
        if (method.equals("getResourcePacksDir") || method.equals("game-paths:get-resourcepacks-dir")) {
            return Paths.getResourcePacksDir(context, args.get(0).getAsString());
        }
        if (method.equals("getShaderPacksDir") || method.equals("game-paths:get-shaderpacks-dir")) {
            return Paths.getShaderPacksDir(context, args.get(0).getAsString());
        }
        if (method.equals("getDataPacksDir") || method.equals("game-paths:get-datapacks-dir")) {
            return Paths.getDataPacksDir(context, args.get(0).getAsString());
        }
        if (method.equals("getScreenshotsDir") || method.equals("game-paths:get-screenshots-dir")) {
            return Paths.getScreenshotsDir(context);
        }
        if (method.equals("getSkinsDir") || method.equals("game-paths:get-skins-dir")) {
            return Paths.getSkinsDir(context);
        }
        if (method.equals("getAvatarsDir") || method.equals("game-paths:get-avatars-dir")) {
            return Paths.getAvatarsDir(context);
        }
        if (method.equals("getRuntimeDir") || method.equals("game-paths:get-runtime-dir")) {
            return Paths.getRuntimeDir(context);
        }
        if (method.equals("getAuthlibInjectorJarPath") || method.equals("game-paths:get-authlib-injector-jar")) {
            return Paths.getAuthlibInjectorJarPath(context);
        }
        if (method.equals("getYggdrasilKeyDir") || method.equals("game-paths:get-yggdrasil-key-dir")) {
            return Paths.getYggdrasilKeyDir(context);
        }
        if (method.equals("getAssetsDir") || method.equals("game-paths:get-assets-dir")) {
            return Paths.getAssetsDir(context);
        }
        if (method.equals("getLibrariesDir") || method.equals("game-paths:get-libraries-dir")) {
            return Paths.getLibrariesDir(context);
        }
        if (method.equals("getNativesDir") || method.equals("game-paths:get-natives-dir")) {
            return Paths.getNativesDir(context, args.get(0).getAsString());
        }
        if (method.equals("getInstanceDir") || method.equals("game-paths:get-instance-dir")) {
            return Paths.getInstanceDir(context, args.get(0).getAsString());
        }

        // ---- 版本 ----
        if (method.equals("getManifest") || method.equals("versions:get-manifest")) {
            return versionService.getManifest();
        }
        if (method.equals("getVersionDetail") || method.equals("versions:get-detail")) {
            return versionService.getDetail(args.get(0).getAsString());
        }
        if (method.equals("getInstalledVersions") || method.equals("versions:get-installed")) {
            return versionService.getInstalled();
        }
        if (method.equals("installVersion") || method.equals("versions:install")) {
            String versionId = args.get(0).getAsString();
            JsonObject options = args.size() > 1 && !args.get(1).isJsonNull()
                    ? args.get(1).getAsJsonObject() : new JsonObject();
            VersionInstaller.InstallProgress progress = buildInstallProgress("installs:progress");
            String loader = options.has("loader") ? options.get("loader").getAsString() : null;
            String loaderVer = options.has("loaderVersion") ? options.get("loaderVersion").getAsString() : null;
            String gameVer = options.has("gameVersion") ? options.get("gameVersion").getAsString() : versionId;
            if (loader != null) {
                LoaderInstaller.install(loader, loaderVer, gameVer, versionService, downloadService, progress);
                JsonObject verResult = new JsonObject();
                verResult.addProperty("success", true);
                verResult.addProperty("versionId", LoaderInstaller.buildVersionId(loader, loaderVer, gameVer));
                verResult.addProperty("loader", loader);
                return verResult;
            }
            VersionInstaller.install(versionId, versionService, progress, downloadService);
            JsonObject verResult = new JsonObject();
            verResult.addProperty("success", true);
            verResult.addProperty("versionId", versionId);
            return verResult;
        }
        if (method.equals("deleteVersion") || method.equals("versions:delete")) {
            String versionId = args.get(0).getAsString();
            versionService.delete(versionId);
            return new JsonObject();
        }

        // ---- 下载 ----
        if (method.equals("download") || method.equals("downloads:download")) {
            return downloadService.download(
                    args.get(0).getAsString(),
                    args.get(1).getAsString(),
                    args.size() > 2 && !args.get(2).isJsonNull() ? args.get(2).getAsString() : null,
                    args.size() > 3 && !args.get(3).isJsonNull() ? args.get(3).getAsLong() : 0);
        }
        if (method.equals("getDownloadTasks") || method.equals("downloads:tasks")) {
            return downloadService.getTasks();
        }
        if (method.equals("clearFinishedTasks") || method.equals("downloads:clear-finished")) {
            int removed = downloadService.clearFinishedTasks();
            JsonObject r = new JsonObject(); r.addProperty("removed", removed); return r;
        }
        if (method.equals("setDownloadConcurrency") || method.equals("downloads:set-concurrency")) {
            int n = args.size() > 0 ? args.get(0).getAsInt() : 3;
            downloadService.setMaxConcurrency(n);
            JsonObject r = new JsonObject(); r.addProperty("ok", true); r.addProperty("concurrency", n); return r;
        }
        if (method.equals("getDownloadConcurrency") || method.equals("downloads:get-concurrency")) {
            JsonObject r = new JsonObject(); r.addProperty("concurrency", downloadService.getMaxConcurrency()); return r;
        }
        if (method.equals("pauseDownload") || method.equals("downloads:pause")) {
            boolean ok = downloadService.pauseDownload(args.get(0).getAsString());
            JsonObject r = new JsonObject(); r.addProperty("ok", ok); return r;
        }
        if (method.equals("resumeDownload") || method.equals("downloads:resume")) {
            boolean ok = downloadService.resumeDownload(args.get(0).getAsString());
            JsonObject r = new JsonObject(); r.addProperty("ok", ok); return r;
        }
        if (method.equals("cancelDownload") || method.equals("downloads:cancel")) {
            downloadService.cancelDownload(args.get(0).getAsString());
            return new JsonObject();
        }
        if (method.equals("retryDownload") || method.equals("downloads:retry")) {
            boolean ok = downloadService.retryDownload(args.get(0).getAsString());
            JsonObject r = new JsonObject(); r.addProperty("ok", ok); return r;
        }

        // ---- 主题 ----
        if (method.equals("listThemes") || method.equals("themes:list")) {
            return themeService.listThemes();
        }
        if (method.equals("openThemesFolder") || method.equals("themes:open-folder")) {
            openExternal(Paths.getThemesDir(context));
            return true;
        }
        if (method.equals("applyThemeTitle") || method.equals("theme:apply-title")) {
            return themeService.applyTitle(args.get(0).getAsString());
        }
        if (method.equals("applyThemeIcon") || method.equals("theme:apply-icon")) {
            // ThemeService has no applyIcon on Android — no-op
            return new JsonObject();
        }
        if (method.equals("applyThemeMedia") || method.equals("theme:media")) {
            return themeService.applyMedia(args.get(0));
        }
        if (method.equals("applyThemeWindow") || method.equals("theme:window")) {
            // No-op on Android
            return new JsonObject();
        }

        // ---- 镜像 ----
        if (method.equals("setMirror") || method.equals("mirror:set")) {
            // SettingsService has no setMirror on Android — no-op
            return new JsonObject();
        }
        if (method.equals("getMirror") || method.equals("mirror:get")) {
            // Default to no mirror
            return false;
        }

        // ---- Java 检测 ----
        if (method.equals("detectJava") || method.equals("java:detect")) {
            return javaDetect();
        }
        if (method.equals("findSuitableJava") || method.equals("java:find-suitable")) {
            int requiredVersion = args.size() > 0 ? args.get(0).getAsInt() : 17;
            return javaFindSuitable(requiredVersion);
        }
        if (method.equals("ensureJava") || method.equals("java:ensure")) {
            int majorVersion = args.size() > 0 ? args.get(0).getAsInt() : 17;
            return ensureJava(majorVersion);
        }

        // ---- 组件（JRE / 支撑库） ----
        if (method.equals("components:get-status") || method.equals("getComponentsStatus")) {
            int major = args.size() > 0 && !args.get(0).isJsonNull()
                    ? args.get(0).getAsInt() : PojavLauncher.DEFAULT_JAVA_VERSION;
            return componentManager.getStatus(major);
        }
        if (method.equals("components:install-jre") || method.equals("installJre")) {
            int major = args.size() > 0 && !args.get(0).isJsonNull()
                    ? args.get(0).getAsInt() : PojavLauncher.DEFAULT_JAVA_VERSION;
            JsonObject res = new JsonObject();
            try {
                componentManager.installJre(major, (percent, message) -> {
                    JsonObject evt = new JsonObject();
                    evt.addProperty("versionId", "java-" + major);
                    evt.addProperty("percent", percent);
                    evt.addProperty("message", message);
                    emit("components:progress", evt);
                });
                res.addProperty("success", true);
                res.addProperty("javaVersion", major);
                res.addProperty("ready", ComponentManager.isReady(context, major));
                res.addProperty("message", "Java " + major + " 运行环境安装完成");
            } catch (Exception e) {
                Log.e("JsBridge", "安装 JRE 失败", e);
                res.addProperty("success", false);
                res.addProperty("javaVersion", major);
                res.addProperty("message", e.getMessage() == null ? "安装失败" : e.getMessage());
            }
            return res;
        }
        if (method.equals("components:is-ready") || method.equals("isComponentsReady")) {
            int major = args.size() > 0 && !args.get(0).isJsonNull()
                    ? args.get(0).getAsInt() : PojavLauncher.DEFAULT_JAVA_VERSION;
            JsonObject res = new JsonObject();
            res.addProperty("ready", ComponentManager.isReady(context, major));
            res.addProperty("javaVersion", major);
            return res;
        }

        // ---- 服务器列表 ----
        if (method.equals("serverList/list") || method.equals("servers:list")) {
            File mcRoot = new File(minecraftRoot);
            String instanceId = args.size() > 0 ? args.get(0).getAsString() : null;
            if (instanceId != null && !instanceId.isEmpty()) {
                return ServerListService.list(new File(Paths.getInstanceDir(context, instanceId)));
            }
            return ServerListService.list(mcRoot);
        }
        if (method.equals("serverList/add") || method.equals("servers:add")) {
            File mcRoot = new File(minecraftRoot);
            String instanceId = args.size() > 0 ? args.get(0).getAsString() : null;
            if (instanceId != null && !instanceId.isEmpty()) {
                mcRoot = new File(Paths.getInstanceDir(context, instanceId));
            }
            int idx = 1;
            return ServerListService.add(mcRoot,
                    args.size() > idx ? args.get(idx++).getAsString() : "",
                    args.size() > idx ? args.get(idx++).getAsString() : "",
                    args.size() > idx ? args.get(idx++).getAsString() : "",
                    args.size() > idx ? args.get(idx++).getAsBoolean() : true);
        }
        if (method.equals("serverList/update") || method.equals("servers:update")) {
            File mcRoot = new File(minecraftRoot);
            String instanceId = args.size() > 0 ? args.get(0).getAsString() : null;
            if (instanceId != null && !instanceId.isEmpty()) {
                mcRoot = new File(Paths.getInstanceDir(context, instanceId));
            }
            int idx = instanceId != null ? 1 : 0;
            JsonObject patch = args.size() > idx + 2 && !args.get(idx + 2).isJsonNull()
                    ? args.get(idx + 2).getAsJsonObject() : new JsonObject();
            return ServerListService.update(mcRoot, args.get(idx).getAsInt(), patch);
        }
        if (method.equals("serverList/remove") || method.equals("servers:remove")) {
            File mcRoot = new File(minecraftRoot);
            String instanceId = args.size() > 0 ? args.get(0).getAsString() : null;
            if (instanceId != null && !instanceId.isEmpty()) {
                mcRoot = new File(Paths.getInstanceDir(context, instanceId));
            }
            int idx = instanceId != null ? 1 : 0;
            return ServerListService.remove(mcRoot, args.get(idx).getAsInt());
        }
        if (method.equals("serverList/clear") || method.equals("servers:clear")) {
            File mcRoot = new File(minecraftRoot);
            String instanceId = args.size() > 0 ? args.get(0).getAsString() : null;
            if (instanceId != null && !instanceId.isEmpty()) {
                mcRoot = new File(Paths.getInstanceDir(context, instanceId));
            }
            return ServerListService.clear(mcRoot);
        }
        if (method.equals("serverList/quickJoin") || method.equals("servers:quick-join")) {
            int idx = 0;
            String instanceId = args.size() > idx ? args.get(idx++).getAsString() : null;
            return ServerListService.quickJoinArgs(instanceId != null ? args.get(idx).getAsString() : args.get(0).getAsString());
        }
        if (method.equals("openServersFolder") || method.equals("servers:open-folder")) {
            File mcRoot = new File(minecraftRoot);
            String instanceId = args.size() > 0 ? args.get(0).getAsString() : null;
            if (instanceId != null && !instanceId.isEmpty()) {
                mcRoot = new File(Paths.getInstanceDir(context, instanceId));
            }
            openExternal(mcRoot.getAbsolutePath());
            return true;
        }

        // ---- 启动 ----
        if (method.equals("launchGame") || method.equals("launch:game")) {
            JsonObject result = launchService.launch(args.get(0).getAsString(),
                    args.size() > 1 ? args.get(1) : null);
            if (result.has("success") && result.get("success").getAsBoolean()) {
                lastGameRunning = true;
                emitGameState(true);
            }
            return result;
        }
        if (method.equals("stopGame") || method.equals("launch:stop")) {
            JsonObject result = launchService.stop();
            lastGameRunning = false;
            emitGameState(false);
            return result;
        }
        if (method.equals("isGameRunning") || method.equals("launch:is-running")) {
            return launchService.isRunning();
        }
        if (method.equals("getGameState") || method.equals("launch:state-info")) {
            return launchService.getState();
        }
        if (method.equals("getLastGameExit") || method.equals("launch:last-exit")) {
            return launchService.getLastExit();
        }
        if (method.equals("clearLastGameExit") || method.equals("launch:clear-exit")) {
            return launchService.clearLastExit();
        }
        if (method.equals("resumeGame") || method.equals("launch:resume")) {
            return launchService.resume();
        }
        if (method.equals("findOrphanGames") || method.equals("launch:find-orphan")) {
            return launchService.findOrphan();
        }
        if (method.equals("cancelGame") || method.equals("launch:cancel")) {
            return launchService.cancel();
        }

        // ---- 账号 / 认证 ----
        if (method.equals("microsoftLogin") || method.equals("auth:microsoft-login")) {
            authService.startLogin();
            return new JsonObject();
        }
        if (method.equals("getAccounts") || method.equals("auth:get-accounts")) {
            AuthService.MinecraftAccount acc = accountManager.getAccount();
            JsonObject o = new JsonObject();
            if (acc != null) {
                o.addProperty("name", acc.name != null ? acc.name : "");
                o.addProperty("uuid", acc.uuid != null ? acc.uuid : "");
                o.addProperty("accessToken", acc.accessToken != null ? acc.accessToken : "");
                o.addProperty("isMicrosoft", acc.isMicrosoft);
                o.addProperty("hasRefreshToken", acc.msaRefreshToken != null && !acc.msaRefreshToken.isEmpty());
            }
            return o;
        }
        if (method.equals("removeAccount") || method.equals("auth:remove-account")) {
            accountManager.clearAccount();
            return new JsonObject();
        }
        if (method.equals("refreshAccount") || method.equals("auth:refresh-token")) {
            authService.refreshAccount();
            return new JsonObject();
        }
        if (method.equals("littleSkinLogin") || method.equals("auth:littleskin-login")) {
            // Placeholder: not yet implemented
            JsonObject err = new JsonObject();
            err.addProperty("error", "littleSkin login not yet implemented on Android");
            return err;
        }

        // ---- authlib-injector ----
        if (method.equals("authlibEnsure") || method.equals("authlib:ensure")) {
            return authlibInjectorService.ensureJar(args.size() > 0 && args.get(0).getAsBoolean());
        }
        if (method.equals("authlibBuildAgentArg") || method.equals("authlib:build-agent-arg")) {
            return authlibInjectorService.buildJavaAgentArg(
                    args.size() > 0 ? args.get(0).getAsString() : null);
        }

        // ---- 头像 ----
        if (method.equals("avatarRefresh") || method.equals("avatar:refresh")) {
            String source = args.size() > 0 && !args.get(0).isJsonNull() ? args.get(0).getAsString() : "offline";
            String accessToken = args.size() > 1 && !args.get(1).isJsonNull() ? args.get(1).getAsString() : null;
            String uuid = args.size() > 2 && !args.get(2).isJsonNull() ? args.get(2).getAsString() : null;
            String apiRoot = args.size() > 3 && !args.get(3).isJsonNull() ? args.get(3).getAsString() : null;
            String offlineSkinPath = args.size() > 4 && !args.get(4).isJsonNull() ? args.get(4).getAsString() : null;
            return avatarService.refresh(source, accessToken, uuid, apiRoot, offlineSkinPath);
        }
        if (method.equals("saveAvatar") || method.equals("avatar:save")) {
            // AvatarService has no save() — no-op
            JsonObject ok = new JsonObject();
            ok.addProperty("success", false);
            ok.addProperty("error", "avatar save not available on Android");
            return ok;
        }

        // ---- 皮肤库 ----
        if (method.equals("skinListSkins") || method.equals("skins:list")) {
            JsonObject opts = args.size() > 0 && !args.get(0).isJsonNull() ? args.get(0).getAsJsonObject() : new JsonObject();
            String filter = opts.has("filter") ? opts.get("filter").getAsString() : null;
            String sort = opts.has("sort") ? opts.get("sort").getAsString() : null;
            int page = opts.has("page") ? opts.get("page").getAsInt() : 1;
            int perPage = opts.has("perPage") ? opts.get("perPage").getAsInt() : 20;
            String keyword = opts.has("keyword") ? opts.get("keyword").getAsString() : null;
            return skinService.listSkins(filter, sort, page, perPage, keyword);
        }
        if (method.equals("skinGetMeta") || method.equals("skins:texture")) {
            return skinService.getTextureMeta(args.get(0).getAsString());
        }
        if (method.equals("skinDownload") || method.equals("skins:download")) {
            String tid = args.get(0).getAsString();
            JsonObject opts = args.size() > 1 && !args.get(1).isJsonNull() ? args.get(1).getAsJsonObject() : new JsonObject();
            String name = opts.has("name") ? opts.get("name").getAsString() : null;
            String explicitUrl = opts.has("explicitUrl") ? opts.get("explicitUrl").getAsString() : null;
            String explicitModel = opts.has("explicitModel") ? opts.get("explicitModel").getAsString() : null;
            return skinService.downloadSkin(tid, name, explicitUrl, explicitModel);
        }
        if (method.equals("skinDownloadCape") || method.equals("skins:cape:download")) {
            String tid = args.get(0).getAsString();
            JsonObject opts = args.size() > 1 && !args.get(1).isJsonNull() ? args.get(1).getAsJsonObject() : new JsonObject();
            String name = opts.has("name") ? opts.get("name").getAsString() : null;
            String explicitUrl = opts.has("explicitUrl") ? opts.get("explicitUrl").getAsString() : null;
            return skinService.downloadCape(tid, name, explicitUrl);
        }
        if (method.equals("skinRandomOffline") || method.equals("skins:random")) {
            String model = args.size() > 0 ? args.get(0).getAsString() : "classic";
            return skinService.randomOfflineSkin(model);
        }
        if (method.equals("skinImport") || method.equals("skins:import")) {
            return skinService.importSkin(
                    args.get(0).getAsString(),
                    args.size() > 1 ? args.get(1).getAsString() : "classic");
        }
        if (method.equals("skinListLocal") || method.equals("skins:local")) {
            return skinService.listLocalSkins();
        }
        if (method.equals("skinRemove") || method.equals("skins:remove")) {
            return skinService.removeLocalSkin(args.get(0).getAsString());
        }
        // skinlib
        if (method.equals("skinlibDownload") || method.equals("skinlib:download")) {
            String tid = args.get(0).getAsString();
            String type = args.size() > 1 ? args.get(1).getAsString() : "skin";
            return skinService.downloadSkin(tid, null, null, null);
        }
        if (method.equals("skinlibLogin") || method.equals("skinlib:login")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "skinlib login not yet implemented on Android");
            return err;
        }
        if (method.equals("skinlibRegister") || method.equals("skinlib:register")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "skinlib register not yet implemented on Android");
            return err;
        }
        if (method.equals("skinlibMe") || method.equals("skinlib:me")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "skinlib not yet implemented on Android");
            return err;
        }
        if (method.equals("skinlibLike") || method.equals("skinlib:like")) {
            JsonObject ok = new JsonObject();
            ok.addProperty("success", false);
            return ok;
        }
        if (method.equals("skinlibList") || method.equals("skinlib:list")) {
            return new JsonObject();
        }

        // ---- Yggdrasil 皮肤服务器 ----
        if (method.equals("yggdrasilServerConfigure")) {
            yggdrasilSkinServer.configure(
                    args.size() > 0 ? args.get(0).getAsString() : null,
                    args.size() > 1 ? args.get(1).getAsString() : null,
                    args.size() > 2 ? args.get(2).getAsString() : null,
                    args.size() > 3 ? args.get(3).getAsString() : null,
                    args.size() > 4 ? args.get(4).getAsString() : null,
                    args.size() > 5 ? args.get(5).getAsString() : null);
            return new JsonObject();
        }
        if (method.equals("yggdrasilServerStart")) {
            return yggdrasilSkinServer.start();
        }
        if (method.equals("yggdrasilServerStop")) {
            yggdrasilSkinServer.stop();
            return new JsonObject();
        }
        if (method.equals("yggdrasilServerIsRunning")) {
            return yggdrasilSkinServer.isRunning();
        }
        if (method.equals("yggdrasilServerApiRoot")) {
            return yggdrasilSkinServer.apiRoot();
        }
        if (method.equals("yggdrasilServerBuildPrefetched")) {
            return yggdrasilSkinServer.buildPrefetched();
        }

        // ---- CurseForge ----
        if (method.equals("curseforgeSearch") || method.equals("curseforge:search")) {
            JsonObject opts = args.size() > 0 && !args.get(0).isJsonNull() ? args.get(0).getAsJsonObject() : new JsonObject();
            String searchFilter = opts.has("searchFilter") ? opts.get("searchFilter").getAsString() : null;
            Integer classId = opts.has("classId") && !opts.get("classId").isJsonNull() ? opts.get("classId").getAsInt() : null;
            String gameVersion = opts.has("gameVersion") ? opts.get("gameVersion").getAsString() : null;
            Integer modLoaderType = opts.has("modLoaderType") && !opts.get("modLoaderType").isJsonNull() ? opts.get("modLoaderType").getAsInt() : null;
            Integer sortField = opts.has("sortField") && !opts.get("sortField").isJsonNull() ? opts.get("sortField").getAsInt() : null;
            int index = opts.has("index") ? opts.get("index").getAsInt() : 0;
            int pageSize = opts.has("pageSize") ? opts.get("pageSize").getAsInt() : 20;
            return curseForgeService.searchMods(searchFilter, classId, gameVersion,
                    modLoaderType, sortField, index, pageSize);
        }
        if (method.equals("curseforgeGetMod") || method.equals("curseforge:get-project")) {
            return curseForgeService.getMod(args.get(0).getAsString());
        }
        if (method.equals("curseforgeGetFiles") || method.equals("curseforge:get-files")) {
            String modId = args.get(0).getAsString();
            JsonObject opts = args.size() > 1 && !args.get(1).isJsonNull() ? args.get(1).getAsJsonObject() : new JsonObject();
            String gameVersion = opts.has("gameVersion") ? opts.get("gameVersion").getAsString() : null;
            Integer modLoaderType = opts.has("modLoaderType") && !opts.get("modLoaderType").isJsonNull() ? opts.get("modLoaderType").getAsInt() : null;
            Integer sortOrder = opts.has("sortOrder") && !opts.get("sortOrder").isJsonNull() ? opts.get("sortOrder").getAsInt() : null;
            int index = opts.has("index") ? opts.get("index").getAsInt() : 0;
            int pageSize = opts.has("pageSize") ? opts.get("pageSize").getAsInt() : 20;
            return curseForgeService.getModFiles(modId, gameVersion, modLoaderType, index, pageSize);
        }
        if (method.equals("curseforgeGetCategories") || method.equals("curseforge:get-categories")) {
            return curseForgeService.getCategories();
        }
        if (method.equals("curseforgeSetApiKey") || method.equals("curseforge:set-key")) {
            curseForgeService.setApiKey(args.get(0).getAsString());
            return new JsonObject();
        }
        if (method.equals("curseforgeCapability") || method.equals("curseforge:capability")) {
            JsonObject cap = new JsonObject();
            cap.addProperty("available", false);
            return cap;
        }
        if (method.equals("curseforgeGetGameVersions") || method.equals("curseforge:get-game-versions")) {
            return new JsonArray();
        }
        // ---- Tauri plugin 兼容（Android WebView 模拟） ----
        if (method.equals("get_loaders")) {
            JsonArray loaders = new JsonArray();
            JsonObject forge = new JsonObject();
            forge.addProperty("name", "forge");
            forge.addProperty("icon", "/icons/loader-forge.svg");
            JsonArray forgeTypes = new JsonArray();
            forgeTypes.add("mod");
            forge.add("supported_project_types", forgeTypes);
            loaders.add(forge);
            JsonObject fabric = new JsonObject();
            fabric.addProperty("name", "fabric");
            fabric.addProperty("icon", "/icons/loader-fabric.svg");
            JsonArray fabricTypes = new JsonArray();
            fabricTypes.add("mod");
            fabric.add("supported_project_types", fabricTypes);
            loaders.add(fabric);
            JsonObject neoforge = new JsonObject();
            neoforge.addProperty("name", "neoforge");
            neoforge.addProperty("icon", "/icons/loader-neoforge.svg");
            JsonArray neoforgeTypes = new JsonArray();
            neoforgeTypes.add("mod");
            neoforge.add("supported_project_types", neoforgeTypes);
            loaders.add(neoforge);
            return loaders;
        }
        if (method.equals("get_game_versions")) {
            JsonArray versions = new JsonArray();
            String[] mcVersions = {"26.3", "1.21.5", "1.21.4", "1.21.3", "1.21.2", "1.21.1", "1.21", "1.20.6", "1.20.5", "1.20.4", "1.20.3", "1.20.2", "1.20.1", "1.20", "1.19.4", "1.19.3", "1.19.2", "1.19.1", "1.19"};
            for (String v : mcVersions) {
                JsonObject ver = new JsonObject();
                ver.addProperty("version", v);
                ver.addProperty("version_type", "release");
                ver.addProperty("date", "2023-12-07");
                ver.addProperty("major", true);
                versions.add(ver);
            }
            return versions;
        }
        if (method.equals("get_loader_versions")) {
            String loader = "";
            String gameVersion = null;
            if (args.size() > 0) {
                if (args.get(0).isJsonObject()) {
                    JsonObject obj = args.get(0).getAsJsonObject();
                    loader = obj.has("loader") ? obj.get("loader").getAsString() : "";
                    gameVersion = obj.has("gameVersion") && !obj.get("gameVersion").isJsonNull() ? obj.get("gameVersion").getAsString() : null;
                } else if (args.get(0).isJsonArray()) {
                    // JS 调用格式: buildLoaderManifest(["forge", "1.21"])
                    JsonArray arr = args.get(0).getAsJsonArray();
                    loader = arr.size() > 0 ? arr.get(0).getAsString() : "";
                    gameVersion = arr.size() > 1 ? arr.get(1).getAsString() : null;
                } else if (args.get(0).isJsonPrimitive()
                        && args.get(0).getAsJsonPrimitive().isString()
                        && args.get(0).getAsString().trim().startsWith("[")) {
                    // JS 调用格式: invoke("get_loader_versions", JSON.stringify(["forge", "1.21"]))
                    JsonArray arr = JsonParser.parseString(args.get(0).getAsString()).getAsJsonArray();
                    loader = arr.size() > 0 ? arr.get(0).getAsString() : "";
                    gameVersion = arr.size() > 1 && !arr.get(1).isJsonNull() ? arr.get(1).getAsString() : null;
                } else {
                    loader = args.get(0).getAsString();
                }
            }
            return buildLoaderManifest(loader, gameVersion);
        }
        if (method.equals("navigateTo")) {
            String url = args.get(0).getAsString();
            context.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)));
            return true;
        }
        if (method.equals("curseforgeGetDownloadUrl") || method.equals("curseforge:get-download-url")) {
            JsonObject urlObj = new JsonObject();
            urlObj.addProperty("url", "");
            return urlObj;
        }

        // ---- 对话框 ----
        if (method.equals("openDirectoryPicker") || method.equals("dialog:open-directory")) {
            String start = args.size() > 0 && !args.get(0).isJsonNull()
                    ? args.get(0).getAsString() : Paths.getMinecraftRoot(context);
            android.app.Activity act = (context instanceof android.app.Activity)
                    ? (android.app.Activity) context : null;
            String picked = DirectoryPicker.showBlocking(act, start);
            if (picked == null) return "";
            com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
            arr.add(picked);
            return arr;
        }
        if (method.equals("openFilePicker") || method.equals("dialog:open-files")) {
            // 支持按扩展名过滤（来自前端的 filters: [{name, extensions:[...]}]）
            String[] exts = null;
            try {
                if (args.size() > 0 && args.get(0).isJsonArray() && args.get(0).getAsJsonArray().size() > 0) {
                    JsonObject filter = args.get(0).getAsJsonArray().get(0).getAsJsonObject();
                    if (filter.has("extensions")) {
                        JsonArray arr = filter.getAsJsonArray("extensions");
                        exts = new String[arr.size()];
                        for (int i = 0; i < arr.size(); i++) exts[i] = arr.get(i).getAsString();
                    }
                }
            } catch (Exception ignored) {
            }
            android.app.Activity act = (context instanceof android.app.Activity)
                    ? (android.app.Activity) context : null;
            String picked = FilePicker.pickBlocking(act, exts);
            JsonArray out = new JsonArray();
            if (picked != null) out.add(picked);
            return out;
        }
        if (method.equals("readFileBase64")) {
            String path = args.get(0).getAsString();
            long max = args.size() > 1 && !args.get(1).isJsonNull()
                    ? args.get(1).getAsLong() : 200L * 1024 * 1024;
            return FilePicker.readBase64(path, max);
        }
        if (method.equals("openImagePicker") || method.equals("dialog:open-image")) {
            return "[]";
        }
        if (method.equals("showMessage") || method.equals("dialog:message")) {
            return null;
        }

        // ---- 窗口外观（Android 不支持，返回占位）----
        if (method.equals("setWindowGlass") || method.equals("window:glass")) {
            return new JsonObject();
        }
        if (method.equals("setWindowAccent") || method.equals("window:accent")) {
            return new JsonObject();
        }
        if (method.equals("setTaskbarProgress") || method.equals("window:taskbar-progress")) {
            return new JsonObject();
        }
        if (method.equals("minimizeWindow") || method.equals("window:minimize")) {
            // No-op on Android
            return new JsonObject();
        }
        if (method.equals("closeWindow") || method.equals("window:close")) {
            mainHandler.post(() -> {
                android.app.Activity activity = null;
                try {
                    activity = (android.app.Activity) context;
                } catch (ClassCastException ignored) {}
                if (activity != null) activity.finish();
            });
            return new JsonObject();
        }
        if (method.equals("toggleMaximize") || method.equals("window:toggle-maximize")) {
            return new JsonObject();
        }
        if (method.equals("isMaximized") || method.equals("window:is-maximized")) {
            return false;
        }

        // ---- 实例管理 ----
        if (method.equals("listInstances") || method.equals("instances:list")) {
            return ModpackInstaller.listInstances(context);
        }
        if (method.equals("instanceInfo") || method.equals("instances:info")) {
            return ModpackInstaller.instanceInfo(context, args.get(0).getAsString());
        }
        if (method.equals("createInstance") || method.equals("instances:create")) {
            String id = args.get(0).getAsString();
            JsonObject options = args.size() > 1 && args.get(1).isJsonObject()
                    ? args.get(1).getAsJsonObject() : new JsonObject();
            return ModpackInstaller.createInstance(context, id, options);
        }
        if (method.equals("setInstanceMeta") || method.equals("instances:set-meta")) {
            String id = args.get(0).getAsString();
            JsonObject patch = args.size() > 1 && args.get(1).isJsonObject()
                    ? args.get(1).getAsJsonObject() : new JsonObject();
            return ModpackInstaller.updateInstanceMeta(context, id, patch);
        }
        if (method.equals("removeInstance") || method.equals("instances:remove")) {
            boolean ok = ModpackInstaller.removeInstance(context, args.get(0).getAsString());
            JsonObject result = new JsonObject();
            result.addProperty("success", ok);
            return result;
        }
        if (method.equals("cloneInstance") || method.equals("instances:clone")) {
            boolean ok = ModpackInstaller.cloneInstance(context,
                    args.get(0).getAsString(),
                    args.size() > 1 ? args.get(1).getAsString() : args.get(0).getAsString() + "-copy");
            JsonObject result = new JsonObject();
            result.addProperty("success", ok);
            return result;
        }
        if (method.equals("instanceWorlds") || method.equals("instances:worlds")) {
            return ModpackInstaller.instanceWorlds(context, args.get(0).getAsString());
        }
        if (method.equals("openInstanceFolder") || method.equals("instances:open-folder")) {
            openExternal(Paths.getInstanceDir(context, args.get(0).getAsString()));
            return true;
        }

        // ---- 备份（占位）----
        if (method.equals("listBackups") || method.equals("backups:list")) {
            return new JsonArray();
        }
        if (method.equals("createBackup") || method.equals("backups:create")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "backups not yet implemented on Android");
            return err;
        }
        if (method.equals("restoreBackup") || method.equals("backups:restore")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "backups not yet implemented on Android");
            return err;
        }
        if (method.equals("removeBackup") || method.equals("backups:remove")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "backups not yet implemented on Android");
            return err;
        }
        if (method.equals("openBackupsFolder") || method.equals("backups:open-folder")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "backups not yet implemented on Android");
            return err;
        }

        // ---- 崩溃日志（占位）----
        if (method.equals("listCrashes") || method.equals("crash:list")) {
            return new JsonArray();
        }
        if (method.equals("readCrash") || method.equals("crash:read")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "crash logs not yet implemented on Android");
            return err;
        }
        if (method.equals("diagnoseCrash") || method.equals("crash:diagnose")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "crash diagnosis not yet implemented on Android");
            return err;
        }
        if (method.equals("analyzeCrash") || method.equals("crash:analyze")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "crash analysis not yet implemented on Android");
            return err;
        }
        if (method.equals("openCrashFolder") || method.equals("crash:open-folder")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "crash folder not yet implemented on Android");
            return err;
        }

        // ---- 整合包导入 ----
        if (method.equals("inspectModpack") || method.equals("modpack:inspect")) {
            return ModpackInstaller.inspect(new File(args.get(0).getAsString()));
        }
        if (method.equals("importModpack") || method.equals("modpack:import")) {
            JsonObject options = args.get(0).getAsJsonObject();
            String zipPath = options.get("zipPath").getAsString();
            String instanceId = options.has("instanceId") && !options.get("instanceId").isJsonNull()
                    ? options.get("instanceId").getAsString() : null;
            boolean includeOptional = options.has("includeOptional")
                    && options.get("includeOptional").getAsBoolean();
            return ModpackInstaller.importPack(context, new File(zipPath), instanceId,
                    includeOptional, (percent, message) -> {
                        JsonObject evt = new JsonObject();
                        evt.addProperty("percent", percent);
                        evt.addProperty("message", message);
                        emit("modpack:progress", evt);
                    });
        }

        // ---- 模组冲突检测（占位）----
        if (method.equals("detectModConflicts") || method.equals("mods:detect-conflicts")) {
            return new JsonArray();
        }

        // ---- 实验室（占位）----
        if (method.equals("schematicOpen") || method.equals("lab:schematic-open")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "lab features not available on Android");
            return err;
        }
        if (method.equals("recipeGenerate") || method.equals("lab:recipe-generate")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "lab features not available on Android");
            return err;
        }
        if (method.equals("recipePreview") || method.equals("lab:recipe-preview")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "lab features not available on Android");
            return err;
        }
        if (method.equals("translateInspect") || method.equals("lab:translate-inspect")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "lab features not available on Android");
            return err;
        }
        if (method.equals("translateScanDir") || method.equals("lab:translate-scan-dir")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "lab features not available on Android");
            return err;
        }
        if (method.equals("translateExport") || method.equals("lab:translate-export")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "lab features not available on Android");
            return err;
        }
        if (method.equals("lanInfo") || method.equals("lab:lan-info")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "lan features not available on Android");
            return err;
        }
        if (method.equals("lanDetect") || method.equals("lab:lan-detect")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "lan features not available on Android");
            return err;
        }
        if (method.equals("lanAddress") || method.equals("lab:lan-address")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "lan features not available on Android");
            return err;
        }
        if (method.equals("openLabFolder") || method.equals("lab:open-folder")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "lab features not available on Android");
            return err;
        }

        // ---- 陶瓦联机 ----
        if (method.equals("terracottaGetState") || method.equals("terracotta:get-state")) {
            return terracottaService.getState();
        }
        if (method.equals("terracottaPlatform") || method.equals("terracotta:platform")) {
            return terracottaService.platformKey();
        }
        if (method.equals("terracottaCheckUpdate") || method.equals("terracotta:check-update")) {
            return terracottaService.checkForUpdate();
        }
        if (method.equals("terracottaDownload") || method.equals("terracotta:download")) {
            return terracottaService.download();
        }
        if (method.equals("terracottaStart") || method.equals("terracotta:start")) {
            return terracottaService.start(terracottaPayload(args));
        }
        if (method.equals("terracottaHost") || method.equals("terracotta:host")) {
            return terracottaService.host(terracottaPayload(args));
        }
        if (method.equals("terracottaJoin") || method.equals("terracotta:join")) {
            return terracottaService.join(terracottaPayload(args));
        }
        if (method.equals("terracottaSetConfig") || method.equals("terracotta:set-config")) {
            return terracottaService.setConfig(terracottaPayload(args));
        }
        if (method.equals("terracottaReset") || method.equals("terracotta:reset")) {
            return terracottaService.reset();
        }
        if (method.equals("terracottaStop") || method.equals("terracotta:stop")) {
            return terracottaService.stop();
        }
        if (method.equals("terracottaOpenFolder") || method.equals("terracotta:open-folder")) {
            return terracottaService.openFolder();
        }

        // ---- 启动器更新（内置 update.json）----
        if (method.equals("checkUpdate") || method.equals("updater:check")) {
            return updateService.check();
        }
        if (method.equals("downloadUpdate") || method.equals("updater:download")) {
            JsonObject payload = args.size() > 0 && args.get(0).isJsonObject()
                    ? args.get(0).getAsJsonObject() : new JsonObject();
            return updateService.download(payload);
        }
        if (method.equals("installUpdate") || method.equals("updater:install")) {
            String file = args.size() > 0 && args.get(0).isJsonPrimitive()
                    ? args.get(0).getAsString() : "";
            return updateService.install(file);
        }
        if (method.equals("cleanupUpdate") || method.equals("updater:cleanup")) {
            return new JsonObject();
        }
        if (method.equals("openUpdateFolder") || method.equals("updater:open-folder")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "launcher update not available on Android");
            return err;
        }

        // ---- AI 报错解读（占位）----
        if (method.equals("analyzeError") || method.equals("ai:analyze")) {
            JsonObject err = new JsonObject();
            err.addProperty("error", "AI analysis not available on Android");
            return err;
        }

        // ---- loader安装 ----
        if (method.equals("loaderInstall")) {
            String loader = args.get(0).getAsString();
            String loaderVer = args.get(1).getAsString();
            String gameVer = args.get(2).getAsString();
            VersionInstaller.InstallProgress progress = buildInstallProgress("installs:progress");
            LoaderInstaller.install(loader, loaderVer, gameVer, versionService, downloadService, progress);
            JsonObject loaderResult = new JsonObject();
            loaderResult.addProperty("loader", loader);
            loaderResult.addProperty("versionId", LoaderInstaller.buildVersionId(loader, loaderVer, gameVer));
            return loaderResult;
        }

        // 未找到匹配
        JsonObject unknown = new JsonObject();
        unknown.addProperty("error", "unknown method: " + method);
        return unknown;
    }

    private VersionInstaller.InstallProgress buildInstallProgress(String eventName) {
        return new VersionInstaller.InstallProgress() {
            @Override
            public void onProgress(int stage, int stageIndex, int percent, String message) {
                JsonObject evt = new JsonObject();
                evt.addProperty("stage", stage);
                evt.addProperty("stageIndex", stageIndex);
                evt.addProperty("percent", percent);
                evt.addProperty("message", message);
                emit(eventName, evt);
            }
        };
    }

    private boolean openExternal(String url) {
        try {
            android.content.Intent intent = new android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(url));
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private Object javaDetect() {
        JsonObject result = new JsonObject();
        result.addProperty("abi", ComponentManager.getAbi());
        JsonArray arr = new JsonArray();
        for (Integer m : ComponentManager.installedJreMajors(context)) {
            JsonObject item = new JsonObject();
            item.addProperty("version", m);
            item.addProperty("path", ComponentManager.getJreDir(context, m).getAbsolutePath());
            arr.add(item);
        }
        result.add("installed", arr);
        result.addProperty("nativeReady", ComponentManager.hasNativeLibs(context));
        return result;
    }

    private Object javaFindSuitable(int requiredVersion) {
        JsonObject result = new JsonObject();
        List<Integer> installed = ComponentManager.installedJreMajors(context);
        int picked = -1;
        if (installed.contains(requiredVersion)) {
            picked = requiredVersion;
        } else {
            for (Integer m : installed) {
                if (m >= requiredVersion && (picked < 0 || m < picked)) picked = m;
            }
        }
        if (picked < 0 && !installed.isEmpty()) {
            picked = installed.get(installed.size() - 1);
        }
        result.addProperty("found", picked > 0);
        result.addProperty("version", picked > 0 ? picked : requiredVersion);
        result.addProperty("requiredVersion", requiredVersion);
        result.addProperty("path", picked > 0
                ? ComponentManager.getJreDir(context, picked).getAbsolutePath() : "");
        return result;
    }

    private Object ensureJava(int majorVersion) {
        JsonObject result = new JsonObject();
        boolean installed = ComponentManager.isJreInstalled(context, majorVersion);
        result.addProperty("installed", installed);
        result.addProperty("version", majorVersion);
        result.addProperty("path", ComponentManager.getJreDir(context, majorVersion).getAbsolutePath());
        result.addProperty("nativeReady", ComponentManager.hasNativeLibs(context));
        result.addProperty("ready", installed && ComponentManager.hasNativeLibs(context));
        return result;
    }

    private void resolve(final String callbackId, final String data) {
        mainHandler.post(() -> webView.evaluateJavascript(
                "window.__bridgeResolve && window.__bridgeResolve('"
                        + callbackId + "', " + data + ")", null));
    }

    private void reject(final String callbackId, final String error) {
        mainHandler.post(() -> webView.evaluateJavascript(
                "window.__bridgeReject && window.__bridgeReject('"
                        + callbackId + "', " + gson.toJson(error) + ")", null));
    }

    /** 主动向 JS 推送事件 */
    public void emit(String event, Object data) {
        mainHandler.post(() -> webView.evaluateJavascript(
                "window.__bridgeEmit && window.__bridgeEmit('"
                        + event + "', " + gson.toJson(data) + ")",
                null));
    }

    private void emitGameState(boolean running) {
        JsonObject o = new JsonObject();
        o.addProperty("running", running);
        emit("launch:state", o);
    }

    /**
     * 从游戏界面返回启动器时调用：同步“结束运行”按钮显隐，并补发退出事件。
     */
    public void syncGameState() {
        boolean running = launchService.isRunning();
        emitGameState(running);
        if (lastGameRunning && !running) {
            JsonObject exit = new JsonObject();
            exit.addProperty("exitCode", 0);
            emit("game:exited", exit);
        }
        lastGameRunning = running;
    }

    public void destroy() {
        executor.shutdownNow();
    }

    /**
     * 返回 Loader manifest（简化版，硬编码常用版本）
     * 格式与 Tauri metadata_get_loader_versions 返回的 Manifest 一致：
     * { gameVersions: [{id, stable, loaders:[{id,url,branch}]}], versionGroups: [] }
     */
    private JsonObject buildLoaderManifest(String loader, String gameVersion) {
        JsonObject manifest = new JsonObject();
        JsonArray gameVersions = new JsonArray();

        // 为每个 Minecraft 版本构建 loaders
        List<String> mcVersions = Arrays.asList("26.3", "1.21.5", "1.21.4", "1.21.3", "1.21.2", "1.21.1", "1.21",
                "1.20.6", "1.20.5", "1.20.4", "1.20.3", "1.20.2", "1.20.1", "1.20",
                "1.19.4", "1.19.3", "1.19.2", "1.19.1", "1.19");

        // loader -> (minecraftVersion -> loaderVersion)
        Map<String, Map<String, String>> loaderVersions = new HashMap<>();

        // Forge versions
        Map<String, String> forgeMap = new HashMap<>();
        forgeMap.put("26.3",   "26.3.1");
        forgeMap.put("1.21.5", "53.0.0");
        forgeMap.put("1.21.4", "52.0.0");
        forgeMap.put("1.21.3", "51.0.0");
        forgeMap.put("1.21.2", "50.1.0");
        forgeMap.put("1.21.1", "49.1.0");
        forgeMap.put("1.21",   "49.0.0");
        forgeMap.put("1.20.6", "50.1.0");
        forgeMap.put("1.20.5", "49.1.0");
        forgeMap.put("1.20.4", "49.1.0");
        forgeMap.put("1.20.3", "49.0.0");
        forgeMap.put("1.20.2", "48.1.0");
        forgeMap.put("1.20.1", "47.2.0");
        forgeMap.put("1.20",   "46.0.0");
        forgeMap.put("1.19.4", "45.1.0");
        forgeMap.put("1.19.3", "44.1.0");
        forgeMap.put("1.19.2", "43.3.0");
        forgeMap.put("1.19.1", "42.0.0");
        forgeMap.put("1.19",   "41.0.0");
        loaderVersions.put("forge", forgeMap);

        // Fabric versions
        Map<String, String> fabricMap = new HashMap<>();
        fabricMap.put("26.3",   "0.17.0");
        fabricMap.put("1.21.5", "0.16.0");
        fabricMap.put("1.21.4", "0.15.11");
        fabricMap.put("1.21.3", "0.15.6");
        fabricMap.put("1.21.2", "0.15.1");
        fabricMap.put("1.21.1", "0.14.22");
        fabricMap.put("1.21",   "0.14.18");
        fabricMap.put("1.20.6", "0.14.22");
        fabricMap.put("1.20.5", "0.14.21");
        fabricMap.put("1.20.4", "0.16.0");
        fabricMap.put("1.20.3", "0.15.11");
        fabricMap.put("1.20.2", "0.15.6");
        fabricMap.put("1.20.1", "0.14.22");
        fabricMap.put("1.20",   "0.14.18");
        fabricMap.put("1.19.4", "0.14.10");
        fabricMap.put("1.19.3", "0.14.10");
        fabricMap.put("1.19.2", "0.14.9");
        fabricMap.put("1.19.1", "0.14.6");
        fabricMap.put("1.19",   "0.14.6");
        loaderVersions.put("fabric", fabricMap);

        // NeoForge versions
        Map<String, String> neoMap = new HashMap<>();
        neoMap.put("26.3",   "26.3.0");
        neoMap.put("1.21.5", "51.0.0");
        neoMap.put("1.21.4", "50.1.0");
        neoMap.put("1.21.3", "49.0.0");
        neoMap.put("1.21.2", "48.1.0");
        neoMap.put("1.21.1", "47.2.0");
        neoMap.put("1.21",   "46.0.0");
        neoMap.put("1.20.6", "50.1.0");
        neoMap.put("1.20.5", "49.1.0");
        neoMap.put("1.20.4", "50.1.0");
        neoMap.put("1.20.2", "48.1.0");
        neoMap.put("1.20.1", "47.2.0");
        neoMap.put("1.20",   "46.0.0");
        neoMap.put("1.19.4", "45.1.0");
        neoMap.put("1.19.2", "43.3.0");
        loaderVersions.put("neoforge", neoMap);
        loaderVersions.put("neo", neoMap); // alias

        String actualLoader = loader == null ? "" : loader.toLowerCase();
        Map<String, String> versions = loaderVersions.get(actualLoader);
        if (versions == null) {
            // 未知 loader，返回空 manifest
            manifest.add("gameVersions", new JsonArray());
            manifest.add("versionGroups", new JsonArray());
            return manifest;
        }

        for (String mcVer : mcVersions) {
            String loaderVer = versions.get(mcVer);
            if (gameVersion != null && !mcVer.equals(gameVersion)) continue;

            JsonObject gv = new JsonObject();
            gv.addProperty("id", mcVer);
            gv.addProperty("stable", true);

            JsonArray loaders = new JsonArray();
            if (loaderVer != null) {
                JsonObject lv = new JsonObject();
                lv.addProperty("id", loaderVer);
                lv.addProperty("url", "https://maven." + actualLoader + ".net/"
                        + actualLoader + "/" + loaderVer + "/"
                        + actualLoader + "-" + loaderVer + ".jar");
                lv.addProperty("branch", "release");
                loaders.add(lv);
            }
            gv.add("loaders", loaders);
            gameVersions.add(gv);
        }

        manifest.add("gameVersions", gameVersions);
        manifest.add("versionGroups", new JsonArray());
        return manifest;
    }
}
