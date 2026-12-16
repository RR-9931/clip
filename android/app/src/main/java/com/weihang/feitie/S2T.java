package com.weihang.feitie;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.HashMap;

/** 简体 → 繁体（OpenCC 字典：先对词，再对字） */
public final class S2T {

    private final HashMap<String, String> phrases = new HashMap<>();
    private final HashMap<Integer, String> chars = new HashMap<>();
    private int maxLen = 1;

    public void load(Reader r) throws IOException {
        BufferedReader br = new BufferedReader(r, 1 << 16);
        String line;
        while ((line = br.readLine()) != null) {
            int a = line.indexOf('\t'), b = line.indexOf('\t', a + 1);
            if (a != 1 || b < 0) continue;
            String k = line.substring(a + 1, b), v = line.substring(b + 1);
            if (line.charAt(0) == 'c') chars.put(k.codePointAt(0), v);
            else { phrases.put(k, v); maxLen = Math.max(maxLen, k.length()); }
        }
    }

    public String convert(String s) {
        if (s == null || s.isEmpty()) return s;
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            boolean hit = false;
            for (int L = Math.min(maxLen, s.length() - i); L >= 2; L--) {
                String v = phrases.get(s.substring(i, i + L));
                if (v != null) { out.append(v); i += L; hit = true; break; }
            }
            if (hit) continue;
            int cp = s.codePointAt(i);
            String v = chars.get(cp);
            if (v != null) out.append(v); else out.appendCodePoint(cp);
            i += Character.charCount(cp);
        }
        return out.toString();
    }
}
