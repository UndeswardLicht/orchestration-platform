package dev.ltp.control.auth;

/**
 * Published when a user's role changes, inside the change's transaction. That user's open sessions end
 * after the commit; a user who becomes a VIEWER loses their API tokens in the same transaction (US-24).
 */
public record UserAccessChanged(long userId, Role role) {}
