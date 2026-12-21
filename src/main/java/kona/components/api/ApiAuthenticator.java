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

package kona.components.api;

import com.google.common.collect.Maps;
import com.google.common.hash.HashCode;
import com.google.common.hash.HashFunction;
import com.google.common.hash.Hashing;
import com.kolich.security.hash.PasswordHasher;
import curacao.annotations.Component;
import curacao.annotations.Injectable;
import kona.util.Logs;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;

/**
 * Says which user a request is from, by the username and password in its {@code Authorization}
 * header (HTTP Basic), checked against {@code kona.api.users}.
 *
 * <p>A browser sends the header with every request, and checking a bcrypt hash is slow on purpose.
 * So a username and password that matched are remembered, as a keyed digest of the two, and later
 * requests carrying the same two are compared with that instead. The users are read once, at
 * startup, so nothing remembered can outlive a user or a password.
 */
@Component
public final class ApiAuthenticator {

    private static final Logger LOG = LoggerFactory.getLogger(ApiAuthenticator.class);

    private static final String BASIC_SCHEME = "Basic ";

    private static final int DIGEST_KEY_BYTES = 32;

    private final Map<String, String> users_;

    private final PasswordHasher hasher_;

    /**
     * Keyed with random bytes that never leave this process, so a digest says nothing about the
     * password it was made from.
     */
    private final HashFunction digest_;

    private final Map<String, HashCode> verified_;

    @Injectable
    public ApiAuthenticator(
            final ApiConfig apiConfig) {
        users_ = apiConfig.getUsers();
        hasher_ = new PasswordHasher.Builder()
                .build();
        verified_ = Maps.newConcurrentMap();

        final byte[] key = new byte[DIGEST_KEY_BYTES];
        new SecureRandom().nextBytes(key);
        digest_ = Hashing.hmacSha256(key);

        if (users_.isEmpty()) {
            LOG.warn("'kona.api.users' is empty: every page and API request is refused (401)");
        }
    }

    /**
     * The user an {@code Authorization} header's value names, or empty when there is no header,
     * it isn't HTTP Basic, or its username and password aren't a user's.
     */
    public Optional<String> authenticate(
            @Nullable final String authorization) {
        final String credentials = decode(authorization);
        if (credentials == null) {
            return Optional.empty();
        }

        // "username:password"; the password may have colons of its own, the username can't.
        final String username = StringUtils.substringBefore(credentials, ":");
        final String password = StringUtils.substringAfter(credentials, ":");
        final String hash = users_.get(username);
        final HashCode digest = digest_.hashString(credentials, StandardCharsets.UTF_8);
        if (hash != null && digest.equals(verified_.get(username))) {
            return Optional.of(username);
        }

        if (!matches(password, hash)) {
            LOG.warn("Failed login for: {}", Logs.safe(username));
            return Optional.empty();
        }

        verified_.put(username, digest);
        LOG.info("Login: {}", Logs.safe(username));

        return Optional.of(username);
    }

    /**
     * Whether the password matches the hash. A name that is no user's has no hash, but its
     * password is checked against a user's all the same, so the time taken doesn't say which
     * names are users.
     */
    private boolean matches(
            final String password,
            @Nullable final String hash) {
        if (hash != null) {
            return hasher_.verify(password, hash);
        }

        final Collection<String> hashes = users_.values();
        if (!hashes.isEmpty()) {
            final String any = hashes.iterator().next();
            hasher_.verify(password, any);
        }

        return false;
    }

    /**
     * The "username:password" inside a Basic {@code Authorization} header's value, or null.
     */
    @Nullable
    private static String decode(
            @Nullable final String authorization) {
        // The scheme's name is not case sensitive.
        if (authorization == null || !authorization.regionMatches(true, 0, BASIC_SCHEME, 0, BASIC_SCHEME.length())) {
            return null;
        }

        try {
            final String encoded = authorization.substring(BASIC_SCHEME.length());
            final byte[] decoded = Base64.getDecoder().decode(encoded.trim());
            final String credentials = new String(decoded, StandardCharsets.UTF_8);
            return credentials.contains(":") ? credentials : null;
        } catch (final IllegalArgumentException e) {
            // Not Base64.
            return null;
        }
    }

}
