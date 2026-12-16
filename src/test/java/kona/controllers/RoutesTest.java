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

package kona.controllers;

import com.google.common.collect.ImmutableList;
import com.google.common.reflect.ClassPath;
import curacao.annotations.Controller;
import curacao.annotations.Route;
import kona.filters.AllowedHostFilter;
import kona.filters.ApiAuthenticationFilter;
import kona.filters.JsonContentTypeFilter;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

public final class RoutesTest {

    private static final int ROUTES = 13;

    /**
     * Every page and API route answers only an allowed host, then only a user who logged in (and
     * the cache refresh, only JSON after that):
     * {@code @Controller} has no filters of its own, so a route that forgot them would be open to
     * anyone.
     */
    @Test
    public void everyRouteChecksTheHostThenTheLoginTest() throws Exception {
        final List<Class<?>> expected = ImmutableList.of(AllowedHostFilter.class,
                ApiAuthenticationFilter.class);
        int routes = 0;
        for (final Method method : routeMethods()) {
            final Route route = method.getAnnotation(Route.class);
            final List<Class<?>> filters = ImmutableList.copyOf(route.filters());
            // Then, on a route that takes JSON, the Content-Type: a 401 before a 415.
            final List<Class<?>> wanted = filters.size() > expected.size()
                    ? withJson(expected) : expected;
            assertEquals(wanted, filters, method.toString());
            routes++;
        }

        assertEquals(ROUTES, routes, "every route was found");
    }

    private static List<Class<?>> withJson(
            final List<Class<?>> expected) {
        return ImmutableList.<Class<?>>builder()
                .addAll(expected)
                .add(JsonContentTypeFilter.class)
                .build();
    }

    private static List<Method> routeMethods() throws Exception {
        final ClassLoader loader = RoutesTest.class.getClassLoader();
        final ImmutableList.Builder<Method> methods = ImmutableList.builder();
        final ClassPath classPath = ClassPath.from(loader);
        for (final ClassPath.ClassInfo info : classPath.getTopLevelClassesRecursive("kona.controllers")) {
            final Class<?> type = info.load();
            if (!type.isAnnotationPresent(Controller.class)) {
                continue;
            }

            for (final Method method : type.getDeclaredMethods()) {
                if (method.isAnnotationPresent(Route.class)) {
                    methods.add(method);
                }
            }
        }

        return methods.build();
    }

}
