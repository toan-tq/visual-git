package com.visualgit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Line (or token) diff: Myers' O(ND) algorithm in linear space, the divide-and-conquer
 * "middle snake" variant used by GNU diff. Memory is O(N+M) regardless of how different the
 * inputs are; the previous implementation kept a copy of the whole V array for every edit step
 * and ran out of heap on large, heavily changed files.
 *
 * <p>After the shortest edit script is found, pure insertions and deletions are slid to the most
 * readable position (git's "compaction" idea): a block that could equally start one line earlier
 * or later is placed so that it ends with a blank line when possible, so an added method shows up
 * as the method plus its trailing blank line instead of starting at the previous method's "}".
 */
final class DiffEngine {

    /** A change: left lines [leftStart, leftEnd) replaced by right lines [rightStart, rightEnd). */
    static final class Edit {
        final int leftStart, leftEnd, rightStart, rightEnd;
        Edit(int ls, int le, int rs, int re) { leftStart = ls; leftEnd = le; rightStart = rs; rightEnd = re; }
        @Override public String toString() { return "[" + leftStart + "," + leftEnd + ")->[" + rightStart + "," + rightEnd + ")"; }
    }

    private final int[] xv, yv;           // inputs as interned ids
    private final boolean[] xchg, ychg;   // true = line is part of a change
    private final int[] fd, bd;           // forward / backward furthest-reaching x per diagonal
    private final int diagOff;

    private DiffEngine(int[] x, int[] y) {
        xv = x; yv = y;
        xchg = new boolean[x.length];
        ychg = new boolean[y.length];
        int size = x.length + y.length + 3;
        fd = new int[size];
        bd = new int[size];
        diagOff = y.length + 1;
    }

    /** Diff two sequences of lines. Blank-line compaction uses {@code isBlank} on the originals. */
    static List<Edit> diff(String[] a, String[] b) {
        Map<String, Integer> ids = new HashMap<>();
        int[] x = new int[a.length], y = new int[b.length];
        for (int i = 0; i < a.length; i++) x[i] = ids.computeIfAbsent(a[i], k -> ids.size());
        for (int i = 0; i < b.length; i++) y[i] = ids.computeIfAbsent(b[i], k -> ids.size());
        // A line that never occurs on the other side cannot be part of the LCS: mark it changed
        // up front and run Myers on what is left (GNU diff does the same). This keeps heavily
        // rewritten files fast, since Myers' running time grows with the number of differences.
        boolean[] inY = new boolean[ids.size()], inX = new boolean[ids.size()];
        for (int v : y) inY[v] = true;
        for (int v : x) inX[v] = true;
        int[] xMap = keptIndices(x, inY), yMap = keptIndices(y, inX);
        int[] xr = new int[xMap.length], yr = new int[yMap.length];
        for (int i = 0; i < xr.length; i++) xr[i] = x[xMap[i]];
        for (int i = 0; i < yr.length; i++) yr[i] = y[yMap[i]];

        DiffEngine e = new DiffEngine(xr, yr);
        e.compareSeq(0, xr.length, 0, yr.length);

        boolean[] xc = new boolean[x.length], yc = new boolean[y.length];
        java.util.Arrays.fill(xc, true);
        java.util.Arrays.fill(yc, true);
        for (int i = 0; i < xr.length; i++) xc[xMap[i]] = e.xchg[i];
        for (int i = 0; i < yr.length; i++) yc[yMap[i]] = e.ychg[i];
        return compact(buildEdits(xc, yc), a, b);
    }

    private static int[] keptIndices(int[] seq, boolean[] presentInOther) {
        int n = 0;
        for (int v : seq) if (presentInOther[v]) n++;
        int[] out = new int[n];
        for (int i = 0, k = 0; i < seq.length; i++) if (presentInOther[seq[i]]) out[k++] = i;
        return out;
    }

    // ── Linear-space Myers (after GNU diff's analyze.c, without its speed heuristics) ──

    private void compareSeq(int xoff, int xlim, int yoff, int ylim) {
        while (xoff < xlim && yoff < ylim && xv[xoff] == yv[yoff]) { xoff++; yoff++; }
        while (xoff < xlim && yoff < ylim && xv[xlim - 1] == yv[ylim - 1]) { xlim--; ylim--; }
        if (xoff == xlim) {
            for (int j = yoff; j < ylim; j++) ychg[j] = true;
        } else if (yoff == ylim) {
            for (int i = xoff; i < xlim; i++) xchg[i] = true;
        } else {
            long mid = middleSnake(xoff, xlim, yoff, ylim);
            int xmid = (int) (mid >>> 32), ymid = (int) mid;
            compareSeq(xoff, xmid, yoff, ymid);
            compareSeq(xmid, xlim, ymid, ylim);
        }
    }

    /** Returns (xmid << 32 | ymid): a point on a shortest edit path splitting it in halves. */
    private long middleSnake(int xoff, int xlim, int yoff, int ylim) {
        final int o = diagOff;
        final int dmin = xoff - ylim, dmax = xlim - yoff;
        final int fmid = xoff - yoff, bmid = xlim - ylim;
        int fmin = fmid, fmax = fmid, bmin = bmid, bmax = bmid;
        final boolean odd = ((fmid - bmid) & 1) != 0;
        fd[fmid + o] = xoff;
        bd[bmid + o] = xlim;
        while (true) {
            if (fmin > dmin) fd[--fmin - 1 + o] = -1; else ++fmin;
            if (fmax < dmax) fd[++fmax + 1 + o] = -1; else --fmax;
            for (int d = fmax; d >= fmin; d -= 2) {
                int tlo = fd[d - 1 + o], thi = fd[d + 1 + o];
                int x = tlo < thi ? thi : tlo + 1;
                int y = x - d;
                while (x < xlim && y < ylim && xv[x] == yv[y]) { x++; y++; }
                fd[d + o] = x;
                if (odd && bmin <= d && d <= bmax && bd[d + o] <= x) return ((long) x << 32) | (y & 0xFFFFFFFFL);
            }
            if (bmin > dmin) bd[--bmin - 1 + o] = Integer.MAX_VALUE; else ++bmin;
            if (bmax < dmax) bd[++bmax + 1 + o] = Integer.MAX_VALUE; else --bmax;
            for (int d = bmax; d >= bmin; d -= 2) {
                int tlo = bd[d - 1 + o], thi = bd[d + 1 + o];
                int x = tlo < thi ? tlo : thi - 1;
                int y = x - d;
                while (x > xoff && y > yoff && xv[x - 1] == yv[y - 1]) { x--; y--; }
                bd[d + o] = x;
                if (!odd && fmin <= d && d <= fmax && x <= fd[d + o]) return ((long) x << 32) | (y & 0xFFFFFFFFL);
            }
        }
    }

    private static List<Edit> buildEdits(boolean[] xc, boolean[] yc) {
        List<Edit> out = new ArrayList<>();
        int i = 0, j = 0, n = xc.length, m = yc.length;
        while (i < n || j < m) {
            if (i < n && j < m && !xc[i] && !yc[j]) { i++; j++; continue; }
            int si = i, sj = j;
            while (i < n && xc[i]) i++;
            while (j < m && yc[j]) j++;
            out.add(new Edit(si, i, sj, j));
        }
        return out;
    }

    // ── Readability: slide pure insertions / deletions ─────────────────────────────

    private static boolean isBlank(String s) { return s.isBlank(); }

    static List<Edit> compact(List<Edit> edits, String[] a, String[] b) {
        List<Edit> out = new ArrayList<>(edits.size());
        for (int k = 0; k < edits.size(); k++) {
            Edit e = edits.get(k);
            boolean del = e.leftEnd > e.leftStart && e.rightEnd == e.rightStart;
            boolean ins = e.rightEnd > e.rightStart && e.leftEnd == e.leftStart;
            if (!del && !ins) { out.add(e); continue; }
            String[] s = del ? a : b;
            int start = del ? e.leftStart : e.rightStart, end = del ? e.leftEnd : e.rightEnd;
            // Equal lines available above / below without touching a neighbouring edit
            Edit prev = out.isEmpty() ? null : out.get(out.size() - 1);
            Edit next = k + 1 < edits.size() ? edits.get(k + 1) : null;
            int lowBound = prev == null ? 0 : (del ? prev.leftEnd : prev.rightEnd);
            int highBound = next == null ? s.length : (del ? next.leftStart : next.rightStart);
            int up = 0, down = 0;
            while (start - up - 1 >= lowBound && s[start - up - 1].equals(s[end - up - 1])) up++;
            while (end + down < highBound && s[start + down].equals(s[end + down])) down++;
            if (up == 0 && down == 0) { out.add(e); continue; }
            // Prefer the lowest position whose block ends with a blank line, then one that starts
            // right after a blank line, else the lowest position (git's default bias).
            int best = down, found = Integer.MIN_VALUE;
            for (int sh = down; sh >= -up; sh--) {
                if (isBlank(s[end + sh - 1]) && !isBlank(s[start + sh])) { found = sh; break; }
            }
            if (found == Integer.MIN_VALUE) {
                for (int sh = down; sh >= -up; sh--) {
                    int before = start + sh - 1;
                    if (before >= 0 && isBlank(s[before])) { found = sh; break; }
                }
            }
            if (found != Integer.MIN_VALUE) best = found;
            out.add(new Edit(e.leftStart + best, e.leftEnd + best, e.rightStart + best, e.rightEnd + best));
        }
        // Sliding can make two edits touch: merge them
        List<Edit> merged = new ArrayList<>(out.size());
        for (Edit e : out) {
            Edit last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last != null && last.leftEnd >= e.leftStart && last.rightEnd >= e.rightStart) {
                merged.set(merged.size() - 1, new Edit(last.leftStart, Math.max(last.leftEnd, e.leftEnd),
                    last.rightStart, Math.max(last.rightEnd, e.rightEnd)));
            } else {
                merged.add(e);
            }
        }
        return merged;
    }
}
