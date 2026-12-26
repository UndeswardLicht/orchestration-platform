package dev.ltp.control.run;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface RunRepository extends JpaRepository<Run, Long> {

    /**
     * Loads the run and locks its row until the transaction ends. Every status change of a run or its
     * segments takes this lock first, so heartbeats, finish reports and the watchdog take turns.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Run r where r.id = :id")
    Optional<Run> lockById(long id);

    /** The QUEUED and RUNNING runs against a target, locked like {@link #lockById}, always in the same order. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select r from Run r
            where r.targetId = :targetId and r.status in (dev.ltp.control.run.RunStatus.QUEUED, dev.ltp.control.run.RunStatus.RUNNING)
            order by r.id""")
    List<Run> lockStoppableOfTarget(long targetId);

    /** Whether the run was cancelled by the deletion of its target (DEF-14): both have the same time. */
    @Query("""
            select count(r) > 0 from Run r join Target t on t.id = r.targetId
            where r.id = :id and r.cancelRequestedAt = t.deletedAt""")
    boolean isCancelledWithTarget(long id);

    @Query("""
            select r from Run r
            join fetch r.scenarioVersion v join fetch v.scenario join fetch r.startedBy
            left join fetch r.cancelledBy
            where r.id = :id""")
    Optional<Run> findDetailsById(long id);

    @Query("select r.id from Run r where r.status = dev.ltp.control.run.RunStatus.QUEUED and r.createdAt < :cutoff")
    List<Long> findQueuedCreatedBefore(Instant cutoff);

    /** CANCELLING runs whose Cancel is older than {@code cutoff} (US-04). */
    @Query("select r.id from Run r where r.status = dev.ltp.control.run.RunStatus.CANCELLING and r.cancelRequestedAt < :cutoff")
    List<Long> findCancellingRequestedBefore(Instant cutoff);

    @Query("select r from Run r where r.status = dev.ltp.control.run.RunStatus.RUNNING")
    List<Run> findRunning();
}
