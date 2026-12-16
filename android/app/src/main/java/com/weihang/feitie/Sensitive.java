package com.weihang.feitie;

import java.util.regex.Pattern;

/** 看起来像验证码 / 密码 / 户口号码 / IC 的东西，不要自动飞上云端 */
public final class Sensitive {

    private Sensitive() { }

    private static final Pattern OTP = Pattern.compile("\\s*\\d{4,8}\\s*");
    private static final Pattern IC = Pattern.compile("\\s*\\d{6}-?\\d{2}-?\\d{4}\\s*");
    private static final Pattern ACCT = Pattern.compile("\\s*\\d[\\d -]{8,22}\\d\\s*");

    /** 回传原因（给状态栏显示）；不是敏感的回传 null */
    public static String why(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty() || t.length() > 80) return null;
        if (OTP.matcher(t).matches() && !t.matches("(19|20)\\d\\d")) return "验证码";   // 2026 是年份不是验证码
        if (IC.matcher(t).matches()) return "IC 号码";
        if (ACCT.matcher(t).matches()) {
            int d = 0;
            for (int i = 0; i < t.length(); i++) if (Character.isDigit(t.charAt(i))) d++;
            boolean phone = t.replaceAll("[ -]", "").matches("(\\+?60|0)1\\d{8,9}");   // 012-3456789 是手机号
            if (d >= 10 && d <= 19 && !phone) return "户口 / 卡号";
        }
        if (looksLikePassword(t)) return "密码";
        return null;
    }

    static boolean looksLikePassword(String t) {
        if (t.length() < 8 || t.length() > 64) return false;
        for (int i = 0; i < t.length(); i++) if (Character.isWhitespace(t.charAt(i)) || t.charAt(i) > 0x7e) return false;
        String low = t.toLowerCase();
        if (low.contains("://") || low.startsWith("www.") || low.matches(".*\\.(com|net|org|my|io|gov|edu)(/.*)?")) return false;
        if (t.matches("[^@]+@[^@]+\\.[a-z]{2,}")) return false;   // email
        if (t.matches("[a-z]+")) return false;                     // 普通英文字
        int lo = 0, up = 0, dg = 0, strong = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c >= 'a' && c <= 'z') lo++;
            else if (c >= 'A' && c <= 'Z') up++;
            else if (c >= '0' && c <= '9') dg++;
            else if ("-_./:".indexOf(c) < 0) strong++;   // - _ . 常常是型号 / 档名，不算
        }
        int kinds = (lo > 0 ? 1 : 0) + (up > 0 ? 1 : 0) + (dg > 0 ? 1 : 0) + (strong > 0 ? 1 : 0);
        if (strong > 0 && kinds >= 3) return true;                                   // P@ssw0rd2026
        return t.length() >= 12 && lo >= 2 && up >= 2 && dg >= 2 && strong == 0
                && !t.matches(".*[a-z]{4,}.*");                                       // a8Fk2LmQ9xZ1（产生出来的密码）
    }
}
