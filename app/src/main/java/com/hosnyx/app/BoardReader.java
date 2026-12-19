package com.hosnyx.app;

/**
 * Reads a chess position from a picture of a board.
 *
 * It learns what the pieces of the board look like from a picture of the START position
 * (calibrate), then recognises any later picture of the same board (read).
 * Pure Java, no Android classes, so it can be tested on a normal JVM.
 */
public class BoardReader {
    static final int G = 16;
    static float TAU_MARGIN = 0.08f;
    private static final String TYPES = "pnbrqk";

    public boolean calibrated;
    private final float[] emptyLum = new float[2]; // [0]=light square, [1]=dark square
    private final float[] colMid = new float[2];   // brightness split white/black piece per square colour
    private float eThr;
    private double lastSelf; // how well the start pieces match their own templates (grid quality)
    private float tau = 0.85f; // similarity a real piece must beat; learnt at calibration
    private final float[][] tmpl = new float[12][G * G]; // colour*6 + type

    private static final class Feat {
        final float[] d = new float[G * G];
        float energy;
        float lum;
    }

    private static boolean isDark(int file, int rank) {
        return ((file + rank) & 1) == 0;
    }

    private static char expected(int file, int rank) {
        String back = "rnbqkbnr";
        if (rank == 0) return Character.toUpperCase(back.charAt(file));
        if (rank == 1) return 'P';
        if (rank == 6) return 'p';
        if (rank == 7) return back.charAt(file);
        return 0;
    }

    // ---- image preparation (integral images so any block average is O(1)) ----
    private int S;
    private double[] iGrad, iLum; // (S+1)*(S+1)
    private float[] L;            // luminance of the picture

    private void prep(int[] px, int s) {
        S = s;
        float[] lum = new float[s * s];
        L = lum;
        for (int i = 0; i < s * s; i++) {
            int c = px[i];
            lum[i] = 0.299f * ((c >> 16) & 255) + 0.587f * ((c >> 8) & 255) + 0.114f * (c & 255);
        }
        int w = s + 1;
        iGrad = new double[w * w];
        iLum = new double[w * w];
        for (int y = 0; y < s; y++) {
            int yu = Math.max(y - 1, 0), yd = Math.min(y + 1, s - 1);
            double rg = 0, rl = 0;
            for (int x = 0; x < s; x++) {
                int xl = Math.max(x - 1, 0), xr = Math.min(x + 1, s - 1);
                double g = Math.abs(lum[y * s + xr] - lum[y * s + xl]) + Math.abs(lum[yd * s + x] - lum[yu * s + x]);
                rg += g;
                rl += lum[y * s + x];
                iGrad[(y + 1) * w + x + 1] = iGrad[y * w + x + 1] + rg;
                iLum[(y + 1) * w + x + 1] = iLum[y * w + x + 1] + rl;
            }
        }
    }

    private double boxMean(double[] I, float fx0, float fy0, float fx1, float fy1) {
        int w = S + 1;
        int x0 = clamp(Math.round(fx0), S), x1 = clamp(Math.round(fx1), S);
        int y0 = clamp(Math.round(fy0), S), y1 = clamp(Math.round(fy1), S);
        if (x1 <= x0) x1 = Math.min(S, x0 + 1);
        if (y1 <= y0) y1 = Math.min(S, y0 + 1);
        if (x1 <= x0 || y1 <= y0) return 0;
        double sum = I[y1 * w + x1] - I[y0 * w + x1] - I[y1 * w + x0] + I[y0 * w + x0];
        return sum / ((double) (x1 - x0) * (y1 - y0));
    }

    /** Features of one square whose top-left corner is (x0,y0) and whose side is cw pixels. */
    private Feat cellFeat(float x0, float y0, float cw) {
        Feat f = new Feat();
        float in = 0.12f * cw, rw = cw - 2 * in;
        double sum = 0, nn = 0;
        for (int gy = 0; gy < G; gy++)
            for (int gx = 0; gx < G; gx++) {
                float a = x0 + in + gx * rw / G, c = y0 + in + gy * rw / G;
                double v = boxMean(iGrad, a, c, a + rw / G, c + rw / G);
                sum += v;
                double q = Math.sqrt(v);
                f.d[gy * G + gx] = (float) q;
                nn += q * q;
            }
        f.energy = (float) (sum / (G * G));
        f.lum = (float) boxMean(iLum, x0 + 0.3f * cw, y0 + 0.3f * cw, x0 + 0.7f * cw, y0 + 0.7f * cw);
        nn = Math.sqrt(nn);
        if (nn > 1e-6) for (int k = 0; k < G * G; k++) f.d[k] /= nn;
        return f;
    }

