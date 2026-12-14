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
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.widget.Button;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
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

        TextView title = text("飞键", 28);
        title.setPadding(0, 0, 0, dp(4));
        box.addView(title);
        box.addView(text("拼音输入法 + 飞贴云剪贴板：这边 copy，那边 paste。", 15));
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
        box.addView(button("打开键盘设定（把「飞键输入法」打开）", v ->
                startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))));
        box.addView(button("切换成飞键", v -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showInputMethodPicker();
        }));

        // ③ 测试
        box.addView(header("③ 测试"));
        box.addView(button("测试连线", v -> test()));

        // ④ 键盘外观 / 手感
        final android.content.SharedPreferences sp = cloud.prefs();
        box.addView(header("④ 键盘"));
        box.addView(text("中文键盘排列（也可以长按键盘上的「中」切换）", 14));
        RadioGroup rg = new RadioGroup(this);
        rg.setOrientation(RadioGroup.HORIZONTAL);
        final RadioButton r26 = new RadioButton(this); r26.setText("26 键  "); r26.setId(View.generateViewId());
        final RadioButton r9 = new RadioButton(this); r9.setText("9 键"); r9.setId(View.generateViewId());
        rg.addView(r26); rg.addView(r9);
        rg.check("9".equals(sp.getString("layout", "26")) ? r9.getId() : r26.getId());
        rg.setOnCheckedChangeListener((g, id) -> sp.edit().putString("layout", id == r9.getId() ? "9" : "26").apply());
        box.addView(rg);
        box.addView(slider("按键高度", sp, "keyH", 48, 36, 64, "dp"));
        box.addView(slider("字体大小", sp, "fontPct", 100, 80, 140, "%"));
        box.addView(slider("震动强度（0 = 关）", sp, "vib", 30, 0, 100, ""));
        box.addView(button("试一下震动", v -> {
            Vibrator vb = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            int st = sp.getInt("vib", 30);
            if (vb == null || st <= 0) { say("震动关了"); return; }
            if (vb.hasAmplitudeControl()) vb.vibrate(VibrationEffect.createOneShot(14, Math.max(1, st * 255 / 100)));
            else vb.vibrate(VibrationEffect.createOneShot(6 + st / 6, VibrationEffect.DEFAULT_AMPLITUDE));
        }));
        box.addView(text("9 键左边那栏的标点（用空格隔开，顺序就是排列顺序；留空 = 默认）", 14));
        final EditText tp = new EditText(this);
        tp.setSingleLine(true);
        tp.setHint("， 。 ？ ！ 、 ： ； ～ … “ ” （ ）");
        tp.setText(sp.getString("t9punct", ""));
        box.addView(tp);
        box.addView(button("保存 9 键标点", v -> { sp.edit().putString("t9punct", tp.getText().toString().trim()).apply(); say("✓ 存好了"); }));
        box.addView(text("改完之后，把键盘收起来再打开就会更新。", 13));

        // 截图
        box.addView(header("📸 截图自动飞"));
        box.addView(text("开了之后，手机一截图：① 自动放进手机剪贴板（长按输入框就能贴）② 飞去电脑（电脑直接 Ctrl+V）。\n"
                + "• 要飞键是你现在用的键盘才会动（键盘收起来也可以）。\n"
                + "• 问相片权限时要选「全部允许 / Allow all」，选「部分」的话它看不到新截图。\n"
                + "• Samsung：设定 → 应用程序 → 飞键 → 电池 → 选「不受限制」，不然会被省电关掉。", 14));
        shotState = text("", 13);
        box.addView(shotState);
        shotBox = new android.widget.CheckBox(this);
        shotBox.setText("手机截图自动飞去电脑");
        shotBox.setChecked(sp.getBoolean("autoShot", false) && canReadImages());
        shotBox.setOnCheckedChangeListener((b2, on) -> {
            if (on && !canReadImages()) { requestPermissions(new String[]{imagePerm()}, 7); return; }
            sp.edit().putBoolean("autoShot", on).apply();
            say(on ? "✓ 截图会自动飞（键盘收起再打开后生效）" : "截图不自动飞了");
        });
        box.addView(shotBox);
        box.addView(button("打开飞键的电池设定", v -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + getPackageName())));
            } catch (Exception e) { say("✗ " + e.getMessage()); }
        }));

        // ⑤ 快捷短语
        box.addView(header("⑤ 快捷短语"));
        box.addView(text("一行一个：代码=内容。打代码，内容就会出现在候选第一个（9 键也认得）。内容要换行就打 \\n。\n"
                + "例子：\ndz=No. 1, Jalan Bakri, 83000 Batu Pahat\nyx=weihang@example.com\nhi=你好！请问有什么可以帮到你？", 14));
        final EditText ph = new EditText(this);
        ph.setMinLines(4);
        ph.setGravity(android.view.Gravity.TOP);
        ph.setText(sp.getString("phrases", ""));
        box.addView(ph);
        box.addView(button("保存快捷短语", v -> {
            Dict.setPhrases(sp, ph.getText().toString());
            say("✓ 快捷短语存好了（" + Dict.phrases(sp).size() + " 个）");
        }));

        // ⑥ 词库云同步
        box.addView(header("⑥ 词库云同步"));
        box.addView(text("你常选的字、自己造的词、学到的英文词、快捷短语、常用 emoji 存到云端。换手机 / 重装也不用重新训练。"
                + "键盘每 30 分钟会自己同步一次，这里可以马上同步。", 14));
        box.addView(button("马上同步", v -> {
            say("同步中…（第一次要载词库，等几秒）");
            new Thread(() -> {
                String m;
                try { m = Dict.sync(this); } catch (Exception e) { m = "✗ " + e.getMessage(); }
                final String mm = m;
                runOnUiThread(() -> { say(mm); ph.setText(sp.getString("phrases", "")); });
            }).start();
        }));

        // ⑦ GIF
        box.addView(header("⑦ GIF（可以不弄）"));
        box.addView(text("GIF 用 GIPHY，要一个免费的 API key：\n"
                + "1. 电脑开 developers.giphy.com → 登入/注册\n"
                + "2. Create an App → 选 API（不是 SDK）→ 随便取名\n"
                + "3. 把那串 API Key 复制，贴在下面", 14));
        final EditText gk = new EditText(this);
        gk.setSingleLine(true);
        gk.setHint("GIPHY API key");
        gk.setText(cloud.giphyKey());
        box.addView(gk);
        LinearLayout r2 = hrow();
        r2.addView(button("从剪贴板贴", v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                if (t != null) gk.setText(t.toString().trim());
            }
        }));
        r2.addView(button("保存 key", v -> { cloud.setGiphyKey(gk.getText().toString()); say("✓ GIPHY key 存好了"); }));
        box.addView(r2);

        // ⑧ 翻译
        box.addView(header("⑧ 翻译"));
        box.addView(text("键盘上的「译」用 MyMemory 免费翻译，不用注册，有 18 种语言（最近用过的排前面）。不填 email 一天 5,000 字；填了你的 email 一天 50,000 字（不会寄东西给你）。", 14));
        final EditText te = new EditText(this);
        te.setSingleLine(true);
        te.setHint("你的 email（可以不填）");
        te.setText(sp.getString("trEmail", ""));
        box.addView(te);
        box.addView(button("保存 email", v -> { sp.edit().putString("trEmail", te.getText().toString().trim()).apply(); say("✓ 存好了"); }));

        box.addView(header("怎么用"));
        box.addView(text(
                "• 打中文：直接打拼音。全拼 nihao、简拼 nh、混着打 zhongg 都可以；空白键 = 第一个，⏎ = 直接打字母，▾ 看更多。\n"
                + "• 越常选的字/词越靠前；分几次选出来的词（例如先选「飞」再选「贴」）会自己记住。\n"
                + "• 「中/英」键切换中英文。中文模式的标点是全角（，。？！）。\n"
                + "• 😊 = emoji（🕘 是你最常用的），里面再按 GIF。\n"
                + "• 每个键往下滑 = 键角落那个数字 / 标点。空白键左右滑 = 移光标。\n"
                + "• 键盘上面那排：📋 云剪贴板（有新东西会亮）、译、📝 快捷短语、😊、GIF、🌐、⚙。\n"
                + "• 拼音选了几个词之后按删除 = 取消最后一个选词；9 键「重输」= 全部不要。\n"
                + "• 打一长串拼音，第一个候选就是整句。\n"
                + "• 中英混输：中文模式直接打英文单词（meeting、okay、deadline…），英文会出现在候选里。没有的词按 ⏎ 打出来一次，以后就会记得。\n"
                + "• 📝 = 快捷短语列表。「译」= 把输入框（或选起来的字）翻成英文、马来文、日文、韩文、泰文等 18 种语言，可以直接替换。\n"
                + "• 打字时候选里会跳 emoji（例如 haha → 😂），点了就换成 emoji。\n"
                + "• 不在打字时，键盘上面那条 = 云剪贴板，点一下打进去；长按 = 放进手机剪贴板。\n"
                + "• 🖼 图片：点一下 = 贴进 app（不收的话放进剪贴板）；长按 = 存相册 Pictures/飞贴。\n"
                + "• 发图片去电脑：飞键开着时 copy 图片会自动飞；或者在相册按分享 → 飞贴。\n"
                + "• 飞键开着的时候，手机 copy 的会自动飞去电脑 / iPad；别台设备 copy 的也会自动进手机剪贴板。\n"
                + "• 不想切键盘：选字之后菜单里有「飞贴」；分享也有「飞贴」。\n"
                + "• 下拉快捷开关 → 编辑 → 把「飞贴·发送」「飞贴·接收」拉进去：一按就把剪贴板发出去 / 把最新的收进来。",
                14));
    }

    @Override protected void onResume() {
        super.onResume();
        refreshState();
    }

    private void refreshState() {
        if (shotState != null) {
            android.content.SharedPreferences sp = cloud.prefs();
            String perm = canReadImages() ? "相片权限 ✓" : (android.os.Build.VERSION.SDK_INT >= 34
                    && checkSelfPermission("android.permission.READ_MEDIA_VISUAL_USER_SELECTED") == android.content.pm.PackageManager.PERMISSION_GRANTED
                    ? "相片权限只给了「部分」✗ → 要改成「全部允许」" : "相片权限 ✗");
            shotState.setText("状态：" + perm + " · " + (sp.getBoolean("autoShot", false) ? "已开" : "没开")
                    + "\n最近一次：" + sp.getString("shotLog", "（还没有）"));
        }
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
        kbState.setText(current ? "✓ 现在用的就是飞键"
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

    private android.widget.CheckBox shotBox;
    private TextView shotState;

    private static String imagePerm() {
        return android.os.Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_IMAGES" : "android.permission.READ_EXTERNAL_STORAGE";
    }

    private boolean canReadImages() {
        return checkSelfPermission(imagePerm()) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code != 7) return;
        boolean ok = res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        cloud.prefs().edit().putBoolean("autoShot", ok).apply();
        if (shotBox != null) shotBox.setChecked(ok);
        say(ok ? "✓ 截图会自动飞（键盘收起再打开后生效）" : "✗ 没允许读取相片，截图飞不了");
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

    private LinearLayout slider(final String name, final android.content.SharedPreferences sp, final String key,
                                int def, final int min, int max, final String unit) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        final TextView t = text(name + "：" + sp.getInt(key, def) + unit, 14);
        t.setPadding(0, dp(10), 0, 0);
        l.addView(t);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(sp.getInt(key, def) - min);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) {
                sp.edit().putInt(key, p + min).apply();
                t.setText(name + "：" + (p + min) + unit);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        l.addView(sb);
        return l;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
