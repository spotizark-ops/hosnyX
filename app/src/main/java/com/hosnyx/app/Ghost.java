package com.hosnyx.app;

/**
 * Builds a "ghost" of a piece from the picture of the board: only the outline of the piece, hollow inside,
 * tinted with the arrow colour. The shape is cut out of the real piece on the screen, so it always matches
 * the piece set of the app being played in.
 */
final class Ghost {
    final int n;
    final int[] argb;

    private Ghost(int n, int[] argb) {
        this.n = n;
        this.argb = argb;
    }

    /** px = ARGB crop of the board (side s). The square starts at (x0,y0) and is cw pixels wide. */
    static Ghost make(int[] px, int s, float x0, float y0, float cw, int color) {
        int n = Math.max(16, Math.round(cw));
        int[] c = new int[n * n];
        for (int y = 0; y < n; y++) {
            int sy = clamp(Math.round(y0 + (y + 0.5f) * cw / n - 0.5f), s - 1);
            for (int x = 0; x < n; x++) {
                int sx = clamp(Math.round(x0 + (x + 0.5f) * cw / n - 0.5f), s - 1);
                c[y * n + x] = px[sy * s + sx];
            }
        }
        // background colour of the square = median colour along its inner border
        int inset = Math.max(2, Math.round(n * 0.07f));
        int[] rs = new int[4 * n], gs = new int[4 * n], bs = new int[4 * n];
        int k = 0;
        for (int i = 0; i < n; i++) {
            int[] pts = {inset * n + i, (n - 1 - inset) * n + i, i * n + inset, i * n + (n - 1 - inset)};
            for (int q : pts) {
                int v = c[q];
                rs[k] = (v >> 16) & 255;
                gs[k] = (v >> 8) & 255;
                bs[k] = v & 255;
                k++;
            }
        }
        int br = median(rs, k), bgc = median(gs, k), bb = median(bs, k);
        boolean[] m = new boolean[n * n];
        int margin = Math.round(n * 0.06f);
        for (int y = margin; y < n - margin; y++)
            for (int x = margin; x < n - margin; x++) {
                int v = c[y * n + x];
                int d = Math.max(Math.abs(((v >> 16) & 255) - br), Math.max(Math.abs(((v >> 8) & 255) - bgc), Math.abs((v & 255) - bb)));
                m[y * n + x] = d > 38;
            }
        keepLargest(m, n);
        int r = Math.max(2, Math.round(n * 0.045f));
        boolean[] er = erode(m, n, r);
        boolean[] ring = new boolean[n * n];
        int count = 0;
        for (int i = 0; i < n * n; i++) {
            ring[i] = m[i] && !er[i];
            if (m[i]) count++;
        }
        boolean[] thick = dilate(ring, n, Math.max(1, Math.round(n * 0.014f)));
        int[] out = new int[n * n];
        int rgb = color & 0x00FFFFFF;
        for (int i = 0; i < n * n; i++) {
            if (thick[i]) out[i] = (245 << 24) | rgb;
            else if (er[i]) out[i] = (60 << 24) | rgb;
        }
        if (count < n * n / 25) { // nothing usable cut out: plain ring instead
            java.util.Arrays.fill(out, 0);
            float cx = n / 2f, cy = n / 2f, ro = n * 0.34f, ri = n * 0.27f;
            for (int y = 0; y < n; y++)
                for (int x = 0; x < n; x++) {
                    double dd = Math.hypot(x + 0.5f - cx, y + 0.5f - cy);
                    if (dd <= ro && dd >= ri) out[y * n + x] = (240 << 24) | rgb;
                }
        }
        return new Ghost(n, out);
    }

    private static int clamp(int v, int max) {
        return Math.max(0, Math.min(v, max));
    }

    private static int median(int[] a, int len) {
        int[] t = java.util.Arrays.copyOf(a, len);
        java.util.Arrays.sort(t);
        return t[len / 2];
    }

    /** Keeps only the biggest connected blob: the piece itself, not a coordinate label or a stray mark. */
    private static void keepLargest(boolean[] m, int n) {
        int[] lab = new int[n * n];
        int[] queue = new int[n * n];
        int best = 0, bestSize = 0, id = 0;
        for (int i = 0; i < n * n; i++) {
            if (!m[i] || lab[i] != 0) continue;
            id++;
            int h = 0, t = 0;
            queue[t++] = i;
            lab[i] = id;
            while (h < t) {
                int q = queue[h++], x = q % n, y = q / n;
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx < 0 || yy < 0 || xx >= n || yy >= n) continue;
                        int j = yy * n + xx;
                        if (m[j] && lab[j] == 0) {
                            lab[j] = id;
                            queue[t++] = j;
                        }
                    }
            }
            if (t > bestSize) {
                bestSize = t;
                best = id;
            }
        }
        for (int i = 0; i < n * n; i++) if (lab[i] != best) m[i] = false;
    }

    private static boolean[] dilate(boolean[] m, int n, int r) {
        boolean[] h = new boolean[n * n], o = new boolean[n * n];
        for (int y = 0; y < n; y++)
            for (int x = 0; x < n; x++) {
                boolean on = false;
                for (int d = -r; d <= r && !on; d++) {
                    int xx = x + d;
                    if (xx >= 0 && xx < n && m[y * n + xx]) on = true;
                }
                h[y * n + x] = on;
            }
        for (int y = 0; y < n; y++)
            for (int x = 0; x < n; x++) {
                boolean on = false;
                for (int d = -r; d <= r && !on; d++) {
                    int yy = y + d;
                    if (yy >= 0 && yy < n && h[yy * n + x]) on = true;
                }
                o[y * n + x] = on;
            }
        return o;
    }

    private static boolean[] erode(boolean[] m, int n, int r) {
        boolean[] h = new boolean[n * n], o = new boolean[n * n];
        for (int y = 0; y < n; y++)
            for (int x = 0; x < n; x++) {
                boolean ok = true;
                for (int d = -r; d <= r && ok; d++) {
                    int xx = x + d;
                    if (xx < 0 || xx >= n || !m[y * n + xx]) ok = false;
                }
                h[y * n + x] = ok;
            }
        for (int y = 0; y < n; y++)
            for (int x = 0; x < n; x++) {
                boolean ok = true;
                for (int d = -r; d <= r && ok; d++) {
                    int yy = y + d;
                    if (yy < 0 || yy >= n || !h[yy * n + x]) ok = false;
                }
                o[y * n + x] = ok;
            }
        return o;
    }
}
