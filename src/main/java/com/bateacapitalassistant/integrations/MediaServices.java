package com.bateacapitalassistant.integrations;

import com.fasterxml.jackson.databind.JsonNode;

import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.io.IOException;
import java.util.*;

import static com.bateacapitalassistant.integrations.IntegrationSupport.*;

public final class MediaServices {
    private static final Set<String> ATTENTION = Set.of("metaDL", "forcedMetaDL", "stalledDL", "error", "missingFiles");
    private static final Set<String> DOWNLOADING = Set.of("downloading", "forcedDL");
    private static final Map<String, String> TORRENT_LABELS = Map.of("metaDL", "FETCHING METADATA",
            "forcedMetaDL", "FETCHING METADATA (forced)", "stalledDL", "STALLED", "queuedDL", "QUEUED");

    private MediaServices() {
    }

    private static JsonNode arr(boolean sonarr, String path, Object body) throws IOException, InterruptedException {
        String port = sonarr ? "8989" : "7878";
        String key = IntegrationSupport.secret(sonarr ? "sonarr-api-key" : "radarr-api-key");
        return IntegrationSupport.request("http://192.168.1.152:" + port + "/api/v3/" + path, body,
                Map.of("X-Api-Key", key), 25);
    }

    public static String queue(boolean sonarr) throws IOException, InterruptedException {
        var queue = arr(sonarr, "queue?page=1&pageSize=15" + (sonarr
                ? "&includeUnknownSeriesItems=true&includeSeries=true&includeEpisode=true"
                : "&includeUnknownMovieItems=true&includeMovie=true"), null);
        var health = rows(arr(sonarr, "health", null));
        var lines = new ArrayList<String>();
        int count = queue.path("totalRecords").asInt();
        lines.add((sonarr ? "Sonarr: " : "Films (Radarr): ") + count + " queue entries");
        for (var row : queue.path("records")) {
            String title = first(value(row.path(sonarr ? "series" : "movie"), "title", ""),
                    value(row, "title", ""), sonarr ? "Unknown series" : "Unknown film");
            var episode = row.path("episode");
            if (sonarr && episode.hasNonNull("episodeNumber"))
                title += format(" — S%02dE%02d", episode.path("seasonNumber").asInt(), episode.path("episodeNumber").asInt());
            double total = row.path("size").asDouble();
            var remaining = row.path("sizeleft");
            String progress = total > 0 && remaining.isNumber()
                    ? format(" — %.1f%%", Math.clamp(100 * (total - remaining.asDouble()) / total, 0, 100)) : "";
            lines.add("• " + title + " — " + first(value(row, "status", ""), "unknown") + progress);
            for (var status : row.path("statusMessages")) {
                String label = value(status, "title", "");
                if (!label.isEmpty()) lines.add("  " + limit(label, 250));
                rows(status.path("messages")).stream().limit(3)
                        .forEach(message -> lines.add("  " + limit(message.asText(), 250)));
            }
        }
        if (queue.path("records").isEmpty()) lines.add("No queued downloads or import issues reported.");
        if (count > 15) lines.add("Showing the first 15 queue entries.");
        if (!sonarr) lines.add("\nHealth: " + (health.isEmpty() ? "no alerts reported" : "alerts"));
        else if (!health.isEmpty()) lines.add("\nHealth alerts");
        for (var item : health.stream().limit(5).toList())
            lines.add("• "
                    + (sonarr ? value(item, "type", "alert") + ": " : "") + limit(value(item, "message", "Unknown issue"), 400));
        if (sonarr) lines.add("\nSonarr download/import status—not Tdarr transcoding progress.");
        return String.join("\n", lines);
    }

    @FunctionalInterface
    interface ArrClient { JsonNode request(boolean sonarr, String path, Object body) throws IOException, InterruptedException; }

    public static String searchSeason(List<String> parts) throws IOException, InterruptedException {
        return searchShows(parts, MediaServices::arr);
    }

