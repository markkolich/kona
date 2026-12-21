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

package kona;

import com.google.common.net.HttpHeaders;
import org.junit.jupiter.api.Test;

import javax.annotation.Nullable;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every page and API route asks for a username and password (HTTP Basic), and answers only one of
 * {@code kona.api.users}.
 */
public final class LoginEndToEndTest extends AbstractEndToEndTest {

    public LoginEndToEndTest() {
        super("kona-test.conf");
    }

    @Test
    public void asksAnyoneNotLoggedInForAUsernameAndPasswordTest() throws Exception {
        for (final String path : new String[] {"/api/v1/status", "/api/v1/queries", "/api/v1/cache", "/"}) {
            for (final String authorization : new String[] {null, basic("foobar", "wrong"),
                    basic("nobody", "foobar-test-password")}) {
                final HttpResponse<String> response = send(path, authorization);
                assertEquals(401, response.statusCode(), path);
                final Optional<String> challenge = response.headers().firstValue(HttpHeaders.WWW_AUTHENTICATE);
                assertEquals(Optional.of("Basic realm=\"Kona\", charset=\"UTF-8\""), challenge, path);
                assertEquals("{\"error\":\"Unauthorized\"}", response.body(), path);
            }
        }
    }

    @Test
    public void letsAUserInTest() throws Exception {
        for (final String path : new String[] {"/api/v1/status", "/api/v1/queries", "/api/v1/cache", "/"}) {
            final HttpResponse<String> response = send(path, AUTHORIZATION);
            assertEquals(200, response.statusCode(), path);
            assertTrue(response.headers().firstValue(HttpHeaders.WWW_AUTHENTICATE).isEmpty(), path);
        }
    }

    /**
     * The cache refresh reads no body and checks no Content-Type for someone not logged in.
     */
    @Test
    public void asksForALoginBeforeReadingTheCacheRefreshTest() throws Exception {
        final String root = apiBaseUri_.substring(0, apiBaseUri_.length() - "/api/v1".length());
        final HttpRequest request = HttpRequest.newBuilder(URI.create(root + "/api/v1/cache/refresh"))
                .header(HttpHeaders.CONTENT_TYPE, "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString("not json"))
                .build();
        final HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(401, response.statusCode());
    }

    private HttpResponse<String> send(
            final String path,
            @Nullable final String authorization) throws Exception {
        final String root = apiBaseUri_.substring(0, apiBaseUri_.length() - "/api/v1".length());
        final HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(root + path));
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }

        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

}
