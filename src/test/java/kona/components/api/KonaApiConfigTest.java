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

package kona.components.api;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigFactory;
import kona.exceptions.KonaException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public final class KonaApiConfigTest {

    private static final String HASH = "$2a$04$fofXo4GsYuL3wwSPCC71zeagX7qfBXTT.E/RG95Wyu70WjFdYWQ1W";

    @Test
    public void readsEachAllowedHostAsAHostHeaderNamesItTest() {
        final List<String> configured = ImmutableList.of("LocalHost", "127.0.0.1", "[::1]", "::1", "FooBar.example");
        assertEquals(ImmutableSet.of("localhost", "127.0.0.1", "::1", "foobar.example"),
                KonaApiConfig.toAllowedHosts(configured));
    }

    @Test
    public void refusesAnEntryThatIsNotAHostTest() {
        assertThrows(KonaException.class, () -> KonaApiConfig.toAllowedHosts(ImmutableList.of("")));
        assertThrows(KonaException.class, () -> KonaApiConfig.toAllowedHosts(ImmutableList.of("[::1")));
    }

    @Test
    public void readsEachUsersPasswordHashTest() {
        final Map<String, String> users = KonaApiConfig.toUsers(users(
                "{ username = foobar, password = \"" + HASH + "\" }"));
        assertEquals(ImmutableMap.of("foobar", HASH), users);
    }

    @Test
    public void refusesAUserHttpBasicCannotCarryOrAPasswordThatIsNotAHashTest() {
        final String foobar = "{ username = foobar, password = \"" + HASH + "\" }";
        for (final String user : new String[] {
                "{ username = \"\", password = \"" + HASH + "\" }",
                "{ username = \"foo:bar\", password = \"" + HASH + "\" }",
                "{ username = foobar, password = foobar-test-password }",
                // Other tools' bcrypt, which jbcrypt can't check.
                "{ username = foobar, password = \"" + HASH.replace("$2a$", "$2b$") + "\" }",
                "{ username = foobar, password = \"" + HASH.replace("$2a$", "$2y$") + "\" }",
                foobar + ", { username = barfoo, password = \"" + HASH.replace("$04$", "$12$") + "\" }",
                foobar + ", " + foobar}) {
            assertThrows(KonaException.class, () -> KonaApiConfig.toUsers(users(user)), user);
        }
    }

    private static List<? extends Config> users(
            final String users) {
        final Config config = ConfigFactory.parseString("users = [" + users + "]");
        return config.getConfigList("users");
    }

}
