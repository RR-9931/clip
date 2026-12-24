package com.weihang.feitie;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.media.ExifInterface;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 云端图片的小缩图：先看记忆体，再看手机里的 cache，都没有才去云端拿一次 */
final class Thumbs {

    private Thumbs() { }

    private static final int MAX = 480;   // 缩图最长边
    private static final LruCache<Long, Bitmap> MEM = new LruCache<Long, Bitmap>(12 * 1024 * 1024) {
        @Override protected int sizeOf(Long k, Bitmap b) { return b.getByteCount(); }
    };
    private static final ExecutorService EXEC = Executors.newFixedThreadPool(2);
    private static final HashSet<Long> LOADING = new HashSet<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 已经有的话马上拿到（没有就 null，不会去载） */
    static Bitmap peek(long id) { return MEM.get(id); }

    /** 一张有圆角、等缩图的 ImageView */
    static ImageView view(Context c, float radiusPx, int bg) {
        ImageView iv = new ImageView(c);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(bg);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radiusPx); }
        });
        iv.setClipToOutline(true);
        return iv;
    }

    /** 把第 id 张图放进 iv（背景载，载好才放；iv 已经拿去放别张就不放） */
    static void into(Context c, long id, ImageView iv) {
        iv.setTag(id);
        Bitmap b = MEM.get(id);
        if (b != null) { iv.setImageBitmap(b); return; }
        iv.setImageDrawable(null);
        final Context app = c.getApplicationContext();
        synchronized (LOADING) {
            if (!LOADING.add(id)) { waitFor(id, iv, 0); return; }
        }
        EXEC.execute(() -> {
            Bitmap r = null;
            try { r = load(app, id); } catch (Throwable ignored) { }
            synchronized (LOADING) { LOADING.remove(id); }
            if (r != null) MEM.put(id, r);
            final Bitmap fr = r;
            MAIN.post(() -> { if (fr != null && Long.valueOf(id).equals(iv.getTag())) iv.setImageBitmap(fr); });
        });
    }

    /** 同一张正在别的地方载 → 等一下再看 */
    private static void waitFor(long id, ImageView iv, int n) {
        MAIN.postDelayed(() -> {
            if (!Long.valueOf(id).equals(iv.getTag())) return;
            Bitmap b = MEM.get(id);
            if (b != null) iv.setImageBitmap(b);
            else if (n < 40) waitFor(id, iv, n + 1);
        }, 250);
    }

    private static File dir(Context c) {
        File d = new File(c.getCacheDir(), "thumbs");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    private static Bitmap load(Context c, long id) throws Exception {
        File f = new File(dir(c), id + ".jpg");
        if (f.isFile()) {
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (b != null) return b;
        }
        Object[] r = new Cloud(c).blob(id);
        byte[] data = (byte[]) r[1];
        Bitmap b = shrink(data);
        if (b == null) return null;
        try (FileOutputStream os = new FileOutputStream(f)) {
            b.compress(Bitmap.CompressFormat.JPEG, 82, os);
        }
        trim(dir(c));
        return b;
    }

    /** bytes → 最长边 ≤ 480 的 Bitmap，照片的方向也转好 */
    static Bitmap shrink(byte[] data) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int s = 1;
        while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= MAX) s *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = s;
        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o2);
        if (b == null) return null;
        float k = Math.min(1f, (float) MAX / Math.max(b.getWidth(), b.getHeight()));
        int rot = 0;
        try {
            int ori = new ExifInterface(new ByteArrayInputStream(data))
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            rot = ori == ExifInterface.ORIENTATION_ROTATE_90 ? 90 : ori == ExifInterface.ORIENTATION_ROTATE_180 ? 180
                    : ori == ExifInterface.ORIENTATION_ROTATE_270 ? 270 : 0;
        } catch (Exception ignored) { }
        if (k < 1f || rot != 0) {
            Matrix m = new Matrix();
            m.postScale(k, k);
            m.postRotate(rot);
            b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        }
        return b;
    }

    /** cache 最多留 80 张，旧的删掉 */
    private static void trim(File d) {
        File[] fs = d.listFiles();
        if (fs == null || fs.length <= 80) return;
        java.util.Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (int i = 0; i < fs.length - 80; i++) fs[i].delete();
    }
}
