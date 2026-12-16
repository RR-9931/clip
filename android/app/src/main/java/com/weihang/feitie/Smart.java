package com.weihang.feitie;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 剪贴板智能识别：电话 → 打电话 / WhatsApp，网址 → 开网页，email → 写邮件，地址 → Waze / 地图 */
final class Smart {

    private Smart() { }

    static final class Act {
        final String label;
        final String uri;
        final String action;
        Act(String label, String action, String uri) { this.label = label; this.action = action; this.uri = uri; }
    }

    private static final Pattern URL = Pattern.compile("(?i)\\b((?:https?://|www\\.)[^\\s<>\"'，。、；）)]+)");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE = Pattern.compile("(?<![\\d])(\\+?\\d[\\d \\-]{6,16}\\d)(?![\\d])");
    private static final Pattern ADDR = Pattern.compile(
            "(?i)(\\bjalan\\b|\\bjln\\.?\\b|\\blorong\\b|\\btaman\\b|\\bpersiaran\\b|\\blebuh\\b|\\blebuhraya\\b|\\bkampung\\b|\\bkg\\.?\\s|"
                    + "\\bstreet\\b|\\broad\\b|\\bavenue\\b|\\bno\\.?\\s*\\d+|\\b\\d{5}\\b.*\\b(johor|selangor|kuala lumpur|melaka|penang|pulau pinang|perak|pahang|kedah|sabah|sarawak|negeri sembilan|kelantan|terengganu|perlis|putrajaya|batu pahat)\\b|"
                    + "[路街巷道]\\s*\\d|\\d+\\s*号|花园|大厦|广场)");

    /** 一段字可以做什么（最多 3 个） */
    static List<Act> detect(String s) {
        List<Act> out = new ArrayList<>();
        if (s == null) return out;
        String t = s.trim();
        if (t.isEmpty() || t.length() > 500) return out;

        Matcher u = URL.matcher(t);
        if (u.find()) {
            String url = u.group(1);
            if (!url.toLowerCase().startsWith("http")) url = "https://" + url;
            out.add(new Act("🌐 开网页", Intent.ACTION_VIEW, url));
        }
        Matcher e = EMAIL.matcher(t);
        if (e.find() && out.isEmpty()) out.add(new Act("✉ 写邮件", Intent.ACTION_SENDTO, "mailto:" + e.group()));

        Matcher p = PHONE.matcher(t);
        while (p.find() && out.size() < 3) {
            String raw = p.group(1);
            String d = raw.replaceAll("[^\\d+]", "");
            int n = d.replace("+", "").length();
            if (n < 9 || n > 13) continue;
            if (raw.matches("\\d{4}-\\d{2}-\\d{2}")) continue;           // 日期
            if (d.matches("\\d{6}\\d{2}\\d{4}") && raw.matches("\\d{6}-\\d{2}-\\d{4}")) continue;   // IC
            if (!d.startsWith("+") && !d.startsWith("0") && !d.startsWith("60") && !d.startsWith("65")) continue;
            out.add(new Act("📞 打电话", Intent.ACTION_DIAL, "tel:" + d));
            String wa = d.startsWith("+") ? d.substring(1) : d.startsWith("0") ? "60" + d.substring(1) : d;
            out.add(new Act("💬 WhatsApp", Intent.ACTION_VIEW, "https://wa.me/" + wa));
            break;
        }

        if (out.size() < 3 && u.reset().find() == false && ADDR.matcher(t).find() && t.length() <= 200) {
            String q = Uri.encode(t.replaceAll("\\s+", " "));
            out.add(new Act("🚗 Waze", Intent.ACTION_VIEW, "https://waze.com/ul?q=" + q + "&navigate=yes"));
            if (out.size() < 3) out.add(new Act("📍 地图", Intent.ACTION_VIEW, "geo:0,0?q=" + q));
        }
        return out.size() > 3 ? out.subList(0, 3) : out;
    }

    static void run(Context c, Act a) {
        Intent i = new Intent(a.action, Uri.parse(a.uri));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(i);
        } catch (ActivityNotFoundException ex) {
            Toast.makeText(c, "手机没有 app 可以做这个", Toast.LENGTH_SHORT).show();
        }
    }
}
