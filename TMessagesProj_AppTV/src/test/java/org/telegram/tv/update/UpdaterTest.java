package org.telegram.tv.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** Which release a device gets: a mistake here installs by itself, on everyone's. */
public class UpdaterTest {

    @Test
    public void versionsInOrder() throws Exception {
        String[] inOrder = {"1.1.9", "1.2.0-beta", "1.2.0-beta1", "1.2.0-beta9", "1.2.0-beta10", "1.2.0-rc1",
            "1.2.0", "1.2.1", "1.9.2", "1.10.0", "2.0.0-beta1", "2.0"};
        for (int i = 0; i < inOrder.length; i++) {
            for (int j = 0; j < inOrder.length; j++) {
                assertEquals(inOrder[i] + " / " + inOrder[j],
                    Integer.signum(Integer.compare(i, j)), Integer.signum(Updater.compare(inOrder[i], inOrder[j])));
            }
        }
        assertEquals(0, Updater.compare("1.2", "1.2.0"));
    }

    @Test
    public void stableGetsOnlyStable() throws Exception {
        JSONArray releases = releases(release("v1.3.0-beta1", true), release("v1.2.2", false), release("v1.2.1", false));
        assertEquals("1.2.2", Updater.findNewer(releases, "1.2.1").version);
        assertNull(Updater.findNewer(releases, "1.2.2"));
    }

    @Test
    public void betaPublishedAsStableByMistake() throws Exception {
        JSONArray releases = releases(release("v1.3.0-beta1", false), release("v1.2.2", false));
        assertNull(Updater.findNewer(releases, "1.2.2"));
        assertTrue(Updater.findNewer(releases, "1.3.0-beta").prerelease);
    }

    @Test
    public void betaGetsTheNextBetaThenTheStable() throws Exception {
        JSONObject beta1 = release("v1.3.0-beta1", true), beta2 = release("v1.3.0-beta2", true);
        assertNull(Updater.findNewer(releases(beta1, release("v1.2.2", false)), "1.3.0-beta1"));
        assertEquals("1.3.0-beta2", Updater.findNewer(releases(beta2, beta1), "1.3.0-beta1").version);
        assertEquals("1.3.0", Updater.findNewer(releases(beta2, release("v1.3.0", false), beta1), "1.3.0-beta1").version);
    }

    @Test
    public void unusableReleasesAreSkipped() throws Exception {
        JSONObject draft = release("v9.0.0", false).put("draft", true);
        JSONObject noApk = release("v8.0.0", false).put("assets", new JSONArray());
        JSONObject oddTag = release("nightly", false);
        assertNull(Updater.findNewer(releases(draft, noApk, oddTag), "1.2.2"));
        assertNull(Updater.findNewer(new JSONArray(), "1.2.2"));
    }

    @Test
    public void digestAndSize() throws Exception {
        Updater.Release release = Updater.findNewer(releases(release("v1.3.0", false)), "1.2.2");
        assertEquals("ab12", release.sha256);
        assertEquals(42, release.apkSize);
        assertEquals("https://example.com/v1.3.0.apk", release.apkUrl);
    }

    private static JSONArray releases(JSONObject... releases) {
        JSONArray array = new JSONArray();
        for (JSONObject release : releases) array.put(release);
        return array;
    }

    private static JSONObject release(String tag, boolean prerelease) throws Exception {
        return new JSONObject().put("tag_name", tag).put("prerelease", prerelease).put("draft", false)
            .put("assets", new JSONArray()
                .put(new JSONObject().put("name", "notes.txt"))
                .put(new JSONObject().put("name", "TeleStream.APK").put("size", 42).put("digest", "sha256:AB12")
                    .put("browser_download_url", "https://example.com/" + tag + ".apk")));
    }
}