    /** Features of the 64 squares for a grid whose top-left is (ox,oy) and whose cells are cw pixels wide. Index = row*8+col. */
    private Feat[] featsAt(float ox, float oy, float cw) {
        Feat[] out = new Feat[64];
        for (int i = 0; i < 8; i++)
            for (int j = 0; j < 8; j++) out[i * 8 + j] = cellFeat(ox + j * cw, oy + i * cw, cw);
        return out;
    }

    private static int clamp(int v, int max) {
        return Math.max(0, Math.min(v, max));
    }

    private static int fileOf(int col, boolean whiteBottom) {
        return whiteBottom ? col : 7 - col;
    }

    private static int rankOf(int row, boolean whiteBottom) {
        return whiteBottom ? 7 - row : row;
    }

    private static final class Align {
        float ox, oy, cw;
        double score = -1e18;
        int occ;
    }

    /** Learn templates from squares of the given grid (the start position). Returns false if unusable. */
    private boolean learn(Feat[] f, boolean whiteBottom) {
        double[] sumL = new double[2];
        int[] nL = new int[2];
        float emptyMax = 0, pieceMin = Float.MAX_VALUE;
        for (int r = 0; r < 8; r++)
            for (int c = 0; c < 8; c++) {
                int file = fileOf(c, whiteBottom), rank = rankOf(r, whiteBottom);
                Feat ft = f[r * 8 + c];
                if (expected(file, rank) == 0) {
                    int bg = isDark(file, rank) ? 1 : 0;
                    sumL[bg] += ft.lum;
                    nL[bg]++;
                    emptyMax = Math.max(emptyMax, ft.energy);
                } else {
                    pieceMin = Math.min(pieceMin, ft.energy);
                }
            }
        if (nL[0] == 0 || nL[1] == 0) return false;
        emptyLum[0] = (float) (sumL[0] / nL[0]);
        emptyLum[1] = (float) (sumL[1] / nL[1]);
        eThr = pieceMin > emptyMax ? (float) Math.sqrt(Math.max(emptyMax, 0.01f) * pieceMin) : (emptyMax + pieceMin) / 2f;
        double[][] sumD = new double[2][2]; // [colour][bg]
        int[][] nD = new int[2][2];
        for (float[] t : tmpl) java.util.Arrays.fill(t, 0f);
        for (int r = 0; r < 8; r++)
            for (int c = 0; c < 8; c++) {
                int file = fileOf(c, whiteBottom), rank = rankOf(r, whiteBottom);
                char e = expected(file, rank);
                if (e == 0) continue;
                Feat ft = f[r * 8 + c];
                int bg = isDark(file, rank) ? 1 : 0;
                int col = Character.isUpperCase(e) ? 0 : 1; // 0 white, 1 black
                int type = TYPES.indexOf(Character.toLowerCase(e));
                sumD[col][bg] += ft.lum - emptyLum[bg];
                nD[col][bg]++;
                float[] t = tmpl[col * 6 + type];
                for (int k = 0; k < G * G; k++) t[k] += ft.d[k];
            }
        for (int bg = 0; bg < 2; bg++) {
            if (nD[0][bg] == 0 || nD[1][bg] == 0) return false;
            colMid[bg] = (float) ((sumD[0][bg] / nD[0][bg] + sumD[1][bg] / nD[1][bg]) / 2.0);
        }
        for (float[] t : tmpl) {
            double n = 0;
            for (float v : t) n += v * v;
            n = Math.sqrt(n);
            if (n > 1e-6) for (int k = 0; k < t.length; k++) t[k] /= n;
        }
        double self = 0;
        int ns = 0;
        for (int r = 0; r < 8; r++)
            for (int c = 0; c < 8; c++) {
                char e = expected(fileOf(c, whiteBottom), rankOf(r, whiteBottom));
                if (e == 0) continue;
                float[] tp = tmpl[(Character.isUpperCase(e) ? 0 : 1) * 6 + TYPES.indexOf(Character.toLowerCase(e))];
                float dot = 0;
                for (int k = 0; k < G * G; k++) dot += tp[k] * f[r * 8 + c].d[k];
                self += dot;
                ns++;
            }
        lastSelf = self / ns;
        tau = (float) lastSelf - TAU_MARGIN;
        return true;
    }

