package dev.ltp.control.admin;

import dev.ltp.control.auth.User;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.config.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads and changes the run limits (US-22). Every signed-in user may read them, so the Launch page can
 * show them; only an admin changes them. A change applies to runs started afterwards: a run keeps the
 * limits it was started with.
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
        return new RunLimits(number(setting(SettingKeys.MAX_RPS)), number(setting(SettingKeys.MAX_DURATION_SEC)));
    }

    @Transactional(readOnly = true)
    public LimitsView view() {
        return view(setting(SettingKeys.MAX_RPS), setting(SettingKeys.MAX_DURATION_SEC));
    }

    @Transactional
    public LimitsView update(RunLimits limits, long userId) {
        User user = users.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("Your account no longer exists. Sign in again."));
        Setting rps = setting(SettingKeys.MAX_RPS);
        Setting duration = setting(SettingKeys.MAX_DURATION_SEC);
        RunLimits before = new RunLimits(number(rps), number(duration));
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        rps.change(Integer.toString(limits.maxRps()), user, now);
        duration.change(Integer.toString(limits.maxDurationSec()), user, now);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("maxRps", before.maxRps() + "->" + limits.maxRps());
        details.put("maxDurationSec", before.maxDurationSec() + "->" + limits.maxDurationSec());
        audit.record("limits.changed", user.getLogin(), details);
        return view(rps, duration);
    }

    private static LimitsView view(Setting rps, Setting duration) {
        // Both are always changed together; the later change is the one to show
        Setting last = List.of(rps, duration).stream()
                .max((a, b) -> a.getUpdatedAt().compareTo(b.getUpdatedAt()))
                .orElseThrow();
        String by = last.getUpdatedBy() == null ? null : last.getUpdatedBy().getLogin();
        return new LimitsView(new RunLimits(number(rps), number(duration)), last.getUpdatedAt(), by);
    }

    private Setting setting(String key) {
        return settings.findById(key)
                .orElseThrow(() -> new IllegalStateException("Setting '" + key + "' is missing (V1 migration)"));
    }

    private static int number(Setting setting) {
        try {
            return Integer.parseInt(setting.getValue().strip());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Setting '" + setting.getKey() + "' is not a number: " + setting.getValue(), e);
        }
    }
}
