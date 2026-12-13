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
