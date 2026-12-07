package dev.ltp.control.target;

import dev.ltp.control.auth.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;

/**
 * A host whose owner proves control of it (US-21, table {@code targets}, V11). A run may target the host
 * once it is verified. Verification is never withdrawn (decision D13): a later failed check only records
 * its error. A target is deleted by marking it, so the runs that used it keep their reference.
 */
@Entity
@Table(name = "targets")
public class Target {

    /** {@code targets.last_error} is {@code varchar(500)}. */
    static final int MAX_ERROR = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 253, updatable = false)
    private String host;

    @Column(nullable = false, length = 43, updatable = false)
    private String token;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by", nullable = false, updatable = false)
    private User createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "verified_by_method", length = 8)
    private VerificationMethod verifiedByMethod;

    @Column(name = "last_check_at")
    private Instant lastCheckAt;

    @Column(name = "last_error", length = MAX_ERROR)
    private String lastError;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "deleted_by")
    private User deletedBy;

    protected Target() {}

    Target(String host, String token, User createdBy, Instant now) {
        this.host = Objects.requireNonNull(host);
        this.token = Objects.requireNonNull(token);
        this.createdBy = Objects.requireNonNull(createdBy);
        this.createdAt = Objects.requireNonNull(now);
    }

    /** A check found the token. The first success verifies the target; later ones only refresh the check time. */
    void passed(VerificationMethod method, Instant now) {
        lastCheckAt = now;
        lastError = null;
        if (verifiedAt == null) {
            verifiedAt = now;
            verifiedByMethod = Objects.requireNonNull(method);
        }
    }

    /** A check did not find the token. A verified target stays verified (D13). */
    void failed(String error, Instant now) {
        lastCheckAt = now;
        lastError = error.length() > MAX_ERROR ? error.substring(0, MAX_ERROR - 3) + "..." : error;
    }

    void delete(User by, Instant now) {
        deletedAt = Objects.requireNonNull(now);
        deletedBy = Objects.requireNonNull(by);
    }

    public Long getId() {
        return id;
    }

    public String getHost() {
        return host;
    }

    String getToken() {
        return token;
    }

    User getCreatedBy() {
        return createdBy;
    }

    Instant getCreatedAt() {
        return createdAt;
    }

    public boolean isVerified() {
        return verifiedAt != null;
    }

    Instant getVerifiedAt() {
        return verifiedAt;
    }

    VerificationMethod getVerifiedByMethod() {
        return verifiedByMethod;
    }

    Instant getLastCheckAt() {
        return lastCheckAt;
    }

    String getLastError() {
        return lastError;
    }

    boolean isDeleted() {
        return deletedAt != null;
    }
}
