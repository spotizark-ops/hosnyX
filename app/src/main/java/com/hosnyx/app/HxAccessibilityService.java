package com.hosnyx.app;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Bitmap;
import android.hardware.HardwareBuffer;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Gives the overlay a single on-demand screenshot (Android 11+), without any screen-recording session. */
public class HxAccessibilityService extends AccessibilityService {
    static volatile HxAccessibilityService instance;
    /** Called (on the main thread) when another app's screen content changes. */
    static volatile Runnable listener;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        Runnable l = listener;
        CharSequence pk = e.getPackageName();
        if (l != null && pk != null && !getPackageName().contentEquals(pk)) l.run();
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(android.content.Intent i) {
        if (instance == this) instance = null;
        return super.onUnbind(i);
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    /** Takes one screenshot and blocks until it arrives. Returns a software ARGB bitmap, or null. Call off the main thread. */
    Bitmap shot(long timeoutMs) {
        if (android.os.Build.VERSION.SDK_INT < 30) return null;
        for (int attempt = 0; attempt < 2; attempt++) {
            final Bitmap[] out = new Bitmap[1];
            final boolean[] throttled = new boolean[1];
            final CountDownLatch l = new CountDownLatch(1);
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                    @Override
                    public void onSuccess(ScreenshotResult r) {
                        try {
                            HardwareBuffer hb = r.getHardwareBuffer();
                            Bitmap hw = Bitmap.wrapHardwareBuffer(hb, r.getColorSpace());
                            if (hw != null) {
                                out[0] = hw.copy(Bitmap.Config.ARGB_8888, false);
                                hw.recycle();
                            }
                            hb.close();
                        } catch (Throwable ignored) {
                        }
                        l.countDown();
                    }

                    @Override
                    public void onFailure(int code) {
                        throttled[0] = code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT;
                        l.countDown();
                    }
                });
                l.await(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (Throwable t) {
                return null;
            }
            if (out[0] != null) return out[0];
            if (!throttled[0]) return null;
            try {
                Thread.sleep(380);
            } catch (InterruptedException e) {
                return null;
            }
        }
        return null;
    }

    private static final Pattern SAN = Pattern.compile("\\b(O-O(?:-O)?|[KQRBN]?[a-h]?[1-8]?x?[a-h][1-8](?:=[QRBN])?)[+#]?(?![a-z0-9])");

    static final class Snap {
        String pkg;
        ArrayList<String> texts = new ArrayList<>();
        ArrayList<int[]> bounds = new ArrayList<>(); // parallel to texts: left, top, right, bottom on screen
    }

    /** Texts of the app in front, in screen order. Null if no window could be read. Call off the main thread. */
    Snap snap() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        Snap sn = new Snap();
        sn.pkg = String.valueOf(root.getPackageName());
        walk(root, sn.texts, sn.bounds, new int[3], 0);
        root.recycle();
        return sn;
    }

    /** Reads the text of the app that is currently in front (not our own windows). Returns a plain report. Call off the main thread. */
    String probe() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return "ما قدرت أقرأ نافذة التطبيق الحالي (النظام أو التطبيق رفض). جرّب والتطبيق مفتوح أمامك.";
        String pkg = String.valueOf(root.getPackageName());
        ArrayList<String> texts = new ArrayList<>();
        int[] c = new int[3]; // nodes, with text, with description
        walk(root, texts, null, c, 0);
        LinkedHashSet<String> uniq = new LinkedHashSet<>(texts);
        int san = 0;
        LinkedHashSet<String> sample = new LinkedHashSet<>();
        for (String t : uniq) {
            Matcher m = SAN.matcher(t);
            while (m.find()) {
                if (m.group(1).length() >= 2) {
                    san++;
                    if (sample.size() < 12) sample.add(m.group(1));
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("التطبيق: ").append(pkg).append('\n');
        sb.append("عناصر: ").append(c[0]).append("  | فيها نص: ").append(c[1]).append("  | فيها وصف: ").append(c[2]).append('\n');
        sb.append("كلمات تشبه نقلات شطرنج: ").append(san);
        if (!sample.isEmpty()) sb.append("  → ").append(String.join(" ", sample));
        sb.append("\n\n");
        if (c[1] + c[2] == 0) sb.append("الواجهة ما تكشف أي نص للنظام (غالباً لوحة رسم واحدة أو أخفت نفسها).");
        else {
            sb.append("نصوص ظاهرة:\n");
            int n = 0;
            for (String t : uniq) {
                if (n++ >= 60) break;
                sb.append("• ").append(t.length() > 70 ? t.substring(0, 70) + "…" : t).append('\n');
            }
        }
        root.recycle();
        return sb.toString();
    }

    private void walk(AccessibilityNodeInfo n, ArrayList<String> out, ArrayList<int[]> bnd, int[] c, int depth) {
        if (n == null || depth > 40 || c[0] > 1500) return;
        c[0]++;
        CharSequence t = n.getText(), d = n.getContentDescription();
        int[] bb = null;
        if (bnd != null) {
            android.graphics.Rect r = new android.graphics.Rect();
            n.getBoundsInScreen(r);
            bb = new int[]{r.left, r.top, r.right, r.bottom};
        }
        if (t != null && t.toString().trim().length() > 0) {
            c[1]++;
            out.add(t.toString().trim());
            if (bnd != null) bnd.add(bb);
        }
        if (d != null && d.toString().trim().length() > 0) {
            c[2]++;
            out.add(d.toString().trim());
            if (bnd != null) bnd.add(bb);
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo ch = n.getChild(i);
            if (ch != null) {
                walk(ch, out, bnd, c, depth + 1);
                ch.recycle();
            }
        }
    }
}
