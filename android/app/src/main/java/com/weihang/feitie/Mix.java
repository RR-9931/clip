package com.weihang.feitie;

import java.util.ArrayList;
import java.util.List;

/** 中英混输：英文候选要排在哪里 */
public final class Mix {

    /** 候选的 py 是这个 = 英文词 */
    public static final String EN = "\u0002en";

    private Mix() { }

    public static List<PinyinEngine.Cand> merge(List<PinyinEngine.Cand> zh, String comp, EnglishDict ed) {
        if (ed == null || comp.length() < 2) return zh;
        boolean letters = true, digits = true;
        for (int i = 0; i < comp.length(); i++) {
            char c = comp.charAt(i);
            if (c < 'a' || c > 'z') letters = false;
            if (c < '2' || c > '9') digits = false;
        }
        if (!letters && !digits) return zh;          // 混着字母和数字、有分词符号 → 不出英文
        List<String> ws = letters ? ed.lookup(comp, 3) : ed.lookupT9(comp, 3);
        if (ws.isEmpty()) return zh;
        boolean exact = letters ? ws.get(0).equals(comp) : true;

        // 这串能不能好好地拼成中文？
        PinyinEngine.Cand top = zh.isEmpty() ? null : zh.get(0);
        boolean pinyinOk = top != null && top.exact && top.consumed >= comp.length();
        boolean zhIsSentence = pinyinOk && top.score >= 1e8 - 1;   // 中文那边只是硬拼出来的整句（meeting → 么饿听）

        boolean enFirst = !pinyinOk
                || (exact && zhIsSentence)
                || (exact && ed.userCount(ws.get(0)) >= 2);              // 你常打这个英文词

        if (digits && !enFirst) {
            // 9 键：中文是正常的词 → 英文只放一个，而且要打到 4 个键以上，免得乱
            if (comp.length() < 4) return zh;
            ws = ws.subList(0, 1);
        }

        List<PinyinEngine.Cand> en = new ArrayList<>();
        for (String w : ws) en.add(new PinyinEngine.Cand(w, EN, comp.length(), letters ? w.equals(comp) : true, 0));

        List<PinyinEngine.Cand> out = new ArrayList<>(zh.size() + en.size());
        if (enFirst) {
            out.addAll(en);
            out.addAll(zh);
        } else {
            int at = Math.min(digits ? 3 : 2, zh.size());
            out.addAll(zh.subList(0, at));
            out.addAll(en);
            out.addAll(zh.subList(at, zh.size()));
        }
        return out;
    }
}
