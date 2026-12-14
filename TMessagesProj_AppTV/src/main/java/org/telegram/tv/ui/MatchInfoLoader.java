package org.telegram.tv.ui;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the bot doesn't say about its matches: the teams' logos and, live, the score and match
 * time. From ESPN's scoreboards (site.api.espn.com/apis/site/v2/sports/…/scoreboard): the JSON
 * behind espn.com, free and without a key, but not a documented API. If it changes or goes
 * away, the matches just show no score and the teams' initials.
 *
 * The bot gives only a title ("Atalanta - Genoa"), a competition ("SERIE A") and the start
 * time. Football is looked up in the competition's scoreboard when {@link #LEAGUES} knows it,
 * then among all of ESPN's football; basketball in the NBA's. A game is the event's if both
 * teams' names match, or one of them and the start time. Other sports aren't looked up.
 *
 * Call {@link #shutdown} in onDestroy.
 */
public final class MatchInfoLoader {

    private static final String TAG = "MatchInfoLoader";
    private static final String BASE = "https://site.api.espn.com/apis/site/v2/sports/";
    /** ESPN's image service: logos resized, instead of 500 px PNGs of up to 70 KB. */
    private static final String IMAGES = "https://a.espncdn.com/combiner/i?img=";
    private static final String LOGO_SIZE = "&w=96&h=96";
    private static final Pattern ESPN_LOGO = Pattern.compile("https://a\\.espncdn\\.com(/i/teamlogos/[^?]+\\.png)");
    /** A scoreboard is fetched at most this often for live matches, however often the page asks… */
    private static final long LIVE_MAX_AGE_MS = 20_000;
    /** …and this often when only the logos are wanted. */
    private static final long LOGOS_MAX_AGE_MS = 10 * 60_000L;
    private static final long NEAR_START_MS = 20 * 60_000L;
    private static final long SAME_DAY_MS = 12 * 3600_000L;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    // Used only on the executor's thread.
    private final Map<String, Board> boards = new HashMap<>();
    private final Map<String, Boolean> reported = new HashMap<>(); // match key → found, as last logged

    /**
     * Looks up the matches ({@code [{key, live, sport, comp, home, away, start}]}, as the page
     * sends them, start in ms). {@code callback} runs on the main thread with a JSON object,
     * key → {@code {l1, l2, s1, s2, text}}: l1 and l2 the logos of {@code home} (the title's
     * first team) and {@code away}, each a list of URLs to try in order; for live matches that
     * have started, s1 and s2 their scores and text the match time in Italian. Matches that
     * weren't found are left out.
     */
    public void lookUp(JSONArray matches, Consumer<String> callback) {
        executor.execute(() -> {
            JSONObject result = new JSONObject();
            for (int i = 0; i < matches.length(); i++) {
                JSONObject match = matches.optJSONObject(i);
                if (match == null) continue;
                try {
                    JSONObject info = lookUp(match);
                    if (info != null) result.put(match.optString("key"), info);
                } catch (Exception e) {
                    android.util.Log.w(TAG, "[" + match.optString("home") + " - " + match.optString("away") + "]: " + e);
                }
            }
            String json = result.toString();
            AndroidUtilities.runOnUIThread(() -> callback.accept(json));
        });
    }

    public void shutdown() {
        executor.shutdownNow();
    }

    private JSONObject lookUp(JSONObject match) throws Exception {
        String home = match.optString("home").trim(), away = match.optString("away").trim();
        if (home.isEmpty() || away.isEmpty()) return null;
        String key = match.optString("key");
        long start = match.optLong("start");
        boolean live = match.optBoolean("live");
        String date = start > 0 ? espnDate(start) : null;
        for (String source : sources(match.optString("sport"), match.optString("comp"))) {
            List<Game> games = games(source, date, live ? LIVE_MAX_AGE_MS : LOGOS_MAX_AGE_MS);
            Found found = games != null ? find(games, home, away, start) : null;
            if (found == null) continue;
            report(key, true, "[" + home + " - " + away + "] found in " + source);
            return found.toJson(live);
        }
        report(key, false, "no game for [" + home + " - " + away + "] (" + match.optString("comp") + ")");
        return null;
    }

    /** Logs whether a match was found when it's the first time, or it changed. */
    private void report(String key, boolean found, String message) {
        Boolean before = reported.put(key, found);
        if (before == null || before != found) android.util.Log.d(TAG, message);
    }

    // ─── Sources ───────────────────────────────────────────────────────────────

    /** Words of the bot's competition (upper case) → ESPN's football league; the first that matches. */
    private static final Map<String, String> LEAGUES = new LinkedHashMap<>();
    static {
        LEAGUES.put("SERIE B", "ita.2");
        LEAGUES.put("COPPA ITALIA", "ita.coppa_italia");
        LEAGUES.put("SUPERCOPPA ITALIANA", "ita.super_cup");
        LEAGUES.put("SERIE A", "ita.1");
        LEAGUES.put("PREMIER", "eng.1");
        LEAGUES.put("CHAMPIONSHIP", "eng.2");
        LEAGUES.put("FA CUP", "eng.fa");
        LEAGUES.put("CARABAO", "eng.league_cup");
        LEAGUES.put("LEAGUE CUP", "eng.league_cup");
        LEAGUES.put("LALIGA", "esp.1");
        LEAGUES.put("LA LIGA", "esp.1");
        LEAGUES.put("COPA DEL REY", "esp.copa_del_rey");
        LEAGUES.put("BUNDESLIGA", "ger.1");
        LEAGUES.put("LIGUE 1", "fra.1");
        LEAGUES.put("CHAMPIONS", "uefa.champions");
        LEAGUES.put("EUROPA LEAGUE", "uefa.europa");
        LEAGUES.put("CONFERENCE", "uefa.europa.conf");
        LEAGUES.put("NATIONS LEAGUE", "uefa.nations");
        LEAGUES.put("EREDIVISIE", "ned.1");
        LEAGUES.put("PRIMEIRA", "por.1");
        LEAGUES.put("LIGA PORTUGAL", "por.1");
        LEAGUES.put("SAUDI", "ksa.1");
        LEAGUES.put("MLS", "usa.1");
        LEAGUES.put("MONDIALI", "fifa.world");
        LEAGUES.put("WORLD CUP", "fifa.world");
    }

    /** The scoreboards to look in, in order; the sport is the page's name for it. */
    private static List<String> sources(String sport, String comp) {
        String c = comp.toUpperCase(Locale.ROOT);
        if ("Basket".equals(sport)) {
            if (c.contains("WNBA")) return Collections.singletonList("basketball/wnba");
            if (c.contains("NBA")) return Collections.singletonList("basketball/nba");
            return Collections.emptyList();
        }
        if ("Calcio".equals(sport)) {
            for (Map.Entry<String, String> league : LEAGUES.entrySet()) {
                if (c.contains(league.getKey())) return Arrays.asList("soccer/" + league.getValue(), "soccer/all");
            }
            return Collections.singletonList("soccer/all");
        }
        return Collections.emptyList();
    }

    /** ESPN's day of a game: its scoreboards go by the date in New York. */
    private static String espnDate(long ms) {
        SimpleDateFormat format = new SimpleDateFormat("yyyyMMdd", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("America/New_York"));
        return format.format(new Date(ms));
    }

    /** The games on a scoreboard (of that day, if given), fetched again when older than maxAge; null if it can't be read. */
    private List<Game> games(String source, String date, long maxAge) {
        String key = source + (date != null ? "?dates=" + date : "");
        long now = System.currentTimeMillis();
        Board board = boards.get(key);
        if (board == null || now - board.at >= maxAge) {
            List<Game> games = null;
            try {
                games = parse(fetch(BASE + source + "/scoreboard" + (date != null ? "?dates=" + date : "")),
                    source.startsWith("basketball/"));
            } catch (Exception e) {
                android.util.Log.w(TAG, key + ": " + e.getClass().getSimpleName() + " — " + e.getMessage());
            }
            // a failure too, so it isn't retried at every request
            board = new Board(now, games);
            boards.put(key, board);
        }
        return board.games;
    }

    private static String fetch(String url) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("Accept", "application/json");
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static List<Game> parse(String body, boolean basket) throws Exception {
        List<Game> games = new ArrayList<>();
        JSONArray events = new JSONObject(body).optJSONArray("events");
        if (events == null) return games;
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.optJSONObject(i);
            JSONArray comps = event != null ? event.optJSONArray("competitions") : null;
            JSONObject comp = comps != null ? comps.optJSONObject(0) : null;
            JSONArray competitors = comp != null ? comp.optJSONArray("competitors") : null;
            if (competitors == null || competitors.length() != 2) continue;
            JSONObject status = event.optJSONObject("status");
            if (status == null) status = comp.optJSONObject("status");
            JSONObject type = status != null ? status.optJSONObject("type") : null;
            if (type == null) continue;

            Game game = new Game();
            game.basket = basket;
            game.start = parseUtc(event.optString("date"));
            game.state = type.optString("state");
            game.status = type.optString("name");
            game.detail = type.optString("shortDetail");
            game.clock = status.optString("displayClock");
            game.period = status.optInt("period");
            for (int t = 0; t < 2; t++) {
                JSONObject c = competitors.optJSONObject(t);
                JSONObject team = c != null ? c.optJSONObject("team") : null;
                if (team == null) break;
                game.teams[t] = new Team(c.optString("score"), team.optString("logo"), team.optString("abbreviation"),
                    // not "location": the city, the same for two NBA teams ("Los Angeles")
                    team.optString("displayName"), team.optString("shortDisplayName"), team.optString("name"));
            }
            if (game.teams[0] != null && game.teams[1] != null) games.add(game);
        }
        return games;
    }

    private static final Pattern UTC = Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2})(?::(\\d{2}))?");

    /** ESPN's "2026-12-14T17:30Z" in ms, 0 if it can't be read. */
    private static long parseUtc(String s) {
        Matcher m = UTC.matcher(s);
        if (!m.lookingAt()) return 0;
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        cal.clear();
        cal.set(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)) - 1, Integer.parseInt(m.group(3)),
            Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), m.group(6) != null ? Integer.parseInt(m.group(6)) : 0);
        return cal.getTimeInMillis();
    }

    // ─── Matching ──────────────────────────────────────────────────────────────

    /** The game that is this event, preferring both teams over one, and the start time. */
    private static Found find(List<Game> games, String home, String away, long start) {
        Set<String> h = names(home), a = names(away);
        Found best = null;
        int bestRank = 0;
        for (Game game : games) {
            int direct = (game.teams[0].is(h) ? 1 : 0) + (game.teams[1].is(a) ? 1 : 0);
            int swapped = (game.teams[0].is(a) ? 1 : 0) + (game.teams[1].is(h) ? 1 : 0);
            int teams = Math.max(direct, swapped);
            if (teams == 0) continue;
            long apart = start > 0 && game.start > 0 ? Math.abs(game.start - start) : -1;
            boolean near = apart >= 0 && apart <= NEAR_START_MS;
            if (teams == 1 && !near) continue;
            if (apart > SAME_DAY_MS) continue; // the same teams on another day
            int rank = teams * 2 + (near ? 1 : 0);
            if (rank > bestRank) {
                bestRank = rank;
                best = new Found(game, swapped > direct);
            }
        }
        return best;
    }

    /** The bot's name for a team, and its English name, normalized. */
    private static Set<String> names(String name) {
        Set<String> set = new HashSet<>();
        set.add(normalize(name));
        set.add(normalize(TeamNames.english(name)));
        set.remove("");
        return set;
    }

    /** Words that only say what kind of club it is ("AC Milan", "SSC Napoli", "Real Betis FC"). */
    private static final Set<String> CLUB_WORDS = new HashSet<>(Arrays.asList(
        "fc", "cf", "ac", "as", "ssc", "ss", "sc", "afc", "cd", "ud", "sd", "rc", "rcd", "club", "calcio", "us", "cp"));

    /** Lower case, no accents or punctuation, without {@link #CLUB_WORDS}. */
    static String normalize(String name) {
        String s = Normalizer.normalize(name.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        StringBuilder out = new StringBuilder();
        for (String word : s.split("[^a-z0-9]+")) {
            if (word.isEmpty() || CLUB_WORDS.contains(word)) continue;
            if (out.length() > 0) out.append(' ');
            out.append(word);
        }
        return out.toString();
    }

    /** Every word of {@code few} is in {@code many} ("tottenham" in "tottenham hotspur"). */
    private static boolean wordsIn(String few, String many) {
        List<String> words = Arrays.asList(many.split(" "));
        for (String word : few.split(" ")) {
            if (!words.contains(word)) return false;
        }
        return true;
    }

    // ─── What to show ──────────────────────────────────────────────────────────

    /** What the time of the game is, in Italian; null if it hasn't started. */
    private static String timeText(Game g) {
        switch (g.status) {
            case "STATUS_HALFTIME": return "Intervallo";
            case "STATUS_HALFTIME_ET": return "Intervallo dei supplementari";
            case "STATUS_END_OF_REGULATION": return g.basket ? "Fine del 4° quarto" : "Fine dei tempi regolamentari";
            case "STATUS_END_OF_EXTRATIME": return "Fine dei supplementari";
            case "STATUS_SHOOTOUT": return "Rigori";
            case "STATUS_END_PERIOD": return "Fine " + period(g);
            case "STATUS_FULL_TIME":
            case "STATUS_FINAL": return "Finita";
            case "STATUS_FINAL_AET": return "Finita ai supplementari";
            case "STATUS_FINAL_PEN": return "Finita ai rigori";
            case "STATUS_POSTPONED": return "Rinviata";
            case "STATUS_CANCELED": return "Annullata";
            case "STATUS_SUSPENDED":
            case "STATUS_ABANDONED": return "Sospesa";
            case "STATUS_DELAYED": return "In ritardo";
            default: break;
        }
        if ("pre".equals(g.state)) return null;
        if (!"in".equals(g.state)) return g.detail.isEmpty() ? null : g.detail;
        String period = period(g);
        if (g.clock.isEmpty()) return period.isEmpty() ? g.detail : period;
        return period.isEmpty() ? g.clock : g.clock + " · " + period;
    }

    private static String period(Game g) {
        int p = g.period;
        if (g.basket) {
            if (p >= 1 && p <= 4) return p + "° quarto";
            if (p == 5) return "supplementare";
            if (p > 5) return (p - 4) + "° supplementare";
            return "";
        }
        if (p == 1 || p == 2) return p + "° tempo";
        if (p > 2) return "supplementari";
        return "";
    }

    /**
     * The URLs to try for a logo: ESPN's version for dark backgrounds (where the black parts of
     * a logo, like Juventus's, are white), then the normal one, both resized; then the original.
     */
    private static JSONArray logoUrls(String logo) {
        JSONArray urls = new JSONArray();
        if (logo.isEmpty()) return urls;
        Matcher m = ESPN_LOGO.matcher(logo);
        if (m.matches()) {
            String path = m.group(1), dark = path.replace("/500/", "/500-dark/");
            if (!dark.equals(path)) urls.put(IMAGES + dark + LOGO_SIZE);
            urls.put(IMAGES + path + LOGO_SIZE);
        }
        urls.put(logo);
        return urls;
    }

    // ─── Data ──────────────────────────────────────────────────────────────────

    private static final class Board {
        final long at;
        final List<Game> games;

        Board(long at, List<Game> games) {
            this.at = at;
            this.games = games;
        }
    }

    private static final class Game {
        boolean basket;
        long start;
        String state, status, detail, clock;
        int period;
        final Team[] teams = new Team[2];
    }

    private static final class Team {
        final String score;
        final String logo;
        final String abbreviation;
        final List<String> names = new ArrayList<>();

        Team(String score, String logo, String abbreviation, String... names) {
            this.score = score;
            this.logo = logo;
            this.abbreviation = abbreviation.toLowerCase(Locale.ROOT);
            for (String name : names) {
                String n = normalize(name);
                if (!n.isEmpty() && !this.names.contains(n)) this.names.add(n);
            }
        }

        /** One of the event's names for a team is this one. */
        boolean is(Set<String> candidates) {
            for (String candidate : candidates) {
                if (candidate.equals(abbreviation)) return true;
                for (String name : names) {
                    if (wordsIn(candidate, name) || wordsIn(name, candidate)) return true;
                }
            }
            return false;
        }
    }

    private static final class Found {
        final Game game;
        final boolean swapped; // the event's first team is ESPN's second

        Found(Game game, boolean swapped) {
            this.game = game;
            this.swapped = swapped;
        }

        JSONObject toJson(boolean live) throws Exception {
            Team first = game.teams[swapped ? 1 : 0], second = game.teams[swapped ? 0 : 1];
            JSONObject json = new JSONObject()
                .put("l1", logoUrls(first.logo))
                .put("l2", logoUrls(second.logo));
            String text = live ? timeText(game) : null;
            if (text != null) {
                json.put("s1", first.score).put("s2", second.score).put("text", text);
            }
            return json;
        }
    }
}
