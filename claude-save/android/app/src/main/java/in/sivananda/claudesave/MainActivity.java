package in.sivananda.claudesave;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.provider.Settings;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;
import java.util.Collections;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final long MAX_MEDIA = 40L * 1024 * 1024;
    private WebView web;
    private File filesDir;
    private String pendingShare = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        filesDir = new File(getCacheDir(), "files");
        filesDir.mkdirs();
        long cutoff = System.currentTimeMillis() - 24L * 3600 * 1000;
        File[] old = filesDir.listFiles();
        if (old != null) for (File f : old) if (f.lastModified() < cutoff) f.delete();

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .addPathHandler("/files/", new WebViewAssetLoader.InternalStoragePathHandler(this, filesDir))
                .build();

        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return loader.shouldInterceptRequest(r.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (HOST.equals(r.getUrl().getHost())) return false;
                startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl()));
                return true;
            }
        });
        setContentView(web);
        publishShareShortcut();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        handle(getIntent());
        web.loadUrl("https://" + HOST + "/assets/index.html");
    }

    /** Puts Claude Save in the top row of the Android Share menu (Direct Share). */
    private void publishShareShortcut() {
        try {
            ShortcutInfoCompat sc = new ShortcutInfoCompat.Builder(this, "claude-save-share")
                    .setShortLabel("Claude Save")
                    .setLongLabel("Save to Claude Save")
                    .setIcon(IconCompat.createWithResource(this, R.mipmap.ic_launcher))
                    .setLongLived(true)
                    .setCategories(Collections.singleton("in.sivananda.claudesave.category.SAVE"))
                    .setIntent(new Intent(this, MainActivity.class).setAction(Intent.ACTION_VIEW))
                    .build();
            ShortcutManagerCompat.pushDynamicShortcut(this, sc);
        } catch (Exception ignored) {
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        web.evaluateJavascript("window.onBack ? window.onBack() : false", v -> {
            if (!"true".equals(v)) finish();
        });
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handle(i);
        web.evaluateJavascript("window.onShare && window.onShare()", null);
    }

    @SuppressWarnings("deprecation")
    private void handle(Intent i) {
        if (i == null) return;
        boolean many = Intent.ACTION_SEND_MULTIPLE.equals(i.getAction());
        if (!many && !Intent.ACTION_SEND.equals(i.getAction())) return;
        try {
            JSONObject o = new JSONObject();
            o.put("text", i.getStringExtra(Intent.EXTRA_TEXT));
            o.put("subject", i.getStringExtra(Intent.EXTRA_SUBJECT));
            java.util.ArrayList<Uri> uris = new java.util.ArrayList<>();
            if (many) {
                java.util.ArrayList<Uri> l = Build.VERSION.SDK_INT >= 33
                        ? i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class)
                        : i.<Uri>getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (l != null) uris.addAll(l);
            } else {
                Uri u = Build.VERSION.SDK_INT >= 33
                        ? i.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class)
                        : (Uri) i.getParcelableExtra(Intent.EXTRA_STREAM);
                if (u != null) uris.add(u);
            }
            org.json.JSONArray images = new org.json.JSONArray();
            int n = 0;
            for (Uri u : uris) {
                if (n >= 12) break;
                String mime = getContentResolver().getType(u);
                if (mime == null) mime = i.getType();
                File out = new File(filesDir, "shared_" + System.currentTimeMillis() + "_" + (n++) + ext(mime));
                try (InputStream in = getContentResolver().openInputStream(u); OutputStream os = new FileOutputStream(out)) {
                    pipe(in, os, MAX_MEDIA);
                }
                if (mime != null && mime.startsWith("image/")) {
                    images.put(out.getName());
                } else if (!o.has("file")) {
                    o.put("file", out.getName());
                    o.put("mime", mime);
                }
            }
            if (images.length() > 0) o.put("images", images);
            pendingShare = o.toString();
        } catch (Exception e) {
            pendingShare = "";
        }
    }

    private static String ext(String mime) {
        if (mime == null) return ".mp4";
        if (mime.startsWith("image/")) return mime.contains("png") ? ".png" : mime.contains("webp") ? ".webp" : ".jpg";
        if (mime.contains("webm")) return ".webm";
        if (mime.contains("quicktime")) return ".mov";
        if (mime.startsWith("audio/")) return mime.contains("mpeg") ? ".mp3" : mime.contains("ogg") ? ".ogg" : ".m4a";
        return ".mp4";
    }

    private static void pipe(InputStream in, OutputStream out, long max) throws Exception {
        byte[] buf = new byte[16384];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > max) throw new Exception("File too large");
            out.write(buf, 0, n);
        }
    }

    private void reply(final int id, final boolean ok, final String payload) {
        runOnUiThread(() -> web.evaluateJavascript(
                "window.__cb(" + id + "," + ok + "," + JSONObject.quote(payload) + ")", null));
    }

    private HttpURLConnection open(String url, String ua) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", ua);
        c.setRequestProperty("Accept-Language", "en-GB,en;q=0.9");
        c.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        c.setRequestProperty("Upgrade-Insecure-Requests", "1");
        return c;
    }

    private class Bridge {
        @JavascriptInterface
        public String getShare() {
            String s = pendingShare;
            pendingShare = "";
            return s;
        }

        @JavascriptInterface
        public void fetchText(final int id, final String url, final String ua) {
            new Thread(() -> {
                try {
                    HttpURLConnection c = open(url, ua);
                    int code = c.getResponseCode();
                    if (code >= 400) throw new Exception("The site answered " + code);
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    try (InputStream in = c.getInputStream()) {
                        pipe(in, bo, 3L * 1024 * 1024);
                    } catch (Exception e) {
                        if (bo.size() == 0) throw e;
                    }
                    reply(id, true, bo.toString("UTF-8"));
                } catch (Exception e) {
                    reply(id, false, String.valueOf(e.getMessage()));
                }
            }).start();
        }

        // Some sites refuse plain requests (403). A hidden browser view loads the page the way Chrome would.
        @JavascriptInterface
        public void fetchRendered(final int id, final String url) {
            runOnUiThread(() -> {
                final WebView w = new WebView(MainActivity.this);
                final boolean[] done = {false};
                final int[] tries = {0};
                final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                final Runnable[] grab = new Runnable[1];
                final Runnable fail = () -> {
                    if (done[0]) return;
                    done[0] = true;
                    w.destroy();
                    reply(id, false, "The page did not open");
                };
                grab[0] = () -> {
                    if (done[0]) return;
                    w.evaluateJavascript("(function(){return document.title+'\\n'+document.documentElement.outerHTML})()", v -> {
                        if (done[0]) return;
                        String html = "";
                        try { html = String.valueOf(new org.json.JSONTokener(v).nextValue()); } catch (Exception e) { }
                        String head = html.length() > 300 ? html.substring(0, 300) : html;
                        boolean waiting = head.contains("Just a moment") || head.contains("Checking your browser") || html.length() < 2000;
                        if (waiting && tries[0]++ < 5) { h.postDelayed(grab[0], 2500); return; }
                        done[0] = true;
                        w.destroy();
                        if (waiting) reply(id, false, "The site blocked the app");
                        else reply(id, true, html.length() > 3000000 ? html.substring(0, 3000000) : html);
                    });
                };
                WebSettings ws = w.getSettings();
                ws.setJavaScriptEnabled(true);
                ws.setDomStorageEnabled(true);
                ws.setLoadsImagesAutomatically(false);
                ws.setMediaPlaybackRequiresUserGesture(true);
                w.setWebViewClient(new WebViewClient() {
                    @Override
                    public void onPageFinished(WebView view, String u) {
                        h.removeCallbacks(grab[0]);
                        h.postDelayed(grab[0], 1500);
                    }
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest r) {
                        String sc = r.getUrl().getScheme();
                        return sc == null || !(sc.equals("http") || sc.equals("https"));
                    }
                });
                h.postDelayed(fail, 30000);
                w.loadUrl(url);
            });
        }

        // Optional sign-in, so the hidden browser view sees reels the way the user's own browser does. Cookies stay in this app.
        @JavascriptInterface
        public void openLogin(final String url) {
            runOnUiThread(() -> {
                final android.app.Dialog d = new android.app.Dialog(MainActivity.this, android.R.style.Theme_DeviceDefault_NoActionBar);
                final WebView w = new WebView(MainActivity.this);
                w.getSettings().setJavaScriptEnabled(true);
                w.getSettings().setDomStorageEnabled(true);
                w.setWebViewClient(new WebViewClient());
                android.widget.LinearLayout col = new android.widget.LinearLayout(MainActivity.this);
                col.setOrientation(android.widget.LinearLayout.VERTICAL);
                col.setBackgroundColor(Color.BLACK);
                android.widget.Button close = new android.widget.Button(MainActivity.this);
                close.setText("Done");
                close.setAllCaps(false);
                close.setTextColor(Color.parseColor("#D97757"));
                close.setBackgroundColor(Color.BLACK);
                col.addView(close, new android.widget.LinearLayout.LayoutParams(-1, -2));
                col.addView(w, new android.widget.LinearLayout.LayoutParams(-1, 0, 1f));
                close.setOnClickListener(v -> d.dismiss());
                d.setOnDismissListener(x -> {
                    android.webkit.CookieManager.getInstance().flush();
                    w.destroy();
                    web.evaluateJavascript("window.onLogin && window.onLogin()", null);
                });
                d.setContentView(col);
                d.show();
                w.loadUrl(url);
            });
        }

        @JavascriptInterface
        public boolean signedIn(String url) {
            try {
                String c = android.webkit.CookieManager.getInstance().getCookie(url);
                return c != null && c.contains("sessionid=");
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void signOut() {
            runOnUiThread(() -> {
                android.webkit.CookieManager.getInstance().removeAllCookies(null);
                android.webkit.CookieManager.getInstance().flush();
            });
        }

        // Deletes downloaded media that no save still needs.
        @JavascriptInterface
        public void cleanFiles(final String keepJson) {
            new Thread(() -> {
                try {
                    java.util.HashSet<String> keep = new java.util.HashSet<>();
                    org.json.JSONArray a = new org.json.JSONArray(keepJson);
                    for (int k = 0; k < a.length(); k++) keep.add(a.getString(k));
                    File[] fs = filesDir.listFiles();
                    long old = System.currentTimeMillis() - 10 * 60 * 1000;
                    if (fs != null) for (File f : fs) if (!keep.contains(f.getName()) && f.lastModified() < old) f.delete();
                } catch (Exception e) { }
            }).start();
        }

        @JavascriptInterface
        public void postJson(final int id, final String url, final String body, final String ua) {
            new Thread(() -> {
                try {
                    HttpURLConnection c = open(url, ua);
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/json");
                    try (OutputStream os = c.getOutputStream()) { os.write(body.getBytes("UTF-8")); }
                    int code = c.getResponseCode();
                    if (code >= 400) throw new Exception("The site answered " + code);
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    try (InputStream in = c.getInputStream()) { pipe(in, bo, 3L * 1024 * 1024); }
                    reply(id, true, bo.toString("UTF-8"));
                } catch (Exception e) {
                    reply(id, false, String.valueOf(e.getMessage()));
                }
            }).start();
        }

        // Opens a reel in a hidden browser view, lets it start playing, and notes the address of the video it loads.
        @JavascriptInterface
        public void sniffMedia(final int id, final String url) {
            runOnUiThread(() -> {
                final WebView w = new WebView(MainActivity.this);
                final java.util.Set<String> found = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<String>());
                final boolean[] done = {false};
                final long[] firstAt = {0};
                final int[] ticks = {0};
                final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                final Runnable[] poll = new Runnable[1];
                final String play = "(function(){try{document.querySelectorAll('video').forEach(function(v){v.muted=true;try{v.play()}catch(e){}});"
                        + "var b=document.querySelector('[aria-label=Play],[aria-label*=Play],.videoSpritePlayButton,[role=button]');if(b)b.click();}catch(e){}})()";
                final String read = "(function(){var o=[];try{document.querySelectorAll('video,source').forEach(function(v){var s=v.currentSrc||v.src;if(s&&s.indexOf('http')==0)o.push(s)});"
                        + "var B=String.fromCharCode(92),Q=String.fromCharCode(34);var t=document.documentElement.innerHTML.split(B+B+'/').join('/').split(B+'/').join('/').split(B+B+'u0026').join('&').split(B+'u0026').join('&').split('&amp;').join('&').split(B+Q).join(Q);"
                        + "var re=new RegExp('video_url'+Q+':'+Q+'(https:[^'+Q+']+)','g'),m;while((m=re.exec(t)))o.push(m[1]);}catch(e){}return JSON.stringify(o)})()";
                final Runnable finish = () -> {
                    if (done[0]) return;
                    done[0] = true;
                    w.evaluateJavascript(read, v -> {
                        org.json.JSONArray out = new org.json.JSONArray();
                        java.util.LinkedHashSet<String> all = new java.util.LinkedHashSet<>();
                        try {
                            org.json.JSONArray a = new org.json.JSONArray(String.valueOf(new org.json.JSONTokener(v).nextValue()));
                            for (int k = 0; k < a.length(); k++) all.add(a.getString(k));
                        } catch (Exception e) { }
                        synchronized (found) { all.addAll(found); }
                        for (String u : all) out.put(u.replaceAll("[&?]byte(start|end)=\\d+", ""));
                        try { ((android.view.ViewGroup) w.getParent()).removeView(w); } catch (Exception e) { }
                        w.destroy();
                        reply(id, out.length() > 0, out.length() > 0 ? out.toString() : "No video found on the page");
                    });
                };
                poll[0] = () -> {
                    if (done[0]) return;
                    ticks[0]++;
                    if (ticks[0] == 2 || ticks[0] == 5) w.evaluateJavascript(play, null);
                    boolean have = !found.isEmpty();
                    if (have && firstAt[0] == 0) firstAt[0] = System.currentTimeMillis();
                    if ((have && System.currentTimeMillis() - firstAt[0] > 2500) || ticks[0] > 16) { finish.run(); return; }
                    h.postDelayed(poll[0], 1000);
                };
                WebSettings ws = w.getSettings();
                ws.setJavaScriptEnabled(true);
                ws.setDomStorageEnabled(true);
                ws.setMediaPlaybackRequiresUserGesture(false);
                ws.setLoadsImagesAutomatically(false);
                w.setWebViewClient(new WebViewClient() {
                    @Override
                    public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest r) {
                        String u = r.getUrl().toString();
                        if (u.startsWith("http") && (u.contains(".mp4") || u.contains(".m4a") || u.contains("/videoplayback"))) found.add(u);
                        return null;
                    }
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest r) {
                        String sc = r.getUrl().getScheme();
                        return sc == null || !(sc.equals("http") || sc.equals("https"));
                    }
                });
                w.setAlpha(0.01f);
                addContentView(w, new android.view.ViewGroup.LayoutParams(320, 480));
                w.setTranslationX(-4000f);
                h.postDelayed(poll[0], 1000);
                w.loadUrl(url);
            });
        }

        @JavascriptInterface
        public void download(final int id, final String url) {
            new Thread(() -> {
                try {
                    HttpURLConnection c = open(url, "Mozilla/5.0 (Linux; Android 14; Pixel 7) Chrome/124 Mobile Safari/537.36");
                    if (c.getResponseCode() >= 400) throw new Exception("Download refused");
                    String mime = c.getContentType();
                    if (mime != null) mime = mime.split(";")[0].trim();
                    File out = new File(filesDir, "media_" + System.currentTimeMillis() + ext(mime));
                    try (InputStream in = c.getInputStream(); OutputStream os = new FileOutputStream(out)) {
                        pipe(in, os, MAX_MEDIA);
                    }
                    JSONObject o = new JSONObject();
                    o.put("name", out.getName());
                    o.put("mime", mime);
                    reply(id, true, o.toString());
                } catch (Exception e) {
                    reply(id, false, String.valueOf(e.getMessage()));
                }
            }).start();
        }

        @JavascriptInterface
        public void copy(String text) {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("Claude Save", text));
        }

        @JavascriptInterface
        public void shareText(String text) {
            Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
            startActivity(Intent.createChooser(i, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }

        @JavascriptInterface
        public void openUrl(String url) {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }

        @JavascriptInterface
        public void haptic() {
            runOnUiThread(() -> web.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP));
        }

        @JavascriptInterface
        public String paste() {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData d = cm.getPrimaryClip();
                return d != null && d.getItemCount() > 0 ? String.valueOf(d.getItemAt(0).coerceToText(MainActivity.this)) : "";
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public boolean notificationsAllowed() {
            return NotificationManagerCompat.from(MainActivity.this).areNotificationsEnabled();
        }

        @JavascriptInterface
        public void openAppSettings() {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }

        @JavascriptInterface
        public void testShare() {
            Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "https://www.instagram.com/reel/claude-save-test/");
            startActivity(Intent.createChooser(i, "Share to Claude Save"));
        }

        @JavascriptInterface
        public void keepAlive(final boolean on) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(MainActivity.this, KeepAliveService.class);
                    if (on) startForegroundService(i); else stopService(i);
                } catch (Exception ignored) {
                }
            });
        }

        @JavascriptInterface
        public void back() {
            runOnUiThread(() -> moveTaskToBack(true));
        }
    }
}
