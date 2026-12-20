package com.hosnyx.app;

import java.util.ArrayDeque;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A chess position kept in memory (no screen reading). Moves are entered by hand; basic piece geometry is checked. */
final class VirtualBoard {
    /** [rank][file], rank 0 = rank 1. Uppercase = white, ' ' = empty. */
    final char[][] b = new char[8][8];
    boolean white = true;
    private boolean cK, cQ, ck, cq;
    private int epFile = -1, epRank = -1;
    private final ArrayDeque<String> hist = new ArrayDeque<>();

    VirtualBoard() {
        reset();
    }

    void reset() {
        hist.clear();
        setFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1");
    }

    boolean canUndo() {
        return !hist.isEmpty();
    }

    boolean undo() {
        if (hist.isEmpty()) return false;
        setFen(hist.pop());
        return true;
    }

    void setFen(String fen) {
        String[] p = fen.split(" ");
        String[] rows = p[0].split("/");
        for (int r = 0; r < 8; r++) {
            String row = rows[7 - r];
            int f = 0;
            for (int i = 0; i < row.length(); i++) {
                char c = row.charAt(i);
                if (Character.isDigit(c)) {
                    for (int k = 0; k < c - '0'; k++) b[r][f++] = ' ';
                } else b[r][f++] = c;
            }
        }
        white = p[1].equals("w");
        cK = p[2].contains("K");
        cQ = p[2].contains("Q");
        ck = p[2].contains("k");
        cq = p[2].contains("q");
        if (p[3].length() == 2) {
            epFile = p[3].charAt(0) - 'a';
            epRank = p[3].charAt(1) - '1';
        } else {
            epFile = -1;
            epRank = -1;
        }
    }

    String fen() {
        StringBuilder sb = new StringBuilder();
        for (int r = 7; r >= 0; r--) {
            int e = 0;
            for (int f = 0; f < 8; f++) {
                if (b[r][f] == ' ') e++;
                else {
                    if (e > 0) sb.append(e);
                    e = 0;
                    sb.append(b[r][f]);
                }
            }
            if (e > 0) sb.append(e);
            if (r > 0) sb.append('/');
        }
        sb.append(white ? " w " : " b ");
        String c = (cK ? "K" : "") + (cQ ? "Q" : "") + (ck ? "k" : "") + (cq ? "q" : "");
        sb.append(c.isEmpty() ? "-" : c).append(' ');
        sb.append(epFile < 0 ? "-" : "" + (char) ('a' + epFile) + (char) ('1' + epRank));
        sb.append(" 0 1");
        return sb.toString();
    }

    private boolean isWhite(char c) {
        return Character.isUpperCase(c);
    }

    private boolean pathClear(int fr, int ff, int tr, int tf) {
        int dr = Integer.signum(tr - fr), df = Integer.signum(tf - ff);
        int r = fr + dr, f = ff + df;
        while (r != tr || f != tf) {
            if (b[r][f] != ' ') return false;
            r += dr;
            f += df;
        }
        return true;
    }

    /** Applies a move by hand. Returns null if fine, otherwise a short Arabic reason. promo: 'q','r','b','n' or null. */
    String move(String from, String to, Character promo) {
        int ff = from.charAt(0) - 'a', fr = from.charAt(1) - '1', tf = to.charAt(0) - 'a', tr = to.charAt(1) - '1';
        char p = b[fr][ff];
        if (p == ' ') return "ما فيه قطعة في " + from;
        if (isWhite(p) != white) return white ? "الدور على الأبيض" : "الدور على الأسود";
        char t = b[tr][tf];
        if (t != ' ' && isWhite(t) == white) return "لا يمكن الأكل على قطعتك";
        int dr = tr - fr, df = tf - ff, adr = Math.abs(dr), adf = Math.abs(df);
        char lp = Character.toLowerCase(p);
        boolean ok = false, castle = false, epCap = false;
        switch (lp) {
            case 'p': {
                int dir = white ? 1 : -1, start = white ? 1 : 6;
                if (df == 0) {
                    ok = t == ' ' && (dr == dir || (fr == start && dr == 2 * dir && b[fr + dir][ff] == ' '));
                } else if (adf == 1 && dr == dir) {
                    if (t != ' ') ok = true;
                    else if (tf == epFile && tr == epRank) ok = epCap = true;
                }
                break;
            }
            case 'n':
                ok = (adr == 1 && adf == 2) || (adr == 2 && adf == 1);
                break;
            case 'b':
                ok = adr == adf && adr > 0 && pathClear(fr, ff, tr, tf);
                break;
            case 'r':
                ok = (dr == 0) != (df == 0) && pathClear(fr, ff, tr, tf);
                break;
            case 'q':
                ok = ((adr == adf && adr > 0) || ((dr == 0) != (df == 0))) && pathClear(fr, ff, tr, tf);
                break;
            case 'k': {
                if (adr <= 1 && adf <= 1) ok = true;
                else if (dr == 0 && adf == 2 && ff == 4 && fr == (white ? 0 : 7)) {
                    boolean ks = df > 0;
                    boolean right = white ? (ks ? cK : cQ) : (ks ? ck : cq);
                    char rook = white ? 'R' : 'r';
                    int rf = ks ? 7 : 0;
                    if (right && b[fr][rf] == rook && pathClear(fr, ff, fr, rf)) ok = castle = true;
                }
                break;
            }
            default:
        }
        if (!ok) return "هذه النقلة غير ممكنة لهذه القطعة";
        hist.push(fen());
        b[tr][tf] = p;
        b[fr][ff] = ' ';
        if (epCap) b[fr][tf] = ' ';
        if (castle) {
            boolean ks = df > 0;
            b[fr][ks ? 5 : 3] = b[fr][ks ? 7 : 0];
            b[fr][ks ? 7 : 0] = ' ';
        }
        if (lp == 'p' && (tr == 7 || tr == 0)) {
            char pc = promo == null ? 'q' : Character.toLowerCase(promo);
            b[tr][tf] = white ? Character.toUpperCase(pc) : pc;
        }
        if (lp == 'k') {
            if (white) cK = cQ = false;
            else ck = cq = false;
        }
        if (from.equals("a1") || to.equals("a1")) cQ = false;
        if (from.equals("h1") || to.equals("h1")) cK = false;
        if (from.equals("a8") || to.equals("a8")) cq = false;
        if (from.equals("h8") || to.equals("h8")) ck = false;
        if (lp == 'p' && adr == 2) {
            epFile = ff;
            epRank = (fr + tr) / 2;
        } else {
            epFile = -1;
            epRank = -1;
        }
        if (inCheck(white)) {
            setFen(hist.pop());
            return "الملك سيكون تحت الكش";
        }
        white = !white;
        return null;
    }

