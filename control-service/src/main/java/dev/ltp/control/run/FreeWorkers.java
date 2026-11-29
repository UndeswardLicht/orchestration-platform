package dev.ltp.control.run;

import dev.ltp.control.worker.Worker;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.stereotype.Repository;

/**
 * Workers a new run may use: ONLINE and without an ASSIGNED or RUNNING segment (US-03). BUSY, LOST and
 * OFFLINE workers never count. A run also needs workers whose host has at least the CPUs and memory its
 * k6 containers get (US-08), as reported on registration; Docker refuses a larger limit.
 */
@Repository
class FreeWorkers {

    private static final String FREE = """
            from workers w
            where w.status = 'ONLINE'
              and not exists (select 1 from run_segments s
                              where s.worker_id = w.id and s.status in ('ASSIGNED', 'RUNNING'))""";

    private static final String BIG_ENOUGH = " and w.cpus >= :cpus and w.mem_mb >= :memMb";

    private final EntityManager em;

    FreeWorkers(EntityManager em) {
        this.em = em;
    }

    /**
     * Locks up to {@code count} free workers until the transaction ends, oldest registration first.
     * Workers that a concurrent start has locked are skipped, so two starts never wait for each other;
     * the partial unique index on {@code run_segments} stops the rare case where both still pick the same
     * worker.
     */
    @SuppressWarnings("unchecked")
    List<Worker> lock(int count, BigDecimal k6Cpus, int k6MemoryMb) {
        return em.createNativeQuery(
                        "select w.* " + FREE + BIG_ENOUGH + " order by w.id limit :count for update of w skip locked",
                        Worker.class)
                .setParameter("count", count)
                .setParameter("cpus", k6Cpus)
                .setParameter("memMb", k6MemoryMb)
                .getResultList();
    }

    /** All free workers, whatever their size. */
    long count() {
        return ((Number) em.createNativeQuery("select count(*) " + FREE).getSingleResult()).longValue();
    }

    /** Free workers that can give k6 these resources. */
    long countBigEnough(BigDecimal k6Cpus, int k6MemoryMb) {
        return ((Number) em.createNativeQuery("select count(*) " + FREE + BIG_ENOUGH)
                        .setParameter("cpus", k6Cpus)
                        .setParameter("memMb", k6MemoryMb)
                        .getSingleResult())
                .longValue();
    }
}
