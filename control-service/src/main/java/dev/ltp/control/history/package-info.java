/**
 * Compare two runs (US-19) and the p95 trend of a scenario (US-20). The run history with filters (US-18) is the run
 * list of the run package.
 *
 * <p>{@link dev.ltp.control.history.RunComparison} and {@link dev.ltp.control.history.Trend} are the answers and the
 * whole decisions: pure functions of stored summaries. {@link dev.ltp.control.history.RunComparisonService} reads two
 * runs through the run package and refuses what cannot be compared; {@link dev.ltp.control.history.TrendService} reads
 * the last runs in one query. Nothing is stored.
 */
package dev.ltp.control.history;
