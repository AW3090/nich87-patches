package app.voidhack.extension.applemusic.canvas;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Manages sign-in and background refresh for the user's Spotify account on the main thread. */
final class SpotifyToken {
    enum Failure { CANCELLED, TIMEOUT, ANONYMOUS, ERROR }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile String token;
    private static long expiresAt;
    private static volatile long generation;
    private static Request login, refresh;
    private static Context app;

    static void init(Context context) {
        app = context.getApplicationContext();
    }

    private static SharedPreferences saved() {
        return app.getSharedPreferences("voidhack_canvas_token", Context.MODE_PRIVATE);
    }

    private static final String HOOK = "(function(){if(window.__cv)return;window.__cv=1;"
        + "var f=window.fetch;window.fetch=function(i,n){var u=String(i&&i.url||i);"
        + "return f.apply(this,arguments).then(function(r){if(u.indexOf('clienttoken')>=0)r.clone().json().then(function(j){"
        + "CanvasBridge.onClientToken(j.granted_token.token)});if(u.indexOf('/api/token')>=0)"
        + "r.clone().text().then(function(t){CanvasBridge.onToken(t)});return r;});};})()";

    static boolean isCurrent(String value) {
        return value != null && value.equals(token);
    }

    // A new login can return the same token. Bind queued work to the original generation.
    static final class Session {
        final String token;
        private final long id;

        private Session(long id) {
            this.id = id;
            token = SpotifyToken.token;
        }

        boolean current(Context c) {
            return id == generation && isCurrent(token) && CanvasSettings.loggedIn(c);
        }
    }

    // Serialize session changes with the final cache publication.
    private static synchronized long advanceGeneration() {
        return ++generation;
    }

    static void clear() {
        advanceGeneration();
        forgetTokens();
        cancelRequests();
    }

    private static void forgetTokens() {
        token = null;
        expiresAt = 0;
        SpotifyCanvasClient.clientToken = null;
        if (app != null) saved().edit().clear().apply();
    }

    // A late rejection from a previous lookup must not invalidate a newer login.
    static boolean invalidate(String rejected) {
        if (login != null || refresh != null || !rejected.equals(token)) return false;
        clear();
        return true;
    }

    private static void cancelRequests() {
        Request oldLogin = login, oldRefresh = refresh;
        if (oldLogin != null) oldLogin.finish(Failure.CANCELLED);
        if (oldRefresh != null) oldRefresh.finish(Failure.CANCELLED);
    }

    static void detach(Activity a) {
        if (login != null && login.owner == a) login.finish(Failure.CANCELLED);
        if (refresh != null && refresh.owner == a) refresh.finish(Failure.CANCELLED);
    }

    /** Interactive requests replace the current session. Background callers share any pending request. */
    static void get(Activity a, boolean interactive, Consumer<Session> done, Consumer<Failure> failed) {
        init(a);
        if (a.isFinishing() || a.isDestroyed()) {
            failed.accept(Failure.CANCELLED);
            return;
        }
        if (!interactive) {
            Request pending = login != null ? login : refresh;
            if (pending != null) {
                pending.add(done, failed);
                return;
            }
            // Reuse a saved token on startup.
            if (token == null) {
                token = saved().getString("token", null);
                expiresAt = saved().getLong("expires", 0);
                SpotifyCanvasClient.clientToken = saved().getString("client", null);
            }
            if (token != null && System.currentTimeMillis() < expiresAt - 60_000) {
                done.accept(new Session(generation));
                return;
            }
        }
        long id = advanceGeneration();
        cancelRequests();
        if (id != generation) {
            failed.accept(Failure.CANCELLED);
            return;
        }
        Request request = new Request(a, id);
        if (interactive) login = request;
        else refresh = request;
        request.add(done, failed);
        try {
            request.start(interactive);
        } catch (RuntimeException e) {
            request.finish(Failure.ERROR);
        }
    }

    private static final class Request extends WebViewClient {
        private final Activity owner;
        private final long id;
        private final List<Consumer<Failure>> callbacks = new ArrayList<>();
        private final Runnable timeout = () -> finish(Failure.TIMEOUT);
        private WebView web;
        private Dialog dialog;
        private boolean finished;

