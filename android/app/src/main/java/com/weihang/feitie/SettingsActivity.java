package com.weihang.feitie;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 飞键 app：底部三个分页
 *  - 剪贴板：云剪贴板（以前的飞贴网页，现在合在这里）
 *  - 试打：试键盘
 *  - 设定：一张张卡片，按进去是细节（跟「别拖了」同一种样子）
 */
public class SettingsActivity extends Activity {

    private static final int REQ_BG = 21, REQ_SEND_IMG = 22, REQ_SEND_FILE = 23, REQ_PERM_IMG = 7;

    private Cloud cloud;
    private SharedPreferences sp;
    private final Handler main = new Handler(Looper.getMainLooper());

    // 颜色（跟手机深浅色）
    private boolean dark;
    private int cBg, cCard, cInk, cInk2, cLine, cAcc, cOnAcc, cBad, cOk;

    private FrameLayout content;
    private LinearLayout nav;
    private int tab = 2;
    private final ArrayList<Supplier<View>> stack = new ArrayList<>();   // 设定的子页面
    private Supplier<View> current;
    private Runnable onImgPicked;

    // 剪贴板分页
    private final List<Cloud.Item> clipItems = new ArrayList<>();
    private LinearLayout clipList;
    private TextView clipState;
    private boolean resumed = false;
    private final Runnable clipPoll = new Runnable() {
        @Override public void run() {
            if (!resumed || tab != 0) return;
            loadClips();
            main.postDelayed(this, 3000);
        }
    };

