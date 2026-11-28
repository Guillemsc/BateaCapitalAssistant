package com.bateacapitalassistant.integrations;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MonitoringTest {
    @Test
    void distinguishesBackupFailureUnknownAndStaleData() throws Exception {
        Instant now = Instant.parse("2026-11-27T12:00:00Z");
        var failure = Backups.parse(IntegrationSupport.JSON.readTree("""
                {"collected_at":"2026-11-27T11:55:00Z","tasks":[
                 {"task_id":1,"name":"NAS","last_bkp_result":"failed"},
                 {"task_id":2,"name":"Other","last_bkp_result":42}]}
                """), now);
        assertEquals(2, failure.problems().size());
        assertTrue(failure.text().contains("unrecognized"));
        var stale = Backups.parse(IntegrationSupport.JSON.readTree("""
                {"collected_at":"2026-11-26T11:55:00Z","tasks":[{"name":"NAS","last_bkp_result":"success"}]}
                """), now);
        assertTrue(stale.problems().containsKey("monitoring"));
        assertFalse(stale.text().contains("last result successful"));
    }

    @Test
    void servicesDifferentiateStoppedUnhealthyAndUnknown() throws Exception {
        var data = IntegrationSupport.JSON.readTree("""
                [{"Names":["/radarr"],"State":"running","Status":"Up 1 hour"},
                 {"Names":["/sonarr"],"State":"exited","Status":"Exited (1)"},
                 {"Names":["/seerr"],"State":"running","Status":"Up 1 hour (unhealthy)"}]
                """);
        String report = Services.formatStatus(data);
        assertTrue(report.contains("2 stopped, unhealthy, or unavailable; 1 running"));
        assertTrue(report.contains("sonarr — exited"));
        assertTrue(Services.formatStatus(null).contains("unknown"));
    }
}
