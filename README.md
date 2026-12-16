# 飞贴 · 这边 copy，那边 paste

网页：https://rr-9931.github.io/clip/

| 文件 | 干嘛的 |
|---|---|
| `index.html` `manifest.json` `sw.js` `icon*` | 网页版（电脑 / iPad / 手机都能开） |
| `setup.sql` | 贴进 Supabase（书斋那个项目）SQL Editor 跑一次 |
| `setup2.sql` | 第二版（图片 + 词库同步），在 setup.sql 之后跑一次 |
| `setup3.sql` | 第三版（云端保留天数），在 setup2.sql 之后跑一次 |
| `setup4.sql` | 第四版（传文件，每个 ≤ 20MB，留最新 10 个），在 setup3.sql 之后跑一次 |
| `feitie_pc.pyw` | Windows 自动同步（网页「设定」下载的版本已填好配对码，用那个） |
| `android/` | Android 键盘源码 |
| `.github/workflows/apk.yml` | 推上 GitHub 后自动打包 APK → Releases → `feitie.apk` |

## 第一次装
1. GitHub 开新 repo **`clip`**（Public），把这个文件夹里的东西全部上传（包括 `.github` 和 `android` 文件夹），Commit。
2. repo → Settings → Pages → Branch 选 `main` / `(root)` → Save。
3. Supabase（书斋项目）→ SQL Editor → 贴 `setup.sql` → Run。
4. repo → Actions → 等「打包 APK」变绿（约 3–5 分钟）。红色的话把错误贴给 Claude。
5. 电脑开 https://rr-9931.github.io/clip/ → 「建立同步」→ 设定 → 复制配对码 / 下载 Windows 小程序 / 下载 APK。

## 键盘功能
- 26 键 / 9 键（长按「中」切换），按键高度、字体、震动可调
- 每个键往下滑出数字/标点；空白键左右滑移光标
- 快捷短语、用户词库云同步、图片在手机/电脑/iPad 之间飞
- 中文拼音：全拼 / 简拼 / 混拼 / 长句；越常选越靠前，会自己造词（存在手机 app 里的 user.tsv）
- Emoji：🕘 常用（按使用次数排）+ 9 个分类
- GIF：GIPHY，要在 app 设定里填免费 API key
- 中/英切换，中文模式全角标点

## 词库来源
`android/app/src/main/assets/dict.txt` 由 [雾凇拼音 rime-ice](https://github.com/iDvel/rime-ice) 的 8105 字表和 base 词库（词频 ≥ 1000）转换，授权 GPL-3.0。
Emoji 列表来自 unicode-emoji-json（MIT）。
