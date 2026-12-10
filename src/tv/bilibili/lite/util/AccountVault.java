package tv.bilibili.lite.util;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import tv.bilibili.lite.App;
import tv.bilibili.lite.model.UserProfile;
import tv.bilibili.lite.net.BiliApi;
import tv.bilibili.lite.net.CookieStore;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * YouTube TV 式多账号免密凭证保险箱（支持保存多个 B 站大会员/家庭成员账号一键 0 秒秒切 + 游客模式）。
 */
public final class AccountVault {
    public static final class AccountRecord {
        public String id = "";
        public long mid;
        public String nickname = "";
        public String avatar = "";
        public String sign = "";
        public int level;
        public int vipType;
        public int vipStatus;
        public String vipLabel = "";
        public long lastUsedAt;
        public JSONObject snapshot = new JSONObject();

        public String displayName() {
            if (nickname != null && !nickname.trim().isEmpty()) return nickname.trim();
            if (mid > 0) return "B站用户 " + mid;
            return "B站账号";
        }

        public boolean isVip() {
            return vipStatus == 1 && vipType > 0;
        }

        public boolean hasValidSession() {
            if (snapshot == null) return false;
            String jar = snapshot.optString("jar", "");
            return jar.contains("SESSDATA=");
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("mid", mid);
                o.put("nickname", nickname);
                o.put("avatar", avatar);
                o.put("sign", sign);
                o.put("level", level);
                o.put("vipType", vipType);
                o.put("vipStatus", vipStatus);
                o.put("vipLabel", vipLabel);
                o.put("lastUsedAt", lastUsedAt);
                o.put("snapshot", snapshot == null ? new JSONObject() : snapshot);
            } catch (Exception ignored) {}
            return o;
        }

