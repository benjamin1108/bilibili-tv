# BilibiliTV 电视应用更新

从「我的 → 检查更新」进入。首页空闲时每天最多自动检查一次，选择稍后提醒会暂缓同一版本三天。手动检查始终可用。

首次使用请从[本仓库的发布页](https://github.com/benjamin1108/bilibili-tv/releases)下载 `BilibiliTV-1.2.3.apk` 或更新版本。应用会检查下载大小、SHA-256、包名、版本和签名，安装前仍需在电视系统中确认。只在系统询问时为本应用授权安装。

**首次切换签名** 从 1.2.3 开始使用独立的固定发布证书。旧签名和本地调试版不能直接覆盖安装。先核对来源、备份可导出的数据并确认能重新登录，再决定是否卸载旧版。卸载会清除应用数据。以后请始终使用同一签名。

证书 SHA-256 为 `61b5a473e7f65b3cf9c615163aecfb963345a93f8f00998787e1ecdaed3fca46`。

## 发布流程

1. 在 `AndroidManifest.xml` 同时提高 `versionCode` 和 `versionName`，版本名使用三段数字。更新 `.github/release-notes.txt` 中的电视提示。
2. 合并到 `main` 后，**Android TV release** 会构建并核验安装包。仅当版本提高时才会自动发布。普通代码更新只构建。不需要另推标签。
3. 也可在 Actions 选择 **Android TV release → Run workflow → main**，补发未成功发布的当前版本。已发布的同名版本保持原样。出现残留草稿或冲突标签时先核查原因。
4. 下载页包含版本化 APK、对应的 `.sha256` 和 `update.json`。工作流中间产物不用于安装。

## 签名与故障处理

每个仓库单独配置 Actions Secrets。用 `TV_KEYSTORE_BASE64` 保存 PKCS#12 文件的 Base64，别名为 `tvrelease`。`TV_STORE_PASSWORD` 同时用于密钥库和私钥。缺少任一项或实际证书与 `.github/release.mjs` 固定的指纹不同，发布即停止。备份这套签名，禁止把私钥或口令提交到 Git。

检查版本和发布清单可运行 `node --test .github/release.test.mjs`。本地开发构建不能替代发布渠道中的签名 APK。