        Request(Activity owner, long id) {
            this.owner = owner;
            this.id = id;
        }

        void add(Consumer<Session> done, Consumer<Failure> failed) {
            callbacks.add(failure -> {
                if (failure != null) failed.accept(failure);
                else if (id != generation) failed.accept(Failure.CANCELLED);
                else done.accept(new Session(id));
            });
        }

        private boolean active() {
            return !finished && id == generation && (this == login || this == refresh)
                    && (dialog == null || dialog.isShowing()) && !owner.isDestroyed() && !owner.isFinishing();
        }

        void start(boolean interactive) {
            MAIN.postDelayed(timeout, interactive ? 180_000 : 20_000);
            web = new WebView(owner);
            web.getSettings().setJavaScriptEnabled(true);
            web.getSettings().setDomStorageEnabled(true);
            web.addJavascriptInterface(new Object() {
                @JavascriptInterface public void onClientToken(String value) {
                    MAIN.post(() -> {
                        if (!active() || value == null || value.isEmpty()) return;
                        SpotifyCanvasClient.clientToken = value;
                        saved().edit().putString("client", value).apply();
                    });
                }

                @JavascriptInterface public void onToken(String body) {
                    MAIN.post(() -> receive(body));
                }
            }, "CanvasBridge");
            web.setWebViewClient(this);
            if (interactive) {
                dialog = new Dialog(owner, android.R.style.Theme_DeviceDefault_NoActionBar);
                dialog.setOnDismissListener(d -> finish(Failure.CANCELLED));
                dialog.setContentView(web);
                dialog.show();
                web.loadUrl("https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F");
            } else web.loadUrl("https://open.spotify.com/");
        }

        private void receive(String body) {
            if (!active()) return;
            try {
                JSONObject o = new JSONObject(body);
                if (o.optBoolean("isAnonymous", true)) {
                    forgetTokens();
                    CanvasSettings.preferences(app).edit().putBoolean("logged_in", false).apply();
                    finish(Failure.ANONYMOUS);
                    return;
                }
                String value = o.getString("accessToken");
                long expiry = o.getLong("accessTokenExpirationTimestampMs");
                if (value.isEmpty() || expiry <= System.currentTimeMillis()) {
                    finish(Failure.ERROR);
                    return;
                }
                token = value;
                expiresAt = expiry;
                saved().edit().putString("token", value).putLong("expires", expiry).apply();
                CanvasSettings.preferences(app).edit().putBoolean("logged_in", true).apply();
                finish(null);
            } catch (Exception e) {
                finish(Failure.ERROR);
            }
        }

        @Override public void onPageStarted(WebView v, String url, Bitmap icon) {
            if (active() && url.startsWith("https://open.spotify.com/")) v.evaluateJavascript(HOOK, null);
        }

        @Override public void onReceivedError(WebView v, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) finish(Failure.ERROR);
        }

        @Override public void onReceivedHttpError(WebView v, WebResourceRequest request, WebResourceResponse response) {
            if (request.isForMainFrame()) finish(Failure.ERROR);
        }

        @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
            finish(Failure.ERROR);
            return true;
        }

        private void finish(Failure failure) {
            if (finished) return;
            finished = true;
            MAIN.removeCallbacks(timeout);
            if (login == this) login = null;
            if (refresh == this) refresh = null;
            try {
                if (dialog != null) {
                    dialog.setOnDismissListener(null);
                    dialog.dismiss();
                }
            } catch (RuntimeException ignored) {
                // The owner may already have lost its window.
            }
            try {
                if (web != null) {
                    if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
                    web.destroy();
                }
            } catch (RuntimeException ignored) {
                // A renderer crash can leave the WebView unusable.
            }
            dialog = null;
            web = null;
            for (Consumer<Failure> callback : callbacks) {
                try {
                    callback.accept(failure);
                } catch (RuntimeException e) {
                    android.util.Log.w("Canvas", "Spotify completion failed", e);
                }
            }
            callbacks.clear();
        }
    }
}
