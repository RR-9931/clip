package com.weihang.feitie;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 跟 Supabase 讲话 + 存设定。网络的方法都要在背景线程叫。 */
public class Cloud {

    public static final int MAX_LEN = 200000;

    public static class Item {
        public long id;
        public String content;
        public String device;
        public String createdAt;
        public String kind = "text";   // text | image
        public String meta = "";
        public boolean isImage() { return "image".equals(kind); }
        public boolean isFile() { return "file".equals(kind); }
        public boolean isText() { return !isImage() && !isFile(); }
        /** 文件名（content 是「[文件] 名字」） */
        public String fileName() {
            String n = content == null ? "" : content.replaceFirst("^\\[文件\\]\\s*", "");
            return n.isEmpty() ? "file" : n;
        }
    }

    private final SharedPreferences sp;

    public Cloud(Context c) {
        sp = c.getApplicationContext().getSharedPreferences("feitie", Context.MODE_PRIVATE);
    }

    public String url() { return sp.getString("u", ""); }
    public String key() { return sp.getString("k", ""); }
    public String room() { return sp.getString("r", ""); }

    public boolean ready() {
        return url().startsWith("https://") && !key().isEmpty() && room().length() >= 24;
    }

    public String device() {
        String d = sp.getString("dev", "");
        return d.isEmpty() ? "手机 " + Build.MODEL : d;
    }

    public void setDevice(String d) { sp.edit().putString("dev", d.trim()).apply(); }

    public String giphyKey() { return sp.getString("giphy", ""); }
    public void setGiphyKey(String k) { sp.edit().putString("giphy", k.trim()).apply(); }

    public boolean zhMode() { return sp.getBoolean("zh", true); }
    public void setZhMode(boolean b) { sp.edit().putBoolean("zh", b).apply(); }

    public SharedPreferences prefs() { return sp; }

    /** 普通 GET（GIPHY 用） */
    public static byte[] getBytes(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(15000);
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (is != null) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
                is.close();
            }
            if (code >= 400) {
                String t = new String(bo.toByteArray(), StandardCharsets.UTF_8);
                try { JSONObject j = new JSONObject(t); t = j.optJSONObject("meta") != null ? j.getJSONObject("meta").optString("msg", t) : j.optString("message", t); } catch (Exception ignored) { }
                throw new Exception(code + " " + t);
            }
            return bo.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    public long lastId() { return sp.getLong("lastId", 0); }
    public void setLastId(long id) { sp.edit().putLong("lastId", id).apply(); }

    /** 最后一次「本机剪贴板 ↔ 云端」同步过的内容，用来防止自己传给自己 */
    public String lastLocal() { return sp.getString("lastLocal", ""); }
    public void setLastLocal(String s) {
        if (s != null && s.length() < 20000) sp.edit().putString("lastLocal", s).apply();
        else sp.edit().putString("lastLocal", s == null ? "" : "#" + s.hashCode() + ":" + s.length()).apply();
    }
    public boolean sameAsLastLocal(String s) {
        if (s == null) return true;
        String l = lastLocal();
        if (s.length() < 20000) return s.equals(l);
        return l.equals("#" + s.hashCode() + ":" + s.length());
    }

