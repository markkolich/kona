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

package kona.filters;

import com.google.common.collect.ImmutableSet;
import com.google.common.net.HttpHeaders;
import curacao.context.CuracaoContext;
import curacao.core.servlet.HttpRequest;
import kona.components.api.ApiConfig;
import kona.exceptions.api.ApiForbiddenException;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import javax.annotation.Nullable;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

public final class AllowedHostFilterTest {

    private static final AllowedHostFilter FILTER = filter();

    @Test
    public void letsAllowedHostsThroughTest() {
        for (final String host : new String[] {"localhost", "LocalHost:8080", "127.0.0.1:8080", "[::1]:8080",
                "192.0.2.1", "192.0.2.1:8080", "foobar.example"}) {
            assertDoesNotThrow(() -> FILTER.filter(context(host)), host);
        }
    }

    /**
     * A page that points its own name at Kona's address (DNS rebinding) still sends its own
     * name, so it's refused; so is any address not listed.
     */
    @Test
    public void refusesAnyOtherTest() {
        for (final String host : new String[] {"192.0.2.10", "barfoo.example:8080", "foobar", "",
                "192.0.2.1.barfoo.example", "localhost.barfoo.example", "192.0.2.1:8080:80", "[::1"}) {
            assertThrows(ApiForbiddenException.class, () -> FILTER.filter(context(host)), host);
        }

        assertThrows(ApiForbiddenException.class, () -> FILTER.filter(context(null)));
    }

    private static AllowedHostFilter filter() {
        final ApiConfig apiConfig = Mockito.mock(ApiConfig.class);
        Mockito.when(apiConfig.getAllowedHosts()).thenReturn(ImmutableSet.of("localhost", "127.0.0.1", "::1",
                "192.0.2.1", "foobar.example"));

        return new AllowedHostFilter(apiConfig);
    }

    private static CuracaoContext context(
            @Nullable final String host) {
        final HttpRequest request = Mockito.mock(HttpRequest.class);
        Mockito.when(request.getHeader(HttpHeaders.HOST)).thenReturn(host);
        final CuracaoContext context = Mockito.mock(CuracaoContext.class);
        Mockito.when(context.getRequest()).thenReturn(request);

        return context;
    }

}
