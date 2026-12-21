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

package kona.components.views;

import kona.entities.api.response.ApiResponse;

import javax.annotation.Nullable;
import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * How Kona would answer a question now, for the lookup on the hosts page.
 *
 * <p>{@code name}: the name, lower case. {@code type}: its record type. {@code outcome}: as
 * {@link Query#outcome()}. {@code outcomeLabel}: the same in words. {@code detail}: why, or
 * null. {@code answers}: what it would answer, briefly.
 */
public record Lookup(
        String name,
        String type,
        String outcome,
        String outcomeLabel,
        @Nullable String detail,
        List<String> answers) implements ApiResponse {

    public Lookup {
        checkNotNull(name, "Name cannot be null.");
        checkNotNull(type, "Type cannot be null.");
        checkNotNull(outcome, "Outcome cannot be null.");
        checkNotNull(outcomeLabel, "Outcome label cannot be null.");
        checkNotNull(answers, "Answers cannot be null.");
    }

}