    /** 解析 FEITIE1:xxxx 配对码 → {url, key, room} */
    public static String[] parsePair(String code) throws Exception {
        String s = code == null ? "" : code.replaceAll("\\s+", "");
        int i = s.indexOf("FEITIE1:");
        if (i < 0) throw new Exception("这不是飞贴的配对码（要以 FEITIE1: 开头）");
        s = s.substring(i + 8);
        byte[] b;
        try {
            b = Base64.decode(s, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        } catch (IllegalArgumentException e) {
            throw new Exception("配对码坏掉了，是不是没 copy 完整？");
        }
        JSONObject j = new JSONObject(new String(b, StandardCharsets.UTF_8));
        String u = j.getString("u").replaceAll("/+$", "");
        return new String[]{u, j.getString("k"), j.getString("r")};
    }

    public void savePair(String[] p) {
        sp.edit().putString("u", p[0]).putString("k", p[1]).putString("r", p[2])
                .putLong("lastId", 0).apply();
    }

    private static String readAll(InputStream is) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    private String rpc(String fn, JSONObject body) throws Exception { return rpc(fn, body, 30000); }

    private String rpc(String fn, JSONObject body, int readMs) throws Exception {
        if (!ready()) throw new Exception("还没配对");
        HttpURLConnection c = (HttpURLConnection) new URL(url() + "/rest/v1/rpc/" + fn).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(readMs);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("apikey", key());
            if (key().startsWith("eyJ")) c.setRequestProperty("Authorization", "Bearer " + key());
            byte[] out = body.toString().getBytes(StandardCharsets.UTF_8);
            OutputStream os = c.getOutputStream();
            os.write(out);
            os.close();
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String txt = is == null ? "" : readAll(is);
            if (code >= 400) {
                String m = txt;
                try { m = new JSONObject(txt).optString("message", txt); } catch (Exception ignored) { }
                throw new Exception(code + " " + m);
            }
            return txt;
        } finally {
            c.disconnect();
        }
    }

    public long push(String content) throws Exception {
        JSONObject b = new JSONObject();
        b.put("p_key", room());
        b.put("p_content", content);
        b.put("p_device", device());
        String t = rpc("clip_push", b).trim();
        try { return Long.parseLong(t); } catch (NumberFormatException e) { return 0; }
    }

    /** 上传图片（bytes → base64） */
    public long pushImage(byte[] data, String mime, String meta) throws Exception {
        JSONObject b = new JSONObject();
        b.put("p_key", room());
        b.put("p_data", Base64.encodeToString(data, Base64.NO_WRAP));
        b.put("p_mime", mime);
        b.put("p_meta", meta);
        b.put("p_device", device());
        String t = rpc("clip_push_image", b).trim();
        try { return Long.parseLong(t); } catch (NumberFormatException e) { return 0; }
    }

    /** 下载图片：回传 {mime, bytes} */
    public Object[] blob(long id) throws Exception {
        JSONObject b = new JSONObject();
        b.put("p_key", room());
        b.put("p_id", id);
        JSONArray a = new JSONArray(rpc("clip_blob", b));
        if (a.length() == 0) throw new Exception("图片已经被删掉了");
        JSONObject o = a.getJSONObject(0);
        return new Object[]{o.getString("mime"), Base64.decode(o.getString("data"), Base64.DEFAULT)};
    }

    public static final int FILE_MAX = 20 * 1048576, CHUNK = 1572864;

    public interface Progress { void at(int i, int n); }

    /** 上传文件（≤ 20MB），切成 1.5MB 一块；回传新的 id。要先跑 setup4.sql */
    public long pushFile(byte[] data, String name, String mime, Progress pr) throws Exception {
        if (data.length == 0) throw new Exception(name + " 是空的");
        if (data.length > FILE_MAX) throw new Exception(name + " 太大了（" + Img.kb(data.length) + "），最多 20MB");
        byte[] rnd = new byte[12];
        new java.security.SecureRandom().nextBytes(rnd);
        StringBuilder up = new StringBuilder();
        for (byte x : rnd) up.append(String.format("%02x", x & 0xff));
        int n = (data.length + CHUNK - 1) / CHUNK;
        for (int i = 0; i < n; i++) {
            if (pr != null) pr.at(i, n);
            int off = i * CHUNK, len = Math.min(CHUNK, data.length - off);
            JSONObject b = new JSONObject();
            b.put("p_key", room());
            b.put("p_up", up.toString());
            b.put("p_seq", i);
            b.put("p_data", Base64.encodeToString(data, off, len, Base64.NO_WRAP));
            for (int t = 0; ; t++) {
                try { rpc("clip_put_chunk", b, 90000); break; }
                catch (Exception e) { if (t >= 2) throw fileErr(e); Thread.sleep(2000L * (t + 1)); }
            }
        }
        JSONObject b = new JSONObject();
        b.put("p_key", room());
        b.put("p_up", up.toString());
        b.put("p_name", name);
        b.put("p_mime", mime == null ? "" : mime);
        b.put("p_size", data.length);
        b.put("p_n", n);
        b.put("p_device", device());
        try {
            String t = rpc("clip_push_file", b).trim();
            try { return Long.parseLong(t); } catch (NumberFormatException e) { return 0; }
        } catch (Exception e) { throw fileErr(e); }
    }