    private static final class Cls {
        char[][] board = new char[8][8]; // [rank][file]
        double score;
        int occ;
    }

    private Cls classify(Feat[] f, boolean whiteBottom) {
        return classify(f, whiteBottom, false, 0, 0, 0);
    }

    private Cls classify(Feat[] f, boolean whiteBottom, boolean local, float ox, float oy, float cw) {
        Cls res = new Cls();
        for (int r = 0; r < 8; r++)
            for (int c = 0; c < 8; c++) {
                int file = fileOf(c, whiteBottom), rank = rankOf(r, whiteBottom);
                Feat ft = f[r * 8 + c];
                char out = 0;
                if (ft.energy >= eThr) {
                    int bg = isDark(file, rank) ? 1 : 0;
                    int col = (ft.lum - emptyLum[bg]) > colMid[bg] ? 0 : 1;
                    int best = 0;
                    float bs = -2;
                    // with local=true each square may sit a few pixels off the grid: try small shifts
                    float step = 0.035f * cw;
                    int n = local ? 1 : 0;
                    for (int sy = -n; sy <= n; sy++)
                        for (int sx = -n; sx <= n; sx++) {
                            Feat q = (sx == 0 && sy == 0) ? ft : cellFeat(ox + c * cw + sx * step, oy + r * cw + sy * step, cw);
                            for (int t = 0; t < 6; t++) {
                                float[] tp = tmpl[col * 6 + t];
                                float dot = 0;
                                for (int k = 0; k < G * G; k++) dot += tp[k] * q.d[k];
                                if (dot > bs) {
                                    bs = dot;
                                    best = t;
                                }
                            }
                        }
                    char ch = TYPES.charAt(best);
                    // weak edges that look like no piece at all (a coordinate label, a border) are an empty square
                    boolean ghost = ft.energy < 2.5f * eThr && bs < tau - 0.2f;
                    if (!ghost) {
                        out = col == 0 ? Character.toUpperCase(ch) : ch;
                        res.score += bs - tau;
                        res.occ++;
                    }
                }
                res.board[rank][file] = out;
            }
        return res;
    }

    private static String placement(char[][] b) {
        StringBuilder sb = new StringBuilder();
        for (int rank = 7; rank >= 0; rank--) {
            int empty = 0;
            for (int file = 0; file < 8; file++) {
                char ch = b[rank][file];
                if (ch == 0) empty++;
                else {
                    if (empty > 0) sb.append(empty);
                    empty = 0;
                    sb.append(ch);
                }
            }
            if (empty > 0) sb.append(empty);
            if (rank > 0) sb.append('/');
        }
        return sb.toString();
    }

    /** Rough grid from the board lines over the whole picture (pieces add noise, but the lines repeat every cell). */
    private Align fitGridFull() {
        float cw0 = S / 8f;
        int ya = clamp((int) (0.5f * cw0), S - 2), yb = clamp((int) (7.5f * cw0), S - 2);
        float[] px = new float[S];
        for (int x = 1; x < S - 1; x++) {
            double t = 0;
            for (int y = ya; y <= yb; y++) t += Math.abs(L[y * S + x + 1] - L[y * S + x - 1]);
            px[x] = (float) (t / Math.max(1, yb - ya + 1));
        }
        float[] sx = smooth(px, 2);
        float[] py = new float[S];
        for (int y = 1; y < S - 1; y++) {
            double t = 0;
            for (int x = ya; x <= yb; x++) t += Math.abs(L[(y + 1) * S + x] - L[(y - 1) * S + x]);
            py[y] = (float) (t / Math.max(1, yb - ya + 1));
        }
        float[] sy = smooth(py, 2);
        Align best = new Align();
        double bv = -1;
        for (float cw = 0.88f * cw0; cw <= 1.12f * cw0; cw += 0.004f * cw0)
            for (float ox = -0.30f * cw0; ox <= 0.30f * cw0; ox += 0.5f) {
                double v = 0;
                for (int j = 0; j <= 8; j++) v += at(sx, ox + j * cw);
                if (v > bv) {
                    bv = v;
                    best.ox = ox;
                    best.cw = cw;
                }
            }
        bv = -1;
        for (float oy = -0.30f * cw0; oy <= 0.30f * cw0; oy += 0.5f) {
            double v = 0;
            for (int j = 0; j <= 8; j++) v += at(sy, oy + j * best.cw);
            if (v > bv) {
                bv = v;
                best.oy = oy;
            }
        }
        return best;
    }

