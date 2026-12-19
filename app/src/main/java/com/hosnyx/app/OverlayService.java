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
    private HandlerThread bgThread;
    private Handler bg;
    private SharedPreferences prefs;
    private final BoardReader reader = new BoardReader();
    private float d;

    // screen capture
    private MediaProjection projection;
    private ImageReader imageReader;
    private VirtualDisplay vdisplay;
    private int sw, sh, dpi;
    private Image held;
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
    }

    @SuppressWarnings("deprecation")
    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        startForegroundCompat();
        if (i != null && "stop".equals(i.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (projection == null && i != null && i.hasExtra("code")) {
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

    private void startForegroundCompat() {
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
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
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
        }, bg);
        return r;
    }

    private void setupCapture() {
        readMetrics();
        imageReader = newReader();
        vdisplay = projection.createVirtualDisplay("hx", sw, sh, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.getSurface(), null, bg);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (projection == null || vdisplay == null) return;
        int ow = sw, oh = sh;
        readMetrics();
        if (ow == sw && oh == sh) return;
        ImageReader old = imageReader;
        imageReader = newReader();
        vdisplay.resize(sw, sh, dpi);
        vdisplay.setSurface(imageReader.getSurface());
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

    private static boolean sigDiffers(int[] a, int[] b, boolean[] mask) {
        for (int sq = 0; sq < 64; sq++) {
            if (mask != null && mask[sq]) continue;
            int t = 0;
            for (int k = 0; k < 25; k++) t += Math.abs(a[sq * 25 + k] - b[sq * 25 + k]);
            if (t / 25 > 9) return true;
        }
        return false;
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

    /** Squares covered by our own arrows or bubble: their pixels are not the other app's, so they are not compared. */
    private boolean[] coverMask() {
        boolean[] m = new boolean[64];
        float ox = lastGrid[0], oy = lastGrid[1], cw = lastGrid[2];
        if (cw <= 0) return m;
        for (float[] sg : arrowSegs) {
            float x1 = sg[0] - rl, y1 = sg[1] - rt, x2 = sg[2] - rl, y2 = sg[3] - rt;
            float dx = x2 - x1, dy = y2 - y1, len = (float) Math.hypot(dx, dy);
            if (len < 1) continue;
            float px = -dy / len, py = dx / len;
            int steps = Math.max(2, (int) (len / (cw * 0.2f)));
            for (int i = 0; i <= steps; i++) {
                float x = x1 + dx * i / steps, y = y1 + dy * i / steps;
                for (int o = -1; o <= 1; o++) mark(m, x + px * o * cw * 0.32f, y + py * o * cw * 0.32f, ox, oy, cw);
            }
        }
        if (bubble != null && bubbleLp != null) {
            for (int r = 0; r < 8; r++)
                for (int c = 0; c < 8; c++) {
                    float l = rl + ox + c * cw, t = rt + oy + r * cw;
                    if (l < bubbleLp.x + bubbleLp.width && l + cw > bubbleLp.x && t < bubbleLp.y + bubbleLp.height && t + cw > bubbleLp.y)
                        m[r * 8 + c] = true;
                }
        }
        return m;
    }

    private static void mark(boolean[] m, float x, float y, float ox, float oy, float cw) {
        int c = (int) Math.floor((x - ox) / cw), r = (int) Math.floor((y - oy) / cw);
        if (c >= 0 && c < 8 && r >= 0 && r < 8) m[r * 8 + c] = true;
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
                arrowSegs.add(new float[]{a.x1, a.y1, a.x2, a.y2});
                String mt = "\u200E" + from + "→" + to + (promo.isEmpty() ? "" : "=" + promo.toUpperCase()) + "\u200E";
                sb.append(i == 0 ? "الأفضل: " : "  |  ثم: ").append(mt).append(" (").append(ev).append(")");
                if (i == 0) bannerText = glyphAt(from) + "  العب  " + mt + "   " + ev;
            }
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

    private Bitmap makeGhost(String sq, int color) {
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
            int[] raw = grabRegion();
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
     * how the board changed (auto). keepalive = only a re-check, keep showing the old arrows if nothing changed.
     */
    private void beginCycle(final boolean keepalive, final Boolean forced) {
        if (inFlight) return;
        inFlight = true;
        final int id = ++cycleId;
        lastFullAt = SystemClock.uptimeMillis();
        hideMenu();
        hideBanner();
        arrows.setVisibility(View.INVISIBLE);
        bubble.setVisibility(View.INVISIBLE);
        main.postDelayed(() -> bg.post(() -> doRead(id, keepalive, forced)), keepalive ? 170 : 200);
    }

    private void doRead(int id, boolean keepalive, Boolean forced) {
        int[] raw = grabRegion();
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
        String pl = reader.read(px, s, whiteBottom);
        final float[] g = reader.lastGrid();
        final char[][] nb = reader.lastBoard();
        lastGrid = g;
        lastPx = px;
        lastS = s;
        refSig = computeSig((x, y) -> px[y * s + x], s, g);
        pendingSig = null;
        String bad = BoardReader.validate(pl);
        if (bad != null) {
            endCycle("ما قدرت أقرأ الرقعة: " + bad + "\nتأكد من التحديد ومن اتجاه الرقعة");
            return;
        }
        boolean samePos = pl.equals(prevPlacement);
        if (samePos && forced == null) {
            // nothing really changed (a highlight, a touch): bring back what was on screen
            main.post(() -> {
                if (arrowsShown) arrows.setVisibility(View.VISIBLE);
                if (!lastBannerText.isEmpty()) showBanner(lastBannerText);
                inFlight = false;
            });
            return;
        }
        boolean whiteToMove;
        if (forced != null) whiteToMove = forced;
        else if (prevBoard == null) whiteToMove = whiteBottom;
        else {
            Boolean mw = moverIsWhite(prevBoard, nb);
            whiteToMove = mw == null ? whiteBottom : !mw;
        }
        main.post(() -> {
            clearArrows();
        });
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
            bg.postDelayed(this, 450);
        }
    };

    private void pollOnce() {
        if (inFlight || menuShown || !hasRegion || !reader.calibrated) return;
        long now = SystemClock.uptimeMillis();
        if (refSig == null) {
            if (now - lastFullAt > 3000) main.post(() -> beginCycle(false, null));
            return;
        }
        int[] sig = grabSig();
        if (sig == null) return;
        if (sigDiffers(sig, refSig, coverMask())) {
            if (pendingSig != null && !sigDiffers(sig, pendingSig, null)) {
                pendingSig = null;
                main.post(() -> beginCycle(false, null)); // the board changed and has settled
            } else {
                pendingSig = sig;
            }
            return;
        }
        pendingSig = null;
        if (arrowsShown && now - lastFullAt > 7000) main.post(() -> beginCycle(true, null));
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
        beginCycle(false, null);
        bg.postDelayed(pollRun, 700);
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
        setStatus(reader.calibrated ? (hasRegion ? "جاهز. اضغط «حلّل» أو «تلقائي»" : "اضغط «تحديد الرقعة»") : "ابدأ بـ «تحديد الرقعة» ثم «معايرة»");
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

        btnAuto = button("", true, v -> {
            if (auto) {
                stopAuto();
                setStatus("تم إيقاف التلقائي");
            } else startAuto();
        });
        updateAutoText();
        col.addView(btnAuto, lpRow(0));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(button("حلّل للأبيض", false, v -> {
            if (ready()) beginCycle(false, true);
        }), lpRow(1));
        row.addView(button("حلّل للأسود", false, v -> {
            if (ready()) beginCycle(false, false);
        }), lpRow(1));
        col.addView(row, lpRow(0));

        col.addView(button("▣  تحديد الرقعة", false, v -> startSelect()), lpRow(0));
        col.addView(button("◉  معايرة (الرقعة على وضع البداية)", false, v -> calibrateNow()), lpRow(0));

        btnDir = button("", false, v -> {
            whiteBottom = !whiteBottom;
            saveRegion();
            prevBoard = null;
            prevPlacement = "";
            refSig = null;
            updateDirText();
        });
        updateDirText();
        col.addView(btnDir, lpRow(0));

        btnLevel = button("", false, v -> {
            level = (level + 1) % LEVEL_MS.length;
            saveRegion();
            updateLevelText();
        });
        updateLevelText();
        col.addView(btnLevel, lpRow(0));

        col.addView(button("إخفاء الأسهم", false, v -> {
            clearArrows();
            hideBanner();
        }), lpRow(0));

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.addView(button("فتح التطبيق", false, v -> {
            hideMenu();
            startActivity(new Intent(OverlayService.this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }), lpRow(1));
        row2.addView(button("إغلاق", false, v -> stopSelf()), lpRow(1));
        col.addView(row2, lpRow(0));

        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        menu = new FrameLayout(this);
        menu.setBackgroundResource(R.drawable.panel_bg);
        menu.addView(sv);

        menuLp = overlayLp(dp(272), Math.min(dp(560), sh - dp(60)), 0, 0, true);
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
        btnDir.setText(whiteBottom ? "أنا ألعب: الأبيض (تحت) ⇅" : "أنا ألعب: الأسود (تحت) ⇅");
    }

    private void updateLevelText() {
        btnLevel.setText("قوة التحليل: " + LEVEL_NAME[level]);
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
        if (bg != null) bg.removeCallbacksAndMessages(null);
        hideMenu();
        for (View v : new View[]{bubble, arrows, selectView, engine, bannerAdded ? banner : null}) {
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
        }
        if (bgThread != null) bgThread.quitSafely();
    }
}
