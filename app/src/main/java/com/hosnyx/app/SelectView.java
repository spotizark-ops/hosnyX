package com.hosnyx.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * Full-screen layer for choosing the board on the screen: drag to draw a square, then move it,
 * or drag a corner to resize it. An 8x8 grid is drawn so the person can line it up with the real squares.
 */
final class SelectView extends View {
    interface Callback {
        /** r is the chosen square in screen pixels, or null if cancelled. */
        void done(Rect r);
    }

    private final Callback cb;
    private final float d;
    private final Paint dim = new Paint();
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btn = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bOk = new RectF(), bNo = new RectF();
    private RectF r;
    private int mode; // 0 none, 1 draw, 2 move, 3 resize
    private float ax, ay, lx, ly;
    private int pressed; // 1 ok, 2 cancel

    SelectView(Context c, Callback cb) {
        super(c);
        this.cb = cb;
        d = c.getResources().getDisplayMetrics().density;
        dim.setColor(0x99000000);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(2.5f * d);
        border.setColor(0xFF81B64C);
        grid.setStyle(Paint.Style.STROKE);
        grid.setStrokeWidth(1f * d);
        grid.setColor(0x88FFFFFF);
        dot.setColor(0xFF81B64C);
        txt.setColor(0xFFFFFFFF);
        txt.setTextAlign(Paint.Align.CENTER);
        txt.setTypeface(Typeface.DEFAULT_BOLD);
        txt.setTextSize(16 * d);
    }

    private float minSide() {
        return 120 * d;
    }

    @Override
    protected void onDraw(Canvas cv) {
        int w = getWidth(), h = getHeight();
        if (r == null) {
            cv.drawRect(0, 0, w, h, dim);
            txt.setTextSize(18 * d);
            cv.drawText("اسحب بإصبعك على الرقعة لتحديدها", w / 2f, h * 0.42f, txt);
        } else {
            cv.drawRect(0, 0, w, r.top, dim);
            cv.drawRect(0, r.bottom, w, h, dim);
            cv.drawRect(0, r.top, r.left, r.bottom, dim);
            cv.drawRect(r.right, r.top, w, r.bottom, dim);
            float cw = r.width() / 8f;
            for (int i = 1; i < 8; i++) {
                cv.drawLine(r.left + i * cw, r.top, r.left + i * cw, r.bottom, grid);
                cv.drawLine(r.left, r.top + i * cw, r.right, r.top + i * cw, grid);
            }
            cv.drawRect(r, border);
            float rr = 9 * d;
            cv.drawCircle(r.left, r.top, rr, dot);
            cv.drawCircle(r.right, r.top, rr, dot);
            cv.drawCircle(r.left, r.bottom, rr, dot);
            cv.drawCircle(r.right, r.bottom, rr, dot);
            txt.setTextSize(13 * d);
            float ty = r.top > 40 * d ? r.top - 14 * d : r.bottom + 26 * d;
            cv.drawText("طابق الشبكة مع مربعات الرقعة ثم اضغط تأكيد", w / 2f, ty, txt);
        }
        float bw = 130 * d, bh = 46 * d, by = h - 90 * d, gap = 16 * d;
        bNo.set(w / 2f - gap / 2 - bw, by, w / 2f - gap / 2, by + bh);
        bOk.set(w / 2f + gap / 2, by, w / 2f + gap / 2 + bw, by + bh);
        btn.setColor(pressed == 2 ? 0xFF555555 : 0xFF333333);
        cv.drawRoundRect(bNo, 12 * d, 12 * d, btn);
        txt.setTextSize(16 * d);
        cv.drawText("إلغاء", bNo.centerX(), bNo.centerY() + 6 * d, txt);
        if (r != null) {
            btn.setColor(pressed == 1 ? 0xFF6A9A3C : 0xFF81B64C);
            cv.drawRoundRect(bOk, 12 * d, 12 * d, btn);
            cv.drawText("تأكيد", bOk.centerX(), bOk.centerY() + 6 * d, txt);
        }
    }

    private boolean nearCorner(float x, float y, float cx, float cy) {
        return Math.hypot(x - cx, y - cy) < 34 * d;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = bNo.contains(x, y) ? 2 : (r != null && bOk.contains(x, y) ? 1 : 0);
                if (pressed != 0) {
                    invalidate();
                    return true;
                }
                if (r != null) {
                    if (nearCorner(x, y, r.left, r.top)) startResize(r.right, r.bottom);
                    else if (nearCorner(x, y, r.right, r.top)) startResize(r.left, r.bottom);
                    else if (nearCorner(x, y, r.left, r.bottom)) startResize(r.right, r.top);
                    else if (nearCorner(x, y, r.right, r.bottom)) startResize(r.left, r.top);
                    else if (r.contains(x, y)) {
                        mode = 2;
                        lx = x;
                        ly = y;
                    } else startDraw(x, y);
                } else startDraw(x, y);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pressed != 0) return true;
                if (mode == 1 || mode == 3) setSquare(ax, ay, x, y);
                else if (mode == 2 && r != null) {
                    float dx = x - lx, dy = y - ly;
                    dx = Math.max(-r.left, Math.min(dx, getWidth() - r.right));
                    dy = Math.max(-r.top, Math.min(dy, getHeight() - r.bottom));
                    r.offset(dx, dy);
                    lx = x;
                    ly = y;
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (pressed != 0) {
                    int p = pressed;
                    pressed = 0;
                    boolean hit = p == 2 ? bNo.contains(x, y) : bOk.contains(x, y);
                    invalidate();
                    if (hit && e.getActionMasked() == MotionEvent.ACTION_UP) {
                        if (p == 2) cb.done(null);
                        else {
                            int[] loc = new int[2];
                            getLocationOnScreen(loc);
                            cb.done(new Rect(Math.round(r.left) + loc[0], Math.round(r.top) + loc[1],
                                    Math.round(r.right) + loc[0], Math.round(r.bottom) + loc[1]));
                        }
                    }
                    return true;
                }
                if (mode == 1 && r != null && r.width() < minSide()) r = null;
                mode = 0;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    private void startDraw(float x, float y) {
        mode = 1;
        ax = x;
        ay = y;
        r = null;
    }

    private void startResize(float fx, float fy) {
        mode = 3;
        ax = fx;
        ay = fy;
    }

    /** Square with one corner at (fx,fy) and the opposite corner towards (x,y), kept inside the screen. */
    private void setSquare(float fx, float fy, float x, float y) {
        float dx = x - fx, dy = y - fy;
        float side = Math.max(Math.abs(dx), Math.abs(dy));
        float maxW = dx >= 0 ? getWidth() - fx : fx;
        float maxH = dy >= 0 ? getHeight() - fy : fy;
        side = Math.min(side, Math.min(maxW, maxH));
        if (mode == 3) side = Math.max(side, minSide());
        float l = dx >= 0 ? fx : fx - side;
        float t = dy >= 0 ? fy : fy - side;
        r = new RectF(l, t, l + side, t + side);
    }
}
