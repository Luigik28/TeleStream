package org.telegram.tv.ui;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Finds team badge images on TheSportsDB (v1 free API), for the matches screen: the page
 * draws them itself, so only the image URL is looked up here.
 *
 * Team names come from the bot in Italian ("Inter", "Milan"…): {@link TeamNames} turns the
 * common ones into the English names TheSportsDB uses. Call {@link #shutdown} in onDestroy.
 */
public final class TeamLogoLoader {

    private static final String TAG = "TeamLogoLoader";

    private final Map<String, String> urlCache = new ConcurrentHashMap<>();
    // Bounded so a list with many events doesn't fire dozens of HTTP requests at once.
    private final ExecutorService executor = Executors.newFixedThreadPool(4);

    /**
     * Looks up the URL of the team's badge image. {@code callback} runs on the main thread,
     * with null if the team wasn't found.
     */
    public void resolveBadgeUrl(String teamName, Consumer<String> callback) {
        String key = teamName.toLowerCase(Locale.ROOT).trim();
        String cached = urlCache.get(key);
        if (cached != null) {
            callback.accept(cached);
            return;
        }
        String normalized = TeamNames.english(teamName);
        executor.execute(() -> {
            String url = null;
            try {
                url = findBadgeUrl(normalized);
            } catch (Exception e) {
                android.util.Log.w(TAG, "badge URL for [" + normalized + "]: "
                    + e.getClass().getSimpleName() + " — " + e.getMessage());
            }
            if (url != null) urlCache.put(key, url);
            String result = url;
            AndroidUtilities.runOnUIThread(() -> callback.accept(result));
        });
    }

    public void shutdown() {
        executor.shutdownNow();
    }

    // ─── Network ───────────────────────────────────────────────────────────────

    /** The badge image URL from TheSportsDB, or null if the team or its badge isn't there. */
    private String findBadgeUrl(String normalized) throws Exception {
        String encoded = URLEncoder.encode(normalized, "UTF-8");
        String apiUrl = "https://www.thesportsdb.com/api/v1/json/3/searchteams.php?t=" + encoded;
        android.util.Log.d(TAG, "fetching [" + normalized + "] → " + apiUrl);

        HttpURLConnection conn = openConn(apiUrl);
        int code = conn.getResponseCode();
        if (code != 200) {
            android.util.Log.w(TAG, "API HTTP " + code + " for [" + normalized + "]");
            return null;
        }

        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        }
        android.util.Log.d(TAG, "API response for [" + normalized + "]: " + sb.toString().substring(0, Math.min(200, sb.length())));

        JSONObject json = new JSONObject(sb.toString());
        JSONArray teams = json.optJSONArray("teams");
        if (teams == null || teams.length() == 0) {
            android.util.Log.w(TAG, "no match in API for [" + normalized + "]");
            return null;
        }

        JSONObject team = teams.getJSONObject(0);
        String badgeUrl = team.optString("strTeamBadge");

        // Free API key "3" often omits strTeamBadge for national teams.
        // Fall back to the api-football.com CDN using idAPIfootball.
        if (badgeUrl == null || badgeUrl.isEmpty()) {
            String apiFootballId = team.optString("idAPIfootball");
            if (apiFootballId != null && !apiFootballId.isEmpty() && !apiFootballId.equals("0")) {
                badgeUrl = "https://media.api-sports.io/football/teams/" + apiFootballId + ".png";
                android.util.Log.d(TAG, "no strTeamBadge — trying api-football CDN: " + badgeUrl);
            } else {
                android.util.Log.w(TAG, "no badge URL for [" + normalized + "]");
                return null;
            }
        }
        return badgeUrl;
    }

    private HttpURLConnection openConn(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(15000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "TeleStream/1.0 Android");
        return conn;
    }
}
