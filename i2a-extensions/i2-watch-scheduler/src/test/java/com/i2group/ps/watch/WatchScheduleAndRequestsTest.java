package com.i2group.ps.watch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class WatchScheduleAndRequestsTest {
    private static final ZoneId LONDON = ZoneId.of("Europe/London");
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void dailyRunIsLaterTodayOrTomorrowInTheUsersZone() {
        final LocalTime eight = LocalTime.of(8, 0);
        // 07:00 UTC in December is 07:00 in London, so 08:00 is later today.
        assertEquals(Instant.parse("2026-12-07T08:00:00Z"),
                WatchSchedule.nextDailyRun(eight, LONDON, Instant.parse("2026-12-07T07:00:00Z")));
        // Exactly at 08:00 the next run is tomorrow.
        assertEquals(Instant.parse("2026-12-08T08:00:00Z"),
                WatchSchedule.nextDailyRun(eight, LONDON, Instant.parse("2026-12-07T08:00:00Z")));
        // In summer London is UTC+1.
        assertEquals(Instant.parse("2026-07-01T07:00:00Z"),
                WatchSchedule.nextDailyRun(eight, LONDON, Instant.parse("2026-06-30T12:00:00Z")));
    }

    @Test
    void dailyRunInDstGapMovesToTheNextValidTime() {
        // London clocks go from 01:00 to 02:00 on 29 March 2026, so 01:30 does not exist that day.
        assertEquals(Instant.parse("2026-03-29T01:30:00Z"), WatchSchedule.nextDailyRun(LocalTime.of(1, 30),
                LONDON, Instant.parse("2026-03-28T12:00:00Z")));
    }

    private Watch parse(final String json) throws Exception {
        final JsonNode body = mapper.readTree(json);
        return WatchRequests.parseNewWatch(body, settings(), mapper, "Jenny",
                new WatchRepository.UserInfo("user-1", "Jenny"), Instant.parse("2026-12-07T12:00:00Z"));
    }

    private WatchSettings settings() {
        final Properties properties = new Properties();
        properties.setProperty("connector.ibase.baseUrl", "http://localhost:3000");
        properties.setProperty("minIntervalMinutes", "5");
        return new WatchSettings(properties);
    }

    @Test
    void parsesIntervalWatch() throws Exception {
        final Watch watch = parse("""
                {"name":" People ","connectorId":"ibase","serviceId":"0","payload":{"conditions":[]},
                 "scheduleType":"INTERVAL","scheduleMinutes":15,"stopRule":"UNTIL_CHANGE",
                 "countNew":true,"countChanged":false,"countRemoved":true,"stopAfterDays":30}""");
        assertEquals("People", watch.name());
        assertEquals("user-1", watch.ownerUserId());
        assertEquals("{\"conditions\":[]}", watch.queryPayload());
        assertEquals(watch.queryPayload(), watch.gatewayPayload());
        assertEquals(Instant.parse("2026-12-07T12:15:00Z"), watch.nextRunAt());
        assertEquals(Instant.parse("2027-01-06T12:00:00Z"), watch.expiresAt());
        assertEquals(Watch.StopRule.UNTIL_CHANGE, watch.stopRule());
    }

    @Test
    void parsesDailyWatch() throws Exception {
        final Watch watch = parse("""
                {"name":"Daily","connectorId":"ibase","serviceId":"0","payload":{},
                 "scheduleType":"DAILY","summaryTime":"08:00","timeZone":"Europe/London"}""");
        assertEquals(Instant.parse("2026-12-08T08:00:00Z"), watch.nextRunAt());
        assertEquals(Watch.StopRule.CONTINUOUS, watch.stopRule());
    }

    @Test
    void rejectsInvalidRequests() {
        final String base = "\"name\":\"n\",\"serviceId\":\"0\",\"payload\":{}";
        assertThrows(IllegalArgumentException.class, () -> parse("{" + base
                + ",\"connectorId\":\"other\",\"scheduleMinutes\":15}"));
        assertThrows(IllegalArgumentException.class, () -> parse("{" + base
                + ",\"connectorId\":\"ibase\",\"scheduleMinutes\":2}"));
        assertThrows(IllegalArgumentException.class, () -> parse("{" + base
                + ",\"connectorId\":\"ibase\",\"scheduleMinutes\":15,\"countNew\":false,\"countChanged\":false}"));
        assertThrows(IllegalArgumentException.class, () -> parse("{" + base
                + ",\"connectorId\":\"ibase\",\"scheduleType\":\"DAILY\",\"summaryTime\":\"8am\","
                + "\"timeZone\":\"Europe/London\"}"));
        assertThrows(IllegalArgumentException.class, () -> parse("{" + base
                + ",\"connectorId\":\"ibase\",\"scheduleType\":\"DAILY\",\"summaryTime\":\"08:00\"}"));
    }

    @Test
    void parsesEditableSettingsAndPreservesTheSavedQueryAndEndDate() throws Exception {
        final Watch original = parse("""
                {"name":"People","connectorId":"ibase","serviceId":"0","payload":{"conditions":[]},
                 "scheduleType":"INTERVAL","scheduleMinutes":15,"stopRule":"UNTIL_CHANGE",
                 "countNew":true,"countChanged":false,"countRemoved":true,"stopAfterDays":30}""");
        final Instant now = Instant.parse("2026-12-08T12:00:00Z");
        final Watch updated = WatchRequests.parseWatchUpdate(mapper.readTree("""
                {"name":"People revised","scheduleType":"INTERVAL","scheduleMinutes":30,
                 "stopRule":"CONTINUOUS","countNew":false,"countChanged":true,"countRemoved":false}"""),
                original, settings(), now);

        assertEquals("People revised", updated.name());
        assertEquals(30, updated.scheduleMinutes());
        assertEquals(Watch.StopRule.CONTINUOUS, updated.stopRule());
        assertFalse(updated.countNew());
        assertTrue(updated.countChanged());
        assertFalse(updated.countRemoved());
        assertEquals(original.queryPayload(), updated.queryPayload());
        assertEquals(original.gatewayPayload(), updated.gatewayPayload());
        assertEquals(original.expiresAt(), updated.expiresAt());
    }

    @Test
    void editsDailyScheduleAndCanChangeOrClearTheEndDate() throws Exception {
        final Watch original = parse("""
                {"name":"People","connectorId":"ibase","serviceId":"0","payload":{"conditions":[]},
                 "scheduleType":"INTERVAL","scheduleMinutes":15,"stopRule":"UNTIL_CHANGE",
                 "countNew":true,"stopAfterDays":30}""");
        final Watch daily = WatchRequests.parseWatchUpdate(mapper.readTree("""
                {"scheduleType":"DAILY","summaryTime":"09:30","timeZone":"Europe/London",
                 "expiresAt":"2026-12-20T12:00:00Z"}"""), original, settings(),
                Instant.parse("2026-12-08T12:00:00Z"));
        assertEquals(Watch.ScheduleType.DAILY, daily.scheduleType());
        assertEquals(24 * 60, daily.scheduleMinutes());
        assertEquals("09:30", daily.summaryTime());
        assertEquals(Watch.StopRule.CONTINUOUS, daily.stopRule());
        assertEquals(Instant.parse("2026-12-20T12:00:00Z"), daily.expiresAt());

        final Watch withoutEndDate = WatchRequests.parseWatchUpdate(mapper.readTree("{\"expiresAt\":null}"),
                daily, settings(), Instant.parse("2026-12-08T12:00:00Z"));
        assertNull(withoutEndDate.expiresAt());
        assertEquals(original.queryPayload(), withoutEndDate.queryPayload());
    }

    @Test
    void switchingACompletedOneTimeWatchToContinuousAfterAnAlertReactivatesIt() throws Exception {
        final Watch active = parse("""
                {"name":"People","connectorId":"ibase","serviceId":"0","payload":{"conditions":[]},
                 "scheduleType":"INTERVAL","scheduleMinutes":15,"stopRule":"UNTIL_CHANGE",
                 "countNew":true,"stopAfterDays":30}""");
        final Watch completed = WatchRequests.withStatusAndNextRun(active, Watch.Status.COMPLETE, null);
        final Watch updated = WatchRequests.parseWatchUpdate(mapper.readTree("""
                {"stopRule":"CONTINUOUS"}"""), completed, settings(), Instant.parse("2026-12-08T12:00:00Z"));
        final WatchRun alertRun = new WatchRun(Instant.parse("2026-12-08T11:00:00Z"),
                Instant.parse("2026-12-08T11:01:00Z"), WatchRun.Outcome.CHANGES_ALERTED, 1, 1, 0, 0, null);
        final WatchRun expiryRun = WatchRun.expired(Instant.parse("2026-12-08T11:00:00Z"));

        assertTrue(WatchRequests.shouldReactivateAfterEdit(completed, updated, alertRun,
                Instant.parse("2026-12-08T12:00:00Z")));
        assertFalse(WatchRequests.shouldReactivateAfterEdit(completed, updated, expiryRun,
                Instant.parse("2026-12-08T12:00:00Z")));
        assertFalse(WatchRequests.shouldReactivateAfterEdit(completed, completed, alertRun,
                Instant.parse("2026-12-08T12:00:00Z")));
    }

    @Test
    void rejectsInvalidWatchEdits() throws Exception {
        final Watch original = parse("""
                {"name":"People","connectorId":"ibase","serviceId":"0","payload":{"conditions":[]},
                 "scheduleType":"INTERVAL","scheduleMinutes":15,"stopRule":"UNTIL_CHANGE",
                 "countNew":true}""");
        assertThrows(IllegalArgumentException.class, () -> WatchRequests.parseWatchUpdate(
                mapper.readTree("{\"scheduleMinutes\":2}"), original, settings(),
                Instant.parse("2026-12-08T12:00:00Z")));
        assertThrows(IllegalArgumentException.class, () -> WatchRequests.parseWatchUpdate(
                mapper.readTree("{\"countNew\":false,\"countChanged\":false,\"countRemoved\":false}"),
                original, settings(), Instant.parse("2026-12-08T12:00:00Z")));
        assertThrows(IllegalArgumentException.class, () -> WatchRequests.parseWatchUpdate(
                mapper.readTree("{\"expiresAt\":\"2026-12-08T11:59:59Z\"}"), original, settings(),
                Instant.parse("2026-12-08T12:00:00Z")));
    }
}
