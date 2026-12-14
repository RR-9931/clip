package com.weihang.feitie;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 飞贴键盘：上面一条是云剪贴板，下面是英文键盘。🌐 切回原本的中文键盘。
 * 键盘开着的时候：手机 copy 的自动上传；别台设备 copy 的出现在上面那条，也会放进手机剪贴板。
 */
public class FeitieIME extends InputMethodService {

    private static final long POLL_MS = 2500;
    private static final int SHOW_N = 15;

    private Cloud cloud;
    private ClipboardManager cm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newSingleThreadExecutor();

    private final List<Cloud.Item> items = new ArrayList<>();
    private boolean busy = false, visible = false;
    private long freshId = 0;

    // 画面
    private LinearLayout root, keysBox, chipRow;
    private TextView status;
    private boolean dark;
    private int cBg, cKey, cFunc, cText, cText2, cAcc, cOnAcc;

    // 键盘状态
    private int shift = 0;        // 0 小写，1 大写一次，2 锁定大写
    private long lastShiftTap = 0;
    private int layer = 0;        // 0 字母，1 数字符号，2 更多符号

    private final ClipboardManager.OnPrimaryClipChangedListener clipListener = this::onLocalClipChanged;

    private final Runnable poller = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            pull(false);
            main.postDelayed(this, POLL_MS);
        }
    };

    private final Runnable repeatDel = new Runnable() {
        @Override public void run() {
            doDelete();
            main.postDelayed(this, 55);
        }
    };

    // ---------------- 生命周期 ----------------

    @Override public void onCreate() {
        super.onCreate();
        cloud = new Cloud(this);
        cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.addPrimaryClipChangedListener(clipListener);
    }

    @Override public void onDestroy() {
        if (cm != null) cm.removePrimaryClipChangedListener(clipListener);
        main.removeCallbacksAndMessages(null);
        exec.shutdownNow();
        super.onDestroy();
    }

    @Override public boolean onEvaluateFullscreenMode() { return false; }

    @Override public View onCreateInputView() {
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            cBg = 0xFF15181D; cKey = 0xFF2C313A; cFunc = 0xFF3B424D; cText = 0xFFEEF1F5;
            cText2 = 0xFFB4BCC8; cAcc = 0xFF6AA8FF; cOnAcc = 0xFF0B1424;
        } else {
            cBg = 0xFFE6EAF0; cKey = 0xFFFFFFFF; cFunc = 0xFFCCD4DF; cText = 0xFF161A22;
            cText2 = 0xFF4A5260; cAcc = 0xFF2F7DE1; cOnAcc = 0xFFFFFFFF;
        }

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(cBg);
        root.setPadding(dp(4), dp(4), dp(4), dp(6));

        // 第一行：状态 + 刷新 + 设定
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        status = new TextView(this);
        status.setTextColor(cText2);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setPadding(dp(8), 0, dp(4), 0);
        head.addView(status, new LinearLayout.LayoutParams(0, dp(26), 1f));
        status.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(smallBtn("⟳", v -> pull(true)));
        head.addView(smallBtn("⚙", v -> openSettings()));
        root.addView(head);

        // 第二行：云剪贴板
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setPadding(dp(2), 0, dp(2), 0);
        hs.addView(chipRow);
        root.addView(hs, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)));

        // 键盘
        keysBox = new LinearLayout(this);
        keysBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(keysBox);
        buildKeys();
        renderChips();
        return root;
    }

    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        layer = 0;
        int cls = info.inputType & android.text.InputType.TYPE_MASK_CLASS;
        if (cls == android.text.InputType.TYPE_CLASS_NUMBER || cls == android.text.InputType.TYPE_CLASS_PHONE) layer = 1;
        shift = 0;
        if (keysBox != null) buildKeys();
        visible = true;
        onLocalClipChanged();          // 键盘没开时 copy 的，现在补传
        main.removeCallbacks(poller);
        pull(true);
        main.postDelayed(poller, POLL_MS);
    }

    @Override public void onFinishInputView(boolean finishingInput) {
        super.onFinishInputView(finishingInput);
        visible = false;
        main.removeCallbacks(poller);
        main.removeCallbacks(repeatDel);
    }

    // ---------------- 同步 ----------------

    private String readLocalClip() {
        try {
            if (cm == null) return null;
            ClipData cd = cm.getPrimaryClip();
            if (cd == null || cd.getItemCount() == 0) return null;
            CharSequence s = cd.getItemAt(0).coerceToText(this);
            return s == null ? null : s.toString();
        } catch (Exception e) {
            return null;  // 系统不给读（不是当前键盘）
        }
    }

    private void onLocalClipChanged() {
        if (!cloud.ready()) return;
        final String t = readLocalClip();
        if (t == null || t.trim().isEmpty() || t.length() > Cloud.MAX_LEN) return;
        if (cloud.sameAsLastLocal(t)) return;
        cloud.setLastLocal(t);
        setStatus("↑ 上传中…", false);
        exec.execute(() -> {
            String err = null;
            try { cloud.push(t); } catch (Exception e) { err = e.getMessage(); }
            final String er = err;
            main.post(() -> {
                if (er != null) setStatus("✗ 上传失败：" + er, true);
                else { setStatus("↑ 已飞出去", false); pull(false); }
            });
        });
    }

    private void pull(final boolean full) {
        if (!cloud.ready()) { renderChips(); setStatus("还没配对，按 ⚙ 去设定", true); return; }
        if (busy) return;
        busy = true;
        final long since = (full || items.isEmpty()) ? 0 : items.get(0).id;
        exec.execute(() -> {
            List<Cloud.Item> got = null;
            String err = null;
            try { got = cloud.pull(since, SHOW_N); } catch (Exception e) { err = e.getMessage(); }
            final List<Cloud.Item> g = got;
            final String er = err;
            main.post(() -> { busy = false; onPulled(since, g, er); });
        });
    }

    private void onPulled(long since, List<Cloud.Item> got, String err) {
        if (err != null) { setStatus("✗ " + err, true); return; }
        if (since == 0) items.clear();
        items.addAll(0, got);
        while (items.size() > SHOW_N) items.remove(items.size() - 1);

        long prev = cloud.lastId();
        long top = items.isEmpty() ? 0 : items.get(0).id;
        if (top > prev) {
            Cloud.Item newest = items.get(0);
            // 最新那条是别台设备的 → 放进手机剪贴板（第一次用不算）
            if (prev > 0 && !cloud.device().equals(newest.device)) {
                freshId = newest.id;
                putLocalClip(newest.content);
            }
            cloud.setLastId(top);
        }
        setStatus("● 已同步 · " + cloud.device(), false);
        if (since == 0 || !got.isEmpty()) renderChips();
    }

    private void putLocalClip(String text) {
        if (cm == null || text == null) return;
        cloud.setLastLocal(text);  // 先记下来，监听器就不会再传回去
        try { cm.setPrimaryClip(ClipData.newPlainText("飞贴", text)); } catch (Exception ignored) { }
    }

    private void setStatus(String s, boolean bad) {
        if (status == null) return;
        status.setText(s);
        status.setTextColor(bad ? (dark ? 0xFFFF8A80 : 0xFFB3261E) : cText2);
    }

    // ---------------- 云剪贴板那一条 ----------------

    private void renderChips() {
        if (chipRow == null) return;
        chipRow.removeAllViews();
        if (!cloud.ready()) {
            chipRow.addView(chip("还没配对 → 点我去设定", true, v -> openSettings(), null));
            return;
        }
        if (items.isEmpty()) {
            chipRow.addView(chip("还是空的，去别台设备 copy 点东西", false, null, null));
            return;
        }
        for (final Cloud.Item it : items) {
            String one = it.content.replaceAll("\\s+", " ").trim();
            if (one.length() > 22) one = one.substring(0, 22) + "…";
            String icon = cloud.device().equals(it.device) ? "" : devIcon(it.device) + " ";
            chipRow.addView(chip(icon + one, it.id == freshId,
                    v -> {
                        InputConnection ic = getCurrentInputConnection();
                        if (ic != null) ic.commitText(it.content, 1);
                        if (it.id == freshId) { freshId = 0; renderChips(); }
                    },
                    v -> {
                        putLocalClip(it.content);
                        Toast.makeText(this, "放进手机剪贴板了", Toast.LENGTH_SHORT).show();
                        return true;
                    }));
        }
    }

    private static String devIcon(String d) {
        String s = d == null ? "" : d.toLowerCase();
        if (s.contains("手机") || s.contains("phone") || s.contains("android")) return "📱";
        if (s.contains("ipad") || s.contains("平板")) return "📟";
        return "💻";
    }

    private TextView chip(String text, boolean hot, View.OnClickListener click, View.OnLongClickListener longClick) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setSingleLine(true);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTextColor(hot ? cOnAcc : cText);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(12), 0, dp(12), 0);
        t.setBackground(ripple(hot ? cAcc : cKey, dp(16)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(36));
        lp.setMargins(dp(3), dp(4), dp(3), dp(4));
        t.setLayoutParams(lp);
        if (click != null) t.setOnClickListener(v -> { tap(v); click.onClick(v); });
        if (longClick != null) t.setOnLongClickListener(longClick);
        return t;
    }

    private TextView smallBtn(String label, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(cText2);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        t.setGravity(Gravity.CENTER);
        t.setBackground(ripple(0x00000000, dp(13)));
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(26)));
        t.setOnClickListener(l);
        return t;
    }

    private void openSettings() {
        Intent i = new Intent(this, SettingsActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }

    // ---------------- 键盘 ----------------

    private static final String[][] LETTERS = {
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l"},
            {"z", "x", "c", "v", "b", "n", "m"}};
    private static final String[][] SYM1 = {
            {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"},
            {"@", "#", "$", "%", "&", "-", "+", "(", ")"},
            {"*", "\"", "'", ":", ";", "!", "?"}};
    private static final String[][] SYM2 = {
            {"~", "`", "|", "^", "_", "=", "\\", "/", "<", ">"},
            {"[", "]", "{", "}", "€", "£", "¥", "°", "•"},
            {"…", "×", "÷", "✓", "¿", "¡", "RM"}};

    private void buildKeys() {
        keysBox.removeAllViews();
        String[][] L = layer == 0 ? LETTERS : layer == 1 ? SYM1 : SYM2;

        keysBox.addView(charRow(L[0], 0));
        keysBox.addView(charRow(L[1], layer == 0 ? 0.5f : 0));

        LinearLayout r3 = row();
        if (layer == 0) {
            String lbl = shift == 2 ? "⇪" : "⇧";
            TextView sh = key(lbl, 1.5f, true);
            if (shift > 0) sh.setBackground(ripple(cAcc, dp(7)));
            if (shift > 0) sh.setTextColor(cOnAcc);
            sh.setOnClickListener(v -> { tap(v); onShift(); });
            r3.addView(sh);
        } else {
            TextView sw = key(layer == 1 ? "=\\<" : "?123", 1.5f, true);
            sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            sw.setOnClickListener(v -> { tap(v); layer = layer == 1 ? 2 : 1; buildKeys(); });
            r3.addView(sw);
        }
        for (String s : L[2]) r3.addView(charKey(s, 1f));
        TextView del = key("⌫", 1.5f, true);
        del.setOnTouchListener((v, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true); tap(v); doDelete();
                    main.postDelayed(repeatDel, 400);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    main.removeCallbacks(repeatDel);
                    return true;
            }
            return false;
        });
        r3.addView(del);
        keysBox.addView(r3);

        LinearLayout r4 = row();
        TextView mode = key(layer == 0 ? "?123" : "ABC", 1.5f, true);
        mode.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        mode.setOnClickListener(v -> { tap(v); layer = layer == 0 ? 1 : 0; buildKeys(); });
        r4.addView(mode);

        TextView globe = key("🌐", 1.1f, true);
        globe.setOnClickListener(v -> { tap(v); switchToNextInputMethod(false); });
        globe.setOnLongClickListener(v -> { pickInputMethod(); return true; });
        r4.addView(globe);

        r4.addView(charKey(",", 1f));
        TextView space = key("飞贴", 4.2f, false);
        space.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        space.setTextColor(cText2);
        space.setOnClickListener(v -> { tap(v); commit(" "); });
        space.setOnLongClickListener(v -> { pickInputMethod(); return true; });
        r4.addView(space);
        r4.addView(charKey(".", 1f));

        TextView enter = key("⏎", 1.6f, true);
        enter.setBackground(ripple(cAcc, dp(7)));
        enter.setTextColor(cOnAcc);
        enter.setOnClickListener(v -> { tap(v); onEnter(); });
        r4.addView(enter);
        keysBox.addView(r4);
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER);
        return r;
    }

    private LinearLayout charRow(String[] keys, float sidePad) {
        LinearLayout r = row();
        if (sidePad > 0) r.addView(spacer(sidePad));
        for (String s : keys) r.addView(charKey(s, 1f));
        if (sidePad > 0) r.addView(spacer(sidePad));
        return r;
    }

    private View spacer(float w) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, dp(46), w));
        return v;
    }

    private TextView charKey(final String s, float w) {
        final boolean up = layer == 0 && shift > 0;
        TextView t = key(up ? s.toUpperCase() : s, w, false);
        t.setOnClickListener(v -> {
            tap(v);
            commit(up ? s.toUpperCase() : s);
            if (shift == 1) { shift = 0; buildKeys(); }
        });
        return t;
    }

    private TextView key(String label, float w, boolean func) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(cText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, label.length() > 1 && !label.equals("RM") ? 17 : 21);
        if (!func) t.setTypeface(Typeface.DEFAULT);
        t.setBackground(ripple(func ? cFunc : cKey, dp(7)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(46), w);
        lp.setMargins(dp(3), dp(4), dp(3), dp(4));
        t.setLayoutParams(lp);
        t.setSoundEffectsEnabled(false);
        return t;
    }

    private RippleDrawable ripple(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(radius);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        mask.setCornerRadius(radius);
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x33FFFFFF : 0x22000000), bg, mask);
    }

    private void onShift() {
        long now = System.currentTimeMillis();
        if (shift == 0) shift = 1;
        else if (shift == 1 && now - lastShiftTap < 350) shift = 2;   // 双击 = 锁定大写
        else shift = 0;
        lastShiftTap = now;
        buildKeys();
    }

    private void commit(String s) {
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) ic.commitText(s, 1);
    }

    private void doDelete() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        CharSequence sel = ic.getSelectedText(0);
        if (sel != null && sel.length() > 0) ic.commitText("", 1);
        else sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL);
    }

    private void onEnter() {
        EditorInfo ei = getCurrentInputEditorInfo();
        boolean noAction = ei == null
                || (ei.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
                || (ei.inputType & android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        if (noAction || !sendDefaultEditorAction(true)) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
    }

    private void pickInputMethod() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showInputMethodPicker();
    }

    private void tap(View v) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
