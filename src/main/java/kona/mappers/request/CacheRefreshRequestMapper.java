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

package kona.mappers.request;

import com.fasterxml.jackson.databind.ObjectMapper;
import curacao.annotations.Injectable;
import curacao.annotations.Mapper;
import curacao.mappers.request.types.body.AbstractInputStreamReaderRequestBodyMapper;
import kona.components.KonaJacksonObjectMapper;
import kona.entities.api.request.v1.CacheRefreshRequest;

import javax.annotation.Nullable;
import java.io.IOException;
import java.io.InputStreamReader;

/**
 * Reads a {@code @RequestBody} {@link CacheRefreshRequest} from the request's JSON: null for a body
 * that isn't one, which the controller answers with 400.
 */
@Mapper
public final class CacheRefreshRequestMapper
        extends AbstractInputStreamReaderRequestBodyMapper<CacheRefreshRequest> {

    private final ObjectMapper objectMapper_;

    @Injectable
    public CacheRefreshRequestMapper(
            final KonaJacksonObjectMapper konaJacksonObjectMapper) {
        objectMapper_ = konaJacksonObjectMapper.getObjectMapper();
    }

    @Nullable
    @Override
    public CacheRefreshRequest resolveWithReader(
            final InputStreamReader reader) {
        try {
            return objectMapper_.readValue(reader, CacheRefreshRequest.class);
        } catch (final IOException e) {
            return null;
        }
    }

}
