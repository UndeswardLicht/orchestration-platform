package dev.ltp.control.target;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface TargetRepository extends JpaRepository<Target, Long> {

    /** Live (not deleted) targets with their creators, ordered by host. */
    @Query("select t from Target t join fetch t.createdBy where t.deletedAt is null order by t.host")
    List<Target> findAllLive();

    @Query("select t from Target t join fetch t.createdBy where t.id = :id and t.deletedAt is null")
    Optional<Target> findLive(long id);

    @Query("select t from Target t where t.host = :host and t.deletedAt is null")
    Optional<Target> findLiveByHost(String host);

    /**
     * The live target of a host, share-locked until the end of the transaction ({@code FOR SHARE}): a run
     * start holds it, so a delete or a check of the same target waits until the run is saved.
     */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select t from Target t where t.host = :host and t.deletedAt is null")
    Optional<Target> shareLiveByHost(String host);

    /** The target, locked for writing ({@code FOR UPDATE}): checks and deletes of one target take turns. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Target t where t.id = :id")
    Optional<Target> lockById(long id);
}
