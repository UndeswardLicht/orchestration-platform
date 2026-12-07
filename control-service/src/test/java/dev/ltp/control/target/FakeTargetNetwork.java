package dev.ltp.control.target;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The network as the ownership checks see it in integration tests (US-21): files served by hosts and DNS TXT
 * records, set by each test for its own host names. Nothing here touches the real network. A URL nobody
 * serves answers "connection refused", a DNS name nobody set has no records. Every URL asked for is
 * remembered, so a test can show that a redirect was not followed.
 */
public class FakeTargetNetwork implements WellKnownFetcher, TxtResolver {

    private final Map<String, Object> files = new ConcurrentHashMap<>();
    private final Map<String, Object> records = new ConcurrentHashMap<>();
    private final List<URI> asked = new CopyOnWriteArrayList<>();

    /** {@code scheme://host/.well-known/ltp-verification/<token>} answers {@code status} with {@code content}. */
    public void serveFile(String scheme, String host, String token, int status, String content) {
        files.put(key(scheme, host, token), new Response(status, content.getBytes(StandardCharsets.UTF_8)));
    }

    /** The token file over plain HTTP; HTTPS is refused. */
    public void serveToken(String host, String token) {
        serveFile("http", host, token, 200, token + "\n");
    }

    /** Fetching {@code scheme://host/...} throws {@code failure}. */
    public void failFile(String scheme, String host, String token, IOException failure) {
        files.put(key(scheme, host, token), failure);
    }

    public void removeFiles(String host) {
        files.keySet().removeIf(key -> URI.create(key).getHost().equals(host));
    }

    public void txt(String name, String... values) {
        records.put(name, List.of(values));
    }

    public void failDns(String name) {
        records.put(name, new LookupFailed("no answer from the DNS server", null));
    }

    /** The URLs fetched for {@code host} so far, in order. */
    public List<URI> askedFor(String host) {
        return asked.stream().filter(uri -> host.equals(uri.getHost())).toList();
    }


    @Override
    public Response get(URI uri) throws IOException {
        asked.add(uri);
        Object answer = files.get(uri.toString());
        if (answer instanceof IOException failure) {
            throw failure;
        }
        if (answer instanceof Response response) {
            return response;
        }
        throw new ConnectException("Connection refused");
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<String> txt(String name) throws LookupFailed {
        Object answer = records.get(name);
        if (answer instanceof LookupFailed failure) {
            throw failure;
        }
        return answer == null ? List.of() : (List<String>) answer;
    }

    private static String key(String scheme, String host, String token) {
        return scheme + "://" + host + TargetToken.filePath(token);
    }
}
