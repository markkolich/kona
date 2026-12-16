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

import curacao.annotations.Injectable;
import curacao.context.CuracaoContext;
import curacao.core.servlet.HttpRequest;
import curacao.core.servlet.HttpResponse;
import curacao.mappers.request.filters.CuracaoRequestFilter;
import kona.components.api.ApiAuthenticator;
import kona.exceptions.api.ApiUnauthorizedException;

import java.util.Optional;

import static com.google.common.net.HttpHeaders.AUTHORIZATION;
import static com.google.common.net.HttpHeaders.WWW_AUTHENTICATE;

/**
 * Lets a request through only from a user, by HTTP Basic authentication: its
 * {@code Authorization} header holds the username and password of one of
 * {@code kona.api.users}. Anyone else gets a 401 that asks for them ({@code WWW-Authenticate}),
 * which is what makes a browser prompt. On a route, after {@link AllowedHostFilter}:
 * {@code filters = {AllowedHostFilter.class, ApiAuthenticationFilter.class}}.
 *
 * <p>Every page and API route lists it. They share a realm, so a browser that was let in to a page
 * sends the same username and password with the page's API requests without asking again. It runs
 * before Curacao maps the route's arguments, so nothing of a request is read for someone who isn't
 * logged in. The user it let in is left on the request's context, under {@link #USER_PROPERTY}.
 */
public final class ApiAuthenticationFilter implements CuracaoRequestFilter {

    /**
     * The {@link CuracaoContext} property the user is left under.
     */
    public static final String USER_PROPERTY = ApiAuthenticationFilter.class.getName() + ".user";

    /**
     * What a browser shows its username and password prompt for, and keeps them under. The
     * charset has it send names and passwords outside ASCII the way they are read here.
     */
    private static final String CHALLENGE = "Basic realm=\"Kona\", charset=\"UTF-8\"";

    private final ApiAuthenticator apiAuthenticator_;

    @Injectable
    public ApiAuthenticationFilter(
            final ApiAuthenticator apiAuthenticator) {
        apiAuthenticator_ = apiAuthenticator;
    }

    @Override
    public void filter(
            final CuracaoContext context) {
        final HttpRequest request = context.getRequest();
        final Optional<String> user = apiAuthenticator_.authenticate(request.getHeader(AUTHORIZATION));
        if (user.isEmpty()) {
            final HttpResponse response = context.getResponse();
            response.addHeader(WWW_AUTHENTICATE, CHALLENGE);
            throw new ApiUnauthorizedException("Unauthorized");
        }

        context.setProperty(USER_PROPERTY, user.get());
    }

}
