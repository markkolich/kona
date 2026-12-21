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

import com.kolich.security.hash.PasswordHasher;

import java.io.BufferedReader;
import java.io.Console;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Prompts for a password and prints its bcrypt hash, the form Kona keeps its users' passwords
 * in. Use it to fill in a user's {@code password} under {@code kona.api.users} in your config.
 * Build Kona first ({@code mvn package}): the hashing comes from the libraries inside its JAR.
 * Then, from the root of the repository:
 *
 * <pre>
 *   java -cp dist/kona-0.1-runnable.jar tools/HashPassword.java
 * </pre>
 *
 * <p>The password is not echoed as you type it. Without a terminal it is read as one line from
 * standard input instead, for scripts:
 *
 * <pre>
 *   echo 'the password' | java -cp dist/kona-0.1-runnable.jar tools/HashPassword.java
 * </pre>
 *
 * <p>Hashing the same password twice gives two different hashes (each has its own salt); either
 * one works.
 */
public final class HashPassword {

    private HashPassword() {
    }

    public static void main(
            final String... args) throws Exception {
        final String password;
        final Console console = System.console();
        if (console != null) {
            password = new String(console.readPassword("Password: "));
        } else {
            // No TTY (e.g., piped input or running inside an IDE); read a single line from stdin.
            final BufferedReader reader = new BufferedReader(
                    new InputStreamReader(System.in, StandardCharsets.UTF_8));
            password = reader.readLine();
        }

        // An empty password hashes like any other, and the account would then log in with it.
        if (password == null || password.isEmpty()) {
            System.err.println("No password given.");
            System.exit(1);
        }

        System.out.println(new PasswordHasher.Builder().build().hash(password));
    }

}
