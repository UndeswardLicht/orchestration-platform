package dev.ltp.control.audit;

import dev.ltp.control.config.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Reads the audit log for admins: filtered, newest first, in pages. */
@Service
public class AuditQuery {

    public static final int MAX_PAGE_SIZE = 200;

    private static final TypeReference<LinkedHashMap<String, Object>> DETAILS = new TypeReference<>() {};

    /**
     * Filters; every one is optional.
     *
     * @param action exact action, e.g. {@code run.refused}
     * @param actor exact login, ignoring case
     * @param from entries at or after this time
     * @param to entries before this time
     */
    public record Filter(String action, String actor, Instant from, Instant to) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;

    AuditQuery(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public AuditPage list(Filter filter, int page, int size) {
        if (page < 0) {
            throw ApiException.badRequest("page", "must be at least 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw ApiException.badRequest("size", "must be between 1 and " + MAX_PAGE_SIZE);
        }
        if (filter.from() != null && filter.to() != null && !filter.from().isBefore(filter.to())) {
            throw ApiException.badRequest("to", "must be after 'from'");
        }
        List<String> where = new ArrayList<>();
        Map<String, Object> params = new LinkedHashMap<>();
        if (blankToNull(filter.action()) != null) {
            where.add("action = :action");
            params.put("action", filter.action().strip());
        }
        if (blankToNull(filter.actor()) != null) {
            where.add("lower(actor) = :actor");
            params.put("actor", filter.actor().strip().toLowerCase(Locale.ROOT));
        }
        if (filter.from() != null) {
            where.add("at >= :from");
            params.put("from", Timestamp.from(filter.from()));
        }
        if (filter.to() != null) {
            where.add("at < :to");
            params.put("to", Timestamp.from(filter.to()));
        }
        String condition = where.isEmpty() ? "" : " where " + String.join(" and ", where);

        long total = jdbc.sql("select count(*) from audit_log" + condition)
                .params(params)
                .query(Long.class)
                .single();
        List<AuditEntry> items = jdbc.sql("select id, at, action, actor_kind, actor, ip, details::text as details"
                        + " from audit_log" + condition + " order by at desc, id desc limit :limit offset :offset")
                .params(params)
                .param("limit", size)
                .param("offset", (long) page * size)
                .query(this::entry)
                .list();
        return new AuditPage(items, page, size, total);
    }

    /** Every action that has entries, alphabetically (for the filter of the audit page). */
    @Transactional(readOnly = true)
    public List<String> actions() {
        return jdbc.sql("select distinct action from audit_log order by action").query(String.class).list();
    }

    private AuditEntry entry(ResultSet row, int rowNumber) throws SQLException {
        return new AuditEntry(
                row.getLong("id"),
                row.getTimestamp("at").toInstant(),
                row.getString("action"),
                Audit.ActorKind.valueOf(row.getString("actor_kind")),
                row.getString("actor"),
                row.getString("ip"),
                json.readValue(row.getString("details"), DETAILS));
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }
}
