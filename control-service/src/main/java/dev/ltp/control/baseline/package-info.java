/**
 * Baselines (US-11): the known good run of a scenario that later runs are compared with. One active baseline
 * per scenario; setting another run replaces it and keeps the old one as history. Threshold rules and
 * verdicts that use the baseline follow in {@code regression} (US-12 – US-14).
 */
package dev.ltp.control.baseline;
