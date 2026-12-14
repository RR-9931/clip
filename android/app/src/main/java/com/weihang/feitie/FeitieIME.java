package com.weihang.feitie;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.ImageDecoder;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.inputmethodservice.InputMethodService;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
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
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.Reader;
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
 *  - 中文拼音（全拼 / 简拼 / 长句），选得越多越靠前，会自己造词
 *  - Emoji（常用的排最前）、GIF（GIPHY）
 *  - 上面那条：没在打字时 = 云剪贴板；在打拼音时 = 候选字
 */
public class FeitieIME extends InputMethodService {

    // ---- 共用（整个进程只载一次词库） ----
    private static PinyinEngine ENGINE;
    private static boolean ENGINE_LOADING;

    private static final long POLL_MS = 2500;
    private static final int SHOW_N = 15;
    private static final int P_KEYS = 0, P_EMOJI = 1, P_GIF = 2, P_MORE = 3;

    private Cloud cloud;
    private ClipboardManager cm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final ExecutorService gifExec = Executors.newFixedThreadPool(3);

    // 云剪贴板
    private final List<Cloud.Item> items = new ArrayList<>();
    private boolean busy = false, visible = false;
    private long freshId = 0;
    private String statusText = "";
    private boolean statusBad = false;

    // 画面
    private LinearLayout root, headBox, stripBox, panelBox;
    private boolean dark;
    private int cBg, cKey, cFunc, cText, cText2, cAcc, cOnAcc, cBad;
    private int panel = P_KEYS;

    // 键盘状态
    private int shift = 0;            // 0 小写，1 大写一次，2 锁定
    private long lastShiftTap = 0;
    private int layer = 0;            // 0 字母，1 数字符号，2 更多符号
    private boolean zh = true;        // 中文模式
    private boolean openQuote = true; // 中文引号“”交替

    // 拼音
    private final StringBuilder comp = new StringBuilder();
    private final List<PinyinEngine.Cand> picks = new ArrayList<>();
    private List<PinyinEngine.Cand> cands = new ArrayList<>();

    // GIF 搜索（打字进搜索框，不进 app）
    private boolean searchMode = false;
    private final StringBuilder searchBuf = new StringBuilder();

