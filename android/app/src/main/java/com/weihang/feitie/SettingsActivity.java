package com.weihang.feitie;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.View;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** 打开 app 看到的就是这页：配对、启用键盘、测试 */
public class SettingsActivity extends Activity {

    private Cloud cloud;
    private TextView state, kbState;
    private EditText pair, dev;
    private LinearLayout box;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        cloud = new Cloud(this);

        ScrollView sv = new ScrollView(this);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        box.setPadding(p, p, p, p * 2);
        sv.addView(box);
        setContentView(sv);

        TextView title = text("飞贴", 28);
        title.setPadding(0, 0, 0, dp(4));
        box.addView(title);
        box.addView(text("这边 copy，那边 paste。", 15));
        state = text("", 14);
        state.setPadding(0, dp(8), 0, 0);
        box.addView(state);

        // ① 配对
        box.addView(header("① 配对"));
        box.addView(text("去飞贴网页 → 设定 → 复制配对码，然后贴在这里。", 14));
        pair = new EditText(this);
        pair.setHint("FEITIE1:……");
        pair.setMinLines(2);
        box.addView(pair);
        LinearLayout r1 = hrow();
        r1.addView(button("从剪贴板贴", v -> pasteFromClip()));
        r1.addView(button("保存", v -> savePair()));
        box.addView(r1);

        box.addView(text("这台手机叫什么（列表上显示的名字）", 14));
        dev = new EditText(this);
        dev.setSingleLine(true);
        dev.setText(cloud.device());
        box.addView(dev);
        box.addView(button("保存名字", v -> {
            String d = dev.getText().toString().trim();
            if (!d.isEmpty()) { cloud.setDevice(d); say("名字改好了：" + d); }
        }));

        // ② 键盘
        box.addView(header("② 启用键盘"));
        kbState = text("", 14);
        box.addView(kbState);
        box.addView(button("打开键盘设定（把「飞贴键盘」打开）", v ->
                startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))));
        box.addView(button("切换成飞贴键盘", v -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showInputMethodPicker();
        }));

        // ③ 测试
        box.addView(header("③ 测试"));
        box.addView(button("测试连线", v -> test()));

        box.addView(header("怎么用"));
        box.addView(text(
                "• 键盘上面那条 = 云剪贴板，点一下直接打进去；长按 = 放进手机剪贴板。\n"
                + "• 飞贴键盘开着的时候，你在手机 copy 的东西会自动飞去电脑 / iPad。\n"
                + "• 别台设备 copy 的，也会自动放进手机剪贴板。\n"
                + "• 打中文：按 🌐 切回你原本的键盘（长按 🌐 或空白键可以选）。\n"
                + "• 不想切键盘：选字之后菜单里有「飞贴」；分享也有「飞贴」。\n"
                + "• 下拉快捷开关 → 编辑 → 把「飞贴·发送」「飞贴·接收」拉进去：一按就把剪贴板发出去 / 把最新的收进来。",
                14));
    }

    @Override protected void onResume() {
        super.onResume();
        refreshState();
    }

    private void refreshState() {
        state.setText(cloud.ready()
                ? "✓ 已配对 · " + cloud.url().replace("https://", "")
                : "✗ 还没配对");
        boolean enabled = false;
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            List<InputMethodInfo> list = imm.getEnabledInputMethodList();
            for (InputMethodInfo i : list) if (i.getPackageName().equals(getPackageName())) enabled = true;
        }
        String cur = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        boolean current = cur != null && cur.startsWith(getPackageName() + "/");
        kbState.setText(current ? "✓ 现在用的就是飞贴键盘"
                : enabled ? "✓ 已启用，但现在不是用它（按下面「切换」）"
                : "✗ 还没启用");
    }

    private void pasteFromClip() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) { say("剪贴板是空的"); return; }
        ClipData cd = cm.getPrimaryClip();
        if (cd == null || cd.getItemCount() == 0) { say("剪贴板是空的"); return; }
        CharSequence s = cd.getItemAt(0).coerceToText(this);
        pair.setText(s == null ? "" : s);
    }

    private void savePair() {
        try {
            String[] p = Cloud.parsePair(pair.getText().toString());
            cloud.savePair(p);
            pair.setText("");
            refreshState();
            test();
        } catch (Exception e) {
            say("✗ " + e.getMessage());
        }
    }

    private void test() {
        if (!cloud.ready()) { say("✗ 还没配对"); return; }
        say("测试中…");
        new Thread(() -> {
            String msg;
            try {
                List<Cloud.Item> l = cloud.pull(0, 1);
                msg = "✓ 连上了。" + (l.isEmpty() ? "云端还是空的。" : "最新一条来自「" + l.get(0).device + "」");
            } catch (Exception e) {
                msg = "✗ " + e.getMessage();
            }
            final String m = msg;
            runOnUiThread(() -> say(m));
        }).start();
    }

    private void say(String s) {
        state.setText(s);
    }

    // ---- 小工具 ----
    private TextView text(String s, float sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setLineSpacing(0, 1.25f);
        return t;
    }

    private TextView header(String s) {
        TextView t = text(s, 19);
        t.setPadding(0, dp(24), 0, dp(6));
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        return t;
    }

    private LinearLayout hrow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        return r;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
