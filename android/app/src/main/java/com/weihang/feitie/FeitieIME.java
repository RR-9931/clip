package com.weihang.feitie;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.drawable.Animatable;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.inputmethodservice.InputMethodService;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputContentInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 飞贴键盘
 *  - 中文拼音：26 键 / 9 键，全拼 / 简拼 / 长句，越常选越前，会造词，词库云同步
 *  - 每个键往下滑 = 键上角落那个数字/标点；空白键左右滑 = 移光标
 *  - 快捷短语、Emoji（常用排前）、GIF（GIPHY）
 *  - 上面那条：没在打字时 = 云剪贴板（文字 + 图片）；在打拼音时 = 候选字
 */
public class FeitieIME extends InputMethodService {

    private static final long POLL_MS = 2500;
    private static final long SYNC_EVERY = 30 * 60 * 1000L;
    private static final int SHOW_N = 15;
    private static final int P_KEYS = 0, P_EMOJI = 1, P_GIF = 2, P_MORE = 3, P_PHRASE = 4, P_TRANS = 5, P_CLIP = 6, P_SYM = 7;
    private static final String EMO = "\u0001";   // 候选里的 emoji 记号

    private Cloud cloud;
    private SharedPreferences sp;
    private ClipboardManager cm;
    private Vibrator vibrator;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final ExecutorService bg = Executors.newFixedThreadPool(3);

    // 云剪贴板
    private final List<Cloud.Item> items = new ArrayList<>();
    private boolean busy = false, visible = false;
    private long freshId = 0;
    private String statusText = "";
    private boolean statusBad = false;

    // 设定
    private int keyH = 48, fontPct = 100, vibStrength = 30;
    private boolean t9 = false;

    // 画面
    private android.widget.FrameLayout frame;     // 最外层：背景图 + 键盘 + 放大泡泡
    private TextView preview;                     // 按键放大
    private TextView spaceView;
    private KbTheme theme;
    private String builtSig = "";
    private boolean numRow = false, popupOn = true;
    private int numRowPct = 70, candSize = 17;
    private int keyGap = 6, sidePad = 4;
    private int keyH26 = 48, keyH9 = 48;     // 26 键 / 9 键各自的按键高度
    private int navH = 38;                   // 导航条 / 候选条高度
    private boolean trad = false, autoCap = true, dblSpace = true, noSecret = true, autoShifted = false;
    private boolean predOn = true, pyFix = true;
    // 下一个词联想：打完一个词，候选条先放「接下来可能打的」
    private List<PinyinEngine.Cand> preds = new ArrayList<>();
    private String predPrev = null, predPrevPy = null;
    private long predAt = 0;
    private long lastSpaceAt = 0;
    private final List<String[]> lockStack = new ArrayList<>();   // 9 键左栏选的拼音 {选之前, 选之后}     // 按键之间的缝、键盘两边留白（dp）
    private String[] calc = null;            // 光标前的算式 {算式, 答案, 有没有=}
    private String calcDismissed = "";
    // 飞键记账：光标前那行是「午餐 15」→ 导航条问要不要记进钱簿
    private Money.Hit money = null;
    private int moneyStep = 0;                // 0 问要不要记 · 1 选户口 · 2 记好了
    private String moneyDone = "", moneyDoneId = "", moneyAccName = "";
    private boolean secretField = false;
    private List<Money.Acc> moneyAccs = null;
    private int symCat = 0;
    private LinearLayout longPop;            // 长按「，」「。」跳出来的那排
    private int longSel = 0;
    private String[] longOpts = null;
    private Cloud.Item bubble = null;             // 剪贴板提示泡
    private LinearLayout root, headBox, stripBox, panelBox;
    private boolean dark;
    private int cBg, cKey, cFunc, cText, cText2, cAcc, cOnAcc, cBad;
    private int panel = P_KEYS;

    // 键盘状态
    private int shift = 0;            // 0 小写，1 大写一次，2 锁定
    private long lastShiftTap = 0;
    private int layer = 0;            // 0 字母，1 数字符号，2 更多符号
    private boolean zh = true;
    private boolean openQuote = true;

    // 拼音
    private final StringBuilder comp = new StringBuilder();
    private final List<PinyinEngine.Cand> picks = new ArrayList<>();   // 已经选了、还没送出去的词
    private final List<String> pickRaw = new ArrayList<>();             // 每个选的词吃掉的原始输入（按删除时还原）
    private LinearLayout t9Col;
    private android.database.ContentObserver shotObserver;
    private List<PinyinEngine.Cand> cands = new ArrayList<>();
    private String prettyPy = "";                       // 背景算好的拼音显示（ni'hao）
    private List<String> t9Opts = new ArrayList<>();    // 9 键左栏的拼音选项
    private int qToken = 0, appliedToken = 0;           // 背景查字：只用最新那次的结果
    private final ExecutorService qExec = Executors.newSingleThreadExecutor();
    // 候选条：格子重复用，不要每按一键全部重建
    private boolean stripCandMode = false;
    private HorizontalScrollView candScroll;
    private LinearLayout candRow;
    private TextView candMore;
    private final List<TextView> candViews = new ArrayList<>();

    // GIF 搜索时打字进搜索框
    private boolean searchMode = false;
    private final StringBuilder searchBuf = new StringBuilder();

    // Emoji
    private List<String[]> emojiCats;
    private int emojiCat = 0;
    private LinkedHashMap<String, Integer> emojiCount;
    private static HashMap<String, String[]> EMOJI_ZH;   // 中文词 → emoji（打字联想）

    // 翻译
    private String trSrc = "", trOut = "", trMsg = "";
    private boolean trBusy = false;

    // GIF
    private static final class Gif { String id, preview, full, page; }
    private List<Gif> gifs = new ArrayList<>();
    private String gifMsg = null, gifQuery = null;
    private int gifToken = 0;
    private final HashMap<String, Drawable> gifCache = new HashMap<>();
    private final HashSet<String> gifRequested = new HashSet<>();
    private BaseAdapter gifAdapter;
    private static final String[] GIF_TAGS = {"🔥 热门", "哈哈", "好的", "谢谢", "爱你", "生气", "哭", "晚安", "拜拜", "无语", "惊讶", "加油", "OK", "LOL", "facepalm"};

