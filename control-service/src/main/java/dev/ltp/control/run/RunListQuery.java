package dev.ltp.control.run;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

/**
 * Reads one page of the run list with the filters of a {@link RunFilter}, newest first (US-03, US-18). Only the
 * filters that are set become part of the query, so each combination uses its own index (V2, V17): the history of
 * a scenario reads its versions' runs through {@code runs (scenario_version_id, created_at DESC)} or, with a
 * verdict, {@code runs (scenario_version_id, verdict, created_at DESC)}.
 *
 * <p>The page loads each run with its version, scenario and users in the same query (no query per run); the total
 * comes from a count with the same conditions.
 */
@Component
class RunListQuery {

    private final EntityManager em;

    RunListQuery(EntityManager em) {
        this.em = em;
    }

    Page<Run> page(RunFilter filter, int page, int size) {
        List<String> where = new ArrayList<>();
        Map<String, Object> params = new LinkedHashMap<>();
        if (filter.scenarioId() != null) {
            where.add("v.scenario.id = :scenarioId");
            params.put("scenarioId", filter.scenarioId());
        }
        if (filter.status() != null) {
            where.add("r.status = :status");
            params.put("status", filter.status());
        }
        if (filter.verdict() != null) {
            where.add("r.verdict = :verdict");
            params.put("verdict", filter.verdict());
        }
        if (filter.from() != null) {
            where.add("r.createdAt >= :from");
            params.put("from", filter.from());
        }
        if (filter.to() != null) {
            where.add("r.createdAt < :to");
            params.put("to", filter.to());
        }
        String condition = where.isEmpty() ? "" : " where " + String.join(" and ", where);

        TypedQuery<Run> select = em.createQuery("""
                select r from Run r
                join fetch r.scenarioVersion v join fetch v.scenario join fetch r.startedBy
                left join fetch r.cancelledBy""" + condition + " order by r.createdAt desc, r.id desc", Run.class);
        TypedQuery<Long> count = em.createQuery("select count(r) from Run r join r.scenarioVersion v" + condition, Long.class);
        params.forEach((name, value) -> {
            select.setParameter(name, value);
            count.setParameter(name, value);
        });
        List<Run> items = select.setFirstResult(Math.multiplyExact(page, size)).setMaxResults(size).getResultList();
        return new PageImpl<>(items, PageRequest.of(page, size), count.getSingleResult());
    }
}
