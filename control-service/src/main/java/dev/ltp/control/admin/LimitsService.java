package dev.ltp.control.admin;

import dev.ltp.control.audit.Audit;
import dev.ltp.control.auth.User;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.config.ApiException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads and changes the run limits (US-22) and the k6 container resources (US-08). Every signed-in user
 * may read them, so the Launch page can show them; only an admin changes them. A change applies to runs
 * started afterwards: a run keeps the limits it was started with.
 */
@Service
public class LimitsService {

    /** The limits with who changed them last; {@code updatedBy == null} means the defaults. */
    public record LimitsView(RunLimits limits, Instant updatedAt, String updatedBy) {}

    private final SettingRepository settings;
    private final UserRepository users;
    private final Audit audit;
    private final Clock clock;

    LimitsService(SettingRepository settings, UserRepository users, Audit audit, Clock clock) {
        this.settings = settings;
        this.users = users;
        this.audit = audit;
        this.clock = clock;
    }

    /** The limits now in force. */
    @Transactional(readOnly = true)
    public RunLimits current() {
        return limits(settings());
    }

    @Transactional(readOnly = true)
    public LimitsView view() {
        return view(settings());
    }

    @Transactional
    public LimitsView update(RunLimits limits, long userId) {
        User user = users.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("Your account no longer exists. Sign in again."));
        List<Setting> all = settings();
        RunLimits before = limits(all);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        all.get(0).change(Integer.toString(limits.maxRps()), user, now);
        all.get(1).change(Integer.toString(limits.maxDurationSec()), user, now);
        all.get(2).change(limits.k6Cpus().toPlainString(), user, now);
        all.get(3).change(Integer.toString(limits.k6MemoryMb()), user, now);
        all.get(4).change(Integer.toString(limits.warmupSec()), user, now);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("maxRps", before.maxRps() + "->" + limits.maxRps());
        details.put("maxDurationSec", before.maxDurationSec() + "->" + limits.maxDurationSec());
        details.put("k6Cpus", before.k6Cpus().toPlainString() + "->" + limits.k6Cpus().toPlainString());
        details.put("k6MemoryMb", before.k6MemoryMb() + "->" + limits.k6MemoryMb());
        details.put("warmupSec", before.warmupSec() + "->" + limits.warmupSec());
        audit.record("limits.changed", user.getLogin(), details);
        return view(all);
    }

    /** max_rps, max_duration_sec, k6_cpu, k6_mem_mb, warmup_sec, in this order. */
    private List<Setting> settings() {
        return List.of(
                setting(SettingKeys.MAX_RPS),
                setting(SettingKeys.MAX_DURATION_SEC),
                setting(SettingKeys.K6_CPU),
                setting(SettingKeys.K6_MEM_MB),
                setting(SettingKeys.WARMUP_SEC));
    }

    private static RunLimits limits(List<Setting> all) {
        return new RunLimits(
                number(all.get(0)), number(all.get(1)), decimal(all.get(2)), number(all.get(3)), number(all.get(4)));
    }

    private static LimitsView view(List<Setting> all) {
        // All are always changed together; the latest change is the one to show
        Setting last = all.stream().max((a, b) -> a.getUpdatedAt().compareTo(b.getUpdatedAt())).orElseThrow();
        String by = last.getUpdatedBy() == null ? null : last.getUpdatedBy().getLogin();
        return new LimitsView(limits(all), last.getUpdatedAt(), by);
    }

    private Setting setting(String key) {
        return settings.findById(key)
                .orElseThrow(() -> new IllegalStateException("Setting '" + key + "' is missing (V1 migration)"));
    }

    private static BigDecimal decimal(Setting setting) {
        try {
            return new BigDecimal(setting.getValue().strip());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Setting '" + setting.getKey() + "' is not a number: " + setting.getValue(), e);
        }
    }

    private static int number(Setting setting) {
        try {
            return Integer.parseInt(setting.getValue().strip());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Setting '" + setting.getKey() + "' is not a number: " + setting.getValue(), e);
        }
    }
}
