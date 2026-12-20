package com.hosnyx.app;

import java.util.ArrayDeque;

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
        white = !white;
        return null;
    }
}