    private boolean attacked(int r, int f, boolean byWhite) {
        char P = byWhite ? 'P' : 'p', N = byWhite ? 'N' : 'n', B = byWhite ? 'B' : 'b', R = byWhite ? 'R' : 'r', Q = byWhite ? 'Q' : 'q', K = byWhite ? 'K' : 'k';
        int pr = byWhite ? r - 1 : r + 1;
        if (pr >= 0 && pr < 8) {
            if (f > 0 && b[pr][f - 1] == P) return true;
            if (f < 7 && b[pr][f + 1] == P) return true;
        }
        int[][] kn = {{1, 2}, {2, 1}, {-1, 2}, {-2, 1}, {1, -2}, {2, -1}, {-1, -2}, {-2, -1}};
        for (int[] k : kn) {
            int rr = r + k[0], ff = f + k[1];
            if (rr >= 0 && rr < 8 && ff >= 0 && ff < 8 && b[rr][ff] == N) return true;
        }
        for (int dr = -1; dr <= 1; dr++)
            for (int df = -1; df <= 1; df++) {
                if (dr == 0 && df == 0) continue;
                int rr = r + dr, ff = f + df;
                if (rr >= 0 && rr < 8 && ff >= 0 && ff < 8 && b[rr][ff] == K) return true;
                boolean diag = dr != 0 && df != 0;
                while (rr >= 0 && rr < 8 && ff >= 0 && ff < 8) {
                    char c = b[rr][ff];
                    if (c != ' ') {
                        if (c == Q || (diag ? c == B : c == R)) return true;
                        break;
                    }
                    rr += dr;
                    ff += df;
                }
            }
        return false;
    }

    private boolean inCheck(boolean whiteKing) {
        char k = whiteKing ? 'K' : 'k';
        for (int r = 0; r < 8; r++)
            for (int f = 0; f < 8; f++)
                if (b[r][f] == k) return attacked(r, f, !whiteKing);
        return false;
    }

    /** Loads a position and forgets the undo history. */
    void loadFen(String fen) {
        hist.clear();
        setFen(fen);
    }

    private boolean trial(String from, String to, Character promo) {
        String snap = fen();
        String e = move(from, to, promo);
        if (e != null) return false;
        setFen(snap);
        hist.pop();
        return true;
    }

    private static final Pattern SANP = Pattern.compile("^([a-h])?([1-8])?[x-]?([a-h][1-8])(?:=?([QRBN]))?$");

    /** Finds the move a written token (SAN like Nf3, exd5, O-O, e8=Q or e2e4) means in this position: {from, to, promo} or null. */
    String[] sanMove(String tok) {
        String t = tok.replaceAll("[+#!?]", "").replace('0', 'O');
        if (t.startsWith("O-O")) {
            boolean q = t.startsWith("O-O-O");
            int r = white ? 1 : 8;
            String from = "e" + r, to = (q ? "c" : "g") + r;
            return trial(from, to, null) ? new String[]{from, to, ""} : null;
        }
        char piece = 'P';
        if (!t.isEmpty() && "KQRBN".indexOf(t.charAt(0)) >= 0) {
            piece = t.charAt(0);
            t = t.substring(1);
        }
        Matcher m = SANP.matcher(t);
        if (!m.matches()) return null;
        int df = m.group(1) == null ? -1 : m.group(1).charAt(0) - 'a';
        int dr = m.group(2) == null ? -1 : m.group(2).charAt(0) - '1';
        String to = m.group(3);
        Character promo = m.group(4) == null ? null : m.group(4).charAt(0);
        char want = white ? piece : Character.toLowerCase(piece);
        String found = null;
        for (int r = 0; r < 8; r++)
            for (int f = 0; f < 8; f++) {
                if (b[r][f] != want || (df >= 0 && f != df) || (dr >= 0 && r != dr)) continue;
                String from = "" + (char) ('a' + f) + (char) ('1' + r);
                if (trial(from, to, promo)) {
                    if (found != null) return null; // ambiguous
                    found = from;
                }
            }
        return found == null ? null : new String[]{found, to, promo == null ? "" : ("" + promo).toLowerCase()};
    }
}
