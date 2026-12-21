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

package kona;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Maps;
import com.google.common.net.HostAndPort;
import com.google.common.net.HttpHeaders;
import com.typesafe.config.ConfigFactory;
import io.netty.handler.codec.dns.DnsResponse;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInstance;

import javax.annotation.Nullable;
import javax.net.ssl.SSLContext;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Boots the whole stack exactly as {@link Application} does (Jetty, Curacao and the DNS server) on
 * ephemeral ports, once per test class, with the given config resource, a copy of
 * {@code etc-hosts-test.txt} of its own as the hosts file, and {@link #upstreams()} fake upstream servers.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS) // One server for all tests in a class.
public abstract class AbstractEndToEndTest {

    protected static final ObjectMapper MAPPER = new ObjectMapper();
    protected static final HttpClient HTTP = HttpClient.newHttpClient();

    /**
     * The {@code Authorization} header that logs in as the test configuration's user.
     */
    protected static final String AUTHORIZATION = basic("foobar", "foobar-test-password");

    private static final int RECEIVE_TIMEOUT_MILLIS = 3_000;
    private static final int NOTHING_TIMEOUT_MILLIS = 600;

    private final String configResource_;

    private Server server_;
    private Map<String, String> systemProperties_;

    protected List<FakeUpstream> upstreams_;
    protected FakeUpstream upstream_;
    protected Path hostsFile_;
    protected String apiBaseUri_;
    protected InetSocketAddress dnsUdp_;
    protected InetSocketAddress dnsTcp_;

    protected AbstractEndToEndTest(
            final String configResource) {
        configResource_ = configResource;
    }

    /**
     * How many fake upstream servers to start; the first is {@link #upstream_}.
     */
    protected int upstreams() {
        return 1;
    }

    /**
     * With a context, the fake upstream servers speak DNS over TLS with it; null (the default) for
     * plain DNS.
     */
    @Nullable
    protected SSLContext upstreamTls() throws Exception {
        return null;
    }

    /**
     * More config overrides, as system properties (which take precedence over the config file).
     */
    protected Map<String, String> systemProperties() {
        return Maps.newHashMap();
    }

    @BeforeAll
    public final void startServer() throws Exception {
        final ImmutableList.Builder<FakeUpstream> upstreams = ImmutableList.builder();
        final SSLContext tls = upstreamTls();
        for (int i = 0; i < upstreams(); i++) {
            upstreams.add(new FakeUpstream(tls));
        }

        upstreams_ = upstreams.build();
        upstream_ = upstreams_.get(0);

        hostsFile_ = Files.createTempFile("kona-hosts-", ".txt");
        Files.copy(Paths.get("src/test/resources/etc-hosts-test.txt"), hostsFile_, StandardCopyOption.REPLACE_EXISTING);

        systemProperties_ = Maps.newHashMap(systemProperties());
        systemProperties_.put("kona.hosts.file", hostsFile_.toString());
        for (int i = 0; i < upstreams_.size(); i++) {
            // Typesafe Config reads keys numbered from 0 as a list.
            final FakeUpstream upstream = upstreams_.get(i);
            systemProperties_.put("kona.upstream.servers." + i, upstream.address());
        }

        systemProperties_.forEach(System::setProperty);
        System.setProperty("config.resource", configResource_);
        ConfigFactory.invalidateCaches();

        server_ = Application.buildServer("127.0.0.1", 0);
        server_.start();

        final int httpPort = ((ServerConnector) server_.getConnectors()[0]).getLocalPort();
        apiBaseUri_ = "http://127.0.0.1:" + httpPort + "/kona/api/v1";

        final JsonNode status = getJson("/status");
        dnsUdp_ = toAddress(text(status, "udp"));
        dnsTcp_ = toAddress(text(status, "tcp"));
    }

    @BeforeEach
    public final void forgetUpstreamQueries() {
        upstreams_.forEach(FakeUpstream::clear);
    }

    @AfterAll
    public final void stopServer() throws Exception {
        if (server_ != null) {
            server_.stop();
        }

        for (final FakeUpstream upstream : upstreams_) {
            upstream.close();
        }

        Files.deleteIfExists(hostsFile_);
        System.clearProperty("config.resource");
        if (systemProperties_ != null) {
            systemProperties_.keySet().forEach(System::clearProperty);
        }

        ConfigFactory.invalidateCaches();
    }

    // DNS

    /**
     * Sends {@code query} over UDP and waits for the answer, raw.
     */
    protected byte[] udpRaw(
            final byte[] query) throws IOException {
        try (DatagramSocket socket = TestDns.loopbackSocket()) {
            socket.setSoTimeout(RECEIVE_TIMEOUT_MILLIS);
            socket.send(new DatagramPacket(query, query.length, dnsUdp_));
            final DatagramPacket packet = new DatagramPacket(new byte[65_535], 65_535);
            socket.receive(packet);
            final byte[] answer = new byte[packet.getLength()];
            System.arraycopy(packet.getData(), 0, answer, 0, answer.length);

            return answer;
        }
    }

    /**
     * Sends {@code query} over UDP and reads the answer. Release it when done.
     */
    protected DnsResponse udp(
            final byte[] query) throws IOException {
        return TestDns.decode(udpRaw(query));
    }

    /**
     * Sends {@code query} over UDP and returns whether anything came back within a moment.
     */
    protected boolean udpAnswers(
            final byte[] query) throws IOException {
        try (DatagramSocket socket = TestDns.loopbackSocket()) {
            socket.setSoTimeout(NOTHING_TIMEOUT_MILLIS);
            socket.send(new DatagramPacket(query, query.length, dnsUdp_));
            socket.receive(new DatagramPacket(new byte[65_535], 65_535));
            return true;
        } catch (final SocketTimeoutException e) {
            return false;
        }
    }

    /**
     * Sends {@code query} over TCP and reads the answer, raw.
     */
    protected byte[] tcpRaw(
            final byte[] query) throws IOException {
        try (Socket socket = new Socket(dnsTcp_.getAddress(), dnsTcp_.getPort())) {
            socket.setSoTimeout(RECEIVE_TIMEOUT_MILLIS);
            final DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeShort(query.length);
            out.write(query);
            out.flush();
            final DataInputStream in = new DataInputStream(socket.getInputStream());
            final byte[] answer = new byte[in.readUnsignedShort()];
            in.readFully(answer);

            return answer;
        }
    }

    /**
     * Whether the server has closed {@code socket}: reading finds its end, or a reset.
     */
    protected static boolean isClosed(
            final Socket socket) throws IOException {
        try {
            return socket.getInputStream().read() == -1;
        } catch (final SocketException e) {
            return true;
        }
    }

    protected DnsResponse tcp(
            final byte[] query) throws IOException {
        return TestDns.decode(tcpRaw(query));
    }

    // HTTP

    /**
     * GETs a path relative to the application's root, e.g. {@code "/"} for the index page.
     */
    protected HttpResponse<String> getPage(
            final String path) throws Exception {
        final String root = apiBaseUri_.substring(0, apiBaseUri_.length() - "/api/v1".length());
        final HttpRequest request = loggedIn(root + path)
                .build();

        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    protected HttpResponse<String> get(
            final String path) throws Exception {
        final HttpRequest request = loggedIn(apiBaseUri_ + path)
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    protected HttpResponse<String> post(
            final String path,
            final String contentType,
            final String body) throws Exception {
        final HttpRequest request = loggedIn(apiBaseUri_ + path)
                .header(HttpHeaders.CONTENT_TYPE, contentType)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /**
     * A request to {@code uri} that logs in as the test configuration's user.
     */
    protected static HttpRequest.Builder loggedIn(
            final String uri) {
        return HttpRequest.newBuilder(URI.create(uri))
                .header(HttpHeaders.AUTHORIZATION, AUTHORIZATION);
    }

    /**
     * An HTTP Basic {@code Authorization} header's value.
     */
    protected static String basic(
            final String username,
            final String password) {
        final byte[] credentials = (username + ":" + password).getBytes(StandardCharsets.UTF_8);
        return "Basic " + Base64.getEncoder().encodeToString(credentials);
    }

    protected JsonNode getJson(
            final String path) throws Exception {
        final HttpResponse<String> response = get(path);
        assertEquals(200, response.statusCode(), response.body());

        return MAPPER.readTree(response.body());
    }

    /**
     * The newest query in the query log.
     */
    protected JsonNode lastQuery() throws Exception {
        final JsonNode queries = getJson("/queries?limit=1").path("queries");
        return queries.get(queries.size() - 1);
    }

    /**
     * The text of {@code node}'s {@code field}, or "" if it has none.
     */
    protected static String text(
            final JsonNode node,
            final String field) {
        final JsonNode value = node.path(field);
        return value.asText();
    }

    private static InetSocketAddress toAddress(
            final String address) {
        final HostAndPort hostAndPort = HostAndPort.fromString(address);
        return new InetSocketAddress(hostAndPort.getHost(), hostAndPort.getPort());
    }

}