    static String searchShows(List<String> parts, ArrClient client) throws IOException, InterruptedException {
        String usage = "Use /shows search \"Exact Show Title\" all seasons or /shows search \"Exact Show Title\" season 6.";
        int count = parts.size();
        if (count < 3 || !parts.get(1).equalsIgnoreCase("search")) return usage;
        Integer season = null;
        int titleEnd = count;
        if (count >= 5 && parts.get(count - 2).equalsIgnoreCase("season")) {
            try { season = Integer.valueOf(parts.getLast()); } catch (NumberFormatException e) { return usage; }
            if (season < 1) return usage;
            titleEnd -= 2;
        } else if (count >= 5 && parts.get(count - 2).equalsIgnoreCase("all")
                && parts.getLast().equalsIgnoreCase("seasons")) titleEnd -= 2;
        String title = String.join(" ", parts.subList(2, titleEnd)).strip();
        if (title.isEmpty()) return usage;
        var shows = rows(client.request(true, "series", null)).stream()
                .filter(row -> fold(row.path("title").asText()).equals(fold(title))).toList();
        if (shows.size() != 1)
            return "No unique exact show title in Sonarr. Check the title in Sonarr; nothing searched.";
        var show = shows.getFirst();
        final Integer selectedSeason = season;
        var monitoredSeasons = new HashSet<Integer>();
        for (var row : show.path("seasons"))
            if (row.path("monitored").asBoolean() && row.path("seasonNumber").asInt() > 0)
                monitoredSeasons.add(row.path("seasonNumber").asInt());
        if (!show.path("monitored").asBoolean() || (season != null && !monitoredSeasons.contains(season)))
            return "That show/season is absent or not monitored. Nothing searched; monitoring settings were not changed.";
        long id = show.required("id").longValue();
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        var missing = new LinkedHashSet<Long>();
        for (var episode : client.request(true, "episode?seriesId=" + id, null)) {
            int episodeSeason = episode.path("seasonNumber").asInt();
            String airDate = episode.path("airDate").asText("");
            if (monitoredSeasons.contains(episodeSeason) && (selectedSeason == null || selectedSeason == episodeSeason)
                    && episode.path("monitored").asBoolean() && !episode.path("hasFile").asBoolean()
                    && !airDate.isEmpty() && airDate.compareTo(today) <= 0)
                missing.add(episode.required("id").longValue());
        }
        if (missing.isEmpty()) return "No aired, monitored missing episodes in that selection. No search started.";
        var queued = client.request(true, "queue?page=1&pageSize=1000&includeUnknownSeriesItems=true", null);
        if (queued.path("totalRecords").asInt() > queued.path("records").size())
            return "Sonarr queue is too large to check safely. Nothing searched.";
        for (var row : queued.path("records"))
            if ((row.hasNonNull("episodeId") && missing.contains(row.path("episodeId").longValue()))
                    || (row.path("seriesId").longValue() == id && (!row.hasNonNull("episodeId"))
                        && (selectedSeason == null || !row.hasNonNull("seasonNumber") || row.path("seasonNumber").asInt() == selectedSeason)))
                return "This selection already has queue entries. Check /shows before searching again.";
        try {
            client.request(true, "command", Map.of("name", "EpisodeSearch", "episodeIds", missing));
        } catch (IOException | RuntimeException e) {
            return "Search submission outcome uncertain. Check Sonarr tasks/queue before retrying.";
        }
        return format("Search submitted for %s%s: %d missing episodes. Sonarr may automatically grab eligible releases. Use /shows for progress.",
                show.path("title").asText(), season == null ? " (all monitored seasons)" : " season " + season, missing.size());
    }

    public static String searchFilm(List<String> parts) throws IOException, InterruptedException {
        return searchFilm(parts, MediaServices::arr);
    }

