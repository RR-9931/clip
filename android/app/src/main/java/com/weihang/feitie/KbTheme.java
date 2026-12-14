package com.weihang.feitie;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;

/** 键盘主题 + 背景图 */
final class KbTheme {

    static final String[][] LIST = {
            {"auto", "跟手机"}, {"paper", "纸白"}, {"ink", "墨夜"},
            {"blue", "飞贴蓝"}, {"green", "书斋绿"}, {"purple", "钱簿紫"}};

    final String id;
    final boolean dark;
    final int bg, key, func, text, text2, acc, onAcc, bad;

    private KbTheme(String id, boolean dark, int bg, int key, int func, int text, int text2, int acc, int onAcc, int bad) {
        this.id = id; this.dark = dark; this.bg = bg; this.key = key; this.func = func;
        this.text = text; this.text2 = text2; this.acc = acc; this.onAcc = onAcc; this.bad = bad;
    }

    static KbTheme of(String id, boolean sysDark) {
        switch (id) {
            case "paper": return light();
            case "ink": return new KbTheme("ink", true, 0xFF000000, 0xFF1C1C1F, 0xFF2C2C30, 0xFFF2F2F2, 0xFFA0A0A8, 0xFF6AA8FF, 0xFF0B1424, 0xFFFF8A80);
            case "blue": return new KbTheme("blue", true, 0xFF0E2441, 0xFF1B3B63, 0xFF264E7D, 0xFFEAF2FF, 0xFFA9C1E3, 0xFF7DB7FF, 0xFF0B1424, 0xFFFF9A90);
            case "green": return new KbTheme("green", true, 0xFF17302A, 0xFF27473F, 0xFF35594F, 0xFFEAF4F0, 0xFFB2CCC3, 0xFF8FD1B8, 0xFF10241E, 0xFFFF9A90);
            case "purple": return new KbTheme("purple", true, 0xFF1E1A35, 0xFF322B57, 0xFF41396E, 0xFFF0EEFF, 0xFFC3BCEB, 0xFFA99CFF, 0xFF1A1533, 0xFFFF9A90);
            default: return sysDark ? darkDefault() : light();
        }
    }

    private static KbTheme light() {
        return new KbTheme("paper", false, 0xFFE6EAF0, 0xFFFFFFFF, 0xFFCCD4DF, 0xFF161A22, 0xFF4A5260, 0xFF2F7DE1, 0xFFFFFFFF, 0xFFB3261E);
    }

    private static KbTheme darkDefault() {
        return new KbTheme("auto", true, 0xFF15181D, 0xFF2C313A, 0xFF3B424D, 0xFFEEF1F5, 0xFFB4BCC8, 0xFF6AA8FF, 0xFF0B1424, 0xFFFF8A80);
    }

    static KbTheme current(Context c, SharedPreferences sp) {
        boolean sysDark = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return of(sp.getString("theme", "auto"), sysDark);
    }

    /** 颜色加透明度（背景图时按键要半透明） */
    static int alpha(int color, int pct) {
        return (Math.max(0, Math.min(255, pct * 255 / 100)) << 24) | (color & 0x00FFFFFF);
    }

    // ---------------- 背景图 ----------------

    static File srcFile(Context c) { return new File(c.getFilesDir(), "kb_bg_src.jpg"); }
    static File bgFile(Context c) { return new File(c.getFilesDir(), "kb_bg.jpg"); }

    static boolean hasBg(Context c, SharedPreferences sp) {
        return sp.getBoolean("bgOn", false) && bgFile(c).exists();
    }

    /** 从相册挑的照片 → 存一份原图（最宽 1440） */
    static void setSource(Context c, Uri uri) throws Exception {
        Bitmap bm = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.getContentResolver(), uri), (dec, info, s) -> {
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            float k = Math.min(1f, 1440f / Math.max(w, h));
            dec.setTargetSize(Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)));
            dec.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        try (FileOutputStream fo = new FileOutputStream(srcFile(c))) { bm.compress(Bitmap.CompressFormat.JPEG, 92, fo); }
        bm.recycle();
    }

    /** 按模糊程度（0–3）做出键盘用的背景 */
    static void render(Context c, int blur) throws Exception {
        Bitmap src = BitmapFactory.decodeFile(srcFile(c).getPath());
        if (src == null) throw new Exception("找不到原图");
        Bitmap out = src;
        if (blur > 0) {
            int f = blur == 1 ? 6 : blur == 2 ? 12 : 24;          // 缩小再放大 = 模糊
            Bitmap small = Bitmap.createScaledBitmap(src, Math.max(1, src.getWidth() / f), Math.max(1, src.getHeight() / f), true);
            Bitmap mid = Bitmap.createScaledBitmap(small, Math.max(1, src.getWidth() / 3), Math.max(1, src.getHeight() / 3), true);
            out = Bitmap.createScaledBitmap(mid, src.getWidth(), src.getHeight(), true);
            small.recycle();
            mid.recycle();
        }
        try (FileOutputStream fo = new FileOutputStream(bgFile(c))) { out.compress(Bitmap.CompressFormat.JPEG, 90, fo); }
        if (out != src) out.recycle();
        src.recycle();
    }
}
