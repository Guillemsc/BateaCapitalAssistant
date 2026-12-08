package com.bateacapitalassistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.bateacapitalassistant.integrations.*;

import static com.bateacapitalassistant.integrations.IntegrationSupport.*;

import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

final class Commands {
    static final Set<String> SUPPORTED = Set.of("/nas", "/disk", "/transcoding", "/seerr",
            "/music", "/home", "/shows", "/films", "/qbittorrent", "/refresh", "/space", "/backups", "/services", "/queue");
    static final String HELP = """
            Commands

            /shows — episode downloads and import issues
            /shows search-all — search all missing episodes
            /shows search "Show Title" all seasons — search for missing episodes
            /shows search "Show Title" season 6 — search a season
            /films — film downloads and import issues
            /films search-all — search all missing films
            /films search "Film Title" 2020 — search for a missing film
            /qbittorrent — torrent states and speeds
            /refresh — update Telegram command menu
            /nas
            /space — disk capacity and available space
            /backups — latest backup job results
            /services — running, stopped and unhealthy containers
            /queue — combined show, film and music downloads
            /disk
            /transcoding
            /seerr help
            /music — Downtify music queue and progress
            /music search "Title or artist"
            /music request "Song title" "Artist"
            /music releases "Artist"
            /home [Area or device name]

            Requests submit only on a unique validated match. Ambiguous matches require clarification. Album downloads and direct home controls are not supported.""";
    private static final String SEERR_HELP = """
            Seerr commands
            /seerr
            /seerr search "Film Name"
            /seerr seasons "Show Name"
            /seerr request "Film Name" 2016
            /seerr request "Show Name" season 2
            /seerr request "Show Name" all seasons

            Year is optional. For TV, specify a season number or all seasons. Requests submit only if the title resolves uniquely; ambiguous titles return choices.""";

    static String canonical(String command) {
        String name = command.split("@", 2)[0].toLowerCase(Locale.ROOT);
        return switch (name) {
            case "/sonarr", "/sonar" -> "/shows";
            case "/radarr" -> "/films";
            case "/tdarr" -> "/transcoding";
            case "/seer" -> "/seerr";
            default -> name;
        };
    }

    static String help(String command) {
        String name = canonical(command.startsWith("/") ? command : "/" + command);
        return switch (name) {
            case "/seerr" -> SEERR_HELP;
            case "/music" -> """
                    Music commands
                    /music
                    /music search Title or artist
                    /music releases Artist name
                    /music request "Song title" "Artist"

                    Requests can start downloads. Use quotes to separate the song title and artist.
                    """.strip();
            case "/shows" -> """
                    Show commands
                    /shows
                    /shows search-all
                    /shows search "Show Title" season 6
                    /shows search "Show Title" all seasons

                    Searches can automatically grab releases for aired, monitored missing episodes.
                    """.strip();
            case "/films" -> "/films\n/films search-all\n/films search \"Film Title\" [year] — search for a missing monitored film";
            case "/home" -> "/home [Area or device name]";
            case "/disk" -> "/disk — disk rates and busiest readable processes";
            case "/qbittorrent", "/nas", "/transcoding", "/space", "/backups", "/services", "/queue" -> name;
            case "/refresh" -> "/refresh — update the Telegram command menu";
            default -> HELP;
        };
    }

    static boolean isRefreshableStatus(String command, String input) {
        try {
            List<String> parts = split(input);
            return parts.size() == 1 && SUPPORTED.contains(command) && !command.equals("/refresh");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    interface Refresh {
        void run() throws IOException, InterruptedException;
    }

    private final Refresh refresh;

    Commands(Refresh refresh) {
        this.refresh = refresh;
    }

    static List<String> split(String text) {
        text = text.replace('“', '"').replace('”', '"').replace('‘', '\'').replace('’', '\'');
        var parts = new ArrayList<String>();
        var word = new StringBuilder();
        char quote = 0;
        boolean started = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\\' && quote != '\'') {
                if (i + 1 == text.length()) throw new IllegalArgumentException();
                char next = text.charAt(++i);
                if (quote == '"' && next != '"' && next != '\\') word.append(ch);
                word.append(next);
                started = true;
            } else if (quote != 0) {
                if (ch == quote) quote = 0;
                else word.append(ch);
            } else if ((ch == '"' || ch == '\'') && !started) {
                quote = ch;
                started = true;
            } else if (" \t\r\n".indexOf(ch) >= 0) {
                if (started) parts.add(word.toString());
                word.setLength(0);
                started = false;
            } else {
                word.append(ch);
                started = true;
            }
        }
        if (quote != 0) throw new IllegalArgumentException();
        if (started) parts.add(word.toString());
        return parts;
    }

