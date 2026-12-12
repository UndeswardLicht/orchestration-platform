/**
 * Threshold rules (US-12) and verdicts (US-13).
 *
 * <p>A rule says how far a run may be from its scenario's baseline, per metric and direction
 * ({@link dev.ltp.control.regression.Rule}, a pure value with its limit and check). The baselines the rules
 * compare with are in {@code baseline} (US-11), which asks {@link dev.ltp.control.regression.RuleService} for
 * the default rules when a first baseline is set.
 *
 * <p>Every run that ends gets one verdict. {@link dev.ltp.control.regression.VerdictWatch} looks every 0.5 s
 * for ended runs whose verdict is still PENDING. {@link dev.ltp.control.regression.VerdictService} reads the
 * run's summary, the active baseline and the rules, lets the pure
 * {@link dev.ltp.control.regression.RegressionDetector} decide, and stores the verdict with one result per rule
 * in the same transaction. The verdict is computed once (insert-only tables, set-once {@code runs.verdict});
 * a rule, baseline or summary changed later does not change it. This package reads runs with plain SQL and
 * never uses the {@code run} package, which shows the verdict on its DTOs.
 */
package dev.ltp.control.regression;