    private static final Map<String, String> ZH_PUNCT = new HashMap<>();
    /** 往下滑出来的东西 */
    private static final Map<String, String> DOWN = new HashMap<>();
    static {
        String[][] m = {{",", "，"}, {".", "。"}, {"?", "？"}, {"!", "！"}, {":", "："}, {";", "；"},
                {"(", "（"}, {")", "）"}, {"\\", "、"}, {"<", "《"}, {">", "》"}, {"[", "【"}, {"]", "】"},
                {"~", "～"}, {"…", "……"}, {"$", "¥"}};
        for (String[] p : m) ZH_PUNCT.put(p[0], p[1]);
        String[][] d = {{"q", "1"}, {"w", "2"}, {"e", "3"}, {"r", "4"}, {"t", "5"}, {"y", "6"}, {"u", "7"}, {"i", "8"}, {"o", "9"}, {"p", "0"},
                {"a", "@"}, {"s", "#"}, {"d", "$"}, {"f", "%"}, {"g", "&"}, {"h", "-"}, {"j", "+"}, {"k", "("}, {"l", ")"},
                {"z", "*"}, {"x", "\""}, {"c", "'"}, {"v", ":"}, {"b", ";"}, {"n", "!"}, {"m", "?"},
                {",", "!"}, {".", "?"}};
        for (String[] p : d) DOWN.put(p[0], p[1]);
    }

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
            onDelete();
            main.postDelayed(this, 55);
        }
    };

    /** 有角落小字的键 */
    static final class KeyView extends TextView {
        String hint;
        String preview;          // 按住时放大的字（null = 不放大）
        Drawable icon;
        int iconSize;
        int hintColor;
        float hintSize;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        KeyView(Context c) { super(c); }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            if (icon != null) {
                int l = (getWidth() - iconSize) / 2, t = (getHeight() - iconSize) / 2;
                icon.setBounds(l, t, l + iconSize, t + iconSize);
                icon.draw(c);
            }
            if (hint == null) return;
            p.setColor(hintColor);
            p.setTextSize(hintSize);
            p.setTextAlign(Paint.Align.RIGHT);
            float pad = hintSize * 0.45f;
            c.drawText(hint, getWidth() - pad, pad + hintSize * 0.9f, p);
        }
    }

    // =================================================================
    // 生命周期
    // =================================================================

    @Override public void onCreate() {
        super.onCreate();
        cloud = new Cloud(this);
        sp = cloud.prefs();
        zh = cloud.zhMode();
        cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        if (cm != null) cm.addPrimaryClipChangedListener(clipListener);
        readSettings();
        updateShotObserver();
        new Thread(() -> {
            loadEmojiZh();
            Dict.en(this);
            if (trad) Dict.s2t(this);
            Dict.get(this);
            main.post(() -> { if (comp.length() > 0) updateComp(); });
            maybeSync();
        }, "feitie-dict").start();
    }

    // ---------- 手机截图 → 自动飞 ----------
    private boolean canReadImages() {
        String perm = android.os.Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_IMAGES" : "android.permission.READ_EXTERNAL_STORAGE";
        return checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void updateShotObserver() {
        boolean want = sp.getBoolean("autoShot", false) && canReadImages();
        if (want && shotObserver == null) {
            shotObserver = new android.database.ContentObserver(main) {
                @Override public void onChange(boolean self) {
                    main.removeCallbacks(checkShot);
                    main.postDelayed(checkShot, 1500);   // 等它写完
                }
            };
            getContentResolver().registerContentObserver(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, shotObserver);
            if (sp.getLong("lastShot", 0) == 0) sp.edit().putLong("lastShot", newestShotId()).apply();   // 旧的截图不传
        } else if (!want && shotObserver != null) {
            getContentResolver().unregisterContentObserver(shotObserver);
            shotObserver = null;
        }
    }

    private final Runnable checkShot = () -> bg.execute(this::uploadNewShot);

    private long newestShotId() {
        long[] r = findShot();
        return r == null ? 0 : r[0];
    }

    /** 最新一张截图 {id, 几秒前} */
    private long[] findShot() {
        String[] proj = {android.provider.MediaStore.Images.Media._ID, android.provider.MediaStore.Images.Media.DATE_ADDED,
                android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.provider.MediaStore.Images.Media.DISPLAY_NAME};
        try (android.database.Cursor c = getContentResolver().query(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                proj, null, null, android.provider.MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            if (c == null) return null;
            int n = 0;
            while (c.moveToNext() && n++ < 5) {
                String path = c.getString(2) == null ? "" : c.getString(2).toLowerCase();
                String name = c.getString(3) == null ? "" : c.getString(3).toLowerCase();
                if (path.contains("screenshot") || name.startsWith("screenshot")) {
                    return new long[]{c.getLong(0), System.currentTimeMillis() / 1000 - c.getLong(1)};
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    private void uploadNewShot() {
        long[] r = findShot();
        if (r == null) { sp.edit().putString("shotLog", "找不到截图（相片权限可能只给了「部分」）").apply(); return; }
        if (r[0] <= sp.getLong("lastShot", 0) || r[1] > 60) return;
        sp.edit().putLong("lastShot", r[0]).apply();
        Uri u = android.content.ContentUris.withAppendedId(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, r[0]);
        main.post(() -> setStatus("📸 截图处理中…", false));
        String err = null;
        try {
            Object[] p = Img.prepare(this, u);
            // ① 放进手机剪贴板（任何 app 长按都可以贴）
            final File f = Img.shareFile(this, "shot" + r[0] + "." + Img.ext((String) p[1]), (byte[]) p[0]);
            final Uri su = Img.uriOf(f);
            cloud.setLastLocal("img:" + su);
            main.post(() -> {
                try { cm.setPrimaryClip(ClipData.newUri(getContentResolver(), "飞贴截图", su)); } catch (Exception ignored) { }
            });
            // ② 飞去电脑 / iPad
            if (cloud.ready()) cloud.pushImage((byte[]) p[0], (String) p[1], (String) p[2]);
            sp.edit().putString("shotLog", "✓ " + new java.text.SimpleDateFormat("HH:mm:ss").format(new java.util.Date()) + " 截图 " + p[2]).apply();
        } catch (Exception e) {
            err = e.getMessage();
            sp.edit().putString("shotLog", "✗ " + err).apply();
        }
        final String er = err;
        main.post(() -> {
            if (er != null) setStatus("✗ 截图上传失败：" + er, true);
            else { setStatus("📸 截图已进剪贴板 + 飞去电脑", false); pull(false); }
        });
    }

    @Override public void onDestroy() {
        if (shotObserver != null) getContentResolver().unregisterContentObserver(shotObserver);
        if (cm != null) cm.removePrimaryClipChangedListener(clipListener);
        new Thread(() -> Dict.save(this)).start();
        main.removeCallbacksAndMessages(null);
        exec.shutdown();
        bg.shutdownNow();
        qExec.shutdownNow();
        super.onDestroy();
    }

    private void loadEmojiZh() {
        synchronized (FeitieIME.class) { if (EMOJI_ZH != null) return; }
        HashMap<String, String[]> m = new HashMap<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(getAssets().open("emoji_zh.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                int t = line.indexOf('\t');
                if (t > 0) m.put(line.substring(0, t), line.substring(t + 1).split(" "));
            }
        } catch (Exception ignored) { }
        synchronized (FeitieIME.class) { EMOJI_ZH = m; }
    }

    private void readSettings() {
        keyH26 = Math.max(30, Math.min(70, sp.getInt("keyH", 48)));
        keyH9 = Math.max(30, Math.min(80, sp.getInt("keyH9", keyH26)));
        keyH = useT9() || useNum9() ? keyH9 : keyH26;
        fontPct = Math.max(70, Math.min(150, sp.getInt("fontPct", 100)));
        vibStrength = Math.max(0, Math.min(100, sp.getInt("vib", 30)));
        t9 = "9".equals(sp.getString("layout", "26"));
        numRow = sp.getBoolean("numRow", false);
        numRowPct = Math.max(40, Math.min(100, sp.getInt("numRowPct", 70)));
        candSize = Math.max(12, Math.min(26, sp.getInt("candSize", 17)));
        keyGap = Math.max(0, Math.min(8, sp.getInt("keyGap", 6)));
        navH = Math.max(28, Math.min(52, sp.getInt("navH", 38)));
        trad = sp.getBoolean("trad", false);
        autoCap = sp.getBoolean("autoCap", true);
        dblSpace = sp.getBoolean("dblSpace", true);
        predOn = sp.getBoolean("predict", true);
        pyFix = sp.getBoolean("pyFix", true);
        noSecret = sp.getBoolean("noSecret", true);
        sidePad = Math.max(0, Math.min(12, sp.getInt("sidePad", 4)));
        popupOn = sp.getBoolean("popup", true);
    }

    private void maybeSync() {
        if (!cloud.ready()) return;
        if (System.currentTimeMillis() - sp.getLong("syncAt", 0) < SYNC_EVERY) return;
        bg.execute(() -> {
            try { Dict.sync(this); } catch (Exception ignored) { }
            int days = sp.getInt("keepDays", 0);
            if (days > 0) try { cloud.prune(days); } catch (Exception ignored) { }
        });
    }

    @Override public boolean onEvaluateFullscreenMode() { return false; }

    private String settingsSig() {
        return sp.getString("theme", "auto") + "|" + KbTheme.hasBg(this, sp) + "|" + sp.getInt("keyAlpha", 75) + "|"
                + sp.getLong("bgAt", 0) + "|" + keyH + "|" + fontPct + "|" + numRow + "|" + numRowPct + "|" + candSize + "|" + keyGap + "|" + sidePad + "|" + keyH9 + "|" + navH + "|"
                + (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK);
    }

    @Override public View onCreateInputView() {
        readSettings();
        theme = KbTheme.current(this, sp);
        dark = theme.dark;
        cBg = theme.bg; cKey = theme.key; cFunc = theme.func; cText = theme.text;
        cText2 = theme.text2; cAcc = theme.acc; cOnAcc = theme.onAcc; cBad = theme.bad;
        boolean img = KbTheme.hasBg(this, sp);
        if (img) {   // 背景图：按键变半透明
            int a = Math.max(30, Math.min(100, sp.getInt("keyAlpha", 75)));
            cKey = KbTheme.alpha(cKey, a);
            cFunc = KbTheme.alpha(cFunc, Math.min(100, a + 8));
        }
        frame = new android.widget.FrameLayout(this);
        frame.setBackgroundColor(cBg);
        if (img) {
            ImageView bgv = new ImageView(this);
            bgv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            bgv.setImageBitmap(android.graphics.BitmapFactory.decodeFile(KbTheme.bgFile(this).getPath()));
            frame.addView(bgv, new android.widget.FrameLayout.LayoutParams(-1, -1));
            View dim = new View(this);
            dim.setBackgroundColor(KbTheme.alpha(cBg, 30));
            frame.addView(dim, new android.widget.FrameLayout.LayoutParams(-1, -1));
        }
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(sidePad), dp(2), dp(sidePad), dp(6));
        frame.addView(root, new android.widget.FrameLayout.LayoutParams(-1, -2));
        headBox = hbox();
        root.addView(headBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(24)));
        stripBox = hbox();
        stripCandMode = false;
        candViews.clear();
        root.addView(stripBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(navH)));
        panelBox = new LinearLayout(this);
        panelBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(panelBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, panelHeight()));

        // 按键放大泡泡（盖在最上层，平常藏起来）
        preview = new TextView(this);
        preview.setGravity(Gravity.CENTER);
        preview.setTextColor(cText);
        GradientDrawable pb = new GradientDrawable();
        pb.setColor(theme.key | 0xFF000000);
        pb.setCornerRadius(dp(10));
        preview.setBackground(pb);
        preview.setElevation(dp(6));
        preview.setVisibility(View.GONE);
        frame.addView(preview, new android.widget.FrameLayout.LayoutParams(dp(56), dp(70)));

        builtSig = settingsSig();
        renderAll();
        return frame;
    }

    /** 4 排键；26 键开了数字行再加一排矮的 */
    private int panelHeight() {
        int h = 4 * rowH();
        if (panel == P_KEYS && !useT9() && layer == 0 && numRow) h += numRowH() + 6;
        return dp(h);
    }

    private int numRowH() { return Math.max(24, keyH * numRowPct / 100); }

    private int rowH() { return keyH + 8; }

    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        readSettings();
        // 主题 / 背景 / 尺寸 / 数字行改过 → 整个键盘重建
        if (frame != null && !settingsSig().equals(builtSig)) setInputView(onCreateInputView());
        updateShotObserver();
        if (trad && Dict.peekS2T() == null) new Thread(() -> Dict.s2t(this)).start();
        boolean sameField = info.fieldId == lastFieldId && info.packageName != null && info.packageName.equals(lastPkg);
        lastFieldId = info.fieldId;
        lastPkg = info.packageName;
        // 有些 app（例如输入框变高的时候）会把输入「重启」：同一个框、还在打拼音 → 接回去，不要清掉
        if (restarting && sameField && comp.length() > 0 && !searchMode && reattachComposing(info)) {
            visible = true;
            if (root != null) { renderHead(); renderStrip(); }
            return;
        }
        comp.setLength(0);
        picks.clear();
        pickRaw.clear();
        cands = new ArrayList<>();
        preds = new ArrayList<>();
        predPrev = null;
        clipSel = false;
        selIds.clear();
        searchMode = false;
        searchBuf.setLength(0);
        shift = 0;
        layer = 0;
        int cls = info.inputType & InputType.TYPE_MASK_CLASS;
        int var = info.inputType & InputType.TYPE_MASK_VARIATION;
        secretField = cls == InputType.TYPE_CLASS_TEXT && (var == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || var == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || var == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
                || cls == InputType.TYPE_CLASS_NUMBER && var == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                || (info.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0;
        money = null; moneyStep = 0; moneyDone = ""; moneyAccs = null;
        if (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE) layer = 1;
        // 打开键盘一律先给键盘；只有同一个框刚送出（例如连发 emoji）才留在原来那页
        if (!(restarting && sameField) || panel == P_MORE || panel == P_TRANS || panel == P_CLIP) panel = P_KEYS;
        if (frame != null) renderAll();
        visible = true;
        moneySync(false);
        onLocalClipChanged();
        main.removeCallbacks(poller);
        pull(true);
        main.postDelayed(poller, POLL_MS);
    }

    @Override public void onFinishInputView(boolean finishingInput) {
        super.onFinishInputView(finishingInput);
        visible = false;
        main.removeCallbacks(poller);
        main.removeCallbacks(repeatDel);
        new Thread(() -> Dict.save(this)).start();
        maybeSync();
    }

    // ---------- 计算器：光标前是算式 → 导航条冒出「= 答案」 ----------
    @Override public void onUpdateSelection(int oss, int ose, int nss, int nse, int cs, int ce) {
        super.onUpdateSelection(oss, ose, nss, nse, cs, ce);
        main.removeCallbacks(calcCheck);
        if (comp.length() > 0 || searchMode || nss != nse) {
            boolean had = calc != null || money != null;
            calc = null; money = null; moneyStep = 0;
            if (had && comp.length() == 0 && !searchMode) renderStrip();
            return;
        }
        if (predPrev != null && System.currentTimeMillis() - predAt > 400 && (oss != nss)) clearPreds();
        main.postDelayed(calcCheck, 120);
        updateAutoCap();
    }

    private final Runnable calcCheck = () -> {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || comp.length() > 0 || searchMode) return;
        CharSequence b = ic.getTextBeforeCursor(80, 0);
        String[] r = Calc.check(b == null ? null : b.toString());
        if (r != null && (r[0] + "=" + r[1]).equals(calcDismissed)) r = null;
        boolean changed = !Arrays.equals(r, calc);
        calc = r;
        if (moneyCheck(r != null ? null : b)) changed = true;
        if (changed) renderStrip();
    };

    // ---------- 飞键记账 ----------
    /** 回传画面要不要重画 */
    private boolean moneyCheck(CharSequence b) {
        Money.Hit h = b == null || secretField || !cloud.ready() || !sp.getBoolean("moneyOn", true) ? null : Money.parse(b.toString(), moneyAccs());
        if (h != null && h.raw.equals(moneyDone)) {           // 刚记完、那句还在 → 留着「已记」
            if (moneyStep == 2) return false;
            h = null;
        }
        if (h == null) {
            if (money == null) return false;
            money = null; moneyStep = 0;
            return true;
        }
        if (money != null && money.raw.equals(h.raw)) return false;
        money = h; moneyStep = 0;
        return true;
    }

    private List<Money.Acc> moneyAccs() {
        if (moneyAccs != null) return moneyAccs;
        List<Money.Acc> l = new ArrayList<>();
        try {
            org.json.JSONArray a = new org.json.JSONArray(sp.getString("mbAccs", "[]"));
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                l.add(new Money.Acc(o.getString("id"), o.getString("n"), o.optString("e", "")));
            }
        } catch (Exception ignored) { }
        return moneyAccs = l;
    }

    /** 上次买同样东西用的户口排第一（只换位置，不会自己选） */
    private List<Money.Acc> moneySorted(String note) {
        List<Money.Acc> l = new ArrayList<>(moneyAccs());
        try {
            String last = new org.json.JSONObject(sp.getString("mbHist", "{}")).optString(note.toLowerCase(java.util.Locale.ROOT), "");
            for (int i = 0; i < l.size(); i++) if (l.get(i).id.equals(last)) { l.add(0, l.remove(i)); break; }
        } catch (Exception ignored) { }
        return l;
    }

    private void moneySave(Money.Acc acc) {
        final Money.Hit h = money;
        if (h == null) return;
        long now = System.currentTimeMillis();
        String id = Long.toString(now, 36) + Integer.toString(1296 + new java.util.Random().nextInt(44000), 36);
        try {
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("id", id); o.put("n", h.note); o.put("a", h.sen); o.put("acc", acc.id); o.put("t", now);
            o.put("d", new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(new java.util.Date(now)));
            MoneyBox.add(sp, o);
            org.json.JSONObject hist = new org.json.JSONObject(sp.getString("mbHist", "{}"));
            if (hist.length() > 300) hist = new org.json.JSONObject();
            hist.put(h.note.toLowerCase(java.util.Locale.ROOT), acc.id);
            sp.edit().putString("mbHist", hist.toString()).apply();
        } catch (Exception e) { return; }
        moneyDone = h.raw; moneyDoneId = id; moneyAccName = acc.name; moneyStep = 2;
        renderStrip();
        moneySync(true);
        final String mine = id;
        main.postDelayed(() -> { if (moneyStep == 2 && mine.equals(moneyDoneId)) moneyClose(); }, 9000);
    }

    private void moneyClose() {
        money = null; moneyStep = 0;
        if (comp.length() == 0 && !searchMode) renderStrip();
    }

    /** 送出还没送的，顺便拿最新的户口名单 */
    private void moneySync(boolean now) {
        if (!cloud.ready() || !sp.getBoolean("moneyOn", true)) return;
        if (!now && !MoneyBox.dirty(sp) && System.currentTimeMillis() - sp.getLong("mbAt", 0) < 5 * 60000L) return;
        bg.execute(() -> {
            try {
                MoneyBox.flush(cloud, sp);
                if (System.currentTimeMillis() - sp.getLong("mbAt", 0) > 5 * 60000L) {
                    String v = cloud.kvGet("mbaccs");
                    sp.edit().putString("mbAccs", v == null ? "[]" : v).putLong("mbAt", System.currentTimeMillis()).apply();
                    main.post(() -> moneyAccs = null);
                }
            } catch (Exception ignored) { }     // 没网络：留着，下次开键盘再送
        });
    }

    private void moneyStrip() {
        final Money.Hit h = money;
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = hbox();
        row.setPadding(dp(2), 0, dp(2), 0);
        hs.addView(row);
        if (moneyStep == 2) {
            row.addView(label("✓ 已记 " + Money.rm(h.sen) + " · " + moneyAccName));
            row.addView(chip("清掉这句", true, v -> {
                InputConnection ic = getCurrentInputConnection();
                CharSequence b = ic == null ? null : ic.getTextBeforeCursor(80, 0);
                if (b != null && b.toString().endsWith(h.raw)) ic.deleteSurroundingText(h.raw.length(), 0);
                moneyDone = "";
                moneyClose();
            }, null));
            row.addView(chip("撤销", false, v -> {
                MoneyBox.undo(sp, moneyDoneId);
                moneySync(true);
                moneyDone = ""; moneyStep = 1;      // 回去重选户口，不要就按 ✕
                renderStrip();
            }, null));
        } else if (moneyStep == 1) {
            for (final Money.Acc a : moneySorted(h.note))
                row.addView(chip((a.emoji + " " + a.name).trim(), false, v -> moneySave(a), null));
        } else {
            final boolean known = h.acc != null;
            row.addView(chip("💰 " + h.note + " " + Money.rm(h.sen) + (known ? " · " + h.acc.name + " · 记进钱簿" : " · 记进钱簿"), true, v -> {
                if (known) moneySave(h.acc);
                else { moneyStep = 1; renderStrip(); }
            }, null));
        }
        stripBox.addView(hs, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        stripBox.addView(iconBtn(R.drawable.ic_close, false, false, 20, v -> { moneyDone = h.raw; moneyClose(); }, null),
                new LinearLayout.LayoutParams(dp(44), dp(40)));
    }

    @Override public void onFinishInput() {
        super.onFinishInput();
        comp.setLength(0);
        picks.clear();
        pickRaw.clear();
    }

    // =================================================================
    // 画面
    // =================================================================

    private void renderAll() {
        renderHead();
        renderStrip();
        renderPanel();
    }

    private boolean useT9() { return t9 && zh && layer == 0; }
    /** 用 9 键的人按 ?123 → 电话那种数字键盘 */
    private boolean useNum9() { return t9 && layer == 1; }

    private void renderHead() {
        if (headBox == null) return;
        headBox.removeAllViews();
        TextView left = new TextView(this);
        left.setSingleLine(true);
        left.setEllipsize(TextUtils.TruncateAt.START);
        left.setGravity(Gravity.CENTER_VERTICAL);
        left.setPadding(dp(8), 0, dp(4), 0);
        headBox.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        if (searchMode) {
            left.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            left.setTextColor(cText);
            String pin = comp.length() > 0 ? " " + headPinyin() : "";
            left.setText("🔍 " + searchBuf + pin + "▏");
            headBox.addView(smallBtn("搜", v -> runGifSearch()));
            headBox.addView(smallBtn("✕", v -> { searchMode = false; comp.setLength(0); panel = P_GIF; renderAll(); }));
        } else if (comp.length() > 0) {
            left.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            left.setTextColor(cAcc);
            left.setText(headPinyin());
        } else {
            left.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            left.setEllipsize(TextUtils.TruncateAt.END);
            left.setTextColor(statusBad ? cBad : cText2);
            left.setText(statusText);
            headBox.addView(iconBtn(R.drawable.ic_refresh, false, false, 18, v -> pull(true), null), new LinearLayout.LayoutParams(dp(38), -1));
            headBox.addView(iconBtn(R.drawable.ic_globe, false, false, 18, v -> switchToNextInputMethod(false), v -> { pickInputMethod(); return true; }), new LinearLayout.LayoutParams(dp(38), -1));
            headBox.addView(iconBtn(R.drawable.ic_settings, false, false, 18, v -> openSettings(), null), new LinearLayout.LayoutParams(dp(38), -1));
        }
    }

    /** 候选条上面那行拼音 */
    private int lastFieldId = -1;
    private String lastPkg = null;

    /** 正在打的那段在 app 里显示的样子（已选的字 + 拼音字母） */
    private String composingDisplay() {
        return tr(pickedWords()) + (hasDigit(comp) ? t9Shown(false) : comp.toString().replace("'", ""));
    }

    /** app 重启输入后，看光标前面是不是我们那段，是的话重新接上 */
    private boolean reattachComposing(EditorInfo info) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return false;
        String disp = composingDisplay();
        if (disp.isEmpty()) return false;
        CharSequence before = ic.getTextBeforeCursor(disp.length(), 0);
        int cur = info.initialSelStart;
        if (before == null || !before.toString().equals(disp) || cur < disp.length() || info.initialSelEnd != cur) return false;
        ic.setComposingRegion(cur - disp.length(), cur);
        return true;
    }

    private String pickedWords() {
        StringBuilder b = new StringBuilder();
        for (PinyinEngine.Cand c : picks) b.append(c.word);
        return b.toString();
    }

    private String headPinyin() {
        return pickedWords() + pinyinOnly();
    }

    private String pinyinOnly() {
        if (hasDigit(comp)) return t9Shown(true);
        // 26 键：背景算好的 ni'hao；还没算好就先显示打的字母
        if (!prettyPy.isEmpty() && prettyPy.replace("'", "").equals(comp.toString().replace("'", ""))) return prettyPy;
        return comp.toString();
    }

    private static final String T9_FIRST = "  adgjmptw";   // 2→a 3→d … 9→w

    /** 9 键：按了几个键就只显示几个字母（用最可能的拼音，还没算好就用每个键的第一个字母） */
    private String t9Shown(boolean apostrophes) {
        int typed = 0;
        for (int i = 0; i < comp.length(); i++) if (comp.charAt(i) != '\'') typed++;
        StringBuilder b = new StringBuilder();
        int got = 0;
        String src = prettyPy == null ? "" : prettyPy;
        for (int i = 0; i < src.length() && got < typed; i++) {
            char c = src.charAt(i);
            if (c == '\'') { if (b.length() > 0 && apostrophes) b.append('\''); continue; }
            b.append(c);
            got++;
        }
        // 还不够（刚按的键结果还没回来）→ 用那个键的第一个字母
        int seen = 0;
        for (int i = 0; i < comp.length() && got < typed; i++) {
            char c = comp.charAt(i);
            if (c == '\'') continue;
            seen++;
            if (seen <= got) continue;
            b.append(c >= '2' && c <= '9' ? T9_FIRST.charAt(c - '0') : c);
            got++;
        }
        return b.toString();
    }

    private static boolean hasDigit(CharSequence s) {
        for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); if (c >= '2' && c <= '9') return true; }
        return false;
    }

    private void renderStrip() {
        if (stripBox == null) return;
        if (comp.length() > 0) { renderCands(); return; }
        stripCandMode = false;
        stripBox.removeAllViews();
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = hbox();
        row.setPadding(dp(2), 0, dp(2), 0);
        hs.addView(row);
        stripBox.addView(hs, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        if (searchMode) {
            row.addView(label("打字搜 GIF（中文英文都可以），按「搜」或 ⏎"));
            return;
        }
        stripBox.removeAllViews();
        if (money != null) { moneyStrip(); return; }
        // 下一个词联想（刚打完中文）
        if (!preds.isEmpty() && bubble == null) {
            HorizontalScrollView ps = new HorizontalScrollView(this);
            ps.setHorizontalScrollBarEnabled(false);
            LinearLayout pr = hbox();
            pr.setPadding(dp(2), 0, dp(2), 0);
            ps.addView(pr);
            for (int i = 0; i < preds.size(); i++) {
                final PinyinEngine.Cand c = preds.get(i);
                TextView t = new TextView(this);
                t.setText(tr(c.word));
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, candSize);
                t.setTextColor(i == 0 ? cAcc : cText);
                t.setPadding(dp(11), 0, dp(11), 0);
                t.setBackground(ripple(0x00000000, dp(10)));
                t.setOnClickListener(v -> { tap(); pickPred(c); });
                pr.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
            }
            stripBox.addView(ps, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
            stripBox.addView(iconBtn(R.drawable.ic_close, false, false, 20, v -> clearPreds(), null),
                    new LinearLayout.LayoutParams(dp(44), dp(40)));
            return;
        }
        // 计算器：= 答案（点了就补在算式后面，原本的算式留着）
        if (calc != null) {
            final String[] cr = calc;
            TextView chip = chip("🧮  " + cr[0] + "  =  " + cr[1], true, v -> {
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) ic.commitText(("1".equals(cr[2]) ? "" : "=") + cr[1], 1);
                calc = null;
                renderStrip();
            }, null);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            lp.setMargins(dp(3), dp(4), dp(3), dp(4));
            chip.setLayoutParams(lp);
            chip.setEllipsize(TextUtils.TruncateAt.START);
            stripBox.addView(chip);
            stripBox.addView(iconBtn(R.drawable.ic_close, false, false, 20, v -> {
                calcDismissed = cr[0] + "=" + cr[1];
                calc = null;
                renderStrip();
            }, null), new LinearLayout.LayoutParams(dp(44), dp(40)));
            return;
        }
        // 剪贴板提示泡：别台设备刚 copy 的东西，5 秒内直接点
        if (bubble != null) {
            final Cloud.Item it = bubble;
            String one = it.isImage() ? "图片 · 点一下贴上"
                    : it.isFile() ? Files.icon(it.fileName()) + " " + it.fileName() : it.content.replaceAll("\\s+", " ").trim();
            if (one.length() > 30) one = one.substring(0, 30) + "…";
            TextView chip = chip(devIcon(it.device) + " " + one, true, v -> {
                bubble = null;
                freshId = 0;
                if (it.isFile()) getFile(it, false);
                else if (it.isImage()) fetchImage(it, false); else out(it.content);
                renderStrip();
            }, null);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            lp.setMargins(dp(3), dp(4), dp(3), dp(4));
            chip.setLayoutParams(lp);
            chip.setEllipsize(TextUtils.TruncateAt.END);
            if (it.isImage()) {
                // 图片：前面放小缩图
                ImageView iv = Thumbs.view(this, dp(6), KbTheme.alpha(cText, 20));
                Thumbs.into(this, it.id, iv);
                iv.setOnClickListener(v -> chip.performClick());
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(44), dp(34));
                ilp.setMargins(dp(4), dp(5), 0, dp(5));
                stripBox.addView(iv, ilp);
            }
            stripBox.addView(chip);
            // 智能识别：电话 / 网址 / 地址 → 多一个按钮
            if (it.isText()) for (final Smart.Act a : Smart.detect(it.content)) {
                TextView ab = chip(a.label, false, v -> { bubble = null; renderStrip(); Smart.run(this, a); }, null);
                LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36));
                alp.setMargins(0, dp(4), dp(3), dp(4));
                stripBox.addView(ab, alp);
                break;
            }
            stripBox.addView(iconBtn(R.drawable.ic_close, false, false, 20, v -> { bubble = null; renderStrip(); }, null),
                    new LinearLayout.LayoutParams(dp(44), dp(40)));
            return;
        }
        // 导航条：线条图标（顺序、显示哪几个可以在设定改）
        for (String id : navItems(sp)) {
            switch (id) {
                case "clip":
                    stripBox.addView(navBtn(R.drawable.ic_clip, panel == P_CLIP, freshId != 0, v -> {
                        freshId = 0;
                        panel = panel == P_CLIP ? P_KEYS : P_CLIP;
                        renderAll();
                    }));
                    break;
                case "trans":
                    stripBox.addView(navBtn(R.drawable.ic_trans, panel == P_TRANS, false, v -> {
                        if (panel == P_TRANS) { panel = P_KEYS; } else { panel = P_TRANS; trSrc = currentText(); trOut = ""; trMsg = ""; }
                        renderAll();
                        if (panel == P_TRANS && !trSrc.trim().isEmpty()) translate();
                    }));
                    break;
                case "emoji":
                    stripBox.addView(navBtn(R.drawable.ic_emoji, panel == P_EMOJI, false, v -> { panel = panel == P_EMOJI ? P_KEYS : P_EMOJI; renderAll(); }));
                    break;
                case "gif":
                    stripBox.addView(navBtn(R.drawable.ic_gif, panel == P_GIF, false, v -> {
                        panel = panel == P_GIF ? P_KEYS : P_GIF;
                        renderAll();
                        if (panel == P_GIF && gifs.isEmpty() && gifMsg == null) loadGifs(null);
                    }));
                    break;
                case "note":
                    stripBox.addView(navBtn(R.drawable.ic_note, panel == P_PHRASE, false, v -> { panel = panel == P_PHRASE ? P_KEYS : P_PHRASE; renderAll(); }));
                    break;
                case "sym":
                    stripBox.addView(navBtn(R.drawable.ic_add, panel == P_SYM, false, v -> { panel = panel == P_SYM ? P_KEYS : P_SYM; renderAll(); }));
                    break;
                default:
            }
        }
    }

    static final String NAV_DEFAULT = "clip,trans,emoji,gif,note";
    static final String NAV_ALL = "clip,trans,emoji,gif,note,sym";

    /** 导航条要显示的按钮（照顺序，关掉的不显示） */
    static List<String> navItems(SharedPreferences sp) {
        List<String> out = new ArrayList<>();
        String off = "," + sp.getString("navOff", "sym") + ",";
        for (String id : sp.getString("navOrder", NAV_ALL).split(",")) if (!id.isEmpty() && !off.contains("," + id + ",") && !out.contains(id)) out.add(id);
        return out;
    }

    private View navBtn(int res, boolean on, boolean dot, View.OnClickListener l) {
        View v = iconBtn(res, on, dot, Math.max(16, Math.min(24, navH * 0.55f)), l, null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(navH - 8), 1f);
        lp.setMargins(dp(8), dp(4), dp(8), dp(4));
        v.setLayoutParams(lp);
        return v;
    }

    private TextView toolBtn(String label, boolean on, boolean hot, View.OnClickListener l, View.OnLongClickListener ll) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, label.equals("译") || label.equals("GIF") ? 17 : 21);
        t.setTextColor(on || hot ? cOnAcc : cText);
        t.setBackground(ripple(hot ? cAcc : on ? cAcc : 0x00000000, dp(12)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        t.setLayoutParams(lp);
        t.setOnClickListener(v -> { tap(); l.onClick(v); });
        if (ll != null) t.setOnLongClickListener(ll);
        return t;
    }

    /** 云剪贴板面板：按进来才看到 */
    // 剪贴板多选
    private boolean clipSel = false;
    private final java.util.LinkedHashSet<Long> selIds = new java.util.LinkedHashSet<>();

    private void buildClip() {
        if (cloud.ready() && !items.isEmpty()) {
            LinearLayout top = hbox();
            top.setPadding(dp(6), dp(2), dp(6), dp(2));
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView tl = label(clipSel ? (selIds.isEmpty() ? "点卡片勾选（可以选好几张图）" : "选了 " + selIds.size() + " 个") : "");
            top.addView(tl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(chip(clipSel ? "取消" : "☑ 多选", clipSel, v -> {
                tap();
                clipSel = !clipSel;
                selIds.clear();
                renderPanel();
            }, null), new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)));
            panelBox.addView(top);
        }
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        sv.addView(col);
        if (!cloud.ready()) {
            col.addView(chip("还没配对 → 点我去设定", true, v -> openSettings(), null));
        } else if (items.isEmpty()) {
            col.addView(label("云剪贴板是空的，去别台设备 copy 点东西"));
        }
        for (final Cloud.Item it : items) {
            TextView t = new TextView(this);
            String who = devIcon(it.device) + " " + (it.device == null ? "" : it.device);
            String body;
            if (it.isImage()) body = it.meta;
            else if (it.isFile()) body = Files.icon(it.fileName()) + " " + it.fileName() + "  ·  " + it.meta;
            else {
                body = it.content.trim();
                if (body.length() > 120) body = body.substring(0, 120) + "…";
            }
            t.setText(body + "\n" + who);
            t.setMaxLines(3);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14 * fontPct / 100f);
            t.setTextColor(cText);
            t.setPadding(dp(12), dp(8), dp(12), dp(8));
            t.setBackground(ripple(cKey, dp(12)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(4), dp(3), dp(4), dp(3));
            t.setLayoutParams(lp);
            final boolean on = selIds.contains(it.id);
            if (clipSel && on) t.setText("✓ " + t.getText());
            t.setOnClickListener(v -> {
                tap();
                if (clipSel) {
                    if (it.isFile()) { Toast.makeText(this, "文件不能多选，点一下就存到下载", Toast.LENGTH_SHORT).show(); return; }
                    if (!selIds.remove(it.id)) selIds.add(it.id);
                    renderPanel();
                    return;
                }
                if (it.isFile()) getFile(it, false);
                else if (it.isImage()) fetchImage(it, false); else out(it.content);
            });
            if (clipSel && on) t.setBackground(ripple(KbTheme.alpha(cAcc, 40), dp(12)));
            if (it.isImage()) {
                // 图片：左边直接放缩图，右边大小、谁发的
                LinearLayout wrap = hbox();
                wrap.setLayoutParams(t.getLayoutParams());
                wrap.setBackground(ripple(clipSel && on ? KbTheme.alpha(cAcc, 40) : cKey, dp(12)));
                wrap.setPadding(dp(6), dp(6), 0, dp(6));
                wrap.setGravity(Gravity.CENTER_VERTICAL);
                ImageView iv = Thumbs.view(this, dp(8), KbTheme.alpha(cText, 20));
                Thumbs.into(this, it.id, iv);
                iv.setOnClickListener(v -> t.performClick());
                iv.setOnLongClickListener(v -> t.performLongClick());
                wrap.addView(iv, new LinearLayout.LayoutParams(dp(96), dp(72)));
                t.setBackground(ripple(0x00000000, dp(12)));
                t.setLayoutParams(new LinearLayout.LayoutParams(0, dp(72), 1f));
                t.setGravity(Gravity.CENTER_VERTICAL);
                wrap.addView(t);
                if (!clipSel) {
                    // ⬇ 直接存进相册
                    wrap.addView(iconBtn(R.drawable.ic_download, false, false, 22, v -> { tap(); fetchImage(it, true); }, null),
                            new LinearLayout.LayoutParams(dp(48), dp(72)));
                }
                t.setTag(wrap);
            }
            List<Smart.Act> acts = it.isText() ? Smart.detect(it.content) : new ArrayList<>();
            if (!acts.isEmpty()) {
                // 有电话 / 网址 / 地址 → 卡片下面多一排按钮
                LinearLayout wrap = new LinearLayout(this);
                wrap.setOrientation(LinearLayout.VERTICAL);
                wrap.setLayoutParams(t.getLayoutParams());
                wrap.setBackground(ripple(clipSel && on ? KbTheme.alpha(cAcc, 40) : cKey, dp(12)));
                t.setBackground(ripple(0x00000000, dp(12)));
                t.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                wrap.addView(t);
                LinearLayout ar = hbox();
                ar.setPadding(dp(8), 0, 0, dp(4));
                for (final Smart.Act a : acts) {
                    TextView ab = chip(a.label, false, v -> { tap(); Smart.run(this, a); }, null);
                    LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
                    alp.setMargins(0, 0, dp(6), 0);
                    ar.addView(ab, alp);
                }
                wrap.addView(ar);
                t.setTag(wrap);
            }
            t.setOnLongClickListener(v -> {
                if (clipSel) return false;
                if (it.isFile()) getFile(it, true);
                else if (it.isImage()) fetchImage(it, true);
                else { putLocalClip(it.content); Toast.makeText(this, "放进手机剪贴板了", Toast.LENGTH_SHORT).show(); }
                return true;
            });
            col.addView(t.getTag() instanceof View ? (View) t.getTag() : t);
        }
        panelBox.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        if (clipSel) {
            LinearLayout br = hbox();
            br.setPadding(dp(4), dp(2), dp(4), dp(2));
            int imgs = 0;
            for (Cloud.Item x : items) if (selIds.contains(x.id) && x.isImage()) imgs++;
            final int nImg = imgs;
            TextView paste = chip(selIds.isEmpty() ? "贴上" : "贴上 " + selIds.size() + " 个", true, v -> { tap(); pasteSelected(false); }, null);
            br.addView(paste, new LinearLayout.LayoutParams(0, dp(40), 1f));
            if (nImg > 0) {
                TextView share = chip("分享 " + nImg + " 张…", false, v -> { tap(); pasteSelected(true); }, null);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, dp(40), 1f);
                slp.setMargins(dp(6), 0, 0, 0);
                br.addView(share, slp);
                TextView save = chip("⬇ 存 " + nImg + " 张", false, v -> { tap(); saveSelected(); }, null);
                LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(0, dp(40), 1f);
                vlp.setMargins(dp(6), 0, 0, 0);
                br.addView(save, vlp);
            }
            panelBox.addView(br);
            return;
        }
        panelBox.addView(bottomRow(label("点 = 贴上 · ⬇ = 存相册 · 长按文字 = 放进剪贴板 · 文件点 = 存到下载")));
    }

    /** 多选里的图片全部存进相册（Pictures/飞贴） */
    private void saveSelected() {
        final List<Cloud.Item> imgs = new ArrayList<>();
        for (Long id : selIds) for (Cloud.Item x : items) if (x.id == id && x.isImage()) { imgs.add(x); break; }
        clipSel = false;
        selIds.clear();
        renderPanel();
        if (imgs.isEmpty()) return;
        setStatus("存相册中… 0/" + imgs.size(), false);
        bg.execute(() -> {
            int ok = 0;
            String err = null;
            for (Cloud.Item it : imgs) {
                try {
                    Object[] r = cloud.blob(it.id);
                    String mime = (String) r[0];
                    Img.saveToGallery(this, (byte[]) r[1], mime, "feitie_img" + it.id + "." + Img.ext(mime));
                    ok++;
                    final int n = ok;
                    main.post(() -> setStatus("存相册中… " + n + "/" + imgs.size(), false));
                } catch (Exception e) { err = e.getMessage(); }
            }
            final int fok = ok;
            final String fe = err;
            main.post(() -> {
                if (fe != null && fok == 0) setStatus("✗ 存不到：" + fe, true);
                else {
                    setStatus("✓ " + fok + " 张存进相册 Pictures/飞贴" + (fe != null ? "（有几张失败）" : ""), false);
                    Toast.makeText(this, "✓ " + fok + " 张存进相册", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    /**
     * 多选的一起贴：文字先（一行一个），图片一张一张打进去。
     * share = 用分享菜单一次给 WhatsApp / Telegram 等（几乎每个 app 都收）。
     */
    private void pasteSelected(boolean share) {
        if (selIds.isEmpty()) { Toast.makeText(this, "先点卡片勾选", Toast.LENGTH_SHORT).show(); return; }
        final List<Cloud.Item> pick = new ArrayList<>();
        for (Long id : selIds) for (Cloud.Item x : items) if (x.id == id) { pick.add(x); break; }
        clipSel = false;
        selIds.clear();
        StringBuilder txt = new StringBuilder();
        final List<Cloud.Item> imgs = new ArrayList<>();
        for (Cloud.Item x : pick) {
            if (x.isImage()) imgs.add(x);
            else if (x.isText()) { if (txt.length() > 0) txt.append('\n'); txt.append(x.content); }
        }
        if (!share && txt.length() > 0) out(txt.toString());
        panel = P_KEYS;
        renderAll();
        if (imgs.isEmpty()) return;
        setStatus("图片下载中… 0/" + imgs.size(), false);
        bg.execute(() -> {
            final List<File> fs = new ArrayList<>();
            final List<String> mimes = new ArrayList<>();
            try {
                for (Cloud.Item it : imgs) {
                    Object[] r = cloud.blob(it.id);
                    String mime = (String) r[0];
                    fs.add(Img.shareFile(this, "img" + it.id + "." + Img.ext(mime), (byte[]) r[1]));
                    mimes.add(mime);
                    final int n = fs.size();
                    main.post(() -> setStatus("图片下载中… " + n + "/" + imgs.size(), false));
                }
            } catch (Exception e) {
                main.post(() -> setStatus("✗ 图片：" + e.getMessage(), true));
                return;
            }
            main.post(() -> {
                if (share) { shareImages(fs); return; }
                insertSeq(fs, mimes, 0);
            });
        });
    }

    /** 一张一张 commitContent；第一张就不收 → 改放剪贴板，提示用分享 */
    private void insertSeq(List<File> fs, List<String> mimes, int i) {
        if (i >= fs.size()) { setStatus("✓ 贴了 " + fs.size() + " 张图", false); return; }
        if (!insertContent(fs.get(i), mimes.get(i), null)) {
            try {
                ClipData cd = ClipData.newUri(getContentResolver(), "飞贴图片", Img.uriOf(fs.get(i)));
                for (int k = i + 1; k < fs.size(); k++) cd.addItem(new ClipData.Item(Img.uriOf(fs.get(k))));
                cloud.setLastLocal("img:" + Img.uriOf(fs.get(i)));
                cm.setPrimaryClip(cd);
            } catch (Exception ignored) { }
            Toast.makeText(this, "这个 app 不收键盘图片 → 用多选里的「分享」比较稳（已放进剪贴板）", Toast.LENGTH_LONG).show();
            setStatus("● 已同步 · " + cloud.device(), false);
            return;
        }
        main.postDelayed(() -> insertSeq(fs, mimes, i + 1), 450);
    }

    /** 分享菜单：一次把几张图交给别的 app */
    private void shareImages(List<File> fs) {
        ArrayList<Uri> us = new ArrayList<>();
        for (File f : fs) us.add(Img.uriOf(f));
        Intent si = new Intent(us.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
        si.setType("image/*");
        if (us.size() == 1) si.putExtra(Intent.EXTRA_STREAM, us.get(0));
        else si.putParcelableArrayListExtra(Intent.EXTRA_STREAM, us);
        ClipData cd = ClipData.newUri(getContentResolver(), "飞贴图片", us.get(0));
        for (int k = 1; k < us.size(); k++) cd.addItem(new ClipData.Item(us.get(k)));
        si.setClipData(cd);
        si.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Intent ch = Intent.createChooser(si, "把 " + us.size() + " 张图发到…");
        ch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(ch); setStatus("● 已同步 · " + cloud.device(), false); }
        catch (Exception e) { setStatus("✗ 分享不了：" + e.getMessage(), true); }
    }

    /** 打拼音时的候选条：格子只做一次，之后只换字 */
    private void renderCands() {
        if (!stripCandMode) {
            stripBox.removeAllViews();
            candViews.clear();
            candScroll = new HorizontalScrollView(this);
            candScroll.setHorizontalScrollBarEnabled(false);
            candRow = hbox();
            candRow.setPadding(dp(2), 0, dp(2), 0);
            candScroll.addView(candRow);
            stripBox.addView(candScroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
            candMore = smallBtn("▾", v -> {
                panel = panel == P_MORE ? P_KEYS : P_MORE;
                if (panel == P_MORE) ensureFresh();
                renderCands();
                renderPanel();
            });
            candMore.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            candMore.setLayoutParams(new LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.MATCH_PARENT));
            stripBox.addView(candMore);
            stripCandMode = true;
        }
        PinyinEngine e = Dict.peek();
        boolean loading = e == null || !e.isLoaded();
        int n = loading ? 1 : Math.max(1, Math.min(cands.size(), 15));
        while (candViews.size() < n) {
            TextView t = new TextView(this);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setPadding(dp(11), 0, dp(11), 0);
            t.setBackground(ripple(0x00000000, dp(10)));
            t.setOnClickListener(v -> {
                Object tag = v.getTag();
                int i = tag instanceof Integer ? (Integer) tag : -1;
                if (i >= 0 && i < cands.size()) { tap(); pick(cands.get(i)); }
            });
            candRow.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
            candViews.add(t);
        }
        for (int i = 0; i < candViews.size(); i++) {
            TextView t = candViews.get(i);
            if (i >= n) { t.setVisibility(View.GONE); continue; }
            t.setVisibility(View.VISIBLE);
            if (loading || cands.isEmpty()) {
                t.setText(loading ? "词库载入中…" : "（没有候选，⏎ 直接打字母）");
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                t.setTextColor(cText2);
                t.setTag(-1);
            } else {
                t.setText(tr(candLabel(cands.get(i))));
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, candSize);
                t.setTextColor(i == 0 ? cAcc : cText);
                t.setTag(i);
            }
        }
        candMore.setVisibility(cands.size() > 5 ? View.VISIBLE : View.GONE);
        candMore.setText(panel == P_MORE ? "▴" : "▾");
        candScroll.scrollTo(0, 0);
    }

    private static String candLabel(PinyinEngine.Cand c) {
        if (EMO.equals(c.py)) return c.word;
        if (!c.py.isEmpty()) return c.word;
        String one = c.word.replace(CURSOR, "").replaceAll("\\s+", " ").trim();   // 快捷短语
        return "📝 " + (one.length() > 14 ? one.substring(0, 14) + "…" : one);
    }

    private void renderPanel() {
        if (panelBox == null) return;
        keyH = useT9() || useNum9() ? keyH9 : keyH26;   // 9 键 / 26 键各用自己的高度
        panelBox.removeAllViews();
        int h = panelHeight();
        if (panelBox.getLayoutParams() != null && panelBox.getLayoutParams().height != h) {
            panelBox.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, h));
        }
        switch (panel) {
            case P_EMOJI: buildEmoji(); break;
            case P_GIF: buildGif(); break;
            case P_MORE: buildMore(); break;
            case P_PHRASE: buildPhrases(); break;
            case P_TRANS: buildTrans(); break;
            case P_SYM: buildSym(); break;
            case P_CLIP: buildClip(); break;
            default:
                if (useT9()) buildT9();
                else if (useNum9()) buildNum9();
                else buildKeys();
        }
    }

    // =================================================================
    // 26 键
    // =================================================================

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
            {"[", "]", "{", "}", "€", "£", "°", "•", "…"},
            {"×", "÷", "✓", "¿", "¡", "RM", "%"}};

    private void buildKeys() {
        String[][] L = layer == 0 ? LETTERS : layer == 1 ? SYM1 : SYM2;
        if (layer == 0 && numRow) {
            LinearLayout nr = charRow(SYM1[0], 0);
            for (int i = 0; i < nr.getChildCount(); i++) {
                View k = nr.getChildAt(i);
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) k.getLayoutParams();
                lp.height = dp(numRowH());
                lp.setMargins(halfGap(), dp(3), halfGap(), dp(3));
                if (k instanceof TextView) ((TextView) k).setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.min(18, 8 + numRowH() / 5f) * fontPct / 100f);
            }
            panelBox.addView(nr);
        }
        panelBox.addView(charRow(L[0], 0));
        panelBox.addView(charRow(L[1], layer == 0 ? 0.3f : 0));

        LinearLayout r3 = row();
        if (layer == 0) {
            KeyView sh = key("", 1.5f, true);
            if (shift > 0) sh.setBackground(ripple(cAcc, dp(7)));
            setIcon(sh, shift == 2 ? R.drawable.ic_capslock : R.drawable.ic_shift, shift > 0 ? cOnAcc : cText);
            sh.setOnClickListener(v -> { tap(); onShift(); });
            r3.addView(sh);
        } else {
            KeyView sw = key(layer == 1 ? "=\\<" : "?123", 1.5f, true);
            sw.setOnClickListener(v -> { tap(); layer = layer == 1 ? 2 : 1; renderPanel(); });
            r3.addView(sw);
        }
        for (String s : L[2]) r3.addView(charKey(s, 1f));
        r3.addView(deleteKey(1.5f));
        panelBox.addView(r3);

        LinearLayout r4 = row();
        KeyView mode = key(layer == 0 ? "?123" : "ABC", 1.4f, true);
        mode.setOnClickListener(v -> { tap(); layer = layer == 0 ? 1 : 0; renderPanel(); });
        r4.addView(mode);
        if (layer != 0) {
            KeyView more = key("更多", 1.2f, true);
            more.setOnClickListener(v -> { tap(); panel = P_SYM; renderAll(); });
            r4.addView(more);
        }
        r4.addView(longKey(","));
        r4.addView(spaceKey(zh ? "拼音 · 26键" : "English", layer != 0 ? 3.3f : 4.5f));
        r4.addView(longKey("."));
        r4.addView(langKey(1.1f));
        r4.addView(enterKey(1.5f));
        panelBox.addView(r4);
    }

    private LinearLayout charRow(String[] keys, float sidePad) {
        LinearLayout r = row();
        if (sidePad > 0) r.addView(spacer(sidePad));
        for (String s : keys) r.addView(charKey(s, 1f));
        if (sidePad > 0) r.addView(spacer(sidePad));
        return r;
    }

    private String shown(String sym) {
        if (!zh) return sym;
        if (sym.equals("\"")) return "“”";
        String z = ZH_PUNCT.get(sym);
        return z != null ? z : sym;
    }

    private KeyView charKey(final String s, float w) {
        final boolean letter = layer == 0 && s.length() == 1 && Character.isLetter(s.charAt(0));
        String lbl = letter ? (shift > 0 ? s.toUpperCase() : s) : shown(s);
        KeyView t = key(lbl, w, false);
        t.preview = lbl;
        final String alt = layer == 0 ? DOWN.get(s) : null;
        if (alt != null) t.hint = shown(alt);
        t.setOnTouchListener(swipe(() -> { if (letter) onLetter(s); else onSymbol(s); },
                alt == null ? null : () -> onSymbol(alt)));
        return t;
    }

    /** 「，」「。」：点 = 打出来；往下滑 = ！？；长按 = 跳出一排标点，滑过去放开 */
    private KeyView longKey(final String s) {
        final KeyView t = charKey(s, 1f);
        final String[] opts = s.equals(",")
                ? (zh ? new String[]{"，", "、", "；", "：", "…"} : new String[]{",", ";", ":", "'", "\""})
                : (zh ? new String[]{"。", "？", "！", "……", "·"} : new String[]{".", "?", "!", "…", "-"});
        final View.OnTouchListener base = swipe(() -> onSymbol(s), () -> onSymbol(DOWN.get(s)));
        final Runnable showLong = () -> { hidePreview(); showLongPop(t, opts); };
        t.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    main.postDelayed(showLong, 380);
                    return base.onTouch(v, e);
                case MotionEvent.ACTION_MOVE:
                    if (longOpts != null) { moveLongPop(e.getRawX()); return true; }
                    return base.onTouch(v, e);
                case MotionEvent.ACTION_UP:
                    main.removeCallbacks(showLong);
                    if (longOpts != null) {
                        v.setPressed(false);
                        String pick = longOpts[longSel];
                        hideLongPop();
                        onSymbolLiteral(pick);
                        countSym(pick);
                        return true;
                    }
                    return base.onTouch(v, e);
                default:
                    main.removeCallbacks(showLong);
                    hideLongPop();
                    return base.onTouch(v, e);
            }
        });
        return t;
    }

    private void showLongPop(View key, String[] opts) {
        if (frame == null) return;
        if (longPop == null) {
            longPop = new LinearLayout(this);
            longPop.setOrientation(LinearLayout.HORIZONTAL);
            longPop.setElevation(dp(8));
            frame.addView(longPop, new android.widget.FrameLayout.LayoutParams(-2, -2));
        }
        longPop.removeAllViews();
        longPop.setBackground(roundBg(theme.key | 0xFF000000, dp(12)));
        longOpts = opts;
        longSel = 0;
        int w = dp(46), h = (int) (key.getHeight() * 1.15f);
        for (String o : opts) {
            TextView tv = new TextView(this);
            tv.setText(o);
            tv.setGravity(Gravity.CENTER);
            tv.setTextColor(cText);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20 * fontPct / 100f);
            longPop.addView(tv, new LinearLayout.LayoutParams(w, h));
        }
        int[] a = new int[2], b = new int[2];
        key.getLocationInWindow(a);
        frame.getLocationInWindow(b);
        float x = a[0] - b[0] + key.getWidth() / 2f - w / 2f;          // 第一个选项对准手指
        x = Math.max(dp(4), Math.min(x, frame.getWidth() - w * opts.length - dp(4)));
        longPop.setX(x);
        longPop.setY(Math.max(0, a[1] - b[1] - h - dp(6)));
        longPop.setVisibility(View.VISIBLE);
        paintLongPop();
    }

    private void moveLongPop(float rawX) {
        if (longPop == null || longOpts == null) return;
        int[] p = new int[2];
        longPop.getLocationOnScreen(p);
        int i = (int) ((rawX - p[0]) / dp(46));
        i = Math.max(0, Math.min(longOpts.length - 1, i));
        if (i != longSel) { longSel = i; paintLongPop(); }
    }

    private void paintLongPop() {
        for (int i = 0; i < longPop.getChildCount(); i++) {
            TextView tv = (TextView) longPop.getChildAt(i);
            boolean on = i == longSel;
            tv.setBackground(on ? roundBg(cAcc, dp(10)) : null);
            tv.setTextColor(on ? cOnAcc : cText);
        }
    }

    private void hideLongPop() {
        longOpts = null;
        if (longPop != null) longPop.setVisibility(View.GONE);
    }

    private GradientDrawable roundBg(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(r);
        return g;
    }

    /** 点 = tapAction；往下滑 = downAction */
    private View.OnTouchListener swipe(final Runnable tapAction, final Runnable downAction) {
        final float[] y0 = new float[1];
        return (v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    y0[0] = e.getRawY();
                    v.setPressed(true);
                    tap();
                    showPreview(v, null);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (downAction != null && v instanceof KeyView && ((KeyView) v).hint != null)
                        showPreview(v, e.getRawY() - y0[0] > dp(20) ? ((KeyView) v).hint : null);   // 往下滑 → 泡泡变成标点
                    return true;
                case MotionEvent.ACTION_UP:
                    v.setPressed(false);
                    hidePreview();
                    if (downAction != null && e.getRawY() - y0[0] > dp(20)) downAction.run();
                    else tapAction.run();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    hidePreview();
                    return true;
            }
            return true;
        };
    }

    private KeyView deleteKey(float w) {
        KeyView del = key("", w, true);
        setIcon(del, R.drawable.ic_backspace, cText);
        del.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    tap();
                    onDelete();
                    main.postDelayed(repeatDel, 400);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    main.removeCallbacks(repeatDel);
                    return true;
            }
            return true;
        });
        return del;
    }

    /** 空白键：点 = 空格 / 选第一个；左右滑 = 移光标 */
    private KeyView spaceKey(String label, float w) {
        KeyView space = key(label, w, false);
        space.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12 * fontPct / 100f);
        space.setTextColor(KbTheme.alpha(cText2, 70));
        spaceView = space;
        final float[] x0 = new float[1];
        final boolean[] moved = new boolean[1];
        space.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    x0[0] = e.getRawX();
                    moved[0] = false;
                    v.setPressed(true);
                    tap();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (comp.length() > 0 || searchMode) return true;
                    int step = dp(12);
                    float dx = e.getRawX() - x0[0];
                    while (Math.abs(dx) >= step) {
                        sendDownUpKeyEvents(dx > 0 ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT);
                        x0[0] += dx > 0 ? step : -step;
                        dx = e.getRawX() - x0[0];
                        if (!moved[0]) { moved[0] = true; v.setPressed(false); }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    v.setPressed(false);
                    if (!moved[0]) onSpace();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    return true;
            }
            return true;
        });
        return space;
    }

    private KeyView emojiKey(float w) {
        KeyView emo = key("😊", w, true);
        emo.setOnClickListener(v -> { tap(); if (comp.length() > 0) commitRaw(); panel = P_EMOJI; renderAll(); });
        return emo;
    }

    /** 中/英；长按 = 9 键 ⇄ 26 键 */
    private KeyView langKey(float w) {
        KeyView lang = key(zh ? "中" : "英", w, true);
        if (zh) lang.setTextColor(cAcc);
        lang.setOnClickListener(v -> {
            tap();
            if (comp.length() > 0) commitRaw();
            zh = !zh;
            cloud.setZhMode(zh);
            renderAll();
            flashSpace();
        });
        lang.setOnLongClickListener(v -> { toggleLayout(); return true; });
        return lang;
    }

    private void toggleLayout() {
        if (comp.length() > 0) commitRaw();
        t9 = !t9;
        sp.edit().putString("layout", t9 ? "9" : "26").apply();
        if (t9 && !zh) { zh = true; cloud.setZhMode(true); }
        renderAll();
        flashSpace();
    }

    /** 切换模式时空白键闪一下，一眼看到现在是什么 */
    private void flashSpace() {
        final TextView sv = spaceView;
        if (sv == null) return;
        sv.setTextColor(cAcc);
        sv.setScaleX(1.08f);
        sv.setScaleY(1.08f);
        sv.animate().scaleX(1f).scaleY(1f).setDuration(260).start();
        main.postDelayed(() -> sv.setTextColor(KbTheme.alpha(cText2, 70)), 700);
    }

    private KeyView enterKey(float w) {
        KeyView enter = key("", w, true);
        enter.setBackground(ripple(cAcc, dp(7)));
        setIcon(enter, searchMode ? R.drawable.ic_search : R.drawable.ic_return, cOnAcc);
        enter.setOnClickListener(v -> { tap(); onEnter(); });
        return enter;
    }

    // =================================================================
    // 9 键（中文）
    // =================================================================

    private static final String[][] T9_KEYS = {
            {"1", "分词"}, {"2", "ABC"}, {"3", "DEF"},
            {"4", "GHI"}, {"5", "JKL"}, {"6", "MNO"},
            {"7", "PQRS"}, {"8", "TUV"}, {"9", "WXYZ"}};
    private static final String[] T9_PUNCT = {"，", "。", "？", "！", "、", "：", "；", "～", "…", "“", "”", "（", "）"};

    private void buildT9() {
        int rh = rowH();
        LinearLayout top = hbox();
        top.setGravity(Gravity.TOP);

        // 左：没打字 = 标点（可以在设定改）；打了数字 = 拼音选项
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(cFunc);
        sbg.setCornerRadius(dp(7));
        sv.setBackground(sbg);
        t9Col = new LinearLayout(this);
        t9Col.setOrientation(LinearLayout.VERTICAL);
        sv.addView(t9Col);
        fillT9Col();
        LinearLayout.LayoutParams lpL = new LinearLayout.LayoutParams(0, dp(3 * rh) - dp(8), 0.8f);
        lpL.setMargins(halfGap(), dp(4), halfGap(), dp(4));
        top.addView(sv, lpL);

        // 中：3×3
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        for (int r = 0; r < 3; r++) {
            LinearLayout rr = row();
            for (int c = 0; c < 3; c++) {
                final String[] k = T9_KEYS[r * 3 + c];
                KeyView kv = key(k[1], 1f, false);
                kv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17 * fontPct / 100f);
                kv.hint = k[0];
                kv.setOnTouchListener(swipe(() -> onT9(k[0]), () -> onSymbol(k[0])));
                rr.addView(kv);
            }
            mid.addView(rr);
        }
        top.addView(mid, new LinearLayout.LayoutParams(0, dp(3 * rh), 3.4f));

        // 右：删除、重输、回车
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.addView(wrapRow(deleteKey(1f)));
        KeyView clr = key("重输", 1f, true);
        clr.setOnClickListener(v -> { tap(); clearAll(); });
        right.addView(wrapRow(clr));
        KeyView full = key("全键", 1f, true);
        full.setOnClickListener(v -> { tap(); toggleLayout(); });
        right.addView(wrapRow(full));
        top.addView(right, new LinearLayout.LayoutParams(0, dp(3 * rh), 1.15f));
        panelBox.addView(top, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3 * rh)));

        LinearLayout r4 = row();
        KeyView mode = key("?123", 1.3f, true);
        mode.setOnClickListener(v -> { tap(); if (comp.length() > 0) commitRaw(); layer = 1; renderAll(); });
        r4.addView(mode);
        r4.addView(spaceKey("拼音 · 9键", 4f));
        r4.addView(langKey(1.1f));
        r4.addView(enterKey(1.4f));
        panelBox.addView(r4);
    }

    private static final String[] NUM9_SIDE = {"+", "-", "*", "/", "%", "=", "(", ")", "@", "#", ":", ",", "RM", "$"};

    /** 9 键的数字键盘：左边常用符号，中间 1-9，下面 0 */
    private void buildNum9() {
        int rh = rowH();
        LinearLayout top = hbox();
        top.setGravity(Gravity.TOP);

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(cFunc);
        sbg.setCornerRadius(dp(7));
        sv.setBackground(sbg);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        sv.addView(col);
        for (final String p : NUM9_SIDE) col.addView(colItem(p, false, v -> { tap(); onSymbolLiteral(p); }));
        LinearLayout.LayoutParams lpL = new LinearLayout.LayoutParams(0, dp(3 * rh) - dp(8), 0.8f);
        lpL.setMargins(halfGap(), dp(4), halfGap(), dp(4));
        top.addView(sv, lpL);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        for (int r = 0; r < 3; r++) {
            LinearLayout rr = row();
            for (int c = 0; c < 3; c++) {
                final String d = String.valueOf(r * 3 + c + 1);
                KeyView kv = key(d, 1f, false);
                kv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22 * fontPct / 100f);
                kv.setOnClickListener(v -> { tap(); onSymbolLiteral(d); });
                rr.addView(kv);
            }
            mid.addView(rr);
        }
        top.addView(mid, new LinearLayout.LayoutParams(0, dp(3 * rh), 3.4f));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.addView(wrapRow(deleteKey(1f)));
        KeyView dot = key(".", 1f, true);
        dot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22 * fontPct / 100f);
        dot.setOnClickListener(v -> { tap(); onSymbolLiteral("."); });
        right.addView(wrapRow(dot));
        KeyView sym = key("符号", 1f, true);
        sym.setOnClickListener(v -> { tap(); panel = P_SYM; renderAll(); });
        right.addView(wrapRow(sym));
        top.addView(right, new LinearLayout.LayoutParams(0, dp(3 * rh), 1.15f));
        panelBox.addView(top, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3 * rh)));

        LinearLayout r4 = row();
        KeyView back = key("返回", 1.3f, true);
        back.setOnClickListener(v -> { tap(); layer = 0; renderAll(); });
        r4.addView(back);
        KeyView zero = key("0", 2.2f, false);
        zero.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22 * fontPct / 100f);
        zero.setOnClickListener(v -> { tap(); onSymbolLiteral("0"); });
        r4.addView(zero);
        r4.addView(spaceKey("空格", 1.8f));
        r4.addView(enterKey(1.4f));
        panelBox.addView(r4);
    }

    private void fillT9Col() {
        if (t9Col == null) return;
        t9Col.removeAllViews();
        List<String> opts = comp.length() > lockedLen() ? t9Opts : new ArrayList<>();
        if (!opts.isEmpty()) {
            for (final String o : opts) t9Col.addView(colItem(o, true, v -> { tap(); lockSyllable(o); }));
        } else {
            for (final String p : t9Punct()) t9Col.addView(colItem(p, false, v -> { tap(); onSymbolLiteral(p); }));
        }
        if (t9Col.getParent() instanceof ScrollView) ((ScrollView) t9Col.getParent()).scrollTo(0, 0);
    }

    private List<String> t9Punct() {
        String raw = sp.getString("t9punct", "").trim();
        if (raw.isEmpty()) return Arrays.asList(T9_PUNCT);
        List<String> out = new ArrayList<>();
        for (String x : raw.split("\\s+")) if (!x.isEmpty()) out.add(x);
        return out.isEmpty() ? Arrays.asList(T9_PUNCT) : out;
    }

    private LinearLayout wrapRow(View v) {
        LinearLayout r = row();
        r.addView(v);
        return r;
    }

    private TextView colItem(String text, boolean pinyin, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, (pinyin ? 15 : 18) * fontPct / 100f);
        t.setTextColor(pinyin ? cAcc : cText);
        t.setBackground(ripple(0x00000000, dp(6)));
        t.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(keyH * 0.8f)));
        t.setOnClickListener(l);
        return t;
    }

    /** 前面已经确定成字母的长度（9 键选了拼音之后） */
    private int lockedLen() {
        int i = 0;
        while (i < comp.length()) {
            char c = comp.charAt(i);
            if ((c >= 'a' && c <= 'z') || c == '\'') i++;
            else break;
        }
        return i;
    }

    private void lockSyllable(String py) {
        String before = comp.toString();
        int lock = lockedLen();
        int end = Math.min(comp.length(), lock + py.length());
        comp.replace(lock, end, py + "'");
        lockStack.add(new String[]{before, comp.toString()});
        updateComp();
    }

    private void onT9(String d) {
        if (d.equals("1")) {
            if (comp.length() > 0) { comp.append('\''); updateComp(); }
            else out("1");
            return;
        }
        comp.append(d);
        updateComp();
    }

    // =================================================================
    // 按键动作
    // =================================================================

    private void onLetter(String s) {
        boolean up = shift > 0;
        if (zh && !up) {
            comp.append(s);
            updateComp();
        } else {
            if (comp.length() > 0) commitRaw();
            out(up ? s.toUpperCase() : s);
        }
        if (shift == 1) { shift = 0; autoShifted = false; renderPanel(); }
    }

    private void onSymbol(String s) {
        if (comp.length() > 0) {
            if (s.equals("'")) { comp.append('\''); updateComp(); return; }
            pickFirstOrRaw();
        }
        String o = s;
        if (zh) {
            if (s.equals("\"")) { o = openQuote ? "“" : "”"; openQuote = !openQuote; }
            else if (ZH_PUNCT.containsKey(s)) o = ZH_PUNCT.get(s);
        }
        out(o);
    }

    /** 已经是全角的标点，直接打（9 键左边那排） */
    private void onSymbolLiteral(String s) {
        if (comp.length() > 0) pickFirstOrRaw();
        out(s);
    }

    private void onSpace() {
        if (comp.length() > 0) { pickFirstOrRaw(); return; }
        long now = System.currentTimeMillis();
        if (!zh && dblSpace && !searchMode && now - lastSpaceAt < 700) {   // 两下空白 → 句号
            InputConnection ic = getCurrentInputConnection();
            CharSequence b = ic == null ? null : ic.getTextBeforeCursor(2, 0);
            if (b != null && b.length() == 2 && b.charAt(1) == ' ' && Character.isLetterOrDigit(b.charAt(0))) {
                ic.deleteSurroundingText(1, 0);
                ic.commitText(". ", 1);
                lastSpaceAt = 0;
                return;
            }
        }
        lastSpaceAt = now;
        out(" ");
    }

    /** 英文模式：句子开头自动大写（跟着输入框自己的设定） */
    private void updateAutoCap() {
        if (zh || !autoCap || searchMode || comp.length() > 0 || layer != 0 || shift == 2) return;
        InputConnection ic = getCurrentInputConnection();
        EditorInfo ei = getCurrentInputEditorInfo();
        if (ic == null || ei == null) return;
        boolean want = ei.inputType != 0 && ic.getCursorCapsMode(ei.inputType) != 0;
        if (want && shift == 0) { shift = 1; autoShifted = true; renderPanel(); }
        else if (!want && shift == 1 && autoShifted) { shift = 0; autoShifted = false; renderPanel(); }
    }

    private void onEnter() {
        if (comp.length() > 0) { commitRaw(); return; }
        clearPreds();
        if (searchMode) { runGifSearch(); return; }
        EditorInfo ei = getCurrentInputEditorInfo();
        boolean noAction = ei == null
                || (ei.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
                || (ei.inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        if (noAction || !sendDefaultEditorAction(true)) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
    }

    private void onDelete() {
        if (comp.length() > 0) {
            // 9 键刚在左栏选了拼音（之后没再打）→ 按删除 = 取消那次选择，数字回来
            if (!lockStack.isEmpty() && comp.toString().equals(lockStack.get(lockStack.size() - 1)[1])) {
                String[] last = lockStack.remove(lockStack.size() - 1);
                comp.setLength(0);
                comp.append(last[0]);
                updateComp();
                return;
            }
            if (!picks.isEmpty()) {          // 选了几个词又按删除 = 取消最后一个选词
                comp.insert(0, pickRaw.remove(pickRaw.size() - 1));
                picks.remove(picks.size() - 1);
            } else {
                comp.deleteCharAt(comp.length() - 1);
            }
            updateComp();
            return;
        }
        clearPreds();
        if (searchMode) {
            if (searchBuf.length() > 0) {
                int cp = searchBuf.codePointBefore(searchBuf.length());
                searchBuf.setLength(searchBuf.length() - Character.charCount(cp));
                renderHead();
            }
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        CharSequence sel = ic.getSelectedText(0);
        if (sel != null && sel.length() > 0) ic.commitText("", 1);
        else sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL);
    }

    private void onShift() {
        long now = System.currentTimeMillis();
        if (shift == 0) shift = 1;
        else if (shift == 1 && now - lastShiftTap < 350) shift = 2;
        else shift = 0;
        lastShiftTap = now;
        renderPanel();
    }

    /** 打出去：GIF 搜索时进搜索框，其他时候进 app */
    private void out(String s) {
        clearPreds();
        if (searchMode) {
            searchBuf.append(s.replace(CURSOR, ""));
            renderHead();
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) commitAt(ic, s);
    }

    static final String CURSOR = "\u2063";

    /** 送字；有 {光标} 记号就把光标停在那里 */
    private static void commitAt(InputConnection ic, String s) {
        int k = s.indexOf(CURSOR);
        if (k < 0) { ic.commitText(s, 1); return; }
        String a = s.substring(0, k), b = s.substring(k + 1).replace(CURSOR, "");
        ic.beginBatchEdit();
        ic.commitText(a, 1);
        if (!b.isEmpty()) ic.commitText(b, 0);   // 0 = 光标放在这段前面
        ic.endBatchEdit();
    }

    /** 快捷短语的变量：{日期} {date} {时间} {星期} {明天} {剪贴板} {光标} */
    private String expand(String s) {
        if (s == null || s.indexOf('{') < 0) return s;
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        java.time.LocalDate d = now.toLocalDate(), tm = d.plusDays(1);
        String[] wk = {"星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"};
        String r = s.replace("{日期}", d.getYear() + "年" + d.getMonthValue() + "月" + d.getDayOfMonth() + "日")
                .replace("{date}", d.toString())
                .replace("{时间}", String.format("%02d:%02d", now.getHour(), now.getMinute()))
                .replace("{time}", String.format("%02d:%02d", now.getHour(), now.getMinute()))
                .replace("{星期}", wk[d.getDayOfWeek().getValue() - 1])
                .replace("{明天}", tm.getYear() + "年" + tm.getMonthValue() + "月" + tm.getDayOfMonth() + "日")
                .replace("{光标}", CURSOR).replace("{cursor}", CURSOR);
        if (r.contains("{剪贴板}") || r.contains("{clip}")) {
            String clip = "";
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                    clip = t == null ? "" : t.toString();
                }
            } catch (Exception ignored) { }
            r = r.replace("{剪贴板}", clip).replace("{clip}", clip);
        }
        return r;
    }

    // =================================================================
    // 拼音 + 快捷短语
    // =================================================================

    private void updateComp() {
        if (comp.length() == 0) {
            appliedToken = ++qToken;
            cands = new ArrayList<>();
            prettyPy = "";
            t9Opts = new ArrayList<>();
            if (!searchMode) {
                InputConnection ic = getCurrentInputConnection();
                // 先把画面上还在显示的拼音清掉再收尾（不然删到空时，那几个字母会留在框里）
                if (ic != null) { ic.setComposingText("", 1); ic.finishComposingText(); }
            }
            afterCands();
            return;
        }
        // ① 马上：app 里画底线的字、上面那行拼音（手指一按就有反应）
        if (!searchMode) {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.setComposingText(composingDisplay(), 1);
        }
        renderHead();
        // ② 背景：查字（中文 + 英文 + emoji + 快捷短语），算好再换候选
        final int token = ++qToken;
        final String input = comp.toString();
        qExec.execute(() -> {
            final Object[] r = computeCands(input);
            main.post(() -> {
                if (token != qToken) return;        // 已经又按了别的键，这个结果不要了
                applyCands(r);
                appliedToken = token;
            });
        });
    }

    /** 按空白 / 标点 / ⏎ 之前：候选要是最新的 */
    private void ensureFresh() {
        if (appliedToken == qToken || comp.length() == 0) return;
        applyCands(computeCands(comp.toString()));
        appliedToken = qToken;
    }

    /** 在背景线程跑：{候选, 拼音显示, 9 键左栏选项} */
    private Object[] computeCands(String input) {
        PinyinEngine e = Dict.peek();
        List<PinyinEngine.Cand> c = new ArrayList<>();
        String py = input;
        List<String> opts = new ArrayList<>();
        if (e != null && e.isLoaded()) {
            e.fixTypos = pyFix;
            c = e.query(input, 2000);   // 全部候选都给，展开的格子滑到底就看得到
            c = Mix.merge(c, input, Dict.peekEn());   // 中英混输（9 键也会找英文）
            c = withEmoji(c, input.length());
            boolean dig = hasDigit(input);
            if (dig) {
                PinyinEngine.Cand top = null;
                for (PinyinEngine.Cand x : c) {
                    if (x.py.isEmpty() || Mix.EN.equals(x.py) || EMO.equals(x.py)) continue;
                    top = x;
                    break;
                }
                py = top != null && top.consumed >= input.length() ? top.py.replace(' ', '\'') : e.pretty(input);
                int lock = 0;
                while (lock < input.length() && ((input.charAt(lock) >= 'a' && input.charAt(lock) <= 'z') || input.charAt(lock) == '\'')) lock++;
                if (input.length() > lock) opts = e.firstOptions(input.substring(lock));
            } else {
                py = e.pretty(input);
            }
        }
        List<PinyinEngine.Cand> ph = phraseCands(input);
        if (!ph.isEmpty()) { ph.addAll(c); c = ph; }
        return new Object[]{c, py, opts};
    }

    @SuppressWarnings("unchecked")
    private void applyCands(Object[] r) {
        cands = (List<PinyinEngine.Cand>) r[0];
        prettyPy = (String) r[1];
        t9Opts = (List<String>) r[2];
        if (!searchMode && comp.length() > 0) {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.setComposingText(composingDisplay(), 1);
        }
        afterCands();
    }

    private void afterCands() {
        renderHead();
        renderStrip();
        if (panel == P_MORE) {
            if (comp.length() == 0) panel = P_KEYS;
            renderPanel();
        } else if (panel == P_KEYS && useT9()) {
            fillT9Col();
        }
    }

    /** 前几个候选有对应的 emoji → 插在第二个位置 */
    private List<PinyinEngine.Cand> withEmoji(List<PinyinEngine.Cand> cs, int len) {
        HashMap<String, String[]> m = EMOJI_ZH;
        if (m == null || cs.isEmpty()) return cs;
        List<String> es = new ArrayList<>();
        for (int i = 0; i < Math.min(3, cs.size()) && es.size() < 3; i++) {
            PinyinEngine.Cand c = cs.get(i);
            if (c.py.isEmpty() || Mix.EN.equals(c.py) || c.consumed < len) continue;
            String[] e = m.get(c.word);
            if (e != null) for (String x : e) if (!es.contains(x) && es.size() < 3) es.add(x);
        }
        if (es.isEmpty()) return cs;
        List<PinyinEngine.Cand> out = new ArrayList<>(cs.size() + es.size());
        out.add(cs.get(0));
        for (String x : es) out.add(new PinyinEngine.Cand(x, EMO, len, true, 0));
        out.addAll(cs.subList(1, cs.size()));
        return out;
    }

    /** 打的刚好是快捷短语的代码（9 键也认得数字） */
    private List<PinyinEngine.Cand> phraseCands(String input) {
        List<PinyinEngine.Cand> out = new ArrayList<>();
        String c = input.replace("'", "");
        boolean digits = hasDigit(c);
        for (String[] p : Dict.phrases(sp)) {
            String code = p[0];
            boolean hit = code.equals(c);
            if (!hit && digits && code.length() == c.length()) {
                hit = true;
                for (int i = 0; i < c.length() && hit; i++) {
                    char x = c.charAt(i), y = code.charAt(i);
                    hit = (x >= '2' && x <= '9') ? PinyinEngine.digitOf(y) == x : x == y;
                }
            }
            if (hit) out.add(new PinyinEngine.Cand(expand(p[1]), "", input.length(), true, 1e9));
        }
        return out;
    }

    private void pickFirstOrRaw() {
        ensureFresh();
        if (!cands.isEmpty()) pick(cands.get(0));
        else commitRaw();
    }

    private void pick(PinyinEngine.Cand c) {
        if (c.py.isEmpty() || EMO.equals(c.py)) {   // 快捷短语 / emoji：连同已选的一起送出
            if (EMO.equals(c.py)) { loadEmoji(); usedEmoji(c.word); }
            String text = pickedWords() + c.word;
            resetComp();
            outFinal(text);
            return;
        }
        picks.add(c);
        int n = Math.min(c.consumed, comp.length());
        pickRaw.add(comp.substring(0, n));
        comp.delete(0, n);
        while (comp.length() > 0 && comp.charAt(0) == '\'') comp.deleteCharAt(0);
        if (comp.length() > 0) { updateComp(); return; }

        // 全部选完 → 送出去，顺便学习
        PinyinEngine e = Dict.peek();
        EnglishDict ed = Dict.peekEn();
        String words = pickedWords();
        boolean hasEn = false;
        for (PinyinEngine.Cand p : picks) if (Mix.EN.equals(p.py)) { hasEn = true; if (ed != null) ed.used(p.word); }
        if (e != null) {
            StringBuilder py = new StringBuilder();
            for (PinyinEngine.Cand p : picks) {
                if (Mix.EN.equals(p.py)) continue;
                e.picked(p.word, p.py);
                if (py.length() > 0) py.append(' ');
                py.append(p.py);
            }
            if (picks.size() >= 2 && !hasEn) e.learnPhrase(words, py.toString());
            // 下一个词：这次选的几个词彼此接着学；上一次打完的词接这次第一个
            PinyinEngine.Cand first = picks.get(0), last = picks.get(picks.size() - 1);
            if (!hasEn) {
                if (predPrev != null) e.learnNext(predPrev, first.word, first.py);
                for (int i = 0; i + 1 < picks.size(); i++) e.learnNext(picks.get(i).word, picks.get(i + 1).word, picks.get(i + 1).py);
            }
            resetComp();
            outFinal(words);
            if (!hasEn) startPredict(last.word, last.py);
            else clearPreds();
            return;
        }
        resetComp();
        outFinal(words);
    }

    /** 背景算「接下来可能打的」 */
    private void startPredict(String prev, String py) {
        preds = new ArrayList<>();
        predPrev = prev;
        predPrevPy = py;
        predAt = System.currentTimeMillis();   // 送出去之后一小段时间内光标会跳几次，不算「手动移光标」
        if (!predOn || searchMode) return;
        final int token = ++predToken;
        qExec.execute(() -> {
            PinyinEngine e = Dict.peek();
            final List<PinyinEngine.Cand> r = e == null ? new ArrayList<>() : e.predict(prev, py, 15);
            main.post(() -> {
                if (token != predToken || comp.length() > 0) return;
                preds = r;
                if (!preds.isEmpty()) renderStrip();
            });
        });
    }

    private int predToken = 0;

    private void clearPreds() {
        predToken++;
        predPrev = null;
        if (preds.isEmpty()) return;
        preds = new ArrayList<>();
        if (comp.length() == 0 && !searchMode) renderStrip();
    }

    /** 点了联想的词 */
    private void pickPred(PinyinEngine.Cand c) {
        PinyinEngine e = Dict.peek();
        String prev = predPrev, prevPy = predPrevPy;
        if (e != null && prev != null) { e.learnNext(prev, c.word, c.py); e.picked(c.word, c.py); }
        outFinal(c.word);
        // 接着联想：前后合起来不太长就用合起来的（我 + 们 → 我们 → 的、一起…）
        String both = prev == null ? c.word : prev + c.word;
        String bothPy = prev == null ? c.py : prevPy + " " + c.py;
        if (both.codePointCount(0, both.length()) <= 3) startPredict(both, bothPy);
        else startPredict(c.word, c.py);
    }

    private void resetComp() {
        lockStack.clear();
        comp.setLength(0);
        picks.clear();
        pickRaw.clear();
    }

    /** 繁体输出开着 → 换成繁体 */
    private String tr(String s) {
        if (!trad || s == null) return s;
        S2T c = Dict.peekS2T();
        return c == null ? s : c.convert(s);
    }

    /** 把整段送进 app（会盖掉画底线的那段） */
    private void outFinal(String text) {
        clearPreds();
        text = tr(text);
        if (searchMode) {
            searchBuf.append(text.replace(CURSOR, ""));
        } else {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) commitAt(ic, text);
        }
        updateComp();
    }

    /** ⏎：已选的字 + 剩下的拼音当字母送出 */
    private void commitRaw() {
        PinyinEngine e = Dict.peek();
        String raw = hasDigit(comp) && e != null && e.isLoaded() ? e.letters(comp.toString()) : comp.toString().replace("'", "");
        if (!hasDigit(comp) && Dict.peekEn() != null) Dict.peekEn().used(raw);   // 按 ⏎ 打出来的英文 → 记住，下次当候选
        String text = pickedWords() + raw;
        resetComp();
        outFinal(text);
    }

    /** 重输：拼音和已选的字全部不要 */
    private void clearAll() {
        resetComp();
        if (!searchMode) {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) { ic.setComposingText("", 1); ic.finishComposingText(); }
        }
        updateComp();
    }

    private void buildMore() {
        GridView g = new GridView(this);
        g.setNumColumns(4);
        g.setVerticalSpacing(dp(4));
        g.setHorizontalSpacing(dp(4));
        g.setPadding(dp(2), dp(2), dp(2), dp(2));
        final List<PinyinEngine.Cand> list = cands;
        g.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return list.size(); }
            @Override public Object getItem(int p) { return list.get(p); }
            @Override public long getItemId(int p) { return p; }
            @Override public View getView(int p, View cv, ViewGroup parent) {
                TextView t = cv instanceof TextView ? (TextView) cv : new TextView(FeitieIME.this);
                t.setText(tr(candLabel(list.get(p))));
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18 * fontPct / 100f);
                t.setTextColor(cText);
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                t.setBackground(ripple(cKey, dp(8)));
                t.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
                return t;
            }
        });
        g.setOnItemClickListener((parent, v, p, id) -> { tap(); pick(list.get(p)); });
        panelBox.addView(g, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void buildPhrases() {
        List<String[]> ph = Dict.phrases(sp);
        if (ph.isEmpty()) {
            TextView t = label("还没有快捷短语。\n去 ⚙ 设定加，例如：dz=你的地址\n之后打 dz 就会出现在候选第一个");
            t.setGravity(Gravity.CENTER);
            t.setOnClickListener(v -> openSettings());
            panelBox.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            ScrollView sv = new ScrollView(this);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            sv.addView(col);
            for (final String[] p : ph) {
                TextView t = new TextView(this);
                String one = p[1].replaceAll("\\s+", " ").trim();
                t.setText(p[0] + "  ·  " + (one.length() > 40 ? one.substring(0, 40) + "…" : one));
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15 * fontPct / 100f);
                t.setTextColor(cText);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.setPadding(dp(12), 0, dp(12), 0);
                t.setBackground(ripple(cKey, dp(10)));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
                lp.setMargins(dp(3), dp(3), dp(3), dp(3));
                t.setLayoutParams(lp);
                t.setOnClickListener(v -> { tap(); out(expand(p[1])); });
                col.addView(t);
            }
            panelBox.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        panelBox.addView(bottomRow(null));
    }

    // =================================================================
    // 翻译（MyMemory 免费接口，不用 key）
    // =================================================================

    private static final String[][] TR_LANGS = {
            {"en", "英文"}, {"zh-CN", "中文"}, {"ms", "马来文"}, {"zh-TW", "繁体"},
            {"ja", "日文"}, {"ko", "韩文"}, {"th", "泰文"}, {"id", "印尼文"}, {"vi", "越南文"},
            {"ta", "淡米尔文"}, {"hi", "印地文"}, {"ar", "阿拉伯文"},
            {"fr", "法文"}, {"de", "德文"}, {"es", "西班牙文"}, {"it", "意大利文"}, {"pt", "葡萄牙文"}, {"ru", "俄文"}};

    /** 最近用过的目标语言排前面 */
    private List<String[]> trOrder() {
        List<String[]> out = new ArrayList<>();
        for (String code : sp.getString("trRecent", "").split(","))
            for (String[] l : TR_LANGS) if (l[0].equals(code) && !out.contains(l)) out.add(l);
        for (String[] l : TR_LANGS) if (!out.contains(l)) out.add(l);
        return out;
    }

    /** 选了字就翻选的；没选就翻整个输入框 */
    private String currentText() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return "";
        CharSequence sel = ic.getSelectedText(0);
        if (sel != null && sel.length() > 0) return sel.toString();
        android.view.inputmethod.ExtractedText et = ic.getExtractedText(new android.view.inputmethod.ExtractedTextRequest(), 0);
        if (et != null && et.text != null) return et.text.toString();
        CharSequence b = ic.getTextBeforeCursor(3000, 0), a = ic.getTextAfterCursor(3000, 0);
        return (b == null ? "" : b.toString()) + (a == null ? "" : a.toString());
    }

    private void buildTrans() {
        final String to = sp.getString("trTo", "en");
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout tabs = hbox();
        hs.addView(tabs);
        for (final String[] l : trOrder()) {
            tabs.addView(tab("→ " + l[1], l[0].equals(to), v -> {
                String rec = sp.getString("trRecent", "");
                rec = l[0] + "," + rec.replace(l[0] + ",", "");
                sp.edit().putString("trTo", l[0]).putString("trRecent", rec).apply();
                renderPanel();
                translate();
            }));
        }
        tabs.addView(tab("⟳ 重新读输入框", false, v -> { trSrc = currentText(); trOut = ""; renderPanel(); translate(); }));
        panelBox.addView(hs, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(38)));

        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(10), dp(4), dp(10), dp(4));
        sv.addView(col);
        TextView src = new TextView(this);
        src.setText(trSrc.trim().isEmpty() ? "输入框是空的。先打字（或选一段字），再按「⟳ 重新读输入框」。" : "原文：" + trSrc);
        src.setTextColor(cText2);
        src.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        src.setMaxLines(3);
        src.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(src);
        TextView res = new TextView(this);
        res.setText(trBusy ? "翻译中…" : !trMsg.isEmpty() ? trMsg : trOut);
        res.setTextColor(trMsg.startsWith("✗") ? cBad : cText);
        res.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17 * fontPct / 100f);
        res.setPadding(0, dp(6), 0, 0);
        res.setTextIsSelectable(false);
        col.addView(res);
        panelBox.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout r = row();
        KeyView abc = key("ABC", 1.2f, true);
        abc.setOnClickListener(v -> { tap(); panel = P_KEYS; renderAll(); });
        r.addView(abc);
        KeyView rep = key("替换原文", 2f, false);
        rep.setOnClickListener(v -> { tap(); applyTranslation(true); });
        r.addView(rep);
        KeyView ins = key("插在光标", 2f, false);
        ins.setOnClickListener(v -> { tap(); applyTranslation(false); });
        r.addView(ins);
        panelBox.addView(r);
    }

    private void applyTranslation(boolean replace) {
        if (trOut.isEmpty()) return;
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        ic.beginBatchEdit();
        if (replace) {
            CharSequence sel = ic.getSelectedText(0);
            if (sel == null || sel.length() == 0) ic.performContextMenuAction(android.R.id.selectAll);
        }
        ic.commitText(trOut, 1);
        ic.endBatchEdit();
        panel = P_KEYS;
        renderAll();
    }

    private static String detectLang(String s) {
        int han = 0;
        for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); if (c >= 0x4e00 && c <= 0x9fff) han++; }
        int kana = 0, hangul = 0, thai = 0, arab = 0, tamil = 0, deva = 0, cyr = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x3040 && c <= 0x30ff) kana++;
            else if (c >= 0xac00 && c <= 0xd7af) hangul++;
            else if (c >= 0x0e00 && c <= 0x0e7f) thai++;
            else if (c >= 0x0600 && c <= 0x06ff) arab++;
            else if (c >= 0x0b80 && c <= 0x0bff) tamil++;
            else if (c >= 0x0900 && c <= 0x097f) deva++;
            else if (c >= 0x0400 && c <= 0x04ff) cyr++;
        }
        if (kana > 0) return "ja";
        if (hangul > 0) return "ko";
        if (thai > 0) return "th";
        if (arab > 0) return "ar";
        if (tamil > 0) return "ta";
        if (deva > 0) return "hi";
        if (cyr > 0) return "ru";
        if (han > 0 && han * 4 >= s.replaceAll("\\s", "").length()) return "zh-CN";
        String l = " " + s.toLowerCase().replaceAll("[^a-z]+", " ") + " ";
        int ms = 0;
        for (String w : new String[]{"yang", "dan", "saya", "tidak", "tak", "ini", "itu", "untuk", "dengan", "awak", "kita", "boleh", "nak", "sudah", "akan", "ada", "kami", "mereka", "terima", "kasih", "sila", "jumpa", "makan"})
            if (l.contains(" " + w + " ")) ms++;
        return ms >= 1 ? "ms" : "en";
    }

    private void translate() {
        final String text = trSrc.trim();
        final String to = sp.getString("trTo", "en");
        if (text.isEmpty()) return;
        final String from = detectLang(text);
        if (from.equals(to) || (from.equals("zh-CN") && to.equals("zh-CN"))) {
            trOut = "";
            trMsg = "原文已经是这个语言了，换一个目标语言";
            renderPanel();
            return;
        }
        trBusy = true;
        trMsg = "";
        renderPanel();
        bg.execute(() -> {
            String out = null, err = null;
            try {
                StringBuilder b = new StringBuilder();
                for (String chunk : chunks(text)) {
                    String url = "https://api.mymemory.translated.net/get?q=" + URLEncoder.encode(chunk, "UTF-8")
                            + "&langpair=" + from + "|" + to
                            + (sp.getString("trEmail", "").contains("@") ? "&de=" + URLEncoder.encode(sp.getString("trEmail", ""), "UTF-8") : "");
                    JSONObject j = new JSONObject(new String(Cloud.getBytes(url), StandardCharsets.UTF_8));
                    int st = j.optInt("responseStatus", 200);
                    String t = j.getJSONObject("responseData").optString("translatedText", "");
                    if (st != 200) throw new Exception(j.optString("responseDetails", "翻译服务回 " + st));
                    if (b.length() > 0 && !(to.startsWith("zh") || to.equals("ja") || to.equals("ko") || to.equals("th"))) b.append(' ');
                    b.append(t);
                }
                out = b.toString();
            } catch (Exception e) {
                err = "✗ 翻译失败：" + e.getMessage();
            }
            final String o = out, er = err;
            main.post(() -> {
                trBusy = false;
                trOut = o == null ? "" : o;
                trMsg = er == null ? "" : er;
                if (panel == P_TRANS) renderPanel();
            });
        });
    }

    /** MyMemory 一次最多 500 bytes → 按句子切 */
    private static List<String> chunks(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String part : s.split("(?<=[。！？.!?\\n])")) {
            if (utf8(cur.toString() + part) > 450 && cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
            while (utf8(part) > 450) {   // 一句太长就硬切
                int n = Math.min(part.length(), 140);
                out.add(part.substring(0, n));
                part = part.substring(n);
            }
            cur.append(part);
        }
        if (cur.toString().trim().length() > 0) out.add(cur.toString());
        return out;
    }

    private static int utf8(String s) { return s.getBytes(StandardCharsets.UTF_8).length; }

    // =================================================================
    // Emoji
    // =================================================================

    private void loadEmoji() {
        if (emojiCats != null) return;
        emojiCats = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(getAssets().open("emoji.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                int t = line.indexOf('\t');
                if (t < 0) continue;
                List<String> l = new ArrayList<>();
                l.add(line.substring(0, t));
                l.addAll(Arrays.asList(line.substring(t + 1).split(" ")));
                emojiCats.add(l.toArray(new String[0]));
            }
        } catch (Exception ignored) { }
        emojiCount = Dict.emojiCounts(sp);
        if (emojiCount.isEmpty()) emojiCat = 1;
        skinOk = new HashSet<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(getAssets().open("emoji_skin.txt"), StandardCharsets.UTF_8))) {
            String line = br.readLine();
            if (line != null) for (String e : line.trim().split(" ")) skinOk.add(e);
        } catch (Exception ignored) { }
    }

    private HashSet<String> skinOk = new HashSet<>();
    private static final String[] TONES = {"", "\uD83C\uDFFB", "\uD83C\uDFFC", "\uD83C\uDFFD", "\uD83C\uDFFE", "\uD83C\uDFFF"};

    /** 加肤色：第一个字后面插肤色记号（后面的 FE0F 要拿掉） */
    private static String withTone(String e, int t) {
        if (t <= 0 || t >= TONES.length) return e;
        int n = Character.charCount(e.codePointAt(0));
        String rest = e.substring(n);
        if (rest.startsWith("\uFE0F")) rest = rest.substring(1);
        return e.substring(0, n) + TONES[t] + rest;
    }

    /** 长按可以换肤色的 emoji → 上面跳出 6 种肤色 */
    private void skinPopup(View anchor, String base) {
        LinearLayout row = hbox();
        row.setPadding(dp(4), dp(4), dp(4), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cKey == 0 ? 0xFF333333 : (cKey | 0xFF000000));
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), KbTheme.alpha(cText, 18));
        row.setBackground(bg);
        final android.widget.PopupWindow pw = new android.widget.PopupWindow(row, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, true);
        int cur = sp.getInt("skinTone", 0);
        for (int i = 0; i < TONES.length; i++) {
            final int k = i;
            final String e = withTone(base, i);
            TextView t = new TextView(this);
            t.setText(e);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
            t.setGravity(Gravity.CENTER);
            t.setBackground(ripple(i == cur ? KbTheme.alpha(cAcc, 25) : 0x00000000, dp(8)));
            t.setOnClickListener(v -> {
                tap();
                sp.edit().putInt("skinTone", k).apply();
                pw.dismiss();
                out(e);
                usedEmoji(e);
                renderPanel();
            });
            row.addView(t, new LinearLayout.LayoutParams(dp(46), dp(50)));
        }
        pw.setOutsideTouchable(true);
        row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int[] at = new int[2];
        anchor.getLocationInWindow(at);
        int w = row.getMeasuredWidth();
        int x = Math.max(dp(4), Math.min(at[0] + anchor.getWidth() / 2 - w / 2, panelBox.getWidth() - w - dp(4)));
        try { pw.showAtLocation(anchor, Gravity.NO_GRAVITY, x, at[1] - row.getMeasuredHeight() - dp(4)); }
        catch (Exception ignored) { }
    }

    private List<String> recentEmoji() {
        List<Map.Entry<String, Integer>> l = new ArrayList<>(emojiCount.entrySet());
        Collections.reverse(l);
        Collections.sort(l, (a, b) -> b.getValue() - a.getValue());
        List<String> out = new ArrayList<>();
        HashSet<String> kao = new HashSet<>();
        for (String[] c : emojiCats) if (c[0].equals("颜文字")) kao.addAll(Arrays.asList(c).subList(1, c.length));
        for (int i = 0; i < l.size() && out.size() < 40; i++) if (!kao.contains(l.get(i).getKey())) out.add(l.get(i).getKey());
        return out;
    }

    private void usedEmoji(String e) {
        emojiCount = Dict.emojiCounts(sp);   // 可能刚被云同步更新过
        Integer c = emojiCount.remove(e);
        emojiCount.put(e, c == null ? 1 : c + 1);
        while (emojiCount.size() > 120) {
            String worst = null;
            int min = Integer.MAX_VALUE;
            for (Map.Entry<String, Integer> x : emojiCount.entrySet()) if (x.getValue() < min) { min = x.getValue(); worst = x.getKey(); }
            emojiCount.remove(worst);
        }
        sp.edit().putString("emojiCount", Dict.emojiString(emojiCount)).apply();
    }

    private void buildEmoji() {
        loadEmoji();
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout tabs = hbox();
        hs.addView(tabs);
        tabs.addView(tab("🕘", emojiCat == 0, v -> { emojiCat = 0; renderPanel(); }));
        for (int i = 0; i < emojiCats.size(); i++) {
            final int k = i + 1;
            tabs.addView(tab(emojiCats.get(i)[0], emojiCat == k, v -> { emojiCat = k; renderPanel(); }));
        }
        tabs.addView(tab("GIF", false, v -> { panel = P_GIF; renderAll(); if (gifs.isEmpty() && gifMsg == null) loadGifs(null); }));
        panelBox.addView(hs, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(38)));

        final List<String> list;
        boolean kao = false;
        if (emojiCat == 0) list = recentEmoji();
        else {
            String[] c = emojiCats.get(Math.min(emojiCat, emojiCats.size()) - 1);
            kao = c[0].equals("颜文字");
            final int tone = sp.getInt("skinTone", 0);
            List<String> l = new ArrayList<>();
            for (int i = 1; i < c.length; i++) l.add(tone > 0 && skinOk.contains(c[i]) ? withTone(c[i], tone) : c[i]);
            list = l;
        }
        final boolean isKao = kao;
        if (list.isEmpty()) {
            TextView t = label("还没用过 emoji，用多几个这里就会排出你最常用的");
            t.setGravity(Gravity.CENTER);
            panelBox.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            GridView g = new GridView(this);
            g.setNumColumns(isKao ? 3 : 8);
            g.setAdapter(new BaseAdapter() {
                @Override public int getCount() { return list.size(); }
                @Override public Object getItem(int p) { return list.get(p); }
                @Override public long getItemId(int p) { return p; }
                @Override public View getView(int p, View cv, ViewGroup parent) {
                    TextView t = cv instanceof TextView ? (TextView) cv : new TextView(FeitieIME.this);
                    t.setText(list.get(p));
                    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, isKao ? 15 : 26);
                    t.setTextColor(cText);
                    t.setSingleLine(true);
                    t.setGravity(Gravity.CENTER);
                    t.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
                    return t;
                }
            });
            g.setOnItemClickListener((parent, v, p, id) -> {
                tap();
                String e = list.get(p);
                out(e);
                usedEmoji(e);
            });
            g.setOnItemLongClickListener((parent, v, p, id) -> {
                String e = list.get(p);
                String base = e;
                for (int i = 1; i < TONES.length; i++) base = base.replace(TONES[i], "");
                if (!skinOk.contains(base)) {
                    // 存过的可能少了 FE0F：再找一次
                    for (String x : skinOk) if (x.replace("\uFE0F", "").equals(base.replace("\uFE0F", ""))) { base = x; break; }
                }
                if (!skinOk.contains(base)) return false;
                tap();
                skinPopup(v, base);
                return true;
            });
            panelBox.addView(g, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        panelBox.addView(bottomRow(null));
    }

    private static final String[][] SYM_CATS = {
            {"中文", "， 。 、 ； ： ？ ！ “ ” ‘ ’ （ ） 【 】 《 》 〈 〉 「 」 『 』 —— …… · ～ ￥ ＠ ＃ ％ ＆ ＊"},
            {"英文", ", . ; : ? ! \" ' ( ) [ ] { } < > - _ / \\ | @ # & * ~ ^ ` $ + ="},
            {"数学", "+ − × ÷ = ≠ ≈ ≤ ≥ ± ∞ √ % ‰ ° ½ ¼ ¾ ² ³ π ∑ ∆ ∵ ∴"},
            {"符号", "← → ↑ ↓ ⇒ ⇐ ↔ ✓ ✗ ★ ☆ ● ○ ■ □ ◆ ◇ ▲ △ ※ § ¶ © ® ™ ♪ ❤ ♀ ♂"},
            {"单位", "RM $ ¥ € £ ₹ ₩ ฿ ℃ ℉ kg g km m cm mm ㎡ ㎥ ml L h min s"}};
    private static final String SYM_DEFAULT = "， 。 ？ ！ 、 ： “ ” …… ～ RM %";

    private void countSym(String s) {
        LinkedHashMap<String, Integer> m = Dict.parseEmoji(sp.getString("symCount", ""));
        Integer c = m.remove(s);
        m.put(s, c == null ? 1 : c + 1);
        while (m.size() > 60) m.remove(m.keySet().iterator().next());
        sp.edit().putString("symCount", Dict.emojiString(m)).apply();
    }

    private List<String> recentSym() {
        List<Map.Entry<String, Integer>> l = new ArrayList<>(Dict.parseEmoji(sp.getString("symCount", "")).entrySet());
        Collections.reverse(l);
        Collections.sort(l, (a, b) -> b.getValue() - a.getValue());
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : l) if (out.size() < 28) out.add(e.getKey());
        for (String d : SYM_DEFAULT.split(" ")) if (!out.contains(d) && out.size() < 28) out.add(d);
        return out;
    }

    /** 更多标点：常用 / 中文 / 英文 / 数学 / 符号 / 单位 */
    private void buildSym() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout tabs = hbox();
        hs.addView(tabs);
        tabs.addView(tab("常用", symCat == 0, v -> { symCat = 0; renderPanel(); }));
        for (int i = 0; i < SYM_CATS.length; i++) {
            final int k = i + 1;
            tabs.addView(tab(SYM_CATS[i][0], symCat == k, v -> { symCat = k; renderPanel(); }));
        }
        panelBox.addView(hs, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(38)));
        final List<String> list = symCat == 0 ? recentSym() : Arrays.asList(SYM_CATS[symCat - 1][1].split(" "));
        GridView g = new GridView(this);
        g.setNumColumns(7);
        g.setVerticalSpacing(dp(4));
        g.setHorizontalSpacing(dp(4));
        g.setPadding(dp(2), dp(2), dp(2), dp(2));
        g.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return list.size(); }
            @Override public Object getItem(int p) { return list.get(p); }
            @Override public long getItemId(int p) { return p; }
            @Override public View getView(int p, View cv, ViewGroup parent) {
                TextView t = cv instanceof TextView ? (TextView) cv : new TextView(FeitieIME.this);
                String x = list.get(p);
                t.setText(x);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, (x.length() > 2 ? 14 : 20) * fontPct / 100f);
                t.setTextColor(cText);
                t.setGravity(Gravity.CENTER);
                t.setBackground(ripple(cKey, dp(8)));
                t.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(Math.min(44, keyH))));
                return t;
            }
        });
        g.setOnItemClickListener((parent, v, p, id) -> {
            tap();
            String x = list.get(p);
            onSymbolLiteral(x);
            countSym(x);
        });
        panelBox.addView(g, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        panelBox.addView(bottomRow(null));
    }

    /** emoji / GIF / 短语 面板最下面一行 */
    private LinearLayout bottomRow(View middle) {
        LinearLayout r = row();
        KeyView abc = key("ABC", 1.5f, true);
        abc.setOnClickListener(v -> { tap(); panel = P_KEYS; renderAll(); });
        r.addView(abc);
        if (middle == null) {
            KeyView space = key(" ", 4f, false);
            space.setOnClickListener(v -> { tap(); out(" "); });
            r.addView(space);
        } else {
            middle.setLayoutParams(new LinearLayout.LayoutParams(0, dp(keyH), 4f));
            r.addView(middle);
        }
        r.addView(deleteKey(1.5f));
        return r;
    }

    // =================================================================
    // GIF（GIPHY）
    // =================================================================

    private void buildGif() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout tabs = hbox();
        hs.addView(tabs);
        tabs.addView(tab("😊", false, v -> { panel = P_EMOJI; renderAll(); }));
        tabs.addView(tab("🔍 搜", false, v -> {
            searchMode = true;
            searchBuf.setLength(0);
            comp.setLength(0);
            panel = P_KEYS;
            layer = 0;
            renderAll();
        }));
        for (final String tg : GIF_TAGS) {
            boolean on = tg.startsWith("🔥") ? gifQuery == null : tg.equals(gifQuery);
            tabs.addView(tab(tg, on, v -> loadGifs(tg.startsWith("🔥") ? null : tg)));
        }
        panelBox.addView(hs, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(38)));

        if (cloud.giphyKey().isEmpty()) {
            TextView t = label("要先在 ⚙ 设定里填 GIPHY API key（免费，设定页有教怎么拿）");
            t.setGravity(Gravity.CENTER);
            t.setOnClickListener(v -> openSettings());
            panelBox.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        } else if (gifMsg != null) {
            TextView t = label(gifMsg);
            t.setGravity(Gravity.CENTER);
            panelBox.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            GridView g = new GridView(this);
            g.setNumColumns(3);
            g.setVerticalSpacing(dp(4));
            g.setHorizontalSpacing(dp(4));
            final List<Gif> list = gifs;
            gifAdapter = new BaseAdapter() {
                @Override public int getCount() { return list.size(); }
                @Override public Object getItem(int p) { return list.get(p); }
                @Override public long getItemId(int p) { return p; }
                @Override public View getView(int p, View cv, ViewGroup parent) {
                    ImageView iv = cv instanceof ImageView ? (ImageView) cv : new ImageView(FeitieIME.this);
                    iv.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(76)));
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setBackgroundColor(cKey);
                    Gif gf = list.get(p);
                    Drawable d = gifCache.get(gf.id);
                    iv.setImageDrawable(d);
                    if (d instanceof Animatable) ((Animatable) d).start();
                    if (d == null) requestPreview(gf);
                    return iv;
                }
            };
            g.setAdapter(gifAdapter);
            g.setOnItemClickListener((parent, v, p, id) -> { tap(); sendGif(list.get(p)); });
            panelBox.addView(g, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        TextView powered = new TextView(this);
        powered.setText("Powered by GIPHY");
        powered.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        powered.setTextColor(cText2);
        powered.setGravity(Gravity.CENTER);
        panelBox.addView(bottomRow(powered));
    }

    private void runGifSearch() {
        if (comp.length() > 0) pickFirstOrRaw();
        String q = searchBuf.toString().trim();
        searchMode = false;
        panel = P_GIF;
        renderAll();
        loadGifs(q.isEmpty() ? null : q);
    }

    private void loadGifs(final String q) {
        final String key = cloud.giphyKey();
        if (key.isEmpty()) { renderPanel(); return; }
        gifQuery = q;
        gifMsg = "载入中…";
        gifs = new ArrayList<>();
        if (panel == P_GIF) renderPanel();
        final int token = ++gifToken;
        exec.execute(() -> {
            String msg = null;
            List<Gif> l = new ArrayList<>();
            try {
                String url = q == null
                        ? "https://api.giphy.com/v1/gifs/trending?limit=30&rating=pg-13&api_key=" + URLEncoder.encode(key, "UTF-8")
                        : "https://api.giphy.com/v1/gifs/search?limit=30&rating=pg-13&lang=zh-CN&api_key=" + URLEncoder.encode(key, "UTF-8")
                        + "&q=" + URLEncoder.encode(q, "UTF-8");
                JSONArray d = new JSONObject(new String(Cloud.getBytes(url), StandardCharsets.UTF_8)).getJSONArray("data");
                for (int i = 0; i < d.length(); i++) {
                    JSONObject o = d.getJSONObject(i);
                    JSONObject im = o.getJSONObject("images");
                    Gif g = new Gif();
                    g.id = o.getString("id");
                    g.page = o.optString("url", "");
                    g.preview = urlOf(im, "fixed_width_small", "fixed_width", "downsized");
                    g.full = urlOf(im, "fixed_width", "downsized", "original");
                    if (g.preview != null && g.full != null) l.add(g);
                }
                if (l.isEmpty()) msg = "找不到「" + q + "」的 GIF，换个字试试";
            } catch (Exception e) {
                msg = "✗ " + e.getMessage();
            }
            final String m = msg;
            main.post(() -> {
                if (token != gifToken) return;
                gifs = l;
                gifMsg = m;
                if (panel == P_GIF) renderPanel();
            });
        });
    }

    private static String urlOf(JSONObject im, String... keys) {
        for (String k : keys) {
            JSONObject o = im.optJSONObject(k);
            if (o != null && o.optString("url", "").startsWith("https://")) return o.optString("url");
        }
        return null;
    }

    private void requestPreview(final Gif g) {
        if (!gifRequested.add(g.id)) return;
        bg.execute(() -> {
            try {
                byte[] b = Cloud.getBytes(g.preview);
                final Drawable d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(b)));
                main.post(() -> {
                    if (gifCache.size() > 90) { gifCache.clear(); gifRequested.clear(); }
                    gifCache.put(g.id, d);
                    if (gifAdapter != null) gifAdapter.notifyDataSetChanged();
                });
            } catch (Exception ignored) {
                main.post(() -> gifRequested.remove(g.id));
            }
        });
    }

    private void sendGif(final Gif g) {
        setStatus("GIF 下载中…", false);
        bg.execute(() -> {
            try {
                byte[] b = Cloud.getBytes(g.full);
                final File f = Img.shareFile(this, "gif" + g.id.replaceAll("[^A-Za-z0-9_-]", "") + ".gif", b);
                main.post(() -> {
                    if (!insertContent(f, "image/gif", g.page)) {
                        InputConnection ic = getCurrentInputConnection();
                        if (ic != null) ic.commitText(g.full, 1);
                        Toast.makeText(this, "这个 app 不收键盘 GIF，帮你贴了链接", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                main.post(() -> setStatus("✗ GIF 下载失败：" + e.getMessage(), true));
            }
        });
    }

    /** 用键盘把图片/GIF 交给 app；app 不收就回传 false */
    private boolean insertContent(File f, String mime, String link) {
        InputConnection ic = getCurrentInputConnection();
        EditorInfo ei = getCurrentInputEditorInfo();
        if (ic == null) return false;
        boolean accepts = false;
        if (ei != null && ei.contentMimeTypes != null)
            for (String m : ei.contentMimeTypes) if (ClipDescription.compareMimeTypes(mime, m)) accepts = true;
        if (!accepts) return false;
        InputContentInfo info = new InputContentInfo(Img.uriOf(f),
                new ClipDescription("飞贴", new String[]{mime}),
                link == null || link.isEmpty() ? null : Uri.parse(link));
        boolean ok = ic.commitContent(info, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null);
        if (ok) setStatus("✓ 发了", false);
        return ok;
    }

    // =================================================================
    // 图片（云剪贴板）
    // =================================================================

    /** 点 = 打进 app（不收就放剪贴板）；长按 = 存相册 */
    private void fetchImage(final Cloud.Item it, final boolean save) {
        setStatus("图片下载中…", false);
        bg.execute(() -> {
            try {
                Object[] r = cloud.blob(it.id);
                String mime = (String) r[0];
                byte[] data = (byte[]) r[1];
                String name = "img" + it.id + "." + Img.ext(mime);
                if (save) {
                    Img.saveToGallery(this, data, mime, "feitie_" + name);
                    main.post(() -> { setStatus("✓ 存进相册 Pictures/飞贴", false); Toast.makeText(this, "✓ 存进相册", Toast.LENGTH_SHORT).show(); });
                    return;
                }
                final File f = Img.shareFile(this, name, data);
                main.post(() -> {
                    if (insertContent(f, mime, null)) return;
                    Uri u = Img.uriOf(f);
                    cloud.setLastLocal("img:" + u);
                    try {
                        cm.setPrimaryClip(ClipData.newUri(getContentResolver(), "飞贴图片", u));
                        Toast.makeText(this, "这个 app 不收键盘图片，已放进剪贴板，长按输入框贴上", Toast.LENGTH_LONG).show();
                    } catch (Exception e) {
                        setStatus("✗ " + e.getMessage(), true);
                    }
                    setStatus("● 已同步 · " + cloud.device(), false);
                });
            } catch (Exception e) {
                main.post(() -> setStatus("✗ 图片：" + e.getMessage(), true));
            }
        });
    }

    // =================================================================
    // 云剪贴板同步
    // =================================================================

    private void onLocalClipChanged() {
        if (!cloud.ready() || cm == null) return;
        ClipData cd;
        try { cd = cm.getPrimaryClip(); } catch (Exception e) { return; }
        if (cd == null || cd.getItemCount() == 0) return;
        ClipData.Item item = cd.getItemAt(0);
        ClipDescription desc = cd.getDescription();

        // 图片
        final Uri u = item.getUri();
        if (u != null && desc != null && desc.hasMimeType("image/*")) {
            final String key = "img:" + u;
            if (cloud.sameAsLastLocal(key)) return;
            cloud.setLastLocal(key);
            setStatus("↑ 图片上传中…", false);
            bg.execute(() -> {
                String err = null;
                try {
                    Object[] p = Img.prepare(this, u);
                    cloud.pushImage((byte[]) p[0], (String) p[1], (String) p[2]);
                } catch (Exception e) { err = e.getMessage(); }
                final String er = err;
                main.post(() -> {
                    if (er != null) setStatus("✗ 图片上传失败：" + er, true);
                    else { setStatus("↑ 图片飞出去了", false); pull(false); }
                });
            });
            return;
        }

        // 文字
        CharSequence cs;
        try { cs = item.coerceToText(this); } catch (Exception e) { return; }
        final String t = cs == null ? null : cs.toString();
        if (t == null || t.trim().isEmpty() || t.length() > Cloud.MAX_LEN) return;
        if (cloud.sameAsLastLocal(t)) return;
        cloud.setLastLocal(t);
        if (noSecret) {   // 密码管理器标了敏感 / 看起来是验证码、密码、户口 → 不上传
            boolean flagged = false;
            try { flagged = desc != null && desc.getExtras() != null && desc.getExtras().getBoolean("android.content.extra.IS_SENSITIVE"); } catch (Exception ignored) { }
            String why = flagged ? "敏感内容" : Sensitive.why(t);
            if (why != null) { setStatus("🔒 看起来是" + why + "，没有上传", false); return; }
        }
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
        if (!cloud.ready()) { setStatus("还没配对，按 ⚙ 去设定", true); renderStrip(); return; }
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
            if (prev > 0 && !cloud.device().equals(newest.device)) {
                freshId = newest.id;
                bubble = newest;
                final long bid = newest.id;
                main.postDelayed(() -> {
                    if (bubble != null && bubble.id == bid) { bubble = null; if (comp.length() == 0 && !searchMode) renderStrip(); }
                }, 5000);
                if (newest.isText()) putLocalClip(newest.content);
            }
            cloud.setLastId(top);
        }
        setStatus("● 已同步 · " + cloud.device(), false);
        if ((since == 0 || !got.isEmpty()) && comp.length() == 0 && !searchMode) {
            renderStrip();
            if (panel == P_CLIP) renderPanel();
        }
    }

    private void putLocalClip(String text) {
        if (cm == null || text == null) return;
        cloud.setLastLocal(text);
        try { cm.setPrimaryClip(ClipData.newPlainText("飞贴", text)); } catch (Exception ignored) { }
    }

    /** 文件：存到 下载/飞贴；open = 存完顺便打开 */
    private void getFile(Cloud.Item it, boolean open) {
        Files.download(this, it, open, (m, done) -> main.post(() -> {
            setStatus(m, m.startsWith("✗"));
            if (done) Toast.makeText(this, m, Toast.LENGTH_SHORT).show();
        }));
    }

    private void setStatus(String s, boolean bad) {
        statusText = s;
        statusBad = bad;
        if (comp.length() == 0 && !searchMode) renderHead();
    }

    // =================================================================
    // 小工具
    // =================================================================

    private static String devIcon(String d) {
        String s = d == null ? "" : d.toLowerCase();
        if (s.contains("手机") || s.contains("phone") || s.contains("android")) return "📱";
        if (s.contains("ipad") || s.contains("平板")) return "📟";
        return "💻";
    }

    private LinearLayout hbox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER);
        return r;
    }

    private View spacer(float w) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, dp(keyH), w));
        return v;
    }

    private TextView label(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTextColor(cText2);
        t.setPadding(dp(10), 0, dp(10), 0);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    private KeyView key(String label, float w, boolean func) {
        KeyView t = new KeyView(this);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(cText);
        float base = label.codePointCount(0, label.length()) > 1 ? 15 : 21;
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, base * fontPct / 100f);
        t.hintColor = cText2;
        t.hintSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10 * fontPct / 100f, getResources().getDisplayMetrics());
        t.setBackground(ripple(func ? cFunc : cKey, dp(7)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(keyH), w);
        lp.setMargins(halfGap(), dp(4), halfGap(), dp(4));
        t.setLayoutParams(lp);
        t.setSoundEffectsEnabled(false);
        return t;
    }

    private TextView tab(String text, boolean on, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setSingleLine(true);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, text.codePointCount(0, text.length()) <= 2 ? 20 : 14);
        t.setTextColor(on ? cOnAcc : cText);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(10), 0, dp(10), 0);
        t.setBackground(ripple(on ? cAcc : 0x00000000, dp(14)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
        lp.setMargins(dp(2), dp(3), dp(2), dp(3));
        t.setLayoutParams(lp);
        t.setOnClickListener(v -> { tap(); l.onClick(v); });
        return t;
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
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36));
        lp.setMargins(dp(3), dp(4), dp(3), dp(4));
        t.setLayoutParams(lp);
        if (click != null) t.setOnClickListener(v -> { tap(); click.onClick(v); });
        if (longClick != null) t.setOnLongClickListener(longClick);
        return t;
    }

    private TextView smallBtn(String label, View.OnClickListener l) {
        return smallBtn(label, l, null);
    }

    private TextView smallBtn(String label, View.OnClickListener l, View.OnLongClickListener ll) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(cText2);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        t.setGravity(Gravity.CENTER);
        t.setBackground(ripple(0x00000000, dp(13)));
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(38), LinearLayout.LayoutParams.MATCH_PARENT));
        t.setOnClickListener(v -> { tap(); l.onClick(v); });
        if (ll != null) t.setOnLongClickListener(ll);
        return t;
    }

    private Drawable icon(int res, int color) {
        Drawable d = getDrawable(res).mutate();
        d.setTint(color);
        return d;
    }

    private void setIcon(KeyView k, int res, int color) {
        k.icon = icon(res, color);
        k.iconSize = dp(22 * fontPct / 100f);
    }

    /** 线条图标按钮（导航条 / 上面那行） */
    private View iconBtn(int res, boolean on, boolean dot, float sizeDp, View.OnClickListener l, View.OnLongClickListener ll) {
        android.widget.FrameLayout f = new android.widget.FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(icon(res, on ? cAcc : cText2));
        int sz = dp(sizeDp);
        android.widget.FrameLayout.LayoutParams ip = new android.widget.FrameLayout.LayoutParams(sz, sz, Gravity.CENTER);
        f.addView(iv, ip);
        if (dot) {   // 有新东西：右上角小蓝点
            View d = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(cAcc);
            d.setBackground(g);
            android.widget.FrameLayout.LayoutParams dp8 = new android.widget.FrameLayout.LayoutParams(dp(8), dp(8), Gravity.CENTER);
            dp8.leftMargin = sz / 2 + dp(2);
            dp8.bottomMargin = sz / 2 + dp(2);
            f.addView(d, dp8);
        }
        f.setBackground(ripple(on ? KbTheme.alpha(cAcc, 20) : 0x00000000, dp(14)));
        f.setOnClickListener(v -> { tap(); l.onClick(v); });
        if (ll != null) f.setOnLongClickListener(ll);
        return f;
    }

    /** 按键背景：按下去马上变深一点，放开马上恢复（不要扩散的波纹，看起来比较快） */
    private Drawable ripple(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(radius);
        GradientDrawable on = new GradientDrawable();
        on.setColor(pressedOf(color));
        on.setCornerRadius(radius);
        android.graphics.drawable.StateListDrawable d = new android.graphics.drawable.StateListDrawable();
        d.addState(new int[]{android.R.attr.state_pressed}, on);
        d.addState(new int[]{}, bg);
        d.setEnterFadeDuration(0);
        d.setExitFadeDuration(0);
        return d;
    }

    /** 按下去的颜色：在原本颜色上盖一层黑（暗色主题盖白） */
    private int pressedOf(int color) {
        int a = Color.alpha(color);
        if (a < 20) return dark ? 0x33FFFFFF : 0x1F000000;   // 透明的按钮
        float k = 0.16f;
        int t = dark ? 255 : 0;
        int r = (int) (Color.red(color) + (t - Color.red(color)) * k);
        int g = (int) (Color.green(color) + (t - Color.green(color)) * k);
        int b = (int) (Color.blue(color) + (t - Color.blue(color)) * k);
        return Color.argb(Math.min(255, a + 40), r, g, b);
    }

    private void openSettings() {
        Intent i = new Intent(this, SettingsActivity.class);
        i.putExtra("tab", 2);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(i);
    }

    private void pickInputMethod() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showInputMethodPicker();
    }

    /** 按住的键上方冒出放大的字 */
    private void showPreview(View v, String override) {
        if (!popupOn || preview == null || frame == null || !(v instanceof KeyView)) return;
        String txt = override != null ? override : ((KeyView) v).preview;
        if (txt == null || txt.isEmpty()) return;
        int[] a = new int[2], b = new int[2];
        v.getLocationInWindow(a);
        frame.getLocationInWindow(b);
        int w = Math.max(dp(48), (int) (v.getWidth() * 1.25f)), h = (int) (v.getHeight() * 1.55f);
        android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) preview.getLayoutParams();
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; preview.setLayoutParams(lp); }
        preview.setText(txt);
        preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, (txt.length() > 2 ? 20 : 28) * fontPct / 100f);
        preview.setPadding(0, 0, 0, h - v.getHeight());   // 字放在泡泡上半部，不被手指挡住
        preview.setX(a[0] - b[0] - (w - v.getWidth()) / 2f);
        preview.setY(Math.max(0, a[1] - b[1] - h + v.getHeight()));
        preview.setVisibility(View.VISIBLE);
    }

    private void hidePreview() {
        if (preview != null) preview.setVisibility(View.GONE);
    }

    /** 震动（强度在设定调，0 = 关） */
    private void tap() {
        if (vibStrength <= 0 || vibrator == null || !vibrator.hasVibrator()) return;
        try {
            if (vibrator.hasAmplitudeControl())
                vibrator.vibrate(VibrationEffect.createOneShot(14, Math.max(1, vibStrength * 255 / 100)));
            else
                vibrator.vibrate(VibrationEffect.createOneShot(6 + vibStrength / 6, VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Exception ignored) { }
    }

    private int halfGap() { return Math.round(dp(keyGap) / 2f); }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