    String run(String command, String input) throws IOException, InterruptedException {
        command = canonical(command);
        List<String> parts;
        try {
            parts = split(input);
        } catch (IllegalArgumentException e) {
            return "Check the quotation marks or trailing backslash.\n\n" + help(command);
        }
        if (parts.isEmpty()) return help(command);
        String action = parts.size() > 1 ? parts.get(1).toLowerCase(Locale.ROOT) : "status";
        if (action.equals("help") && parts.size() == 2) return help(command);
        boolean status = parts.size() == 1;
        return switch (command) {
            case "/refresh" -> {
                if (parts.size() != 1) yield help(command);
                refresh.run();
                yield "Telegram command menu refreshed.\n\n" + HELP;
            }
            case "/shows" -> status ? MediaServices.queue(true)
                    : action.equals("search-all") && parts.size() == 2 ? MediaServices.searchAll(true) : MediaServices.searchSeason(parts);
            case "/films" -> {
                if (status) yield MediaServices.queue(false);
                if (action.equals("search-all") && parts.size() == 2) yield MediaServices.searchAll(false);
                if (action.equals("search")) yield MediaServices.searchFilm(parts);
                yield help(command);
            }
            case "/qbittorrent" -> status ? MediaServices.torrents() : help(command);
            case "/transcoding" -> status ? Status.transcoding() : help(command);
            case "/nas" -> status ? Status.nas() : help(command);
            case "/space" -> status ? Status.space() : help(command);
            case "/backups" -> status ? Backups.read().text() : help(command);
            case "/services" -> status ? Services.status() : help(command);
            case "/queue" -> status ? Status.queue() : help(command);
            case "/disk" -> status ? Status.disk() : help(command);
            case "/home" -> action.equals("status") && !status ? help(command)
                    : Status.home(String.join(" ", parts.subList(1, parts.size())));
            case "/music" -> music(action, parts);
            case "/seerr" -> status ? Status.seerr() : seerr(action, parts);
            default -> HELP;
        };
    }

    static String recording(JsonNode row) {
        String album = row.path("album_name").asText("");
        return "• " + value(row, "name", "None") + " — " + join(row.path("artists"), ", ")
                + (album.isEmpty() ? "" : " (" + album + ")");
    }

