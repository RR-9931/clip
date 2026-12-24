package com.weihang.feitie;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * 拼音引擎（纯 Java，不碰 Android，方便在电脑上测）。
 * - 全拼：nihao → 你好
 * - 简拼 / 混拼：nh、nih、zhongg → 你好、中国
 * - 打一长串只对到前面一段：nihaoma → 你好 先上，剩下 ma 继续
 * - 越常选的字/词越靠前；连续选出来的词会自己记住（造词）
 */
public final class PinyinEngine {

    public static final class Cand {
        public final String word, py;
        public final int consumed;      // 吃掉输入的前几个字母
        public final boolean exact;     // 每个音节都完整对上
        public final double score;
        public Cand(String w, String py, int consumed, boolean exact, double score) {
            this.word = w; this.py = py; this.consumed = consumed; this.exact = exact; this.score = score;
        }
        @Override public String toString() { return word; }
    }

    private static final class Group {
        String[] w, py;
        int[] wt;
    }

    private final HashMap<String, Group> groups = new HashMap<>();
    private final HashSet<String> syll = new HashSet<>();
    private final HashSet<String> prefix = new HashSet<>();
    /** 9 键：数字码 → 可能的拼音开头，例如 "64" → [mi, ni, mo...] */
    private final HashMap<String, ArrayList<String>> prefixByCode = new HashMap<>();
    private static final String T9 = "22233344455566677778889999";

    static char digitOf(char c) { return c >= 'a' && c <= 'z' ? T9.charAt(c - 'a') : c; }
    private static boolean isDigit(char c) { return c >= '2' && c <= '9'; }

    // 用户的：选过几次 / 自己造的词
    private final HashMap<String, Integer> userCount = new HashMap<>();
    private final HashMap<String, ArrayList<String[]>> userPhrases = new HashMap<>();
    // 下一个词：前一个词 → {「下一个词\t拼音」→ 次数}
    private final HashMap<String, HashMap<String, Integer>> nextMap = new HashMap<>();
    private int nextN = 0;
    private boolean dirty = false;
    private volatile boolean loaded = false;
    /** 拼音打错自动纠正（设定可关） */
    public volatile boolean fixTypos = true;

    public boolean isLoaded() { return loaded; }

    // ---------------- 载入 ----------------

    public void load(Reader r) throws IOException {
        BufferedReader br = new BufferedReader(r, 1 << 16);
        String line;
        Group g = null;
        int i = 0;
        while ((line = br.readLine()) != null) {
            if (line.isEmpty()) continue;
            char c = line.charAt(0);
            if (c == '!') {
                for (String s : line.substring(line.indexOf(' ') + 1).split(" ")) addSyll(s);
            } else if (c == '@') {
                int sp = line.indexOf(' ');
                int n = Integer.parseInt(line.substring(sp + 1).trim());
                g = new Group();
                g.w = new String[n]; g.py = new String[n]; g.wt = new int[n];
                i = 0;
                groups.put(line.substring(1, sp), g);
            } else if (g != null && i < g.w.length) {
                int t1 = line.indexOf('\t'), t2 = line.indexOf('\t', t1 + 1);
                g.w[i] = line.substring(0, t1);
                String py = line.substring(t1 + 1, t2);
                g.py[i] = py.indexOf(' ') < 0 ? py.intern() : py;
                g.wt[i] = Integer.parseInt(line.substring(t2 + 1));
                i++;
            }
        }
        loaded = true;
    }

    private void addSyll(String s) {
        if (s.isEmpty()) return;
        syll.add(s);
        for (int k = 1; k <= s.length(); k++) {
            String p = s.substring(0, k);
            if (prefix.add(p)) {
                StringBuilder code = new StringBuilder();
                for (int i = 0; i < p.length(); i++) code.append(digitOf(p.charAt(i)));
                ArrayList<String> l = prefixByCode.get(code.toString());
                if (l == null) { l = new ArrayList<>(); prefixByCode.put(code.toString(), l); }
                l.add(p);
            }
        }
    }

    private final HashMap<String, List<String>> candsCache = new HashMap<>();
    private final HashMap<String, Boolean> fullCache = new HashMap<>();

