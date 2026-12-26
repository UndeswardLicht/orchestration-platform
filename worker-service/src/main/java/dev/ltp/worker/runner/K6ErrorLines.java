package dev.ltp.worker.runner;

import dev.ltp.common.protocol.WorkerProtocol;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * What k6 says went wrong, taken from its log (T-15, R-2): the script line and the message, which the exit code
 * does not tell. k6 writes its log to stderr as {@code time=… level=error msg="…"} (logrus text format).
 *
 * <p>Only k6's own error lines are kept, each different one once, the last {@link #MAX_MESSAGES}: a script that
 * throws on every iteration logs the same error thousands of times. Left out are
 *
 * <ul>
 *   <li>what the script prints itself ({@code console.*}): it is not k6's error and may hold secrets;
 *   <li>warnings, such as one line per failed request: the results count those;
 *   <li>lines that repeat what the run already says: k6 was stopped by the worker, or thresholds were crossed
 *       (exit code 99, a normal end).
 * </ul>
 */
final class K6ErrorLines {

    static final int MAX_MESSAGES = 10;
    static final int MAX_MESSAGE_LENGTH = 1000;

    /** The attempt's directory in the k6 container; only the file name means something to the reader. */
    private static final Pattern SCRIPT_DIR = Pattern.compile(
            "(?:file://)?" + Pattern.quote(K6ContainerRunner.CONTAINER_IO_DIR) + "/run-\\d+/seg-\\d+-a\\d+/");

    private static final Pattern STOPPED_BY_WORKER = Pattern.compile("k6 received an? '[^']*' signal");
    private static final Pattern THRESHOLDS = Pattern.compile("^thresholds on metrics .* have been crossed", Pattern.DOTALL);
    /** Everything unprintable except the line break, e.g. colour codes; PostgreSQL cannot store NUL. */
    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("\u001B\\[[0-9;]*[A-Za-z]|[\\p{Cntrl}&&[^\n]]");

    private K6ErrorLines() {}

    /** The error messages in this log, one below the other, or {@code null} if there is none. */
    static String of(String log) {
        Set<String> messages = new LinkedHashSet<>();
        log.lines().map(K6ErrorLines::message).forEach(message -> {
            if (message != null) {
                // Seen again: it counts as a later one, so the last different ones are kept
                messages.remove(message);
                messages.add(message);
            }
        });
        if (messages.isEmpty()) {
            return null;
        }
        String all = String.join("\n", messages.stream().skip(Math.max(0, messages.size() - MAX_MESSAGES)).toList());
        return cut(all, WorkerProtocol.MAX_K6_ERRORS);
    }

    /** The message of one log line if it is one of k6's errors, else {@code null}. */
    private static String message(String line) {
        Map<String, String> fields = fields(line);
        String level = fields.getOrDefault("level", "");
        if (!level.equals("error") && !level.equals("fatal") && !level.equals("panic")
                || "console".equals(fields.get("source"))) {
            return null;
        }
        String message = fields.getOrDefault("msg", "");
        if (fields.containsKey("error")) {
            message += (message.isBlank() ? "" : ": ") + fields.get("error");
        }
        if (message.isBlank() || STOPPED_BY_WORKER.matcher(message).find() || THRESHOLDS.matcher(message).find()) {
            return null;
        }
        String clean = SCRIPT_DIR.matcher(message.replace("\t", "  ")).replaceAll("");
        return cut(CONTROL_CHARACTERS.matcher(clean).replaceAll("").strip(), MAX_MESSAGE_LENGTH);
    }

    /** {@code key=value key="quoted value"} of a log line; empty for a line in another form. */
    static Map<String, String> fields(String line) {
        Map<String, String> fields = new TreeMap<>();
        int at = 0;
        while (at < line.length()) {
            int equals = line.indexOf('=', at);
            if (equals < 0) {
                break;
            }
            String key = line.substring(at, equals).strip();
            StringBuilder value = new StringBuilder();
            at = equals + 1;
            if (at < line.length() && line.charAt(at) == '"') {
                at = unquote(line, at + 1, value);
            } else {
                int end = line.indexOf(' ', at);
                end = end < 0 ? line.length() : end;
                value.append(line, at, end);
                at = end;
            }
            fields.putIfAbsent(key, value.toString());
        }
        return fields;
    }

    /** Reads a value quoted by Go ({@code strconv.Quote}) from {@code at}; returns the position after it. */
    private static int unquote(String line, int at, StringBuilder value) {
        while (at < line.length() && line.charAt(at) != '"') {
            char c = line.charAt(at++);
            if (c != '\\' || at == line.length()) {
                value.append(c);
                continue;
            }
            char escaped = line.charAt(at++);
            switch (escaped) {
                case 'n' -> value.append('\n');
                case 't' -> value.append('\t');
                case 'x' -> at = codePoint(line, at, 2, value);
                case 'u' -> at = codePoint(line, at, 4, value);
                case 'U' -> at = codePoint(line, at, 8, value);
                // other control characters carry nothing for the reader
                case 'a', 'b', 'f', 'r', 'v' -> {}
                default -> value.append(escaped);
            }
        }
        return at + 1;
    }

    private static int codePoint(String line, int at, int digits, StringBuilder value) {
        int end = Math.min(line.length(), at + digits);
        try {
            value.appendCodePoint(Integer.parseInt(line, at, end, 16));
        } catch (IllegalArgumentException e) {
            value.append('?');
        }
        return end;
    }

    private static String cut(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = Character.isHighSurrogate(text.charAt(max - 2)) ? max - 2 : max - 1;
        return text.substring(0, end) + "…";
    }
}