    private static String music(String action, List<String> parts) throws IOException, InterruptedException {
        if (parts.size() == 1) return Status.downloads();
        if (action.equals("search") && parts.size() >= 3) {
            String query = String.join(" ", parts.subList(2, parts.size())).strip();
            if (query.isEmpty() || Bridge.length(query) > 200)
                return "Use a query between 1 and 200 characters.\n\n" + help("/music");
            var results = rows(Music.search(query).path("results"));
            return "Song matches\n" + (results.isEmpty() ? "No matches."
                    : String.join("\n", results.stream().map(Commands::recording).toList()));
        }
        if (action.equals("releases") && parts.size() >= 3) {
            String artist = String.join(" ", parts.subList(2, parts.size())).strip();
            if (artist.isEmpty() || Bridge.length(artist) > 200)
                return "Use an artist name between 1 and 200 characters.\n\n" + help("/music");
            var data = Music.releases(artist, 10);
            var lines = new ArrayList<String>();
            if (data.path("needs_clarification").asBoolean()) {
                lines.add("Artist needs clarification; nothing downloaded.");
                for (var row : data.path("choices"))
                    lines.add("• " + value(row, "name", "None") + " — "
                            + first(join(row.path("example_albums"), ", "), "No example albums returned"));
                lines.add("Select the exact artist in Downtify.");
            } else {
                lines.add(value(data, "artist", parts.get(2)) + " — latest catalog releases");
                for (var row : data.path("items"))
                    lines.add("• " + value(row, "name", "None") + " — "
                            + first(value(row, "release_date", ""), value(row, "year", ""), "Date unknown")
                            + " (" + first(value(row, "release_type", ""), "release") + ")");
                lines.add("Catalog dates, not a comparison against your local library.");
            }
            return String.join("\n", lines);
        }
        if (action.equals("request") && parts.size() == 4) {
            if (parts.get(2).isBlank() || parts.get(3).isBlank()
                    || Bridge.length(parts.get(2)) > 90 || Bridge.length(parts.get(3)) > 90)
                return "Use a title and artist between 1 and 90 characters each.\n\n" + help("/music");
            var data = Music.request(parts.get(2), parts.get(3));
            if (data.path("needs_clarification").asBoolean()) {
                var lines = new ArrayList<String>();
                lines.add("No download submitted. Choose a recording/version:");
                data.path("choices").forEach(r -> lines.add(recording(r)));
                lines.add("Select the exact recording in Downtify.");
                return String.join("\n", lines);
            }
            if (data.path("submitted").asBoolean())
                return "Submitted to Downtify: " + value(data, "title", parts.get(2))
                        + "\nUse /music for progress. Not necessarily completed yet.";
            return reason(data, "No new download submitted.");
        }
        return help("/music");
    }

    static String reason(JsonNode data, String fallback) {
        return first(value(data, "reason", ""), value(data, "note", ""), fallback);
    }

    private static String filmLabel(JsonNode row) {
        String date = limit(value(row, "date", ""), 4);
        return "• " + first(value(row, "title", ""), "Title unavailable") + (date.isEmpty() ? "" : " (" + date + ")");
    }