    static String searchFilm(List<String> parts, ArrClient client) throws IOException, InterruptedException {
        String usage = "Use /films search \"Exact Film Title\" [year]. Search can automatically grab a release.";
        if (parts.size() < 3 || !parts.get(1).equalsIgnoreCase("search")) return usage;
        var words = new ArrayList<>(parts.subList(2, parts.size()));
        Integer year = null;
        if (words.size() > 1 && words.getLast().matches("[0-9]{4}")) year = Integer.valueOf(words.removeLast());
        String title = String.join(" ", words).strip();
        if (title.isEmpty()) return usage;
        final Integer selectedYear = year;
        var films = rows(client.request(false, "movie", null)).stream()
                .filter(row -> fold(row.path("title").asText()).equals(fold(title)))
                .filter(row -> selectedYear == null || row.path("year").asInt() == selectedYear).toList();
        if (films.size() != 1) return "No unique exact film title in Radarr. Check the title and year in Radarr; nothing searched.";
        var film = films.getFirst();
        if (!film.path("monitored").asBoolean()) return "That film is not monitored. Nothing searched; monitoring was not changed.";
        if (film.path("hasFile").asBoolean()) return "That film already has a local file. No search started.";
        long id = film.required("id").longValue();
        var queued = client.request(false, "queue?page=1&pageSize=1000&includeUnknownMovieItems=true", null);
        if (queued.path("totalRecords").asInt() > queued.path("records").size())
            return "Radarr queue is too large to check safely. Nothing searched.";
        for (var row : queued.path("records"))
            if (row.path("movieId").asLong() == id) return "This film already has a queue entry. Check /films before searching again.";
        try {
            client.request(false, "command", Map.of("name", "MoviesSearch", "movieIds", List.of(id)));
        } catch (IOException | RuntimeException e) {
            return "Search submission outcome uncertain. Check Radarr tasks/queue before retrying.";
        }
        return "Search submitted for " + film.path("title").asText() + " (" + film.path("year").asText() + "). Radarr may automatically grab an eligible release. Use /films for progress.";
    }

    public static String searchAll(boolean sonarr) throws IOException, InterruptedException {
        return searchAll(sonarr, MediaServices::arr);
    }

    static String searchAll(boolean sonarr, ArrClient client) throws IOException, InterruptedException {
        String service = sonarr ? "Sonarr" : "Radarr";
        var queue = client.request(sonarr, "queue?page=1&pageSize=1000&includeUnknown"
                + (sonarr ? "Series" : "Movie") + "Items=true", null);
        if (!queue.path("records").isArray() || !queue.path("totalRecords").isNumber()
                || queue.path("totalRecords").asInt() > queue.path("records").size())
            return service + ": queue could not be checked completely. Nothing searched.";
        var queuedItems = new HashSet<Long>();
        var queuedSeries = new HashSet<Long>();
        for (var row : queue.path("records")) {
            String itemKey = sonarr ? "episodeId" : "movieId";
            if (row.hasNonNull(itemKey) && row.path(itemKey).asLong() > 0) queuedItems.add(row.path(itemKey).asLong());
            else if (sonarr && row.hasNonNull("seriesId")) queuedSeries.add(row.path("seriesId").asLong());
            else return service + ": queue contains an unidentified item. Nothing searched.";
        }
        var missing = new LinkedHashSet<Long>();
        int skipped = 0;
        var library = client.request(sonarr, sonarr ? "series" : "movie", null);
        if (!library.isArray()) return service + ": invalid library response. Nothing searched.";
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        for (var item : library) {
            if (!item.path("monitored").asBoolean()) continue;
            long id = item.required("id").longValue();
            if (!sonarr) {
                if (!item.path("hasFile").asBoolean()) {
                    if (queuedItems.contains(id)) skipped++; else missing.add(id);
                }
                continue;
            }
            if (queuedSeries.contains(id)) { skipped++; continue; }
            var seasons = new HashSet<Integer>();
            for (var season : item.path("seasons"))
                if (season.path("monitored").asBoolean() && season.path("seasonNumber").asInt() > 0)
                    seasons.add(season.path("seasonNumber").asInt());
            if (seasons.isEmpty()) continue;
            var episodes = client.request(true, "episode?seriesId=" + id, null);
            if (!episodes.isArray()) return service + ": invalid episode response. Nothing searched.";
            for (var episode : episodes) {
                String date = episode.path("airDate").asText("");
                if (seasons.contains(episode.path("seasonNumber").asInt()) && episode.path("monitored").asBoolean()
                        && !episode.path("hasFile").asBoolean() && !date.isEmpty() && date.compareTo(today) <= 0) {
                    long episodeId = episode.required("id").longValue();
                    if (queuedItems.contains(episodeId)) skipped++; else missing.add(episodeId);
                }
            }
        }
        String skippedText = " Skipped " + skipped + " queued items or shows with unidentified queued episodes.";
        if (missing.isEmpty()) return service + ": no eligible missing items to search." + skippedText;
        try {
            client.request(sonarr, "command", sonarr
                    ? Map.of("name", "EpisodeSearch", "episodeIds", missing)
                    : Map.of("name", "MoviesSearch", "movieIds", missing));
        } catch (IOException | RuntimeException e) {
            return service + ": search submission outcome uncertain. Check tasks and queue before retrying." + skippedText;
        }
        return service + ": search submitted for " + missing.size() + (sonarr ? " missing episodes." : " missing films.")
                + skippedText + " Eligible releases may be grabbed; downloads are not necessarily complete.";
    }

