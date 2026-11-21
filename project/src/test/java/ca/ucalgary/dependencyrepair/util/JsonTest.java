package ca.ucalgary.dependencyrepair.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

class JsonTest {

    @Test
    void roundTripKeepsStructureAndEscapes() {
        Map<String, Object> m = Json.map("a", 1, "b", "x\"y\n\\z", "c", List.of(1, 2.5, true, "s"), "d", Json.map("e", null));
        Map<String, Object> back = Json.parseObject(Json.write(m));
        assertEquals(1L, back.get("a"));
        assertEquals("x\"y\n\\z", back.get("b"));
        assertEquals(List.of(1L, 2.5, true, "s"), back.get("c"));
        assertNull(Json.obj(back, "d").get("e"));
        assertEquals(back, Json.parseObject(Json.pretty(back)));
    }

    @Test
    void unicodeEscapesAreDecoded() {
        assertEquals("é", Json.parseObject("{\"k\":\"\\u00e9\"}").get("k"));
    }

    @Test
    void malformedInputIsRejected() {
        for (String bad : new String[]{"{", "{\"a\":}", "[1,2", "{\"a\" 1}", "nope", "{\"a\":1} x"}) {
            try {
                Json.parse(bad);
                throw new AssertionError("expected failure for " + bad);
            } catch (Json.JsonException expected) {
                assertNotNull(expected.getMessage());
            }
        }
    }

    @Test
    void extractsObjectFromFencedLlmOutput() {
        String text = "Sure! Here you go:\n```json\n{\"verdict\":\"safe\",\"note\":\"a } brace in text\",\"confidence\":0.5}\n```\nbye";
        String obj = Json.extractFirstObject(text);
        assertNotNull(obj);
        assertEquals("safe", Json.str(Json.parseObject(obj), "verdict"));
        assertNull(Json.extractFirstObject("no json here"));
    }

    @Test
    void typedAccessorsUseDefaults() {
        Map<String, Object> m = Json.parseObject("{\"n\":3,\"s\":\"7.5\",\"b\":\"true\"}");
        assertEquals(3, Json.integer(m, "n", 0));
        assertEquals(9, Json.integer(m, "missing", 9));
        assertEquals(7.5, Json.dbl(m, "s", 0));
        assertTrue(Json.bool(m, "b", false));
        assertTrue(Json.strList(m, "none").isEmpty());
    }
}
