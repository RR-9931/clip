package com.weihang.feitie;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ClipDescription;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import java.util.List;

/**
 * 透明的小画面，做完就关：
 *  - 选字菜单「飞贴」(PROCESS_TEXT) / 分享「飞贴」(SEND) → 上传那段字
 *  - 快捷开关「飞贴·发送」→ 读剪贴板上传（要等画面拿到焦点，系统才给读）
 *  - 快捷开关「飞贴·接收」→ 拿云端最新一条放进手机剪贴板
 */
public class SendActivity extends Activity {

    public static final String ACT_SEND_CLIP = "com.weihang.feitie.SEND_CLIP";
    public static final String ACT_GET = "com.weihang.feitie.GET_LATEST";

    private Cloud cloud;
    private boolean started = false;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        cloud = new Cloud(this);
        Intent i = getIntent();
        String a = i == null ? null : i.getAction();
        if (!cloud.ready()) {
            toast("飞贴还没配对，先去设定");
            startActivity(new Intent(this, SettingsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            return;
        }
        if (Intent.ACTION_PROCESS_TEXT.equals(a)) {
            send(i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT));
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(a)) {
            java.util.ArrayList<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            sendFiles(l == null ? new java.util.ArrayList<>() : l);
        } else if (Intent.ACTION_SEND.equals(a) && i.getType() != null && i.getType().startsWith("image/")) {
            sendImage((Uri) i.getParcelableExtra(Intent.EXTRA_STREAM));
        } else if (Intent.ACTION_SEND.equals(a) && i.getParcelableExtra(Intent.EXTRA_STREAM) != null
                && (i.getStringExtra(Intent.EXTRA_TEXT) == null || !"text/plain".equals(i.getType()))) {
            java.util.ArrayList<Uri> l = new java.util.ArrayList<>();
            l.add((Uri) i.getParcelableExtra(Intent.EXTRA_STREAM));
            sendFiles(l);
        } else if (Intent.ACTION_SEND.equals(a)) {
            String sub = i.getStringExtra(Intent.EXTRA_SUBJECT);
            String txt = i.getStringExtra(Intent.EXTRA_TEXT);
            if (sub != null && txt != null && !txt.contains(sub)) txt = sub + "\n" + txt;
            send(txt != null ? txt : sub);
        } else if (ACT_GET.equals(a)) {
            get();
        } else if (!ACT_SEND_CLIP.equals(a)) {
            finish();
        }
        // ACT_SEND_CLIP：等 onWindowFocusChanged
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || started) return;
        Intent i = getIntent();
        if (i != null && ACT_SEND_CLIP.equals(i.getAction())) {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            CharSequence s = null;
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData cd = cm.getPrimaryClip();
                if (cd != null && cd.getItemCount() > 0) {
                    ClipDescription d = cd.getDescription();
                    Uri u = cd.getItemAt(0).getUri();
                    if (u != null && d != null && d.hasMimeType("image/*")) { sendImage(u); return; }
                    s = cd.getItemAt(0).coerceToText(this);
                }
            }
            send(s);
        }
    }

    private void send(CharSequence cs) {
        started = true;
        final String s = cs == null ? "" : cs.toString();
        if (s.trim().isEmpty()) { toast("是空的，没东西可以飞"); finish(); return; }
        if (s.length() > Cloud.MAX_LEN) { toast("太长了"); finish(); return; }
        new Thread(() -> {
            String msg;
            try {
                cloud.push(s);
                cloud.setLastLocal(s);
                msg = "✈ 飞出去了：" + preview(s);
            } catch (Exception e) {
                msg = "✗ 发不到：" + e.getMessage();
            }
            final String m = msg;
            runOnUiThread(() -> { toast(m); finish(); });
        }).start();
    }

    private void sendImage(final Uri u) {
        started = true;
        if (u == null) { toast("没收到图片"); finish(); return; }
        toast("图片上传中…");
        new Thread(() -> {
            String msg;
            try {
                Object[] p = Img.prepare(this, u);
                cloud.pushImage((byte[]) p[0], (String) p[1], (String) p[2]);
                cloud.setLastLocal("img:" + u);
                msg = "✈ 图片飞出去了（" + p[2] + "）";
            } catch (Exception e) {
                msg = "✗ 图片发不到：" + e.getMessage();
            }
            final String m = msg;
            runOnUiThread(() -> { toast(m); finish(); });
        }).start();
    }

    /** 分享进来的文件：先在这里读完（读的权限跟着这个画面），再关画面，背景慢慢传 */
    private void sendFiles(final List<Uri> us) {
        started = true;
        if (us.isEmpty()) { toast("没收到文件"); finish(); return; }
        toast(us.size() == 1 ? "文件准备上传…" : us.size() + " 个文件准备上传…");
        new Thread(() -> {
            java.util.ArrayList<Object[]> ok = new java.util.ArrayList<>();
            String err = null;
            for (Uri u : us) {
                if (ok.size() >= 10) { err = "一次最多 10 个"; break; }
                try { ok.add(Files.read(this, u)); }
                catch (Throwable e) { err = e instanceof OutOfMemoryError ? "文件太大，读不下" : e.getMessage(); }
            }
            final String e2 = err;
            runOnUiThread(() -> {
                if (e2 != null) toast("✗ " + e2);
                if (!ok.isEmpty()) Files.uploadAll(this, ok, null);
                finish();
            });
        }).start();
    }

    private void get() {
        started = true;
        new Thread(() -> {
            String msg;
            try {
                List<Cloud.Item> l = cloud.pull(0, 1);
                if (l.isEmpty()) msg = "云端是空的";
                else if (l.get(0).isFile()) {
                    Files.download(this, l.get(0), true, null);
                    msg = "⬇ 下载文件中：" + l.get(0).fileName();
                } else if (l.get(0).isImage()) {
                    Object[] r = cloud.blob(l.get(0).id);
                    String mime = (String) r[0];
                    java.io.File f = Img.shareFile(this, "img" + l.get(0).id + "." + Img.ext(mime), (byte[]) r[1]);
                    final Uri u = Img.uriOf(f);
                    cloud.setLastLocal("img:" + u);
                    runOnUiThread(() -> {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newUri(getContentResolver(), "飞贴图片", u));
                    });
                    msg = "🖼 图片放进剪贴板了（" + l.get(0).device + "）";
                } else {
                    final String c = l.get(0).content;
                    cloud.setLastLocal(c);
                    runOnUiThread(() -> {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("飞贴", c));
                    });
                    msg = "📋 收到了（" + l.get(0).device + "）：" + preview(c);
                }
            } catch (Exception e) {
                msg = "✗ 拿不到：" + e.getMessage();
            }
            final String m = msg;
            runOnUiThread(() -> { toast(m); finish(); });
        }).start();
    }

    private static String preview(String s) {
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() > 30 ? one.substring(0, 30) + "…" : one;
    }

    private void toast(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_SHORT).show();
    }
}
