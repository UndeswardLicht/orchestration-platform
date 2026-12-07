/**
 * Target ownership verification (US-21): a host may be load-tested only after its owner proved control of
 * it, by publishing a platform-issued token as a file on the host (HTTPS on 443, then HTTP on 80) or as a
 * DNS TXT record. Ownership is per exact host; verification does not expire (decision D13).
 */
package dev.ltp.control.target;
