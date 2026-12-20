package com.hosnyx.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** Transparent grid laid exactly over the chosen board: tap the "from" square, then the "to" square. */
@SuppressLint("ViewConstructor")
final class TapView extends View {
    interface Cb {
        void onMove(String from, String to);
    }

    private final boolean whiteBottom;
    private final Cb cb;
    private final String hint;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int pickCol = -1, pickRow = -1;

    TapView(Context c, boolean whiteBottom, String hint, Cb cb) {
        super(c);
        this.whiteBottom = whiteBottom;
        this.hint = hint;
        this.cb = cb;
    }

    @Override
    protected void onDraw(Canvas cv) {
        float w = getWidth(), cw = w / 8f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x14FFFFFF);
        cv.drawRect(0, 0, w, w, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        p.setColor(0x66FFFFFF);
        for (int i = 0; i <= 8; i++) {
            cv.drawLine(i * cw, 0, i * cw, w, p);
            cv.drawLine(0, i * cw, w, i * cw, p);
        }
        p.setStrokeWidth(4f);
        p.setColor(0xFF81B64C);
        cv.drawRect(2, 2, w - 2, w - 2, p);
        if (pickCol >= 0) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x9981B64C);
            cv.drawRect(pickCol * cw, pickRow * cw, (pickCol + 1) * cw, (pickRow + 1) * cw, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setTextSize(cw * 0.34f);
        p.setTextAlign(Paint.Align.CENTER);
        float tw = p.measureText(hint) + cw * 0.5f;
        p.setColor(0xCC000000);
        cv.drawRoundRect(new RectF(w / 2 - tw / 2, w / 2 - cw * 0.4f, w / 2 + tw / 2, w / 2 + cw * 0.4f), cw * 0.2f, cw * 0.2f, p);
        p.setColor(0xFFFFFFFF);
        cv.drawText(hint, w / 2, w / 2 + cw * 0.12f, p);
    }

    private String sq(int col, int row) {
        int file = whiteBottom ? col : 7 - col, rank = whiteBottom ? 7 - row : row;
        return "" + (char) ('a' + file) + (char) ('1' + rank);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) return true;
        if (e.getActionMasked() != MotionEvent.ACTION_UP) return true;
        float cw = getWidth() / 8f;
        int col = (int) (e.getX() / cw), row = (int) (e.getY() / cw);
        if (col < 0 || col > 7 || row < 0 || row > 7) return true;
        if (pickCol < 0) {
            pickCol = col;
            pickRow = row;
            invalidate();
        } else if (pickCol == col && pickRow == row) {
            pickCol = -1;
            invalidate();
        } else {
            String f = sq(pickCol, pickRow), t = sq(col, row);
            pickCol = -1;
            invalidate();
            cb.onMove(f, t);
        }
        return true;
    }
}
