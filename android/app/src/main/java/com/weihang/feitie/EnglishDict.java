package com.weihang.feitie;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 中英混输用的英文词典（纯 Java，可以在电脑上测）。
 * en.txt 一行一个词，越前面越常用；用户用过的词会加分，自己打的新词也会记住。
 */
public final class EnglishDict {

    private String[] sorted = new String[0];
    private final HashMap<String, Integer> rank = new HashMap<>();
    private final HashMap<String, Integer> user = new HashMap<>();
    private boolean dirty = false;

    public void load(Reader r) throws IOException {
        BufferedReader br = new BufferedReader(r);
        ArrayList<String> l = new ArrayList<>();
        String line;
        while ((line = br.readLine()) != null) {
            String w = line.trim();
            if (w.isEmpty() || rank.containsKey(w)) continue;
            rank.put(w, l.size());
            l.add(w);
        }
        sorted = l.toArray(new String[0]);
        Arrays.sort(sorted);
    }

    public synchronized int userCount(String w) {
        Integer c = user.get(w);
        return c == null ? 0 : c;
    }

    public synchronized boolean isWord(String w) {
        return rank.containsKey(w) || user.containsKey(w);
    }

    /** 选了 / 自己打了这个词 */
    public synchronized void used(String w) {
        w = w.toLowerCase();
        if (w.length() < 2 || w.length() > 30 || !w.matches("[a-z]+")) return;
        user.put(w, userCount(w) + 1);
        dirty = true;
    }

    private double score(String w) {
        Integer r = rank.get(w);
        double base = r == null ? 9000 : r;          // 自己打过的生词：当作中等常用
        return -Math.log(base + 10) + 1.2 * Math.log(1 + userCount(w));
    }

    /** 完整对上的在前（如果有），然后是补全；最多 max 个 */
    public synchronized List<String> lookup(String prefix, int max) {
        List<String> out = new ArrayList<>();
        String p = prefix.toLowerCase();
        if (p.length() < 2 || !p.matches("[a-z]+")) return out;
        if (isWord(p)) out.add(p);
        if (p.length() < 4) return out;           // 三个字母以内只给完整的词，不补全
        ArrayList<String> comp = new ArrayList<>();
        int i = Arrays.binarySearch(sorted, p);
        if (i < 0) i = -i - 1;
        for (; i < sorted.length && sorted[i].startsWith(p); i++) {
            String w = sorted[i];
            if (!w.equals(p) && (rank.get(w) < 12000 || user.containsKey(w))) comp.add(w);   // 冷门词不补全
        }
        for (String w : user.keySet()) if (w.startsWith(p) && !w.equals(p) && !rank.containsKey(w)) comp.add(w);
        comp.sort((a, b) -> Double.compare(score(b), score(a)));
        for (String w : comp) {
            if (out.size() >= max) break;
            out.add(w);
        }
        return out;
    }

    // ---- 9 键：英文 T9（delete = 335383） ----
    private HashMap<String, ArrayList<String>> t9 = null;
    private static final String KEYS = "22233344455566677778889999";

    private static String code(String w) {
        StringBuilder b = new StringBuilder(w.length());
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (c < 'a' || c > 'z') return null;
            b.append(KEYS.charAt(c - 'a'));
        }
        return b.toString();
    }

    /** 按键数字刚好对上的英文词，常用的在前 */
    public synchronized List<String> lookupT9(String digits, int max) {
        List<String> out = new ArrayList<>();
        if (digits.length() < 3) return out;
        if (t9 == null) {
            t9 = new HashMap<>();
            for (String w : rank.keySet()) {
                String c = code(w);
                if (c == null) continue;
                ArrayList<String> l = t9.get(c);
                if (l == null) { l = new ArrayList<>(); t9.put(c, l); }
                l.add(w);
            }
        }
        ArrayList<String> all = new ArrayList<>();
        ArrayList<String> l = t9.get(digits);
        if (l != null) all.addAll(l);
        for (String w : user.keySet()) if (!rank.containsKey(w) && digits.equals(code(w))) all.add(w);
        all.sort((a, b) -> Double.compare(score(b), score(a)));
        for (String w : all) { if (out.size() >= max) break; out.add(w); }
        return out;
    }

    // ---- 存档 / 云同步 ----
    public synchronized String export() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Integer> e : user.entrySet()) b.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        return b.toString();
    }

    /** 次数取大的 */
    public synchronized boolean merge(String text) {
        boolean ch = false;
        if (text == null) return false;
        for (String line : text.split("\n")) {
            int t = line.indexOf('\t');
            if (t <= 0) continue;
            try {
                String w = line.substring(0, t);
                int v = Integer.parseInt(line.substring(t + 1).trim());
                if (v > userCount(w) && w.matches("[a-z]+")) { user.put(w, v); ch = true; }
            } catch (NumberFormatException ignored) { }
        }
        if (ch) dirty = true;
        return ch;
    }

    public synchronized boolean isDirty() { return dirty; }
    public synchronized void clean() { dirty = false; }
}
