package org.telegram.tv.ui;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The bot writes team names in Italian ("Inter", "Bayern Monaco", "Germania"…), the sports
 * sites in English ("Internazionale", "Bayern Munich", "Germany"): the common ones, for
 * {@link TeamLogoLoader} and {@link MatchInfoLoader}.
 */
public final class TeamNames {

    private TeamNames() {}

    /** The English name of the team, or the name itself if it isn't in the table. */
    public static String english(String name) {
        String mapped = MAP.get(name.toLowerCase(Locale.ROOT).trim());
        return mapped != null ? mapped : name;
    }

    private static final Map<String, String> MAP = new HashMap<>();
    static {
        // Serie A
        MAP.put("inter",              "Internazionale");
        MAP.put("internazionale",     "Internazionale");
        MAP.put("milan",              "AC Milan");
        MAP.put("ac milan",           "AC Milan");
        MAP.put("roma",               "AS Roma");
        MAP.put("as roma",            "AS Roma");
        MAP.put("juve",               "Juventus");
        MAP.put("juventus",           "Juventus");
        MAP.put("napoli",             "Napoli");
        MAP.put("ssc napoli",         "Napoli");
        MAP.put("lazio",              "Lazio");
        MAP.put("ss lazio",           "Lazio");
        MAP.put("atalanta",           "Atalanta");
        MAP.put("fiorentina",         "Fiorentina");
        MAP.put("bologna",            "Bologna");
        MAP.put("torino",             "Torino");
        MAP.put("udinese",            "Udinese");
        MAP.put("genoa",              "Genoa");
        MAP.put("sampdoria",          "Sampdoria");
        MAP.put("sassuolo",           "Sassuolo");
        MAP.put("lecce",              "Lecce");
        MAP.put("cagliari",           "Cagliari");
        MAP.put("verona",             "Hellas Verona");
        MAP.put("hellas verona",      "Hellas Verona");
        MAP.put("empoli",             "Empoli");
        MAP.put("monza",              "Monza");
        MAP.put("frosinone",          "Frosinone");
        MAP.put("venezia",            "Venezia");
        MAP.put("parma",              "Parma");
        MAP.put("como",               "Como");
        // European clubs
        MAP.put("barcellona",         "Barcelona");
        MAP.put("barca",              "Barcelona");
        MAP.put("real madrid",        "Real Madrid");
        MAP.put("atletico",           "Atletico Madrid");
        MAP.put("atletico madrid",    "Atletico Madrid");
        MAP.put("psg",                "Paris Saint-Germain");
        MAP.put("paris",              "Paris Saint-Germain");
        MAP.put("man city",           "Manchester City");
        MAP.put("manchester city",    "Manchester City");
        MAP.put("man utd",            "Manchester United");
        MAP.put("manchester united",  "Manchester United");
        MAP.put("liverpool",          "Liverpool");
        MAP.put("chelsea",            "Chelsea");
        MAP.put("arsenal",            "Arsenal");
        MAP.put("tottenham",          "Tottenham Hotspur");
        MAP.put("spurs",              "Tottenham Hotspur");
        MAP.put("bayern",             "Bayern Munich");
        MAP.put("bayern monaco",      "Bayern Munich");
        MAP.put("dortmund",           "Borussia Dortmund");
        MAP.put("borussia dortmund",  "Borussia Dortmund");
        MAP.put("porto",              "Porto");
        MAP.put("benfica",            "Benfica");
        MAP.put("ajax",               "Ajax");
        MAP.put("psv",                "PSV Eindhoven");
        // National teams — Europe
        MAP.put("italia",             "Italy");
        MAP.put("italy",              "Italy");
        MAP.put("francia",            "France");
        MAP.put("france",             "France");
        MAP.put("germania",           "Germany");
        MAP.put("germany",            "Germany");
        MAP.put("inghilterra",        "England");
        MAP.put("england",            "England");
        MAP.put("spagna",             "Spain");
        MAP.put("spain",              "Spain");
        MAP.put("portogallo",         "Portugal");
        MAP.put("portugal",           "Portugal");
        MAP.put("olanda",             "Netherlands");
        MAP.put("paesi bassi",        "Netherlands");
        MAP.put("netherlands",        "Netherlands");
        MAP.put("belgio",             "Belgium");
        MAP.put("belgium",            "Belgium");
        MAP.put("svizzera",           "Switzerland");
        MAP.put("switzerland",        "Switzerland");
        MAP.put("croazia",            "Croatia");
        MAP.put("croatia",            "Croatia");
        MAP.put("serbia",             "Serbia");
        MAP.put("austria",            "Austria");
        MAP.put("danimarca",          "Denmark");
        MAP.put("denmark",            "Denmark");
        MAP.put("polonia",            "Poland");
        MAP.put("poland",             "Poland");
        MAP.put("ucraina",            "Ukraine");
        MAP.put("ukraine",            "Ukraine");
        MAP.put("turchia",            "Turkey");
        MAP.put("turkey",             "Turkey");
        MAP.put("scozia",             "Scotland");
        MAP.put("scotland",           "Scotland");
        MAP.put("galles",             "Wales");
        MAP.put("wales",              "Wales");
        MAP.put("ungheria",           "Hungary");
        MAP.put("hungary",            "Hungary");
        MAP.put("rep. ceca",          "Czech Republic");
        MAP.put("repubblica ceca",    "Czech Republic");
        MAP.put("czech republic",     "Czech Republic");
        MAP.put("slovacchia",         "Slovakia");
        MAP.put("slovakia",           "Slovakia");
        MAP.put("slovenia",           "Slovenia");
        MAP.put("albania",            "Albania");
        MAP.put("georgia",            "Georgia");
        MAP.put("romania",            "Romania");
        // Additional European nations (qualificazioni FIBA, Nations League, ecc.)
        MAP.put("islanda",            "Iceland");
        MAP.put("iceland",            "Iceland");
        MAP.put("finlandia",          "Finland");
        MAP.put("finland",            "Finland");
        MAP.put("norvegia",           "Norway");
        MAP.put("norway",             "Norway");
        MAP.put("svezia",             "Sweden");
        MAP.put("sweden",             "Sweden");
        MAP.put("grecia",             "Greece");
        MAP.put("greece",             "Greece");
        MAP.put("montenegro",         "Montenegro");
        MAP.put("lituania",           "Lithuania");
        MAP.put("lithuania",          "Lithuania");
        MAP.put("lettonia",           "Latvia");
        MAP.put("latvia",             "Latvia");
        MAP.put("estonia",            "Estonia");
        MAP.put("bosnia",             "Bosnia and Herzegovina");
        MAP.put("bosnia erzegovina",  "Bosnia and Herzegovina");
        MAP.put("bosnia herzegovina", "Bosnia and Herzegovina");
        MAP.put("macedonia",          "North Macedonia");
        MAP.put("macedonia del nord", "North Macedonia");
        MAP.put("north macedonia",    "North Macedonia");
        MAP.put("kosovo",             "Kosovo");
        MAP.put("israele",            "Israel");
        MAP.put("israel",             "Israel");
        MAP.put("bielorussia",        "Belarus");
        MAP.put("belarus",            "Belarus");
        MAP.put("russia",             "Russia");
        MAP.put("irlanda",            "Republic of Ireland");
        MAP.put("ireland",            "Republic of Ireland");
        MAP.put("irlanda del nord",   "Northern Ireland");
        MAP.put("northern ireland",   "Northern Ireland");
        MAP.put("lussemburgo",        "Luxembourg");
        MAP.put("luxembourg",         "Luxembourg");
        MAP.put("cipro",              "Cyprus");
        MAP.put("cyprus",             "Cyprus");
        MAP.put("bulgaria",           "Bulgaria");
        MAP.put("moldova",            "Moldova");
        MAP.put("armenia",            "Armenia");
        MAP.put("azerbaigian",        "Azerbaijan");
        MAP.put("azerbaijan",         "Azerbaijan");
        MAP.put("kazakistan",         "Kazakhstan");
        MAP.put("kazakhstan",         "Kazakhstan");
        MAP.put("gibilterra",         "Gibraltar");
        MAP.put("gibraltar",          "Gibraltar");
        MAP.put("san marino",         "San Marino");
        MAP.put("andorra",            "Andorra");
        MAP.put("malta",              "Malta");
        // National teams — South America
        MAP.put("brasile",            "Brazil");
        MAP.put("brazil",             "Brazil");
        MAP.put("argentina",          "Argentina");
        MAP.put("uruguay",            "Uruguay");
        MAP.put("colombia",           "Colombia");
        MAP.put("ecuador",            "Ecuador");
        MAP.put("venezuela",          "Venezuela");
        MAP.put("paraguay",           "Paraguay");
        MAP.put("chile",              "Chile");
        MAP.put("perù",               "Peru");
        MAP.put("peru",               "Peru");
        MAP.put("bolivia",            "Bolivia");
        // National teams — North/Central America & Caribbean
        MAP.put("usa",                "USA");
        MAP.put("stati uniti",        "USA");
        MAP.put("canada",             "Canada");
        MAP.put("messico",            "Mexico");
        MAP.put("mexico",             "Mexico");
        MAP.put("panama",             "Panama");
        MAP.put("costa rica",         "Costa Rica");
        MAP.put("honduras",           "Honduras");
        MAP.put("giamaica",           "Jamaica");
        MAP.put("jamaica",            "Jamaica");
        // National teams — Africa
        MAP.put("marocco",            "Morocco");
        MAP.put("morocco",            "Morocco");
        MAP.put("senegal",            "Senegal");
        MAP.put("nigeria",            "Nigeria");
        MAP.put("camerun",            "Cameroon");
        MAP.put("cameroon",           "Cameroon");
        MAP.put("ghana",              "Ghana");
        MAP.put("costa d'avorio",     "Ivory Coast");
        MAP.put("costa d avorio",     "Ivory Coast");
        MAP.put("ivory coast",        "Ivory Coast");
        MAP.put("egitto",             "Egypt");
        MAP.put("egypt",              "Egypt");
        MAP.put("sud africa",         "South Africa");
        MAP.put("south africa",       "South Africa");
        MAP.put("mali",               "Mali");
        MAP.put("guinea",             "Guinea");
        MAP.put("tanzania",           "Tanzania");
        MAP.put("angola",             "Angola");
        MAP.put("mozambico",          "Mozambique");
        MAP.put("mozambique",         "Mozambique");
        MAP.put("zimbabwe",           "Zimbabwe");
        MAP.put("benin",              "Benin");
        MAP.put("zambia",             "Zambia");
        MAP.put("gabon",              "Gabon");
        MAP.put("tunisia",            "Tunisia");
        MAP.put("algeria",            "Algeria");
        // National teams — Asia & Oceania
        MAP.put("giappone",           "Japan");
        MAP.put("japan",              "Japan");
        MAP.put("corea del sud",      "South Korea");
        MAP.put("corea",              "South Korea");
        MAP.put("south korea",        "South Korea");
        MAP.put("australia",          "Australia");
        MAP.put("arabia saudita",     "Saudi Arabia");
        MAP.put("saudi arabia",       "Saudi Arabia");
        MAP.put("iran",               "Iran");
        MAP.put("uzbekistan",         "Uzbekistan");
        MAP.put("indonesia",          "Indonesia");
        MAP.put("giordania",          "Jordan");
        MAP.put("jordan",             "Jordan");
        MAP.put("bahrain",            "Bahrain");
        MAP.put("iraq",               "Iraq");
        MAP.put("qatar",              "Qatar");
        MAP.put("nuova zelanda",      "New Zealand");
        MAP.put("new zealand",        "New Zealand");
    }
}
