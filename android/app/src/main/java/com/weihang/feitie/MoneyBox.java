package com.weihang.feitie;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/** 飞键记的账先放这里，再整包放进飞贴小仓库的 mbin，钱簿打开时会来拿。30 天后清掉。 */
final class MoneyBox {

    private MoneyBox() { }

    private static final long KEEP = 30L * 86400000L;

    static synchronized JSONArray read(SharedPreferences sp) {
        try { return new JSONArray(sp.getString("mbOut", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    static boolean dirty(SharedPreferences sp) { return sp.getBoolean("mbDirty", false); }

    static synchronized void add(SharedPreferences sp, JSONObject o) {
        JSONArray a = read(sp);
        a.put(o);
        sp.edit().putString("mbOut", a.toString()).putBoolean("mbDirty", true).apply();
    }

    static synchronized void undo(SharedPreferences sp, String id) {
        JSONArray a = read(sp);
        try {
            for (int i = 0; i < a.length(); i++) if (id.equals(a.getJSONObject(i).optString("id"))) a.getJSONObject(i).put("x", 1);
        } catch (Exception ignored) { }
        sp.edit().putString("mbOut", a.toString()).putBoolean("mbDirty", true).apply();
    }

    private static final Object NET = new Object();

    /** 要在背景线程叫。跟云端的合并（别台手机也可能记），再放回去 */
    static void flush(Cloud cloud, SharedPreferences sp) throws Exception {
        synchronized (NET) {
            if (!dirty(sp)) return;
            String before = sp.getString("mbOut", "[]");
            long old = System.currentTimeMillis() - KEEP;
            JSONArray mine = new JSONArray(before), out = new JSONArray(), keep = new JSONArray();
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < mine.length(); i++) {
                JSONObject o = mine.getJSONObject(i);
                if (o.optLong("t") < old) continue;
                ids.add(o.optString("id"));
                out.put(o);
                keep.put(o);
            }
            String v = cloud.kvGet("mbin");
            JSONArray far;
            try { far = new JSONArray(v == null ? "[]" : v); } catch (Exception e) { far = new JSONArray(); }
            for (int i = 0; i < far.length(); i++) {
                JSONObject o = far.optJSONObject(i);
                if (o != null && o.optLong("t") >= old && ids.add(o.optString("id"))) out.put(o);
            }
            cloud.kvPut("mbin", out.toString());
            synchronized (MoneyBox.class) {      // 送的时候又记了新的 → 还是脏的，下次再送
                if (before.equals(sp.getString("mbOut", "[]"))) sp.edit().putString("mbOut", keep.toString()).putBoolean("mbDirty", false).apply();
            }
            if (dirty(sp)) flush(cloud, sp);
        }
    }
}
