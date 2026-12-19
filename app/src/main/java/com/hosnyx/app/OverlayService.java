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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Floating knight bubble that sits on top of other apps. From its menu the person selects the board they
 * see on the screen; the app reads the position, asks the engine and draws the best moves as arrows.
 * Nothing is ever tapped or changed in the other app.
 */
public class OverlayService extends Service {
    static final String CH = "hx_overlay";
    private static final int GREEN = 0xFF81B64C, ORANGE = 0xFFF5A623, RED = 0xFFE0645C;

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
    private LinearLayout menu;
    private WindowManager.LayoutParams menuLp;
    private boolean menuShown;
    private TextView status, btnDir;
    private SelectView selectView;
    private ArrowView arrows;
    private WebView engine;
    private boolean engineReady;
    private String pendingFen;

    // state
    private int rl, rt, rs;
    private boolean hasRegion, whiteBottom = true, busy;
    private String lastFen = "";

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
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            stopSelf();
                        }
                    });
                }
            }, main);
            reader.load(prefs.getString("tmpl", ""));
            whiteBottom = prefs.getBoolean("wb", true);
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
        r.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            @Override
            public void onImageAvailable(ImageReader rd) {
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
        arrows.set(null);
        wm.updateViewLayout(arrows, overlayLp(sw, sh, 0, 0, false));
        setStatus("تغيّر اتجاه الشاشة: حدّد الرقعة من جديد");
    }

    /** Copies the chosen square of the screen into pixels (ARGB). Returns null when no picture is available. */
    private int[] grabRegion() {
        synchronized (lock) {
            if (held == null) return null;
            Image.Plane pl = held.getPlanes()[0];
            ByteBuffer buf = pl.getBuffer();
            int stride = pl.getRowStride(), px = pl.getPixelStride();
            int w = held.getWidth(), h = held.getHeight();
            int x0 = Math.max(0, Math.min(rl, w - 8)), y0 = Math.max(0, Math.min(rt, h - 8));
            int s = Math.min(rs, Math.min(w - x0, h - y0));
            if (s < 64) return null;
            int[] out = new int[s * s + 1];
            for (int y = 0; y < s; y++) {
                int base = (y0 + y) * stride + x0 * px;
                for (int x = 0; x < s; x++) {
                    int o = base + x * px;
                    out[y * s + x] = 0xFF000000 | ((buf.get(o) & 255) << 16) | ((buf.get(o + 1) & 255) << 8) | (buf.get(o + 2) & 255);
                }
            }
            out[s * s] = s; // last slot carries the side length
            return out;
        }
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
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        onEngineResult(json);
                    }
                });
            }

            @JavascriptInterface
            public void onError(final String e) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        setStatus("خطأ في المحرك: " + e);
                    }
                });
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
        engine.evaluateJavascript("analyze('" + fen + "',1800,3)", null);
    }

    private static String sq(int file, int rank) {
        return "" + (char) ('a' + file) + (rank + 1);
    }

    private void onEngineResult(String json) {
        busy = false;
        try {
            JSONObject o = new JSONObject(json);
            JSONArray mv = o.getJSONArray("moves");
            if (mv.length() == 0) {
                setStatus("ما فيه نقلات ممكنة في هذه الوضعية (مات أو تعادل)");
                return;
            }
            float[] g = reader.lastGrid();
            int[] cols = {GREEN, ORANGE, RED};
            List<ArrowView.Arrow> list = new ArrayList<>();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < mv.length() && i < 3; i++) {
                JSONObject m = mv.getJSONObject(i);
                String from = m.getString("from"), to = m.getString("to");
                int sc = m.getInt("s");
                ArrowView.Arrow a = new ArrowView.Arrow();
                float[] p1 = center(from, g), p2 = center(to, g);
                a.x1 = p1[0];
                a.y1 = p1[1];
                a.x2 = p2[0];
                a.y2 = p2[1];
                a.width = g[2] * (i == 0 ? 0.17f : 0.13f);
                a.color = cols[i];
                String ev = Math.abs(sc) > 29000 ? (sc > 0 ? "مات" : "-مات") : String.format(java.util.Locale.US, "%+.1f", sc / 100f);
                a.label = from + "→" + to + " " + ev;
                list.add(a);
                sb.append(i == 0 ? "الأفضل: " : "ثم: ").append(from).append("→").append(to).append(" (").append(ev).append(")  ");
            }
            arrows.set(list);
            arrows.setVisibility(View.VISIBLE);
            setStatus(sb.toString().trim());
        } catch (Exception e) {
            setStatus("تعذّر قراءة نتيجة المحرك");
        }
    }

    /** Screen position of the centre of a square like "e4", using the grid found when the picture was read. */
    private float[] center(String s, float[] g) {
        int file = s.charAt(0) - 'a', rank = s.charAt(1) - '1';
        int col = whiteBottom ? file : 7 - file;
        int row = whiteBottom ? 7 - rank : rank;
        return new float[]{rl + g[0] + (col + 0.5f) * g[2], rt + g[1] + (row + 0.5f) * g[2]};
    }

    // ------------------------------------------------------------------ actions

    private void saveRegion() {
        prefs.edit().putInt("rl", rl).putInt("rt", rt).putInt("rs", rs).putInt("sw", sw).putInt("sh", sh)
                .putBoolean("has", hasRegion).putBoolean("wb", whiteBottom).apply();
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
        hideMenu();
        bubble.setVisibility(View.INVISIBLE);
        arrows.set(null);
        selectView = new SelectView(this, new SelectView.Callback() {
            @Override
            public void done(Rect r) {
                wm.removeView(selectView);
                selectView = null;
                bubble.setVisibility(View.VISIBLE);
                if (r != null) {
                    rl = r.left;
                    rt = r.top;
                    rs = r.width();
                    hasRegion = true;
                    saveRegion();
                    setStatus(reader.calibrated
                            ? "تم تحديد الرقعة. اضغط «حلّل» (أو «معايرة» لو تغيّر شكل القطع)"
                            : "تم تحديد الرقعة. ضع الرقعة على وضع البداية ثم اضغط «معايرة»");
                }
                showMenu();
            }
        });
        wm.addView(selectView, overlayLp(sw, sh, 0, 0, true));
    }

    private void runCapture(final boolean calibrate, final boolean whiteToMove) {
        if (busy) return;
        if (!hasRegion) {
            setStatus("حدّد الرقعة أولاً");
            return;
        }
        if (!calibrate && !reader.calibrated) {
            setStatus("اضغط «معايرة» والرقعة على وضع البداية أولاً");
            return;
        }
        busy = true;
        hideMenu();
        bubble.setVisibility(View.INVISIBLE);
        arrows.setVisibility(View.INVISIBLE);
        // wait until the screen no longer shows our own windows, then take the picture
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                bg.post(new Runnable() {
                    @Override
                    public void run() {
                        final int[] raw = grabRegion();
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                bubble.setVisibility(View.VISIBLE);
                            }
                        });
                        if (raw == null) {
                            fail("ما قدرت ألتقط الشاشة. جرّب مرة ثانية");
                            return;
                        }
                        int s = raw[raw.length - 1];
                        int[] px = java.util.Arrays.copyOf(raw, s * s);
                        if (calibrate) {
                            final String err = reader.calibrate(px, s, whiteBottom);
                            if (err == null) prefs.edit().putString("tmpl", reader.save()).apply();
                            finishOp(err == null ? "تمت المعايرة ✓ الآن اضغط «حلّل»" : err);
                        } else {
                            String pl = reader.read(px, s, whiteBottom);
                            String bad = BoardReader.validate(pl);
                            if (bad != null) {
                                fail(bad + "\nالمقروء: " + pl + "\nتأكد من تحديد الرقعة ومن اتجاهها");
                                return;
                            }
                            final String fen = BoardReader.toFen(pl, whiteToMove);
                            lastFen = fen;
                            main.post(new Runnable() {
                                @Override
                                public void run() {
                                    setStatus("جاري التحليل…\n" + fen);
                                    requestEngine(fen);
                                    main.postDelayed(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (busy) {
                                                busy = false;
                                                setStatus("انتهت مهلة المحرك، حاول مرة ثانية");
                                            }
                                        }
                                    }, 20000);
                                }
                            });
                        }
                    }
                });
            }
        }, 380);
    }

    private void finishOp(final String msg) {
        main.post(new Runnable() {
            @Override
            public void run() {
                busy = false;
                setStatus(msg);
                showMenu();
            }
        });
    }

    private void fail(String msg) {
        finishOp(msg);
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
        setStatus(reader.calibrated ? (hasRegion ? "جاهز. اضغط «حلّل»" : "اضغط «تحديد الرقعة»") : "ابدأ بـ «تحديد الرقعة» ثم «معايرة»");
    }

    private TextView button(String t, boolean accent, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(t);
        b.setTextColor(accent ? 0xFF0B0B0B : 0xFFFFFFFF);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackgroundResource(accent ? R.drawable.btn_accent_bg : R.drawable.btn_bg);
        b.setPadding(dp(8), dp(11), dp(8), dp(11));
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
        menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setBackgroundResource(R.drawable.panel_bg);
        menu.setPadding(dp(12), dp(10), dp(12), dp(12));
        menu.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        TextView title = new TextView(this);
        title.setText("♞  hosnyX");
        title.setTextColor(GREEN);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        menu.addView(title);

        status = new TextView(this);
        status.setTextColor(0xFFD0D0D0);
        status.setTextSize(12.5f);
        status.setPadding(0, dp(6), 0, dp(4));
        menu.addView(status);

        menu.addView(button("▣  تحديد الرقعة", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startSelect();
            }
        }), lpRow(0));
        menu.addView(button("◉  معايرة (الرقعة على وضع البداية)", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runCapture(true, true);
            }
        }), lpRow(0));

        btnDir = button("", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                whiteBottom = !whiteBottom;
                saveRegion();
                updateDirText();
            }
        });
        updateDirText();
        menu.addView(btnDir, lpRow(0));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(button("حلّل للأبيض", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runCapture(false, true);
            }
        }), lpRow(1));
        row.addView(button("حلّل للأسود", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runCapture(false, false);
            }
        }), lpRow(1));
        menu.addView(row, lpRow(0));

        menu.addView(button("إخفاء الأسهم", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                arrows.set(null);
            }
        }), lpRow(0));

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.addView(button("فتح التطبيق", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideMenu();
                startActivity(new Intent(OverlayService.this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        }), lpRow(1));
        row2.addView(button("إغلاق", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopSelf();
            }
        }), lpRow(1));
        menu.addView(row2, lpRow(0));

        menuLp = overlayLp(dp(268), WindowManager.LayoutParams.WRAP_CONTENT, 0, 0, true);
        menuLp.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        menu.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_OUTSIDE) hideMenu();
                return false;
            }
        });
    }

    private void updateDirText() {
        btnDir.setText(whiteBottom ? "اتجاه الرقعة: الأبيض تحت ⇅" : "اتجاه الرقعة: الأسود تحت ⇅");
    }

    private void placeMenu() {
        boolean right = bubbleLp.x + bubbleLp.width / 2 < sw / 2;
        menuLp.x = right ? bubbleLp.x + bubbleLp.width + dp(8) : Math.max(0, bubbleLp.x - dp(268) - dp(8));
        menuLp.y = Math.max(dp(24), Math.min(bubbleLp.y, sh - dp(420)));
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
        hideMenu();
        for (View v : new View[]{bubble, arrows, selectView, engine}) {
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
