/**
 * Baselines (US-11): the known good run of a scenario that later runs are compared with. One active baseline
 * per scenario; setting another run replaces it and keeps the old one as history. The threshold rules that
 * use the baseline are in {@code regression} (US-12); a scenario without rules gets the default ones with
 * its baseline, in the same transaction. Verdicts follow (US-13, US-14).
 */
package dev.ltp.control.baseline;
