package io.floci.core.storage;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The Jackson 2 behaviour the storage mappers keep where Jackson 3 changed it, in the stored form: names, which
 * methods are properties, nesting depth and unknown properties. The storage format fixtures pin the same
 * settings through real records.
 */
class Jackson2MappersTest {

    /** A record with a getter whose name starts with two capitals, and a {@code void} method named like a getter. */
    public static class Tagged {
        private String eTag = "\"abc\"";

        public String getETag() { return eTag; }
        public void setETag(String eTag) { this.eTag = eTag; }

        public void getNothing() {
            // Not a property: a void method is never one in Jackson 2.
        }
    }

    public static class Plain {
        private String name;

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
    }

    @Test
    void namesAndPropertiesAreJackson2s() throws Exception {
        assertEquals("{\"etag\":\"\\\"abc\\\"\"}", StorageJson.mapper().writeValueAsString(new Tagged()));
        assertEquals("\"abc\"", StorageJson.mapper().readValue("{\"etag\":\"\\\"abc\\\"\"}", Tagged.class).getETag());
    }

    @Test
    void anUnknownPropertyFailsTheRead() {
        assertThrows(UnrecognizedPropertyException.class,
                () -> StorageJson.mapper().readValue("{\"name\":\"a\",\"other\":1}", Plain.class));
    }

    /** Jackson 2 read and wrote 1000 levels; Jackson 3's default stops at 500. */
    @Test
    void recordsNestedBeyondJackson3sLimitAreReadAndWritten() throws Exception {
        List<Object> nested = new ArrayList<>();
        List<Object> innermost = nested;
        for (int depth = 1; depth < 900; depth++) {
            List<Object> next = new ArrayList<>();
            innermost.add(next);
            innermost = next;
        }
        for (ObjectMapper mapper : List.of(StorageJson.mapper(), StorageJson.cborMapper())) {
            byte[] written = mapper.writeValueAsBytes(nested);
            assertEquals(nested, mapper.readValue(written, List.class));
        }
    }
}
