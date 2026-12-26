package dev.ltp.control.run;

import dev.ltp.control.auth.LoginMasking;
import dev.ltp.control.auth.Role;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a VIEWER may not see of a run: who started or cancelled it, the parts of the target URL that may carry
 * secrets (user-info, query, fragment), and all but the host of the URLs in k6's error lines. Applied to
 * every read of a run, in the REST answers and in the live stream alike, so a page never switches between
 * masked and plain values.
 *
 * <p>DEVELOPERs and ADMINs see everything: they start and cancel runs, and repeating a run exactly (KPI-5)
 * needs its full target URL. A VIEWER cannot start runs, so a VIEWER never sees their own runs masked.
 */
public final class RunMasking {

    private RunMasking() {}

    /** Whether values are masked for this role. */
    public static boolean masks(Role role) {
        return LoginMasking.masks(role);
    }

    public static RunSummary mask(RunSummary run, Role role) {
        if (!masks(role)) {
            return run;
        }
        return new RunSummary(
                run.id(),
                run.scenarioId(),
                run.scenarioName(),
                run.scenarioVersion(),
                run.scenarioVersionId(),
                targetUrl(run.targetUrl()),
                run.profile(),
                run.durationSec(),
                run.workers(),
                run.rpsLimit(),
                run.k6Cpus(),
                run.k6MemoryMb(),
                run.warmupSec(),
                run.status(),
                run.failureReason(),
                login(run.startedBy()),
                run.source(),
                run.createdAt(),
                run.startedAt(),
                run.finishedAt(),
                login(run.cancelledBy()),
                run.cancelRequestedAt(),
                run.reassigned(),
                run.baseline(),
                run.verdict());
    }

    public static RunDetails mask(RunDetails details, Role role) {
        return masks(role)
                ? new RunDetails(
                        mask(details.run(), role),
                        details.segments(),
                        details.summary(),
                        details.baseline() == null ? null : details.baseline().shownTo(role),
                        details.verdict(),
                        urls(details.k6Errors()),
                        details.cancelledWithTarget())
                : details;
    }

    public static RunPage mask(RunPage page, Role role) {
        return masks(role)
                ? new RunPage(page.items().stream().map(run -> mask(run, role)).toList(), page.page(), page.size(), page.total())
                : page;
    }

    /** {@code dana} → {@code d***}: enough to tell two people apart in a list, not enough to name them. */
    public static String login(String login) {
        return LoginMasking.mask(login);
    }

    /** A URL in free text: from its scheme to the next space. */
    private static final Pattern URL = Pattern.compile("([A-Za-z][A-Za-z0-9+.-]*)://(\\S+)");

    /** What follows the host of a URL. */
    private static final Pattern AFTER_HOST = Pattern.compile("[/?#\\\\\"'`<>(){},;|].*$");

    /** Punctuation after a URL in a sentence. */
    private static final Pattern CLOSING = Pattern.compile("[\"'`<>(){},;:.!?]+$");

    /**
     * Free text with every URL cut to scheme, host and port ({@code http://shop.example:8080/…}): k6's error lines
     * quote the URLs that the script called, whose path and query may hold secrets or personal data (RT-2).
     */
    static String urls(String text) {
        if (text == null) {
            return null;
        }
        return URL.matcher(text).replaceAll(match -> {
            String rest = match.group(2);
            Matcher closing = CLOSING.matcher(rest);
            String after = closing.find() ? closing.group() : "";
            rest = rest.substring(0, rest.length() - after.length());
            String authority = AFTER_HOST.matcher(rest).replaceFirst("");
            String host = authority.substring(authority.lastIndexOf('@') + 1);
            String cut = authority.length() < rest.length() ? "/…" : "";
            return Matcher.quoteReplacement(match.group(1) + "://" + host + cut + after);
        });
    }

    /**
     * Scheme, host, port and path only. A URL that cannot be parsed is not shown at all, rather than shown
     * with its secrets.
     */
    public static String targetUrl(String url) {
        if (url == null) {
            return null;
        }
        try {
            URI uri = new URI(url);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return "(hidden)";
            }
            return new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), uri.getRawPath() == null || uri.getRawPath().isEmpty() ? null : uri.getPath(), null, null)
                    .toString();
        } catch (URISyntaxException e) {
            return "(hidden)";
        }
    }
}
