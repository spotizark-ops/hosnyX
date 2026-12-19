package com.hosnyx.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** Transparent full-screen layer that draws the suggested moves as arrows over the other app's board. */
final class ArrowView extends View {
    static final class Arrow {
        float x1, y1, x2, y2, width;
        String label;
        int color;
    }

    private List<Arrow> items = new ArrayList<>();
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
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
        // draw the worst first so the best move ends up on top
        for (int i = items.size() - 1; i >= 0; i--) draw(cv, items.get(i));
    }

    private void draw(Canvas cv, Arrow a) {
        float dx = a.x2 - a.x1, dy = a.y2 - a.y1;
        float len = (float) Math.hypot(dx, dy);
        if (len < 1) return;
        float ux = dx / len, uy = dy / len;
        float w = a.width;
        int col = (a.color & 0x00FFFFFF) | 0xD0000000;
        line.setColor(col);
        fill.setColor(col);
        line.setStrokeWidth(w);
        float head = w * 2.4f;
        float sx = a.x1 + ux * w * 1.2f, sy = a.y1 + uy * w * 1.2f;
        float bx = a.x2 - ux * head, by = a.y2 - uy * head;
        cv.drawLine(sx, sy, bx, by, line);
        Path p = new Path();
        p.moveTo(a.x2, a.y2);
        p.lineTo(bx - uy * w * 1.15f, by + ux * w * 1.15f);
        p.lineTo(bx + uy * w * 1.15f, by - ux * w * 1.15f);
        p.close();
        cv.drawPath(p, fill);
        if (a.label != null) {
            text.setTextSize(w * 1.55f);
            float tw = text.measureText(a.label);
            float cx = a.x1 + dx * 0.55f, cy = a.y1 + dy * 0.55f;
            RectF r = new RectF(cx - tw / 2 - w * 0.6f, cy - w * 1.1f, cx + tw / 2 + w * 0.6f, cy + w * 1.1f);
            fill.setColor(0xE6101010);
            cv.drawRoundRect(r, w, w, fill);
            line.setStrokeWidth(Math.max(2f, w * 0.12f));
            line.setColor(a.color | 0xFF000000);
            cv.drawRoundRect(r, w, w, line);
            cv.drawText(a.label, cx, cy + w * 0.52f, text);
        }
    }
}
