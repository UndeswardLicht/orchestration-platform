/**
 * Threshold rules (US-12): how far a run may be from its scenario's baseline, per metric and direction
 * ({@link dev.ltp.control.regression.Rule}, a pure value with its limit and check). The verdicts that apply
 * them follow (US-13, US-14); the baselines they compare with are in {@code baseline} (US-11), which asks
 * {@link dev.ltp.control.regression.RuleService} for the default rules when a first baseline is set.
 */
package dev.ltp.control.regression;
