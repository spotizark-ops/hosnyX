package com.hosnyx.app;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Bitmap;
import android.hardware.HardwareBuffer;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Gives the overlay a single on-demand screenshot (Android 11+), without any screen-recording session. */
public class HxAccessibilityService extends AccessibilityService {
    static volatile HxAccessibilityService instance;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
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
}