    // geometry of the grid learnt at calibration (relative to the picture it came from)
    private float calOx, calOy, calCw, calS;
    private float lastOx, lastOy, lastCw;
    private int lastS;
    private char[][] lastBoard = new char[8][8];

    /** Copy of the board found by the last read(), indexed [rank][file] (0 = empty). */
    public char[][] lastBoard() {
        char[][] c = new char[8][8];
        for (int i = 0; i < 8; i++) c[i] = lastBoard[i].clone();
        return c;
    }

    /** Grid (x, y of the top-left corner, square size) found by the last read(), in pixels of the picture given to it. */
    public float[] lastGrid() {
        return new float[]{lastOx, lastOy, lastCw};
    }

    private static boolean good(Align a) {
        return a.occ >= 2 && a.score / a.occ >= 0.03;
    }

    private void localSearch(Align best, float[] st, float cw0, float sStep, float oStep, boolean wb) {
        for (float sc = -sStep; sc <= sStep + 1e-4f; sc += sStep)
            for (float dx = -oStep; dx <= oStep + 1e-4f; dx += oStep)
                for (float dy = -oStep; dy <= oStep + 1e-4f; dy += oStep)
                    tryAlign(best, st[0] + dx * cw0 - sc * S / 2f, st[1] + dy * cw0 - sc * S / 2f, st[2] * (1 + sc), wb);
    }

    /**
     * Finds the grid position/size that best explains the picture. First a quick look around where the grid was
     * last time (about 27 tries); only when that does not fit well does it search wider.
     */
    private Align align(boolean whiteBottom) {
        Align best = new Align();
        float cw0 = S / 8f;
        java.util.ArrayList<float[]> known = new java.util.ArrayList<>();
        if (lastS == S && lastCw > 0) known.add(new float[]{lastOx, lastOy, lastCw});
        if (calS > 0) {
            float r = S / calS;
            known.add(new float[]{calOx * r, calOy * r, calCw * r});
        }
        for (float[] st : known) localSearch(best, st, cw0, 0.01f, 0.02f, whiteBottom);
        if (!good(best)) {
            java.util.ArrayList<float[]> starts = new java.util.ArrayList<>(known);
            Align f = fitGridFull();
            starts.add(new float[]{f.ox, f.oy, f.cw});
            starts.add(new float[]{0, 0, cw0});
            for (float[] st : starts) {
                for (float sc = -0.04f; sc <= 0.041f; sc += 0.02f)
                    for (float dx = -0.08f; dx <= 0.081f; dx += 0.04f)
                        for (float dy = -0.08f; dy <= 0.081f; dy += 0.04f)
                            tryAlign(best, st[0] + dx * cw0 - sc * S / 2f, st[1] + dy * cw0 - sc * S / 2f, st[2] * (1 + sc), whiteBottom);
            }
        }
        // fine, around the winner
        float bx = best.ox, by = best.oy, bc = best.cw;
        for (float sc = -0.015f; sc <= 0.0151f; sc += 0.0075f)
            for (float dx = -0.03f; dx <= 0.031f; dx += 0.015f)
                for (float dy = -0.03f; dy <= 0.031f; dy += 0.015f)
                    tryAlign(best, bx + dx * cw0 - sc * S / 2f, by + dy * cw0 - sc * S / 2f, bc * (1 + sc), whiteBottom);
        return best;
    }

