#!/usr/bin/env python3
"""Lightweight HTTP download portal for BilibiliTV APK & TV sideload guide."""
import http.server
import os
import socketserver

PORT = int(os.environ.get("PORT", "8765"))
APK_PATH = "/home/antigravity/bilibili-tv/build/BilibiliTV-1.0.0.apk"
ZIP_PATH = "/home/antigravity/bilibili-tv-full-20261209.zip"

HTML_PAGE = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>哔哩哔哩 TV - 安装包下载与电视实测中心</title>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  body {
    margin: 0; padding: 28px 20px 48px;
    background: #0B0E14; color: #F4F6FA;
    font-family: -apple-system, BlinkMacSystemFont, "PingFang SC", "Noto Sans CJK SC", sans-serif;
  }
  .wrap { max-width: 820px; margin: 0 auto; }
  .hero {
    background: linear-gradient(135deg, #161B28 0%, #1E1524 100%);
    border: 1px solid rgba(255, 102, 153, 0.32);
    border-radius: 20px; padding: 26px 28px; margin-bottom: 20px;
  }
  .badge {
    display: inline-block; padding: 4px 12px; border-radius: 999px;
    background: rgba(255, 102, 153, 0.16); color: #FF7AA8;
    font-size: 12px; font-weight: 700; margin-bottom: 10px;
  }
  h1 { margin: 0 0 8px; font-size: 24px; letter-spacing: -0.01em; }
  h1 span { color: #FF6699; }
  p.sub { margin: 0 0 20px; color: #AAB3C5; font-size: 14px; line-height: 1.6; }
  .btns { display: flex; flex-wrap: wrap; gap: 12px; }
  a.btn {
    display: inline-flex; align-items: center; gap: 8px;
    padding: 12px 22px; border-radius: 999px; text-decoration: none;
    font-size: 14.5px; font-weight: 700; transition: transform .12s ease, opacity .12s ease;
  }
  a.btn:hover { transform: translateY(-1px); opacity: 0.95; }
  a.primary { background: #FF6699; color: #18060D; }
  a.secondary { background: #21283A; color: #F4F6FA; border: 1px solid rgba(255,255,255,0.14); }
  .meta { margin-top: 14px; font-size: 12px; color: #848FA3; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; word-break: break-all; }
  .card {
    background: #141823; border: 1px solid rgba(255,255,255,0.09);
    border-radius: 16px; padding: 20px 22px; margin-bottom: 14px;
  }
  .card h2 { margin: 0 0 10px; font-size: 16px; color: #FF85AD; }
  .row { display: flex; gap: 10px; flex-wrap: wrap; margin-bottom: 10px; }
  input {
    flex: 1; min-width: 200px; background: #0D1018; color: #F4F6FA;
    border: 1px solid rgba(255,255,255,0.16); border-radius: 10px;
    padding: 10px 14px; font-size: 14px; outline: none;
  }
  input:focus { border-color: #FF6699; }
  button.copy {
    background: #00AEEC; color: #04131A; border: 0; border-radius: 10px;
    padding: 10px 18px; font-size: 13.5px; font-weight: 700; cursor: pointer;
  }
  pre {
    margin: 0; padding: 12px 14px; border-radius: 10px;
    background: #0A0D13; border: 1px solid rgba(255,255,255,0.08);
    color: #7EE787; font-size: 12.5px; overflow-x: auto; line-height: 1.55;
  }
  ul { margin: 6px 0 0; padding-left: 18px; color: #C6CDD9; font-size: 13.5px; line-height: 1.7; }
</style>
</head>
<body>
<div class="wrap">
  <div class="hero">
    <div class="badge">v1 / v2 / v3 全签名通过 · ARMv7 / ARM64 / x86 全电视架构通用</div>
    <h1>哔哩哔哩 <span>TV</span> 实机安装包下载</h1>
    <p class="sub">无任何 .so 原生架构兼容包袱，支持 Android 6.0 ~ Android 14+ 全品牌智能电视、投影仪与电视盒子（免登录即享 720P 高清 + 双源防丢 60fps 弹幕，扫码登录解锁大会员 4K / 1080P60）。</p>
    <div class="btns">
      <a class="btn primary" href="/BilibiliTV-1.0.0.apk" download="BilibiliTV-1.0.0.apk">⬇ 下载 BilibiliTV-1.0.0.apk (3.8 MB)</a>
      <a class="btn secondary" href="/BilibiliTV-1.0.0.apk.1" download="BilibiliTV-1.0.0.apk.1">海信电视专用 (.apk.1)</a>
      <a class="btn secondary" href="/bilibili-tv-full-20261209.zip" download="bilibili-tv-full-20261209.zip">下载完整源码+APK归档 (26 MB)</a>
    </div>
    <div class="meta">包名: tv.bilibili.lite · 版本: 1.0.0 (1000) · SHA-256: 7922892332be694a79aa56185fe7d71ffb9f93d54b4281d745cccf381a1f2ad5</div>
  </div>

  <div class="card">
    <h2>方式一（最快 · 免 U 盘）：Mac 终端无线 ADB 一键装进电视并自动启动</h2>
    <div class="row">
      <input id="ip" value="192.168.31.88" placeholder="输入电视局域网 IP（如 192.168.31.88）" oninput="upd()">
      <button class="copy" id="cbtn" onclick="cp()">复制一键安装命令</button>
    </div>
    <pre id="cmd"></pre>
    <ul>
      <li>在电视「设置 → 关于本机」连按 7 次确认键开启开发者模式，打开<b>「ADB 调试」</b>；首次连接时在电视弹窗点「一律允许」。</li>
      <li>若 Mac 尚未安装 <code>adb</code>，先运行一次：<code>brew install --cask android-platform-tools</code></li>
    </ul>
  </div>

  <div class="card">
    <h2>方式二（免命令行 · 免 U 盘）：局域网远程传包 / U 盘安装</h2>
    <ul>
      <li><b>小米 / 红米电视 &amp; 盒子</b>：打开电视「高清播放器 / 应用商店 → 远程安装」或「小米电视助手」，浏览器打开电视显示的局域网网址，将刚下载的 <code>BilibiliTV-1.0.0.apk</code> 拖入网页即自动安装。</li>
      <li><b>当贝 / 极米 / 坚果投影仪，或已装当贝市场 / 欢视助手的电视</b>：打开「远程快传」，电脑浏览器拖入 <code>BilibiliTV-1.0.0.apk</code> 一键推送。</li>
      <li><b>索尼 / TCL / 雷鸟 / 海信 / 创维 U 盘直插</b>：拷入 FAT32 U 盘插到电视 USB 口，在电视「文件管理 / 应用助手」中点击安装（海信若不显示 .apk 文件请下载上方 <code>.apk.1</code> 版本）。</li>
    </ul>
  </div>
</div>
<script>
function upd() {
  var ip = (document.getElementById('ip').value || '').trim() || '<电视IP>';
  var host = ip.indexOf(':') >= 0 ? ip : (ip + ':5555');
  document.getElementById('cmd').textContent =
    'adb connect ' + host + ' && adb install -r ~/Downloads/BilibiliTV-1.0.0.apk && adb shell am start -n tv.bilibili.lite/.MainActivity';
}
function cp() {
  navigator.clipboard.writeText(document.getElementById('cmd').textContent);
  var b = document.getElementById('cbtn');
  b.textContent = '已复制！';
  setTimeout(function(){ b.textContent = '复制一键安装命令'; }, 1800);
}
upd();
</script>
</body>
</html>
"""


class Handler(http.server.BaseHTTPRequestHandler):
    def do_HEAD(self):
        self._handle(head_only=True)

    def do_GET(self):
        self._handle(head_only=False)

    def _handle(self, head_only=False):
        path = self.path.split("?", 1)[0]
        if path in ("/BilibiliTV-1.0.0.apk", "/BilibiliTV.apk"):
            self._send_file(APK_PATH, "BilibiliTV-1.0.0.apk", "application/vnd.android.package-archive", head_only)
        elif path == "/BilibiliTV-1.0.0.apk.1":
            self._send_file(APK_PATH, "BilibiliTV-1.0.0.apk.1", "application/octet-stream", head_only)
        elif path == "/bilibili-tv-full-20261209.zip":
            self._send_file(ZIP_PATH, "bilibili-tv-full-20261209.zip", "application/zip", head_only)
        else:
            body = HTML_PAGE.encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            if not head_only:
                self.wfile.write(body)

    def _send_file(self, fpath, download_name, mime, head_only=False):
        if not os.path.isfile(fpath):
            self.send_error(404, "File not found")
            return
        size = os.path.getsize(fpath)
        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Disposition", f'attachment; filename="{download_name}"')
        self.send_header("Content-Length", str(size))
        self.send_header("Cache-Control", "no-cache")
        self.end_headers()
        if head_only:
            return
        with open(fpath, "rb") as f:
            while True:
                chunk = f.read(65536)
                if not chunk:
                    break
                self.wfile.write(chunk)

    def log_message(self, fmt, *args):
        pass


class ThreadedServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    allow_reuse_address = True


if __name__ == "__main__":
    srv = ThreadedServer(("0.0.0.0", PORT), Handler)
    print(f"APK Download Portal serving on http://localhost:{PORT}", flush=True)
    srv.serve_forever()
