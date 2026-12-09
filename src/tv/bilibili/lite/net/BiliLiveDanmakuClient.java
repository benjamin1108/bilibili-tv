package tv.bilibili.lite.net;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import tv.bilibili.lite.model.DanmakuElem;
import tv.bilibili.lite.util.Diag;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * B 站直播间双通道实时弹幕客户端：
 * 1) 主通道：基于 SSLSocket 的原生 WebSocket (wss://broadcastlv.chat.bilibili.com:443/sub)
 *    16 字节二进制封包协议（protover=2 Zlib 压缩，无需任何第三方 Brotli 原生库）；
 * 2) 种子与自动降级兜底通道：HTTP 历史弹幕轮询（xlive/web-room/v1/dM/gethistory），
 *    进房秒出近期弹幕，并在受限网络阻断 WSS 时自动无缝接管！
 */
public final class BiliLiveDanmakuClient {
    public interface Listener {
        void onDanmaku(DanmakuElem elem, String senderName);
        void onPopularity(long popularity);
    }

    private final long roomId;
    private final long loginUid;
    private final CookieStore cookies;
    private final WbiSigner wbi;
    private final Listener listener;
    private volatile boolean running;
    private volatile Thread wsThread;
    private volatile SSLSocket activeSocket;
    private final LinkedHashSet<String> recentDedupe = new LinkedHashSet<>();

    public BiliLiveDanmakuClient(long roomId, long loginUid, CookieStore cookies,
                                 WbiSigner wbi, Listener listener) {
        this.roomId = roomId;
        this.loginUid = loginUid;
        this.cookies = cookies;
        this.wbi = wbi;
        this.listener = listener;
    }

    public synchronized void start() {
        if (running || roomId <= 0) return;
        running = true;
        wsThread = new Thread(this::runLoop, "bili-live-dm-" + roomId);
        wsThread.setDaemon(true);
        wsThread.start();
    }

    public synchronized void stop() {
        running = false;
        SSLSocket s = activeSocket;
        activeSocket = null;
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
        Thread t = wsThread;
        wsThread = null;
        if (t != null) t.interrupt();
    }

    private void runLoop() {
        // Step 1: Immediately seed initial room history via HTTP so viewer sees chat right away
        pollHttpHistoryOnce();

        int failures = 0;
        while (running) {
            try {
                connectAndConsumeWebSocket();
                failures = 0;
            } catch (Exception e) {
                failures++;
                Diag.w("live-dm", "WSS disconnected (" + e.getClass().getSimpleName() + "), fallback poll #" + failures);
                // While reconnecting or if WSS is blocked, keep room danmaku alive via HTTP history polling!
                for (int k = 0; k < 3 && running; k++) {
                    pollHttpHistoryOnce();
                    sleepQuiet(2500L);
                }
            }
        }
    }

    private void pollHttpHistoryOnce() {
        if (!running) return;
        try {
            Map<String, String> h = Http.map("Referer", "https://live.bilibili.com/" + roomId);
            Http.Resp r = Http.get("https://api.live.bilibili.com/xlive/web-room/v1/dM/gethistory?roomid=" + roomId,
                    h, cookies);
            if (r.status == 200 && r.text != null) {
                JSONObject root = new JSONObject(r.text);
                JSONObject data = root.optJSONObject("data");
                if (data == null) return;
                JSONArray room = data.optJSONArray("room");
                if (room == null) return;
                for (int i = 0; i < room.length() && running; i++) {
                    JSONObject item = room.optJSONObject(i);
                    if (item == null) continue;
                    String text = ProtoWire.sanitizeText(item.optString("text", ""));
                    String nick = item.optString("nickname", "");
                    String timeline = item.optString("timeline", "");
                    if (text.isEmpty()) continue;
                    String key = timeline + "|" + nick + "|" + text;
                    if (!markSeen(key)) continue;
                    DanmakuElem elem = new DanmakuElem();
                    elem.content = text;
                    elem.colorRgb = 0xFFFFFF;
                    elem.mode = 1;
                    elem.live = true;
                    if (listener != null) listener.onDanmaku(elem, nick);
                }
            }
        } catch (Exception ignored) {}
    }

