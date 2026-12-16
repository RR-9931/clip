package com.weihang.feitie;

import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import java.io.OutputStream;
import java.util.List;

/** 文件：读分享进来的、上传、下载存到「下载/飞贴」、打开 */
final class Files {

    private Files() { }

    /** 读 Uri → {bytes, name, mime}；超过 20MB 先挡 */
    static Object[] read(Context c, Uri u) throws Exception {
        ContentResolver cr = c.getContentResolver();
        String name = null;
        long size = -1;
        try (Cursor q = cr.query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (q != null && q.moveToFirst()) {
                if (!q.isNull(0)) name = q.getString(0);
                if (!q.isNull(1)) size = q.getLong(1);
            }
        } catch (Exception ignored) { }
        if (name == null || name.isEmpty()) {
            String p = u.getLastPathSegment();
            name = p == null || p.isEmpty() ? "file" : p.substring(p.lastIndexOf('/') + 1);
        }
        if (size > Cloud.FILE_MAX) throw new Exception(name + " 太大了（" + Img.kb((int) Math.min(size, Integer.MAX_VALUE)) + "），最多 20MB");
        String mime = cr.getType(u);
        if (mime == null || mime.isEmpty()) mime = mimeOf(name);
        byte[] b = Img.readAll(cr.openInputStream(u));
        return new Object[]{b, name, mime};
    }

    static String mimeOf(String name) {
        int i = name.lastIndexOf('.');
        String m = i < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(i + 1).toLowerCase());
        return m == null ? "application/octet-stream" : m;
    }

    static String icon(String name) {
        String e = name.lastIndexOf('.') < 0 ? "" : name.substring(name.lastIndexOf('.') + 1).toLowerCase();
        if (e.equals("pdf")) return "📕";
        if (e.matches("docx?|odt|rtf|pages")) return "📘";
        if (e.matches("xlsx?|csv|ods|numbers")) return "📗";
        if (e.matches("pptx?|key|odp")) return "📙";
        if (e.matches("zip|rar|7z|gz|tar")) return "🗜";
        if (e.matches("mp3|m4a|wav|aac|flac|ogg")) return "🎵";
        if (e.matches("mp4|mov|mkv|avi|webm")) return "🎬";
        if (e.matches("jpe?g|png|gif|webp|heic|bmp")) return "🖼";
        if (e.equals("apk")) return "🤖";
        return "📄";
    }

    /** 存到 下载/飞贴（Android 10 以上不用权限） */
    static Uri saveToDownloads(Context c, String name, String mime, byte[] data) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, name);
        v.put(MediaStore.Downloads.MIME_TYPE, mime == null ? mimeOf(name) : mime);
        v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/飞贴");
        v.put(MediaStore.Downloads.IS_PENDING, 1);
        ContentResolver cr = c.getContentResolver();
        Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new Exception("下载文件夹不给存");
        try (OutputStream os = cr.openOutputStream(u)) {
            if (os == null) throw new Exception("下载文件夹不给存");
            os.write(data);
        } catch (Exception e) {
            cr.delete(u, null, null);
            throw e;
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.Downloads.IS_PENDING, 0);
        cr.update(u, done, null, null);
        return u;
    }

    /** 用别的 app 打开；没有 app 能开就回传 false */
    static boolean open(Context c, Uri u, String mime) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(u, mime == null ? "*/*" : mime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(Intent.createChooser(i, "用什么打开").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (ActivityNotFoundException e) {
            return false;
        }
    }

    interface Msg { void say(String s, boolean done); }

    private static void toast(Context app, String s) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app, s, Toast.LENGTH_SHORT).show());
    }

    /** 背景上传一串已经读好的文件（{bytes, name, mime}） */
    static void uploadAll(Context c, List<Object[]> files, Msg msg) {
        final Context app = c.getApplicationContext();
        final Msg m = msg != null ? msg : (s, done) -> { if (done) toast(app, s); };
        new Thread(() -> {
            Cloud cloud = new Cloud(app);
            int ok = 0;
            String last = "";
            for (Object[] f : files) {
                final String name = (String) f[1];
                try {
                    cloud.pushFile((byte[]) f[0], name, (String) f[2], (i, n) -> m.say("⬆ " + name + "  " + (i * 100 / n) + "%", false));
                    ok++;
                    last = name;
                } catch (Exception e) {
                    m.say("✗ " + e.getMessage(), true);
                    try { Thread.sleep(2500); } catch (InterruptedException ignored) { }
                }
            }
            if (ok == 1) m.say("✈ " + last + " 飞出去了", true);
            else if (ok > 1) m.say("✈ " + ok + " 个文件飞出去了", true);
        }).start();
    }

    /** 背景下载 → 存到 下载/飞贴 → 打开（open=false 就只存） */
    static void download(Context c, Cloud.Item it, boolean open, Msg msg) {
        final Context app = c.getApplicationContext();
        final Msg m = msg != null ? msg : (s, done) -> { if (done) toast(app, s); };
        new Thread(() -> {
            try {
                Cloud cloud = new Cloud(app);
                final String nm = it.fileName();
                Object[] r = cloud.getFile(it.id, (i, n) -> m.say("⬇ " + nm + "  " + (i * 100 / n) + "%", false));
                String name = ((String) r[0]).replaceAll("[\\\\/:*?\"<>|]", "_");
                Uri u = saveToDownloads(app, name, (String) r[1], (byte[]) r[2]);
                m.say("✓ 存在「下载/飞贴」：" + name, true);
                if (open) new Handler(Looper.getMainLooper()).post(() -> {
                    if (!open(app, u, (String) r[1])) Toast.makeText(app, "没有 app 能打开，去「下载/飞贴」找", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                m.say("✗ " + e.getMessage(), true);
            }
        }).start();
    }
}
