/**
 * API tokens (US-24): a CI pipeline calls the API with {@code Authorization: Bearer ltp_...} instead of a
 * password. A token is shown once; only its SHA-256 and prefix are stored. It acts as its owner with at most
 * DEVELOPER rights, may expire, is revoked by its owner, and stops working when its owner becomes a VIEWER.
 */
package dev.ltp.control.token;
