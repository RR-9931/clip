# 飞贴 · 这边 copy，那边 paste

网页：https://rr-9931.github.io/clip/

| 文件 | 干嘛的 |
|---|---|
| `index.html` `manifest.json` `sw.js` `icon*` | 网页版（电脑 / iPad / 手机都能开） |
| `setup.sql` | 贴进 Supabase（书斋那个项目）SQL Editor 跑一次 |
| `feitie_pc.pyw` | Windows 自动同步（网页「设定」下载的版本已填好配对码，用那个） |
| `android/` | Android 键盘源码 |
| `.github/workflows/apk.yml` | 推上 GitHub 后自动打包 APK → Releases → `feitie.apk` |

## 第一次装
1. GitHub 开新 repo **`clip`**（Public），把这个文件夹里的东西全部上传（包括 `.github` 和 `android` 文件夹），Commit。
2. repo → Settings → Pages → Branch 选 `main` / `(root)` → Save。
3. Supabase（书斋项目）→ SQL Editor → 贴 `setup.sql` → Run。
4. repo → Actions → 等「打包 APK」变绿（约 3–5 分钟）。红色的话把错误贴给 Claude。
5. 电脑开 https://rr-9931.github.io/clip/ → 「建立同步」→ 设定 → 复制配对码 / 下载 Windows 小程序 / 下载 APK。
