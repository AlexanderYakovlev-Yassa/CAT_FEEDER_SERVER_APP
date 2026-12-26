package pl.torun.alex.feeder.feeder_server.service.impl;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import pl.torun.alex.feeder.feeder_server.entity.DailyScheduler;
import pl.torun.alex.feeder.feeder_server.entity.Device;
import pl.torun.alex.feeder.feeder_server.entity.FeedingMetadata;
import pl.torun.alex.feeder.feeder_server.repository.DailySchedulerRepository;
import pl.torun.alex.feeder.feeder_server.repository.DeviceRepository;
import pl.torun.alex.feeder.feeder_server.repository.DeviceSuspensionRepository;
import pl.torun.alex.feeder.feeder_server.service.FeederClientService;
import pl.torun.alex.feeder.feeder_server.service.MainScheduleService;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

@Service
@Slf4j
public class MainScheduleServiceImpl implements MainScheduleService {

    private final DeviceRepository deviceRepository;
    private final DailySchedulerRepository dailySchedulerRepository;
    private final FeederClientService feederClientService;
    private final ThreadPoolTaskScheduler taskScheduler;

    /**
     * Injected directly to avoid a circular dependency.
     *
     * The cycle would be:
     *   MainScheduleServiceImpl → DeviceSuspensionService
     *   DeviceSuspensionServiceImpl → MainScheduleService   ← back to start
     *
     * The suspension check is a single DB query, so the repository is the right
     * dependency here — the full service layer is not needed.
     */
    private final DeviceSuspensionRepository deviceSuspensionRepository;
    private final TransactionTemplate readOnlyTxTemplate;
    private final ZoneId scheduleZone;

    private final Object scheduleLock = new Object();
    private final Map<Long, DailyScheduler> schedulerServiceMap = new ConcurrentHashMap<>();
    private final Map<String, ScheduledFuture<?>> scheduledTasks = new ConcurrentHashMap<>();

    @Autowired
    public MainScheduleServiceImpl(
            DeviceRepository deviceRepository,
            DailySchedulerRepository dailySchedulerRepository,
            FeederClientService feederClientService,
            ThreadPoolTaskScheduler taskScheduler,
            DeviceSuspensionRepository deviceSuspensionRepository,
            PlatformTransactionManager transactionManager,
            @Value("${app.timezone:Europe/Warsaw}") String timezone
    ) {
        this.deviceRepository = deviceRepository;
        this.dailySchedulerRepository = dailySchedulerRepository;
        this.feederClientService = feederClientService;
        this.taskScheduler = taskScheduler;
        this.deviceSuspensionRepository = deviceSuspensionRepository;
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setReadOnly(true);
        this.readOnlyTxTemplate = tx;
        this.scheduleZone = ZoneId.of(timezone);
    }

    MainScheduleServiceImpl(
            DeviceRepository deviceRepository,
            DailySchedulerRepository dailySchedulerRepository,
            FeederClientService feederClientService,
            ThreadPoolTaskScheduler taskScheduler,
            DeviceSuspensionRepository deviceSuspensionRepository,
            ZoneId scheduleZone
    ) {
        this.deviceRepository = deviceRepository;
        this.dailySchedulerRepository = dailySchedulerRepository;
        this.feederClientService = feederClientService;
        this.taskScheduler = taskScheduler;
        this.deviceSuspensionRepository = deviceSuspensionRepository;
        this.readOnlyTxTemplate = null;
        this.scheduleZone = scheduleZone;
    }

    @Override
    @PostConstruct
    public void init() {
        log.info("Initializing feeding schedules (timezone={})...", scheduleZone);
        synchronized (scheduleLock) {
            loadAndScheduleAll();
        }
    }

    @Override
    public void reschedule() {
        log.info("Rescheduling all feedings due to schedule change...");
        synchronized (scheduleLock) {
            cancelAllScheduledTasks();
            loadAndScheduleAll();
        }
    }

    @Scheduled(cron = "0 0 0 * * ?", zone = "${app.timezone:Europe/Warsaw}")
    public void rescheduleDaily() {
        log.info("Rescheduling all feedings for new day (timezone={})...", scheduleZone);
        synchronized (scheduleLock) {
            cancelAllScheduledTasks();
            loadAndScheduleAll();
        }
    }

