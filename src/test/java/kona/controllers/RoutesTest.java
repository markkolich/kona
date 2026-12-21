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

package kona.controllers;

import com.google.common.collect.ImmutableList;
import com.google.common.reflect.ClassPath;
import curacao.annotations.Controller;
import curacao.annotations.Route;
import kona.filters.AllowedHostFilter;
import kona.filters.ApiAuthenticationFilter;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every page and API route answers only an allowed host, then only a user who logged in: the
 * filters {@link AbstractController} gives every controller that extends it. That they run is
 * {@code LoginEndToEndTest}'s and {@code StatusPagesEndToEndTest}'s to show.
 */
public final class RoutesTest {

    @Test
    public void theBaseControllerChecksTheHostThenTheLoginTest() {
        final Controller controller = AbstractController.class.getAnnotation(Controller.class);
        final List<Class<?>> expected = ImmutableList.of(AllowedHostFilter.class, ApiAuthenticationFilter.class);
        assertEquals(expected, ImmutableList.copyOf(controller.filters()));
    }

    @Test
    public void everyControllerExtendsTheBaseControllerTest() throws Exception {
        final List<Class<?>> controllers = controllers();
        for (final Class<?> controller : controllers) {
            assertTrue(AbstractController.class.isAssignableFrom(controller), controller.getName());
        }

        assertEquals(3, controllers.size(), "every controller was found");
    }

    /**
     * The concrete classes under {@code kona.controllers} with a route.
     */
    private static List<Class<?>> controllers() throws Exception {
        final ClassLoader loader = RoutesTest.class.getClassLoader();
        final ImmutableList.Builder<Class<?>> controllers = ImmutableList.builder();
        final ClassPath classPath = ClassPath.from(loader);
        for (final ClassPath.ClassInfo info : classPath.getTopLevelClassesRecursive("kona.controllers")) {
            final Class<?> type = info.load();
            if (!Modifier.isAbstract(type.getModifiers()) && hasRoute(type)) {
                controllers.add(type);
            }
        }

        return controllers.build();
    }

    private static boolean hasRoute(
            final Class<?> type) {
        for (final Method method : type.getDeclaredMethods()) {
            if (method.isAnnotationPresent(Route.class)) {
                return true;
            }
        }

        return false;
    }

}
