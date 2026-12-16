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

package kona.components.api;

import java.util.Map;
import java.util.Set;

/**
 * Settings for the API and the status pages, read from {@code kona.api}.
 */
public interface ApiConfig {

    String API_CONFIG_PATH = "api";

    String ALLOWED_HOSTS_PROP = "allowed-hosts";
    String USERS_PROP = "users";
    String USERNAME_PROP = "username";
    String PASSWORD_PROP = "password";

    /**
     * The hosts a request may be addressed to (its {@code Host}, without the port), in lower case:
     * "localhost", "127.0.0.1", "::1". A request to any other is refused.
     */
    Set<String> getAllowedHosts();

    /**
     * Who may open the pages and use the API, by HTTP Basic authentication: each username with
     * the bcrypt hash of its password. Empty means no one may.
     */
    Map<String, String> getUsers();

}