    private void connectAndConsumeWebSocket() throws Exception {
        String host = "broadcastlv.chat.bilibili.com";
        int wssPort = 443;
        String token = "";

        try {
            String q = wbi.signQuery(Http.map("id", String.valueOf(roomId), "type", "0"));
            Http.Resp r = Http.get("https://api.live.bilibili.com/xlive/web-room/v1/index/getDanmuInfo?" + q,
                    Http.map("Referer", "https://live.bilibili.com/" + roomId), cookies);
            if (r.status == 200 && r.text != null) {
                JSONObject root = new JSONObject(r.text);
                JSONObject d = root.optJSONObject("data");
                if (d != null) {
                    token = d.optString("token", "");
                    JSONArray hosts = d.optJSONArray("host_list");
                    if (hosts != null && hosts.length() > 0) {
                        JSONObject h0 = hosts.optJSONObject(0);
                        if (h0 != null) {
                            host = h0.optString("host", host);
                            wssPort = h0.optInt("wss_port", 443);
                        }
                    }
                }
            }
        } catch (Exception ignored) {}

        SSLSocket sock = (SSLSocket) SSLSocketFactory.getDefault().createSocket(host, wssPort);
        sock.setSoTimeout(45000);
        sock.startHandshake();
        activeSocket = sock;

        OutputStream out = sock.getOutputStream();
        InputStream in = sock.getInputStream();

        // Perform RFC-6455 WebSocket Upgrade Handshake
        byte[] nonce = new byte[16];
        new SecureRandom().nextBytes(nonce);
        String wsKey = Base64.encodeToString(nonce, Base64.NO_WRAP);
        String req = "GET /sub HTTP/1.1\r\n"
                + "Host: " + host + ":" + wssPort + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Origin: https://live.bilibili.com\r\n"
                + "User-Agent: " + Http.UA + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "Sec-WebSocket-Key: " + wsKey + "\r\n\r\n";
        out.write(req.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();

        String statusLine = readHttpHeader(in);
        if (!statusLine.contains("101")) {
            throw new IOException("WS upgrade rejected: " + statusLine);
        }

        // Send Op=7 Auth Packet (protover=2 requests standard Zlib compression)
        JSONObject auth = new JSONObject();
        auth.put("uid", loginUid > 0 ? loginUid : 0);
        auth.put("roomid", roomId);
        auth.put("protover", 2);
        String buvid3 = cookies != null ? cookies.get("buvid3") : "";
        if (!buvid3.isEmpty()) auth.put("buvid", buvid3);
        auth.put("platform", "web");
        auth.put("type", 2);
        if (!token.isEmpty()) auth.put("key", token);
        sendWsBinary(out, packBiliPacket(7, auth.toString().getBytes(StandardCharsets.UTF_8)));

        // Background 28s heartbeat sender (Op=2)
        Thread hb = new Thread(() -> {
            while (running && activeSocket == sock && !sock.isClosed()) {
                sleepQuiet(28000L);
                if (!running || activeSocket != sock) break;
                try {
                    sendWsBinary(out, packBiliPacket(2, "[object Object]".getBytes(StandardCharsets.UTF_8)));
                } catch (Exception e) {
                    break;
                }
            }
        }, "bili-live-hb");
        hb.setDaemon(true);
        hb.start();

        DataInputStream dis = new DataInputStream(in);
        while (running && activeSocket == sock) {
            byte[] wsPayload = readWsFrame(dis, out);
            if (wsPayload == null) break;
            if (wsPayload.length >= 16) {
                parseBiliPackets(wsPayload, 0, wsPayload.length);
            }
        }
    }

    private void parseBiliPackets(byte[] buf, int offset, int limit) {
        int pos = offset;
        while (pos + 16 <= limit) {
            ByteBuffer bb = ByteBuffer.wrap(buf, pos, 16);
            int packetLen = bb.getInt();
            short headLen = bb.getShort();
            short ver = bb.getShort();
            int op = bb.getInt();
            bb.getInt(); // seq
            if (packetLen < 16 || headLen < 16 || pos + packetLen > limit) break;

            int bodyStart = pos + headLen;
            int bodyLen = packetLen - headLen;
            if (op == 3 && bodyLen >= 4) {
                long pop = ByteBuffer.wrap(buf, bodyStart, 4).getInt() & 0xFFFFFFFFL;
                if (listener != null) listener.onPopularity(pop);
            } else if (op == 5 && bodyLen > 0) {
                if (ver == 2) {
                    byte[] inflated = inflateZlib(buf, bodyStart, bodyLen);
                    if (inflated != null && inflated.length >= 16) {
                        parseBiliPackets(inflated, 0, inflated.length);
                    }
                } else if (ver == 0 || ver == 1) {
                    String json = new String(buf, bodyStart, bodyLen, StandardCharsets.UTF_8);
                    handleCommandJson(json);
                }
            }
            pos += packetLen;
        }
    }

    private void handleCommandJson(String json) {
        try {
            JSONObject obj = new JSONObject(json);
            String cmd = obj.optString("cmd", "");
            if (cmd.startsWith("DANMU_MSG")) {
                JSONArray info = obj.optJSONArray("info");
                if (info == null || info.length() < 2) return;
                String text = ProtoWire.sanitizeText(info.optString(1, ""));
                if (text.isEmpty()) return;
                int mode = 1;
                int color = 0xFFFFFF;
                JSONArray meta = info.optJSONArray(0);
                if (meta != null && meta.length() > 3) {
                    mode = meta.optInt(1, 1);
                    color = meta.optInt(3, 0xFFFFFF) & 0x00FFFFFF;
                }
                String nick = "";
                JSONArray user = info.optJSONArray(2);
                if (user != null && user.length() > 1) {
                    nick = user.optString(1, "");
                }
                String dedupKey = (System.currentTimeMillis() / 2000L) + "|" + nick + "|" + text;
                markSeen(dedupKey);

                DanmakuElem elem = new DanmakuElem();
                elem.content = text;
                elem.mode = (mode == 4 || mode == 5) ? mode : 1;
                elem.colorRgb = color == 0 ? 0xFFFFFF : color;
                elem.live = true;
                if (listener != null) listener.onDanmaku(elem, nick);
            }
        } catch (Exception ignored) {}
    }

    private synchronized boolean markSeen(String key) {
        if (!recentDedupe.add(key)) return false;
        while (recentDedupe.size() > 240) {
            String first = recentDedupe.iterator().next();
            recentDedupe.remove(first);
        }
        return true;
    }

    private static byte[] packBiliPacket(int op, byte[] body) {
        int bodyLen = body == null ? 0 : body.length;
        ByteBuffer bb = ByteBuffer.allocate(16 + bodyLen);
        bb.putInt(16 + bodyLen);
        bb.putShort((short) 16);
        bb.putShort((short) 1);
        bb.putInt(op);
        bb.putInt(1);
        if (bodyLen > 0) bb.put(body);
        return bb.array();
    }

    private static synchronized void sendWsBinary(OutputStream out, byte[] payload) throws IOException {
        byte[] mask = new byte[4];
        new SecureRandom().nextBytes(mask);
        ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 14);
        frame.write(0x82); // FIN + Binary frame
        int len = payload.length;
        if (len <= 125) {
            frame.write(0x80 | len);
        } else if (len <= 65535) {
            frame.write(0x80 | 126);
            frame.write((len >> 8) & 0xff);
            frame.write(len & 0xff);
        } else {
            frame.write(0x80 | 127);
            for (int shift = 56; shift >= 0; shift -= 8) {
                frame.write((int) (((long) len >> shift) & 0xff));
            }
        }
        frame.write(mask);
        for (int i = 0; i < len; i++) {
            frame.write(payload[i] ^ mask[i & 3]);
        }
        out.write(frame.toByteArray());
        out.flush();
    }

