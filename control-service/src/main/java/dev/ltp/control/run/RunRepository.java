package dev.ltp.control.run;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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

    /** The run list (US-03), newest first, optionally of one status. */
    @Query(
            value = """
                    select r from Run r
                    join fetch r.scenarioVersion v join fetch v.scenario join fetch r.startedBy
                    left join fetch r.cancelledBy
                    where :status is null or r.status = :status
                    order by r.createdAt desc, r.id desc""",
            countQuery = "select count(r) from Run r where :status is null or r.status = :status")
    Page<Run> findPage(RunStatus status, Pageable pageable);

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
