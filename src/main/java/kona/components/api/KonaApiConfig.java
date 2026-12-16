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

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Maps;
import com.google.common.net.HostAndPort;
import com.typesafe.config.Config;
import curacao.annotations.Component;
import curacao.annotations.Injectable;
import kona.components.config.KonaConfig;
import kona.exceptions.KonaException;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public final class KonaApiConfig implements ApiConfig {

    /**
     * A bcrypt hash as tools/HashPassword.java prints it, the only kind jbcrypt checks ("$2a$"; it
     * refuses "$2b$" and "$2y$", from other tools): version, cost, then 22 characters of salt and
     * 31 of hash.
     */
    private static final Pattern BCRYPT_HASH = Pattern.compile("^\\$2a\\$(?<cost>\\d{2})\\$[./A-Za-z0-9]{53}$");

    private final Set<String> allowedHosts_;
    private final Map<String, String> users_;

    @Injectable
    public KonaApiConfig(
            final KonaConfig konaConfig) {
        final Config config = konaConfig.getKonaConfig().getConfig(API_CONFIG_PATH);
        allowedHosts_ = toAllowedHosts(config.getStringList(ALLOWED_HOSTS_PROP));
        users_ = toUsers(config.getConfigList(USERS_PROP));
    }

    /**
     * Each as a {@code Host} names it, so "[::1]" and "::1" are the same. One that isn't a host at
     * all stops Kona starting.
     */
    /* package */ static Set<String> toAllowedHosts(
            final List<String> configured) {
        return configured.stream()
                .map(KonaApiConfig::normalize)
                .collect(ImmutableSet.toImmutableSet());
    }

    /**
     * Each user's username and password hash. A username that HTTP Basic can't carry (empty, or
     * with a colon), the same username twice, a password that isn't a "$2a$" bcrypt hash, or hashes
     * of different costs (a name that is no user's is checked against a user's hash, which then
     * takes as long as any user's) stops Kona starting.
     */
    /* package */ static Map<String, String> toUsers(
            final List<? extends Config> configured) {
        final Map<String, String> users = Maps.newLinkedHashMap();
        String cost = null;
        for (final Config user : configured) {
            final String username = user.getString(USERNAME_PROP);
            if (username.isEmpty() || username.contains(":")) {
                throw new KonaException("'kona.api.users' usernames can't be empty or have a colon: \""
                        + username + "\"");
            }

            final String hash = user.getString(PASSWORD_PROP);
            final Matcher matcher = BCRYPT_HASH.matcher(hash);
            if (!matcher.matches()) {
                throw new KonaException("'kona.api.users' password of \"" + username + "\" must be a "
                        + "\"$2a$\" bcrypt hash, from tools/HashPassword.java");
            }

            final String hashCost = matcher.group("cost");
            if (cost != null && !cost.equals(hashCost)) {
                throw new KonaException("'kona.api.users' password hashes must all have the same cost: "
                        + "\"" + username + "\"'s is " + hashCost + ", not " + cost);
            }

            cost = hashCost;

            if (users.put(username, hash) != null) {
                throw new KonaException("'kona.api.users' lists \"" + username + "\" twice");
            }
        }

        return ImmutableMap.copyOf(users);
    }

    @Override
    public Set<String> getAllowedHosts() {
        return allowedHosts_;
    }

    @Override
    public Map<String, String> getUsers() {
        return users_;
    }

    private static String normalize(
            final String allowedHost) {
        try {
            final HostAndPort hostAndPort = HostAndPort.fromString(allowedHost);
            final String host = hostAndPort.getHost();
            if (host.isEmpty()) {
                throw new IllegalArgumentException("No host");
            }

            return host.toLowerCase(Locale.ROOT);
        } catch (final IllegalArgumentException e) {
            throw new KonaException("'kona.api.allowed-hosts' must list host names or addresses: \""
                    + allowedHost + "\"", e);
        }
    }

}
