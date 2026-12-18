package io.github.stoicmonkie.campuswari.maintenance;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs {@link MaintenanceService} on a schedule. Exists only when {@code app.maintenance.enabled} is true (the
 * default), so turning it off removes the scheduler entirely rather than just skipping the work.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.maintenance.enabled", havingValue = "true", matchIfMissing = true)
@EnableScheduling
class MaintenanceScheduler {

    private final MaintenanceService maintenance;

    MaintenanceScheduler(MaintenanceService maintenance) {
        this.maintenance = maintenance;
    }

    @Scheduled(cron = "${app.maintenance.cron:" + MaintenanceProperties.DEFAULT_CRON + "}")
    void nightly() {
        maintenance.run();
    }
}
