package com.weihang.feitie;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 飞键记账：光标前那一行刚好是「午餐 15」「午餐 rm15.50 tng」「RM15 午餐」才算，其他一律不理。
 * 只是认字，不存、不传；要用户按了才会送。
 */
public final class Money {

    private Money() { }

    public static final class Acc {
        public final String id, name, emoji;
        public Acc(String id, String name, String emoji) { this.id = id; this.name = name; this.emoji = emoji; }
    }

    public static final class Hit {
        public String raw;      // 那一行原文
        public String note;
        public long sen;
        public Acc acc;         // 有打户口名才有
    }

    private static final String NOTE = "([^\\d\\n]{1,20}?)";
    private static final String AMT = "(\\d{1,3}(?:,\\d{3})+(?:\\.\\d{1,2})?|\\d{1,6}(?:\\.\\d{1,2})?)";
    private static final Pattern A = Pattern.compile("^\\s*" + NOTE + "(\\s*(?:rm|RM|Rm)\\s*|\\s*)" + AMT + "(\\s*(?:块钱|块|令吉|rm|RM))?(?:\\s+(\\D.{0,19}))?\\s*$");
    private static final Pattern B = Pattern.compile("^\\s*(?:(?:rm|RM|Rm)\\s*" + AMT + "|" + AMT + "\\s*(?:块钱|块|令吉|rm|RM))\\s*" + NOTE + "\\s*$");
    // 后面跟数字但不是花钱的
    private static final Pattern NO = Pattern.compile("(?i)(.*(验证码|密码|房间|房号|号码|编号|第|版本|今天|明天|昨天|后天|星期|礼拜|周|温度|体重|身高|岁|=|到|至|是|有|约|前|后|早上|下午|晚上|中午|凌晨|剩|差|等|共|才|都|就)|(.*[^a-z])?(page|code|otp|pin|password|room|lot|no|version|ver|level|lvl|line|unit|jalan|jln|block|blok|step|part|chapter|top|iphone|windows|android|plc|grade|form|class|at|in|to|and|than|from|of|is))\\.?\\s*$");

    public static Hit parse(String before, List<Acc> accs) {
        if (before == null || accs == null || accs.isEmpty()) return null;
        String line = before.substring(before.lastIndexOf('\n') + 1);
        if (line.length() > 48 || line.trim().isEmpty()) return null;
        Hit h = new Hit();
        h.raw = line;
        String amt;
        Matcher b = B.matcher(line), m = A.matcher(line);
        if (b.matches()) {
            amt = b.group(1) != null ? b.group(1) : b.group(2);
            h.note = b.group(3).trim();
        } else if (m.matches()) {
            String n = m.group(1), gap = m.group(2);
            boolean rm = gap.toLowerCase(Locale.ROOT).contains("rm") || m.group(4) != null;
            amt = m.group(3);
            if (m.group(5) != null) {
                h.acc = find(m.group(5), accs);
                if (h.acc == null && !near(m.group(5), accs)) return null;   // 「买 15 个」不是记账；对到两个户口就让他自己选
            }
            h.note = n.trim();
            if (h.note.isEmpty()) return null;
            char last = h.note.charAt(h.note.length() - 1);
            if (gap.isEmpty() && last < 0x80) return null;  // iphone15、A4
            if (!rm && h.acc == null) {
                if (NO.matcher(h.note).matches()) return null;
                if (amt.matches("(19|20)\\d\\d")) return null;             // 年份
                if (amt.length() > 1 && amt.charAt(0) == '0' && amt.charAt(1) != '.') return null;   // 012…
                if (amt.matches("\\d{6}")) return null;                    // 验证码
            }
        } else return null;
        // 说明里要有字，不能有句子的标点
        if (!h.note.matches(".*\\p{L}.*") || h.note.matches(".*[，。？！?!：:；;/@#=+*×÷%<>~～()（）\\[\\]-].*")) return null;
        if (h.note.split("\\s+").length > 4) return null;
        h.sen = Math.round(Double.parseDouble(amt.replace(",", "")) * 100);
        return h.sen > 0 ? h : null;
    }

    private static String norm(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", ""); }

    /** 打的户口名 → 户口：全名、开头、包含、英文首字母（tng = Touch n Go）。对到两个以上就当没有，不乱猜 */
    static Acc find(String q, List<Acc> accs) {
        String k = norm(q);
        if (k.isEmpty()) return null;
        for (Acc a : accs) if (norm(a.name).equals(k)) return a;
        if (k.length() < 2) return null;
        for (int pass = 0; pass < 3; pass++) {
            Acc hit = null;
            int n = 0;
            for (Acc a : accs) {
                String x = norm(a.name);
                boolean ok = pass == 0 ? x.startsWith(k) : pass == 1 ? initials(a.name).startsWith(k) : x.contains(k);
                if (ok) { hit = a; n++; }
            }
            if (n == 1) return hit;
            if (n > 1) return null;
        }
        return null;
    }

    private static boolean near(String q, List<Acc> accs) {
        String k = norm(q);
        if (k.length() < 2) return false;
        for (Acc a : accs) if (norm(a.name).contains(k)) return true;
        return false;
    }

    private static String initials(String s) {
        StringBuilder b = new StringBuilder();
        for (String w : s.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) if (!w.isEmpty()) b.append(w.charAt(0));
        return b.toString();
    }

    public static String rm(long sen) {
        return sen % 100 == 0 ? "RM" + sen / 100 : String.format(Locale.ROOT, "RM%d.%02d", sen / 100, sen % 100);
    }
}