    // =================================================================
    // 生命周期
    // =================================================================

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().hide();
        cloud = new Cloud(this);
        sp = cloud.prefs();
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            cBg = 0xFF0F1216; cCard = 0xFF1A1E25; cInk = 0xFFEEF1F5; cInk2 = 0xFFB4BCC8; cLine = 0xFF2A303A;
            cAcc = 0xFF6AA8FF; cOnAcc = 0xFF0B1424; cBad = 0xFFFF8A80; cOk = 0xFF6FD89E;
        } else {
            cBg = 0xFFF3F5F9; cCard = 0xFFFFFFFF; cInk = 0xFF161A22; cInk2 = 0xFF4A5260; cLine = 0xFFE1E6EE;
            cAcc = 0xFF2F7DE1; cOnAcc = 0xFFFFFFFF; cBad = 0xFFB3261E; cOk = 0xFF1E7B4A;
        }
        Window w = getWindow();
        w.setStatusBarColor(cBg);
        w.setNavigationBarColor(cCard);
        if (!dark) w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        LinearLayout rootL = new LinearLayout(this);
        rootL.setOrientation(LinearLayout.VERTICAL);
        rootL.setBackgroundColor(cBg);
        content = new FrameLayout(this);
        rootL.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));
        nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(cCard);
        nav.setPadding(dp(8), dp(6), dp(8), dp(8));
        rootL.addView(nav, new LinearLayout.LayoutParams(-1, dp(68)));
        setContentView(rootL);

        // 还没配对 → 设定；平常 → 上次停在哪一页
        tab = !cloud.ready() ? 2 : getIntent().getIntExtra("tab", sp.getInt("lastTab", 2));
        showTab(tab);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.hasExtra("tab")) showTab(i.getIntExtra("tab", 2));
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (tab == 0) { main.removeCallbacks(clipPoll); main.post(clipPoll); }
        else if (current != null && stack.isEmpty() && tab == 2) setPage(current, false);   // 回来时刷新状态
    }

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        main.removeCallbacks(clipPoll);
    }

    @Override public void onBackPressed() {
        if (!stack.isEmpty()) {
            Supplier<View> prev = stack.remove(stack.size() - 1);
            setPage(prev, true);
            return;
        }
        super.onBackPressed();
    }

    // =================================================================
    // 分页 / 子页面
    // =================================================================

    private void showTab(int t) {
        tab = t;
        sp.edit().putInt("lastTab", t).apply();
        stack.clear();
        main.removeCallbacks(clipPoll);
        clipList = null;
        if (t == 0) setPage(this::clipPage, false);
        else if (t == 1) setPage(this::tryPage, false);
        else setPage(this::settingsHome, false);
        renderNav();
        if (t == 0 && resumed) main.post(clipPoll);
    }

    private void push(Supplier<View> page) {
        stack.add(current);
        setPage(page, false);
        View v = content.getChildAt(0);
        v.setTranslationX(dp(60));
        v.setAlpha(0f);
        v.animate().translationX(0).alpha(1f).setDuration(200).start();
    }

    private void setPage(Supplier<View> page, boolean back) {
        current = page;
        content.removeAllViews();
        View v = page.get();
        content.addView(v, new FrameLayout.LayoutParams(-1, -1));
        if (back) {
            v.setTranslationX(-dp(40));
            v.setAlpha(0f);
            v.animate().translationX(0).alpha(1f).setDuration(180).start();
        }
    }

    private void renderNav() {
        nav.removeAllViews();
        int[] icons = {R.drawable.ic_clip, R.drawable.ic_keyboard, R.drawable.ic_settings};
        String[] names = {"剪贴板", "试打", "设定"};
        for (int i = 0; i < 3; i++) {
            final int k = i;
            LinearLayout b = new LinearLayout(this);
            b.setOrientation(LinearLayout.VERTICAL);
            b.setGravity(Gravity.CENTER);
            boolean on = i == tab;
            FrameLayout pill = new FrameLayout(this);
            pill.setBackground(round(on ? KbTheme.alpha(cAcc, 20) : 0x00000000, dp(16)));
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(icon(icons[i], on ? cAcc : cInk2));
            pill.addView(iv, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
            b.addView(pill, new LinearLayout.LayoutParams(dp(60), dp(32)));
            TextView t = text(names[i], 12, on ? cAcc : cInk2);
            t.setGravity(Gravity.CENTER);
            if (on) t.setTypeface(Typeface.DEFAULT_BOLD);
            b.addView(t);
            b.setOnClickListener(v -> { if (tab != k || !stack.isEmpty()) showTab(k); });
            nav.addView(b, new LinearLayout.LayoutParams(0, -1, 1f));
        }
    }

    /** 一页：大标题（子页面有返回）+ 可以滚的内容 */
    private LinearLayout page(String title, boolean sub, LinearLayout[] bodyOut) {
        LinearLayout pg = new LinearLayout(this);
        pg.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(sub ? 6 : 20), dp(14), dp(16), dp(10));
        if (sub) {
            FrameLayout back = new FrameLayout(this);
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(icon(R.drawable.ic_back, cInk));
            back.addView(iv, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
            back.setBackground(ripple(0x00000000, dp(22)));
            back.setOnClickListener(v -> onBackPressed());
            bar.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        }
        TextView t = text(title, sub ? 20 : 28, cInk);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        if (!sub) { t.setGravity(Gravity.CENTER); t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f)); }
        bar.addView(t);
        pg.addView(bar);
        ScrollView sv = new ScrollView(this);
        sv.setClipToPadding(false);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(4), dp(16), dp(28));
        sv.addView(body);
        pg.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        bodyOut[0] = body;
        return pg;
    }

    // =================================================================
    // 设定首页
    // =================================================================

    private View settingsHome() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("设定", false, o);
        LinearLayout body = o[0];

        // 配对卡（像「别拖了」的登入卡）
        LinearLayout pc = card();
        LinearLayout r = hrow();
        r.setPadding(dp(18), dp(18), dp(14), dp(18));
        TextView av = text(cloud.ready() ? "飞" : "?", 26, 0xFFFFFFFF);
        av.setTypeface(Typeface.DEFAULT_BOLD);
        av.setGravity(Gravity.CENTER);
        GradientDrawable avb = new GradientDrawable();
        avb.setShape(GradientDrawable.OVAL);
        avb.setColor(cloud.ready() ? 0xFF2F7DE1 : 0xFF6E8FBF);
        av.setBackground(avb);
        r.addView(av, new LinearLayout.LayoutParams(dp(60), dp(60)));
        LinearLayout tx = vcol();
        tx.setPadding(dp(16), 0, 0, 0);
        tx.addView(text(cloud.ready() ? "已配对 · " + cloud.device() : "还没配对", 19, cInk));
        final TextView t2 = text(cloud.ready() ? "⟳ 连接中…" : "按这里贴配对码", 14, cInk2);
        tx.addView(t2);
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        r.addView(chevron());
        pc.addView(r);
        pc.setOnClickListener(v -> push(this::pairPage));
        pc.setBackground(ripple(cCard, dp(22)));
        body.addView(pc);
        if (cloud.ready()) {
            new Thread(() -> {
                String m;
                boolean ok;
                try { cloud.pull(0, 1); m = "✓ 已同步"; ok = true; } catch (Exception e) { m = "✗ " + e.getMessage(); ok = false; }
                final String mm = m;
                final boolean okk = ok;
                main.post(() -> { t2.setText(mm); t2.setTextColor(okk ? cOk : cBad); });
            }).start();
        }

        body.addView(section("键盘"));
        LinearLayout c1 = card();
        c1.addView(row("⌨️", 0xFF3B6FD8, "启用与切换", kbState(), v -> push(this::enablePage)));
        c1.addView(divider());
        c1.addView(row("🔢", 0xFF8A5CF6, "排列", ("9".equals(sp.getString("layout", "26")) ? "9 键" : "26 键")
                + (sp.getBoolean("numRow", false) ? " · 数字行" : ""), v -> push(this::layoutPage)));
        c1.addView(divider());
        c1.addView(row("🎨", 0xFF1F9E8F, "外观与手感", themeName() + (KbTheme.hasBg(this, sp) ? " · 背景图" : "")
                + " · 按键 " + sp.getInt("keyH", 48) + "dp", v -> push(this::lookPage)));
        c1.addView(divider());
        c1.addView(row("🧭", 0xFF0F766E, "导航条", FeitieIME.navItems(sp).size() + " 个按钮 · 高度 " + sp.getInt("navH", 38) + "dp", v -> push(this::navPage)));
        body.addView(c1);

        body.addView(section("输入"));
        LinearLayout c2 = card();
        c2.addView(row("✍️", 0xFF9333EA, "打字选项", (sp.getBoolean("trad", false) ? "繁体输出" : "简体输出")
                + (sp.getBoolean("autoCap", true) ? " · 英文自动大写" : ""), v -> push(this::typingPage)));
        c2.addView(divider());
        c2.addView(row("📝", 0xFFE08A1E, "快捷短语", Dict.phrases(sp).size() + " 个", v -> push(this::phrasePage)));
        c2.addView(divider());
        long at = sp.getLong("syncAt", 0);
        c2.addView(row("☁️", 0xFF2F7DE1, "词库云同步", at == 0 ? "还没同步" : "上次 " + new java.text.SimpleDateFormat("M/d HH:mm").format(new java.util.Date(at)),
                v -> push(this::syncPage)));
        c2.addView(divider());
        c2.addView(row("🌐", 0xFF16A34A, "翻译", "MyMemory · " + (sp.getString("trEmail", "").contains("@") ? "每天 5 万字" : "每天 5,000 字"),
                v -> push(this::transPage)));
        body.addView(c2);

        body.addView(section("剪贴板与图片"));
        LinearLayout c3 = card();
        c3.addView(row("📸", 0xFFD9467A, "截图自动飞", (sp.getBoolean("autoShot", false) && canReadImages() ? "开着" : "没开")
                + " · " + sp.getString("shotLog", "还没有截图"), v -> push(this::shotPage)));
        c3.addView(divider());
        c3.addView(row("🔒", 0xFF475569, "隐私与保留", (sp.getBoolean("noSecret", true) ? "不传验证码 / 密码" : "什么都传")
                + " · " + keepName(sp.getInt("keepDays", 0)), v -> push(this::privacyPage)));
        c3.addView(divider());
        c3.addView(row("💰", 0xFF1F9D6B, "飞键记账", !sp.getBoolean("moneyOn", true) ? "没开" : sp.getString("mbAccs", "[]").length() > 4 ? "开着，连到钱簿了" : "还没连到钱簿", v -> push(this::moneyPage)));
        c3.addView(divider());
        c3.addView(row("🎞️", 0xFF6B7280, "GIF", cloud.giphyKey().isEmpty() ? "还没设定 key" : "已设定 ✓", v -> push(this::gifPage)));
        body.addView(c3);

        body.addView(section("其他"));
        LinearLayout c4 = card();
        c4.addView(row("📖", 0xFF0EA5E9, "使用说明", "手势、9 键、中英混输…", v -> push(this::helpPage)));
        c4.addView(divider());
        c4.addView(row("ℹ️", 0xFF64748B, "关于", "版本 " + version(), v -> push(this::aboutPage)));
        body.addView(c4);
        return pg;
    }

    private String kbState() {
        boolean enabled = false;
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) for (InputMethodInfo i : imm.getEnabledInputMethodList()) if (i.getPackageName().equals(getPackageName())) enabled = true;
        String cur = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        if (cur != null && cur.startsWith(getPackageName() + "/")) return "✓ 正在使用飞键";
        return enabled ? "已启用，但现在不是用它" : "还没启用";
    }

    private String themeName() {
        String id = sp.getString("theme", "auto");
        for (String[] t : KbTheme.LIST) if (t[0].equals(id)) return t[1];
        return "跟手机";
    }

    private String version() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    // =================================================================
    // 子页面
    // =================================================================

    private View pairPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("配对", true, o);
        LinearLayout body = o[0];
        LinearLayout c = card();
        pad(c);
        c.addView(text("去飞贴网页（电脑 / iPad）→ 设定 → 复制配对码，贴在这里。手机、电脑、iPad 用同一个配对码就会同步。", 14, cInk2));
        final EditText pair = input("FEITIE1:……", false);
        c.addView(pair);
        final TextView msg = text(cloud.ready() ? "✓ 已配对 · " + cloud.url().replace("https://", "") : "还没配对", 14, cInk2);
        LinearLayout br = hrow();
        br.addView(button("从剪贴板贴", false, v -> { CharSequence t = readClip(); if (t != null) pair.setText(t); }));
        br.addView(button("保存", true, v -> {
            try {
                cloud.savePair(Cloud.parsePair(pair.getText().toString()));
                pair.setText("");
                test(msg);
            } catch (Exception e) { msg.setText("✗ " + e.getMessage()); msg.setTextColor(cBad); }
        }));
        c.addView(br);
        c.addView(msg);
        body.addView(c);

        body.addView(section("这台手机的名字"));
        LinearLayout c2 = card();
        pad(c2);
        c2.addView(text("剪贴板上会显示「从哪里来的」。", 14, cInk2));
        final EditText dev = input("", true);
        dev.setText(cloud.device());
        c2.addView(dev);
        c2.addView(button("保存名字", true, v -> {
            String d = dev.getText().toString().trim();
            if (!d.isEmpty()) { cloud.setDevice(d); toast("名字改好了"); }
        }));
        body.addView(c2);

        LinearLayout c3 = card();
        pad(c3);
        final TextView tm = text("", 14, cInk2);
        c3.addView(button("测试连线", false, v -> test(tm)));
        c3.addView(tm);
        body.addView(c3);
        return pg;
    }

    private void test(final TextView out) {
        if (!cloud.ready()) { out.setText("✗ 还没配对"); out.setTextColor(cBad); return; }
        out.setText("测试中…");
        out.setTextColor(cInk2);
        new Thread(() -> {
            String m;
            boolean ok;
            try {
                List<Cloud.Item> l = cloud.pull(0, 1);
                m = "✓ 连上了。" + (l.isEmpty() ? "云端还是空的。" : "最新一条来自「" + l.get(0).device + "」");
                ok = true;
            } catch (Exception e) { m = "✗ " + e.getMessage(); ok = false; }
            final String mm = m;
            final boolean okk = ok;
            main.post(() -> { out.setText(mm); out.setTextColor(okk ? cOk : cBad); });
        }).start();
    }

    private View enablePage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("启用与切换", true, o);
        LinearLayout body = o[0];
        LinearLayout c = card();
        pad(c);
        c.addView(text(kbState(), 17, cInk));
        c.addView(text("① 先在系统的键盘设定里把「飞键输入法」打开\n② 再切换成飞键", 14, cInk2));
        c.addView(button("① 打开键盘设定", true, v -> startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))));
        c.addView(button("② 切换键盘", false, v -> pickIme()));
        body.addView(c);
        body.addView(note("系统会警告「键盘可能会收集你打的字」，这是每个第三方键盘都会有的标准提示。飞键只会把你 copy 的东西传到你自己的 Supabase。"));
        return pg;
    }

    private View layoutPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("排列", true, o);
        LinearLayout body = o[0];
        body.addView(section("中文键盘"));
        LinearLayout c = card();
        boolean is9 = "9".equals(sp.getString("layout", "26"));
        c.addView(choiceRow("26 键", "全拼 / 简拼，跟电脑一样", !is9, v -> { sp.edit().putString("layout", "26").apply(); setPage(this::layoutPage, false); }));
        c.addView(divider());
        c.addView(choiceRow("9 键", "单手比较好打（键盘上长按「中」也可以切换）", is9, v -> { sp.edit().putString("layout", "9").apply(); setPage(this::layoutPage, false); }));
        body.addView(c);

        body.addView(section("26 键"));
        LinearLayout c2 = card();
        c2.addView(switchRow("数字行", "字母上面多一排 1–0", "numRow", false));
        LinearLayout nh = vcol();
        nh.setPadding(dp(18), 0, dp(18), dp(12));
        nh.addView(slider("数字行高度（字母键的几成）", "numRowPct", 70, 40, 100, "%", null));
        c2.addView(nh);
        body.addView(c2);

        body.addView(section("9 键左边那栏的标点"));
        LinearLayout c3 = card();
        pad(c3);
        c3.addView(text("用空格隔开，顺序就是排列顺序；留空 = 默认。", 14, cInk2));
        final EditText tp = input("， 。 ？ ！ 、 ： ； ～ … “ ” （ ）", true);
        tp.setText(sp.getString("t9punct", ""));
        c3.addView(tp);
        c3.addView(button("保存", true, v -> { sp.edit().putString("t9punct", tp.getText().toString().trim()).apply(); toast("存好了"); }));
        body.addView(c3);
        return pg;
    }

    private View lookPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("外观与手感", true, o);
        LinearLayout body = o[0];

        final KbPreview prev = new KbPreview(this);
        LinearLayout pvc = card();
        pvc.setPadding(dp(10), dp(10), dp(10), dp(10));
        pvc.addView(prev, new LinearLayout.LayoutParams(-1, -2));
        body.addView(pvc);
        final Runnable live = () -> { prev.requestLayout(); prev.invalidate(); };

        body.addView(section("主题"));
        LinearLayout grid = vcol();
        String cur = sp.getString("theme", "auto");
        LinearLayout line = null;
        for (int i = 0; i < KbTheme.LIST.length; i++) {
            if (i % 3 == 0) { line = hrow(); grid.addView(line); }
            final String[] t = KbTheme.LIST[i];
            line.addView(themeTile(t[0], t[1], t[0].equals(cur)), new LinearLayout.LayoutParams(0, -2, 1f));
        }
        body.addView(grid);

        body.addView(section("背景图"));
        LinearLayout c = card();
        pad(c);
        boolean has = KbTheme.srcFile(this).exists();
        if (KbTheme.bgFile(this).exists() && sp.getBoolean("bgOn", false)) {
            ImageView pv = new ImageView(this);
            pv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            pv.setImageBitmap(BitmapFactory.decodeFile(KbTheme.bgFile(this).getPath()));
            pv.setClipToOutline(true);
            pv.setBackground(round(cLine, dp(14)));
            c.addView(pv, new LinearLayout.LayoutParams(-1, dp(120)));
        }
        c.addView(button(has ? "换一张照片" : "从相册挑一张", true, v -> pickImage(REQ_BG, () -> setPage(this::lookPage, false))));
        if (has) {
            c.addView(switchRow("用背景图", "关掉就是纯色主题", "bgOn", false));
            c.addView(slider("模糊", "bgBlur", 2, 0, 3, "", () -> new Thread(() -> {
                try { KbTheme.render(this, sp.getInt("bgBlur", 2)); sp.edit().putLong("bgAt", System.currentTimeMillis()).apply(); } catch (Exception ignored) { }
                main.post(() -> setPage(this::lookPage, false));
            }).start()));
            c.addView(slider("按键透明度（越小越透）", "keyAlpha", 75, 30, 100, "%", null, live));
        }
        body.addView(c);

        body.addView(section("手感"));
        LinearLayout c2 = card();
        pad(c2);
        c2.addView(slider("26 键按键高度", "keyH", 48, 32, 64, "dp", null, () -> { prev.nine = false; live.run(); }));
        c2.addView(slider("9 键按键高度", "keyH9", sp.getInt("keyH", 48), 32, 80, "dp", null, () -> { prev.nine = true; live.run(); }));
        c2.addView(slider("按键间距（越小按键越宽）", "keyGap", 6, 0, 8, "dp", null, () -> { prev.nine = false; live.run(); }));
        c2.addView(slider("键盘两边留白", "sidePad", 4, 0, 12, "dp", null, live));
        c2.addView(slider("按键字体大小", "fontPct", 100, 80, 140, "%", null, live));
        c2.addView(slider("候选字大小", "candSize", 17, 12, 26, "", null));
        c2.addView(slider("震动强度（0 = 关）", "vib", 30, 0, 100, "", null));
        c2.addView(button("试一下震动", false, v -> {
            Vibrator vb = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            int st = sp.getInt("vib", 30);
            if (vb == null || st <= 0) { toast("震动关了"); return; }
            if (vb.hasAmplitudeControl()) vb.vibrate(VibrationEffect.createOneShot(14, Math.max(1, st * 255 / 100)));
            else vb.vibrate(VibrationEffect.createOneShot(6 + st / 6, VibrationEffect.DEFAULT_AMPLITUDE));
        }));
        body.addView(c2);
        LinearLayout c3 = card();
        c3.addView(switchRow("按键放大", "按住时上方冒出放大的字", "popup", true));
        body.addView(c3);
        body.addView(note("改完之后去「试打」看效果（键盘收起再打开就会更新）。"));
        return pg;
    }

    private View themeTile(final String id, String name, boolean on) {
        KbTheme t = KbTheme.of(id, dark);
        LinearLayout box = vcol();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(4), dp(4), dp(4), dp(8));
        // 小小的键盘样子
        LinearLayout kb = vcol();
        kb.setPadding(dp(6), dp(6), dp(6), dp(6));
        GradientDrawable kbg = new GradientDrawable();
        kbg.setColor(t.bg);
        kbg.setCornerRadius(dp(14));
        if (on) kbg.setStroke(dp(3), cAcc);
        else kbg.setStroke(dp(1), cLine);
        kb.setBackground(kbg);
        for (int r = 0; r < 3; r++) {
            LinearLayout rr = hrow();
            for (int k = 0; k < 4; k++) {
                View key = new View(this);
                key.setBackground(round(r == 2 && k == 3 ? t.acc : (k == 0 && r == 2 ? t.func : t.key), dp(3)));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(12), 1f);
                lp.setMargins(dp(2), dp(2), dp(2), dp(2));
                rr.addView(key, lp);
            }
            kb.addView(rr);
        }
        box.addView(kb, new LinearLayout.LayoutParams(-1, dp(64)));
        TextView tv = text(name, 13, on ? cAcc : cInk2);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(4), 0, 0);
        box.addView(tv);
        box.setOnClickListener(v -> { sp.edit().putString("theme", id).apply(); setPage(this::lookPage, false); });
        return box;
    }

    private static final String[][] NAV_NAMES = {
            {"clip", "云剪贴板"}, {"trans", "翻译"}, {"emoji", "表情"}, {"gif", "GIF"}, {"note", "快捷短语"}, {"sym", "更多符号"}};

    private static String navName(String id) {
        for (String[] n : NAV_NAMES) if (n[0].equals(id)) return n[1];
        return id;
    }

    private View navPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("导航条", true, o);
        LinearLayout body = o[0];
        LinearLayout c = card();
        pad(c);
        c.addView(slider("高度（候选字那条也一样）", "navH", 38, 28, 52, "dp", null));
        body.addView(c);

        body.addView(section("按钮（开关 / 上下移动排顺序）"));
        final List<String> order = new ArrayList<>();
        for (String id : sp.getString("navOrder", FeitieIME.NAV_ALL).split(",")) if (!id.isEmpty() && !order.contains(id)) order.add(id);
        for (String id : FeitieIME.NAV_ALL.split(",")) if (!order.contains(id)) order.add(id);
        final String off = "," + sp.getString("navOff", "sym") + ",";
        LinearLayout c2 = card();
        for (int i = 0; i < order.size(); i++) {
            final int k = i;
            final String id = order.get(i);
            if (i > 0) c2.addView(divider());
            LinearLayout r = hrow();
            r.setPadding(dp(18), dp(6), dp(6), dp(6));
            r.addView(text(navName(id), 16, cInk), new LinearLayout.LayoutParams(0, -2, 1f));
            r.addView(arrow(R.drawable.ic_up, k > 0, v -> { order.add(k - 1, order.remove(k)); saveNav(order); setPage(this::navPage, false); }));
            r.addView(arrow(R.drawable.ic_down, k < order.size() - 1, v -> { order.add(k + 1, order.remove(k)); saveNav(order); setPage(this::navPage, false); }));
            Switch sw = new Switch(this);
            sw.setChecked(!off.contains("," + id + ","));
            sw.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{cAcc, 0xFFBFC6D1}));
            sw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{KbTheme.alpha(cAcc, 45), KbTheme.alpha(cInk2, 35)}));
            sw.setOnCheckedChangeListener((b, v) -> {
                List<String> offs = new ArrayList<>();
                for (String x : sp.getString("navOff", "sym").split(",")) if (!x.isEmpty() && !x.equals(id)) offs.add(x);
                if (!v) offs.add(id);
                sp.edit().putString("navOff", TextUtils.join(",", offs)).apply();
            });
            r.addView(sw);
            c2.addView(r);
        }
        body.addView(c2);
        body.addView(note("改完把键盘收起再打开就会更新。"));
        return pg;
    }

    private View arrow(int res, boolean enabled, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(icon(res, enabled ? cInk : KbTheme.alpha(cInk2, 35)));
        f.addView(iv, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        if (enabled) { f.setBackground(ripple(0x00000000, dp(20))); f.setOnClickListener(l); }
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
        return f;
    }

    private void saveNav(List<String> order) { sp.edit().putString("navOrder", TextUtils.join(",", order)).apply(); }

    private View typingPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("打字选项", true, o);
        LinearLayout body = o[0];
        body.addView(section("中文"));
        LinearLayout c = card();
        c.addView(switchRow("下一个词联想", "打完一个词，候选条先放接下来可能打的（例如 我们 → 一起、去）；越用越准", "predict", true));
        c.addView(divider());
        c.addView(switchRow("拼音打错自动纠正", "字母顺序打反、多按一下也找得到：nihoa → 你好、zhognguo → 中国", "pyFix", true));
        c.addView(divider());
        c.addView(switchRow("繁体输出", "打出来直接是繁体（候选也显示繁体）", "trad", false));
        body.addView(c);
        body.addView(section("英文"));
        LinearLayout c2 = card();
        c2.addView(switchRow("句子开头自动大写", "英文模式；跟着输入框自己的设定（email、网址框不会）", "autoCap", true));
        c2.addView(divider());
        c2.addView(switchRow("两下空白打句号", "英文模式：快快按两下空白 → 「. 」", "dblSpace", true));
        body.addView(c2);
        body.addView(note("改完把键盘收起再打开就会更新。"));
        return pg;
    }

    private static final int[] KEEP = {0, 90, 30, 7, 1};

    private static String keepName(int d) {
        return d <= 0 ? "永久保留" : "只留 " + d + " 天";
    }

    private View moneyPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("飞键记账", true, o);
        LinearLayout body = o[0];
        LinearLayout c = card();
        c.addView(switchRow("打「午餐 15」就问要不要记", "按了、选了户口才会送去钱簿。密码栏不看，没按的什么都不存", "moneyOn", true));
        body.addView(c);
        body.addView(note("第一次用：打开钱簿 → 设定 → 飞键记账，贴同一个配对码。\n\n可以这样打：午餐 15、午餐 15.50 tng（后面加户口名就不用再选）、RM15 午餐。\n\n记错了马上按「撤销」。"));
        return pg;
    }

    private View privacyPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("隐私与保留", true, o);
        LinearLayout body = o[0];
        LinearLayout c = card();
        c.addView(switchRow("不传敏感的东西", "验证码、密码、户口 / 卡号、IC 号码，还有密码管理器标了敏感的，都不会自动飞上云端", "noSecret", true));
        body.addView(c);
        body.addView(note("只管「自动」同步；你自己在剪贴板页按发送、或者用分享，还是照样会传。"));

        body.addView(section("云端保留多久"));
        LinearLayout c2 = card();
        int cur = sp.getInt("keepDays", 0);
        for (int i = 0; i < KEEP.length; i++) {
            final int d = KEEP[i];
            if (i > 0) c2.addView(divider());
            c2.addView(choiceRow(keepName(d), d == 0 ? "不会自动删" : "超过 " + d + " 天的自动删掉（文字和图片）", d == cur,
                    v -> { sp.edit().putInt("keepDays", d).apply(); setPage(this::privacyPage, false); }));
        }
        body.addView(c2);
        LinearLayout c3 = card();
        pad(c3);
        final TextView m = text("键盘每 30 分钟会自己清一次。第一次用要先在 Supabase 跑 setup3.sql。", 14, cInk2);
        c3.addView(button("马上清理", true, v -> {
            final int d = sp.getInt("keepDays", 0);
            if (d <= 0) { m.setText("现在是「永久保留」，没东西要清"); return; }
            m.setText("清理中…");
            new Thread(() -> {
                String r;
                boolean ok;
                try { r = "✓ 删掉了 " + cloud.prune(d) + " 条"; ok = true; }
                catch (Exception e) {
                    String em = String.valueOf(e.getMessage());
                    r = em.contains("clip_prune") ? "✗ 还没跑 setup3.sql（Supabase → SQL Editor）" : "✗ " + em;
                    ok = false;
                }
                final String rr = r;
                final boolean okk = ok;
                main.post(() -> { m.setText(rr); m.setTextColor(okk ? cOk : cBad); });
            }).start();
        }));
        c3.addView(m);
        body.addView(c3);
        return pg;
    }

    private View phrasePage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("快捷短语", true, o);
        LinearLayout body = o[0];
        body.addView(note("打「代码」，内容就会出现在候选第一个（9 键也认得）。"));
        final List<String[]> ph = Dict.phrases(sp);
        LinearLayout c = card();
        if (ph.isEmpty()) { LinearLayout p = vcol(); pad(p); p.addView(text("还没有快捷短语，在下面加一个。", 14, cInk2)); c.addView(p); }
        for (int i = 0; i < ph.size(); i++) {
            final int k = i;
            if (i > 0) c.addView(divider());
            LinearLayout r = hrow();
            r.setPadding(dp(18), dp(12), dp(8), dp(12));
            TextView code = text(ph.get(i)[0], 16, cAcc);
            code.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            code.setMinWidth(dp(56));
            r.addView(code);
            TextView tx = text(ph.get(i)[1].replace("\n", " ⏎ "), 15, cInk);
            tx.setMaxLines(2);
            tx.setEllipsize(TextUtils.TruncateAt.END);
            r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
            FrameLayout del = new FrameLayout(this);
            ImageView di = new ImageView(this);
            di.setImageDrawable(icon(R.drawable.ic_delete, cInk2));
            del.addView(di, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
            del.setBackground(ripple(0x00000000, dp(20)));
            del.setOnClickListener(v -> { ph.remove(k); savePhrases(ph); setPage(this::phrasePage, false); });
            r.addView(del, new LinearLayout.LayoutParams(dp(44), dp(44)));
            c.addView(r);
        }
        body.addView(c);

        body.addView(section("新增"));
        LinearLayout c2 = card();
        pad(c2);
        final EditText code = input("代码，例如 dz", true);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        final EditText val = input("内容，例如你的地址（可以换行）", false);
        c2.addView(code);
        c2.addView(val);
        // 变量：点一下插进内容里，打出来的时候会换成当下的值
        TextView vh = text("点一下插入变量（打出来时会自动换成当下的值）：", 13, cInk2);
        vh.setPadding(0, dp(10), 0, dp(4));
        c2.addView(vh);
        android.widget.HorizontalScrollView vs = new android.widget.HorizontalScrollView(this);
        vs.setHorizontalScrollBarEnabled(false);
        LinearLayout vr = hrow();
        vs.addView(vr);
        for (final String[] var : new String[][]{{"{日期}", "2026年12月16日"}, {"{date}", "2026-12-16"}, {"{时间}", "09:30"},
                {"{星期}", "星期三"}, {"{明天}", "明天的日期"}, {"{剪贴板}", "手机剪贴板里的字"}, {"{光标}", "打完光标停在这里"}}) {
            TextView ch = text(var[0], 14, cAcc);
            ch.setPadding(dp(12), dp(7), dp(12), dp(7));
            ch.setBackground(ripple(KbTheme.alpha(cAcc, 12), dp(14)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(0, 0, dp(6), 0);
            ch.setOnClickListener(v -> {
                int st = Math.max(0, val.getSelectionStart());
                val.getText().insert(st, var[0]);
                toast(var[0] + " → " + var[1]);
            });
            vr.addView(ch, lp);
        }
        c2.addView(vs);
        TextView ex = text("例如：rq = 今天是{日期}{星期}　·　qm = Hi {光标}，谢谢！", 12, cInk2);
        ex.setPadding(0, dp(6), 0, 0);
        c2.addView(ex);
        c2.addView(button("加进去", true, v -> {
            String cd = code.getText().toString().trim().toLowerCase();
            String vv = val.getText().toString();
            if (!cd.matches("[a-z0-9]+")) { toast("代码只能是英文字母或数字"); return; }
            if (vv.trim().isEmpty()) { toast("内容是空的"); return; }
            ph.add(new String[]{cd, vv});
            savePhrases(ph);
            setPage(this::phrasePage, false);
        }));
        body.addView(c2);
        return pg;
    }

    private void savePhrases(List<String[]> ph) {
        StringBuilder b = new StringBuilder();
        for (String[] p : ph) b.append(p[0]).append('=').append(p[1].replace("\n", "\\n")).append('\n');
        Dict.setPhrases(sp, b.toString());
    }

    private View syncPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("词库云同步", true, o);
        LinearLayout body = o[0];
        LinearLayout c = card();
        pad(c);
        c.addView(text("你常选的字、自己造的词、学到的英文词、快捷短语、常用 emoji 都存到云端。换手机 / 重装也不用重新训练。键盘每 30 分钟会自己同步一次。", 14, cInk2));
        final TextView m = text("", 14, cInk2);
        c.addView(button("马上同步", true, v -> {
            m.setText("同步中…（第一次要载词库，等几秒）");
            m.setTextColor(cInk2);
            new Thread(() -> {
                String r;
                boolean ok;
                try { r = Dict.sync(this); ok = true; } catch (Exception e) { r = "✗ " + e.getMessage(); ok = false; }
                final String rr = r;
                final boolean okk = ok;
                main.post(() -> { m.setText(rr); m.setTextColor(okk ? cOk : cBad); });
            }).start();
        }));
        c.addView(m);
        body.addView(c);
        return pg;
    }

    private View transPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("翻译", true, o);
        LinearLayout body = o[0];
        LinearLayout c = card();
        pad(c);
        c.addView(text("键盘导航条的「译」：把输入框（或选起来的字）翻成 18 种语言，可以直接替换。用 MyMemory 免费翻译，不用注册。\n不填 email 一天 5,000 字；填了你的 email 一天 50,000 字（不会寄东西给你）。", 14, cInk2));
        final EditText te = input("你的 email（可以不填）", true);
        te.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        te.setText(sp.getString("trEmail", ""));
        c.addView(te);
        c.addView(button("保存", true, v -> { sp.edit().putString("trEmail", te.getText().toString().trim()).apply(); toast("存好了"); }));
        body.addView(c);
        return pg;
    }

    private View shotPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("截图自动飞", true, o);
        LinearLayout body = o[0];
        LinearLayout c = card();
        boolean on = sp.getBoolean("autoShot", false) && canReadImages();
        c.addView(switchRowView("手机截图自动飞", "① 放进手机剪贴板 ② 飞去电脑 / iPad", on, (s, v) -> {
            if (v && !canReadImages()) { requestPermissions(new String[]{imagePerm()}, REQ_PERM_IMG); return; }
            sp.edit().putBoolean("autoShot", v).apply();
        }));
        body.addView(c);

        body.addView(section("状态"));
        LinearLayout c2 = card();
        pad(c2);
        String perm = canReadImages() ? "✓ 相片权限" : (Build.VERSION.SDK_INT >= 34
                && checkSelfPermission("android.permission.READ_MEDIA_VISUAL_USER_SELECTED") == PackageManager.PERMISSION_GRANTED
                ? "✗ 相片权限只给了「部分」→ 要改成「全部允许」" : "✗ 还没给相片权限");
        c2.addView(text(perm, 15, canReadImages() ? cOk : cBad));
        c2.addView(text("最近一次：" + sp.getString("shotLog", "（还没有）"), 14, cInk2));
        c2.addView(button("打开飞键的 app 设定（电池 / 权限）", false, v -> {
            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
            catch (Exception e) { toast(e.getMessage()); }
        }));
        body.addView(c2);
        body.addView(note("• 要飞键是你现在用的键盘才会动（键盘收起来也可以）。\n• Samsung：app 设定 → 电池 → 选「不受限制」，不然会被省电关掉。"));
        return pg;
    }

    private View gifPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("GIF", true, o);
        LinearLayout body = o[0];
        LinearLayout c = card();
        pad(c);
        c.addView(text("GIF 用 GIPHY，要一个免费的 API key：\n1. 电脑开 developers.giphy.com → 登入 / 注册\n2. Create an App → 选 API（不是 SDK）\n3. 把 API Key 复制，贴在下面", 14, cInk2));
        final EditText gk = input("GIPHY API key", true);
        gk.setText(cloud.giphyKey());
        c.addView(gk);
        LinearLayout br = hrow();
        br.addView(button("从剪贴板贴", false, v -> { CharSequence t = readClip(); if (t != null) gk.setText(t.toString().trim()); }));
        br.addView(button("保存", true, v -> { cloud.setGiphyKey(gk.getText().toString()); toast("存好了"); }));
        c.addView(br);
        body.addView(c);
        return pg;
    }

    private View helpPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("使用说明", true, o);
        LinearLayout body = o[0];
        String[][] tips = {
                {"打中文", "全拼 nihao、简拼 nh、混着打 zhongg 都可以。打一长串，第一个候选就是整句。空白 = 选第一个，⏎ = 直接打字母，▾ 看更多。"},
                {"选错了", "选了几个词按删除 = 取消最后一个选词。9 键「重输」= 全部不要。"},
                {"中英混输", "中文模式直接打英文（meeting、okay、deadline），9 键也可以（335383 → delete）。没有的词按 ⏎ 打出来一次，以后就会记得。"},
                {"手势", "每个键往下滑 = 键角落那个数字 / 标点。空白键左右滑 = 移光标。长按「中」= 9 键 ⇄ 26 键。"},
                {"导航条", "剪贴板 · 翻译 · 表情 · GIF · 快捷短语。别台设备 copy 了东西，会冒出一个提示泡 5 秒，点一下就贴上。"},
                {"云剪贴板", "飞键开着时，手机 copy 的自动飞去电脑 / iPad；别台设备 copy 的自动进手机剪贴板。图片也可以：相册按分享 → 飞贴。"},
                {"更多标点", "?123 那页按「更多」：常用 / 中文 / 英文 / 数学 / 符号 / 单位，常用的会排最前面。长按「，」「。」跳出一排标点，手指滑过去放开就打出来。"},
                {"9 键选拼音", "左边那栏点了拼音，发现选错 → 按删除就取消那次选择，数字会回来。"},
                {"计算器", "打一串算式（12*3+5、RM 1,200 × 15%、200+10%），导航条会冒出「= 答案」，点一下就补在后面，原本的算式留着。按 ✕ 就不理它。"},
                {"记账", "打「午餐 15」，导航条会问要不要记进钱簿，点了选户口就好。后面加户口名（午餐 15 tng）就不用选。先去钱簿 → 设定 → 飞键记账连一次。"},
                {"常用的越来越前", "选得越多的字、emoji、英文词、标点越靠前；分开选的词会自己记住。"}};
        for (String[] t : tips) {
            LinearLayout c = card();
            pad(c);
            TextView h = text(t[0], 17, cInk);
            h.setTypeface(Typeface.DEFAULT_BOLD);
            c.addView(h);
            c.addView(text(t[1], 14, cInk2));
            body.addView(c);
        }
        return pg;
    }

    private View aboutPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("关于", true, o);
        LinearLayout body = o[0];
        LinearLayout c = card();
        pad(c);
        TextView h = text("飞键 " + version(), 20, cInk);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        c.addView(h);
        c.addView(text("拼音输入法 + 飞贴云剪贴板。\n\n拼音词库：雾凇拼音 rime-ice（GPL-3.0）\n英文词表：google-10000-english\nEmoji：unicode-emoji-json、emojibase\n图标：Material Symbols（Apache 2.0）\nGIF：Powered by GIPHY\n翻译：MyMemory", 14, cInk2));
        body.addView(c);
        return pg;
    }

    // =================================================================
    // 剪贴板分页（以前的飞贴）
    // =================================================================

    private View clipPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("剪贴板", false, o);
        LinearLayout body = o[0];
        if (!cloud.ready()) {
            LinearLayout c = card();
            pad(c);
            c.addView(text("还没配对。去「设定」贴配对码，手机、电脑、iPad 就会同步。", 15, cInk2));
            c.addView(button("去配对", true, v -> { showTab(2); push(this::pairPage); }));
            body.addView(c);
            return pg;
        }
        LinearLayout c = card();
        pad(c);
        final EditText in = input("打字，或者贴东西进来…", false);
        in.setMinLines(2);
        c.addView(in);
        LinearLayout br = hrow();
        br.addView(iconTextBtn(R.drawable.ic_paste, "读剪贴板", v -> { CharSequence t = readClip(); if (t != null) sendText(t.toString()); }));
        br.addView(iconTextBtn(R.drawable.ic_image, "图片", v -> pickImage(REQ_SEND_IMG, null)));
        br.addView(iconTextBtn(R.drawable.ic_attach, "文件", v -> pickFiles()));
        br.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        br.addView(button("发送", true, v -> { String t = in.getText().toString(); if (!t.trim().isEmpty()) { sendText(t); in.setText(""); } }));
        c.addView(br);
        clipState = text("点一张卡 = 复制 · 长按 = 更多", 13, cInk2);
        clipState.setPadding(0, dp(8), 0, 0);
        c.addView(clipState);
        body.addView(c);
        clipList = vcol();
        body.addView(clipList);
        renderClips();
        return pg;
    }

    private void sendText(final String t) {
        if (clipState != null) clipState.setText("发送中…");
        new Thread(() -> {
            String m;
            try { cloud.push(t); cloud.setLastLocal(t); m = "✈ 飞出去了"; } catch (Exception e) { m = "✗ " + e.getMessage(); }
            final String mm = m;
            main.post(() -> { if (clipState != null) clipState.setText(mm); loadClips(); });
        }).start();
    }

    private void loadClips() {
        if (!cloud.ready()) return;
        new Thread(() -> {
            try {
                final List<Cloud.Item> l = cloud.pull(0, 50);
                main.post(() -> {
                    boolean same = l.size() == clipItems.size() && (l.isEmpty() || l.get(0).id == clipItems.get(0).id);
                    clipItems.clear();
                    clipItems.addAll(l);
                    if (!same || (clipList != null && clipList.getChildCount() == 0)) renderClips();
                });
            } catch (Exception e) {
                final String m = e.getMessage();
                main.post(() -> { if (clipState != null) { clipState.setText("✗ " + m); clipState.setTextColor(cBad); } });
            }
        }).start();
    }

    private void renderClips() {
        if (clipList == null || tab != 0) return;
        clipList.removeAllViews();
        if (clipItems.isEmpty()) {
            TextView t = text("云剪贴板是空的。", 14, cInk2);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(30), 0, 0);
            clipList.addView(t);
            return;
        }
        for (final Cloud.Item it : clipItems) {
            LinearLayout c = card();
            pad(c);
            if (it.isImage()) {
                // 图片直接显示出来
                android.widget.ImageView iv = Thumbs.view(this, dp(12), KbTheme.alpha(cInk, 6));
                iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                Thumbs.into(this, it.id, iv);
                c.addView(iv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(190)));
            }
            TextView bd = text(it.isImage() ? it.meta
                    : it.isFile() ? Files.icon(it.fileName()) + " " + it.fileName() + "  ·  " + it.meta : it.content,
                    it.isImage() ? 12 : 15, it.isImage() ? cInk2 : cInk);
            bd.setMaxLines(6);
            bd.setEllipsize(TextUtils.TruncateAt.END);
            if (it.isImage()) bd.setPadding(0, dp(8), 0, 0);
            c.addView(bd);
            if (it.isImage()) {
                TextView sv = text("⬇ 存到相册", 13, cAcc);
                sv.setPadding(dp(12), dp(6), dp(12), dp(6));
                sv.setBackground(ripple(KbTheme.alpha(cAcc, 12), dp(14)));
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
                slp.setMargins(0, dp(8), 0, 0);
                sv.setLayoutParams(slp);
                sv.setOnClickListener(v -> saveImage(it));
                c.addView(sv);
            }
            boolean mine = cloud.device().equals(it.device);
            TextView meta = text(devIcon(it.device) + " " + it.device + (mine ? " · 这台" : "") + " · " + ago(it.createdAt), 12, cInk2);
            meta.setPadding(0, dp(6), 0, 0);
            c.addView(meta);
            if (it.isText()) {
                List<Smart.Act> acts = Smart.detect(it.content);
                if (!acts.isEmpty()) {
                    LinearLayout ar = hrow();
                    for (final Smart.Act sa : acts) {
                        TextView ab = text(sa.label, 13, cAcc);
                        ab.setPadding(dp(12), dp(6), dp(12), dp(6));
                        ab.setBackground(ripple(KbTheme.alpha(cAcc, 12), dp(14)));
                        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-2, -2);
                        alp.setMargins(0, dp(8), dp(6), 0);
                        ab.setOnClickListener(v -> Smart.run(this, sa));
                        ar.addView(ab, alp);
                    }
                    c.addView(ar);
                }
            }
            c.setBackground(ripple(cCard, dp(22)));
            c.setOnClickListener(v -> copyItem(it));
            c.setOnLongClickListener(v -> { itemMenu(it); return true; });
            clipList.addView(c);
        }
    }

    private void copyItem(final Cloud.Item it) {
        final ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        if (it.isFile()) { Files.download(this, it, true, fileMsg()); return; }
        if (!it.isImage()) {
            cloud.setLastLocal(it.content);
            cm.setPrimaryClip(ClipData.newPlainText("飞贴", it.content));
            toast("复制了 ✓");
            return;
        }
        toast("图片下载中…");
        new Thread(() -> {
            try {
                Object[] r = cloud.blob(it.id);
                File f = Img.shareFile(this, "img" + it.id + "." + Img.ext((String) r[0]), (byte[]) r[1]);
                final Uri u = Img.uriOf(f);
                cloud.setLastLocal("img:" + u);
                main.post(() -> { cm.setPrimaryClip(ClipData.newUri(getContentResolver(), "飞贴图片", u)); toast("图片复制了 ✓"); });
            } catch (Exception e) {
                final String m = e.getMessage();
                main.post(() -> toast("✗ " + m));
            }
        }).start();
    }

    private void itemMenu(final Cloud.Item it) {
        final String[] opts = it.isImage() ? new String[]{"复制", "存到相册", "删除"}
                : it.isFile() ? new String[]{"下载并打开", "只存到「下载」", "删除"} : new String[]{"复制", "删除"};
        new AlertDialog.Builder(this).setItems(opts, (d, w) -> {
            String op = opts[w];
            if (op.equals("复制") || op.equals("下载并打开")) copyItem(it);
            else if (op.equals("只存到「下载」")) Files.download(this, it, false, fileMsg());
            else if (op.equals("存到相册")) saveImage(it);
            else new Thread(() -> {
                try { cloud.delete(it.id); } catch (Exception ignored) { }
                main.post(() -> { clipItems.remove(it); renderClips(); });
            }).start();
        }).show();
    }

    private static String ago(String iso) {
        try {
            OffsetDateTime t0 = OffsetDateTime.parse(iso);
            long s = Duration.between(t0, OffsetDateTime.now()).getSeconds();
            if (s < 45) return "刚刚";
            if (s < 3600) return (s / 60) + " 分钟前";
            if (s < 86400) return (s / 3600) + " 小时前";
            java.time.ZonedDateTime t = t0.atZoneSameInstant(java.time.ZoneId.systemDefault());
            return t.getMonthValue() + "/" + t.getDayOfMonth();
        } catch (Exception e) { return ""; }
    }

    private static String devIcon(String d) {
        String s = d == null ? "" : d.toLowerCase();
        if (s.contains("手机") || s.contains("phone") || s.contains("android") || s.contains("samsung")) return "📱";
        if (s.contains("ipad") || s.contains("平板")) return "📟";
        return "💻";
    }

    // =================================================================
    // 试打分页
    // =================================================================

    private View tryPage() {
        LinearLayout[] o = new LinearLayout[1];
        View pg = page("试打", false, o);
        LinearLayout body = o[0];
        LinearLayout c = card();
        pad(c);
        final EditText e = input("在这里试试飞键：拼音、9 键、往下滑、空白键移光标…", false);
        e.setMinLines(6);
        e.setGravity(Gravity.TOP);
        c.addView(e);
        LinearLayout br = hrow();
        br.addView(button("切换键盘", false, v -> pickIme()));
        br.addView(button("外观设定", false, v -> { showTab(2); push(this::lookPage); }));
        c.addView(br);
        body.addView(c);
        body.addView(note("改了主题、高度、背景图之后，回来这里点一下输入框就看得到效果。"));
        return pg;
    }

    // =================================================================
    // 选图片 / 权限
    // =================================================================

    /** 图片存进相册（Pictures/飞贴） */
    private void saveImage(Cloud.Item it) {
        toast("⬇ 下载中…");
        new Thread(() -> {
            String m;
            try {
                Object[] r = cloud.blob(it.id);
                Img.saveToGallery(this, (byte[]) r[1], (String) r[0], "feitie_" + it.id + "." + Img.ext((String) r[0]));
                m = "✓ 存进相册 Pictures/飞贴";
            } catch (Exception e) { m = "✗ " + e.getMessage(); }
            final String mm = m;
            main.post(() -> toast(mm));
        }).start();
    }

    private Files.Msg fileMsg() {
        return (m, done) -> main.post(() -> {
            if (clipState != null) { clipState.setText(m); clipState.setTextColor(m.startsWith("✗") ? cBad : cInk2); }
            if (done) { toast(m); loadClips(); }
        });
    }

    private void pickFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, REQ_SEND_FILE);
    }

    private void pickImage(int req, Runnable after) {
        onImgPicked = after;
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        startActivityForResult(Intent.createChooser(i, "选一张图片"), req);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SEND_FILE && res == RESULT_OK && data != null) {
            final java.util.ArrayList<Uri> us = new java.util.ArrayList<>();
            if (data.getClipData() != null)
                for (int k = 0; k < data.getClipData().getItemCount(); k++) us.add(data.getClipData().getItemAt(k).getUri());
            else if (data.getData() != null) us.add(data.getData());
            if (us.isEmpty()) return;
            if (clipState != null) clipState.setText("读文件中…");
            new Thread(() -> {
                java.util.ArrayList<Object[]> ok = new java.util.ArrayList<>();
                for (Uri x : us) {
                    if (ok.size() >= 10) { fileMsg().say("✗ 一次最多 10 个", false); break; }
                    try { ok.add(Files.read(this, x)); }
                    catch (Throwable e) { fileMsg().say("✗ " + (e instanceof OutOfMemoryError ? "文件太大，读不下" : e.getMessage()), false); }
                }
                if (!ok.isEmpty()) Files.uploadAll(this, ok, fileMsg());
            }).start();
            return;
        }
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri u = data.getData();
        if (req == REQ_BG) {
            toast("处理中…");
            new Thread(() -> {
                String m = null;
                try {
                    KbTheme.setSource(this, u);
                    KbTheme.render(this, sp.getInt("bgBlur", 2));
                    sp.edit().putBoolean("bgOn", true).putLong("bgAt", System.currentTimeMillis()).apply();
                } catch (Exception e) { m = e.getMessage(); }
                final String mm = m;
                main.post(() -> {
                    if (mm != null) toast("✗ " + mm);
                    if (onImgPicked != null) onImgPicked.run();
                });
            }).start();
        } else if (req == REQ_SEND_IMG) {
            if (clipState != null) clipState.setText("图片上传中…");
            new Thread(() -> {
                String m;
                try {
                    Object[] p = Img.prepare(this, u);
                    cloud.pushImage((byte[]) p[0], (String) p[1], (String) p[2]);
                    m = "✈ 图片飞出去了（" + p[2] + "）";
                } catch (Exception e) { m = "✗ " + e.getMessage(); }
                final String mm = m;
                main.post(() -> { if (clipState != null) clipState.setText(mm); loadClips(); });
            }).start();
        }
    }

    private static String imagePerm() {
        return Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_IMAGES" : "android.permission.READ_EXTERNAL_STORAGE";
    }

    private boolean canReadImages() {
        return checkSelfPermission(imagePerm()) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code != REQ_PERM_IMG) return;
        boolean ok = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        sp.edit().putBoolean("autoShot", ok).apply();
        toast(ok ? "✓ 截图会自动飞（键盘收起再打开后生效）" : "✗ 没允许读取相片");
        if (current != null) setPage(current, false);
    }

    private CharSequence readClip() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip() == null || cm.getPrimaryClip().getItemCount() == 0) {
            toast("剪贴板是空的");
            return null;
        }
        return cm.getPrimaryClip().getItemAt(0).coerceToText(this);
    }

    private void pickIme() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showInputMethodPicker();
    }

    // =================================================================
    // 键盘预览：照现在的主题、高度、间距、留白画一个小键盘（拉滑杆马上变）
    // =================================================================

    private final class KbPreview extends View {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF r = new android.graphics.RectF();
        private android.graphics.Bitmap bg;
        boolean nine = "9".equals(sp.getString("layout", "26"));

        KbPreview(Context c) {
            super(c);
            if (KbTheme.hasBg(c, sp)) bg = BitmapFactory.decodeFile(KbTheme.bgFile(c).getPath());
        }

        private float screenW() { return getResources().getDisplayMetrics().widthPixels; }

        private int keyH() { return nine ? sp.getInt("keyH9", sp.getInt("keyH", 48)) : sp.getInt("keyH", 48); }

        private float heightDp() {
            float h = 2 + 6 + 4 * (keyH() + 8);
            if (!nine && sp.getBoolean("numRow", false)) h += Math.max(24, keyH() * sp.getInt("numRowPct", 70) / 100) + 6;
            return h;
        }

        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            float s = w / screenW();
            setMeasuredDimension(w, Math.round(dp(heightDp()) * s));
        }

        @Override protected void onDraw(android.graphics.Canvas c) {
            float s = getWidth() / screenW();                       // 手机真实大小 → 预览大小
            KbTheme t = KbTheme.current(getContext(), sp);
            boolean img = bg != null && KbTheme.hasBg(getContext(), sp);
            int a = Math.max(30, Math.min(100, sp.getInt("keyAlpha", 75)));
            int key = img ? KbTheme.alpha(t.key, a) : t.key, func = img ? KbTheme.alpha(t.func, Math.min(100, a + 8)) : t.func;
            float rad = dp(14) * s;
            r.set(0, 0, getWidth(), getHeight());
            c.save();
            android.graphics.Path clip = new android.graphics.Path();
            clip.addRoundRect(r, rad, rad, android.graphics.Path.Direction.CW);
            c.clipPath(clip);
            p.setColor(t.bg);
            c.drawRect(r, p);
            if (img) {
                float k = Math.max(getWidth() / (float) bg.getWidth(), getHeight() / (float) bg.getHeight());
                float bw = bg.getWidth() * k, bh = bg.getHeight() * k;
                c.drawBitmap(bg, null, new android.graphics.RectF((getWidth() - bw) / 2, (getHeight() - bh) / 2, (getWidth() + bw) / 2, (getHeight() + bh) / 2), p);
            }
            float side = dp(sp.getInt("sidePad", 4)) * s, half = dp(sp.getInt("keyGap", 6)) / 2f * s;
            float kh = dp(keyH()) * s, vm = dp(4) * s;
            float y = dp(2) * s;
            float fs = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 21 * sp.getInt("fontPct", 100) / 100f, getResources().getDisplayMetrics()) * s;
            if (nine) {
                y += vm;
                float bw = (getWidth() - 2 * side) / 5.3f;          // 左栏 0.8 + 中间 3.4 + 右栏 1.1
                // 左栏（标点）
                p.setColor(func);
                r.set(side + half, y, side + 0.8f * bw - half, y + 3 * kh + 4 * vm);
                c.drawRoundRect(r, dp(7) * s, dp(7) * s, p);
                p.setColor(t.text);
                p.setTextAlign(android.graphics.Paint.Align.CENTER);
                p.setTextSize(fs * 0.8f);
                String[] pu = {"，", "。", "？", "！"};
                for (int i = 0; i < 4; i++) c.drawText(pu[i], r.centerX(), y + (i + 0.7f) * (r.height() / 4f), p);
                String[] lab = {"分词", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ"};
                String[] rt = {"⌫", "重输", "全键"};
                for (int row = 0; row < 3; row++) {
                    float yy = y + row * (kh + 2 * vm);
                    for (int k = 0; k < 3; k++) {
                        float x0 = side + 0.8f * bw + k * (3.4f * bw / 3f);
                        p.setColor(key);
                        r.set(x0 + half, yy, x0 + 3.4f * bw / 3f - half, yy + kh);
                        c.drawRoundRect(r, dp(7) * s, dp(7) * s, p);
                        p.setColor(t.text);
                        p.setTextSize(fs * 0.7f);
                        c.drawText(lab[row * 3 + k], r.centerX(), r.centerY() + fs * 0.25f, p);
                    }
                    float x1 = side + 4.2f * bw;
                    p.setColor(func);
                    r.set(x1 + half, yy, x1 + 1.1f * bw - half, yy + kh);
                    c.drawRoundRect(r, dp(7) * s, dp(7) * s, p);
                    p.setColor(t.text);
                    p.setTextSize(fs * 0.6f);
                    c.drawText(rt[row], r.centerX(), r.centerY() + fs * 0.22f, p);
                }
                y += 3 * (kh + 2 * vm);
                drawRow(c, y, kh, side, half, new float[]{1.3f, 4f, 1.1f, 1.4f}, "#␣中⏎", key, func, t, fs * 0.8f);
                c.restore();
                return;
            }
            if (sp.getBoolean("numRow", false)) {
                float nh = dp(Math.max(24, keyH() * sp.getInt("numRowPct", 70) / 100)) * s;
                y += dp(3) * s;
                drawRow(c, y, nh, side, half, new float[]{1, 1, 1, 1, 1, 1, 1, 1, 1, 1}, "1234567890", key, func, t, fs * 0.75f);
                y += nh + dp(3) * s;
            }
            y += vm;
            drawRow(c, y, kh, side, half, new float[]{1, 1, 1, 1, 1, 1, 1, 1, 1, 1}, "qwertyuiop", key, func, t, fs);
            y += kh + 2 * vm;
            drawRow(c, y, kh, side, half, new float[]{-0.3f, 1, 1, 1, 1, 1, 1, 1, 1, 1, -0.3f}, " asdfghjkl ", key, func, t, fs);
            y += kh + 2 * vm;
            drawRow(c, y, kh, side, half, new float[]{1.5f, 1, 1, 1, 1, 1, 1, 1, 1.5f}, "⇧zxcvbnm⌫", key, func, t, fs);
            y += kh + 2 * vm;
            drawRow(c, y, kh, side, half, new float[]{1.4f, 1, 4.5f, 1, 1.1f, 1.5f}, "#,␣.中⏎", key, func, t, fs * 0.8f);
            c.restore();
        }

        /** 负的权重 = 空位（第二排左右缩进） */
        private void drawRow(android.graphics.Canvas c, float y, float h, float side, float half, float[] w,
                             String labels, int key, int func, KbTheme t, float fs) {
            float total = 0;
            for (float x : w) total += Math.abs(x);
            float unit = (getWidth() - 2 * side) / total, x = side;
            float rad = dp(7) * getWidth() / screenW();
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            p.setTextSize(fs);
            for (int i = 0; i < w.length; i++) {
                float kw = Math.abs(w[i]) * unit;
                if (w[i] > 0) {
                    boolean fn = labels.charAt(i) != '␣' && (Math.abs(w[i]) != 1f || "⇧⌫#中".indexOf(labels.charAt(i)) >= 0);
                    boolean ent = labels.charAt(i) == '⏎';
                    p.setColor(ent ? t.acc : fn ? func : key);
                    r.set(x + half, y, x + kw - half, y + h);
                    c.drawRoundRect(r, rad, rad, p);
                    char ch = labels.charAt(i);
                    if (ch != '␣' && ch != ' ') {
                        p.setColor(ent ? t.onAcc : t.text);
                        c.drawText(String.valueOf(ch), r.centerX(), r.centerY() + fs * 0.35f, p);
                    }
                }
                x += kw;
            }
        }
    }

    // =================================================================
    // 画面小零件
    // =================================================================

    private TextView text(String s, float size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.2f);
        return t;
    }

    private LinearLayout vcol() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout hrow() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout card() {
        LinearLayout c = vcol();
        c.setBackground(round(cCard, dp(22)));
        c.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(6), 0, dp(6));
        c.setLayoutParams(lp);
        return c;
    }

    private void pad(LinearLayout c) { c.setPadding(dp(18), dp(16), dp(18), dp(16)); }

    private TextView section(String s) {
        TextView t = text(s, 15, cInk2);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(6), dp(22), 0, dp(6));
        return t;
    }

    private TextView note(String s) {
        TextView t = text(s, 13, cInk2);
        t.setPadding(dp(8), dp(8), dp(8), dp(4));
        return t;
    }

    private View divider() {
        View d = new View(this);
        d.setBackgroundColor(cLine);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.7f)));
        lp.setMargins(dp(18), 0, 0, 0);
        d.setLayoutParams(lp);
        return d;
    }

    private View chevron() {
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(icon(R.drawable.ic_chevron, cInk2));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        return iv;
    }

    /** 设定的一行：彩色图标 + 标题 + 灰色小字 + › */
    private View row(String emoji, int tile, String title, String sub, View.OnClickListener l) {
        LinearLayout r = hrow();
        r.setPadding(dp(16), dp(14), dp(12), dp(14));
        TextView ic = text(emoji, 22, 0xFFFFFFFF);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(round(tile, dp(14)));
        r.addView(ic, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout tx = vcol();
        tx.setPadding(dp(16), 0, dp(8), 0);
        tx.addView(text(title, 17, cInk));
        TextView s = text(sub, 14, cInk2);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        tx.addView(s);
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        r.addView(chevron());
        r.setBackground(ripple(0x00000000, 0));
        r.setOnClickListener(l);
        return r;
    }

    private View choiceRow(String title, String sub, boolean on, View.OnClickListener l) {
        LinearLayout r = hrow();
        r.setPadding(dp(18), dp(14), dp(16), dp(14));
        LinearLayout tx = vcol();
        tx.addView(text(title, 17, on ? cAcc : cInk));
        tx.addView(text(sub, 13, cInk2));
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        if (on) {
            TextView ck = text("✓", 20, cAcc);
            ck.setTypeface(Typeface.DEFAULT_BOLD);
            r.addView(ck);
        }
        r.setBackground(ripple(0x00000000, 0));
        r.setOnClickListener(l);
        return r;
    }

    private interface OnSwitch { void on(Switch s, boolean v); }

    private LinearLayout switchRowView(String title, String sub, boolean on, OnSwitch l) {
        LinearLayout r = hrow();
        r.setPadding(dp(18), dp(12), dp(14), dp(12));
        LinearLayout tx = vcol();
        tx.addView(text(title, 17, cInk));
        tx.addView(text(sub, 13, cInk2));
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        final Switch sw = new Switch(this);
        sw.setChecked(on);
        sw.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{cAcc, 0xFFBFC6D1}));
        sw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{KbTheme.alpha(cAcc, 45), KbTheme.alpha(cInk2, 35)}));
        sw.setOnCheckedChangeListener((b, v) -> l.on(sw, v));
        r.addView(sw);
        r.setOnClickListener(v -> sw.toggle());
        return r;
    }

    private LinearLayout switchRow(String title, String sub, final String key, boolean def) {
        return switchRowView(title, sub, sp.getBoolean(key, def), (s, v) -> sp.edit().putBoolean(key, v).apply());
    }

    private LinearLayout slider(final String name, final String key, int def, final int min, int max, final String unit, final Runnable onStop) {
        return slider(name, key, def, min, max, unit, onStop, null);
    }

    private LinearLayout slider(final String name, final String key, int def, final int min, int max, final String unit,
                                final Runnable onStop, final Runnable onChange) {
        LinearLayout l = vcol();
        l.setPadding(0, dp(8), 0, dp(4));
        final TextView t = text(name + "：" + sp.getInt(key, def) + unit, 15, cInk);
        l.addView(t);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(sp.getInt(key, def) - min);
        sb.setProgressTintList(ColorStateList.valueOf(cAcc));
        sb.setThumbTintList(ColorStateList.valueOf(cAcc));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) {
                sp.edit().putInt(key, p + min).apply();
                t.setText(name + "：" + (p + min) + unit);
                if (onChange != null) onChange.run();
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { if (onStop != null) onStop.run(); }
        });
        l.addView(sb);
        return l;
    }

    private TextView button(String s, boolean primary, View.OnClickListener l) {
        TextView b = text(s, 15, primary ? cOnAcc : cInk);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setPadding(dp(18), dp(12), dp(18), dp(12));
        b.setBackground(ripple(primary ? cAcc : KbTheme.alpha(cAcc, 14), dp(14)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(0, dp(10), dp(8), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        return b;
    }

    private View iconTextBtn(int res, String s, View.OnClickListener l) {
        LinearLayout b = hrow();
        b.setPadding(dp(12), dp(10), dp(14), dp(10));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(icon(res, cAcc));
        b.addView(iv, new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView t = text(s, 14, cInk);
        t.setPadding(dp(6), 0, 0, 0);
        b.addView(t);
        b.setBackground(ripple(KbTheme.alpha(cAcc, 12), dp(14)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(0, dp(10), dp(8), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        return b;
    }

    private EditText input(String hint, boolean single) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(KbTheme.alpha(cInk2, 70));
        e.setTextColor(cInk);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        e.setSingleLine(single);
        e.setBackground(round(cBg, dp(14)));
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(10), 0, 0);
        e.setLayoutParams(lp);
        return e;
    }

    private GradientDrawable round(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(r);
        return g;
    }

    private RippleDrawable ripple(int color, int r) {
        GradientDrawable mask = round(0xFFFFFFFF, Math.max(r, 1));
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x22FFFFFF : 0x14000000), round(color, r), mask);
    }

    private Drawable icon(int res, int color) {
        Drawable d = getDrawable(res).mutate();
        d.setTint(color);
        return d;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