    public void loadAndScheduleAll() {
        Runnable action = this::loadAndScheduleAllInternal;
        if (readOnlyTxTemplate != null) {
            readOnlyTxTemplate.executeWithoutResult(status -> action.run());
        } else {
            action.run();
        }
    }

    private void loadAndScheduleAllInternal() {
        schedulerServiceMap.clear();

        List<Device> devices = deviceRepository.findAll();
        LocalDate today = LocalDate.now(scheduleZone);

        for (Device device : devices) {
            Optional<DailyScheduler> schedulerOptional = dailySchedulerRepository.findByDeviceAndActiveTrue(device);
            if (schedulerOptional.isPresent()) {
                DailyScheduler scheduler = schedulerOptional.get();

                // Eagerly copy feedingMetadata within the read-only transaction
                List<FeedingMetadata> feedingMetadata = scheduler.getFeedingMetadata() != null
                        ? new ArrayList<>(scheduler.getFeedingMetadata())
                        : List.of();

                if (feedingMetadata.isEmpty()) {
                    log.warn("No feeding times configured for device: {}", device.getName());
                    continue;
                }

                schedulerServiceMap.put(device.getId(), scheduler);
                log.info("Loaded scheduler for device: {} with {} feeding times",
                        device.getName(), feedingMetadata.size());

                for (FeedingMetadata metadata : feedingMetadata) {
                    scheduleFeedingTask(device, metadata, today);
                }

                // Notify device that schedule has been initialized
                feederClientService.sendScheduleBeenInitCommand(device);
            } else {
                log.warn("No active scheduler found for device: {}", device.getName());
            }
        }
    }

    private void scheduleFeedingTask(Device device, FeedingMetadata metadata, LocalDate date) {
        LocalDateTime scheduledDateTime = LocalDateTime.of(date, metadata.getFeedingTime());
        LocalDateTime now = LocalDateTime.now(scheduleZone);

        // Only schedule if the time hasn't passed yet today
        if (scheduledDateTime.isAfter(now)) {
            Instant scheduledInstant = scheduledDateTime.atZone(scheduleZone).toInstant();

            String taskKey = device.getId() + ":" + metadata.getFeedingTime();

            ScheduledFuture<?> scheduledTask = taskScheduler.schedule(
                    () -> executeFeedingTask(device, metadata, scheduledInstant),
                    scheduledInstant
            );

            if (scheduledTask != null) {
                scheduledTasks.put(taskKey, scheduledTask);
            }

            log.info("Scheduled feeding for device '{}' at {} ({}) for {}g",
                    device.getName(), metadata.getFeedingTime(), scheduleZone, metadata.getAmountInGrams());
        } else {
            log.debug("Skipping past feeding time {} for device '{}'",
                    metadata.getFeedingTime(), device.getName());
        }
    }

    void executeFeedingTask(Device device, FeedingMetadata metadata, Instant scheduledTime) {
        try {
            // Check whether the device has an active suspension at the scheduled moment of the task.
            // Using the scheduled time instead of Instant.now() prevents scheduler latency/lag
            // from causing active suspensions (especially zero-length/instant suspensions) to be missed.
            // The repository is used directly here instead of the service to avoid a
            // circular bean dependency (MainScheduleService ↔ DeviceSuspensionService).
            if (deviceSuspensionRepository.existsActiveSuspension(device.getId(), scheduledTime)) {
                log.warn("Skipping feeding for device '{}' – device is currently suspended at scheduled time {}.",
                        device.getName(), scheduledTime);
                return;
            }

            // Refresh device from DB so recent calibration updates are always respected
            Device effectiveDevice = deviceRepository.findById(device.getId()).orElse(device);

            log.info("Executing scheduled feeding for device '{}' - amount: {}g",
                    effectiveDevice.getName(), metadata.getAmountInGrams());
            feederClientService.sendFeedingCommand(effectiveDevice, metadata.getAmountInGrams());
        } catch (Exception e) {
            log.error("Error executing feeding task for device '{}': {}",
                    device.getName(), e.getMessage(), e);
        }
    }

    private void cancelAllScheduledTasks() {
        log.info("Cancelling all scheduled tasks...");
        scheduledTasks.values().forEach(task -> {
            if (task != null && !task.isDone()) {
                task.cancel(false);
            }
        });
        scheduledTasks.clear();
    }
}
