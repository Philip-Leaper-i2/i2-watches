package com.i2group.ps.watch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class FingerprinterTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final Fingerprinter fingerprinter = new Fingerprinter(mapper);

    private Map<String, String> fingerprint(final String json, final Set<String> excluded) throws Exception {
        return fingerprinter.fingerprint(mapper.readTree(json), excluded);
    }

    @Test
    void hashIgnoresPropertyOrderAndSourceReference() throws Exception {
        final Map<String, String> a = fingerprint("""
                {"entities":[{"id":"P1","typeId":"PER","properties":{"a":"x","b":{"y":1,"z":2}},
                  "sourceReference":{"source":{"name":"one"}}}]}""", Set.of());
        final Map<String, String> b = fingerprint("""
                {"entities":[{"id":"P1","typeId":"PER","properties":{"b":{"z":2,"y":1},"a":"x"},
                  "sourceReference":{"source":{"name":"two"}}}]}""", Set.of());
        assertEquals(a, b);
    }

    @Test
    void hashChangesWithPropertyValueButNotExcludedProperty() throws Exception {
        final String base = "{\"entities\":[{\"id\":\"P1\",\"typeId\":\"PER\",\"properties\":{\"a\":\"%s\",\"t\":\"%s\"}}]}";
        final String original = fingerprint(base.formatted("x", "10:00"), Set.of("t")).get("P1");
        assertEquals(original, fingerprint(base.formatted("x", "11:00"), Set.of("t")).get("P1"));
        assertNotEquals(original, fingerprint(base.formatted("y", "10:00"), Set.of("t")).get("P1"));
    }

    @Test
    void linkHashIncludesEnds() throws Exception {
        final String link = "{\"links\":[{\"id\":\"L1\",\"typeId\":\"LNK\",\"fromEndId\":\"%s\",\"toEndId\":\"P2\","
                + "\"linkDirection\":\"WITH\",\"properties\":{}}]}";
        assertNotEquals(fingerprint(link.formatted("P1"), Set.of()).get("L1"),
                fingerprint(link.formatted("P3"), Set.of()).get("L1"));
    }

    @Test
    void recordWithoutIdIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> fingerprint("{\"entities\":[{\"typeId\":\"PER\",\"properties\":{}}]}", Set.of()));
    }
}
