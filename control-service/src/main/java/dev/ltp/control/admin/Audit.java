package dev.ltp.control.admin;

import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Audit trail of misuse-relevant actions (NFR-06): accepted run starts, starts refused by a limit or the
 * host allow-list, and changes of the limits. For now each entry is one log line of the logger {@code
 * ltp.audit}, for example
 *
 * <pre>action=run.refused user=dana reason=max_rps requested=2000 limit=1000</pre>
 *
 * The {@code audit_log} table (Sprint 3) replaces the log line; callers stay as they are.
 */
@Component
public class Audit {

    public static final String LOGGER = "ltp.audit";

    private static final Logger log = LoggerFactory.getLogger(LOGGER);

    /**
     * Records one action. {@code details} keep their order; values are written as they are, with spaces
     * and quotes escaped, so a line is always one {@code key=value} list.
     */
    public void record(String action, String user, Map<String, ?> details) {
        String rest = details.entrySet().stream()
                .map(entry -> " " + entry.getKey() + "=" + value(entry.getValue()))
                .collect(Collectors.joining());
        log.info("action={} user={}{}", action, value(user), rest);
    }

    private static String value(Object value) {
        String text = String.valueOf(value);
        if (text.isEmpty() || text.chars().anyMatch(c -> c <= ' ' || c == '"' || c == '=')) {
            return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"").replaceAll("[\r\n\t]", " ") + '"';
        }
        return text;
    }
}
