package com.smarttrader.micro10;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public class MainActivity extends Activity {

    private static final String PREFS_NAME = "smart_trader_prefs";
    private static final String CHANNEL_ID = "smart_trader_alerts";
    private static final int REQ_NOTIF = 1001;

    private WebView webView;
    private SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newFixedThreadPool(4);
    private final AtomicInteger notifId = new AtomicInteger(1);

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        createNotificationChannel();
        applySystemBarTheme();

        webView = new WebView(this);
        webView.setBackgroundColor(isDarkTheme() ? Color.parseColor("#0F172A") : Color.parseColor("#F4F6FA"));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            webView.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets sys = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                v.setPadding(sys.left, sys.top, sys.right, sys.bottom);
                return insets;
            });
        }

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setTextZoom(100);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");
        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
                if ("file".equals(scheme) || "about".equals(scheme) || "data".equals(scheme)) {
                    return false;
                }
                if ("https".equals(scheme) || "http".equals(scheme)) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (Exception ignored) {}
                }
                return true;
            }
        });

        setContentView(webView);
        webView.loadUrl("file:///android_asset/index.html");
    }

    private boolean isDarkTheme() {
        int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    private void applySystemBarTheme() {
        Window window = getWindow();
        if (window == null) return;
        boolean dark = isDarkTheme();
        int barColor = Color.parseColor(dark ? "#0F172A" : "#FFFFFF");
        window.setStatusBarColor(barColor);
        window.setNavigationBarColor(barColor);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            View decor = window.getDecorView();
            int flags = decor.getSystemUiVisibility();
            if (!dark) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            decor.setSystemUiVisibility(flags);
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "تنبيهات إشارات التداول",
                    NotificationManager.IMPORTANCE_HIGH
            );
            channel.setDescription("تنبيهات فورية عند تحقق إشارة تداول قوية أو تنفيذ صفقة");
            channel.enableVibration(true);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(channel);
        }
    }

    private void requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            }
        }
    }

    private void postJsCallback(String callbackId, JSONObject payload) {
        if (callbackId == null || callbackId.isEmpty()) return;
        String js = "window.__onAndroidResult && window.__onAndroidResult("
                + JSONObject.quote(callbackId) + ","
                + payload.toString() + ");";
        mainHandler.post(() -> {
            if (webView != null) webView.evaluateJavascript(js, null);
        });
    }

    private String readStream(InputStream stream) throws Exception {
        if (stream == null) return "";
        BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) sb.append(line).append('\n');
        reader.close();
        return sb.toString().trim();
    }

    private String hmacSha256Hex(String data, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] hash = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            String h = Integer.toHexString(0xff & b);
            if (h.length() == 1) hex.append('0');
            hex.append(h);
        }
        return hex.toString();
    }

    private String sanitizeBinanceBaseUrl(String baseUrl) {
        if (baseUrl != null && baseUrl.trim().equals("https://testnet.binance.vision")) {
            return "https://testnet.binance.vision";
        }
        return "https://api.binance.com";
    }

    private String sanitizeBinancePath(String path) {
        String p = path == null ? "" : path.trim();
        if (!p.startsWith("/api/v3/")) return "";
        return p;
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applySystemBarTheme();
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript("window.__onAndroidTheme && window.__onAndroidTheme(" + isDarkTheme() + ");", null);
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    public class AndroidBridge {

        @JavascriptInterface
        public boolean isAndroid() { return true; }

        @JavascriptInterface
        public boolean isDarkMode() { return isDarkTheme(); }

        @JavascriptInterface
        public void savePref(String key, String value) {
            prefs.edit().putString(key, value == null ? "" : value).apply();
        }

        @JavascriptInterface
        public String loadPref(String key) {
            return prefs.getString(key, "");
        }

        @JavascriptInterface
        public void showToast(String msg) {
            mainHandler.post(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show());
        }

        @JavascriptInterface
        public void requestNotifications() {
            mainHandler.post(MainActivity.this::requestNotifPermissionIfNeeded);
        }

        @JavascriptInterface
        public void setKeepScreenOn(boolean enabled) {
            mainHandler.post(() -> {
                if (enabled) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        public void notify(String title, String body) {
            mainHandler.post(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= 33 &&
                            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        requestNotifPermissionIfNeeded();
                        return;
                    }
                    Intent launchIntent = new Intent(MainActivity.this, MainActivity.class);
                    launchIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    PendingIntent pi = PendingIntent.getActivity(
                            MainActivity.this,
                            0,
                            launchIntent,
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                                    : PendingIntent.FLAG_UPDATE_CURRENT
                    );

                    Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                            ? new Notification.Builder(MainActivity.this, CHANNEL_ID)
                            : new Notification.Builder(MainActivity.this);

                    builder.setContentTitle(title)
                            .setContentText(body)
                            .setStyle(new Notification.BigTextStyle().bigText(body))
                            .setSmallIcon(R.mipmap.ic_launcher)
                            .setAutoCancel(true)
                            .setContentIntent(pi);

                    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                    if (nm != null) nm.notify(notifId.getAndIncrement(), builder.build());
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void shareCsv(String filename, String content) {
            mainHandler.post(() -> {
                try {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_SUBJECT, filename);
                    send.putExtra(Intent.EXTRA_TEXT, content);
                    startActivity(Intent.createChooser(send, "مشاركة سجل الصفقات"));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "تعذرت المشاركة", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void sendTelegram(String botToken, String chatId, String text, String callbackId) {
            executor.execute(() -> {
                JSONObject res = new JSONObject();
                HttpURLConnection conn = null;
                try {
                    String safeToken = botToken == null ? "" : botToken.trim();
                    String safeChat = chatId == null ? "" : chatId.trim();
                    if (safeToken.isEmpty() || safeChat.isEmpty()) {
                        res.put("ok", false);
                        res.put("error", "Bot Token أو Chat ID فارغ");
                        postJsCallback(callbackId, res);
                        return;
                    }
                    URL url = new URL("https://api.telegram.org/bot" + safeToken + "/sendMessage");
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setConnectTimeout(12000);
                    conn.setReadTimeout(12000);
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");

                    JSONObject body = new JSONObject();
                    body.put("chat_id", safeChat);
                    body.put("text", text == null ? "" : text);
                    body.put("disable_web_page_preview", true);

                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                    }

                    int code = conn.getResponseCode();
                    String raw = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
                    JSONObject parsed = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
                    boolean ok = code >= 200 && code < 300 && parsed.optBoolean("ok", false);
                    res.put("ok", ok);
                    res.put("status", code);
                    if (!ok) res.put("error", parsed.optString("description", "HTTP " + code));
                } catch (Exception e) {
                    try {
                        res.put("ok", false);
                        res.put("error", e.getMessage() == null ? "Network error" : e.getMessage());
                    } catch (Exception ignored) {}
                } finally {
                    if (conn != null) conn.disconnect();
                }
                postJsCallback(callbackId, res);
            });
        }

        @JavascriptInterface
        public void detectTelegramChat(String botToken, String callbackId) {
            executor.execute(() -> {
                JSONObject res = new JSONObject();
                HttpURLConnection conn = null;
                try {
                    String safeToken = botToken == null ? "" : botToken.trim();
                    if (safeToken.isEmpty()) {
                        res.put("ok", false);
                        res.put("error", "أدخل Bot Token أولاً");
                        postJsCallback(callbackId, res);
                        return;
                    }
                    URL url = new URL("https://api.telegram.org/bot" + safeToken + "/getUpdates?limit=10");
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(12000);
                    conn.setReadTimeout(12000);

                    int code = conn.getResponseCode();
                    String raw = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
                    JSONObject parsed = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
                    if (!parsed.optBoolean("ok", false)) {
                        res.put("ok", false);
                        res.put("error", parsed.optString("description", "HTTP " + code));
                        postJsCallback(callbackId, res);
                        return;
                    }
                    JSONArray updates = parsed.optJSONArray("result");
                    if (updates != null) {
                        for (int i = updates.length() - 1; i >= 0; i--) {
                            JSONObject u = updates.optJSONObject(i);
                            if (u == null) continue;
                            JSONObject msg = u.optJSONObject("message");
                            if (msg == null) msg = u.optJSONObject("channel_post");
                            if (msg == null) msg = u.optJSONObject("my_chat_member");
                            if (msg != null && msg.optJSONObject("chat") != null) {
                                JSONObject chat = msg.getJSONObject("chat");
                                res.put("ok", true);
                                res.put("chatId", String.valueOf(chat.getLong("id")));
                                String name = chat.optString("title",
                                        (chat.optString("first_name", "") + " " + chat.optString("last_name", "")).trim());
                                if (name.isEmpty()) name = chat.optString("username", "Telegram");
                                res.put("name", name);
                                postJsCallback(callbackId, res);
                                return;
                            }
                        }
                    }
                    res.put("ok", false);
                    res.put("error", "ما لقا حتى رسالة. افتح البوت ديالك فـ Telegram واضغط Start أو صيفط /start ومن بعد عاود المحاولة.");
                } catch (Exception e) {
                    try {
                        res.put("ok", false);
                        res.put("error", e.getMessage() == null ? "Network error" : e.getMessage());
                    } catch (Exception ignored) {}
                } finally {
                    if (conn != null) conn.disconnect();
                }
                postJsCallback(callbackId, res);
            });
        }

        @JavascriptInterface
        public void fetchKlines(String symbol, String interval, int limit, String callbackId) {
            fetchKlinesFrom(symbol, interval, limit, "https://api.binance.com", callbackId);
        }

        @JavascriptInterface
        public void fetchKlinesFrom(String symbol, String interval, int limit, String baseUrl, String callbackId) {
            executor.execute(() -> {
                JSONObject res = new JSONObject();
                HttpURLConnection conn = null;
                try {
                    String safeBase = sanitizeBinanceBaseUrl(baseUrl);
                    String qSym = URLEncoder.encode(symbol == null ? "BTCUSDT" : symbol.trim().toUpperCase(), "UTF-8");
                    String qInt = URLEncoder.encode(interval == null ? "15m" : interval.trim(), "UTF-8");
                    int safeLimit = Math.max(60, Math.min(500, limit));
                    URL url = new URL(safeBase + "/api/v3/klines?symbol=" + qSym + "&interval=" + qInt + "&limit=" + safeLimit);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(12000);
                    conn.setReadTimeout(12000);
                    conn.setRequestProperty("Accept", "application/json");

                    int code = conn.getResponseCode();
                    String raw = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
                    if (code >= 200 && code < 300 && raw.startsWith("[")) {
                        res.put("ok", true);
                        res.put("status", code);
                        res.put("data", raw);
                    } else {
                        String msg = "HTTP " + code;
                        try {
                            JSONObject err = new JSONObject(raw);
                            msg = err.optString("msg", msg);
                        } catch (Exception ignored) {}
                        res.put("ok", false);
                        res.put("status", code);
                        res.put("error", msg);
                    }
                } catch (Exception e) {
                    try {
                        res.put("ok", false);
                        res.put("error", e.getMessage() == null ? "Network error" : e.getMessage());
                    } catch (Exception ignored) {}
                } finally {
                    if (conn != null) conn.disconnect();
                }
                postJsCallback(callbackId, res);
            });
        }

        @JavascriptInterface
        public void fetchSymbolInfo(String symbol, String baseUrl, String callbackId) {
            executor.execute(() -> {
                JSONObject res = new JSONObject();
                HttpURLConnection conn = null;
                try {
                    String safeBase = sanitizeBinanceBaseUrl(baseUrl);
                    String qSym = URLEncoder.encode(symbol == null ? "BTCUSDT" : symbol.trim().toUpperCase(), "UTF-8");
                    URL url = new URL(safeBase + "/api/v3/exchangeInfo?symbol=" + qSym);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(12000);
                    conn.setReadTimeout(12000);

                    int code = conn.getResponseCode();
                    String raw = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
                    if (code >= 200 && code < 300) {
                        JSONObject root = new JSONObject(raw);
                        JSONArray syms = root.optJSONArray("symbols");
                        if (syms != null && syms.length() > 0) {
                            JSONObject s = syms.getJSONObject(0);
                            res.put("ok", true);
                            res.put("data", s.toString());
                        } else {
                            res.put("ok", false);
                            res.put("error", "الزوج غير متاح");
                        }
                    } else {
                        res.put("ok", false);
                        res.put("error", "HTTP " + code);
                    }
                } catch (Exception e) {
                    try {
                        res.put("ok", false);
                        res.put("error", e.getMessage() == null ? "Network error" : e.getMessage());
                    } catch (Exception ignored) {}
                } finally {
                    if (conn != null) conn.disconnect();
                }
                postJsCallback(callbackId, res);
            });
        }

        @JavascriptInterface
        public void binanceSigned(String baseUrl, String apiKey, String apiSecret,
                                  String method, String path, String queryParams, String callbackId) {
            executor.execute(() -> {
                JSONObject res = new JSONObject();
                HttpURLConnection conn = null;
                try {
                    String safeBase = sanitizeBinanceBaseUrl(baseUrl);
                    String safePath = sanitizeBinancePath(path);
                    String safeKey = apiKey == null ? "" : apiKey.trim();
                    String safeSec = apiSecret == null ? "" : apiSecret.trim();
                    String safeMethod = (method == null ? "GET" : method.trim().toUpperCase());
                    if (safePath.isEmpty()) {
                        res.put("ok", false);
                        res.put("error", "مسار API غير مسموح");
                        postJsCallback(callbackId, res);
                        return;
                    }
                    if (safeKey.isEmpty() || safeSec.isEmpty()) {
                        res.put("ok", false);
                        res.put("error", "أدخل API Key و API Secret أولاً");
                        postJsCallback(callbackId, res);
                        return;
                    }
                    if (!"GET".equals(safeMethod) && !"POST".equals(safeMethod) && !"DELETE".equals(safeMethod)) {
                        res.put("ok", false);
                        res.put("error", "Method غير مدعوم");
                        postJsCallback(callbackId, res);
                        return;
                    }

                    long ts = System.currentTimeMillis();
                    String qp = queryParams == null ? "" : queryParams.trim();
                    String payload = (qp.isEmpty() ? "" : qp + "&") + "recvWindow=10000&timestamp=" + ts;
                    String sig = hmacSha256Hex(payload, safeSec);
                    String fullQuery = payload + "&signature=" + sig;

                    URL url;
                    if ("POST".equals(safeMethod)) {
                        url = new URL(safeBase + safePath);
                    } else {
                        url = new URL(safeBase + safePath + "?" + fullQuery);
                    }

                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod(safeMethod);
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(15000);
                    conn.setRequestProperty("X-MBX-APIKEY", safeKey);
                    conn.setRequestProperty("Accept", "application/json");

                    if ("POST".equals(safeMethod)) {
                        conn.setDoOutput(true);
                        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                        try (OutputStream os = conn.getOutputStream()) {
                            os.write(fullQuery.getBytes(StandardCharsets.UTF_8));
                        }
                    }

                    int code = conn.getResponseCode();
                    String raw = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
                    if (code >= 200 && code < 300) {
                        res.put("ok", true);
                        res.put("status", code);
                        res.put("data", raw);
                    } else {
                        String msg = "HTTP " + code;
                        try {
                            JSONObject err = new JSONObject(raw);
                            msg = err.optString("msg", msg) + " (" + err.optInt("code", code) + ")";
                        } catch (Exception ignored) {}
                        res.put("ok", false);
                        res.put("status", code);
                        res.put("error", msg);
                    }
                } catch (Exception e) {
                    try {
                        res.put("ok", false);
                        res.put("error", e.getMessage() == null ? "Network error" : e.getMessage());
                    } catch (Exception ignored) {}
                } finally {
                    if (conn != null) conn.disconnect();
                }
                postJsCallback(callbackId, res);
            });
        }
    }
}