    // Emoji
    private List<String[]> emojiCats;   // [图标, emoji...]
    private int emojiCat = 0;           // 0 = 常用
    private LinkedHashMap<String, Integer> emojiCount;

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
    static {
        String[][] m = {{",", "，"}, {".", "。"}, {"?", "？"}, {"!", "！"}, {":", "："}, {";", "；"},
                {"(", "（"}, {")", "）"}, {"\\", "、"}, {"<", "《"}, {">", "》"}, {"[", "【"}, {"]", "】"},
                {"~", "～"}, {"…", "……"}, {"$", "¥"}};
        for (String[] p : m) ZH_PUNCT.put(p[0], p[1]);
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

    // =================================================================
    // 生命周期
    // =================================================================

    @Override public void onCreate() {
        super.onCreate();
        cloud = new Cloud(this);
        zh = cloud.zhMode();
        cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.addPrimaryClipChangedListener(clipListener);
        ensureEngine();
    }

    @Override public void onDestroy() {
        if (cm != null) cm.removePrimaryClipChangedListener(clipListener);
        saveUserDict();
        main.removeCallbacksAndMessages(null);
        exec.shutdown();
        gifExec.shutdownNow();
        super.onDestroy();
    }

    private void ensureEngine() {
        synchronized (FeitieIME.class) {
            if (ENGINE != null || ENGINE_LOADING) return;
            ENGINE_LOADING = true;
        }
        final File uf = new File(getFilesDir(), "user.tsv");
        new Thread(() -> {
            PinyinEngine e = new PinyinEngine();
            try (Reader r = new InputStreamReader(getAssets().open("dict.txt"), StandardCharsets.UTF_8)) {
                e.load(r);
                e.loadUser(uf);
            } catch (Exception ex) {
                main.post(() -> setStatus("✗ 词库载入失败：" + ex.getMessage(), true));
            }
            synchronized (FeitieIME.class) { ENGINE = e; ENGINE_LOADING = false; }
            main.post(() -> { if (comp.length() > 0) updateComp(); });
        }, "feitie-dict").start();
    }

    private void saveUserDict() {
        final PinyinEngine e = ENGINE;
        if (e == null) return;
        final File uf = new File(getFilesDir(), "user.tsv");
        new Thread(() -> e.saveUser(uf)).start();
    }

    @Override public boolean onEvaluateFullscreenMode() { return false; }

    @Override public View onCreateInputView() {
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            cBg = 0xFF15181D; cKey = 0xFF2C313A; cFunc = 0xFF3B424D; cText = 0xFFEEF1F5;
            cText2 = 0xFFB4BCC8; cAcc = 0xFF6AA8FF; cOnAcc = 0xFF0B1424; cBad = 0xFFFF8A80;
        } else {
            cBg = 0xFFE6EAF0; cKey = 0xFFFFFFFF; cFunc = 0xFFCCD4DF; cText = 0xFF161A22;
            cText2 = 0xFF4A5260; cAcc = 0xFF2F7DE1; cOnAcc = 0xFFFFFFFF; cBad = 0xFFB3261E;
        }
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(cBg);
        root.setPadding(dp(4), dp(2), dp(4), dp(6));

        headBox = hbox();
        root.addView(headBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(28)));
        stripBox = hbox();
        root.addView(stripBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)));
        panelBox = new LinearLayout(this);
        panelBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(panelBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(224)));

        renderAll();
        return root;
    }

    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        comp.setLength(0);
        picks.clear();
        cands = new ArrayList<>();
        searchMode = false;
        searchBuf.setLength(0);
        shift = 0;
        layer = 0;
        int cls = info.inputType & InputType.TYPE_MASK_CLASS;
        if (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE) layer = 1;
        if (panel == P_MORE) panel = P_KEYS;
        if (root != null) renderAll();
        visible = true;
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
        saveUserDict();
    }

    @Override public void onFinishInput() {
        super.onFinishInput();
        comp.setLength(0);
        picks.clear();
    }

    // =================================================================
    // 画面
    // =================================================================

    private void renderAll() {
        renderHead();
        renderStrip();
        renderPanel();
    }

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
            String pin = comp.length() > 0 ? " " + pretty(comp.toString()) : "";
            left.setText("🔍 " + searchBuf + pin + "▏");
            headBox.addView(smallBtn("搜", v -> runGifSearch()));
            headBox.addView(smallBtn("✕", v -> { searchMode = false; comp.setLength(0); panel = P_GIF; renderAll(); }));
        } else if (comp.length() > 0) {
            left.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            left.setTextColor(cAcc);
            left.setText(pretty(comp.toString()));
        } else {
            left.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            left.setEllipsize(TextUtils.TruncateAt.END);
            left.setTextColor(statusBad ? cBad : cText2);
            left.setText(statusText);
            headBox.addView(smallBtn("🌐", v -> switchToNextInputMethod(false), v -> { pickInputMethod(); return true; }));
            headBox.addView(smallBtn("⟳", v -> pull(true)));
            headBox.addView(smallBtn("⚙", v -> openSettings()));
        }
    }

    private String pretty(String s) {
        PinyinEngine e = ENGINE;
        return e != null && e.isLoaded() ? e.pretty(s) : s;
    }

    private void renderStrip() {
        if (stripBox == null) return;
        stripBox.removeAllViews();
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = hbox();
        row.setPadding(dp(2), 0, dp(2), 0);
        hs.addView(row);
        stripBox.addView(hs, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        if (comp.length() > 0) {
            if (ENGINE == null || !ENGINE.isLoaded()) {
                row.addView(label("词库载入中…"));
                return;
            }
            int n = Math.min(cands.size(), 30);
            for (int i = 0; i < n; i++) {
                final PinyinEngine.Cand c = cands.get(i);
                TextView t = new TextView(this);
                t.setText(c.word);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
                t.setTextColor(i == 0 ? cAcc : cText);
                t.setGravity(Gravity.CENTER);
                t.setPadding(dp(11), 0, dp(11), 0);
                t.setBackground(ripple(0x00000000, dp(10)));
                t.setOnClickListener(v -> { tap(v); pick(c); });
                row.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
            }
            if (cands.isEmpty()) row.addView(label("（没有候选，⏎ 直接打字母）"));
            if (cands.size() > 5) {
                TextView more = smallBtn(panel == P_MORE ? "▴" : "▾", v -> {
                    panel = panel == P_MORE ? P_KEYS : P_MORE;
                    renderStrip();
                    renderPanel();
                });
                more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
                more.setLayoutParams(new LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.MATCH_PARENT));
                stripBox.addView(more);
            }
            return;
        }
        if (searchMode) {
            row.addView(label("打字搜 GIF（中文英文都可以），按「搜」或 ⏎"));
            return;
        }
        // 云剪贴板
        if (!cloud.ready()) {
            row.addView(chip("还没配对 → 点我去设定", true, v -> openSettings(), null));
            return;
        }
        if (items.isEmpty()) {
            row.addView(chip("云剪贴板是空的，去别台设备 copy 点东西", false, null, null));
            return;
        }
        for (final Cloud.Item it : items) {
            String one = it.content.replaceAll("\\s+", " ").trim();
            if (one.length() > 22) one = one.substring(0, 22) + "…";
            String icon = cloud.device().equals(it.device) ? "" : devIcon(it.device) + " ";
            row.addView(chip(icon + one, it.id == freshId,
                    v -> {
                        out(it.content);
                        if (it.id == freshId) { freshId = 0; renderStrip(); }
                    },
                    v -> {
                        putLocalClip(it.content);
                        Toast.makeText(this, "放进手机剪贴板了", Toast.LENGTH_SHORT).show();
                        return true;
                    }));
        }
    }

    private void renderPanel() {
        if (panelBox == null) return;
        panelBox.removeAllViews();
        switch (panel) {
            case P_EMOJI: buildEmoji(); break;
            case P_GIF: buildGif(); break;
            case P_MORE: buildMore(); break;
            default: buildKeys();
        }
    }

    // =================================================================
    // 键盘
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
        panelBox.addView(charRow(L[0], 0));
        panelBox.addView(charRow(L[1], layer == 0 ? 0.5f : 0));

        LinearLayout r3 = row();
        if (layer == 0) {
            TextView sh = key(shift == 2 ? "⇪" : "⇧", 1.5f, true);
            if (shift > 0) { sh.setBackground(ripple(cAcc, dp(7))); sh.setTextColor(cOnAcc); }
            sh.setOnClickListener(v -> { tap(v); onShift(); });
            r3.addView(sh);
        } else {
            TextView sw = key(layer == 1 ? "=\\<" : "?123", 1.5f, true);
            sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            sw.setOnClickListener(v -> { tap(v); layer = layer == 1 ? 2 : 1; renderPanel(); });
            r3.addView(sw);
        }
        for (String s : L[2]) r3.addView(charKey(s, 1f));
        r3.addView(deleteKey(1.5f));
        panelBox.addView(r3);

        LinearLayout r4 = row();
        TextView mode = key(layer == 0 ? "?123" : "ABC", 1.4f, true);
        mode.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        mode.setOnClickListener(v -> { tap(v); layer = layer == 0 ? 1 : 0; renderPanel(); });
        r4.addView(mode);

        TextView emo = key("😊", 1.1f, true);
        emo.setOnClickListener(v -> { tap(v); if (comp.length() > 0) commitRaw(); panel = P_EMOJI; renderAll(); });
        r4.addView(emo);

        r4.addView(charKey(",", 1f));
        TextView space = key(zh ? "拼音" : "English", 3.4f, false);
        space.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        space.setTextColor(cText2);
        space.setOnClickListener(v -> { tap(v); onSpace(); });
        space.setOnLongClickListener(v -> { pickInputMethod(); return true; });
        r4.addView(space);
        r4.addView(charKey(".", 1f));

        TextView lang = key(zh ? "中" : "英", 1.1f, true);
        lang.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        if (zh) lang.setTextColor(cAcc);
        lang.setOnClickListener(v -> {
            tap(v);
            if (comp.length() > 0) commitRaw();
            zh = !zh;
            cloud.setZhMode(zh);
            renderAll();
        });
        r4.addView(lang);

        TextView enter = key(searchMode ? "搜" : "⏎", 1.5f, true);
        enter.setBackground(ripple(cAcc, dp(7)));
        enter.setTextColor(cOnAcc);
        enter.setOnClickListener(v -> { tap(v); onEnter(); });
        r4.addView(enter);
        panelBox.addView(r4);
    }

    private LinearLayout charRow(String[] keys, float sidePad) {
        LinearLayout r = row();
        if (sidePad > 0) r.addView(spacer(sidePad));
        for (String s : keys) r.addView(charKey(s, 1f));
        if (sidePad > 0) r.addView(spacer(sidePad));
        return r;
    }

    private TextView charKey(final String s, float w) {
        final boolean letter = layer == 0 && s.length() == 1 && Character.isLetter(s.charAt(0));
        String lbl = s;
        if (letter && shift > 0) lbl = s.toUpperCase();
        else if (!letter && zh && ZH_PUNCT.containsKey(s)) lbl = ZH_PUNCT.get(s);
        else if (!letter && zh && s.equals("\"")) lbl = "“”";
        TextView t = key(lbl, w, false);
        t.setOnClickListener(v -> {
            tap(v);
            if (letter) onLetter(s);
            else onSymbol(s);
        });
        return t;
    }

    private TextView deleteKey(float w) {
        TextView del = key("⌫", w, true);
        del.setOnTouchListener((v, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    tap(v);
                    onDelete();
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
        return del;
    }

    // ---------------- 按键动作 ----------------

    private void onLetter(String s) {
        boolean up = shift > 0;
        if (zh && !up) {
            comp.append(s);
            updateComp();
        } else {
            if (comp.length() > 0) commitRaw();
            out(up ? s.toUpperCase() : s);
        }
        if (shift == 1) { shift = 0; renderPanel(); }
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

    private void onSpace() {
        if (comp.length() > 0) { pickFirstOrRaw(); return; }
        out(" ");
    }

    private void onEnter() {
        if (comp.length() > 0) { commitRaw(); return; }
        if (searchMode) { runGifSearch(); return; }
        EditorInfo ei = getCurrentInputEditorInfo();
        boolean noAction = ei == null
                || (ei.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
                || (ei.inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        if (noAction || !sendDefaultEditorAction(true)) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
    }

    private void onDelete() {
        if (comp.length() > 0) {
            comp.deleteCharAt(comp.length() - 1);
            if (comp.length() == 0) picks.clear();
            updateComp();
            return;
        }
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
        if (searchMode) {
            searchBuf.append(s);
            renderHead();
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) ic.commitText(s, 1);
    }

    // ---------------- 拼音 ----------------

    private void updateComp() {
        PinyinEngine e = ENGINE;
        if (comp.length() == 0) {
            cands = new ArrayList<>();
            if (!searchMode) {
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) ic.finishComposingText();
            }
            if (panel == P_MORE) panel = P_KEYS;
        } else {
            cands = e != null ? e.query(comp.toString(), 80) : new ArrayList<>();
            if (!searchMode) {
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) ic.setComposingText(comp.toString().replace("'", ""), 1);
            }
        }
        renderHead();
        renderStrip();
        if (panel == P_MORE || comp.length() == 0) renderPanel();
    }

    private void pickFirstOrRaw() {
        if (!cands.isEmpty()) pick(cands.get(0));
        else commitRaw();
    }

    private void pick(PinyinEngine.Cand c) {
        InputConnection ic = searchMode ? null : getCurrentInputConnection();
        if (ic != null) ic.beginBatchEdit();
        if (searchMode) searchBuf.append(c.word);
        else if (ic != null) ic.commitText(c.word, 1);

        PinyinEngine e = ENGINE;
        if (e != null) e.picked(c.word, c.py);
        picks.add(c);
        comp.delete(0, Math.min(c.consumed, comp.length()));
        while (comp.length() > 0 && comp.charAt(0) == '\'') comp.deleteCharAt(0);
        if (comp.length() == 0) {
            if (picks.size() >= 2 && e != null) {
                StringBuilder w = new StringBuilder(), py = new StringBuilder();
                for (PinyinEngine.Cand p : picks) {
                    w.append(p.word);
                    if (py.length() > 0) py.append(' ');
                    py.append(p.py);
                }
                e.learnPhrase(w.toString(), py.toString());
            }
            picks.clear();
        }
        updateComp();
        if (ic != null) ic.endBatchEdit();
    }

    private void commitRaw() {
        String raw = comp.toString().replace("'", "");
        comp.setLength(0);
        picks.clear();
        InputConnection ic = searchMode ? null : getCurrentInputConnection();
        if (searchMode) searchBuf.append(raw);
        else if (ic != null) ic.commitText(raw, 1);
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
                t.setText(list.get(p).word);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                t.setTextColor(cText);
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                t.setBackground(ripple(cKey, dp(8)));
                t.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
                return t;
            }
        });
        g.setOnItemClickListener((parent, v, p, id) -> { tap(v); pick(list.get(p)); });
        panelBox.addView(g, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    }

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
        emojiCount = new LinkedHashMap<>();
        String raw = cloud.prefs().getString("emojiCount", "");
        for (String p : raw.split("\u0001")) {
            int i = p.lastIndexOf('\u0002');
            if (i <= 0) continue;
            try { emojiCount.put(p.substring(0, i), Integer.parseInt(p.substring(i + 1))); } catch (NumberFormatException ignored) { }
        }
        if (emojiCount.isEmpty()) emojiCat = 1;
    }

    private List<String> recentEmoji() {
        List<Map.Entry<String, Integer>> l = new ArrayList<>(emojiCount.entrySet());
        Collections.reverse(l);   // 同样次数时，最近用的先（后加的在后面）
        Collections.sort(l, (a, b) -> b.getValue() - a.getValue());
        List<String> out = new ArrayList<>();
        for (int i = 0; i < l.size() && i < 40; i++) out.add(l.get(i).getKey());
        return out;
    }

    private void usedEmoji(String e) {
        Integer c = emojiCount.remove(e);   // 先删再放 → 移到最后 = 最近
        emojiCount.put(e, c == null ? 1 : c + 1);
        while (emojiCount.size() > 120) {   // 太多 → 删最少用的
            String worst = null; int min = Integer.MAX_VALUE;
            for (Map.Entry<String, Integer> x : emojiCount.entrySet()) if (x.getValue() < min) { min = x.getValue(); worst = x.getKey(); }
            emojiCount.remove(worst);
        }
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Integer> x : emojiCount.entrySet()) {
            if (b.length() > 0) b.append('\u0001');
            b.append(x.getKey()).append('\u0002').append(x.getValue());
        }
        cloud.prefs().edit().putString("emojiCount", b.toString()).apply();
    }

    private void buildEmoji() {
        loadEmoji();
        // 分类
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
        if (emojiCat == 0) list = recentEmoji();
        else {
            String[] c = emojiCats.get(Math.min(emojiCat, emojiCats.size()) - 1);
            list = Arrays.asList(c).subList(1, c.length);
        }
        if (list.isEmpty()) {
            TextView t = label("还没用过 emoji，用多几个这里就会排出你最常用的");
            t.setGravity(Gravity.CENTER);
            panelBox.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            GridView g = new GridView(this);
            g.setNumColumns(8);
            g.setAdapter(new BaseAdapter() {
                @Override public int getCount() { return list.size(); }
                @Override public Object getItem(int p) { return list.get(p); }
                @Override public long getItemId(int p) { return p; }
                @Override public View getView(int p, View cv, ViewGroup parent) {
                    TextView t = cv instanceof TextView ? (TextView) cv : new TextView(FeitieIME.this);
                    t.setText(list.get(p));
                    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
                    t.setGravity(Gravity.CENTER);
                    t.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
                    return t;
                }
            });
            g.setOnItemClickListener((parent, v, p, id) -> {
                tap(v);
                String e = list.get(p);
                out(e);
                usedEmoji(e);
            });
            panelBox.addView(g, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        panelBox.addView(bottomRow(null));
    }

    /** emoji / GIF 面板最下面一行：ABC、中间、删除 */
    private LinearLayout bottomRow(View middle) {
        LinearLayout r = row();
        TextView abc = key("ABC", 1.5f, true);
        abc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        abc.setOnClickListener(v -> { tap(v); panel = P_KEYS; renderAll(); });
        r.addView(abc);
        if (middle == null) {
            TextView space = key(" ", 4f, false);
            space.setOnClickListener(v -> { tap(v); out(" "); });
            r.addView(space);
        } else {
            middle.setLayoutParams(new LinearLayout.LayoutParams(0, dp(48), 4f));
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
            g.setOnItemClickListener((parent, v, p, id) -> { tap(v); sendGif(list.get(p)); });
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
        gifExec.execute(() -> {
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
        gifExec.execute(() -> {
            try {
                byte[] b = Cloud.getBytes(g.full);
                File dir = new File(getCacheDir(), "gifs");
                if (!dir.exists()) dir.mkdirs();
                File[] old = dir.listFiles();
                if (old != null && old.length > 40) {
                    Arrays.sort(old, (x, y) -> Long.compare(x.lastModified(), y.lastModified()));
                    for (int i = 0; i < old.length - 30; i++) old[i].delete();
                }
                final File f = new File(dir, g.id.replaceAll("[^A-Za-z0-9_-]", "") + ".gif");
                try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(b); }
                main.post(() -> commitGif(f, g));
            } catch (Exception e) {
                main.post(() -> setStatus("✗ GIF 下载失败：" + e.getMessage(), true));
            }
        });
    }

    private void commitGif(File f, Gif g) {
        InputConnection ic = getCurrentInputConnection();
        EditorInfo ei = getCurrentInputEditorInfo();
        if (ic == null) return;
        boolean accepts = false;
        if (ei != null && ei.contentMimeTypes != null)
            for (String m : ei.contentMimeTypes) if (ClipDescription.compareMimeTypes("image/gif", m)) accepts = true;
        boolean ok = false;
        if (accepts) {
            Uri uri = Uri.parse("content://" + GifProvider.AUTH + "/" + f.getName());
            InputContentInfo info = new InputContentInfo(uri,
                    new ClipDescription("GIF", new String[]{"image/gif"}),
                    g.page.isEmpty() ? null : Uri.parse(g.page));
            ok = ic.commitContent(info, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null);
        }
        if (ok) setStatus("✓ GIF 发了", false);
        else {
            ic.commitText(g.full, 1);
            Toast.makeText(this, "这个 app 不收键盘 GIF，帮你贴了链接", Toast.LENGTH_SHORT).show();
            setStatus("● 已同步 · " + cloud.device(), false);
        }
    }

    // =================================================================
    // 云剪贴板同步
    // =================================================================

    private String readLocalClip() {
        try {
            if (cm == null) return null;
            ClipData cd = cm.getPrimaryClip();
            if (cd == null || cd.getItemCount() == 0) return null;
            CharSequence s = cd.getItemAt(0).coerceToText(this);
            return s == null ? null : s.toString();
        } catch (Exception e) {
            return null;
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
                putLocalClip(newest.content);
            }
            cloud.setLastId(top);
        }
        setStatus("● 已同步 · " + cloud.device(), false);
        if ((since == 0 || !got.isEmpty()) && comp.length() == 0 && !searchMode) renderStrip();
    }

    private void putLocalClip(String text) {
        if (cm == null || text == null) return;
        cloud.setLastLocal(text);
        try { cm.setPrimaryClip(ClipData.newPlainText("飞贴", text)); } catch (Exception ignored) { }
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
        v.setLayoutParams(new LinearLayout.LayoutParams(0, dp(48), w));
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

    private TextView key(String label, float w, boolean func) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(cText);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, label.codePointCount(0, label.length()) > 1 ? 16 : 21);
        t.setBackground(ripple(func ? cFunc : cKey, dp(7)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), w);
        lp.setMargins(dp(3), dp(4), dp(3), dp(4));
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
        t.setOnClickListener(v -> { tap(v); l.onClick(v); });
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
        if (click != null) t.setOnClickListener(v -> { tap(v); click.onClick(v); });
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
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(40), LinearLayout.LayoutParams.MATCH_PARENT));
        t.setOnClickListener(v -> { tap(v); l.onClick(v); });
        if (ll != null) t.setOnLongClickListener(ll);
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

    private void openSettings() {
        Intent i = new Intent(this, SettingsActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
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
