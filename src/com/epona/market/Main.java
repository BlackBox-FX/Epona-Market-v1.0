package com.epona.market;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;

/** The auction house from the public Epona Market data on GitHub. The page and the pictures are inside the app. */
public class Main extends Activity {
    static final String PAGE = "https://blackbox-fx.github.io/Epona-market/app/";
    static final Map<String, String> KEEP = Collections.singletonMap("Cache-Control", "max-age=604800");
    WebView web;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.setBackgroundColor(0xff10161c);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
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
                    return new WebResourceResponse("image/webp", null, 200, "OK", KEEP, getAssets().open(name));
                } catch (IOException e) {
                    return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, new ByteArrayInputStream(new byte[0]));
                }
            }
        });
        setContentView(web);
        web.loadUrl(PAGE);
    }

    /** Back closes an open item window first. */
    @Override public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    @Override protected void onResume() { super.onResume(); web.onResume(); }

    @Override protected void onPause() { web.onPause(); super.onPause(); }

    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }
}
