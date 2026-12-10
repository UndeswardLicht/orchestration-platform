package dev.ltp.control.token;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface ApiTokenRepository extends JpaRepository<ApiToken, Long> {

    /** All tokens of a user, the newest first; revoked and expired ones included. */
    @Query("select t from ApiToken t where t.owner.id = :userId order by t.createdAt desc, t.id desc")
    List<ApiToken> findByOwner(long userId);

    /** The token with this hash and its owner, whatever their state: the caller decides. */
    @Query("select t from ApiToken t join fetch t.owner where t.tokenHash = :tokenHash")
    Optional<ApiToken> findByHash(String tokenHash);

    /** The user's tokens that are not revoked (expired ones included, so they cannot come back). */
    @Query("select t from ApiToken t where t.owner.id = :userId and t.revokedAt is null")
    List<ApiToken> findUnrevokedByOwner(long userId);

    /**
     * Records a use at most once a minute ({@code before} = now minus one minute), so a busy pipeline does not
     * write on every call. Returns the number of rows changed (0 or 1).
     */
    @Modifying
    @Query("""
            update ApiToken t set t.lastUsedAt = :now
            where t.id = :id and (t.lastUsedAt is null or t.lastUsedAt < :before)""")
    int touch(long id, Instant now, Instant before);
}
