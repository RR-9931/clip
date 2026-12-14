package com.weihang.feitie;

import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 键盘计算器：从光标前面的字找出结尾那段算式，算出答案。
 * 支持 + - * / × ÷ ^ % 括号、小数、千分位（1,200）、RM / $ 前缀。
 */
public final class Calc {

    private Calc() { }

    // 结尾那段：数字、运算符号、括号、空格、逗号、货币
    private static final Pattern TAIL = Pattern.compile("[0-9０-９.,，()（）+\\-−*/×÷^%＋＊／\\s]+$");

    /** 光标前的字 → {算式, 答案}；不是算式就 null */
    public static String[] check(String before) {
        if (before == null || before.isEmpty()) return null;
        String b = before;
        boolean hasEq = false;
        String t = b.replaceAll("\\s+$", "");
        if (t.endsWith("=") || t.endsWith("＝")) { hasEq = true; t = t.substring(0, t.length() - 1); }
        Matcher m = TAIL.matcher(t);
        if (!m.find()) return null;
        String expr = m.group().trim();
        // 只拿最后一个「完整」的算式：开头不能是运算符号（负号可以）
        while (!expr.isEmpty() && "+*/×÷^%)）,，".indexOf(expr.charAt(0)) >= 0) expr = expr.substring(1).trim();
        if (expr.length() < 3) return null;
        String norm = normalize(expr);
        // 至少要有一个运算（只有数字、只有 10% 都不算）
        if (!norm.matches(".*[0-9)%][-+*/^][-+(0-9.].*")) return null;
        // 不是算式的：电话 012-3456789、日期 15/12/2026、2026-12-15
        if (norm.matches("0\\d{1,3}-\\d{6,}") || norm.matches("\\+?\\d{2,4}-\\d{3,4}-?\\d{3,5}")) return null;
        if (norm.matches("\\d{1,2}/\\d{1,2}/\\d{2,4}") || norm.matches("\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}")) return null;
        char last = norm.charAt(norm.length() - 1);
        if (!(Character.isDigit(last) || last == ')' || last == '%')) return null;
        try {
            Parser p = new Parser(norm);
            double v = p.parse();
            if (Double.isNaN(v) || Double.isInfinite(v)) return null;
            String ans = format(v);
            if (expr.indexOf(',') >= 0 || expr.indexOf('，') >= 0) ans = commas(ans);   // 算式有千分位 → 答案也加
            return new String[]{expr, ans, hasEq ? "1" : "0"};
        } catch (Exception e) {
            return null;
        }
    }

    static String normalize(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '０' && c <= '９') c = (char) ('0' + (c - '０'));
            switch (c) {
                case '×': case '＊': c = '*'; break;
                case '÷': case '／': c = '/'; break;
                case '−': c = '-'; break;
                case '＋': c = '+'; break;
                case '（': c = '('; break;
                case '）': c = ')'; break;
                case '，': c = ','; break;
                default:
            }
            if (Character.isWhitespace(c)) continue;
            // 千分位逗号：前后都是数字、后面刚好 3 位 → 拿掉
            if (c == ',') continue;
            b.append(c);
        }
        return b.toString();
    }

    static String format(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-9 && Math.abs(v) < 1e15) return Long.toString(Math.round(v));
        BigDecimal d = new BigDecimal(v).round(new java.math.MathContext(10)).stripTrailingZeros();
        String s = d.toPlainString();
        return s;
    }

    static String commas(String n) {
        boolean neg = n.startsWith("-");
        if (neg) n = n.substring(1);
        int dot = n.indexOf('.');
        String ip = dot < 0 ? n : n.substring(0, dot), fp = dot < 0 ? "" : n.substring(dot);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < ip.length(); i++) {
            if (i > 0 && (ip.length() - i) % 3 == 0) b.append(',');
            b.append(ip.charAt(i));
        }
        return (neg ? "-" : "") + b + fp;
    }

    /** 加减乘除 + 次方 + 百分比 + 括号 */
    private static final class Parser {
        private final String s;
        private int i = 0;

        Parser(String s) { this.s = s; }

        double parse() {
            double v = expr();
            if (i != s.length()) throw new IllegalArgumentException("多出东西");
            return v;
        }

        private double expr() {
            double v = term();
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '+' || c == '-') {
                    i++;
                    int save = i;
                    double r = term();
                    // 200+10% = 220（百分比跟着前面那个数）
                    if (i > 0 && s.charAt(i - 1) == '%' && isPlainPercent(save)) r = v * r;
                    v = c == '+' ? v + r : v - r;
                } else break;
            }
            return v;
        }

        private boolean isPlainPercent(int from) {
            for (int k = from; k < i - 1; k++) {
                char c = s.charAt(k);
                if (!(Character.isDigit(c) || c == '.')) return false;
            }
            return true;
        }

        private double term() {
            double v = power();
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '*' || c == '/') {
                    i++;
                    double r = power();
                    if (c == '*') v *= r;
                    else { if (r == 0) throw new ArithmeticException("除以 0"); v /= r; }
                } else break;
            }
            return v;
        }

        private double power() {
            double v = unary();
            if (i < s.length() && s.charAt(i) == '^') {
                i++;
                v = Math.pow(v, power());
            }
            return v;
        }

        private double unary() {
            if (i < s.length() && s.charAt(i) == '-') { i++; return -unary(); }
            if (i < s.length() && s.charAt(i) == '+') { i++; return unary(); }
            return postfix();
        }

        private double postfix() {
            double v = atom();
            while (i < s.length() && s.charAt(i) == '%') { i++; v /= 100; }
            return v;
        }

        private double atom() {
            if (i < s.length() && s.charAt(i) == '(') {
                i++;
                double v = expr();
                if (i >= s.length() || s.charAt(i) != ')') throw new IllegalArgumentException("括号没关");
                i++;
                return v;
            }
            int st = i;
            while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
            if (st == i) throw new IllegalArgumentException("要数字");
            return Double.parseDouble(s.substring(st, i));
        }
    }
}