    private void tryAlign(Align best, float ox, float oy, float cw, boolean wb) {
        Cls r = classify(featsAt(ox, oy, cw), wb);
        if (r.score > best.score) {
            best.score = r.score;
            best.occ = r.occ;
            best.ox = ox;
            best.oy = oy;
            best.cw = cw;
        }
    }

    /**
     * Fits the 8x8 grid to the light/dark square borders. Uses the four empty ranks of the start position
     * (no pieces there), so the borders between squares are the only strong lines.
     */
    private Align fitGrid() {
        float cw0 = S / 8f;
        // vertical lines profile, taken over the empty ranks only
        int ya = clamp((int) (2.35f * cw0), S - 2), yb = clamp((int) (5.65f * cw0), S - 2);
        float[] px = new float[S];
        for (int x = 1; x < S - 1; x++) {
            double t = 0;
            for (int y = ya; y <= yb; y++) t += Math.abs(L[y * S + x + 1] - L[y * S + x - 1]);
            px[x] = (float) (t / Math.max(1, yb - ya + 1));
        }
        float[] sx = smooth(px, 2);
        Align best = new Align();
        for (float cw = 0.88f * cw0; cw <= 1.12f * cw0; cw += 0.002f * cw0)
            for (float ox = -0.30f * cw0; ox <= 0.30f * cw0; ox += 0.5f) {
                double v = 0;
                for (int j = 0; j <= 8; j++) v += at(sx, ox + j * cw);
                if (v > best.score) {
                    best.score = v;
                    best.ox = ox;
                    best.cw = cw;
                }
            }
        // horizontal lines profile (rows 2..6 are lines between empty ranks)
        int xa = clamp((int) (0.5f * cw0), S - 2), xb = clamp((int) (7.5f * cw0), S - 2);
        float[] py = new float[S];
        for (int y = 1; y < S - 1; y++) {
            double t = 0;
            for (int x = xa; x <= xb; x++) t += Math.abs(L[(y + 1) * S + x] - L[(y - 1) * S + x]);
            py[y] = (float) (t / Math.max(1, xb - xa + 1));
        }
        float[] sy = smooth(py, 2);
        double bv = -1;
        for (float oy = -0.30f * cw0; oy <= 0.30f * cw0; oy += 0.5f) {
            double v = 0;
            for (int j = 2; j <= 6; j++) v += at(sy, oy + j * best.cw);
            if (v > bv) {
                bv = v;
                best.oy = oy;
            }
        }
        return best;
    }

    private static float[] smooth(float[] a, int r) {
        float[] o = new float[a.length];
        for (int i = 0; i < a.length; i++) {
            float t = 0;
            int n = 0;
            for (int k = -r; k <= r; k++) {
                int q = i + k;
                if (q >= 0 && q < a.length) {
                    t += a[q];
                    n++;
                }
            }
            o[i] = t / n;
        }
        return o;
    }

    private static float at(float[] a, float x) {
        int i = Math.round(x);
        return i < 0 || i >= a.length ? 0f : a[i];
    }

    private void tryCal(Align best, float ox, float oy, float cw, boolean wb) {
        if (!learn(featsAt(ox, oy, cw), wb)) return;
        if (lastSelf > best.score) {
            best.score = lastSelf;
            best.ox = ox;
            best.oy = oy;
            best.cw = cw;
        }
    }

    /** Learn from a picture of the start position. Returns null on success, otherwise a short error text. */
    public String calibrate(int[] px, int s, boolean whiteBottom) {
        calibrated = false;
        if (px == null || s < 64) return "الصورة صغيرة";
        prep(px, s);
        // find the grid from the checkerboard lines themselves, so every square is learnt exactly centred
        Align best = fitGrid();
        if (!learn(featsAt(best.ox, best.oy, best.cw), whiteBottom)) return "فشلت المعايرة";
        calOx = best.ox;
        calOy = best.oy;
        calCw = best.cw;
        calS = s;
        calibrated = true;
        String back = read(px, s, whiteBottom);
        if (!"rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR".equals(back)) {
            calibrated = false;
            return "المعايرة ما نجحت: تأكد إن الرقعة في وضع البداية وإن التحديد على الرقعة، وإن اتجاه الرقعة (أبيض تحت/أسود تحت) صحيح";
        }
        return null;
    }

