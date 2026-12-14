package com.weihang.feitie;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

/** 图片：压缩上传、存给别的 app 用、存相册 */
final class Img {

    static final int MAX_SIDE = 2048;

    private Img() { }

    /** 读 Uri → {bytes, mime, meta}。GIF 原样；其他缩到 2048 以内转 JPEG */
    static Object[] prepare(Context c, Uri uri) throws Exception {
        ContentResolver cr = c.getContentResolver();
        String type = cr.getType(uri);
        if ("image/gif".equals(type)) {
            byte[] b = readAll(cr.openInputStream(uri));
            if (b.length < 6_000_000) return new Object[]{b, "image/gif", "GIF · " + kb(b.length)};
        }
        final int[] wh = new int[2];
        Bitmap bm = ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, uri), (dec, info, src) -> {
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            float s = Math.min(1f, (float) MAX_SIDE / Math.max(w, h));
            wh[0] = Math.max(1, Math.round(w * s));
            wh[1] = Math.max(1, Math.round(h * s));
            dec.setTargetSize(wh[0], wh[1]);
            dec.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        bm.compress(Bitmap.CompressFormat.JPEG, 85, bo);
        bm.recycle();
        byte[] out = bo.toByteArray();
        return new Object[]{out, "image/jpeg", wh[0] + "×" + wh[1] + " · " + kb(out.length)};
    }

    static String kb(int n) {
        return n >= 1024 * 1024 ? String.format("%.1fMB", n / 1048576f) : (n / 1024) + "KB";
    }

    static String ext(String mime) {
        switch (mime) {
            case "image/png": return "png";
            case "image/gif": return "gif";
            case "image/webp": return "webp";
            default: return "jpg";
        }
    }

    /** 存进 cache/share，给 GifProvider 借给别的 app */
    static File shareFile(Context c, String name, byte[] data) throws Exception {
        File dir = new File(c.getCacheDir(), "share");
        if (!dir.exists()) dir.mkdirs();
        File[] old = dir.listFiles();
        if (old != null && old.length > 40) {
            Arrays.sort(old, (x, y) -> Long.compare(x.lastModified(), y.lastModified()));
            for (int i = 0; i < old.length - 30; i++) old[i].delete();
        }
        File f = new File(dir, name);
        try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(data); }
        return f;
    }

    static Uri uriOf(File f) {
        return Uri.parse("content://" + GifProvider.AUTH + "/" + f.getName());
    }

    /** 存到相册 Pictures/飞贴 */
    static void saveToGallery(Context c, byte[] data, String mime, String name) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        v.put(MediaStore.Images.Media.MIME_TYPE, mime);
        v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/飞贴");
        Uri u = c.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new Exception("相册不给存");
        try (OutputStream os = c.getContentResolver().openOutputStream(u)) {
            if (os == null) throw new Exception("相册不给存");
            os.write(data);
        }
    }

    static byte[] readAll(InputStream is) throws Exception {
        if (is == null) throw new Exception("读不到图片");
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return bo.toByteArray();
    }
}
