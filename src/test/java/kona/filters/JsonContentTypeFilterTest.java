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

import com.google.common.net.HttpHeaders;
import curacao.context.CuracaoContext;
import curacao.core.servlet.HttpRequest;
import kona.exceptions.api.ApiUnsupportedMediaTypeException;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import javax.annotation.Nullable;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

public final class JsonContentTypeFilterTest {

    private static final JsonContentTypeFilter FILTER = new JsonContentTypeFilter();

    @Test
    public void letsJsonThroughTest() {
        for (final String contentType : new String[] {"application/json", "application/json; charset=utf-8",
                "Application/JSON"}) {
            assertDoesNotThrow(() -> FILTER.filter(context(contentType)), contentType);
        }
    }

    /**
     * What a form or a simple cross-site request can send, and anything that isn't a media type.
     */
    @Test
    public void refusesAnythingElseTest() {
        for (final String contentType : new String[] {"text/plain", "application/x-www-form-urlencoded",
                "multipart/form-data; boundary=foobar", "not a media type", ""}) {
            assertThrows(ApiUnsupportedMediaTypeException.class, () -> FILTER.filter(context(contentType)),
                    contentType);
        }

        assertThrows(ApiUnsupportedMediaTypeException.class, () -> FILTER.filter(context(null)));
    }

    private static CuracaoContext context(
            @Nullable final String contentType) {
        final HttpRequest request = Mockito.mock(HttpRequest.class);
        Mockito.when(request.getHeader(HttpHeaders.CONTENT_TYPE)).thenReturn(contentType);
        final CuracaoContext context = Mockito.mock(CuracaoContext.class);
        Mockito.when(context.getRequest()).thenReturn(request);

        return context;
    }

}