    private static Exception fileErr(Exception e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        if (m.contains("Could not find the function")) return new Exception("云端还没跑 setup4.sql");
        return e;
    }

    /** 下载文件：回传 {name, mime, bytes} */
    public Object[] getFile(long id, Progress pr) throws Exception {
        JSONObject b = new JSONObject();
        b.put("p_key", room());
        b.put("p_id", id);
        JSONArray a;
        try { a = new JSONArray(rpc("clip_file", b)); } catch (Exception e) { throw fileErr(e); }
        if (a.length() == 0) throw new Exception("文件已经被删掉了");
        JSONObject o = a.getJSONObject(0);
        int n = o.getInt("n");
        ByteArrayOutputStream bo = new ByteArrayOutputStream((int) Math.min(o.optLong("size", 0), FILE_MAX));
        for (int i = 0; i < n; i++) {
            if (pr != null) pr.at(i, n);
            JSONObject q = new JSONObject();
            q.put("p_key", room());
            q.put("p_id", id);
            q.put("p_seq", i);
            String t = rpc("clip_chunk", q, 90000).trim();
            if (t.startsWith("\"")) t = new JSONArray("[" + t + "]").getString(0);
            bo.write(Base64.decode(t, Base64.DEFAULT));
        }
        return new Object[]{o.getString("name"), o.optString("mime", "application/octet-stream"), bo.toByteArray()};
    }

    /** 云端只留 days 天（要先跑 setup3.sql） */
    public int prune(int days) throws Exception {
        JSONObject b = new JSONObject();
        b.put("p_key", room());
        b.put("p_days", days);
        String t = rpc("clip_prune", b).trim();
        try { return Integer.parseInt(t); } catch (NumberFormatException e) { return 0; }
    }

    /** 删一条 */
    public void delete(long id) throws Exception {
        JSONObject b = new JSONObject();
        b.put("p_key", room());
        b.put("p_id", id);
        rpc("clip_delete", b);
    }

    /** 小仓库：词库 / 快捷短语 / emoji 常用 */
    public String kvGet(String k) throws Exception {
        JSONObject b = new JSONObject();
        b.put("p_key", room());
        b.put("p_k", k);
        JSONArray a = new JSONArray(rpc("clip_kv_get", b));
        return a.length() == 0 ? null : a.getJSONObject(0).getString("v");
    }

    public void kvPut(String k, String v) throws Exception {
        JSONObject b = new JSONObject();
        b.put("p_key", room());
        b.put("p_k", k);
        b.put("p_v", v);
        rpc("clip_kv_put", b);
    }

    /** 拿 since 之后的，最新的在前面 */
    public List<Item> pull(long since, int limit) throws Exception {
        JSONObject b = new JSONObject();
        b.put("p_key", room());
        b.put("p_since", since);
        b.put("p_limit", limit);
        JSONArray a = new JSONArray(rpc("clip_pull", b));
        List<Item> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            Item it = new Item();
            it.id = o.getLong("id");
            it.content = o.optString("content", "");
            it.device = o.isNull("device") ? "" : o.optString("device", "");
            it.createdAt = o.optString("created_at", "");
            it.kind = o.isNull("kind") ? "text" : o.optString("kind", "text");
            it.meta = o.isNull("meta") ? "" : o.optString("meta", "");
            out.add(it);
        }
        return out;
    }
}
