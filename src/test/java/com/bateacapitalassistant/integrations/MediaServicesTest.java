package com.bateacapitalassistant.integrations;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MediaServicesTest {
    @Test
    void searchesOnlyAiredMonitoredMissingEpisodesAcrossSeasons() throws Exception {
        var submitted = new ArrayList<Object>();
        MediaServices.ArrClient client = (sonarr, path, body) -> {
            if (path.equals("series")) return IntegrationSupport.JSON.readTree("""
                    [{"id":1,"title":"Example","monitored":true,"seasons":[{"seasonNumber":1,"monitored":true},{"seasonNumber":2,"monitored":true},{"seasonNumber":3,"monitored":false}]}]
                    """);
            if (path.startsWith("episode?")) return IntegrationSupport.JSON.readTree("""
                    [{"id":11,"seasonNumber":1,"monitored":true,"hasFile":false,"airDate":"2020-01-01"},
                     {"id":12,"seasonNumber":2,"monitored":true,"hasFile":false,"airDate":"2020-01-01"},
                     {"id":13,"seasonNumber":2,"monitored":true,"hasFile":true,"airDate":"2020-01-01"},
                     {"id":14,"seasonNumber":3,"monitored":true,"hasFile":false,"airDate":"2020-01-01"},
                     {"id":15,"seasonNumber":1,"monitored":true,"hasFile":false,"airDate":"2999-01-01"}]
                    """);
            if (path.startsWith("queue?")) return IntegrationSupport.JSON.readTree("{\"totalRecords\":0,\"records\":[]}");
            submitted.add(body);
            return IntegrationSupport.JSON.readTree("{}");
        };
        assertTrue(MediaServices.searchShows(List.of("/shows", "search", "Example", "all", "seasons"), client).contains("2 missing episodes"));
        assertEquals(Map.of("name", "EpisodeSearch", "episodeIds", new LinkedHashSet<>(List.of(11L, 12L))), submitted.getFirst());
    }

    @Test
    void filmSearchRespectsExistingFileAndQueue() throws Exception {
        var submitted = new ArrayList<Object>();
        MediaServices.ArrClient client = (sonarr, path, body) -> {
            if (path.equals("movie")) return IntegrationSupport.JSON.readTree("[{\"id\":2,\"title\":\"Example\",\"year\":2020,\"monitored\":true,\"hasFile\":false}]");
            if (path.startsWith("queue?")) return IntegrationSupport.JSON.readTree("{\"totalRecords\":1,\"records\":[{\"movieId\":2}]}");
            submitted.add(body);
            return IntegrationSupport.JSON.readTree("{}");
        };
        assertTrue(MediaServices.searchFilm(List.of("/films", "search", "Example", "2020"), client).contains("already has a queue entry"));
        assertTrue(submitted.isEmpty());
    }
    @Test
    void libraryWideFilmSearchSkipsQueuedAndPresentFilms() throws Exception {
        var submitted = new ArrayList<Object>();
        MediaServices.ArrClient client = (sonarr, path, body) -> {
            if (path.startsWith("queue?")) return IntegrationSupport.JSON.readTree("{\"totalRecords\":1,\"records\":[{\"movieId\":2}]}");
            if (path.equals("movie")) return IntegrationSupport.JSON.readTree("""
                    [{"id":1,"monitored":true,"hasFile":false},{"id":2,"monitored":true,"hasFile":false},
                     {"id":3,"monitored":true,"hasFile":true},{"id":4,"monitored":false,"hasFile":false}]
                    """);
            submitted.add(body);
            return IntegrationSupport.JSON.readTree("{}");
        };
        assertTrue(MediaServices.searchAll(false, client).contains("1 missing films"));
        assertEquals(Map.of("name", "MoviesSearch", "movieIds", Set.of(1L)), submitted.getFirst());
    }

    @Test
    void libraryWideSearchDoesNotSubmitWhenQueueIsIncomplete() throws Exception {
        MediaServices.ArrClient client = (sonarr, path, body) -> {
            assertTrue(path.startsWith("queue?"));
            return IntegrationSupport.JSON.readTree("{\"totalRecords\":2,\"records\":[{\"movieId\":1}]}");
        };
        assertTrue(MediaServices.searchAll(false, client).contains("Nothing searched"));
    }
}