    /** Returns the piece placement part of a FEN. */
    public String read(int[] px, int s, boolean whiteBottom) {
        prep(px, s);
        Align a = align(whiteBottom);
        lastOx = a.ox;
        lastOy = a.oy;
        lastCw = a.cw;
        lastS = s;
        Cls c = classify(featsAt(a.ox, a.oy, a.cw), whiteBottom, true, a.ox, a.oy, a.cw);
        lastBoard = c.board;
        return placement(c.board);
    }

    /** Basic sanity: one king each, no pawns on the first/last rank, not too many pieces. */
    public static String validate(String placement) {
        int wk = 0, bk = 0, wp = 0, bp = 0, total = 0;
        String[] rows = placement.split("/");
        if (rows.length != 8) return "قراءة غير صالحة";
        for (int i = 0; i < 8; i++)
            for (char ch : rows[i].toCharArray()) {
                if (Character.isDigit(ch)) continue;
                total++;
                if (ch == 'K') wk++;
                if (ch == 'k') bk++;
                if (ch == 'P') wp++;
                if (ch == 'p') bp++;
                if ((ch == 'P' || ch == 'p') && (i == 0 || i == 7)) return "بيدق في صف غير ممكن";
            }
        if (wk != 1 || bk != 1) return "ما لقيت ملك واحد لكل لون (الملوك: أبيض " + wk + " / أسود " + bk + ")";
        if (wp > 8 || bp > 8 || total > 32) return "عدد القطع غير ممكن";
        return null;
    }

    /** Builds a full FEN from a placement. Castling rights are guessed from king/rook home squares. */
    public static String toFen(String placement, boolean whiteToMove) {
        String[] rows = placement.split("/");
        char[][] b = new char[8][8]; // [rank][file]
        for (int i = 0; i < 8; i++) {
            int file = 0;
            for (char ch : rows[i].toCharArray()) {
                if (Character.isDigit(ch)) file += ch - '0';
                else b[7 - i][file++] = ch;
            }
        }
        StringBuilder cs = new StringBuilder();
        if (b[0][4] == 'K' && b[0][7] == 'R') cs.append('K');
        if (b[0][4] == 'K' && b[0][0] == 'R') cs.append('Q');
        if (b[7][4] == 'k' && b[7][7] == 'r') cs.append('k');
        if (b[7][4] == 'k' && b[7][0] == 'r') cs.append('q');
        if (cs.length() == 0) cs.append('-');
        return placement + (whiteToMove ? " w " : " b ") + cs + " - 0 1";
    }

    public float tauValue() {
        return tau;
    }

    public String save() {
        if (!calibrated) return "";
        StringBuilder sb = new StringBuilder();
        sb.append(emptyLum[0]).append(',').append(emptyLum[1]).append(',')
                .append(colMid[0]).append(',').append(colMid[1]).append(',').append(eThr).append(',').append(tau).append(',').append(calOx).append(',').append(calOy).append(',').append(calCw).append(',').append(calS);
        for (float[] t : tmpl) for (float v : t) sb.append(',').append(v);
        return sb.toString();
    }

    public boolean load(String s) {
        try {
            if (s == null || s.isEmpty()) return false;
            String[] p = s.split(",");
            if (p.length != 10 + 12 * G * G) return false;
            emptyLum[0] = Float.parseFloat(p[0]);
            emptyLum[1] = Float.parseFloat(p[1]);
            colMid[0] = Float.parseFloat(p[2]);
            colMid[1] = Float.parseFloat(p[3]);
            eThr = Float.parseFloat(p[4]);
            tau = Float.parseFloat(p[5]);
            calOx = Float.parseFloat(p[6]);
            calOy = Float.parseFloat(p[7]);
            calCw = Float.parseFloat(p[8]);
            calS = Float.parseFloat(p[9]);
            int k = 10;
            for (float[] t : tmpl) for (int i = 0; i < t.length; i++) t[i] = Float.parseFloat(p[k++]);
            calibrated = true;
            return true;
        } catch (Exception e) {
            calibrated = false;
            return false;
        }
    }
}
