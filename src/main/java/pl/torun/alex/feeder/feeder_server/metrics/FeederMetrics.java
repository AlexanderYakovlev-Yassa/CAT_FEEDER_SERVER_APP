package pl.torun.alex.feeder.feeder_server.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import pl.torun.alex.feeder.feeder_server.dto.FeederStatusDto;
import pl.torun.alex.feeder.feeder_server.entity.Device;
import pl.torun.alex.feeder.feeder_server.mqtt.MqttService;
import pl.torun.alex.feeder.feeder_server.repository.DeviceRepository;
import pl.torun.alex.feeder.feeder_server.service.CameraRecordingService;
import pl.torun.alex.feeder.feeder_server.service.FeederHealthService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
@Slf4j
public class FeederMetrics {

    private final DeviceRepository deviceRepository;
    private final FeederHealthService feederHealthService;
    private final Optional<MqttService> mqttService;
    private final Optional<CameraRecordingService> cameraRecordingService;

    private final MultiGauge feederOnlineGauge;
    private final MultiGauge feederRssiGauge;
    private final MultiGauge feederUptimeGauge;
    private final MultiGauge feederFreeHeapGauge;
    private final MultiGauge cameraRecordingGauge;
    private final MultiGauge cameraReachableGauge;

    public FeederMetrics(
            MeterRegistry meterRegistry,
            DeviceRepository deviceRepository,
            FeederHealthService feederHealthService,
            Optional<MqttService> mqttService,
            Optional<CameraRecordingService> cameraRecordingService
    ) {
        this.deviceRepository = deviceRepository;
        this.feederHealthService = feederHealthService;
        this.mqttService = mqttService;
        this.cameraRecordingService = cameraRecordingService;

        Gauge.builder("feeder_mqtt_connected", this,
                        m -> m.mqttService.map(MqttService::isConnected).orElse(false) ? 1.0 : 0.0)
                .description("Whether backend MQTT client is connected to broker (1=yes, 0=no)")
                .register(meterRegistry);

        this.feederOnlineGauge = MultiGauge.builder("feeder_online")
                .description("Whether feeder ESP32 device is online (1=online, 0=offline)")
                .register(meterRegistry);

        this.feederRssiGauge = MultiGauge.builder("feeder_rssi_dbm")
                .description("Feeder ESP32 Wi-Fi RSSI in dBm")
                .register(meterRegistry);

        this.feederUptimeGauge = MultiGauge.builder("feeder_uptime_seconds")
                .description("Feeder ESP32 uptime in seconds")
                .register(meterRegistry);

        this.feederFreeHeapGauge = MultiGauge.builder("feeder_free_heap_bytes")
                .description("Feeder ESP32 free heap memory in bytes")
                .register(meterRegistry);

        this.cameraRecordingGauge = MultiGauge.builder("feeder_camera_recording")
                .description("Whether FFmpeg recording is active for camera (1=yes, 0=no)")
                .register(meterRegistry);

        this.cameraReachableGauge = MultiGauge.builder("feeder_camera_reachable")
                .description("Whether camera RTSP port is reachable from backend (1=yes, 0=no)")
                .register(meterRegistry);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        refreshMetrics();
    }

    @Scheduled(fixedRate = 15_000, initialDelay = 5_000)
    public void refreshMetrics() {
        try {
            List<Device> registeredDevices = deviceRepository.findAll();
            List<MultiGauge.Row<?>> onlineRows = new ArrayList<>();
            List<MultiGauge.Row<?>> rssiRows = new ArrayList<>();
            List<MultiGauge.Row<?>> uptimeRows = new ArrayList<>();
            List<MultiGauge.Row<?>> heapRows = new ArrayList<>();

            for (Device device : registeredDevices) {
                String serial = device.getSerialNumber();
                if (serial == null || serial.isBlank()) {
                    continue;
                }
                Tags tags = Tags.of("serial", serial);
                FeederStatusDto status = feederHealthService.getStatus(serial).orElse(null);
                boolean online = status != null && status.isOnline();
                onlineRows.add(MultiGauge.Row.of(tags, online ? 1.0 : 0.0));

                if (status != null) {
                    if (status.getRssi() != null) {
                        rssiRows.add(MultiGauge.Row.of(tags, status.getRssi().doubleValue()));
                    }
                    if (status.getUptimeMs() != null) {
                        uptimeRows.add(MultiGauge.Row.of(tags, status.getUptimeMs() / 1000.0));
                    }
                    if (status.getFreeHeap() != null) {
                        heapRows.add(MultiGauge.Row.of(tags, status.getFreeHeap().doubleValue()));
                    }
                }
            }

            feederOnlineGauge.register(onlineRows, true);
            feederRssiGauge.register(rssiRows, true);
            feederUptimeGauge.register(uptimeRows, true);
            feederFreeHeapGauge.register(heapRows, true);

            cameraRecordingService.ifPresent(recordingService -> {
                List<MultiGauge.Row<?>> recRows = new ArrayList<>();
                for (Map.Entry<String, Boolean> entry : recordingService.getRecordingStatus().entrySet()) {
                    recRows.add(MultiGauge.Row.of(Tags.of("camera", entry.getKey()), Boolean.TRUE.equals(entry.getValue()) ? 1.0 : 0.0));
                }
                cameraRecordingGauge.register(recRows, true);

                List<MultiGauge.Row<?>> reachRows = new ArrayList<>();
                for (Map.Entry<String, Boolean> entry : recordingService.getReachabilityStatus().entrySet()) {
                    reachRows.add(MultiGauge.Row.of(Tags.of("camera", entry.getKey()), Boolean.TRUE.equals(entry.getValue()) ? 1.0 : 0.0));
                }
                cameraReachableGauge.register(reachRows, true);
            });
        } catch (Exception e) {
            log.warn("Failed to refresh feeder Prometheus metrics: {}", e.getMessage());
        }
    }
}
