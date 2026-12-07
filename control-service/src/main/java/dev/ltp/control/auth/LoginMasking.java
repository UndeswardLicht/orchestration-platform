package dev.ltp.control.auth;

/**
 * How logins are shown to a VIEWER, wherever they appear (runs, live stream, targets): only the first
 * character. One rule for every page, so a VIEWER never sees a login on one page that another hides.
 */
public final class LoginMasking {

    private LoginMasking() {}

    /** Whether logins are masked for this role. */
    public static boolean masks(Role role) {
        return role == Role.VIEWER;
    }

    /** {@code dana} → {@code d***}: enough to tell two people apart in a list, not enough to name them. */
    public static String mask(String login) {
        if (login == null || login.isEmpty()) {
            return login;
        }
        return login.codePoints().limit(1).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                + "***";
    }

    /** The login as {@code role} may see it. */
    public static String shown(String login, Role role) {
        return masks(role) ? mask(login) : login;
    }
}
