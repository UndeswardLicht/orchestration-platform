/**
 * Live data (US-09, real-time analytics), in three layers:
 *
 * <ul>
 *   <li><b>Ingestion</b>: worker batches are stored and aggregated as they arrive ({@code metrics}); every
 *       committed change is announced on the live bus, PostgreSQL {@code NOTIFY} ({@link
 *       dev.ltp.control.live.LiveBus}), from the aggregation and from committed entity changes ({@link
 *       dev.ltp.control.live.LiveEntityListener}); each instance listens ({@link
 *       dev.ltp.control.live.LiveListener}).
 *   <li><b>Processing</b>: {@link dev.ltp.control.live.LiveProcessor} reads what changed, keeps the overview's
 *       rolling windows ({@link dev.ltp.control.live.LiveOverview}) and builds the events.
 *   <li><b>Serving</b>: {@link dev.ltp.control.live.LiveHub} holds the open server-sent-event streams with a
 *       bounded queue each; {@link dev.ltp.control.live.LiveController} replays on connect and masks per role.
 * </ul>
 */
package dev.ltp.control.live;