    private static String seerr(String action, List<String> parts) throws IOException, InterruptedException {
        if (!Set.of("search", "seasons", "request").contains(action) || parts.size() < 3) return SEERR_HELP;
        var words = new ArrayList<>(parts.subList(2, parts.size()));
        boolean request = action.equals("request");
        boolean seasonLookup = action.equals("seasons");
        Integer year = null;
        Integer season = null;
        boolean allSeasons = request && words.size() >= 3 && words.get(words.size() - 2).equalsIgnoreCase("all")
                && words.getLast().equalsIgnoreCase("seasons");
        if (allSeasons) words.subList(words.size() - 2, words.size()).clear();
        else if (request && words.size() >= 3 && words.get(words.size() - 2).equalsIgnoreCase("season")) {
            String number = words.getLast();
            if (!number.matches("[1-9][0-9]{0,2}")) return SEERR_HELP;
            season = Integer.valueOf(number);
            words.subList(words.size() - 2, words.size()).clear();
        }
        if (request && words.size() >= 2 && Set.of("-", "—").contains(words.get(words.size() - 2))) {
            String type = words.getLast().toLowerCase(Locale.ROOT);
            if (type.equals("tv")) return "Specify the season: /seerr request \"Show Name\" season 2";
            if (type.equals("movie")) words.subList(words.size() - 2, words.size()).clear();
        }
        if ((request || seasonLookup) && words.size() > 1 && words.getLast().matches("\\d{4}|\\(\\d{4}\\)"))
            year = Integer.valueOf(words.removeLast().replace("(", "").replace(")", ""));
        String title = String.join(" ", words).strip();
        if ((request || seasonLookup) && year == null) {
            var match = Pattern.compile("(.+?)\\s+\\((\\d{4})\\)").matcher(title);
            if (match.matches()) {
                title = match.group(1).strip();
                year = Integer.valueOf(match.group(2));
            }
        }
        if (title.isEmpty() || Bridge.length(title) > 200)
            return "Use a title between 1 and 200 characters.\n\n" + SEERR_HELP;
        var lines = new ArrayList<String>();
        JsonNode yearNode = year == null ? null : Bridge.JSON.valueToTree(year);
        if (seasonLookup) {
            var result = Seerr.seasons(title, yearNode);
            if (result.has("seasons")) {
                var seasons = result.path("seasons");
                String blocker = result.has("request_blocker") ? "\n" + result.path("request_blocker").asText() : "";
                return result.path("title").asText() + "\nSeerr season numbers: "
                        + (seasons.isEmpty() ? "none listed" : join(seasons, ", ")) + blocker;
            }
            var shows = rows(result.path("choices")).stream().filter(r -> r.path("type").asText().equals("tv")).toList();
            if (shows.isEmpty()) return "No matching TV shows found in Seerr.";
            lines.add("Choose an exact TV show title and, if needed, its first-air year:");
            shows.forEach(row -> lines.add(filmLabel(row)));
            return String.join("\n", lines);
        }
        if (!request) {
            var results = Seerr.search(title).path("results");
            if (results.isEmpty()) return "No matching films or shows found.";
            lines.add("Seerr matches");
            for (var row : results) lines.add(filmLabel(row) + " — " + value(row, "type", "unknown"));
            lines.add("\nFilms: /seerr request \"Exact Title\" year\n"
                    + "Look up TV season numbers: /seerr seasons \"Exact Title\"");
            return String.join("\n", lines);
        }
        JsonNode result;
        if (allSeasons) result = Seerr.requestAllSeasons(title, yearNode);
        else if (season != null) result = Seerr.requestSeason(title, yearNode, season);
        else result = Seerr.request(title, yearNode);
        if (result.path("needs_clarification").asBoolean()) {
            var choices = rows(result.path("choices"));
            if (season != null || allSeasons) {
                lines.add("No request submitted. Choose an exact TV show title and, if needed, its first-air year:");
                choices.stream().filter(r -> r.path("type").asText().equals("tv")).forEach(row -> lines.add(filmLabel(row)));
                lines.add("/seerr request \"Exact Show Title\" year " + (allSeasons ? "all seasons" : "season " + season));
                return String.join("\n", lines);
            }
            var films = choices.stream().filter(r -> r.path("type").asText().equals("movie")).toList();
            if (films.isEmpty()) {
                if (choices.stream().anyMatch(r -> r.path("type").asText().equals("tv")))
                    return "This matches a TV show. No request submitted. Specify its season with:\n/seerr request \"" + title + "\" season 2";
                return "No request submitted: no matching films were returned.\nTry /seerr search \"" + title
                        + "\"\nThen /seerr request \"Exact Title\" year";
            }
            lines.add("No request submitted. Please choose the exact film title and year:");
            films.forEach(row -> lines.add(filmLabel(row)));
            lines.add("\n/seerr request \"Exact Title\" year\nIf title and year still match multiple films, use Seerr directly to select the exact one.");
            return String.join("\n", lines);
        }
        if (result.path("submitted").asBoolean()) {
            String status = Map.of(1, "pending approval", 2, "approved", 3, "declined", 4, "failed", 5, "completed")
                    .getOrDefault(result.path("request_status").asInt(), "accepted");
            String submittedSeasons = result.has("seasons") ? "\nSeasons requested: " + join(result.path("seasons"), ", ") : "";
            return "Seerr request: " + value(result, "title", title) + submittedSeasons + "\nStatus: " + status
                    + "\nRequest ID: " + value(result, "request_id", "None") + "\nSubmission does not mean the download is complete.";
        }
        return reason(result, "No new request submitted.");
    }

    static String seerrFailure(Exception error, boolean submission) {
        String detail = BotMcp.commandFailureDetail(error);
        System.err.println("Seerr command failed: " + detail);
        return submission
                ? "Could not confirm the Seerr request (" + detail + "). Check Seerr before retrying."
                : "Could not read from Seerr (" + detail + ").";
    }
}