    private static String fold(String value) {
        return value.toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static JsonNode torrentGet(HttpClient client, String base, String path) throws IOException, InterruptedException {
        return IntegrationSupport.JSON.readTree(IntegrationSupport.http(client, base + "/api/v2/" + path, null, Map.of("Referer", base), 20));
    }

    public static String torrents() throws IOException, InterruptedException {
        var config = IntegrationSupport.JSON.readTree(IntegrationSupport.SECRETS.resolve("qbittorrent.json").toFile());
        String base = config.required("url").asText().replaceAll("/+$", "");
        var client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        String credentials = "username=" + encode(config.required("username").asText())
                + "&password=" + encode(config.required("password").asText());
        String login = IntegrationSupport.http(client, base + "/api/v2/auth/login", credentials,
                Map.of("Referer", base, "Content-Type", "application/x-www-form-urlencoded"), 20).strip();
        if (!login.isEmpty() && !login.equals("Ok."))
            throw new IllegalStateException("qBittorrent authentication failed");
        var info = torrentGet(client, base, "transfer/info");
        var torrents = rows(torrentGet(client, base, "torrents/info"));
        var counts = IntegrationSupport.JSON.createObjectNode();
        for (var torrent : torrents) {
            String state = value(torrent, "state", "unknown");
            counts.put(state, counts.path(state).asInt() + 1);
        }
        var lines = new ArrayList<String>();
        lines.add("qBittorrent status — " + LocalTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("HH:mm")) + " UTC");
        lines.add("Connection: " + value(info, "connection_status", "unknown"));
        lines.add("Download: " + size(info.path("dl_info_speed")) + "/s; upload: " + size(info.path("up_info_speed")) + "/s");
        lines.add(torrents.size() + " torrents; " + counts(counts, ", ", true));
        var order = Comparator.comparingInt(MediaServices::torrentRank)
                .thenComparing(row -> row.path("progress").asDouble() >= 1)
                .thenComparing(row -> row.path("name").asText());
        for (var row : torrents.stream().sorted(order).limit(15).toList()) {
            String state = value(row, "state", "unknown");
            lines.add(format("• %s — %s; %.1f%%; %s/s; %s connected seeds", limit(value(row, "name", "Unknown"), 180),
                    TORRENT_LABELS.getOrDefault(state, state), row.path("progress").asDouble() * 100,
                    size(row.path("dlspeed")), value(row, "num_seeds", "0")));
            long added = row.path("added_on").asLong();
            if (ATTENTION.contains(state) && added != 0) lines.add("  Added "
                    + Math.max(0, (Instant.now().getEpochSecond() - added) / 60) + " min ago (not necessarily time stuck).");
        }
        if (torrents.size() > 15)
            lines.add("Showing 15 torrents: downloading first, then metadata/stalled/errors, then others.");
        if (torrents.isEmpty()) lines.add("No torrents.");
        return String.join("\n", lines);
    }

    private static int torrentRank(JsonNode row) {
        String state = row.path("state").asText();
        if (DOWNLOADING.contains(state)) return 0;
        return ATTENTION.contains(state) ? 1 : 2;
    }
}
