package tv.bilibili.lite.update;

import android.content.pm.PackageInfo;
import android.content.pm.Signature;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InterruptedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class UpdateReleaseTest {
    private static JSONObject manifest() throws Exception {
        return new JSONObject().put("schema", 1).put("packageName", "tv.bilibili.lite")
                .put("versionCode", 1203).put("versionName", "1.2.3").put("apk", "BilibiliTV-1.2.3.apk")
                .put("sha256", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
                .put("size", 3).put("notes", "更新说明");
    }

    @Test public void releaseCanOnlySelectAnAssetInThisRepository() throws Exception {
        JSONObject o = manifest().put("url", "https://example.org/other.apk");
        UpdateRelease r = new UpdateRelease(o.toString());
        assertEquals("https://github.com/benjamin1108/bilibili-tv/releases/download/v1.2.3/BilibiliTV-1.2.3.apk", r.url());
        assertEquals("更新说明", r.notes);
        assertEquals(1203, r.code);
    }

    @Test public void rejectsMalformedOrUnboundedMetadata() {
        Object[][] wrong = {{"schema", 2}, {"packageName", "tv.another"}, {"versionName", "../1"},
                {"apk", "other.apk"}, {"size", 0}, {"size", 134217729}, {"size", 1.5},
                {"versionCode", "1203"}, {"versionCode", -1}, {"versionCode", 4294967297L},
                {"sha256", "bad"}, {"notes", JSONObject.NULL}};
        for (Object[] pair : wrong) {
            assertThrows(UpdateRelease.Problem.class,
                    () -> new UpdateRelease(manifest().put((String) pair[0], pair[1]).toString()));
        }
    }

    @Test public void limitsRedirectsToReleaseHostsAndHttps() throws Exception {
        assertTrue(UpdateRelease.trusted(new URL("https://release-assets.githubusercontent.com/asset?signed=1")));
        assertTrue(UpdateRelease.trusted(new URL(new UpdateRelease(manifest().toString()).url())));
        for (String url : new String[]{"http://objects.githubusercontent.com/file", "https://github.com/other/repo",
                "https://github.com/benjamin1108/bilibili-tv/releases/../../other", "https://github.com.evil.example/file",
                "https://other@objects.githubusercontent.com/f", "https://objects.githubusercontent.com:444/file"}) {
            assertFalse(url, UpdateRelease.trusted(new URL(url)));
        }
    }

    @Test public void checksExactBytesAndSupportsCancellingBeforeCommit() throws Exception {
        UpdateRelease r = new UpdateRelease(manifest().toString());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        r.verifyCopy(input("abc"), out, n -> assertEquals(100, n));
        assertEquals("abc", out.toString("UTF-8"));
        for (String invalid : new String[]{"ab", "abcd", "aac"}) {
            assertThrows(UpdateRelease.Problem.class,
                    () -> r.verifyCopy(input(invalid), new ByteArrayOutputStream(), n -> {}));
        }
        assertThrows(InterruptedIOException.class,
                () -> r.verifyCopy(input("abc"), out, n -> { throw new InterruptedIOException(); }));
    }

    @Test public void refusesOtherPackagesDowngradesIncorrectNamesAndUnsignedFiles() throws Exception {
        UpdateRelease r = new UpdateRelease(manifest().toString());
        PackageInfo installed = new PackageInfo();
        installed.packageName = UpdateRelease.PACKAGE;
        installed.setLongVersionCode(1202);
        PackageInfo incoming = new PackageInfo();
        incoming.packageName = installed.packageName;
        incoming.setLongVersionCode(1203);
        incoming.versionName = "1.2.3";
        assertTrue(rejection(installed, incoming, r).contains("签名"));
        incoming.packageName = "other";
        assertTrue(rejection(installed, incoming, r).contains("版本"));
        incoming.packageName = installed.packageName;
        incoming.versionName = "1.2.4";
        assertTrue(rejection(installed, incoming, r).contains("版本"));
        incoming.versionName = r.version;
        installed.setLongVersionCode(1204);
        assertTrue(rejection(installed, incoming, r).contains("版本"));
        assertTrue(rejection(installed, null, r).contains("版本"));
    }

    @Test public void requiresCompleteMatchingSignerSets() {
        Signature one = new Signature(new byte[]{1});
        Signature two = new Signature(new byte[]{2});
        assertTrue(UpdateInstaller.sameSigners(new Signature[]{one, two}, new Signature[]{two, one}));
        assertFalse(UpdateInstaller.sameSigners(new Signature[]{one}, new Signature[]{two}));
        assertFalse(UpdateInstaller.sameSigners(new Signature[]{one, two}, new Signature[]{one}));
        assertFalse(UpdateInstaller.sameSigners(new Signature[]{}, new Signature[]{}));
        assertFalse(UpdateInstaller.sameSigners(null, null));
    }

    private static String rejection(PackageInfo local, PackageInfo apk, UpdateRelease release) {
        return assertThrows(UpdateRelease.Problem.class,
                () -> UpdateInstaller.verifyPackage(local, apk, release)).getMessage();
    }

    private static ByteArrayInputStream input(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }
}
