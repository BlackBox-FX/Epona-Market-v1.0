package com.epona.market;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The auction house from the public Epona Market data on GitHub, or live from the game after signing in. The page and the pictures are inside the app. */
public class Main extends Activity {
    static final String PAGE = "https://blackbox-fx.github.io/Epona-market/app/";
    static final Map<String, String> KEEP = Collections.singletonMap("Cache-Control", "max-age=604800");
    /** So long the character stays in the game after the app is left; coming back does not sign in by itself, the player may be in the game by then. */
    static final int STAY = 30000;
    WebView web;
    Keep keep;
    final Handler main = new Handler(Looper.getMainLooper());
    volatile Game game;
    /** What a tapped reminder is about: the page asks for it once it is ready. */
    volatile String show = "";
    final Runnable late = () -> { if (game != null) game.signOut(); };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.setBackgroundColor(0xff10161c);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        keep = new Keep(this);
        Game.log = x -> android.util.Log.i("EponaMarket", x);
        web.addJavascriptInterface(new Bridge(), "App"); // no other page can be opened in here
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !r.getUrl().toString().equals(PAGE);
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                String url = r.getUrl().toString();
                if (!url.startsWith(PAGE)) return null;
                String name = url.substring(PAGE.length());
                try {
                    if (name.isEmpty()) return new WebResourceResponse("text/html", "utf-8", getAssets().open("index.html"));
                    if (name.endsWith(".json")) return new WebResourceResponse("application/json", "utf-8", getAssets().open(name));
                    return new WebResourceResponse("image/webp", null, 200, "OK", KEEP, getAssets().open(name));
                } catch (IOException e) {
                    return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, new ByteArrayInputStream(new byte[0]));
                }
            }
        });
        setContentView(web);
        web.loadUrl(PAGE);
        if (b == null) tapped(getIntent());
        Remind.plan(this);
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); tapped(i); web.evaluateJavascript("tapped()", null); }

    private void tapped(Intent i) {
        String name = i.getStringExtra("show");
        // opened again from the list of recent apps: that tap is long over
        if (name == null || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        show = "{\"n\":" + JSONObject.quote(name) + ",\"t\":" + i.getStringExtra("items") + "}";
    }

    /** Back closes an open item window first. */
    @Override public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    @Override protected void onResume() { super.onResume(); web.onResume(); }

    @Override protected void onPause() { web.onPause(); super.onPause(); }

    @Override protected void onStop() { super.onStop(); if (game != null) main.postDelayed(late, STAY); }

    @Override protected void onStart() { super.onStart(); main.removeCallbacks(late); }

    @Override protected void onDestroy() { if (game != null) game.signOut(); game = null; web.destroy(); super.onDestroy(); }

    void enter(String name, String secret) {
        Game old = game;
        if (old != null) old.signOut();
        Game[] now = new Game[1];
        now[0] = game = new Game(name, secret, keep.device(), 0, old, json -> main.post(() -> {
            if (game == now[0]) web.evaluateJavascript("heard(" + json + ")", null);
        }));
        game.start();
    }

    /** What the page may ask for. */
    final class Bridge {
        private void with(java.util.function.Consumer<Game> what) { main.post(() -> { if (game != null) what.accept(game); }); }
        /** The sign-in that is kept on this device, or the last one since the app was opened. */
        private String[] known() { String[] s = keep.saved(); Game g = game; return s != null || g == null || forgotten ? s : new String[]{g.name, g.secret}; }
        private volatile boolean forgotten;
        @JavascriptInterface public String kept() { String[] s = known(); return s == null ? "" : s[0]; }
        @JavascriptInterface public void signIn(String name, String password, boolean stay) {
            String secret = Game.secret(password);
            if (stay) keep.save(name, secret); else keep.forget();
            forgotten = false;
            main.post(() -> enter(name, secret));
        }
        @JavascriptInterface public void signInKept() { String[] s = known(); if (s != null) main.post(() -> enter(s[0], s[1])); }
        /** The same account again, from the list of characters. */
        @JavascriptInterface public void swap() { with(g -> enter(g.name, g.secret)); }
        @JavascriptInterface public void forget() { forgotten = true; keep.forget(); }
        @JavascriptInterface public void signOut() { with(Game::signOut); }
        @JavascriptInterface public void pick(int id) { with(g -> g.pick(id)); }
        @JavascriptInterface public void refresh() { with(Game::refresh); }
        @JavascriptInterface public void buy(int id) { with(g -> g.buy(id)); }
        @JavascriptInterface public void bid(int id, int gold) { with(g -> g.bid(id, gold)); }
        @JavascriptInterface public void cancel(int id) { with(g -> g.cancel(id)); }
        // price reminders
        @JavascriptInterface public String reminders() { return Remind.all(Main.this); }
        @JavascriptInterface public void remind(String name, int picture, String items, int price) { Remind.set(Main.this, name, picture, items, price); }
        @JavascriptInterface public void look(String rows) { try { Remind.look(Main.this, new JSONArray(rows)); } catch (JSONException e) { /* the next time */ } }
        @JavascriptInterface public String tapped() { String s = show; show = ""; return s; }
        @JavascriptInterface public boolean mayTell() { return getSystemService(android.app.NotificationManager.class).areNotificationsEnabled(); }
        @JavascriptInterface public boolean mayWake() { return getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()); }
        @JavascriptInterface public void askTell() {
            Intent i = android.os.Build.VERSION.SDK_INT >= 26 ? new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                : new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
            main.post(() -> startActivity(i));
        }
        @JavascriptInterface public void askWake() { main.post(() -> startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())))); }
        /** @param buyout 0 for none */
        @JavascriptInterface public void sell(int slot, int item, int count, int charges, int time, int bid, int buyout) {
            with(g -> g.sell(slot, item, count, charges, time, bid, buyout == 0 ? -1 : buyout));
        }
    }
}
