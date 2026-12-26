package pl.torun.alex.feeder.feeder_server.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pl.torun.alex.feeder.feeder_server.dto.FeedRequestDto;
import pl.torun.alex.feeder.feeder_server.entity.Device;
import pl.torun.alex.feeder.feeder_server.repository.DeviceRepository;
import pl.torun.alex.feeder.feeder_server.service.FeederClientService;
import pl.torun.alex.feeder.feeder_server.service.FeedService;

import java.util.NoSuchElementException;

@Service
@RequiredArgsConstructor
@Slf4j
public class FeedServiceImpl implements FeedService {

    private final DeviceRepository deviceRepository;
    private final FeederClientService feederClientService;

    @Override
    @Transactional(readOnly = true)
    public void feed(FeedRequestDto request, String username, boolean canManageAnyFeeder) {
        Device device = deviceRepository.findBySerialNumber(request.getSerialNumber())
                .orElseThrow(() -> new NoSuchElementException(
                        "Device not found with serial number: " + request.getSerialNumber()));

        if (!canManageAnyFeeder) {
            boolean ownsDevice = device.getUsers() != null && device.getUsers().stream()
                    .anyMatch(u -> username != null && username.equals(u.getUsername()));
            if (!ownsDevice) {
                log.warn("Forbidden manual feed attempt by '{}' on device '{}'", username, device.getSerialNumber());
                throw new AccessDeniedException("User does not have access to device " + device.getSerialNumber());
            }
        }

        log.info("Manual feed triggered by '{}' for device '{}' - amount: {}g",
                username, device.getSerialNumber(), request.getAmountInGrams());

        feederClientService.sendFeedingCommand(device, request.getAmountInGrams());
    }
}

