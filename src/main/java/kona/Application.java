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

package kona;

import com.kolich.buildversion.BuildVersion;
import curacao.jetty12.CuracaoJettyServer;
import org.eclipse.jetty.ee11.servlet.ResourceServlet;
import org.eclipse.jetty.ee11.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;
import picocli.CommandLine.Option;

/**
 * Entry point. Boots a Jetty web-server hosting the Curacao dispatcher (the HTTP admin API and the
 * pages); Curacao in turn instantiates every component under the {@code kona} boot-package, which
 * includes the DNS server itself. Its lifecycle is therefore tied to the Servlet context, as in
 * Espresso: the DNS listeners start when Jetty starts and stop when Jetty stops.
 */
public final class Application {

    private static final Logger LOG = LoggerFactory.getLogger(Application.class);

    private static final String CONTEXT_PATH = "/kona";

    private static final String THREAD_NAME_FORMAT = "jetty-kona-%d";

    /**
     * Static files, from {@code src/main/webapp/static} ({@code webapp/static} in the fat JAR), as
     * in Onyx: the front end Vite builds into {@code static/app}, whose file names carry a hash of
     * their content, so a new build is fetched at once however long the old one may be cached.
     */
    private static final String STATIC_PATH_SPEC = "/static/*";
    private static final String STATIC_CACHE_CONTROL = "public,max-age=3600";
    private static final String STATIC_SERVLET_DIR_ALLOWED = "dirAllowed";
    private static final String STATIC_SERVLET_CACHE_CONTROL = "cacheControl";
    private static final String STATIC_SERVLET_PATH_INFO_ONLY = "pathInfoOnly";

    /**
     * After the Curacao dispatcher, which is 1.
     */
    private static final int STATIC_SERVLET_INIT_ORDER = 2;

    @Option(names = {"--host"}, paramLabel = "HOST", description = "HTTP admin API and pages host.",
            defaultValue = "127.0.0.1")
    private String host_;

    @Option(names = {"--port"}, paramLabel = "PORT", description = "HTTP admin API and pages port (8084 on the Pi).",
            defaultValue = "8080", required = true)
    private int port_;

    public static void main(
            final String... args) {
        try {
            final Application app = new Application();
            new CommandLine(app).parseArgs(args);

            final BuildVersion buildVersion = BuildVersion.getInstance();
            LOG.info("Kona-{}; built: {}; git: {}; jvm {}",
                    buildVersion.getVersion(),
                    buildVersion.getTimestamp(),
                    buildVersion.getBuildNumber(),
                    System.getProperty("java.runtime.version", System.getProperty("java.version")));

            final Server server = buildServer(app.host_, app.port_);
            server.start();
            server.join();
        } catch (final Exception e) {
            LOG.error("Kona startup failed.", e);
        }
    }

    /**
     * Builds, but does not start, the Jetty server. Package-private so tests can boot the
     * entire stack on an ephemeral port (port 0).
     */
    /* package */ static Server buildServer(
            final String host,
            final int port) throws Exception {
        return new CuracaoJettyServer.Builder(CONTEXT_PATH)
                .setThreadNameFormat(THREAD_NAME_FORMAT)
                .setHost(host)
                .setPort(port)
                .addServlet(staticFiles(), STATIC_PATH_SPEC)
                .build();
    }

    private static ServletHolder staticFiles() {
        final ServletHolder staticFiles = new ServletHolder(ResourceServlet.class);
        // At startup, not on the first request for a file: a broken base resource fails the boot
        // instead of a page later.
        staticFiles.setInitOrder(STATIC_SERVLET_INIT_ORDER);
        // Jetty's static file servlet lists directories unless told not to.
        staticFiles.setInitParameter(STATIC_SERVLET_DIR_ALLOWED, Boolean.FALSE.toString());
        staticFiles.setInitParameter(STATIC_SERVLET_CACHE_CONTROL, STATIC_CACHE_CONTROL);
        // Resolve the whole path within the context ("/static/robots.txt"), not only the part after
        // "/static", which would look for every file one directory too high.
        staticFiles.setInitParameter(STATIC_SERVLET_PATH_INFO_ONLY, Boolean.FALSE.toString());
        return staticFiles;
    }

}
