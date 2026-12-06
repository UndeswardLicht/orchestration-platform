package dev.ltp.control.live;

import dev.ltp.control.run.Run;
import dev.ltp.control.run.RunSegment;
import dev.ltp.control.worker.Worker;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManagerFactory;
import java.util.Arrays;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.PostCommitInsertEventListener;
import org.hibernate.event.spi.PostCommitUpdateEventListener;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.persister.entity.EntityPersister;
import org.springframework.stereotype.Component;

/**
 * Turns committed changes of runs, segments and workers into live signals (US-09), whichever code made them:
 * starting, the coordinator, the watchdog, cancel, reassignment, registration and heartbeats. Hibernate
 * calls it after the commit, so a signal never announces data that is not visible yet, and a rolled-back
 * change announces nothing.
 *
 * <p>A worker's heartbeat updates its row every 2 s; only a change of its status is announced. Bulk updates
 * bypass this listener ({@code HeartbeatMonitor} announces its own).
 */
@Component
class LiveEntityListener implements PostCommitInsertEventListener, PostCommitUpdateEventListener {

    private final EntityManagerFactory entityManagerFactory;
    private final LiveBus bus;

    LiveEntityListener(EntityManagerFactory entityManagerFactory, LiveBus bus) {
        this.entityManagerFactory = entityManagerFactory;
        this.bus = bus;
    }

    @PostConstruct
    void register() {
        EventListenerRegistry registry = entityManagerFactory
                .unwrap(SessionFactoryImplementor.class)
                .getServiceRegistry()
                .requireService(EventListenerRegistry.class);
        registry.appendListeners(EventType.POST_COMMIT_INSERT, this);
        registry.appendListeners(EventType.POST_COMMIT_UPDATE, this);
    }

    @Override
    public boolean requiresPostCommitHandling(EntityPersister persister) {
        Class<?> type = persister.getMappedClass();
        return type == Run.class || type == RunSegment.class || type == Worker.class;
    }

    @Override
    public void onPostInsert(PostInsertEvent event) {
        signal(event.getEntity(), true);
    }

    @Override
    public void onPostUpdate(PostUpdateEvent event) {
        signal(event.getEntity(), !(event.getEntity() instanceof Worker) || statusChanged(event));
    }

    @Override
    public void onPostInsertCommitFailed(PostInsertEvent event) {
        // Rolled back: nothing to announce
    }

    @Override
    public void onPostUpdateCommitFailed(PostUpdateEvent event) {
        // Rolled back: nothing to announce
    }

    private void signal(Object entity, boolean relevant) {
        if (!relevant) {
            return;
        }
        switch (entity) {
            case Run run -> bus.send(LiveSignal.run(run.getId()));
            case RunSegment segment -> bus.send(LiveSignal.run(segment.getRun().getId()));
            case Worker ignored -> bus.send(LiveSignal.workers());
            default -> {}
        }
    }

    private static boolean statusChanged(PostUpdateEvent event) {
        int[] dirty = event.getDirtyProperties();
        if (dirty == null) {
            return true;
        }
        String[] names = event.getPersister().getPropertyNames();
        return Arrays.stream(dirty).anyMatch(index -> "status".equals(names[index]));
    }
}
