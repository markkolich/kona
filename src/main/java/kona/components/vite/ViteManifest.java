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

package kona.components.vite;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Sets;
import com.typesafe.config.Config;
import curacao.annotations.Component;
import curacao.annotations.Injectable;
import curacao.core.servlet.ServletContext;
import curacao.jetty12.CuracaoJettyServer;
import kona.components.KonaJacksonObjectMapper;
import kona.components.config.KonaConfig;
import kona.entities.vite.ViteAssets;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.eclipse.jetty.util.resource.Resource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.util.List;
import java.util.Set;

/**
 * Vite's "backend integration": works out which scripts and stylesheets the FreeMarker index
 * page must reference to boot the Vue front end in {@code src/main/webapp}.
 *
 * <p>With {@code kona.vite.dev-server} set (e.g. {@code http://localhost:5173}), the page loads
 * {@code @vite/client} and the entry module straight from the Vite dev server, which serves them
 * with hot module replacement. Otherwise it reads the {@code manifest.json} that {@code vite build}
 * writes next to the content-hashed bundles in {@code static/app}, and follows the entry's static
 * imports to collect every stylesheet and module to preload.
 *
 * @see <a href="https://vite.dev/guide/backend-integration">Vite backend integration</a>
 */
@Component
public final class ViteManifest {

    private static final Logger LOG = LoggerFactory.getLogger(ViteManifest.class);

    private static final String VITE_DEV_SERVER_PROP = "vite.dev-server";

    /**
     * Where {@code vite build} writes its output, under the web-application's base resource,
     * and the URL path it's served from under the context. Must match {@code base} and
     * {@code build.outDir} in {@code src/main/webapp/vite.config.js}.
     */
    private static final String APP_DIR = "static/app/";
    private static final String MANIFEST_FILE = APP_DIR + "manifest.json";

    /**
     * The entry module, as named in {@code vite.config.js} and keyed in the manifest.
     */
    private static final String ENTRY = "vue/main.js";

    private final String contextPath_;
    private final String devServer_;

    private final ViteAssets assets_;

    @Injectable
    public ViteManifest(
            final ServletContext servletContext,
            final KonaConfig konaConfig,
            final KonaJacksonObjectMapper konaJacksonObjectMapper) {
        contextPath_ = servletContext.getContextPath();
        final Config config = konaConfig.getKonaConfig();
        devServer_ = config.hasPath(VITE_DEV_SERVER_PROP)
                ? Strings.CS.removeEnd(config.getString(VITE_DEV_SERVER_PROP), "/")
                : null;

        if (StringUtils.isNotBlank(devServer_)) {
            assets_ = devServerAssets();
        } else {
            final Resource baseResource =
                    servletContext.getAttribute(CuracaoJettyServer.BASE_RESOURCE_CONTEXT_ATTRIBUTE);
            assets_ = manifestAssets(baseResource, konaJacksonObjectMapper.getObjectMapper());
        }
    }

    public ViteAssets getAssets() {
        return assets_;
    }

    private ViteAssets devServerAssets() {
        // The dev server serves modules under the same base path the production bundles live at.
        final String base = devServer_ + contextPath_ + "/" + APP_DIR;
        LOG.info("Serving the front end from the Vite dev server at: {}", base);

        return new ViteAssets(ImmutableList.of(base + "@vite/client", base + ENTRY), ImmutableList.of(),
                ImmutableList.of(), true, null);
    }

    private ViteAssets manifestAssets(
            final Resource baseResource,
            final ObjectMapper objectMapper) {
        final JsonNode manifest;
        try {
            final Resource manifestResource = baseResource.resolve(MANIFEST_FILE);
            if (manifestResource == null || !manifestResource.exists()) {
                LOG.warn("Vite manifest not found under {}; the front end has not been built.", baseResource);
                return notBuilt();
            }

            try (InputStream is = manifestResource.newInputStream()) {
                manifest = objectMapper.readTree(is);
            }
        } catch (final Exception e) {
            LOG.error("Failed to read the Vite manifest.", e);
            return notBuilt();
        }

        final JsonNode entry = manifest.path(ENTRY);
        if (entry.isMissingNode()) {
            LOG.error("Vite manifest has no entry for: {}", ENTRY);
            return notBuilt();
        }

        final Set<String> styles = Sets.newLinkedHashSet();
        final Set<String> preloads = Sets.newLinkedHashSet();
        collect(manifest, entry, styles, preloads, Sets.newLinkedHashSet());

        final String prefix = contextPath_ + "/" + APP_DIR;
        return new ViteAssets(
                ImmutableList.of(prefix + entry.path("file").asText()),
                prefix(prefix, preloads),
                prefix(prefix, styles),
                false,
                null);
    }

    /**
     * Walks a chunk's static imports depth first, collecting the CSS of every chunk reached and
     * the file of every imported chunk (the modules worth preloading).
     */
    private static void collect(
            final JsonNode manifest,
            final JsonNode chunk,
            final Set<String> styles,
            final Set<String> preloads,
            final Set<String> visited) {
        for (final JsonNode css : chunk.path("css")) {
            styles.add(css.asText());
        }

        for (final JsonNode imported : chunk.path("imports")) {
            final String key = imported.asText();
            if (visited.add(key)) {
                final JsonNode importedChunk = manifest.path(key);
                final JsonNode file = importedChunk.path("file");
                preloads.add(file.asText());
                collect(manifest, importedChunk, styles, preloads, visited);
            }
        }
    }

    private static List<String> prefix(
            final String prefix,
            final Set<String> files) {
        return files.stream()
                .map(file -> prefix + file)
                .collect(ImmutableList.toImmutableList());
    }

    private static ViteAssets notBuilt() {
        return new ViteAssets(ImmutableList.of(), ImmutableList.of(), ImmutableList.of(), false,
                "The front end has not been built. Run `mvn package`, or start the Vite dev server "
                        + "and set kona.vite.dev-server.");
    }

}
