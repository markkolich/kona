/*
 * Copyright (c) 2027 Mark S. Kolich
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

import com.google.common.collect.ImmutableMap;
import com.kolich.security.hash.PasswordHasher;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

public final class ApiAuthenticatorTest {

    private static final PasswordHasher HASHER = new PasswordHasher.Builder()
            .setRounds(PasswordHasher.MIN_ROUNDS)
            .build();

    private static final ApiAuthenticator AUTHENTICATOR = authenticator(ImmutableMap.of(
            "foobar", HASHER.hash("foobar-password"),
            "barfoo", HASHER.hash("pass:with:colons")));

    @Test
    public void letsAUserInWithTheirPasswordTest() {
        assertEquals(Optional.of("foobar"), AUTHENTICATOR.authenticate(basic("foobar", "foobar-password")));
        // Again, from what was remembered.
        assertEquals(Optional.of("foobar"), AUTHENTICATOR.authenticate(basic("foobar", "foobar-password")));
        assertEquals(Optional.of("barfoo"), AUTHENTICATOR.authenticate(basic("barfoo", "pass:with:colons")));
        // The scheme's name isn't case sensitive.
        final String lowerCase = "basic " + encode("foobar:foobar-password");
        assertEquals(Optional.of("foobar"), AUTHENTICATOR.authenticate(lowerCase));
    }

    @Test
    public void refusesAnyoneElseTest() {
        assertEquals(Optional.empty(), AUTHENTICATOR.authenticate(basic("foobar", "wrong")));
        // Remembering a login doesn't let a wrong password in after it.
        assertEquals(Optional.of("foobar"), AUTHENTICATOR.authenticate(basic("foobar", "foobar-password")));
        assertEquals(Optional.empty(), AUTHENTICATOR.authenticate(basic("foobar", "wrong")));
        assertEquals(Optional.empty(), AUTHENTICATOR.authenticate(basic("FooBar", "foobar-password")));
        assertEquals(Optional.empty(), AUTHENTICATOR.authenticate(basic("nobody", "foobar-password")));
        assertEquals(Optional.empty(), AUTHENTICATOR.authenticate(basic("barfoo", "pass")));
    }

    @Test
    public void refusesWhatIsNotABasicLoginTest() {
        for (final String authorization : new String[] {null, "", "Basic", "Basic ", "Basic !!!",
                "Basic " + encode("no colon"), "Bearer " + encode("foobar:foobar-password"),
                encode("foobar:foobar-password")}) {
            assertEquals(Optional.empty(), AUTHENTICATOR.authenticate(authorization), authorization);
        }
    }

    @Test
    public void refusesEveryoneWithNoUsersTest() {
        final ApiAuthenticator none = authenticator(ImmutableMap.of());
        assertEquals(Optional.empty(), none.authenticate(basic("foobar", "foobar-password")));
    }

    private static ApiAuthenticator authenticator(
            final Map<String, String> users) {
        final ApiConfig apiConfig = Mockito.mock(ApiConfig.class);
        Mockito.when(apiConfig.getUsers()).thenReturn(users);

        return new ApiAuthenticator(apiConfig);
    }

    private static String basic(
            final String username,
            final String password) {
        return "Basic " + encode(username + ":" + password);
    }

    private static String encode(
            final String credentials) {
        final byte[] bytes = credentials.getBytes(StandardCharsets.UTF_8);
        return Base64.getEncoder().encodeToString(bytes);
    }

}
