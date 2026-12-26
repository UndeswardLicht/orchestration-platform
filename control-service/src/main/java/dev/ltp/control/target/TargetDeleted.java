package dev.ltp.control.target;

import dev.ltp.control.auth.User;
import java.time.Instant;

/**
 * A target was deleted (DEF-14). Published inside the deleting transaction, so what listeners do takes effect
 * together with the deletion or not at all: the runs that load the host are cancelled. An event, because runs
 * depend on targets and not the other way round.
 *
 * @param by who deleted it
 * @param at when; exactly the target's {@code deleted_at}
 */
public record TargetDeleted(long targetId, User by, Instant at) {}
