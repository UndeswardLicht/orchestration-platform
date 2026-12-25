/**
 * Compare two runs (US-19), later the trend (US-20). The run history with filters (US-18) is the run list of the run
 * package.
 *
 * <p>{@link dev.ltp.control.history.RunComparison} is the answer and the whole decision: a pure function of two runs,
 * their stored summaries and their seconds. {@link dev.ltp.control.history.RunComparisonService} reads both through
 * the run package and refuses what cannot be compared. Nothing is stored.
 */
package dev.ltp.control.history;
