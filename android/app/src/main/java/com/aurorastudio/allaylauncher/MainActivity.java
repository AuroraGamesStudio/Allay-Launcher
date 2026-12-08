package com.aurorastudio.allaylauncher;

import android.Manifest;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import org.lwjgl.glfw.CallbackBridge;

import java.io.File;

public class MainActivity extends AppCompatActivity {

    /** 供 libpojavexec 的 CallbackBridge 访问剪贴板 */
    public static volatile ClipboardManager GLOBAL_CLIPBOARD;
    /** 供静态回调（如打开外链）使用的应用上下文 */
    private static volatile Context sAppContext;

    private WebView webView;
    private JsBridge jsBridge;
    private FrameLayout rootLayout;
    /** 从游戏内切回时要打开的面板（如 lab 的陶瓦联机） */
    private String pendingPanel;
    private static final int REQUEST_STORAGE = 1001;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        GLOBAL_CLIPBOARD = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        sAppContext = getApplicationContext();

        // 读取用户自定义的游戏目录（settings.json 的 minecraftRoot）
        Paths.loadCustomRoot(this);

        // 请求存储权限
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.R) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE,
                                Manifest.permission.READ_EXTERNAL_STORAGE},
                        REQUEST_STORAGE);
            }
        }

        rootLayout = new FrameLayout(this);
        webView = new WebView(this);
        rootLayout.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(rootLayout);

        // 允许通过 adb forward + CDP 调试 WebView（Debug 包用）
        WebView.setWebContentsDebuggingEnabled(true);

        configureWebView();

        jsBridge = new JsBridge(this, webView);
        webView.addJavascriptInterface(jsBridge, "AndroidBridge");

        // 加载前端：开发时用 dev server，生产时用 assets
        // 切换注释即可
        String url = "file:///android_asset/web/index.html";
        // String url = "http://10.0.2.2:5173"; // 模拟器访问宿主机
        webView.loadUrl(url);

        String panel = getIntent().getStringExtra("openPanel");
        if (panel != null) pendingPanel = panel;
        handleImportIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String panel = intent.getStringExtra("openPanel");
        if (panel != null) {
            pendingPanel = panel;
            emitOpenPanel();
        }
        handleImportIntent(intent);
    }

    /**
     * 用 Allay 打开 .mrpack / .zip 整合包时，直接后台导入并提示进度。
     * 这样即使工具箱弹窗在部分设备上无法点击，整合包导入仍然可用。
     */
    private void handleImportIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return;
        Uri uri = intent.getData();
        if (uri == null) return;
        new Thread(() -> {
            File local = null;
            try {
                local = copyImportUriToCache(uri);
                runOnUiThread(() -> Toast.makeText(this,
                        "正在导入整合包…", Toast.LENGTH_LONG).show());
                com.google.gson.JsonObject result = ModpackInstaller.importPack(
                        this, local, null, false, (percent, message) -> {
                            if (percent == 100 || percent % 20 == 0) {
                                runOnUiThread(() -> Toast.makeText(this,
                                        message, Toast.LENGTH_SHORT).show());
                            }
                        });
                String instanceId = result.has("instanceId")
                        ? result.get("instanceId").getAsString() : "";
                runOnUiThread(() -> {
                    Toast.makeText(this, "整合包导入完成: " + instanceId,
                            Toast.LENGTH_LONG).show();
                    if (webView != null) webView.reload();
                });
            } catch (Throwable t) {
                Log.e("ModpackImport", "导入失败", t);
                runOnUiThread(() -> Toast.makeText(this,
                        "整合包导入失败: " + t.getMessage(), Toast.LENGTH_LONG).show());
            } finally {
                if (local != null) {
                    //noinspection ResultOfMethodCallIgnored
                    local.delete();
                }
            }
        }, "modpack-import").start();
    }

    private File copyImportUriToCache(Uri uri) throws Exception {
        File out = new File(getCacheDir(), "import-modpack.mrpack");
        try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new Exception("无法读取整合包文件");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) fos.write(buf, 0, n);
            }
        }
        return out;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        FilePicker.onActivityResult(this, requestCode, resultCode, data);
    }

    @Override
    protected void onResume() {
        super.onResume();
        emitOpenPanel();
        // 从游戏界面返回时同步运行状态（“结束运行”按钮 / 退出事件）
        if (jsBridge != null) jsBridge.syncGameState();
        // VPN 授权对话框关闭后自动重试陶瓦联机操作
        TerracottaService.get(this).onAppResumed();
    }

    private void emitOpenPanel() {
        if (pendingPanel == null || jsBridge == null) return;
        String panel = pendingPanel;
        pendingPanel = null;
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        o.addProperty("panel", panel);
        jsBridge.emit("ui:open-panel", o);
    }

    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setMediaPlaybackRequiresUserGesture(false);

        // 关闭 Android 系统默认的焦点高亮（点击 WebView 时出现的蓝色描边框）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.setDefaultFocusHighlightEnabled(false);
        }

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                // 注入桥接初始化脚本
                view.evaluateJavascript(
                        "window.__bridgeReady && window.__bridgeReady()", null);
                // 拦截 Vue Router 导航：覆盖 history.pushState，将所有内部路由转为 file:// 完整路径
                view.evaluateJavascript(
                        "(function(){" +
                        "  var baseUrl = location.href.split('#')[0].split('?')[0];" +
                        "  var origPush = history.pushState;" +
                        "  history.pushState = function(state, title, url) {" +
                        "    if (url && url.charAt(0)==='/') {" +
                        "      window.location.href = 'file:///android_asset/web/index.html#' + encodeURIComponent(url);" +
                        "    } else {" +
                        "      origPush.call(history, state, title, url);" +
                        "    }" +
                        "  };" +
                        "  var origAssign = location.__assign || location.assign;" +
                        "  location.assign = function(u) {" +
                        "    if (u && u.charAt(0)==='/') {" +
                        "      window.location.href = 'file:///android_asset/web/index.html#' + encodeURIComponent(u);" +
                        "      return;" +
                        "    }" +
                        "    origAssign.call(location, u);" +
                        "  };" +
                        "  window.onerror = function(msg) { console.log('[Bridge] error:', msg); return false; };" +
                        "  console.log('[Bridge] 导航拦截已注入');" +
                        "})()", null);
                // 修复 WinUIonWeb AnimatedIcon（ComboBox 下拉箭头）在 Android WebView 上卡死：
                // 它为 RTL 镜像监听自身及祖先的 dir/class/style，回调自增 revision 触发重渲染，
                // 重渲染又会改写 style，MutationObserver 微任务因此无限自触发，页面永久无响应。
                // 这里把该观察器收窄为只监听 dir（真正的文字方向变化），class/style 不再触发。
                view.evaluateJavascript(
                        "(function(){" +
                        "  if (window.__animatedIconObserverPatched) return;" +
                        "  window.__animatedIconObserverPatched = true;" +
                        "  var Native = window.MutationObserver;" +
                        "  if (!Native) return;" +
                        "  function Patched(callback) {" +
                        "    var native = new Native(callback);" +
                        "    var observe = native.observe.bind(native);" +
                        "    native.observe = function (target, options) {" +
                        "      if (options && Array.isArray(options.attributeFilter) && options.attributeFilter.length === 3" +
                        "          && options.attributeFilter.indexOf('dir') >= 0" +
                        "          && options.attributeFilter.indexOf('class') >= 0" +
                        "          && options.attributeFilter.indexOf('style') >= 0) {" +
                        "        options = Object.assign({}, options, { attributeFilter: ['dir'] });" +
                        "      }" +
                        "      return observe(target, options);" +
                        "    };" +
                        "    return native;" +
                        "  }" +
                        "  window.MutationObserver = Patched;" +
                        "  console.log('[Bridge] AnimatedIcon 方向观察器已修复');" +
                        "})()", null);
                // 全局 fetch 拦截：只对非 loader 请求加超时保护
                // 注意：loader 拦截由 index.html 中先执行的 script 负责，此处不再重复拦截
                view.evaluateJavascript(
                        "(function(){" +
                        "  var _fetch = window.fetch;" +
                        "  var GLOBAL_TIMEOUT = 5000;" +
                        "  window.fetch = function(url, init) {" +
                        "    if (typeof url !== 'string') return _fetch.apply(this, arguments);" +
                        "    console.log('[Bridge] fetch:', url.substring(0,120));" +
                        // 其他请求加全局超时保护
                        "    var controller = new AbortController();" +
                        "    var timer = setTimeout(function(){ controller.abort(); }, GLOBAL_TIMEOUT);" +
                        "    var args = arguments;" +
                        "    return _fetch.apply(this, [url, Object.assign({}, init || {}, {signal: controller.signal})])" +
                        "      .then(function(resp){ console.log('[Bridge] fetch 成功:', resp.status); return resp; })" +
                        "      .catch(function(err){ console.log('[Bridge] fetch 失败/超时:', err.message); throw err; })" +
                        "      .finally(function(){ clearTimeout(timer); });" +
                        "  };" +
                        "  console.log('[Bridge] fetch 超时保护已注入，timeout='+GLOBAL_TIMEOUT+'ms');" +
                        "})()", null);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                // 拦截所有导航请求
                if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("file://")) {
                    view.loadUrl(url);
                    return true;
                }
                return super.shouldOverrideUrlLoading(view, url);
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                Log.d("WebView", "[" + cm.messageLevel() + "] " + cm.message());
                return true;
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (jsBridge != null) jsBridge.destroy();
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }

    /** 供 CallbackBridge 打开外部链接 */
    public static void openLink(Context ctx, String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    /** 供 CallbackBridge 打开外部链接（无 Context 版本） */
    public static void openLink(String url) {
        Context ctx = sAppContext;
        if (ctx == null || url == null) return;
        if (!url.startsWith("http://") && !url.startsWith("https://")) return;
        openLink(ctx, url);
    }


    /**
     * JRE 下载进度回调（由 PojavLauncher 调用）。
     * @param percent -1=失败, 0-100=进度百分比
     */
    public void onJreProgress(int percent) {
        if (jsBridge != null) {
            String msg = percent < 0 ? "JRE下载失败" :
                    (percent >= 100 ? "JRE下载完成" : "正在下载JRE " + percent + "%");
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("percent", percent);
            o.addProperty("message", msg);
            jsBridge.emit("jre:progress", o);
        }
    }

    /**
     * JRE 下载文本进度回调（由 PojavLauncher 调用）。
     */
    public void onJreProgress(String message) {
        if (jsBridge != null) {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("percent", -1);
            o.addProperty("message", message);
            jsBridge.emit("jre:progress", o);
        }
    }
}
