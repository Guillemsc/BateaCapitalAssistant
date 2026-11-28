package com.bateacapitalassistant.integrations;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class IntegrationsTest {
    @Test
    void seerrMayOmitMediaInfoForAnUnrequestedShow() throws Exception {
        var details = IntegrationSupport.JSON.readTree("""
                {"externalIds":{"tvdbId":384541},"seasons":[{"seasonNumber":2}]}
                """);
        assertEquals(java.util.List.of(2), Seerr.unrequestedSeasons(Seerr.seasonNumbers(details), details.path("mediaInfo")));
        assertFalse(Seerr.missingTvdbMapping(details));
        assertThrows(java.io.IOException.class, () -> Seerr.unrequestedSeasons(java.util.List.of(2),
                IntegrationSupport.JSON.readTree("[]")));
    }

    @Test
    void detectsMissingTvdbMappingButAcceptsAnExistingMediaId() throws Exception {
        var details = IntegrationSupport.JSON.readTree("""
                {"externalIds":{"tvdbId":null},"mediaInfo":null}
                """);
        assertTrue(Seerr.missingTvdbMapping(details));
        ((com.fasterxml.jackson.databind.node.ObjectNode) details).putObject("mediaInfo").put("tvdbId", 123);
        assertFalse(Seerr.missingTvdbMapping(details));
    }

    @Test
    void usesSeerrSeasonNumberEvenWhenOnlyOneSeasonIsListed() throws Exception {
        var details = IntegrationSupport.JSON.readTree("""
                {"seasons":[{"seasonNumber":2}]}
                """);
        assertEquals(java.util.List.of(2), Seerr.seasonNumbers(details));
    }

    @Test
    void allSeasonsSkipsAvailableAndRequestedRegularSeasons() throws Exception {
        var details = IntegrationSupport.JSON.readTree("""
                {"seasons":[{"seasonNumber":0},{"seasonNumber":2},{"seasonNumber":4},{"seasonNumber":5},{"seasonNumber":7}],
                 "mediaInfo":{"seasons":[{"seasonNumber":2,"status":5}],"requests":[
                    {"status":1,"is4k":false,"seasons":[{"seasonNumber":4}]},
                    {"status":2,"is4k":true,"seasons":[{"seasonNumber":5}]}
                 ]}}
                """);
        assertEquals(java.util.List.of(5, 7), Seerr.unrequestedSeasons(Seerr.seasonNumbers(details), details.path("mediaInfo")));
    }

    @Test
    void encodesSeerrSearchSpacesAndReservedCharacters() {
        assertEquals("search?query=Cyberpunk%3A%20Edgerunners%202&page=1",
                Seerr.searchPath("Cyberpunk: Edgerunners 2"));
        assertEquals("search?query=A%2BB%20%26%20C%2A&page=1", Seerr.searchPath("A+B & C*"));
    }

    @Test
    void resolvesContainerNamesFromDockerResponse() throws Exception {
        String id = "a50914636f6d21de440daf36c0dd3ae6c90b393447530c57c9f607f7c8e18621";
        String json = "[{\"Id\":\"" + id + "\",\"Names\":[\"/homeassistant-homeassistant-1\"]}]";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 200 OK\r\nContent-Length: " + bytes.length + "\r\n\r\n";
        var input = new java.io.ByteArrayInputStream((headers + json).getBytes(StandardCharsets.UTF_8));
        var names = ContainerNames.parseResponse(input);
        assertEquals("homeassistant-homeassistant-1", names.get(id));
        Path proc = Files.createTempDirectory("process-fixture");
        try {
            Path process = Files.createDirectory(proc.resolve("42"));
            Files.writeString(process.resolve("stat"), "42 (python3) S " + "0 ".repeat(18) + "9876 0");
            Files.writeString(process.resolve("cgroup"), "8:cpu:/docker/" + id + "\n");
            assertEquals(" [container homeassistant-homeassistant-1]",
                    ProcessDiskIo.applicationHint(proc, "42", "9876", "python3", names));
        } finally {
            try (var paths = Files.walk(proc)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    @Test
    void readsChunkedDockerResponsesAndRejectsInvalidNames() throws Exception {
        String id = "a".repeat(64);
        String json = "[{\"Id\":\"" + id + "\",\"Names\":[\"/valid-name\"]}]";
        String response = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n"
                + Integer.toHexString(json.getBytes(StandardCharsets.UTF_8).length) + "\r\n" + json + "\r\n0\r\n\r\n";
        assertEquals("valid-name", ContainerNames.parseResponse(new java.io.ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8))).get(id));
        assertTrue(ContainerNames.parseNames(IntegrationSupport.JSON.readTree("[{\"Id\":\"" + id
                + "\",\"Names\":[\"/unsafe name\"]}]")).isEmpty());
    }

    @Test
    void identifiesScriptAndContainerWithoutExposingArguments(@TempDir Path proc) throws Exception {
        Path process = Files.createDirectory(proc.resolve("123"));
        String stat = "123 (deno) S " + "0 ".repeat(18) + "9876 0";
        Files.writeString(process.resolve("stat"), stat);
        Files.write(process.resolve("cmdline"), "deno\0run\0/app/server.ts\0--token=secret\0".getBytes(StandardCharsets.UTF_8));
        Files.writeString(process.resolve("cgroup"), "8:cpu:/docker/0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef\n");
        String hint = ProcessDiskIo.applicationHint(proc, "123", "9876", "deno");
        assertEquals(" · server.ts [container 0123456789ab]", hint);
        assertFalse(hint.contains("secret"));
        assertEquals("", ProcessDiskIo.applicationHint(proc, "123", "other-start", "deno"));
    }

    @Test
    void ignoresUntrustedCommandArguments() {
        assertEquals("server.ts", ProcessDiskIo.scriptName("deno", "deno\0run\0server.ts\0".getBytes(StandardCharsets.UTF_8)));
        assertEquals("", ProcessDiskIo.scriptName("deno", "deno\0--token=secret.js\0".getBytes(StandardCharsets.UTF_8)));
        assertEquals("", ProcessDiskIo.scriptName("deno", "deno\0run\0https://host/app.ts?token=secret\0".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void reportsProcessRatesAndIgnoresReusedPids() {
        var before = new ProcessDiskIo.Snapshot(java.util.Map.of(
                "10", new ProcessDiskIo.Counters("database", "1", 100, 200),
                "11", new ProcessDiskIo.Counters("old", "2", 0, 0)), 1);
        var after = new ProcessDiskIo.Snapshot(java.util.Map.of(
                "10", new ProcessDiskIo.Counters("database", "1", 2148, 1224),
                "11", new ProcessDiskIo.Counters("new", "3", 5000, 5000)), 0);
        String output = String.join("\n", ProcessDiskIo.format(before, after, 2));
        assertTrue(output.contains("database (PID 10): read 1.0 KiB/s; write 512.0 B/s"));
        assertFalse(output.contains("PID 11"));
        assertTrue(output.contains("inaccessible"));
    }

    @Test
    void filmMatchingRequiresExactTitleTypeAndOptionalYear() throws Exception {
        var choices = (com.fasterxml.jackson.databind.node.ArrayNode) IntegrationSupport.JSON.readTree("""
                [{"title":"Arrival","type":"movie","date":"2016-11-11"},
                 {"title":"Arrival","type":"movie","date":"1996-05-31"},
                 {"title":"Arrival","type":"tv","date":"2016-01-01"},
                 {"title":"Arrival Again","type":"movie","date":"2016-01-01"}]
                """);
        assertEquals(2, Seerr.matchingFilms(choices, "arrival", null).size());
        assertEquals(1, Seerr.matchingFilms(choices, "Ａｒｒｉｖａｌ", IntegrationSupport.JSON.valueToTree(2016)).size());
        assertTrue(Seerr.matchingFilms(choices, "Arrival", IntegrationSupport.JSON.valueToTree(2000)).isEmpty());
    }

    @Test
    void showMatchingRequiresExactTitleTypeAndOptionalYear() throws Exception {
        var choices = (com.fasterxml.jackson.databind.node.ArrayNode) IntegrationSupport.JSON.readTree("""
                [{"title":"Example","type":"tv","date":"2022-01-01"},
                 {"title":"Example","type":"tv","date":"2024-01-01"},
                 {"title":"Example","type":"movie","date":"2022-01-01"},
                 {"title":"Example 2","type":"tv","date":""}]
                """);
        assertEquals(2, Seerr.matchingShows(choices, "example", null).size());
        assertEquals(1, Seerr.matchingShows(choices, "Example", IntegrationSupport.JSON.valueToTree(2022)).size());
        assertEquals(1, Seerr.matchingShows(choices, "Example 2", null).size());
        assertTrue(Seerr.matchingShows(choices, "Example 2", IntegrationSupport.JSON.valueToTree(2022)).isEmpty());
    }

    @Test
    void songMatchingRequiresExactTitleAndArtist() throws Exception {
        var songs = (com.fasterxml.jackson.databind.node.ArrayNode) IntegrationSupport.JSON.readTree("""
                [{"name":"Song","artists":["Artist"]},
                 {"name":"Song","artists":["Another Artist"]},
                 {"name":"Song Remix","artists":["Artist"]}]
                """);
        assertEquals(1, Music.matchingSongs(songs, "song", "artist").size());
        assertTrue(Music.matchingSongs(songs, "song", "missing").isEmpty());
    }
}