    private static byte[] readWsFrame(DataInputStream dis, OutputStream out) throws IOException {
        while (true) {
            int b0 = dis.readUnsignedByte();
            int b1 = dis.readUnsignedByte();
            int opcode = b0 & 0x0f;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7f;
            if (len == 126) {
                len = dis.readUnsignedShort();
            } else if (len == 127) {
                len = dis.readLong();
            }
            if (len < 0 || len > 4 * 1024 * 1024) throw new IOException("Oversized WS frame: " + len);
            byte[] mask = null;
            if (masked) {
                mask = new byte[4];
                dis.readFully(mask);
            }
            byte[] data = new byte[(int) len];
            dis.readFully(data);
            if (masked && mask != null) {
                for (int i = 0; i < data.length; i++) data[i] ^= mask[i & 3];
            }
            if (opcode == 0x8) return null; // Close
            if (opcode == 0x9) { // Ping -> Pong
                sendWsControlPong(out, data);
                continue;
            }
            if (opcode == 0xA) continue; // Pong
            return data;
        }
    }

    private static synchronized void sendWsControlPong(OutputStream out, byte[] data) throws IOException {
        byte[] mask = {1, 2, 3, 4};
        out.write(0x8A);
        int len = Math.min(125, data.length);
        out.write(0x80 | len);
        out.write(mask);
        for (int i = 0; i < len; i++) out.write(data[i] ^ mask[i & 3]);
        out.flush();
    }

    private static String readHttpHeader(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int trail = 0, c;
        while ((c = in.read()) >= 0 && bos.size() < 8192) {
            bos.write(c);
            trail = (trail << 8) | (c & 0xff);
            if (trail == 0x0D0A0D0A) break;
        }
        String head = new String(bos.toByteArray(), StandardCharsets.ISO_8859_1);
        int crlf = head.indexOf("\r\n");
        return crlf > 0 ? head.substring(0, crlf) : head;
    }

    private static byte[] inflateZlib(byte[] src, int off, int len) {
        Inflater inf = new Inflater();
        try (InputStream is = new InflaterInputStream(new ByteArrayInputStream(src, off, len), inf)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            inf.end();
        }
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