    /** 一段输入（字母、或 9 键数字、或混着）可能是哪些拼音开头（有快取） */
    private List<String> cands(String piece) {
        List<String> r = candsCache.get(piece);
        if (r == null) {
            if (candsCache.size() > 20000) candsCache.clear();
            r = cands0(piece);
            candsCache.put(piece, r);
        }
        return r;
    }

    private List<String> cands0(String piece) {
        boolean dig = false;
        for (int i = 0; i < piece.length(); i++) if (isDigit(piece.charAt(i))) { dig = true; break; }
        if (!dig) return prefix.contains(piece) ? Collections.singletonList(piece) : Collections.<String>emptyList();
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < piece.length(); i++) code.append(digitOf(piece.charAt(i)));
        ArrayList<String> l = prefixByCode.get(code.toString());
        if (l == null) return Collections.emptyList();
        ArrayList<String> out = new ArrayList<>();
        for (String x : l) {
            boolean ok = true;
            for (int i = 0; i < piece.length() && ok; i++) {
                char c = piece.charAt(i);
                if (!isDigit(c) && x.charAt(i) != c) ok = false;
            }
            if (ok) out.add(x);
        }
        return out;
    }

    private boolean anyFull(String piece) {
        Boolean b = fullCache.get(piece);
        if (b == null) {
            if (fullCache.size() > 20000) fullCache.clear();
            b = false;
            for (String x : cands(piece)) if (syll.contains(x)) { b = true; break; }
            fullCache.put(piece, b);
        }
        return b;
    }

    // ---------------- 用户词频 ----------------

    public synchronized void loadUser(File f) {
        if (!f.exists()) return;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                String[] p = line.split("\t");
                if (p.length == 4 && p[0].equals("c")) {
                    try { userCount.put(p[1] + "\t" + p[2], Integer.parseInt(p[3])); } catch (NumberFormatException ignored) { }
                } else if (p.length == 3 && p[0].equals("p")) {
                    addUserPhrase(p[1], p[2]);
                } else if (p.length == 5 && p[0].equals("n")) {
                    try { putNext(p[1], p[2] + "\t" + p[3], Integer.parseInt(p[4]), false); } catch (NumberFormatException ignored) { }
                }
            }
        } catch (IOException ignored) { }
    }

    public synchronized void saveUser(File f) {
        if (!dirty) return;
        File tmp = new File(f.getPath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            for (ArrayList<String[]> l : userPhrases.values())
                for (String[] p : l) w.write("p\t" + p[0] + "\t" + p[1] + "\n");
            for (Map.Entry<String, Integer> e : userCount.entrySet())
                w.write("c\t" + e.getKey() + "\t" + e.getValue() + "\n");
            w.write(nextLines());
        } catch (IOException e) {
            return;
        }
        if (tmp.renameTo(f)) dirty = false;
    }

    /** 选了一个候选 → 次数 +1 */
    public synchronized void picked(String word, String py) {
        String k = word + "\t" + py;
        Integer c = userCount.get(k);
        userCount.put(k, c == null ? 1 : c + 1);
        if (userCount.size() > 30000) trimUser();
        dirty = true;
    }

    /** 一串拼音分几次选完 → 合起来记成一个新词 */
    public synchronized void learnPhrase(String word, String py) {
        if (word.length() < 2 || word.length() > 10) return;
        String[] s = py.split(" ");
        if (s.length != word.codePointCount(0, word.length())) return;
        if (!inDict(word, py)) addUserPhrase(word, py);
        picked(word, py);
    }

    private void addUserPhrase(String word, String py) {
        String ab = abbr(py.split(" "));
        ArrayList<String[]> l = userPhrases.get(ab);
        if (l == null) { l = new ArrayList<>(); userPhrases.put(ab, l); }
        for (String[] p : l) if (p[0].equals(word) && p[1].equals(py)) return;
        l.add(new String[]{word, py});
        dirty = true;
    }

    private boolean inDict(String word, String py) {
        Group g = groups.get(abbr(py.split(" ")));
        if (g == null) return false;
        for (int i = 0; i < g.w.length; i++) if (g.w[i].equals(word) && g.py[i].equals(py)) return true;
        return false;
    }

    private void trimUser() {   // 太多了 → 删掉只选过一次的
        userCount.values().removeIf(v -> v <= 1);
    }

    public synchronized int count(String word, String py) {
        Integer c = userCount.get(word + "\t" + py);
        return c == null ? 0 : c;
    }

    // ---------------- 下一个词联想 ----------------

    /** maxOnly = 合并云端：次数取大的；不然直接设定 */
    private boolean putNext(String prev, String nextKey, int v, boolean maxOnly) {
        if (prev.isEmpty() || prev.length() > 8) return false;
        HashMap<String, Integer> m = nextMap.get(prev);
        if (m == null) { m = new HashMap<>(); nextMap.put(prev, m); }
        Integer o = m.get(nextKey);
        if (maxOnly && o != null && o >= v) return false;
        if (o == null) nextN++;
        m.put(nextKey, v);
        return true;
    }

    private String nextLines() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, HashMap<String, Integer>> e : nextMap.entrySet())
            for (Map.Entry<String, Integer> x : e.getValue().entrySet())
                b.append("n\t").append(e.getKey()).append('\t').append(x.getKey()).append('\t').append(x.getValue()).append('\n');
        return b.toString();
    }

    /** 打了 prev 之后接着打 next → 记一次 */
    public synchronized void learnNext(String prev, String next, String nextPy) {
        if (prev == null || next == null || prev.isEmpty() || next.isEmpty() || next.length() > 8 || nextPy == null) return;
        String k = next + "\t" + nextPy;
        HashMap<String, Integer> m = nextMap.get(prev);
        Integer o = m == null ? null : m.get(k);
        putNext(prev, k, o == null ? 1 : o + 1, false);
        if (nextN > 20000) {   // 太多了 → 删掉只出现过一次的
            nextN = 0;
            for (HashMap<String, Integer> mm : nextMap.values()) { mm.values().removeIf(v -> v <= 1); nextN += mm.size(); }
            nextMap.values().removeIf(HashMap::isEmpty);
        }
        dirty = true;
    }

    /**
     * 打完 prev（拼音 py）之后，下一个可能打什么。
     * ① 自己以前接过的（最优先）② 词库里以 prev 开头的词，后面那截，例如 我们 → 一起、的、是。
     */
    public synchronized List<Cand> predict(String prev, String py, int max) {
        ArrayList<Cand> out = new ArrayList<>();
        if (!loaded || prev == null || prev.isEmpty()) return out;
        HashMap<String, Cand> best = new HashMap<>();
        HashMap<String, Integer> m = nextMap.get(prev);
        if (m != null) for (Map.Entry<String, Integer> e : m.entrySet()) {
            int t = e.getKey().indexOf('\t');
            String w = e.getKey().substring(0, t);
            offer(best, new Cand(w, e.getKey().substring(t + 1), 0, true, 100 + e.getValue()));
        }
        if (py != null && !py.isEmpty() && prev.codePointCount(0, prev.length()) <= 3) {
            String[] ps = py.split(" ");
            if (ps.length == prev.codePointCount(0, prev.length())) {
                String ab = abbr(ps), head = py + " ";
                ArrayList<String> keys = new ArrayList<>();
                for (char x = 'a'; x <= 'z'; x++) {
                    keys.add(ab + x);
                    if (ps.length <= 2) for (char y = 'a'; y <= 'z'; y++) keys.add(ab + x + y);
                }
                for (String k : keys) {
                    Group g = groups.get(k);
                    if (g != null) {
                        int got = 0;
                        for (int i = 0; i < g.w.length && got < 6; i++) {
                            if (!g.w[i].startsWith(prev) || !g.py[i].startsWith(head)) continue;
                            got++;
                            String suf = g.w[i].substring(prev.length());
                            double sc = score(g.wt[i], count(g.w[i], g.py[i])) - (k.length() - ab.length() - 1) * 1.5;
                            offer(best, new Cand(suf, g.py[i].substring(head.length()), 0, true, sc));
                        }
                    }
                    ArrayList<String[]> up = userPhrases.get(k);
                    if (up != null) for (String[] p : up)
                        if (p[0].startsWith(prev) && p[1].startsWith(head))
                            offer(best, new Cand(p[0].substring(prev.length()), p[1].substring(head.length()), 0, true, score(2000, count(p[0], p[1])) + 2));
                }
            }
        }
        out.addAll(best.values());
        Collections.sort(out, (a, b) -> Double.compare(b.score, a.score));
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    // ---------------- 拼音纠错 ----------------

    /** 最少几个完整音节可以切完整串（切不完回传 -1） */
    private int cleanSylls(String s) {
        int n = s.length();
        int[] d = new int[n + 1];
        Arrays.fill(d, Integer.MAX_VALUE);
        d[0] = 0;
        for (int i = 0; i < n; i++) {
            if (d[i] == Integer.MAX_VALUE) continue;
            for (int L = 1; L <= 6 && i + L <= n; L++)
                if (syll.contains(s.substring(i, i + L)) && d[i] + 1 < d[i + L]) d[i + L] = d[i] + 1;
        }
        return d[n] == Integer.MAX_VALUE ? -1 : d[n];
    }

    /** 打错的拼音（两个字母顺序反了、多按了一下）→ 改好的那串；没得改回传 null */
    public synchronized String fix(String input) {
        if (!loaded || input == null) return null;
        String s = input.toLowerCase();
        if (s.length() < 3 || s.indexOf('\'') >= 0) return null;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < 'a' || s.charAt(i) > 'z') return null;
        if (cleanSylls(s) > 0) return null;          // 本来就切得完，没打错
        String best = null;
        int bn = Integer.MAX_VALUE;
        for (int i = 0; i + 1 < s.length(); i++) {
            if (s.charAt(i) == s.charAt(i + 1)) {    // 多按一下：nihhao → nihao
                String c = s.substring(0, i) + s.substring(i + 1);
                int n = cleanSylls(c);
                if (n > 0 && n < bn) { bn = n; best = c; }
                continue;
            }
            String c = s.substring(0, i) + s.charAt(i + 1) + s.charAt(i) + s.substring(i + 2);   // 顺序反了：nihoa → nihao
            int n = cleanSylls(c);
            if (n > 0 && n < bn) { bn = n; best = c; }
        }
        return best;
    }

    // ---------------- 查询 ----------------

    private static String abbr(String[] s) {
        StringBuilder b = new StringBuilder();
        for (String x : s) if (!x.isEmpty()) b.append(x.charAt(0));
        return b.toString();
    }

    /** 把输入切成「音节或音节开头」，ends[i] = 第 i 段在原输入的结束位置 */
    private void seg(String s, int pos, ArrayList<String> cur, ArrayList<Integer> ends,
                     List<String[]> out, List<int[]> outEnds) {
        if (out.size() >= segCap) return;
        while (pos < s.length() && s.charAt(pos) == '\'') pos++;
        if (pos >= s.length()) {
            if (!cur.isEmpty()) {
                out.add(cur.toArray(new String[0]));
                int[] e = new int[ends.size()];
                for (int i = 0; i < e.length; i++) e[i] = ends.get(i);
                outEnds.add(e);
            }
            return;
        }
        int max = Math.min(6, s.length() - pos);
        boolean any = false;
        for (int L = max; L >= 1; L--) {
            String p = s.substring(pos, pos + L);
            if (p.indexOf('\'') >= 0) continue;
            if (cands(p).isEmpty()) continue;
            any = true;
            cur.add(p); ends.add(pos + L);
            seg(s, pos + L, cur, ends, out, outEnds);
            cur.remove(cur.size() - 1); ends.remove(ends.size() - 1);
        }
        if (!any && !cur.isEmpty()) {   // 打不下去了（例如乱打的字母）→ 到这里为止
            out.add(cur.toArray(new String[0]));
            int[] e = new int[ends.size()];
            for (int i = 0; i < e.length; i++) e[i] = ends.get(i);
            outEnds.add(e);
        }
    }

    /** -1 = 对不上，0 = 用开头对上，1 = 完整对上 */
    private int match(String py, String[] pieces, boolean[] full, int k) {
        int idx = 0, exact = 1;
        for (int i = 0; i < k; i++) {
            int sp = py.indexOf(' ', idx);
            int end = sp < 0 ? py.length() : sp;
            String p = pieces[i];
            int sl = end - idx;
            if (sl < p.length()) return -1;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j), y = py.charAt(idx + j);
                if (isDigit(c) ? digitOf(y) != c : y != c) return -1;
            }
            if (sl != p.length()) {
                boolean canPrefix = !full[i] || i == k - 1;
                if (!canPrefix) return -1;
                exact = 0;
            }
            if (sp < 0) return i == k - 1 ? exact : -1;
            idx = sp + 1;
        }
        return -1;
    }

    /** 每段可能的第一个字母，组合出所有缩写（9 键会有好几个） */
    private List<String> abbrs(String[] S, int k) {
        List<String> out = new ArrayList<>();
        out.add("");
        for (int i = 0; i < k; i++) {
            HashSet<Character> firsts = new HashSet<>();
            for (String x : cands(S[i])) firsts.add(x.charAt(0));
            List<String> nx = new ArrayList<>();
            for (String a : out) for (char f : firsts) nx.add(a + f);
            out = nx;
            if (out.size() > 3000) break;
        }
        return out;
    }

    private int segCap = 150;

    private static boolean hasDigitStr(String s) {
        for (int i = 0; i < s.length(); i++) if (isDigit(s.charAt(i))) return true;
        return false;
    }

    private double score(int wt, int cnt) {
        return Math.log(wt + 1.0) + 2.5 * Math.log(1.0 + cnt);
    }

    public synchronized List<Cand> query(String input, int max) {
        List<Cand> res = query0(input, max);
        if (!fixTypos) return res;
        String f = fix(input);
        if (f == null) return res;
        // 改好的那串能整串对上的词，排到最前面（只拿整串对上的，所以等于吃掉整个输入）
        ArrayList<Cand> out = new ArrayList<>();
        for (Cand c : query0(f, 6)) {
            if (c.consumed < f.length() || !c.exact) continue;
            out.add(new Cand(c.word, c.py, input.length(), true, c.score));
            if (out.size() >= 3) break;
        }
        if (out.isEmpty()) return res;
        for (Cand c : res) {
            boolean dup = false;
            for (Cand o : out) if (o.word.equals(c.word)) { dup = true; break; }
            if (!dup) out.add(c);
        }
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    private List<Cand> query0(String input, int max) {
        ArrayList<Cand> res = new ArrayList<>();
        if (!loaded || input == null || input.isEmpty()) return res;
        input = input.toLowerCase();
        List<String[]> segs = new ArrayList<>();
        List<int[]> segEnds = new ArrayList<>();
        segCap = hasDigitStr(input) ? 60 : 150;
        seg(input, 0, new ArrayList<>(), new ArrayList<>(), segs, segEnds);

        HashMap<String, Cand> best = new HashMap<>();
        HashSet<String> done = new HashSet<>();
        for (int si = 0; si < segs.size(); si++) {
            String[] S = segs.get(si);
            int[] E = segEnds.get(si);
            for (int k = S.length; k >= 1; k--) {
                if (k < S.length && si >= 3) break;   // 只吃掉一部分的候选：只看最好的 3 种切法就够
                StringBuilder key = new StringBuilder();
                for (int i = 0; i < k; i++) key.append(S[i]).append('|');
                if (!done.add(key.toString())) continue;
                int consumed = E[k - 1];
                boolean[] full = new boolean[k];
                for (int i = 0; i < k; i++) full[i] = anyFull(S[i]);
                for (String ab : abbrs(S, k)) {
                    Group g = groups.get(ab);
                    if (g != null) {
                        // 完整对上的、只对上开头的（打 jia 出 jian / jiao）分开算名额：
                        // 不然常用的 jian、jiao 会把名额用完，比较少用的 jia 字就出不来
                        int gotExact = 0, gotPrefix = 0;
                        for (int i = 0; i < g.w.length && (gotExact < 150 || gotPrefix < 40); i++) {
                            int m = match(g.py[i], S, full, k);
                            if (m < 0) continue;
                            if (m == 1) { if (gotExact >= 150) continue; gotExact++; }
                            else { if (gotPrefix >= 40) continue; gotPrefix++; }
                            offer(best, new Cand(g.w[i], g.py[i], consumed, m == 1, score(g.wt[i], count(g.w[i], g.py[i]))));
                        }
                    }
                    ArrayList<String[]> up = userPhrases.get(ab);
                    if (up != null) for (String[] p : up) {
                        int m = match(p[1], S, full, k);
                        if (m >= 0) offer(best, new Cand(p[0], p[1], consumed, m == 1, score(2000, count(p[0], p[1]))));
                    }
                }
            }
        }
        res.addAll(best.values());
        Cand sen = sentence(segs, segEnds);
        if (sen != null) {
            Cand o = best.get(sen.word);
            if (o == null || o.consumed < sen.consumed) { res.remove(o); res.add(sen); }
        }
        Collections.sort(res, (a, b) -> {
            if (a.consumed != b.consumed) return b.consumed - a.consumed;
            if (a.exact != b.exact) return a.exact ? -1 : 1;
            if (!a.exact) {   // 简拼：音节少的（切得比较整齐的）先
                int na = sylls(a.py), nb = sylls(b.py);
                if (na != nb) return na - nb;
            }
            return Double.compare(b.score, a.score);
        });
        if (res.size() > max) return new ArrayList<>(res.subList(0, max));
        return res;
    }

    private static int sylls(String py) {
        int n = 1;
        for (int i = 0; i < py.length(); i++) if (py.charAt(i) == ' ') n++;
        return n;
    }

    /**
     * 整句：用第一种「每段都是完整音节」的切法，动态规划挑出最好的一串词，
     * 例如 wo'jin'tian'hen'hao → 我 + 今天 + 很好。
     */
    private Cand sentence(List<String[]> segs, List<int[]> ends) {
        for (int si = 0; si < segs.size() && si < 3; si++) {
            String[] S = segs.get(si);
            int n = S.length;
            if (n < 3) return null;
            boolean[] full = new boolean[n];
            boolean allFull = true;
            for (int i = 0; i < n; i++) { full[i] = anyFull(S[i]); if (!full[i] && i < n - 1) allFull = false; }
            if (!allFull) continue;
            double[] bs = new double[n + 1];
            int[] from = new int[n + 1];
            String[][] word = new String[n + 1][];
            Arrays.fill(bs, Double.NEGATIVE_INFINITY);
            bs[0] = 0;
            for (int j = 1; j <= n; j++) {
                for (int i = Math.max(0, j - 5); i < j; i++) {
                    if (bs[i] == Double.NEGATIVE_INFINITY) continue;
                    String[] w = bestExact(S, full, i, j);
                    if (w == null) continue;
                    double sc = bs[i] + Double.parseDouble(w[2]) - 20.0;   // 每多一个词扣分 → 喜欢长词
                    if (sc > bs[j]) { bs[j] = sc; from[j] = i; word[j] = w; }
                }
            }
            if (bs[n] == Double.NEGATIVE_INFINITY) continue;
            StringBuilder w = new StringBuilder(), py = new StringBuilder();
            ArrayList<String[]> parts = new ArrayList<>();
            for (int j = n; j > 0; j = from[j]) parts.add(0, word[j]);
            if (parts.size() < 2) return null;     // 一个词就对得上的，普通候选已经有了
            for (String[] p : parts) {
                w.append(p[0]);
                if (py.length() > 0) py.append(' ');
                py.append(p[1]);
            }
            return new Cand(w.toString(), py.toString(), ends.get(si)[n - 1], true, 1e8);
        }
        return null;
    }

    /** S[i..j) 这几段，完整对上的最常用的词（最后一段可以只打开头）。回传 {词, 拼音, 分数} */
    private String[] bestExact(String[] S, boolean[] full, int i, int j) {
        int k = j - i;
        String[] sub = new String[k];
        boolean[] f = new boolean[k];
        System.arraycopy(S, i, sub, 0, k);
        System.arraycopy(full, i, f, 0, k);
        String[] bestW = null;
        double bestSc = Double.NEGATIVE_INFINITY;
        for (String ab : abbrs(sub, k)) {
            Group g = groups.get(ab);
            if (g != null) {
                for (int x = 0; x < g.w.length; x++) {
                    int m = match(g.py[x], sub, f, k);
                    if (m < 0 || (m == 0 && j < S.length)) continue;
                    double sc = score(g.wt[x], count(g.w[x], g.py[x]));
                    if (sc > bestSc) { bestSc = sc; bestW = new String[]{g.w[x], g.py[x], Double.toString(sc)}; }
                    break;   // 组里是按词频排的，第一个对上的就是最好的（用户次数另外算）
                }
            }
            ArrayList<String[]> up = userPhrases.get(ab);
            if (up != null) for (String[] p : up) {
                int m = match(p[1], sub, f, k);
                if (m < 0 || (m == 0 && j < S.length)) continue;
                double sc = score(2000, count(p[0], p[1]));
                if (sc > bestSc) { bestSc = sc; bestW = new String[]{p[0], p[1], Double.toString(sc)}; }
            }
        }
        return bestW;
    }

    private static void offer(HashMap<String, Cand> best, Cand c) {
        Cand o = best.get(c.word);
        if (o == null || better(c, o)) best.put(c.word, c);
    }

    private static boolean better(Cand a, Cand b) {
        if (a.consumed != b.consumed) return a.consumed > b.consumed;
        if (a.exact != b.exact) return a.exact;
        return a.score > b.score;
    }

    /** 给候选条上面显示：ni'hao'ma（9 键的数字会换成最可能的拼音） */
    private String prettyIn = null, prettyOut = null;

    public synchronized String pretty(String input) {
        if (!loaded) return input;
        if (input.equals(prettyIn)) return prettyOut;
        prettyIn = input;
        prettyOut = pretty0(input);
        return prettyOut;
    }

    private String pretty0(String input) {
        List<String[]> segs = new ArrayList<>();
        List<int[]> ends = new ArrayList<>();
        seg(input.toLowerCase(), 0, new ArrayList<>(), new ArrayList<>(), segs, ends);
        if (segs.isEmpty()) return input;
        String[] s = segs.get(0);
        StringBuilder b = new StringBuilder();
        int last = 0;
        for (int i = 0; i < s.length; i++) {
            if (i > 0) b.append('\'');
            b.append(bestLetters(s[i]));
            last = ends.get(0)[i];
        }
        if (last < input.length()) b.append(input.substring(last));
        return b.toString();
    }

    private String bestLetters(String piece) {
        List<String> c = cands(piece);
        if (c.isEmpty()) return piece;
        for (String x : c) if (syll.contains(x)) return x;
        return c.get(0);
    }

    /** 整串换成字母（9 键按 ⏎ 时用） */
    public synchronized String letters(String input) {
        return pretty(input).replace("'", "");
    }

    /** 9 键：第一段可能是哪些拼音（给左边/上面那排选） */
    public synchronized List<String> firstOptions(String input) {
        ArrayList<String> out = new ArrayList<>();
        if (!loaded || input.isEmpty() || !isDigit(input.charAt(0))) return out;
        int maxL = 0;
        while (maxL < input.length() && maxL < 6 && isDigit(input.charAt(maxL))) maxL++;
        for (int L = maxL; L >= 1; L--) {
            for (String x : cands(input.substring(0, L)))
                if ((syll.contains(x) || L == 1) && !out.contains(x)) out.add(x);
        }
        return out;
    }

    /** 词库云同步：导出 */
    public synchronized String exportUser() {
        StringBuilder b = new StringBuilder();
        for (ArrayList<String[]> l : userPhrases.values())
            for (String[] p : l) b.append("p\t").append(p[0]).append('\t').append(p[1]).append('\n');
        for (Map.Entry<String, Integer> e : userCount.entrySet())
            b.append("c\t").append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        b.append(nextLines());
        return b.toString();
    }

    /** 词库云同步：合并（次数取大的，造的词取联集）。回传有没有新东西 */
    public synchronized boolean mergeUser(String text) {
        boolean changed = false;
        for (String line : text.split("\n")) {
            String[] p = line.split("\t");
            if (p.length == 4 && p[0].equals("c")) {
                try {
                    int v = Integer.parseInt(p[3]);
                    String k = p[1] + "\t" + p[2];
                    Integer o = userCount.get(k);
                    if (o == null || o < v) { userCount.put(k, v); changed = true; }
                } catch (NumberFormatException ignored) { }
            } else if (p.length == 5 && p[0].equals("n")) {
                try { if (putNext(p[1], p[2] + "\t" + p[3], Integer.parseInt(p[4]), true)) changed = true; }
                catch (NumberFormatException ignored) { }
            } else if (p.length == 3 && p[0].equals("p")) {
                int before = userPhrases.size();
                ArrayList<String[]> l = userPhrases.get(abbr(p[2].split(" ")));
                int n = l == null ? 0 : l.size();
                addUserPhrase(p[1], p[2]);
                ArrayList<String[]> l2 = userPhrases.get(abbr(p[2].split(" ")));
                if (userPhrases.size() != before || (l2 != null && l2.size() != n)) changed = true;
            }
        }
        if (changed) dirty = true;
        return changed;
    }

    public synchronized boolean isDirty() { return dirty; }
}
