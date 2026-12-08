package dev.ltp.worker.config;

import dev.ltp.common.logging.Correlation;
import java.io.IOException;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Sends the correlation ID of the current work ({@link Correlation}) with every call to the Control
 * Service, which logs the call under the same ID. Outside any work (should not happen) the call gets a
 * new ID of its own.
 */
public final class CorrelationIdInterceptor implements ClientHttpRequestInterceptor {

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        request.getHeaders().set(Correlation.HEADER, Correlation.currentOrNew());
        return execution.execute(request, body);
    }
}
