package dev.ltp.control.run;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface SegmentAttemptRepository extends JpaRepository<SegmentAttempt, SegmentAttempt.Key> {

    /** Earlier attempts of the run's segments, oldest first within each segment. */
    @Query("""
            select a from SegmentAttempt a join fetch a.worker
            where a.runSegmentId in (select s.id from RunSegment s where s.run.id = :runId)
            order by a.runSegmentId, a.attempt""")
    List<SegmentAttempt> findByRunId(long runId);

    /** Whether the worker ran this attempt of the segment before it was reissued. */
    @Query("""
            select count(a) > 0 from SegmentAttempt a
            where a.runSegmentId = :segmentId and a.attempt = :attempt and a.worker.id = :workerId""")
    boolean ranBefore(long segmentId, int attempt, long workerId);
}
