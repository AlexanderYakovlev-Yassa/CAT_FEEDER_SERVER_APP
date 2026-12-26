package pl.torun.alex.feeder.feeder_server.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import pl.torun.alex.feeder.feeder_server.entity.Device;
import pl.torun.alex.feeder.feeder_server.mqtt.MqttService;
import pl.torun.alex.feeder.feeder_server.service.FeederClientService;

@Service
@RequiredArgsConstructor
@Slf4j
public class FeederClientServiceImpl implements FeederClientService {

    private static final int MIN_FEED_DURATION_MS = 100;
    private static final int MAX_FEED_DURATION_MS = 30_000;

    private final MqttService mqttService;

    @Override
    public void sendFeedingCommand(Device device, Integer amountInGrams) {
        if (amountInGrams == null || amountInGrams < 1 || amountInGrams > 200) {
            throw new IllegalArgumentException("Invalid feeding amount in grams: " + amountInGrams);
        }
        Float consumption = device.getFeedConsumption();
        if (consumption == null || !Float.isFinite(consumption) || consumption <= 0.0f) {
            throw new IllegalStateException(
                    "Device " + device.getSerialNumber() + " has invalid feedConsumption: " + consumption);
        }

        String topic = "catfeeder/" + device.getSerialNumber() + "/command";
        // command: FEED:5000 (for 5 seconds)
        long rawDurationMs = Math.round((amountInGrams / (double) consumption) * 1000.0);
        int durationMs = (int) Math.max(MIN_FEED_DURATION_MS, Math.min(MAX_FEED_DURATION_MS, rawDurationMs));
        String payload = String.format("FEED:%d", durationMs);

        log.info("Sending feeding command to device {} - amount: {}g ({}ms)",
                device.getSerialNumber(), amountInGrams, durationMs);
        mqttService.publish(topic, payload, 1, false);
    }

    @Override
    public void sendScheduleBeenInitCommand(Device device) {
        String topic = "catfeeder/" + device.getSerialNumber() + "/command";
        String payload = "SCHEDULE_INIT";

        log.info("Sending schedule initialized notification to device {}", device.getSerialNumber());
        mqttService.publish(topic, payload, 1, false);
    }

    @Override
    public void sendCalibrationCommand(Device device, int durationMs) {
        String topic = "catfeeder/" + device.getSerialNumber() + "/command";
        String payload = String.format("FEED:%d", durationMs);

        log.info("Sending calibration command to device {} - duration: {}ms", device.getSerialNumber(), durationMs);
        mqttService.publish(topic, payload, 1, false);
    }
}
