package dev.ltp.control.run;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RunSegmentRepository extends JpaRepository<RunSegment, Long> {

    @Query("select s from RunSegment s join fetch s.worker where s.run.id = :runId order by s.idx")
    List<RunSegment> findByRunId(long runId);

    /** Run of a segment, read without loading the segment (it is loaded after the run lock). */
    @Query("select s.run.id from RunSegment s where s.id = :segmentId")
    Optional<Long> findRunIdById(long segmentId);

    /** Runs in which the worker holds an ASSIGNED or RUNNING segment (at most one, see V2). */
    @Query("""
            select s.run.id from RunSegment s
            where s.worker.id = :workerId
              and s.status in (dev.ltp.control.run.SegmentStatus.ASSIGNED, dev.ltp.control.run.SegmentStatus.RUNNING)""")
    List<Long> findActiveRunIdsOfWorker(long workerId);

    /**
     * Runs with an active segment on a worker that is LOST or OFFLINE. Until reassignment exists (US-07)
     * such a run fails.
     */
    @Query("""
            select distinct s.run.id from RunSegment s
            where s.status in (dev.ltp.control.run.SegmentStatus.ASSIGNED, dev.ltp.control.run.SegmentStatus.RUNNING)
              and s.worker.status in (dev.ltp.control.worker.WorkerStatus.LOST, dev.ltp.control.worker.WorkerStatus.OFFLINE)""")
    List<Long> findActiveRunIdsOnGoneWorkers();

    /**
     * Whether the worker holds an active segment of a run of this scenario version: only then may it load
     * the script.
     */
    @Query("""
            select count(s) > 0 from RunSegment s
            where s.worker.id = :workerId and s.run.scenarioVersion.id = :versionId
              and s.status in (dev.ltp.control.run.SegmentStatus.ASSIGNED, dev.ltp.control.run.SegmentStatus.RUNNING)""")
    boolean workerNeedsVersion(long workerId, long versionId);
}
