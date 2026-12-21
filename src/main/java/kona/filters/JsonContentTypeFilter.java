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

import com.google.common.net.HttpHeaders;
import com.google.common.net.MediaType;
import curacao.context.CuracaoContext;
import curacao.core.servlet.HttpRequest;
import curacao.filters.CuracaoRequestFilter;
import kona.exceptions.api.ApiUnsupportedMediaTypeException;

import javax.annotation.Nullable;

/**
 * Lets a request through only if it's sent as {@code application/json} (any charset): a 415
 * otherwise. A form on another site can't send that, nor a script without the browser first
 * asking (and Kona never agreeing), so a route that changes something can't be set off from
 * another site. On a route: {@code filters = JsonContentTypeFilter.class}, which runs after the
 * controller's own: a 401 before a 415.
 */
public final class JsonContentTypeFilter implements CuracaoRequestFilter {

    private static final MediaType JSON = MediaType.JSON_UTF_8.withoutParameters();

    @Override
    public void filter(
            final CuracaoContext context) {
        final HttpRequest request = context.getRequest();
        if (!isJson(request.getHeader(HttpHeaders.CONTENT_TYPE))) {
            throw new ApiUnsupportedMediaTypeException("Send JSON, with Content-Type: " + JSON);
        }
    }

    private static boolean isJson(
            @Nullable final String contentType) {
        if (contentType == null) {
            return false;
        }

        try {
            final MediaType mediaType = MediaType.parse(contentType);
            return JSON.equals(mediaType.withoutParameters());
        } catch (final IllegalArgumentException e) {
            // Not a media type at all.
            return false;
        }
    }

}
