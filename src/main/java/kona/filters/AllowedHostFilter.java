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

import com.google.common.net.HostAndPort;
import com.google.common.net.HttpHeaders;
import curacao.annotations.Injectable;
import curacao.context.CuracaoContext;
import curacao.core.servlet.HttpRequest;
import curacao.mappers.request.filters.CuracaoRequestFilter;
import kona.components.api.ApiConfig;
import kona.exceptions.api.ApiForbiddenException;

import javax.annotation.Nullable;
import java.util.Locale;
import java.util.Set;

/**
 * Lets a request through only if it's addressed to one of {@code kona.api.allowed-hosts}: a
 * 403 otherwise. A web page can point a name of its own at Kona's address (DNS rebinding) and
 * then read or drive the API as if it were its own site, but its requests still name that page's
 * host. On a route: {@code filters = AllowedHostFilter.class}.
 */
public final class AllowedHostFilter implements CuracaoRequestFilter {

    private final Set<String> allowedHosts_;

    @Injectable
    public AllowedHostFilter(
            final ApiConfig apiConfig) {
        allowedHosts_ = apiConfig.getAllowedHosts();
    }

    @Override
    public void filter(
            final CuracaoContext context) {
        final HttpRequest request = context.getRequest();
        if (!isAllowed(request.getHeader(HttpHeaders.HOST))) {
            // Says nothing of which hosts are allowed or where that's set.
            throw new ApiForbiddenException("Invalid Host");
        }
    }

    private boolean isAllowed(
            @Nullable final String hostHeader) {
        if (hostHeader == null) {
            return false;
        }

        try {
            final HostAndPort hostAndPort = HostAndPort.fromString(hostHeader);
            final String host = hostAndPort.getHost();
            return allowedHosts_.contains(host.toLowerCase(Locale.ROOT));
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }

}
