package com.weihang.feitie;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.File;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 词库（整个 app 共用一份）+ 快捷短语 + emoji 常用 + 云同步 */
final class Dict {

    private static PinyinEngine E;

    private Dict() { }

    static File userFile(Context c) { return new File(c.getFilesDir(), "user.tsv"); }

    /** 会卡住（第一次要载 7MB 词库），在背景线程叫 */
    static synchronized PinyinEngine get(Context c) {
        if (E == null) {
            PinyinEngine e = new PinyinEngine();
            try (Reader r = new InputStreamReader(c.getAssets().open("dict.txt"), StandardCharsets.UTF_8)) {
                e.load(r);
            } catch (Exception ignored) { }
            e.loadUser(userFile(c));
            E = e;
        }
        return E;
    }

    static PinyinEngine peek() { return E; }

    static void save(Context c) {
        PinyinEngine e = E;
        if (e != null) e.saveUser(userFile(c));
    }

    // ---------------- 快捷短语 ----------------

    /** 每行 code=内容；内容里的 \n 代表换行 */
    static List<String[]> phrases(SharedPreferences sp) {
        List<String[]> out = new ArrayList<>();
        for (String line : sp.getString("phrases", "").split("\n")) {
            int i = line.indexOf('=');
            if (i <= 0) continue;
            String code = line.substring(0, i).trim().toLowerCase();
            String text = line.substring(i + 1).replace("\\n", "\n");
            if (!code.isEmpty() && !text.trim().isEmpty()) out.add(new String[]{code, text});
        }
        return out;
    }

    static void setPhrases(SharedPreferences sp, String raw) {
        sp.edit().putString("phrases", raw).putLong("phrasesAt", System.currentTimeMillis()).apply();
    }

    // ---------------- emoji 常用 ----------------

    static LinkedHashMap<String, Integer> emojiCounts(SharedPreferences sp) {
        return parseEmoji(sp.getString("emojiCount", ""));
    }

    static LinkedHashMap<String, Integer> parseEmoji(String raw) {
        LinkedHashMap<String, Integer> m = new LinkedHashMap<>();
        for (String p : raw.split("\u0001")) {
            int i = p.lastIndexOf('\u0002');
            if (i <= 0) continue;
            try { m.put(p.substring(0, i), Integer.parseInt(p.substring(i + 1))); } catch (NumberFormatException ignored) { }
        }
        return m;
    }

    static String emojiString(Map<String, Integer> m) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Integer> x : m.entrySet()) {
            if (b.length() > 0) b.append('\u0001');
            b.append(x.getKey()).append('\u0002').append(x.getValue());
        }
        return b.toString();
    }

    // ---------------- 云同步 ----------------

    /** 词库取联集 / 次数取大；快捷短语新的赢；emoji 次数取大。网络，背景线程叫。 */
    static String sync(Context c) throws Exception {
        Cloud cloud = new Cloud(c);
        if (!cloud.ready()) throw new Exception("还没配对");
        SharedPreferences sp = cloud.prefs();
        PinyinEngine e = get(c);

        // 1) 用户词库
        String remote = cloud.kvGet("dict");
        boolean got = remote != null && e.mergeUser(remote);
        String mine = e.exportUser();
        cloud.kvPut("dict", mine);
        e.saveUser(userFile(c));
        int lines = mine.isEmpty() ? 0 : mine.split("\n").length;

        // 2) 快捷短语（整包，时间新的赢）
        String pr = cloud.kvGet("phrases");
        long localAt = sp.getLong("phrasesAt", 0);
        String phraseNote = "";
        JSONObject rj = null;
        try { if (pr != null) rj = new JSONObject(pr); } catch (Exception ignored) { }
        if (rj != null && rj.optLong("t", 0) > localAt) {
            sp.edit().putString("phrases", rj.optString("v", "")).putLong("phrasesAt", rj.optLong("t", 0)).apply();
            phraseNote = "，快捷短语用了云端的";
        } else if (localAt > 0) {
            JSONObject j = new JSONObject();
            j.put("t", localAt);
            j.put("v", sp.getString("phrases", ""));
            cloud.kvPut("phrases", j.toString());
        }

        // 3) emoji 常用
        LinkedHashMap<String, Integer> em = emojiCounts(sp);
        String er = cloud.kvGet("emoji");
        if (er != null) {
            for (Map.Entry<String, Integer> x : parseEmoji(er).entrySet()) {
                Integer o = em.get(x.getKey());
                if (o == null || o < x.getValue()) em.put(x.getKey(), x.getValue());
            }
            sp.edit().putString("emojiCount", emojiString(em)).apply();
        }
        cloud.kvPut("emoji", emojiString(em));

        sp.edit().putLong("syncAt", System.currentTimeMillis()).apply();
        return "✓ 同步好了：词库 " + lines + " 条" + (got ? "（有从别台合并进来）" : "") + phraseNote;
    }
}
