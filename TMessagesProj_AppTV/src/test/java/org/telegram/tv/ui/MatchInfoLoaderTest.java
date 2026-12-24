package org.telegram.tv.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The bot's matches (Italian names) found among ESPN's games. */
public class MatchInfoLoaderTest {

    private static final long KICK_OFF = 1797271200000L; // 2026-12-14T18:00Z
    private static final long HOUR = 3600_000L;

    @Test
    public void names() throws Exception {
        assertEquals("milan", MatchInfoLoader.normalize("AC Milan"));
        assertEquals("atletico madrid", MatchInfoLoader.normalize("Atlético  Madrid"));
        assertEquals("paris saint germain", MatchInfoLoader.normalize("Paris Saint-Germain FC"));
    }

    @Test
    public void sources() throws Exception {
        assertEquals(Arrays.asList("soccer/ita.1", "soccer/all"), MatchInfoLoader.sources("Calcio", "Serie A"));
        assertEquals(Arrays.asList("soccer/ita.2", "soccer/all"), MatchInfoLoader.sources("Calcio", "SERIE B"));
        assertEquals(Collections.singletonList("soccer/all"), MatchInfoLoader.sources("Calcio", "Amichevole"));
        assertEquals(Collections.singletonList("basketball/wnba"), MatchInfoLoader.sources("Basket", "WNBA"));
        assertEquals(Collections.emptyList(), MatchInfoLoader.sources("Basket", "Eurolega"));
        assertEquals(Collections.emptyList(), MatchInfoLoader.sources("Tennis", "ATP"));
    }

    @Test
    public void dayInNewYork() throws Exception {
        assertEquals("20261214", MatchInfoLoader.espnDate(KICK_OFF));
        assertEquals("at 2 in Italy it's still the day before", "20261214", MatchInfoLoader.espnDate(KICK_OFF + 7 * HOUR));
    }

    @Test
    public void bothTeamsWithTheScoreInTheirOrder() throws Exception {
        List<MatchInfoLoader.Game> games = games(live("Bayern Munich", "2", "Internazionale", "1"));
        JSONObject info = found(games, "Bayern Monaco", "Inter", KICK_OFF);
        assertEquals("2", info.getString("s1"));
        assertEquals("1", info.getString("s2"));
        assertEquals("30' · 1° tempo", info.getString("text"));

        JSONObject swapped = found(games, "Inter", "Bayern Monaco", KICK_OFF);
        assertEquals("1", swapped.getString("s1"));
        assertEquals("2", swapped.getString("s2"));
    }

    @Test
    public void oneTeamNeedsTheStartTime() throws Exception {
        List<MatchInfoLoader.Game> games = games(live("Atalanta", "0", "Some Other Name", "0"));
        assertNotNull(MatchInfoLoader.find(games, "Atalanta", "Squadra Sconosciuta", KICK_OFF));
        assertNull(MatchInfoLoader.find(games, "Atalanta", "Squadra Sconosciuta", KICK_OFF + HOUR));
        assertNull(MatchInfoLoader.find(games, "Atalanta", "Squadra Sconosciuta", 0));
    }

    @Test
    public void notTheSameTeamsOnAnotherDayNorOtherTeams() throws Exception {
        List<MatchInfoLoader.Game> games = games(live("Atalanta", "0", "Genoa", "0"));
        assertNull(MatchInfoLoader.find(games, "Atalanta", "Genoa", KICK_OFF + 24 * HOUR));
        assertNull(MatchInfoLoader.find(games, "Napoli", "Lazio", KICK_OFF));
    }

    @Test
    public void bothTeamsWinOverOne() throws Exception {
        List<MatchInfoLoader.Game> games = games(live("Atalanta", "5", "Some Other Name", "5"), live("Atalanta", "1", "Genoa", "0"));
        assertEquals("1", found(games, "Atalanta", "Genoa", KICK_OFF).getString("s1"));
    }

    @Test
    public void noScoreBeforeTheStart() throws Exception {
        JSONObject event = event("Atalanta", "0", "Genoa", "0", "pre", "STATUS_SCHEDULED");
        assertFalse(found(games(event), "Atalanta", "Genoa", KICK_OFF).has("s1"));
    }

    @Test
    public void unreadableGamesAreSkipped() throws Exception {
        assertEquals(0, MatchInfoLoader.parse("{}", false).size());
        assertEquals(1, games(new JSONObject(), live("Atalanta", "1", "Genoa", "0")).size());
    }

    private static JSONObject found(List<MatchInfoLoader.Game> games, String home, String away, long start) throws Exception {
        MatchInfoLoader.Found found = MatchInfoLoader.find(games, home, away, start);
        assertNotNull(home + " - " + away, found);
        return found.toJson(true);
    }

    private static List<MatchInfoLoader.Game> games(JSONObject... events) throws Exception {
        return MatchInfoLoader.parse(new JSONObject().put("events", new JSONArray(Arrays.asList(events))).toString(), false);
    }

    private static JSONObject live(String home, String homeScore, String away, String awayScore) throws Exception {
        return event(home, homeScore, away, awayScore, "in", "STATUS_FIRST_HALF");
    }

    private static JSONObject event(String home, String homeScore, String away, String awayScore, String state, String status) throws Exception {
        return new JSONObject()
            .put("date", "2026-12-14T18:00Z")
            .put("status", new JSONObject().put("displayClock", "30'").put("period", 1)
                .put("type", new JSONObject().put("state", state).put("name", status).put("shortDetail", "")))
            .put("competitions", new JSONArray().put(new JSONObject().put("competitors",
                new JSONArray().put(team(home, homeScore)).put(team(away, awayScore)))));
    }

    private static JSONObject team(String name, String score) throws Exception {
        return new JSONObject().put("score", score).put("team", new JSONObject().put("displayName", name));
    }
}
