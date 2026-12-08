package com.clonemgr.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Hosts the Clone Manager module's WebUI and provides the small part of the
 * KernelSU "ksu" JavaScript API that the UI uses. Only the module's own
 * clonectl.sh can be run as root through this bridge.
 */
public class MainActivity extends Activity {
    static final String MOD = "/data/adb/modules/clonemgr";
    static final String CTL = MOD + "/clonectl.sh";
    static final String HOST = "cm.local";
    static final Pattern ARG = Pattern.compile("^[A-Za-z0-9_.+/=-]+$");
    static final Pattern CB = Pattern.compile("^[A-Za-z0-9_]+$");
    static final Pattern PKG = Pattern.compile("^[A-Za-z0-9_.]+$");

    private WebView web;
    private final ExecutorService pool = Executors.newCachedThreadPool();

    static final class Out { int code; String out = ""; String err = ""; byte[] raw; }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.addJavascriptInterface(new Bridge(), "ksu");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                Log.w("CloneMgr", m.message() + " @" + m.sourceId() + ":" + m.lineNumber());
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedHttpError(WebView v, WebResourceRequest r, WebResourceResponse e) {
                Log.w("CloneMgr", "HTTP " + e.getStatusCode() + " " + r.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !HOST.equals(r.getUrl().getHost());
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("ksu".equals(u.getScheme()) && "icon".equals(u.getHost())) {
                    String p = u.getPath() == null ? "" : u.getPath().substring(1);
                    return icon(p);
                }
                if (HOST.equals(u.getHost())) return serve(u);
                return reply(403, "text/plain", "blocked".getBytes(StandardCharsets.UTF_8));
            }
        });
        pool.execute(() -> {
            boolean ok;
            try { ok = runSu("test -f '" + CTL + "'", false).code == 0; }
            catch (Exception e) { ok = false; }
            final boolean found = ok;
            web.post(() -> {
                if (found) web.loadUrl("https://" + HOST + "/index.html");
                else web.loadDataWithBaseURL(null,
                    "<html dir='rtl'><body style='font-family:sans-serif;padding:24px'>"
                    + "<h3>ماژول Clone Manager پیدا نشد</h3>"
                    + "<p>ماژول را در Magisk نصب کنید، ریبوت کنید و به این برنامه دسترسی روت بدهید.</p>"
                    + "<p dir='ltr'>Install the Clone Manager module, reboot, and grant root to this app.</p>"
                    + "</body></html>", "text/html", "utf-8", null);
            });
        });
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        super.onDestroy();
    }

    /* ---------- root shell ---------- */
    static Out runSu(String cmd, boolean binary) throws Exception {
        Process p = new ProcessBuilder("su", "-c", cmd).start();
        p.getOutputStream().close();
        final ByteArrayOutputStream err = new ByteArrayOutputStream();
        Thread t = new Thread(() -> copy(p.getErrorStream(), err));
        t.start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        copy(p.getInputStream(), out);
        Out o = new Out();
        o.code = p.waitFor();
        t.join();
        o.raw = out.toByteArray();
        if (!binary) {
            o.out = new String(o.raw, StandardCharsets.UTF_8);
            o.err = new String(err.toByteArray(), StandardCharsets.UTF_8);
        }
        return o;
    }

    static void copy(InputStream in, OutputStream out) {
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        } catch (Exception ignored) {
        } finally {
            try { in.close(); } catch (Exception ignored) { }
        }
    }

    /** Only "sh <module clonectl.sh> <safe args>" is ever allowed. */
    static String build(List<String> args) {
        if (args.isEmpty() || !CTL.equals(args.get(0))) return null;
        StringBuilder sb = new StringBuilder("sh");
        for (String a : args) {
            if (!ARG.matcher(a).matches()) return null;
            sb.append(" '").append(a).append("'");
        }
        return sb.toString();
    }

    /* ---------- WebUI files and icons ---------- */
    static WebResourceResponse reply(int code, String mime, byte[] data) {
        String enc = (mime.startsWith("text/") || mime.contains("javascript") || mime.contains("svg"))
            ? "utf-8" : null;
        return new WebResourceResponse(mime, enc, code, code == 200 ? "OK" : "Error",
            new java.util.HashMap<String, String>(), new ByteArrayInputStream(data));
    }

    static WebResourceResponse text(String mime, String s) {
        return reply(200, mime, s.getBytes(StandardCharsets.UTF_8));
    }

    static String mime(String p) {
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".js")) return "text/javascript";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    WebResourceResponse serve(Uri u) {
        String path = u.getPath() == null || u.getPath().equals("/") ? "/index.html" : u.getPath();
        path = path.substring(1);
        if (path.equals("internal/insets.css"))
            return text("text/css", ":root{--window-inset-top:0px;--window-inset-bottom:0px}");
        if (path.equals("internal/colors.css")) return text("text/css", ":root{}");
        if (!Pattern.matches("[A-Za-z0-9_./-]+", path) || path.contains(".."))
            return reply(404, "text/plain", new byte[0]);
        try {
            Out o = runSu("cat '" + MOD + "/webroot/" + path + "'", true);
            if (o.code != 0) return reply(404, "text/plain", new byte[0]);
            return reply(200, mime(path), o.raw);
        } catch (Exception e) {
            return reply(404, "text/plain", new byte[0]);
        }
    }

    WebResourceResponse icon(String pkg) {
        try {
            if (!PKG.matcher(pkg).matches()) throw new IllegalArgumentException();
            Drawable d = getPackageManager().getApplicationIcon(pkg);
            int s = 96;
            Bitmap bm = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, s, s);
            d.draw(new Canvas(bm));
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.PNG, 100, bo);
            return reply(200, "image/png", bo.toByteArray());
        } catch (Exception e) {
            return reply(404, "text/plain", new byte[0]);
        }
    }

    /* ---------- the "ksu" JavaScript API ---------- */
    class Bridge {
        private void js(String code) {
            web.post(() -> web.evaluateJavascript(code, null));
        }

        @JavascriptInterface
        public void spawn(String cmd, String argsJson, String opts, String cb) {
            if (cb == null || !CB.matcher(cb).matches()) return;
            pool.execute(() -> {
                String error = null;
                Out o = null;
                try {
                    List<String> args = new ArrayList<>();
                    JSONArray a = new JSONArray(argsJson);
                    for (int i = 0; i < a.length(); i++) args.add(a.getString(i));
                    String line = "sh".equals(cmd) ? build(args) : null;
                    if (line == null) error = "blocked";
                    else o = runSu(line, false);
                } catch (Exception e) {
                    error = String.valueOf(e.getMessage());
                }
                String head = "var o=window['" + cb + "'];if(o){";
                if (o == null) {
                    js(head + "o.emit('error',{message:" + JSONObject.quote(error) + "});o.emit('exit',1);}");
                } else {
                    js(head
                        + (o.out.isEmpty() ? "" : "o.stdout.emit('data'," + JSONObject.quote(o.out) + ");")
                        + (o.err.isEmpty() ? "" : "o.stderr.emit('data'," + JSONObject.quote(o.err) + ");")
                        + "o.emit('exit'," + o.code + ");}");
                }
            });
        }

        @JavascriptInterface
        public void exec(String cmd, String opts, String cb) {
            if (cb == null || !CB.matcher(cb).matches()) return;
            pool.execute(() -> {
                String line = null;
                try {
                    String[] parts = cmd.trim().split("\\s+");
                    if (parts.length > 1 && "sh".equals(parts[0])) {
                        List<String> args = new ArrayList<>();
                        for (int i = 1; i < parts.length; i++) args.add(parts[i]);
                        line = build(args);
                    }
                    if (line == null) throw new SecurityException("blocked");
                    Out o = runSu(line, false);
                    js("var f=window['" + cb + "'];if(f)f(" + o.code + "," + JSONObject.quote(o.out)
                        + "," + JSONObject.quote(o.err) + ");");
                } catch (Exception e) {
                    js("var f=window['" + cb + "'];if(f)f(1,''," + JSONObject.quote(String.valueOf(e.getMessage())) + ");");
                }
            });
        }

        @JavascriptInterface
        public String getPackagesInfo(String namesJson) {
            JSONArray res = new JSONArray();
            try {
                JSONArray names = new JSONArray(namesJson);
                for (int i = 0; i < names.length(); i++) {
                    String n = names.getString(i);
                    try {
                        CharSequence l = getPackageManager()
                            .getApplicationLabel(getPackageManager().getApplicationInfo(n, 0));
                        res.put(new JSONObject().put("packageName", n).put("appLabel", String.valueOf(l)));
                    } catch (Exception ignored) { }
                }
            } catch (Exception ignored) { }
            return res.toString();
        }
    }
}
