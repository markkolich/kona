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

package kona.filters;

import com.google.common.collect.ImmutableListMultimap;
import com.google.common.net.HttpHeaders;
import curacao.context.CuracaoContext;
import curacao.core.servlet.HttpRequest;
import curacao.core.servlet.HttpResponse;
import kona.components.api.ApiAuthenticator;
import kona.exceptions.api.ApiUnauthorizedException;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import javax.annotation.Nullable;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public final class ApiAuthenticationFilterTest {

    private static final String GOOD = "Basic Zm9vYmFyOmZvb2Jhci1wYXNzd29yZA==";

    private static final String CHALLENGE = "Basic realm=\"Kona\", charset=\"UTF-8\"";

    @Test
    public void leavesTheUserItLetInOnTheContextTest() {
        final HttpResponse response = Mockito.mock(HttpResponse.class);
        final CuracaoContext context = context(GOOD, response);

        filter().filter(context);

        Mockito.verify(context).setProperty(ApiAuthenticationFilter.USER_PROPERTY, "foobar");
        Mockito.verifyNoInteractions(response);
    }

    /**
     * Anyone else gets a 401 and the challenge that makes a browser ask for a username and
     * password, both on the exception (the filter writes nothing to the response), and nothing is
     * left on the context.
     */
    @Test
    public void asksAnyoneElseToLogInTest() {
        for (final String authorization : new String[] {null, "", "Basic d3Jvbmc6d3Jvbmc=", "Bearer foobar"}) {
            final HttpResponse response = Mockito.mock(HttpResponse.class);
            final CuracaoContext context = context(authorization, response);

            final ApiUnauthorizedException e =
                    assertThrows(ApiUnauthorizedException.class, () -> filter().filter(context), authorization);

            assertEquals(ImmutableListMultimap.of(HttpHeaders.WWW_AUTHENTICATE, CHALLENGE), e.getHeaders(),
                    authorization);
            Mockito.verifyNoInteractions(response);
            Mockito.verify(context, Mockito.never()).setProperty(Mockito.anyString(), Mockito.any());
        }
    }

    private static ApiAuthenticationFilter filter() {
        final ApiAuthenticator authenticator = Mockito.mock(ApiAuthenticator.class);
        Mockito.when(authenticator.authenticate(Mockito.any())).thenReturn(Optional.empty());
        Mockito.when(authenticator.authenticate(GOOD)).thenReturn(Optional.of("foobar"));

        return new ApiAuthenticationFilter(authenticator);
    }

    private static CuracaoContext context(
            @Nullable final String authorization,
            final HttpResponse response) {
        final HttpRequest request = Mockito.mock(HttpRequest.class);
        Mockito.when(request.getHeader(HttpHeaders.AUTHORIZATION)).thenReturn(authorization);
        final CuracaoContext context = Mockito.mock(CuracaoContext.class);
        Mockito.when(context.getRequest()).thenReturn(request);
        Mockito.when(context.getResponse()).thenReturn(response);

        return context;
    }

}