        static AccountRecord fromJson(JSONObject o) {
            if (o == null) return null;
            AccountRecord r = new AccountRecord();
            r.id = o.optString("id", "");
            r.mid = o.optLong("mid", 0L);
            r.nickname = o.optString("nickname", "");
            r.avatar = o.optString("avatar", "");
            r.sign = o.optString("sign", "");
            r.level = o.optInt("level", 0);
            r.vipType = o.optInt("vipType", 0);
            r.vipStatus = o.optInt("vipStatus", 0);
            r.vipLabel = o.optString("vipLabel", "");
            r.lastUsedAt = o.optLong("lastUsedAt", 0L);
            JSONObject snap = o.optJSONObject("snapshot");
            r.snapshot = snap == null ? new JSONObject() : snap;
            return r.id.isEmpty() ? null : r;
        }
    }

    private final SharedPreferences prefs;
    private final BiliApi api;
    private final Store store;
    private final List<AccountRecord> records = new ArrayList<>();
    private String activeId = "";
    private String stashedAccountId = null;

    public AccountVault(Context context, BiliApi api, Store store) {
        this.prefs = context.getSharedPreferences("bili_accounts_vault", Context.MODE_PRIVATE);
        this.api = api;
        this.store = store;
        loadLocked();
    }

    private synchronized void loadLocked() {
        records.clear();
        activeId = prefs.getString("active_id", "");
        String raw = prefs.getString("records", "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                AccountRecord r = AccountRecord.fromJson(arr.optJSONObject(i));
                if (r != null) records.add(r);
            }
        } catch (Exception ignored) {}
    }

    private synchronized void saveLocked() {
        JSONArray arr = new JSONArray();
        for (AccountRecord r : records) arr.put(r.toJson());
        prefs.edit()
                .putString("active_id", activeId == null ? "" : activeId)
                .putString("records", arr.toString())
                .apply();
    }

    public synchronized String activeAccountId() {
        return activeId == null ? "" : activeId;
    }

    public synchronized int count() {
        return records.size();
    }

    public synchronized List<AccountRecord> list() {
        List<AccountRecord> copy = new ArrayList<>(records.size());
        for (AccountRecord r : records) {
            AccountRecord c = AccountRecord.fromJson(r.toJson());
            if (c != null) copy.add(c);
        }
        return copy;
    }

    public synchronized AccountRecord activeRecord() {
        AccountRecord r = findByIdLocked(activeId);
        return r == null ? null : AccountRecord.fromJson(r.toJson());
    }

    private AccountRecord findByIdLocked(String id) {
        if (id == null || id.isEmpty()) return null;
        for (AccountRecord r : records) {
            if (id.equals(r.id)) return r;
        }
        return null;
    }

    public synchronized void syncCurrentSessionToVault() {
        if (api == null || api.isAddingAccount() || !api.loggedIn()) return;
        CookieStore cs = api.cookies();
        String uid = cs.get("DedeUserID");
        String sess = cs.get("SESSDATA");
        if (sess == null || sess.isEmpty()) return;
        String canonicalId = (uid != null && !uid.isEmpty()) ? uid : ("sess_" + shortHash(sess));
        AccountRecord rec = findByIdLocked(canonicalId);
        if (rec == null) {
            rec = new AccountRecord();
            rec.id = canonicalId;
            try { rec.mid = Long.parseLong(uid); } catch (Exception ignored) {}
            rec.lastUsedAt = System.currentTimeMillis();
            records.add(rec);
        }
        rec.snapshot = cs.exportSnapshot();
        activeId = rec.id;
        saveLocked();
    }

    public synchronized void updateActiveProfile(UserProfile up) {
        if (up == null || api == null || api.isAddingAccount() || !api.loggedIn()) return;
        String canonicalId = up.mid > 0 ? String.valueOf(up.mid) : activeId;
        if (canonicalId == null || canonicalId.isEmpty()) return;
        AccountRecord rec = findByIdLocked(canonicalId);
        if (rec == null) {
            rec = new AccountRecord();
            rec.id = canonicalId;
            records.add(rec);
        }
        rec.mid = up.mid;
        if (!up.name.isEmpty()) rec.nickname = up.name;
        if (!up.avatar.isEmpty()) rec.avatar = up.fixAvatar();
        if (up.sign != null) rec.sign = up.sign;
        rec.level = up.level;
        rec.vipType = up.vipType;
        rec.vipStatus = up.vipStatus;
        rec.vipLabel = up.vipLabel;
        rec.snapshot = api.cookies().exportSnapshot();
        if (rec.lastUsedAt <= 0L) rec.lastUsedAt = System.currentTimeMillis();
        activeId = rec.id;
        saveLocked();
    }

    public synchronized AccountRecord commitNewlyLoggedInAccount(UserProfile up) {
        stashedAccountId = null;
        api.setAddingAccount(false);
        CookieStore cs = api.cookies();
        String uid = cs.get("DedeUserID");
        if ((uid == null || uid.isEmpty()) && up != null && up.mid > 0) {
            uid = String.valueOf(up.mid);
        }
        String sess = cs.get("SESSDATA");
        String canonicalId = (uid != null && !uid.isEmpty()) ? uid : ("sess_" + shortHash(sess == null ? "" : sess));
        AccountRecord rec = findByIdLocked(canonicalId);
        if (rec == null) {
            rec = new AccountRecord();
            rec.id = canonicalId;
            records.add(rec);
        }
        if (up != null) {
            rec.mid = up.mid;
            if (!up.name.isEmpty()) rec.nickname = up.name;
            if (!up.avatar.isEmpty()) rec.avatar = up.fixAvatar();
            rec.sign = up.sign == null ? "" : up.sign;
            rec.level = up.level;
            rec.vipType = up.vipType;
            rec.vipStatus = up.vipStatus;
            rec.vipLabel = up.vipLabel == null ? "" : up.vipLabel;
        }
        rec.lastUsedAt = System.currentTimeMillis();
        rec.snapshot = cs.exportSnapshot();
        activeId = rec.id;
        saveLocked();
        if (store != null) PlaybackMemory.hydrateFromHistory(store.localHistory());
        if (App.get() != null) App.get().syncCloudHistoryToMemoryAsync();
        Diag.i("account", "committed account id=" + rec.id + " name=" + rec.displayName());
        return AccountRecord.fromJson(rec.toJson());
    }

    public synchronized boolean activateAccount(String accountId) {
        syncCurrentSessionToVault();
        AccountRecord target = findByIdLocked(accountId);
        if (target == null || !target.hasValidSession()) return false;
        stashedAccountId = null;
        activeId = target.id;
        target.lastUsedAt = System.currentTimeMillis();
        saveLocked();
        api.restoreAccountSnapshot(target.snapshot);
        PlaybackMemory.clearAll();
        if (store != null) PlaybackMemory.hydrateFromHistory(store.localHistory());
        if (App.get() != null) App.get().syncCloudHistoryToMemoryAsync();
        Diag.i("account", "switched to account id=" + target.id + " name=" + target.displayName());
        return api.loggedIn();
    }

    /** 切换为免登录游客模式（不删除已保存账号卡片，随时可切回）。 */
    public synchronized void switchToGuestMode() {
        syncCurrentSessionToVault();
        stashedAccountId = null;
        activeId = "";
        saveLocked();
        api.logoutCurrentSessionOnly();
        PlaybackMemory.clearAll();
        if (store != null) PlaybackMemory.hydrateFromHistory(store.localHistory());
    }

    public synchronized void beginAddAccount() {
        syncCurrentSessionToVault();
        stashedAccountId = activeId;
        api.prepareForAddAccount();
    }

    public synchronized void cancelAddAccount() {
        api.setAddingAccount(false);
        String restoreId = stashedAccountId;
        stashedAccountId = null;
        if (restoreId != null && !restoreId.isEmpty()) {
            AccountRecord prev = findByIdLocked(restoreId);
            if (prev != null && prev.hasValidSession()) {
                activeId = prev.id;
                saveLocked();
                api.restoreAccountSnapshot(prev.snapshot);
                return;
            }
        }
        activeId = "";
        saveLocked();
        api.logoutCurrentSessionOnly();
    }

    public synchronized void removeAccount(String accountId) {
        if (accountId == null || accountId.isEmpty()) return;
        for (int i = records.size() - 1; i >= 0; i--) {
            if (accountId.equals(records.get(i).id)) records.remove(i);
        }
        if (store != null) store.clearAccountData(accountId);
        if (accountId.equals(activeId)) {
            activeId = "";
            api.logoutCurrentSessionOnly();
            PlaybackMemory.clearAll();
            if (!records.isEmpty()) {
                AccountRecord best = records.get(0);
                for (AccountRecord r : records) {
                    if (r.lastUsedAt > best.lastUsedAt) best = r;
                }
                if (best.hasValidSession()) {
                    activeId = best.id;
                    api.restoreAccountSnapshot(best.snapshot);
                }
            }
        }
        saveLocked();
    }

    public synchronized int preferredFocusIndex() {
        if (records.isEmpty()) return 0;
        if (activeId != null && !activeId.isEmpty()) {
            for (int i = 0; i < records.size(); i++) {
                if (activeId.equals(records.get(i).id)) return i;
            }
        }
        int bestIdx = 0;
        long bestTs = Long.MIN_VALUE;
        for (int i = 0; i < records.size(); i++) {
            if (records.get(i).lastUsedAt > bestTs) {
                bestTs = records.get(i).lastUsedAt;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static String shortHash(String input) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(12);
            for (int i = 0; i < 6 && i < d.length; i++) {
                sb.append(String.format(Locale.US, "%02x", d[i] & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(Math.abs((input == null ? "" : input).hashCode()));
        }
    }
}
