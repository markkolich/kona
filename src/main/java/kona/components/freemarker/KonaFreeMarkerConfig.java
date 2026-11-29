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

package kona.components.freemarker;

import curacao.annotations.Component;
import curacao.annotations.Injectable;
import curacao.core.servlet.ServletContext;
import curacao.jetty12.CuracaoJettyServer;
import kona.exceptions.KonaException;
import freemarker.cache.TemplateLookupContext;
import freemarker.cache.TemplateLookupResult;
import freemarker.cache.TemplateLookupStrategy;
import freemarker.cache.URLTemplateLoader;
import freemarker.core.HTMLOutputFormat;
import freemarker.template.Configuration;
import org.eclipse.jetty.util.resource.Resource;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * FreeMarker, loading templates from the webapp base resource ({@code src/main/webapp} from the
 * source tree, {@code webapp/} in the fat JAR), as in Espresso and Onyx.
 *
 * <p>Output is HTML with auto-escaping: the pages show query names and addresses that arrive
 * from the network.
 */
@Component
public final class KonaFreeMarkerConfig {

    private final Configuration freemarkerConfig_;

    @Injectable
    public KonaFreeMarkerConfig(
            final ServletContext servletContext) {
        final Resource baseResource =
                servletContext.getAttribute(CuracaoJettyServer.BASE_RESOURCE_CONTEXT_ATTRIBUTE);

        // 2.3.35 for Java record support (${sa.identity}), which needs a Multi-Release JAR.
        freemarkerConfig_ = new Configuration(Configuration.VERSION_2_3_35);
        freemarkerConfig_.setDefaultEncoding(StandardCharsets.UTF_8.toString());
        // ?url (the profile links) needs to know which charset to percent-encode with.
        freemarkerConfig_.setOutputEncoding(StandardCharsets.UTF_8.toString());
        freemarkerConfig_.setURLEscapingCharset(StandardCharsets.UTF_8.toString());
        freemarkerConfig_.setOutputFormat(HTMLOutputFormat.INSTANCE);
        freemarkerConfig_.setTemplateLookupStrategy(new TemplateLookupStrategy() {
            @Override
            public TemplateLookupResult lookup(
                    final TemplateLookupContext ctx) throws IOException {
                // Override the template lookup strategy to exclude the locale on
                // any resolved templates.
                return ctx.lookupWithAcquisitionStrategy(ctx.getTemplateName());
            }
        });
        freemarkerConfig_.setTemplateLoader(new URLTemplateLoader() {
            @Override
            protected URL getURL(
                    final String name) {
                try {
                    final String baseResourceUri = baseResource.getURI().toString();
                    return URI.create(baseResourceUri + ((baseResourceUri.endsWith("/")) ? name : "/" + name))
                            .toURL();
                } catch (final Exception e) {
                    throw new KonaException("Failed to load template resource: " + name, e);
                }
            }
        });
    }

    public Configuration getFreeMarkerConfig() {
        return freemarkerConfig_;
    }

}
