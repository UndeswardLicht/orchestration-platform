package dev.ltp.control.live;

import dev.ltp.control.auth.Role;
import java.util.function.Function;

/**
 * One server-sent event: its name ({@code status}, {@code second}, {@code second-updated}, {@code summary},
 * {@code overview}), its id (the epoch second of a {@code second} event, for {@code Last-Event-ID}; null
 * otherwise) and its data as the subscriber's role may see it (masking).
 */
record LiveEvent(String name, String id, Function<Role, Object> data) {

    static LiveEvent of(String name, String id, Object data) {
        return new LiveEvent(name, id, role -> data);
    }
}
