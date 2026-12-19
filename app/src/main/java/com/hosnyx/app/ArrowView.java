package com.hosnyx.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Transparent full-screen layer. For every suggested move it draws an arrow from the piece, and at the
 * target square a hollow "ghost" of that same piece, so it is obvious which piece goes where.
 */
final class ArrowView extends View {
    static final class Arrow {
        float x1, y1, x2, y2, cw;
        int color, alpha = 255;
        boolean best;
        String label;
        Bitmap ghost;
    }

    private List<Arrow> items = new ArrayList<>();
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final int[] loc = new int[2];

    ArrowView(Context c) {
        super(c);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        fill.setStyle(Paint.Style.FILL);
        text.setColor(0xFFFFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.DEFAULT_BOLD);
    }

    void set(List<Arrow> list) {
        items = list == null ? new ArrayList<Arrow>() : list;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas cv) {
        getLocationOnScreen(loc);
        cv.translate(-loc[0], -loc[1]);
        // the worst move first, so the best one ends up on top
        for (int i = items.size() - 1; i >= 0; i--) draw(cv, items.get(i));
    }

    private void draw(Canvas cv, Arrow a) {
        float cw = a.cw;
        float dx = a.x2 - a.x1, dy = a.y2 - a.y1;
        float len = (float) Math.hypot(dx, dy);
        if (len < 1) return;
        float ux = dx / len, uy = dy / len;
        int base = a.color & 0x00FFFFFF;
        int arrowCol = ((Math.round(a.alpha * 0.82f)) << 24) | base;
        float w = cw * (a.best ? 0.15f : 0.10f);

        // ring around the square the piece leaves
        line.setStrokeWidth(Math.max(2f, cw * 0.045f));
        line.setColor(((Math.round(a.alpha * 0.75f)) << 24) | base);
        float pad = cw * 0.05f;
        cv.drawRoundRect(new RectF(a.x1 - cw / 2 + pad, a.y1 - cw / 2 + pad, a.x1 + cw / 2 - pad, a.y1 + cw / 2 - pad), cw * 0.12f, cw * 0.12f, line);

        // arrow
        float startOff = cw * 0.34f, tipOff = cw * 0.40f, head = w * 2.6f;
        float sx = a.x1 + ux * startOff, sy = a.y1 + uy * startOff;
        float tx = a.x2 - ux * tipOff, ty = a.y2 - uy * tipOff;
        float bx = tx - ux * head, by = ty - uy * head;
        line.setColor(arrowCol);
        line.setStrokeWidth(w);
        if ((bx - sx) * ux + (by - sy) * uy > 0) cv.drawLine(sx, sy, bx, by, line);
        fill.setColor(arrowCol);
        Path p = new Path();
        p.moveTo(tx, ty);
        p.lineTo(bx - uy * w * 1.25f, by + ux * w * 1.25f);
        p.lineTo(bx + uy * w * 1.25f, by - ux * w * 1.25f);
        p.close();
        cv.drawPath(p, fill);

        // hollow ghost of the piece on the target square
        if (a.ghost != null) {
            bmp.setAlpha(a.alpha);
            cv.drawBitmap(a.ghost, null, new RectF(a.x2 - cw / 2, a.y2 - cw / 2, a.x2 + cw / 2, a.y2 + cw / 2), bmp);
        }

        if (a.label != null) {
            text.setTextSize(cw * 0.26f);
            float tw = text.measureText(a.label);
            float lx = a.x2, ly = a.y2 - cw * 0.62f;
            if (ly - cw * 0.22f < 0) ly = a.y2 + cw * 0.62f;
            RectF r = new RectF(lx - tw / 2 - cw * 0.12f, ly - cw * 0.2f, lx + tw / 2 + cw * 0.12f, ly + cw * 0.2f);
            fill.setColor(0xEA101010);
            cv.drawRoundRect(r, cw * 0.2f, cw * 0.2f, fill);
            line.setStrokeWidth(Math.max(2f, cw * 0.03f));
            line.setColor(0xFF000000 | base);
            cv.drawRoundRect(r, cw * 0.2f, cw * 0.2f, line);
            cv.drawText(a.label, lx, ly + cw * 0.09f, text);
        }
    }
}
