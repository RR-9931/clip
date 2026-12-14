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
        Cand(String w, String py, int consumed, boolean exact, double score) {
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

    // 用户的：选过几次 / 自己造的词
    private final HashMap<String, Integer> userCount = new HashMap<>();
    private final HashMap<String, ArrayList<String[]>> userPhrases = new HashMap<>();
    private boolean dirty = false;
    private volatile boolean loaded = false;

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
        for (int k = 1; k <= s.length(); k++) prefix.add(s.substring(0, k));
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

    // ---------------- 查询 ----------------

    private static String abbr(String[] s) {
        StringBuilder b = new StringBuilder();
        for (String x : s) if (!x.isEmpty()) b.append(x.charAt(0));
        return b.toString();
    }

    /** 把输入切成「音节或音节开头」，ends[i] = 第 i 段在原输入的结束位置 */
    private void seg(String s, int pos, ArrayList<String> cur, ArrayList<Integer> ends,
                     List<String[]> out, List<int[]> outEnds) {
        if (out.size() >= 150) return;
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
            if (!syll.contains(p) && !prefix.contains(p)) continue;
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
    private int match(String py, String[] pieces, int k) {
        int idx = 0, exact = 1;
        for (int i = 0; i < k; i++) {
            int sp = py.indexOf(' ', idx);
            String s = sp < 0 ? py.substring(idx) : py.substring(idx, sp);
            String p = pieces[i];
            if (!s.equals(p)) {
                boolean canPrefix = !syll.contains(p) || i == k - 1;
                if (!canPrefix || !s.startsWith(p)) return -1;
                exact = 0;
            }
            if (sp < 0) return i == k - 1 ? exact : -1;
            idx = sp + 1;
        }
        return -1;
    }

    private double score(int wt, int cnt) {
        return Math.log(wt + 1.0) + 2.5 * Math.log(1.0 + cnt);
    }

    public synchronized List<Cand> query(String input, int max) {
        ArrayList<Cand> res = new ArrayList<>();
        if (!loaded || input == null || input.isEmpty()) return res;
        input = input.toLowerCase();
        List<String[]> segs = new ArrayList<>();
        List<int[]> segEnds = new ArrayList<>();
        seg(input, 0, new ArrayList<>(), new ArrayList<>(), segs, segEnds);

        HashMap<String, Cand> best = new HashMap<>();
        HashSet<String> done = new HashSet<>();
        for (int si = 0; si < segs.size(); si++) {
            String[] S = segs.get(si);
            int[] E = segEnds.get(si);
            for (int k = S.length; k >= 1; k--) {
                StringBuilder key = new StringBuilder();
                for (int i = 0; i < k; i++) key.append(S[i]).append('|');
                if (!done.add(key.toString())) continue;
                String[] sub = new String[k];
                System.arraycopy(S, 0, sub, 0, k);
                String ab = abbr(sub);
                int consumed = E[k - 1];

                Group g = groups.get(ab);
                if (g != null) {
                    int got = 0;
                    for (int i = 0; i < g.w.length && got < 60; i++) {
                        int m = match(g.py[i], S, k);
                        if (m < 0) continue;
                        got++;
                        offer(best, new Cand(g.w[i], g.py[i], consumed, m == 1, score(g.wt[i], count(g.w[i], g.py[i]))));
                    }
                }
                ArrayList<String[]> up = userPhrases.get(ab);
                if (up != null) for (String[] p : up) {
                    int m = match(p[1], S, k);
                    if (m >= 0) offer(best, new Cand(p[0], p[1], consumed, m == 1, score(2000, count(p[0], p[1]))));
                }
            }
        }
        res.addAll(best.values());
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

    private static void offer(HashMap<String, Cand> best, Cand c) {
        Cand o = best.get(c.word);
        if (o == null || better(c, o)) best.put(c.word, c);
    }

    private static boolean better(Cand a, Cand b) {
        if (a.consumed != b.consumed) return a.consumed > b.consumed;
        if (a.exact != b.exact) return a.exact;
        return a.score > b.score;
    }

    /** 给候选条上面显示：ni'hao'ma */
    public synchronized String pretty(String input) {
        if (!loaded) return input;
        List<String[]> segs = new ArrayList<>();
        List<int[]> ends = new ArrayList<>();
        seg(input.toLowerCase(), 0, new ArrayList<>(), new ArrayList<>(), segs, ends);
        if (segs.isEmpty()) return input;
        String[] s = segs.get(0);
        StringBuilder b = new StringBuilder();
        int last = 0;
        for (int i = 0; i < s.length; i++) { if (i > 0) b.append('\''); b.append(s[i]); last = ends.get(0)[i]; }
        if (last < input.length()) b.append(input.substring(last));
        return b.toString();
    }
}
