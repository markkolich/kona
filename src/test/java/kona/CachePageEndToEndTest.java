/*
 * Copyright (c) 2026 Mark S. Kolich
 * https://mark.koli.ch
 *
 * Permission is hereby granted, free of charge, to any person
 * obtaining a copy of this software and associated documentation
 * files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use,
 * copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following
 * conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
 * OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 * HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
 * OTHER DEALINGS IN THE SOFTWARE.
 */

package kona;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Maps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The cache page: every answer the cache holds, what it is, and when it was added and expires,
 * filtered by name or answer and by kind.
 */
public final class CachePageEndToEndTest extends AbstractEndToEndTest {

    public CachePageEndToEndTest() {
        super("kona-test.conf");
    }

    /**
     * Four answers cached: one passed on, one upstream blocked (0.0.0.0), one pointing a public name
     * at a private address (rebind), and one not found.
     */
    @BeforeAll
    public void cacheFour() throws Exception {
        upstream_.setBehavior(q -> {
            if (q.name().startsWith("missing")) {
                return FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NXDOMAIN, false, ImmutableList.of(),
                        ImmutableList.of(FakeAnswers.soa(3600, 60))));
            }

            return FakeUpstream.Reply.now(FakeAnswers.answer(q, TestDns.NOERROR, false,
                    ImmutableList.of(FakeAnswers.ipv4(300, addressOf(q.name()))), ImmutableList.of()));
        });
        for (final String name : ImmutableList.of("foobar.example.com", "blocked.example.com",
                "rebind.example.com", "missing.example.com")) {
            udp(TestDns.query(40, name, TestDns.A)).release();
        }
    }

    @Test
    public void listsEveryAnswerHeldAndWhatItIsTest() throws Exception {
        final JsonNode cache = getJson("/cache");
        assertEquals(4, cache.path("held").asInt());
        assertEquals(4, cache.path("matched").asInt());
        final ImmutableList.Builder<String> tiles = ImmutableList.builder();
        cache.path("tiles").forEach(tile -> tiles.add(tile.path("label").asText()));
        assertEquals(ImmutableList.of("Answers held", "Blocked upstream", "Not found", "Expired"), tiles.build());

        // Blocked as the "blocked" choice lists them: blocked upstream and rebinding.
        final JsonNode blockedTile = cache.path("tiles").get(1);
        assertEquals("2", blockedTile.path("value").asText());
        assertEquals("including 1 rebind (a private address)", blockedTile.path("detail").asText());

        final Map<String, JsonNode> byName = byName(cache);
        final JsonNode answer = byName.get("foobar.example.com");
        assertEquals("A", answer.path("type").asText());
        assertEquals("answer", answer.path("kind").asText());
        assertEquals("NOERROR", answer.path("rcode").asText());
        assertEquals("192.0.2.7", answer.path("answers").get(0).asText());
        assertTrue(answer.path("expires").asText().startsWith("in 4m "), answer.path("expires").asText());
        assertTrue(answer.path("age").asText().endsWith(" ago"), answer.path("age").asText());
        assertFalse(answer.path("expired").asBoolean());

        final JsonNode blocked = byName.get("blocked.example.com");
        assertEquals("blocked-upstream", blocked.path("kind").asText());
        assertEquals("0.0.0.0", blocked.path("answers").get(0).asText(), "what upstream answered");

        assertEquals("rebind", byName.get("rebind.example.com").path("kind").asText());

        final JsonNode missing = byName.get("missing.example.com");
        assertEquals("negative", missing.path("kind").asText());
        assertEquals("not found", missing.path("kindLabel").asText());
        assertEquals("NXDOMAIN", missing.path("rcode").asText());
    }

    @Test
    public void filtersByNameOrAnswerAndByKindTest() throws Exception {
        assertEquals(ImmutableList.of("foobar.example.com"), names(getJson("/cache?filter=192.0.2.7")), "by answer");
        assertEquals(ImmutableList.of("missing.example.com"), names(getJson("/cache?filter=MISSING")), "by name");
        assertEquals(ImmutableSet.of("blocked.example.com", "rebind.example.com"),
                ImmutableSet.copyOf(names(getJson("/cache?show=blocked"))));
        assertEquals(ImmutableList.of("missing.example.com"), names(getJson("/cache?show=Negative")));
        assertEquals(ImmutableList.of("foobar.example.com"), names(getJson("/cache?show=answers")));
        assertEquals(ImmutableList.of(), names(getJson("/cache?show=expired")));
        final JsonNode one = getJson("/cache?limit=1");
        assertEquals(1, one.path("entries").size());
        assertEquals(4, one.path("matched").asInt(), "how many match, beyond the limit");
        assertEquals(400, get("/cache?show=foobar").statusCode());
    }

    private static Map<String, JsonNode> byName(
            final JsonNode cache) {
        final Map<String, JsonNode> byName = Maps.newHashMap();
        cache.path("entries").forEach(e -> byName.put(e.path("name").asText(), e));

        return byName;
    }

    private static List<String> names(
            final JsonNode cache) {
        final ImmutableList.Builder<String> names = ImmutableList.builder();
        cache.path("entries").forEach(e -> names.add(e.path("name").asText()));

        return names.build();
    }

    /**
     * What upstream answers {@code name} with: a block, a private address (rebind), or a public
     * address.
     */
    private static String addressOf(
            final String name) {
        if (name.startsWith("blocked")) {
            return "0.0.0.0";
        } else if (name.startsWith("rebind")) {
            return "192.168.77.200";
        }

        return "192.0.2.7";
    }

}
