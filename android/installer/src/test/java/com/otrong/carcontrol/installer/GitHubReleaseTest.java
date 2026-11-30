package com.otrong.carcontrol.installer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.bluetooth.BluetoothClass;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class GitHubReleaseTest {
    private static final String DOWNLOAD =
            "https://github.com/zjs215/pocket-car-control/releases/download/v0.3.2/";

    @Test
    public void acceptsReleaseMetadataWithThePreRenameLink() throws Exception {
        String name = InstallTarget.PHONE.asset;
        JSONObject item = asset(name).put("browser_download_url",
                "https://github.com/zjs215/geely-band-control/releases/download/v0.3.2/" + name);
        assertEquals(name, GitHubRelease.select(release(item), InstallTarget.PHONE).name());
    }

    @Test
    public void matchesEachDeviceToItsPackageAndRecognizesPublishedLegacyNames() throws Exception {
        String release = release(asset("galaxy-phone.apk"), asset("wrist-car-control-lite.rpk"),
                asset("galaxy-vela-band.rpk"), asset("wrist-car-control-watch.apk"));
        assertEquals("galaxy-phone.apk", GitHubRelease.select(release, InstallTarget.PHONE).name());
        assertEquals("galaxy-vela-band.rpk", GitHubRelease.select(release, InstallTarget.BAND).name());
        assertEquals("wrist-car-control-lite.rpk", GitHubRelease.select(release, InstallTarget.BAND_LITE).name());
        assertEquals("wrist-car-control-watch.apk", GitHubRelease.select(release, InstallTarget.WATCH).name());
    }

    @Test
    public void parsesAndFormatsReleaseNotesForDisplay() throws Exception {
        String json = new JSONObject(release(asset("pocket-car-control.apk")))
                .put("name", "v0.3.2 更新")
                .put("body", "### 本次更新\r\n- 修复 **连接** 与 `RPK` 传包\r\n\r\n* 新增 [说明](https://example.org)\r\n")
                .toString();
        GitHubRelease.Release parsed = GitHubRelease.parse(json);
        assertEquals("v0.3.2 更新", parsed.name());
        assertEquals("本次更新\n• 修复 连接 与 RPK 传包\n\n• 新增 说明", parsed.body());
    }

    @Test
    public void rejectsLiteAndArtifactsWithoutAnOfficialUrlAndDigest() throws Exception {
        assertThrows(IOException.class, () -> GitHubRelease.select(release(
                asset("wrist-car-control-lite.rpk"), asset("pocket-car-control.apk")), InstallTarget.BAND));
        JSONObject badUrl = asset("wrist-car-control.rpk").put("browser_download_url", "https://example.org/test");
        assertThrows(IOException.class, () -> GitHubRelease.select(release(badUrl), InstallTarget.BAND));
        JSONObject missingHash = asset("wrist-car-control.rpk").put("digest", JSONObject.NULL);
        assertThrows(IOException.class, () -> GitHubRelease.select(release(missingHash), InstallTarget.BAND));
        String preview = new JSONObject(release(asset("wrist-car-control.rpk")))
                .put("prerelease", true).toString();
        assertThrows(IOException.class, () -> GitHubRelease.select(preview, InstallTarget.BAND));
    }

    @Test
    public void recognizesSupportedModelsWithoutConfusingOtherXiaomiDevices() {
        assertEquals(InstallTarget.BAND, WearableProfile.fromBluetoothName("小米手环 10 Pro").target);
        assertEquals(InstallTarget.BAND, WearableProfile.fromBluetoothName("Xiaomi Smart Band 10 Pro-9ABC").target);
        assertEquals(InstallTarget.BAND_LITE, WearableProfile.fromBluetoothName("小米手环 8 Pro").target);
        assertEquals(InstallTarget.BAND_LITE, WearableProfile.fromBluetoothName("Xiaomi Smart Band 9 Pro C692").target);
        assertEquals(InstallTarget.BAND_LITE, WearableProfile.fromBluetoothName("小米手环 10").target);
        assertEquals(InstallTarget.BAND_LITE, WearableProfile.fromBluetoothName("小米手环 9 NFC").target);
        assertEquals(InstallTarget.BAND, WearableProfile.fromBluetoothName("Xiaomi Watch S4 Sport").target);
        assertEquals(InstallTarget.BAND, WearableProfile.fromBluetoothName("REDMI Watch 5").target);
        assertEquals(InstallTarget.BAND, WearableProfile.fromBluetoothName("小米 Watch S5").target);
        assertEquals(InstallTarget.BAND, WearableProfile.fromBluetoothName("REDMI Watch 4").target);
        assertEquals(InstallTarget.WATCH, WearableProfile.fromBluetoothName("Xiaomi Watch 5").target);
        assertEquals(InstallTarget.WATCH, WearableProfile.fromBluetoothName("M2501W1").target);
        assertNull(WearableProfile.fromBluetoothName("小米手环 7"));
        org.junit.Assert.assertTrue(WearableProfile.isLikelyXiaomiWearable("REDMI Watch 5"));
        org.junit.Assert.assertTrue(WearableProfile.isLikelyXiaomiWearable("小米 Watch S5"));
        org.junit.Assert.assertTrue(WearableProfile.isLikelyXiaomiWearable("Xiaomi Smart Band 10 Pro"));
        org.junit.Assert.assertFalse(WearableProfile.isLikelyXiaomiWearable("AirPods Pro"));
        org.junit.Assert.assertFalse(WearableProfile.isLikelyXiaomiWearable(""));
    }

    @Test
    public void comparesVersionsNumericallyAndBoundsPayloadReads() throws Exception {
        assertTrue(GitHubRelease.compareVersions("0.10.0", "0.9.25") > 0);
        assertTrue(GitHubRelease.compareVersions("0.2.12", "0.3.0") < 0);
        assertEquals(0, GitHubRelease.compareVersions("0.3.0", "0.3.0"));
        assertEquals(6, GitHubRelease.readBounded(new ByteArrayInputStream(new byte[6]), 6, Long.MAX_VALUE).length);
        assertThrows(IOException.class, () -> GitHubRelease.readBounded(
                new ByteArrayInputStream(new byte[7]), 6, Long.MAX_VALUE));
    }

    @Test
    public void excludesVehicleBluetoothInEitherNameOrDeviceClass() {
        assertTrue(WearableProfile.isVehicleBluetooth("Lynk&CoVehicle832", 0));
        assertTrue(WearableProfile.isVehicleBluetooth("车载蓝牙", 0));
        assertTrue(WearableProfile.isVehicleBluetooth((String) null, BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO));
        assertFalse(WearableProfile.isVehicleBluetooth("Xiaomi Watch S4", 0));
    }

    @Test
    public void readsMirrorMetadataFirstAndFallsBackOnFailure() throws Exception {
        String mirror = "https://car.otrong.com/latest.json";
        String github = "https://api.github.com/repos/zjs215/pocket-car-control/releases/latest";
        byte[] json = release(asset("pocket-car-control.apk")).getBytes(StandardCharsets.UTF_8);
        List<String> calls = new ArrayList<>();
        assertEquals("v0.3.2", GitHubRelease.latestRelease((url, size, timeout) -> {
            calls.add(url);
            return json;
        }).tag());
        assertEquals(List.of(mirror), calls);
        calls.clear();
        assertEquals("v0.3.2", GitHubRelease.latestRelease((url, size, timeout) -> {
            calls.add(url);
            if (url.equals(mirror)) throw new IOException("unavailable");
            return json;
        }).tag());
        assertEquals(List.of(mirror, github), calls);
    }

    @Test
    public void choosesIndependentWearVersionsPerTargetAndKeepsPhoneAndCompanionSeparate() throws Exception {
        JSONObject companion = channelRelease("v0.4.4", InstallTarget.values());
        JSONObject phone = channelRelease("phone-v0.4.11", InstallTarget.PHONE, InstallTarget.WATCH);
        JSONObject band = channelRelease("wear-v0.4.6", InstallTarget.BAND, InstallTarget.PHONE);
        JSONObject watch = channelRelease("wear-v0.4.7", InstallTarget.WATCH);
        JSONObject draft = channelRelease("wear-v0.4.8", InstallTarget.BAND_LITE).put("draft", true);
        JSONArray rows = new JSONArray().put(watch).put(phone).put(band).put(draft).put(companion);
        byte[] catalog = new JSONObject().put("releases", rows).toString().getBytes(StandardCharsets.UTF_8);
        GitHubRelease.Updates updates = GitHubRelease.latestUpdates((url, size, timeout) -> {
            assertEquals("https://car.otrong.com/updates/latest.json", url);
            return catalog;
        });
        assertEquals("v0.4.4", updates.companion().tag());
        assertEquals("0.4.11", updates.forTarget(InstallTarget.PHONE).asset(InstallTarget.PHONE).version());
        assertEquals("wear-v0.4.7", updates.forTarget(InstallTarget.WATCH).tag());
        assertEquals("wear-v0.4.6", updates.forTarget(InstallTarget.BAND).tag());
        assertEquals("v0.4.4", updates.forTarget(InstallTarget.BAND_LITE).tag());

        BundledPackages.Package bundled = new BundledPackages.Package(
                InstallTarget.PHONE.asset, 1024, "0.4.11", 72, "");
        assertEquals(AppUpdate.Comparison.UPDATE, AppUpdate.compare(bundled,
                updates.forTarget(InstallTarget.PHONE), InstallTarget.PHONE, new AppUpdate.Installed("0.4.4", 65))
                .comparison());
        assertNull(AppUpdate.newerAsset(bundled, updates.forTarget(InstallTarget.PHONE), InstallTarget.PHONE));
    }

    @Test
    public void readsLegacyMirrorAndGitHubSplitReleasesWhenCatalogIsMissing() throws Exception {
        JSONObject companion = channelRelease("v0.4.4", InstallTarget.values());
        JSONObject phone = channelRelease("phone-v0.4.11", InstallTarget.PHONE);
        JSONObject badWear = channelRelease("wear-v0.4.9", InstallTarget.BAND);
        badWear.getJSONArray("assets").getJSONObject(0).remove("digest");
        GitHubRelease.Updates updates = GitHubRelease.latestUpdates((url, size, timeout) -> {
            if (url.endsWith("/updates/latest.json")) throw new IOException("catalog unavailable");
            if (url.equals("https://car.otrong.com/latest.json")) {
                return companion.toString().getBytes(StandardCharsets.UTF_8);
            }
            assertTrue(url.startsWith("https://api.github.com/repos/zjs215/pocket-car-control/releases?"));
            return new JSONArray().put(phone).put(badWear).toString().getBytes(StandardCharsets.UTF_8);
        });
        assertEquals("phone-v0.4.11", updates.forTarget(InstallTarget.PHONE).tag());
        assertEquals("v0.4.4", updates.forTarget(InstallTarget.BAND).tag());
    }

    private static JSONObject channelRelease(String tag, InstallTarget... targets) throws Exception {
        JSONArray assets = new JSONArray();
        for (InstallTarget target : targets) {
            assets.put(asset(target.asset).put("browser_download_url",
                    "https://car.otrong.com/" + tag + "/" + target.asset));
        }
        return new JSONObject().put("tag_name", tag).put("assets", assets);
    }

    @Test
    public void downloadsFromMirrorButChecksGitHubCopyWhenMirrorBytesFailVerification() throws Exception {
        String name = InstallTarget.PHONE.asset;
        String mirror = "https://car.otrong.com/v0.3.2/" + name;
        byte[] bytes = {1, 2, 3};
        GitHubRelease.Asset asset = GitHubRelease.select(release(asset(name).put("size", bytes.length)
                .put("digest", "sha256:" + BundledPackages.sha256(bytes))), InstallTarget.PHONE);
        List<String> calls = new ArrayList<>();
        GitHubRelease.Download download = GitHubRelease.download(asset, (url, size, timeout) -> {
            calls.add(url);
            return url.equals(mirror) ? new byte[]{3, 2, 1} : bytes;
        });
        assertEquals(List.of(mirror, DOWNLOAD + name), calls);
        assertEquals("GitHub", download.source());
        assertArrayEquals(bytes, download.bytes());
    }

    @Test
    public void installerMetadataDoesNotUseTheCompanionVersion() throws Exception {
        byte[] independent = installerJson("installer-v0.3.12", false);
        GitHubRelease.Release companion = GitHubRelease.parse(new JSONObject(release(asset("pocket-car-control.apk")))
                .put("tag_name", "v0.4.5").toString());
        GitHubRelease.Asset installer = GitHubRelease.latestInstaller(companion, (url, size, timeout) -> {
            assertEquals("https://car.otrong.com/installer/latest.json", url);
            return independent;
        });
        assertEquals("installer-v0.3.12", installer.tag());
        assertEquals("0.3.12", AppUpdate.availableInstallerVersion(installer, "0.3.9"));
        assertNull(AppUpdate.availableInstallerVersion(installer, "0.3.12"));
        assertThrows(IOException.class, () -> GitHubRelease.latestRelease((url, size, timeout) -> independent));
    }

    @Test
    public void githubInstallerLookupSkipsUnpublishedTagsAndOrdersVersionsNumerically() throws Exception {
        List<String> fetched = new ArrayList<>();
        byte[] draft = installerJson("installer-v0.3.12", true);
        byte[] stable = installerJson("installer-v0.3.11", false);
        byte[] refs = new JSONArray().put(new JSONObject().put("ref", "refs/tags/installer-v0.3.9"))
                .put(new JSONObject().put("ref", "refs/tags/installer-v0.3.11"))
                .put(new JSONObject().put("ref", "refs/tags/installer-v0.3.12"))
                .toString().getBytes(StandardCharsets.UTF_8);
        GitHubRelease.Asset installer = GitHubRelease.latestInstaller(null, (url, size, timeout) -> {
            fetched.add(url);
            if (url.endsWith("/installer/latest.json")) throw new IOException("mirror unavailable");
            if (url.contains("/git/matching-refs/")) return refs;
            return url.endsWith("installer-v0.3.12") ? draft : stable;
        });
        assertEquals("0.3.11", installer.version());
        assertEquals(4, fetched.size());
        assertEquals("https://api.github.com/repos/zjs215/pocket-car-control/git/matching-refs/tags/installer-v", fetched.get(1));
        assertTrue(fetched.get(2).endsWith("/releases/tags/installer-v0.3.12"));
        assertTrue(fetched.get(3).endsWith("/releases/tags/installer-v0.3.11"));
    }

    private static byte[] installerJson(String tag, boolean draft) throws Exception {
        String name = GitHubRelease.INSTALLER_ASSET;
        JSONObject item = asset(name).put("browser_download_url", "https://car.otrong.com/" + tag + "/" + name);
        return new JSONObject(release(item)).put("tag_name", tag).put("draft", draft)
                .toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String release(JSONObject... items) throws Exception {
        JSONArray assets = new JSONArray();
        for (JSONObject item : items) assets.put(item);
        return new JSONObject().put("tag_name", "v0.3.2").put("assets", assets).toString();
    }

    private static JSONObject asset(String name) throws Exception {
        return new JSONObject().put("name", name).put("state", "uploaded")
                .put("size", 1024).put("digest", "sha256:" + "ab".repeat(32))
                .put("browser_download_url", DOWNLOAD + name);
    }
}
