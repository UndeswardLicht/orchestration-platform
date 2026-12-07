package dev.ltp.control.target;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;

/**
 * The verification file over the JDK HTTP client (US-21). Built so that a host cannot make the check slow
 * or expensive: redirects are never followed (a host could otherwise send the check to another host), the
 * whole exchange has {@link #TIMEOUT}, and at most {@code MAX_BODY + 1} bytes of content are read.
 */
@Component
class JdkWellKnownFetcher implements WellKnownFetcher {

    /** Connect, answer and content together. */
    static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final Duration timeout;

    /** Created on the first check: most instances never check a host, and an idle client holds a selector thread. */
    private volatile HttpClient client;

    JdkWellKnownFetcher() {
        this(TIMEOUT);
    }

    JdkWellKnownFetcher(Duration timeout) {
        this.timeout = timeout;
    }

    private HttpClient client() {
        HttpClient current = client;
        if (current == null) {
            synchronized (this) {
                current = client;
                if (current == null) {
                    current = HttpClient.newBuilder()
                            .followRedirects(HttpClient.Redirect.NEVER)
                            .connectTimeout(timeout)
                            .build();
                    client = current;
                }
            }
        }
        return current;
    }

    @Override
    public Response get(URI uri) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("User-Agent", "LTP-ownership-check/1")
                .header("Accept", "text/plain, */*")
                .GET()
                .build();
        CompletableFuture<HttpResponse<byte[]>> answer = client().sendAsync(request, info -> new Capped());
        try {
            HttpResponse<byte[]> response = answer.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return new Response(response.statusCode(), response.body());
        } catch (TimeoutException e) {
            answer.cancel(true);
            throw new HttpTimeoutException("no complete answer within " + timeout.toSeconds() + " s");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            throw new IOException(e.getCause());
        }
    }

    /** Collects the content up to {@code MAX_BODY + 1} bytes, then stops reading. */
    private static final class Capped implements HttpResponse.BodySubscriber<byte[]> {

        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private Flow.Subscription subscription;

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                int take = Math.min(buffer.remaining(), MAX_BODY + 1 - out.size());
                byte[] chunk = new byte[take];
                buffer.get(chunk);
                out.write(chunk, 0, take);
            }
            if (out.size() > MAX_BODY) {
                subscription.cancel();
                result.complete(out.toByteArray());
            } else {
                subscription.request(1);
            }
        }

        @Override
        public void onError(Throwable error) {
            result.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            result.complete(out.toByteArray());
        }
    }
}
