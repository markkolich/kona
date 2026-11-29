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

package kona.entities.api.response;

import com.fasterxml.jackson.databind.ObjectMapper;
import curacao.entities.CuracaoEntity;

import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.net.MediaType.JSON_UTF_8;
import static curacao.core.servlet.HttpStatus.SC_OK;

/**
 * Wraps any Jackson serializable body (typically a record under {@code entities.api.response.v1})
 * as a Curacao response entity, rendered as UTF-8 JSON.
 */
public final class ApiResponseEntity<T> implements CuracaoEntity {

    private final ObjectMapper objectMapper_;
    private final int status_;
    private final T body_;

    public ApiResponseEntity(
            final ObjectMapper objectMapper,
            final int status,
            final T body) {
        objectMapper_ = checkNotNull(objectMapper, "Object mapper cannot be null.");
        status_ = status;
        body_ = checkNotNull(body, "Response body cannot be null.");
    }

    public ApiResponseEntity(
            final ObjectMapper objectMapper,
            final T body) {
        this(objectMapper, SC_OK, body);
    }

    public T getBody() {
        return body_;
    }

    @Override
    public int getStatus() {
        return status_;
    }

    @Override
    public String getContentType() {
        return JSON_UTF_8.toString();
    }

    @Override
    public void write(
            final OutputStream os) throws Exception {
        try (Writer w = new OutputStreamWriter(os, StandardCharsets.UTF_8)) {
            objectMapper_.writeValue(w, body_);
        }
    }

}
