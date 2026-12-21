package com.hosnyx.app;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Floating knight bubble that sits on top of other apps. The person selects the board they see on the screen;
 * the app reads the position from the screenshot, asks the engine, and draws the best moves as arrows with a
 * hollow ghost of the piece on the target square. In auto mode it watches the board by itself: when a move is
 * played it removes the old arrows and analyses again. It never taps or changes anything in the other app.
 */
public class OverlayService extends Service {
    static final String CH = "hx_overlay";
    private static final int GREEN = 0xFF81B64C, ORANGE = 0xFFF5A623, RED = 0xFFE0645C;
    private static final int[] LEVEL_MS = {700, 1400, 3000};
    private static final String[] LEVEL_NAME = {"سريع", "متوسط", "قوي"};

    private WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread bgThread, imgThread;
    private Handler bg, imgH;
    private volatile CountDownLatch frameLatch;
    private SharedPreferences prefs;
    private final BoardReader reader = new BoardReader();
    private float d;

    // screen capture
    private MediaProjection projection;
    private ImageReader imageReader;
    private VirtualDisplay vdisplay;
    private int sw, sh, dpi;
    private Image held;
    private boolean accMode;
    private final VirtualBoard vb = new VirtualBoard();
    private boolean vmode;
    private TapView tapView;
    private volatile boolean follow;
    private String lastFollowFen;
    private TextView btnStart, btnWho;
    private String candKey, acceptedKey;
    private char[][] acceptedBoard;
    private boolean curWhiteToMove = true;
    private String bestFrom, bestTo, bestPromo;
    private Bitmap shotBmp;
    private final Object lock = new Object();

    // views
    private ImageView bubble;
    private WindowManager.LayoutParams bubbleLp;
    private FrameLayout menu;
    private WindowManager.LayoutParams menuLp;
    private boolean menuShown;
    private TextView status, btnDir, btnAuto, btnLevel;
    private TextView banner;
    private WindowManager.LayoutParams bannerLp;
    private boolean bannerAdded;
    private String lastBannerText = "";
    private SelectView selectView;
    private ArrowView arrows;
    private WebView engine;
    private boolean engineReady;
    private String pendingFen;

    // state
    private int rl, rt, rs;
    private boolean hasRegion, whiteBottom = true;
    private volatile boolean inFlight, auto;
    private int level = 0;
    private int cycleId;
    private String curFen = "";
    private char[][] prevBoard;
    private String prevPlacement = "";
    private int[] refSig, pendingSig;
    private long lastFullAt;
    private volatile boolean arrowsShown;
    private final List<float[]> arrowSegs = new ArrayList<>();
    private int[] lastPx;
    private int lastS;
    private float[] lastGrid = new float[3];

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        d = getResources().getDisplayMetrics().density;
        prefs = getSharedPreferences("hx", MODE_PRIVATE);
        bgThread = new HandlerThread("hx-capture");
        bgThread.start();
        bg = new Handler(bgThread.getLooper());
        imgThread = new HandlerThread("hx-img");
        imgThread.start();
        imgH = new Handler(imgThread.getLooper());
    }

    @SuppressWarnings("deprecation")
    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        startForegroundCompat(accMode || (i != null && i.getBooleanExtra("acc", false)));
        if (i != null && "stop".equals(i.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (i != null && i.getBooleanExtra("acc", false) && !accMode && projection == null) {
            accMode = true;
            readMetrics();
            reader.load(prefs.getString("tmpl", ""));
            whiteBottom = prefs.getBoolean("wb", true);
            level = Math.max(0, Math.min(prefs.getInt("lvl", 0), LEVEL_MS.length - 1));
            loadRegion();
            setupEngine();
            arrows = new ArrowView(this);
            wm.addView(arrows, overlayLp(sw, sh, 0, 0, false));
            showBubble();
        } else if (accMode) {
            // already running
        } else if (projection == null && i != null && i.hasExtra("code")) {
            MediaProjectionManager m = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            Intent data = Build.VERSION.SDK_INT >= 33 ? i.getParcelableExtra("data", Intent.class) : (Intent) i.getParcelableExtra("data");
            try {
                projection = m.getMediaProjection(i.getIntExtra("code", 0), data);
            } catch (Exception e) {
                projection = null;
            }
            if (projection == null) {
                Toast.makeText(this, "تعذّر بدء التقاط الشاشة", Toast.LENGTH_LONG).show();
                stopSelf();
                return START_NOT_STICKY;
            }
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    main.post(() -> stopSelf());
                }
            }, main);
            reader.load(prefs.getString("tmpl", ""));
            whiteBottom = prefs.getBoolean("wb", true);
            level = Math.max(0, Math.min(prefs.getInt("lvl", 0), LEVEL_MS.length - 1));
            setupCapture();
            loadRegion();
            setupEngine();
            arrows = new ArrowView(this);
            wm.addView(arrows, overlayLp(sw, sh, 0, 0, false));
            showBubble();
        } else if (projection == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
    }

    private void startForegroundCompat(boolean acc) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CH, "hosnyX", NotificationManager.IMPORTANCE_LOW));
        }
        Intent st = new Intent(this, OverlayService.class).setAction("stop");
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getService(this, 0, st, fl);
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        nb.setSmallIcon(R.drawable.ic_knight).setContentTitle("hosnyX شغّال").setContentText("اضغط لإيقاف الفقاعة").setContentIntent(pi);
        Notification n = nb.build();
        if (acc && Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else if (acc) startForeground(1, n);
        else if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(1, n);
    }

    // ------------------------------------------------------------------ capture

    private void readMetrics() {
        DisplayMetrics dm = new DisplayMetrics();
        DisplayManager dmg = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        Display disp = dmg.getDisplay(Display.DEFAULT_DISPLAY);
        disp.getRealMetrics(dm);
        sw = dm.widthPixels;
        sh = dm.heightPixels;
        dpi = dm.densityDpi;
    }

    private ImageReader newReader() {
        ImageReader r = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 3);
        r.setOnImageAvailableListener(rd -> {
            Image im = null;
            try {
                im = rd.acquireLatestImage();
            } catch (Exception ignored) {
            }
            if (im == null) return;
            synchronized (lock) {
                if (held != null) held.close();
                held = im;
            }
            CountDownLatch l = frameLatch;
            if (l != null) l.countDown();
        }, imgH);
        return r;
    }

    private void setupCapture() {
        readMetrics();
        imageReader = newReader();
        vdisplay = projection.createVirtualDisplay("hx", sw, sh, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.getSurface(), null, imgH);
        captureOff(); // stays paused: it only runs for the instant a picture is needed
    }

    /** Resumes the capture and waits for one fresh picture of the screen. False if none came in time. */
    private boolean captureOn(int waitMs) {
        if (accMode) {
            HxAccessibilityService svc = HxAccessibilityService.instance;
            if (svc == null) return false;
            Bitmap b = svc.shot(Math.max(waitMs, 1200));
            synchronized (lock) {
                if (shotBmp != null) shotBmp.recycle();
                shotBmp = b;
            }
            return b != null;
        }
        CountDownLatch l = new CountDownLatch(1);
        frameLatch = l;
        synchronized (lock) {
            if (held != null) held.close();
            held = null;
        }
        try {
            vdisplay.setSurface(imageReader.getSurface());
        } catch (Exception e) {
            return false;
        }
        boolean ok = false;
        try {
            ok = l.await(waitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
        frameLatch = null;
        return ok;
    }

    /** Pauses the capture again so the phone is not working for nothing. */
    private void captureOff() {
        if (accMode || vdisplay == null) return;
        try {
            vdisplay.setSurface(null);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (accMode) {
            readMetrics();
            closeTap();
            hasRegion = false;
            stopAuto();
            clearArrows();
            if (arrows != null) wm.updateViewLayout(arrows, overlayLp(sw, sh, 0, 0, false));
            setStatus("تغيّر اتجاه الشاشة: حدّد الرقعة من جديد");
            return;
        }
        if (projection == null || vdisplay == null) return;
        int ow = sw, oh = sh;
        readMetrics();
        if (ow == sw && oh == sh) return;
        ImageReader old = imageReader;
        imageReader = newReader();
        vdisplay.resize(sw, sh, dpi);
        synchronized (lock) {
            if (held != null) held.close();
            held = null;
        }
        old.close();
        hasRegion = false;
        stopAuto();
        clearArrows();
        wm.updateViewLayout(arrows, overlayLp(sw, sh, 0, 0, false));
        setStatus("تغيّر اتجاه الشاشة: حدّد الرقعة من جديد");
    }

    private interface Px {
        int rgb(int x, int y);
    }

    /** Region as it is cut from a frame of w x h: x0, y0, side. */
    private int[] regionIn(int w, int h) {
        int x0 = Math.max(0, Math.min(rl, w - 8)), y0 = Math.max(0, Math.min(rt, h - 8));
        int s = Math.min(rs, Math.min(w - x0, h - y0));
        return new int[]{x0, y0, s};
    }

    /** Copies the chosen square of the screen into pixels (ARGB). The last slot carries the side length. */
    private int[] grabRegion() {
        synchronized (lock) {
            if (accMode) {
                if (shotBmp == null) return null;
                int[] g = regionIn(shotBmp.getWidth(), shotBmp.getHeight());
                int x0 = g[0], y0 = g[1], s = g[2];
                if (s < 64) return null;
                int[] out = new int[s * s + 1];
                shotBmp.getPixels(out, 0, s, x0, y0, s, s);
                for (int k = 0; k < s * s; k++) out[k] |= 0xFF000000;
                out[s * s] = s;
                return out;
            }
            if (held == null) return null;
            Image.Plane pl = held.getPlanes()[0];
            ByteBuffer buf = pl.getBuffer();
            int stride = pl.getRowStride(), px = pl.getPixelStride();
            int[] g = regionIn(held.getWidth(), held.getHeight());
            int x0 = g[0], y0 = g[1], s = g[2];
            if (s < 64) return null;
            int[] out = new int[s * s + 1];
            for (int y = 0; y < s; y++) {
                int base = (y0 + y) * stride + x0 * px;
                for (int x = 0; x < s; x++) {
                    int o = base + x * px;
                    out[y * s + x] = 0xFF000000 | ((buf.get(o) & 255) << 16) | ((buf.get(o + 1) & 255) << 8) | (buf.get(o + 2) & 255);
                }
            }
            out[s * s] = s;
            return out;
        }
    }

    /** Small brightness fingerprint of every square (5x5 samples), used to notice that something moved. */
    private int[] computeSig(Px p, int s, float[] g) {
        int[] sig = new int[64 * 25];
        for (int r = 0; r < 8; r++)
            for (int c = 0; c < 8; c++)
                for (int l = 0; l < 5; l++)
                    for (int k = 0; k < 5; k++) {
                        int x = Math.max(0, Math.min(s - 1, (int) (g[0] + (c + 0.2f + 0.15f * k) * g[2])));
                        int y = Math.max(0, Math.min(s - 1, (int) (g[1] + (r + 0.2f + 0.15f * l) * g[2])));
                        int v = p.rgb(x, y);
                        sig[(r * 8 + c) * 25 + l * 5 + k] = (int) (0.299f * ((v >> 16) & 255) + 0.587f * ((v >> 8) & 255) + 0.114f * (v & 255));
                    }
        return sig;
    }

    private int[] grabSig() {
        synchronized (lock) {
            if (accMode) {
                if (shotBmp == null) return null;
                final Bitmap bm = shotBmp;
                int[] g = regionIn(bm.getWidth(), bm.getHeight());
                final int x0 = g[0], y0 = g[1], s = g[2];
                if (s < 64) return null;
                return computeSig((x, y) -> bm.getPixel(x0 + x, y0 + y), s, lastGrid);
            }
            if (held == null) return null;
            Image.Plane pl = held.getPlanes()[0];
            final ByteBuffer buf = pl.getBuffer();
            final int stride = pl.getRowStride(), px = pl.getPixelStride();
            int[] g = regionIn(held.getWidth(), held.getHeight());
            final int x0 = g[0], y0 = g[1], s = g[2];
            if (s < 64) return null;
            return computeSig((x, y) -> {
                int o = (y0 + y) * stride + (x0 + x) * px;
                return 0xFF000000 | ((buf.get(o) & 255) << 16) | ((buf.get(o + 1) & 255) << 8) | (buf.get(o + 2) & 255);
            }, s, lastGrid);
        }
    }

    /** Number of squares whose look changed. Samples hidden under our own arrows are left out of the comparison. */
    private static int sigChanged(int[] a, int[] b, boolean[] mask) {
        int changed = 0;
        for (int sq = 0; sq < 64; sq++) {
            int t = 0, n = 0;
            for (int k = 0; k < 25; k++) {
                if (mask != null && mask[sq * 25 + k]) continue;
                t += Math.abs(a[sq * 25 + k] - b[sq * 25 + k]);
                n++;
            }
            if (n >= 8 && t / n > 9) changed++;
        }
        return changed;
    }

    private static boolean looksBlack(int[] px, int s) {
        int max = 0;
        for (int i = 0; i < 400; i++) {
            int v = px[(int) ((long) i * (s * s - 1) / 399)];
            int l = Math.max((v >> 16) & 255, Math.max((v >> 8) & 255, v & 255));
            if (l > max) max = l;
        }
        return max < 12;
    }

    private static float distToSegment(float px, float py, float x1, float y1, float x2, float y2) {
        float dx = x2 - x1, dy = y2 - y1, l2 = dx * dx + dy * dy;
        float t = l2 < 1e-3f ? 0 : Math.max(0, Math.min(1, ((px - x1) * dx + (py - y1) * dy) / l2));
        return (float) Math.hypot(px - (x1 + t * dx), py - (y1 + t * dy));
    }

    /**
     * Which of the sample points (25 per square) lie under our own drawings: the arrow shafts, the whole target
     * squares, the label, the bubble. They are not compared, so our arrows never look like a move on the board.
     * The square a piece starts from stays almost free, so the person moving that piece is noticed.
     */
    private boolean[] sampleMask() {
        boolean[] m = new boolean[64 * 25];
        float ox = lastGrid[0], oy = lastGrid[1], cw = lastGrid[2];
        if (cw <= 0) return m;
        for (int r = 0; r < 8; r++)
            for (int c = 0; c < 8; c++)
                for (int l = 0; l < 5; l++)
                    for (int k = 0; k < 5; k++) {
                        float x = rl + ox + (c + 0.2f + 0.15f * k) * cw, y = rt + oy + (r + 0.2f + 0.15f * l) * cw;
                        boolean hide = false;
                        for (float[] sg : arrowSegs) {
                            if (Math.abs(x - sg[2]) < cw * 0.5f && Math.abs(y - sg[3]) < cw * 0.5f) hide = true;
                            else if (distToSegment(x, y, sg[0], sg[1], sg[2], sg[3]) < cw * 0.2f) hide = true;
                            else if (sg[6] > sg[4] && x > sg[4] && x < sg[6] && y > sg[5] && y < sg[7]) hide = true;
                            if (hide) break;
                        }
                        if (!hide && bubble != null && bubbleLp != null) {
                            int pad = dp(6);
                            hide = x > bubbleLp.x - pad && x < bubbleLp.x + bubbleLp.width + pad
                                    && y > bubbleLp.y - pad && y < bubbleLp.y + bubbleLp.height + pad;
                        }
                        m[(r * 8 + c) * 25 + l * 5 + k] = hide;
                    }
        return m;
    }

    // ------------------------------------------------------------------ engine

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void setupEngine() {
        engine = new WebView(this);
        WebSettings ws = engine.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setAllowFileAccess(false);
        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this)).build();
        engine.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void onResult(final String json) {
                main.post(() -> onEngineResult(json));
            }

            @JavascriptInterface
            public void onError(final String e) {
                main.post(() -> endCycle("خطأ في المحرك: " + e));
            }
        }, "Android");
        engine.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return loader.shouldInterceptRequest(r.getUrl());
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                engineReady = true;
                if (pendingFen != null) {
                    String f = pendingFen;
                    pendingFen = null;
                    requestEngine(f);
                }
            }
        });
        wm.addView(engine, overlayLp(1, 1, 0, 0, false));
        engine.loadUrl("https://appassets.androidplatform.net/assets/engine_host.html");
    }

    private void requestEngine(String fen) {
        if (!engineReady) {
            pendingFen = fen;
            return;
        }
        engine.evaluateJavascript("analyze('" + fen + "'," + LEVEL_MS[level] + ",3)", null);
    }

    private void onEngineResult(String json) {
        try {
            JSONObject o = new JSONObject(json);
            if (!o.getString("fen").equals(curFen)) return; // answer for an older position
            JSONArray mv = o.getJSONArray("moves");
            if (mv.length() == 0) {
                endCycle("ما فيه نقلات ممكنة في هذه الوضعية (مات أو تعادل)");
                return;
            }
            float cw = lastGrid[2];
            int[] cols = {GREEN, ORANGE, RED};
            List<ArrowView.Arrow> list = new ArrayList<>();
            arrowSegs.clear();
            StringBuilder sb = new StringBuilder();
            String bannerText = "";
            for (int i = 0; i < mv.length() && i < 3; i++) {
                JSONObject m = mv.getJSONObject(i);
                String from = m.getString("from"), to = m.getString("to"), promo = m.optString("promo", "");
                int sc = m.getInt("s");
                float[] p1 = center(from), p2 = center(to);
                ArrowView.Arrow a = new ArrowView.Arrow();
                a.x1 = p1[0];
                a.y1 = p1[1];
                a.x2 = p2[0];
                a.y2 = p2[1];
                a.cw = cw;
                a.color = cols[i];
                a.best = i == 0;
                a.alpha = i == 0 ? 255 : 190;
                String ev = Math.abs(sc) > 29000 ? (sc > 0 ? "مات" : "-مات") : String.format(java.util.Locale.US, "%+.1f", sc / 100f);
                if (i == 0) a.label = ev;
                a.ghost = makeGhost(from, cols[i]);
                list.add(a);
                float ly = a.y2 - cw * 0.62f;
                if (ly - cw * 0.22f < 0) ly = a.y2 + cw * 0.62f;
                arrowSegs.add(i == 0
                        ? new float[]{a.x1, a.y1, a.x2, a.y2, a.x2 - cw * 0.7f, ly - cw * 0.3f, a.x2 + cw * 0.7f, ly + cw * 0.3f}
                        : new float[]{a.x1, a.y1, a.x2, a.y2, 0, 0, 0, 0});
                String mt = "\u200E" + from + "→" + to + (promo.isEmpty() ? "" : "=" + promo.toUpperCase()) + "\u200E";
                sb.append(i == 0 ? "الأفضل: " : "  |  ثم: ").append(mt).append(" (").append(ev).append(")");
                if (i == 0) {
                    bannerText = glyphAt(from) + "  العب  " + mt + "   " + ev;
                    bestFrom = from;
                    bestTo = to;
                    bestPromo = promo;
                }
            }
            String inf = o.optString("info", "");
            if (!inf.isEmpty()) sb.append("   [").append(inf).append("]");
            arrows.set(list);
            arrows.setVisibility(View.VISIBLE);
            arrowsShown = true;
            setStatus(sb.toString());
            showBanner(bannerText);
            inFlight = false;
        } catch (Exception e) {
            endCycle("تعذّر قراءة نتيجة المحرك");
        }
    }

    private Bitmap vGhost(String sq, int color) {
        try {
            char ch = vb.b[sq.charAt(1) - '1'][sq.charAt(0) - 'a'];
            String g;
            switch (Character.toLowerCase(ch)) {
                case 'p': g = "\u265F"; break;
                case 'n': g = "\u265E"; break;
                case 'b': g = "\u265D"; break;
                case 'r': g = "\u265C"; break;
                case 'q': g = "\u265B"; break;
                default: g = "\u265A";
            }
            int n = Math.max(32, (int) lastGrid[2]);
            Bitmap bm = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(bm);
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setTextSize(n * 0.86f);
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            float y = n / 2f - (p.descent() + p.ascent()) / 2f;
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setColor((color & 0x00FFFFFF) | (60 << 24));
            c.drawText(g, n / 2f, y, p);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(n * 0.05f);
            p.setColor(color);
            c.drawText(g, n / 2f, y, p);
            return bm;
        } catch (Exception e) {
            return null;
        }
    }

    private Bitmap makeGhost(String sq, int color) {
        if (vmode) return vGhost(sq, color);
        try {
            if (lastPx == null || lastGrid[2] <= 0) return null;
            int file = sq.charAt(0) - 'a', rank = sq.charAt(1) - '1';
            int col = whiteBottom ? file : 7 - file, row = whiteBottom ? 7 - rank : rank;
            Ghost g = Ghost.make(lastPx, lastS, lastGrid[0] + col * lastGrid[2], lastGrid[1] + row * lastGrid[2], lastGrid[2], color);
            return Bitmap.createBitmap(g.argb, g.n, g.n, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            return null;
        }
    }

    private String glyphAt(String sq) {
        try {
            char ch = prevBoard[sq.charAt(1) - '1'][sq.charAt(0) - 'a'];
            switch (Character.toLowerCase(ch)) {
                case 'p': return "♟";
                case 'n': return "♞";
                case 'b': return "♝";
                case 'r': return "♜";
                case 'q': return "♛";
                case 'k': return "♚";
                default: return "♞";
            }
        } catch (Exception e) {
            return "♞";
        }
    }

    /** Screen position of the centre of a square like "e4", using the grid found when the picture was read. */
    private float[] center(String s) {
        int file = s.charAt(0) - 'a', rank = s.charAt(1) - '1';
        int col = whiteBottom ? file : 7 - file;
        int row = whiteBottom ? 7 - rank : rank;
        return new float[]{rl + lastGrid[0] + (col + 0.5f) * lastGrid[2], rt + lastGrid[1] + (row + 0.5f) * lastGrid[2]};
    }

    // ------------------------------------------------------------------ cycle: capture -> read -> engine -> arrows

    private void saveRegion() {
        prefs.edit().putInt("rl", rl).putInt("rt", rt).putInt("rs", rs).putInt("sw", sw).putInt("sh", sh)
                .putBoolean("has", hasRegion).putBoolean("wb", whiteBottom).putInt("lvl", level).apply();
    }

    private void loadRegion() {
        hasRegion = prefs.getBoolean("has", false) && prefs.getInt("sw", 0) == sw && prefs.getInt("sh", 0) == sh;
        if (hasRegion) {
            rl = prefs.getInt("rl", 0);
            rt = prefs.getInt("rt", 0);
            rs = prefs.getInt("rs", 0);
        }
    }

    private void startSelect() {
        stopAuto();
        if (follow) stopFollow();
        closeTap();
        hideMenu();
        hideBanner();
        bubble.setVisibility(View.INVISIBLE);
        clearArrows();
        selectView = new SelectView(this, r -> {
            wm.removeView(selectView);
            selectView = null;
            bubble.setVisibility(View.VISIBLE);
            if (r != null) {
                rl = r.left;
                rt = r.top;
                rs = r.width();
                hasRegion = true;
                saveRegion();
                refSig = null;
                prevBoard = null;
                prevPlacement = "";
                lastS = 0;
                setStatus(reader.calibrated
                        ? "تم تحديد الرقعة. اضغط «حلّل» أو «تلقائي» (أو «معايرة» لو تغيّر شكل القطع)"
                        : "تم تحديد الرقعة. ضع الرقعة على وضع البداية ثم اضغط «معايرة»");
            }
            showMenu();
        });
        wm.addView(selectView, overlayLp(sw, sh, 0, 0, true));
    }

    private boolean ready() {
        if (!hasRegion) {
            setStatus("حدّد الرقعة أولاً");
            showMenu();
            return false;
        }
        if (!reader.calibrated) {
            setStatus("اضغط «معايرة» والرقعة على وضع البداية أولاً");
            showMenu();
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ virtual board (no screen reading at all)

    // ------------------------------------------------------------------ follow mode: reads the move list as text, plays along by itself

    private static final String START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
    private static final Pattern TOK = Pattern.compile(
            "(?<![A-Za-z0-9])(O-O-O|O-O|0-0-0|0-0|[KQRBN]?[a-h]?[1-8]?[x-]?[a-h][1-8](?:=?[QRBN])?)[+#]?(?![A-Za-z0-9])");

    private static final class Rp {
        int count, tokens;
        String fen = START_FEN, last = "";
    }

    private static String norm(String t) {
        return t.replace('\u2654', 'K').replace('\u2655', 'Q').replace('\u2656', 'R').replace('\u2657', 'B').replace('\u2658', 'N')
                .replace('\u265A', 'K').replace('\u265B', 'Q').replace('\u265C', 'R').replace('\u265D', 'B').replace('\u265E', 'N');
    }

    /** Finds the longest run of written moves that plays through legally from the starting position. */
    private static Rp replay(List<String> texts) {
        ArrayList<String> toks = new ArrayList<>();
        for (String t : texts) {
            Matcher m = TOK.matcher(norm(t));
            while (m.find()) toks.add(m.group(1));
        }
        Rp best = new Rp();
        best.tokens = toks.size();
        for (int st = 0; st < Math.min(toks.size(), 40); st++) {
            if (toks.size() - st <= best.count) break;
            VirtualBoard v = new VirtualBoard();
            int n = 0;
            String last = "";
            for (int i = st; i < toks.size(); i++) {
                String[] mv = v.sanMove(toks.get(i));
                if (mv == null) break;
                Character pr = mv[2].isEmpty() ? null : mv[2].charAt(0);
                if (v.move(mv[0], mv[1], pr) != null) break;
                n++;
                last = toks.get(i);
            }
            if (n > best.count) {
                best.count = n;
                best.fen = v.fen();
                best.last = last;
            }
        }
        return best;
    }

    // ---- reading the board itself: the app exposes every square as text ("الأبيض بيدق على e4" / "e5، فارغ")

    private static final Pattern SQ = Pattern.compile("(?<![A-Za-z0-9])([a-h])\\s?([1-8])(?![A-Za-z0-9])");
    private static final Pattern PC = Pattern.compile(
            "(ال[أاإ]بيض|ال[أاإ]سود|white|black)\\s*(بيدق|حصان|فيل|قلعة|رخ|طابية|وزير|ملكة|ملك|pawn|knight|bishop|rook|queen|king)",
            Pattern.CASE_INSENSITIVE);
    private static final String START_PLACEMENT = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR";

    private static final class Bd {
        char[][] b = new char[8][8]; // [rank][file], 0 = empty
        int found, white, black;
        boolean ok;
        String why = "", key = "";
        int[] rect; // left, top, side
        Boolean whiteBottom;
    }

    private static char pieceChar(String w) {
        w = w.toLowerCase(java.util.Locale.ROOT);
        switch (w) {
            case "بيدق": case "pawn": return 'p';
            case "حصان": case "knight": return 'n';
            case "فيل": case "bishop": return 'b';
            case "قلعة": case "رخ": case "طابية": case "rook": return 'r';
            case "وزير": case "ملكة": case "queen": return 'q';
            default: return 'k';
        }
    }

    private static Bd parseBoard(HxAccessibilityService.Snap sn) {
        Bd d = new Bd();
        boolean[][] seen = new boolean[8][8];
        int[][][] rc = new int[8][8][];
        for (int i = 0; i < sn.texts.size(); i++) {
            String t = sn.texts.get(i);
            Matcher ms = SQ.matcher(t);
            if (!ms.find()) continue;
            int f = ms.group(1).charAt(0) - 'a', r = ms.group(2).charAt(0) - '1';
            Matcher mp = PC.matcher(t);
            char ch = 0;
            if (mp.find()) {
                String c = mp.group(1).toLowerCase(java.util.Locale.ROOT);
                boolean w = c.contains("بيض") || c.equals("white");
                ch = pieceChar(mp.group(2));
                if (w) ch = Character.toUpperCase(ch);
            } else if (!(t.contains("فارغ") || t.toLowerCase(java.util.Locale.ROOT).contains("empty"))) continue;
            seen[r][f] = true;
            d.b[r][f] = ch;
            int[] bb = i < sn.bounds.size() ? sn.bounds.get(i) : null;
            if (bb != null && bb[2] - bb[0] > 8 && bb[3] - bb[1] > 8) rc[r][f] = bb;
        }
        int pawnsW = 0, pawnsB = 0, kw = 0, kb = 0;
        for (int r = 0; r < 8; r++)
            for (int f = 0; f < 8; f++) {
                if (seen[r][f]) d.found++;
                char c = d.b[r][f];
                if (c == 0) continue;
                if (Character.isUpperCase(c)) d.white++;
                else d.black++;
                if (c == 'P') pawnsW++;
                if (c == 'p') pawnsB++;
                if (c == 'K') kw++;
                if (c == 'k') kb++;
                if ((c == 'P' || c == 'p') && (r == 0 || r == 7)) d.why = "بيدق في صف غير ممكن";
            }
        if (d.found < 64) d.why = "قرأت " + d.found + " من 64 مربعاً";
        else if (kw != 1 || kb != 1) d.why = "الملوك غير صحيحة (" + kw + "/" + kb + ")";
        else if (pawnsW > 8 || pawnsB > 8 || d.white > 16 || d.black > 16) d.why = "عدد القطع غير منطقي";
        d.ok = d.why.isEmpty();
        // where the board is on the screen, and which side is at the bottom
        int l = Integer.MAX_VALUE, tp = Integer.MAX_VALUE, rt2 = 0, bt = 0, n = 0;
        for (int r = 0; r < 8; r++)
            for (int f = 0; f < 8; f++)
                if (rc[r][f] != null) {
                    n++;
                    l = Math.min(l, rc[r][f][0]);
                    tp = Math.min(tp, rc[r][f][1]);
                    rt2 = Math.max(rt2, rc[r][f][2]);
                    bt = Math.max(bt, rc[r][f][3]);
                }
        if (n == 64) {
            int w = rt2 - l, h = bt - tp;
            if (w > 200 && h > 200 && Math.abs(w - h) < 0.06f * Math.max(w, h)) {
                d.rect = new int[]{l, tp, (w + h) / 2};
                d.whiteBottom = (rc[0][0][1] + rc[0][0][3]) > (rc[7][0][1] + rc[7][0][3]);
            }
        }
        StringBuilder k = new StringBuilder();
        for (int r = 0; r < 8; r++)
            for (int f = 0; f < 8; f++) k.append(d.b[r][f] == 0 ? '.' : d.b[r][f]);
        if (d.rect != null) k.append('|').append(d.rect[0]).append(',').append(d.rect[1]).append(',').append(d.rect[2]).append(d.whiteBottom);
        d.key = k.toString();
        return d;
    }

    private static String placementOf(char[][] b) {
        StringBuilder sb = new StringBuilder();
        for (int r = 7; r >= 0; r--) {
            int e = 0;
            for (int f = 0; f < 8; f++) {
                if (b[r][f] == 0) e++;
                else {
                    if (e > 0) sb.append(e);
                    e = 0;
                    sb.append(b[r][f]);
                }
            }
            if (e > 0) sb.append(e);
            if (r > 0) sb.append('/');
        }
        return sb.toString();
    }

    private static String fenOf(char[][] b, boolean whiteToMove) {
        StringBuilder cs = new StringBuilder();
        if (b[0][4] == 'K' && b[0][7] == 'R') cs.append('K');
        if (b[0][4] == 'K' && b[0][0] == 'R') cs.append('Q');
        if (b[7][4] == 'k' && b[7][7] == 'r') cs.append('k');
        if (b[7][4] == 'k' && b[7][0] == 'r') cs.append('q');
        if (cs.length() == 0) cs.append('-');
        return placementOf(b) + (whiteToMove ? " w " : " b ") + cs + " - 0 1";
    }

    private void onFollowBoard(Bd d) {
        if (!follow) return;
        if (!d.ok) {
            if (acceptedKey == null) setStatus("قراءة الرقعة: " + d.why);
            return;
        }
        if (!d.key.equals(candKey)) { // the same picture twice in a row, so a half-updated screen is never used
            candKey = d.key;
            if (!d.key.equals(acceptedKey)) scheduleTick(120);
            return;
        }
        if (d.key.equals(acceptedKey)) return;
        if (d.rect != null) {
            rl = d.rect[0];
            rt = d.rect[1];
            rs = d.rect[2];
            hasRegion = true;
            whiteBottom = d.whiteBottom;
        } else if (!hasRegion) {
            setStatus("قرأت القطع لكن ما عرفت مكان الرقعة. اضغط «▣ الرقعة» وحدّدها");
            return;
        }
        boolean wtm;
        if (acceptedBoard == null) wtm = placementOf(d.b).equals(START_PLACEMENT) || whiteBottom;
        else {
            Boolean mw = moverIsWhite(acceptedBoard, d.b);
            wtm = mw == null ? curWhiteToMove : !mw;
        }
        acceptedKey = d.key;
        acceptedBoard = d.b;
        curWhiteToMove = wtm;
        vb.loadFen(fenOf(d.b, wtm));
        lastFollowFen = vb.fen();
        vNext();
        setStatus(whiteBottom ? "أنت الأبيض (تحت). الدور على " + (wtm ? "الأبيض" : "الأسود") : "أنت الأسود (تحت). الدور على " + (wtm ? "الأبيض" : "الأسود"));
    }

    private volatile boolean tickPending;
    private volatile long nextDue;

    /** Runs the next read after delay ms, unless one is already due sooner. */
    private void scheduleTick(long delay) {
        if (!follow) return;
        long due = SystemClock.uptimeMillis() + delay;
        synchronized (this) {
            if (tickPending && nextDue <= due) return;
            bg.removeCallbacks(followRun);
            tickPending = true;
            nextDue = due;
            bg.postDelayed(followRun, delay);
        }
    }

    private final Runnable followRun = new Runnable() {
        @Override
        public void run() {
            tickPending = false;
            if (!follow) return;
            try {
                HxAccessibilityService svc = HxAccessibilityService.instance;
                if (svc == null) {
                    main.post(() -> setStatus("خدمة إمكانية الوصول متوقفة، فعّلها من الإعدادات"));
                } else {
                    HxAccessibilityService.Snap sn = svc.snap();
                    if (sn != null && !getPackageName().equals(sn.pkg)) {
                        final Bd bd = parseBoard(sn);
                        if (bd.found > 0) main.post(() -> onFollowBoard(bd));
                        else {
                            final Rp r = replay(sn.texts);
                            main.post(() -> onFollowRead(r));
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            scheduleTick(400);
        }
    };

    private void onFollowRead(Rp r) {
        if (!follow) return;
        if (r.tokens == 0) {
            if (lastFollowFen == null) {
                lastFollowFen = START_FEN;
                vb.loadFen(START_FEN);
                setStatus("ما لقيت نقلات على الشاشة، أفترض بداية لعبة جديدة");
                vNext();
            }
            return;
        }
        if (r.count == 0) {
            if (lastFollowFen == null) setStatus("لقيت نصوصاً لكن ما فهمت منها قائمة نقلات. جرّب «تشخيص»");
            return;
        }
        if (r.fen.equals(lastFollowFen)) return;
        lastFollowFen = r.fen;
        vb.loadFen(r.fen);
        vNext();
        setStatus("قرأت " + r.count + " نقلة، آخرها " + "\u200E" + r.last + "\u200E");
    }

    private void startFollow() {
        if (HxAccessibilityService.instance == null) {
            setStatus("فعّل خدمة hosnyX من إمكانية الوصول ثم اضغط «ابدأ»");
            hideMenu();
            startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        follow = true;
        vmode = true;
        lastFollowFen = null;
        candKey = null;
        acceptedKey = null;
        acceptedBoard = null;
        curWhiteToMove = true;
        setStatus("يقرأ الرقعة…");
        HxAccessibilityService.listener = () -> scheduleTick(100); // react the moment the other app's screen changes
        bubble.setBackgroundResource(R.drawable.bubble_bg_auto);
        updateStartText();
        hideMenu();
        bg.removeCallbacks(followRun);
        scheduleTick(0);
    }

    private void stopFollow() {
        follow = false;
        HxAccessibilityService.listener = null;
        bg.removeCallbacks(followRun);
        closeTap();
        clearArrows();
        hideBanner();
        if (bubble != null) bubble.setBackgroundResource(R.drawable.bubble_bg);
        updateStartText();
    }

    private void updateStartText() {
        if (btnStart != null) btnStart.setText(follow ? "■  إيقاف" : "▶  ابدأ");
    }

    private FrameLayout reportView;

    private void probeNow() {
        final HxAccessibilityService svc = HxAccessibilityService.instance;
        if (svc == null) {
            setStatus("فعّل خدمة hosnyX من إمكانية الوصول ثم أعد الضغط");
            hideMenu();
            startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        hideMenu();
        Toast.makeText(this, "يفحص التطبيق الظاهر خلف الفقاعة…", Toast.LENGTH_SHORT).show();
        bg.post(() -> {
            String r;
            try {
                r = svc.probe();
                HxAccessibilityService.Snap sn = svc.snap();
                if (sn != null) {
                    Bd bd = parseBoard(sn);
                    r = "الرقعة: " + bd.found + "/64 مربع | أبيض " + bd.white + " | أسود " + bd.black
                            + (bd.ok ? " | صالحة" : " | " + bd.why)
                            + (bd.rect != null ? " | مكانها " + bd.rect[0] + "," + bd.rect[1] + " حجم " + bd.rect[2] + (bd.whiteBottom ? " | الأبيض تحت" : " | الأسود تحت") : " | المكان غير معروف")
                            + "\n\n" + r;
                }
            } catch (Throwable t) {
                r = "تعذّر الفحص: " + t;
            }
            final String rep = r;
            main.post(() -> showReport(rep));
        });
    }

    private void showReport(String text) {
        if (reportView != null) {
            try {
                wm.removeView(reportView);
            } catch (Exception ignored) {
            }
        }
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), dp(10), dp(12), dp(12));
        col.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFFE8E8E8);
        tv.setTextSize(12.5f);
        tv.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        col.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        col.addView(button("إغلاق", true, v -> {
            try {
                wm.removeView(reportView);
            } catch (Exception ignored) {
            }
            reportView = null;
        }), lpRow(0));
        reportView = new FrameLayout(this);
        reportView.setBackgroundResource(R.drawable.panel_bg);
        reportView.addView(col);
        WindowManager.LayoutParams lp = overlayLp(Math.min(sw - dp(24), dp(340)), Math.min(sh - dp(120), dp(520)), dp(12), dp(60), true);
        wm.addView(reportView, lp);
    }

    private void closeTap() {
        if (tapView != null) {
            try {
                wm.removeView(tapView);
            } catch (Exception ignored) {
            }
            tapView = null;
        }
    }

    private void openTap() {
        if (!hasRegion) return;
        closeTap();
        String h = vb.white ? "أدخل نقلة الأبيض: اضغط المنطلق ثم الوصول" : "أدخل نقلة الأسود: اضغط المنطلق ثم الوصول";
        tapView = new TapView(this, whiteBottom, h, (f, t) -> {
            String err = vb.move(f, t, null);
            if (err != null) {
                Toast.makeText(this, err, Toast.LENGTH_SHORT).show();
                return;
            }
            closeTap();
            vNext();
        });
        wm.addView(tapView, overlayLp(rs, rs, rl, rt, true));
        try { // keep the bubble above the grid
            wm.removeView(bubble);
            wm.addView(bubble, bubbleLp);
        } catch (Exception ignored) {
        }
    }

    private void vStart() {
        if (!hasRegion) {
            setStatus("حدّد الرقعة أولاً");
            showMenu();
            return;
        }
        stopAuto();
        vmode = true;
        vb.reset();
        hideMenu();
        vNext();
    }

    /** The virtual position changed: wipe the old arrows and either analyse (my turn) or wait for the opponent's move. */
    private void vNext() {
        vmode = true;
        stopAuto();
        bestFrom = null;
        clearArrows();
        hideBanner();
        lastGrid = new float[]{0, 0, rs / 8f};
        prevBoard = new char[8][8];
        for (int r = 0; r < 8; r++) prevBoard[r] = vb.b[r].clone();
        if (vb.white == whiteBottom) vAnalyze();
        else if (follow) {
            showBanner("⏳ ينتظر نقلة الخصم…");
        } else {
            showBanner("⏳ أدخل نقلة الخصم على الشبكة");
            setStatus("أدخل نقلة الخصم: اضغط مربع الانطلاق ثم الوصول");
            openTap();
        }
    }

    private void vAnalyze() {
        closeTap();
        inFlight = true;
        final int id = ++cycleId;
        curFen = vb.fen();
        showBanner("… يحلّل");
        requestEngine(curFen);
        main.postDelayed(() -> {
            if (inFlight && id == cycleId) endCycle("انتهت مهلة المحرك، حاول مرة ثانية");
        }, 25000);
    }

    private void vEnterMove() {
        if (!hasRegion) {
            setStatus("حدّد الرقعة أولاً");
            return;
        }
        vmode = true;
        stopAuto();
        hideMenu();
        if (tapView != null) {
            closeTap();
            return;
        }
        lastGrid = new float[]{0, 0, rs / 8f};
        openTap();
    }

    private void vApplyBest() {
        if (bestFrom == null) {
            setStatus("ما فيه نقلة مقترحة الآن");
            return;
        }
        Character pr = bestPromo == null || bestPromo.isEmpty() ? null : bestPromo.charAt(0);
        String err = vb.move(bestFrom, bestTo, pr);
        if (err != null) {
            setStatus(err);
            return;
        }
        hideMenu();
        vNext();
    }

    private void vUndo() {
        if (!vb.undo()) {
            setStatus("ما فيه شي للتراجع");
            return;
        }
        hideMenu();
        vNext();
    }

    private void clearArrows() {
        arrows.set(null);
        arrowSegs.clear();
        arrowsShown = false;
    }

    /** Calibration: learn the piece shapes from the start position shown on the screen. */
    private void calibrateNow() {
        if (inFlight) return;
        if (!hasRegion) {
            setStatus("حدّد الرقعة أولاً");
            return;
        }
        stopAuto();
        inFlight = true;
        hideMenu();
        hideBanner();
        clearArrows();
        bubble.setVisibility(View.INVISIBLE);
        main.postDelayed(() -> bg.post(() -> {
            captureOn(700);
            int[] raw = grabRegion();
            captureOff();
            main.post(() -> bubble.setVisibility(View.VISIBLE));
            if (raw == null) {
                endCycle("ما قدرت ألتقط الشاشة. جرّب مرة ثانية");
                return;
            }
            int s = raw[raw.length - 1];
            int[] px = java.util.Arrays.copyOf(raw, s * s);
            if (looksBlack(px, s)) {
                endCycle(blockedMsg());
                return;
            }
            String err = reader.calibrate(px, s, whiteBottom);
            if (err == null) prefs.edit().putString("tmpl", reader.save()).apply();
            endCycle(err == null ? "تمت المعايرة ✓ الآن اضغط «حلّل» أو «تلقائي»" : err);
        }), 220);
    }

    private static String blockedMsg() {
        return "الشاشة طالعة سودا: هذا التطبيق يمنع التقاط الشاشة، فما أقدر أقرأ الرقعة منه";
    }

    /**
     * One full round. forced = analyse for that side (manual buttons); null = work out whose turn it is from
     * how the board changed (auto).
     */
    private void beginCycle(final Boolean forced) {
        if (inFlight) return;
        vmode = false;
        closeTap();
        inFlight = true;
        final int id = ++cycleId;
        lastFullAt = SystemClock.uptimeMillis();
        hideMenu();
        hideBanner();
        arrows.setVisibility(View.INVISIBLE);
        bubble.setVisibility(View.INVISIBLE);
        main.postDelayed(() -> bg.post(() -> doRead(id, forced)), 160);
    }

    private static int countDiff(char[][] a, char[][] b) {
        int n = 0;
        for (int r = 0; r < 8; r++)
            for (int f = 0; f < 8; f++) if (a[r][f] != b[r][f]) n++;
        return n;
    }

    private void restoreOld() {
        main.post(() -> {
            if (arrowsShown) arrows.setVisibility(View.VISIBLE);
            if (!lastBannerText.isEmpty()) showBanner(lastBannerText);
            inFlight = false;
        });
    }

    private void doRead(int id, Boolean forced) {
        captureOn(700);
        int[] raw = grabRegion();
        captureOff();
        main.post(() -> bubble.setVisibility(View.VISIBLE));
        if (raw == null) {
            if (forced == null && prevBoard != null) restoreOld();
            else endCycle("ما قدرت ألتقط الشاشة. جرّب مرة ثانية");
            return;
        }
        int s = raw[raw.length - 1];
        int[] px = java.util.Arrays.copyOf(raw, s * s);
        if (looksBlack(px, s)) {
            endCycle(blockedMsg());
            return;
        }
        String pl = reader.read(px, s, whiteBottom);
        final float[] g = reader.lastGrid();
        final char[][] nb = reader.lastBoard();
        lastGrid = g; // the fingerprints below and the later polls must use the same grid
        refSig = computeSig((x, y) -> px[y * s + x], s, g);
        pendingSig = null;
        String bad = BoardReader.validate(pl);
        if (bad != null) {
            if (forced == null && prevBoard != null) {
                restoreOld(); // a bad read in the middle of a game: keep what was shown
            } else {
                endCycle("ما قدرت أقرأ الرقعة: " + bad + "\nتأكد من التحديد ومن اتجاه الرقعة");
            }
            return;
        }
        if (forced == null && prevBoard != null && countDiff(prevBoard, nb) < 2) {
            // nothing changed, or only one square looks different: that is a misread or a highlight, not a move
            restoreOld();
            return;
        }
        lastPx = px;
        lastS = s;
        boolean whiteToMove;
        if (forced != null) whiteToMove = forced;
        else if (prevBoard == null) whiteToMove = whiteBottom;
        else {
            Boolean mw = moverIsWhite(prevBoard, nb);
            whiteToMove = mw == null ? whiteBottom : !mw;
        }
        main.post(this::clearArrows); // a real move was played: the old arrows go now
        prevBoard = nb;
        prevPlacement = pl;
        if (forced == null && whiteToMove != whiteBottom) {
            main.post(() -> {
                showBanner("⏳ ينتظر نقلة الخصم…");
                setStatus("ينتظر نقلة الخصم");
                inFlight = false;
            });
            return;
        }
        final String fen = BoardReader.toFen(pl, whiteToMove);
        main.post(() -> {
            curFen = fen;
            showBanner("… يحلّل");
            requestEngine(fen);
            main.postDelayed(() -> {
                if (inFlight && id == cycleId) endCycle("انتهت مهلة المحرك، حاول مرة ثانية");
            }, 25000);
        });
    }

    /** Who just moved: the colour of the pieces that appeared on squares that changed. null if unclear. */
    private static Boolean moverIsWhite(char[][] a, char[][] b) {
        int w = 0, k = 0;
        for (int r = 0; r < 8; r++)
            for (int f = 0; f < 8; f++) {
                char x = a[r][f], y = b[r][f];
                if (x != y && y != 0) {
                    if (Character.isUpperCase(y)) w++;
                    else k++;
                }
            }
        if (w == k) return null;
        return w > k;
    }

    private void endCycle(final String msg) {
        main.post(() -> {
            inFlight = false;
            if (arrowsShown) arrows.setVisibility(View.VISIBLE);
            setStatus(msg);
            showBanner(msg.length() > 60 ? msg.substring(0, 58) + "…" : msg.replace('\n', ' '));
            showMenu();
        });
    }

    // ------------------------------------------------------------------ auto mode

    private final Runnable pollRun = new Runnable() {
        @Override
        public void run() {
            if (!auto) return;
            try {
                pollOnce();
            } catch (Exception ignored) {
            }
            bg.postDelayed(this, 800);
        }
    };

    private void pollOnce() {
        if (inFlight || menuShown || !hasRegion || !reader.calibrated) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastFullAt < 1200) return; // do not go round again straight away
        if (refSig == null) {
            if (now - lastFullAt > 3000) main.post(() -> beginCycle(null));
            return;
        }
        // one picture only: the capture runs for this instant and is paused again
        int[] sig = null;
        if (captureOn(250)) sig = grabSig();
        captureOff();
        if (sig == null) return; // the screen did not change at all
        if (sigChanged(sig, refSig, sampleMask()) > 0) {
            if (pendingSig != null && sigChanged(sig, pendingSig, null) == 0) {
                pendingSig = null;
                main.post(() -> beginCycle(null)); // the board changed and has settled
            } else {
                pendingSig = sig;
            }
        } else {
            pendingSig = null;
        }
    }

    private void startAuto() {
        if (!ready()) return;
        auto = true;
        refSig = null;
        pendingSig = null;
        prevBoard = null;
        prevPlacement = "";
        lastFullAt = 0;
        bubble.setBackgroundResource(R.drawable.bubble_bg_auto);
        updateAutoText();
        hideMenu();
        beginCycle(null);
        bg.postDelayed(pollRun, 1500);
    }

    private void stopAuto() {
        if (!auto) return;
        auto = false;
        bg.removeCallbacks(pollRun);
        if (bubble != null) bubble.setBackgroundResource(R.drawable.bubble_bg);
        updateAutoText();
    }

    // ------------------------------------------------------------------ views

    private WindowManager.LayoutParams overlayLp(int w, int h, int x, int y, boolean touchable) {
        int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        if (!touchable) flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h, type, flags, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = x;
        lp.y = y;
        if (Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * d);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void showBubble() {
        bubble = new ImageView(this);
        bubble.setImageResource(R.drawable.ic_knight);
        bubble.setBackgroundResource(R.drawable.bubble_bg);
        bubble.setPadding(dp(11), dp(11), dp(11), dp(11));
        bubble.setElevation(dp(6));
        int size = dp(58);
        bubbleLp = overlayLp(size, size, dp(6), sh / 4, true);
        bubble.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy, sx, sy;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX();
                        sy = e.getRawY();
                        dx = bubbleLp.x - sx;
                        dy = bubbleLp.y - sy;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.hypot(e.getRawX() - sx, e.getRawY() - sy) > dp(8)) moved = true;
                        if (moved) {
                            bubbleLp.x = Math.max(0, Math.min((int) (e.getRawX() + dx), sw - bubbleLp.width));
                            bubbleLp.y = Math.max(0, Math.min((int) (e.getRawY() + dy), sh - bubbleLp.height));
                            wm.updateViewLayout(bubble, bubbleLp);
                            if (menuShown) placeMenu();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) {
                            if (menuShown) hideMenu();
                            else showMenu();
                        }
                        return true;
                    default:
                        return true;
                }
            }
        });
        wm.addView(bubble, bubbleLp);
        buildMenu();
        buildBanner();
        setStatus("افتح لعبتك ثم اضغط «ابدأ». يعرف الرقعة ولونك وحده");
    }

    private TextView button(String t, boolean accent, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(t);
        b.setTextColor(accent ? 0xFF0B0B0B : 0xFFFFFFFF);
        b.setTextSize(13.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackgroundResource(accent ? R.drawable.btn_accent_bg : R.drawable.btn_bg);
        b.setPadding(dp(8), dp(10), dp(8), dp(10));
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams lpRow(float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(weight > 0 ? 0 : LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, weight);
        p.topMargin = dp(6);
        if (weight > 0) p.setMarginEnd(dp(6));
        return p;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void buildMenu() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), dp(10), dp(12), dp(12));
        col.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        TextView title = new TextView(this);
        title.setText("♞  hosnyX");
        title.setTextColor(GREEN);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);

        status = new TextView(this);
        status.setTextColor(0xFFD0D0D0);
        status.setTextSize(12.5f);
        status.setPadding(0, dp(6), 0, dp(4));
        col.addView(status);

        btnStart = button("", true, v -> {
            if (follow) {
                stopFollow();
                setStatus("تم الإيقاف");
            } else startFollow();
        });
        updateStartText();
        col.addView(btnStart, lpRow(0));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(button("▣ رقعة يدوي", false, v -> startSelect()), lpRow(1));
        btnWho = button("", false, v -> {
            whiteBottom = !whiteBottom;
            saveRegion();
            lastFollowFen = null; // read again and draw for the new side
            acceptedKey = null;
            acceptedBoard = null;
            updateDirText();
        });
        updateDirText();
        row.addView(btnWho, lpRow(1));
        col.addView(row, lpRow(0));

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.addView(button("⚙ فتح التطبيق", false, v -> {
            hideMenu();
            startActivity(new Intent(OverlayService.this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }), lpRow(1));
        btnLevel = button("", false, v -> {
            level = (level + 1) % LEVEL_MS.length;
            saveRegion();
            updateLevelText();
        });
        updateLevelText();
        row3.addView(btnLevel, lpRow(1));
        col.addView(row3, lpRow(0));

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.addView(button("تشخيص", false, v -> probeNow()), lpRow(1));
        row2.addView(button("إغلاق", false, v -> stopSelf()), lpRow(1));
        col.addView(row2, lpRow(0));

        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        menu = new FrameLayout(this);
        menu.setBackgroundResource(R.drawable.panel_bg);
        menu.addView(sv);

        menuLp = overlayLp(dp(272), Math.min(dp(400), sh - dp(60)), 0, 0, true);
        menuLp.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        menu.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_OUTSIDE) hideMenu();
            return false;
        });
    }

    private void buildBanner() {
        banner = new TextView(this);
        banner.setTextColor(0xFFFFFFFF);
        banner.setTextSize(16);
        banner.setTypeface(Typeface.DEFAULT_BOLD);
        banner.setGravity(Gravity.CENTER);
        banner.setBackgroundResource(R.drawable.banner_bg);
        banner.setPadding(dp(16), dp(9), dp(16), dp(9));
        banner.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        bannerLp = overlayLp(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, 0, 0, false);
        bannerLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
    }

    private void showBanner(String t) {
        if (banner == null || t == null || t.isEmpty()) return;
        lastBannerText = t;
        banner.setText(t);
        bannerLp.y = hasRegion && rt > dp(70) ? rt - dp(58) : Math.min(sh - dp(90), (hasRegion ? rt + rs : sh / 2) + dp(14));
        banner.setVisibility(View.VISIBLE);
        if (!bannerAdded) {
            wm.addView(banner, bannerLp);
            bannerAdded = true;
        } else {
            wm.updateViewLayout(banner, bannerLp);
        }
    }

    private void hideBanner() {
        if (bannerAdded) banner.setVisibility(View.INVISIBLE);
    }

    private void updateDirText() {
        if (btnWho != null) btnWho.setText(whiteBottom ? "تحت: أبيض ⚪" : "تحت: أسود ⚫");
    }

    private void updateLevelText() {
        if (btnLevel != null) btnLevel.setText("القوة: " + LEVEL_NAME[level]);
    }

    private void updateAutoText() {
        if (btnAuto != null) btnAuto.setText(auto ? "⏹  إيقاف التلقائي" : "▶  تلقائي: يتابع اللعب ويحلّل");
    }

    private void placeMenu() {
        boolean right = bubbleLp.x + bubbleLp.width / 2 < sw / 2;
        menuLp.x = right ? bubbleLp.x + bubbleLp.width + dp(8) : Math.max(0, bubbleLp.x - dp(272) - dp(8));
        menuLp.y = Math.max(dp(24), Math.min(bubbleLp.y, sh - menuLp.height - dp(24)));
        wm.updateViewLayout(menu, menuLp);
    }

    private void showMenu() {
        if (menuShown || menu == null) return;
        menuShown = true;
        menuLp.x = 0;
        menuLp.y = 0;
        wm.addView(menu, menuLp);
        placeMenu();
    }

    private void hideMenu() {
        if (!menuShown) return;
        menuShown = false;
        try {
            wm.removeView(menu);
        } catch (Exception ignored) {
        }
    }

    private void setStatus(String s) {
        if (status != null) status.setText(s);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        auto = false;
        follow = false;
        HxAccessibilityService.listener = null;
        if (bg != null) bg.removeCallbacksAndMessages(null);
        hideMenu();
        for (View v : new View[]{bubble, arrows, selectView, tapView, reportView, engine, bannerAdded ? banner : null}) {
            if (v != null) {
                try {
                    wm.removeView(v);
                } catch (Exception ignored) {
                }
            }
        }
        if (engine != null) engine.destroy();
        if (vdisplay != null) vdisplay.release();
        if (imageReader != null) imageReader.close();
        if (projection != null) {
            try {
                projection.stop();
            } catch (Exception ignored) {
            }
        }
        synchronized (lock) {
            if (held != null) held.close();
            held = null;
            if (shotBmp != null) shotBmp.recycle();
            shotBmp = null;
        }
        if (bgThread != null) bgThread.quitSafely();
        if (imgThread != null) imgThread.quitSafely();
    }
}
