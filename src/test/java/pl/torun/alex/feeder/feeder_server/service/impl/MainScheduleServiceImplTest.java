package pl.torun.alex.feeder.feeder_server.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.util.ReflectionTestUtils;
import pl.torun.alex.feeder.feeder_server.dto.ConfirmCalibrationRequestDto;
import pl.torun.alex.feeder.feeder_server.dto.StartCalibrationRequestDto;
import pl.torun.alex.feeder.feeder_server.dto.StartCalibrationResponseDto;
import pl.torun.alex.feeder.feeder_server.dto.SubmitAttemptRequestDto;
import pl.torun.alex.feeder.feeder_server.entity.Device;
import pl.torun.alex.feeder.feeder_server.entity.FeedingMetadata;
import pl.torun.alex.feeder.feeder_server.repository.DailySchedulerRepository;
import pl.torun.alex.feeder.feeder_server.repository.DeviceRepository;
import pl.torun.alex.feeder.feeder_server.repository.DeviceSuspensionRepository;
import pl.torun.alex.feeder.feeder_server.service.FeederClientService;
import pl.torun.alex.feeder.feeder_server.service.MainScheduleService;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MainScheduleServiceImplTest {

    @Mock
    private DeviceRepository deviceRepository;

    @Mock
    private DailySchedulerRepository dailySchedulerRepository;

    @Mock
    private FeederClientService feederClientService;

    @Mock
    private ThreadPoolTaskScheduler taskScheduler;

    @Mock
    private DeviceSuspensionRepository deviceSuspensionRepository;

    private MainScheduleServiceImpl mainScheduleService;

    private Device device;
    private FeedingMetadata feedingMetadata;
    private Instant scheduledTime;

    @BeforeEach
    void setUp() {
        mainScheduleService = new MainScheduleServiceImpl(
                deviceRepository,
                dailySchedulerRepository,
                feederClientService,
                taskScheduler,
                deviceSuspensionRepository,
                ZoneId.of("Europe/Warsaw")
        );

        device = Device.builder()
                .id(1L)
                .name("Test Feeder")
                .serialNumber("FEED001")
                .feedConsumption(5.0f)
                .build();

        feedingMetadata = FeedingMetadata.builder()
                .feedingTime(LocalTime.of(12, 0))
                .amountInGrams(50)
                .build();

        scheduledTime = Instant.parse("2026-05-24T12:00:00Z");
    }

    @Test
    void executeFeedingTask_whenNoSuspension_shouldSendFeedingCommandWithFreshDevice() {
        when(deviceSuspensionRepository.existsActiveSuspension(device.getId(), scheduledTime))
                .thenReturn(false);
        when(deviceRepository.findById(device.getId())).thenReturn(Optional.of(device));

        mainScheduleService.executeFeedingTask(device, feedingMetadata, scheduledTime);

        verify(feederClientService, times(1)).sendFeedingCommand(device, 50);
        verify(deviceSuspensionRepository, times(1)).existsActiveSuspension(device.getId(), scheduledTime);
    }

    @Test
    void executeFeedingTask_whenActiveSuspensionAtScheduledTime_shouldSkipFeeding() {
        when(deviceSuspensionRepository.existsActiveSuspension(device.getId(), scheduledTime))
                .thenReturn(true);

        mainScheduleService.executeFeedingTask(device, feedingMetadata, scheduledTime);

        verify(feederClientService, never()).sendFeedingCommand(any(), anyInt());
        verify(deviceSuspensionRepository, times(1)).existsActiveSuspension(device.getId(), scheduledTime);
    }

    @Test
    void confirmCalibration_reschedulesMainScheduleOnAccept() {
        MainScheduleService mockMainSchedule = mock(MainScheduleService.class);
        CalibrationServiceImpl calibration = new CalibrationServiceImpl(
                deviceRepository, feederClientService, mockMainSchedule);
        ReflectionTestUtils.setField(calibration, "calibrationDurationMs", 2000);
        ReflectionTestUtils.setField(calibration, "totalAttempts", 1);
        ReflectionTestUtils.setField(calibration, "sessionExpiryMinutes", 30);

        when(deviceRepository.findBySerialNumber("FEED001")).thenReturn(Optional.of(device));

        StartCalibrationResponseDto started = calibration.startCalibration(
                StartCalibrationRequestDto.builder().serialNumber("FEED001").build());

        calibration.submitAttempt(SubmitAttemptRequestDto.builder()
                .sessionId(started.getSessionId())
                .attemptId(started.getAttemptId())
                .measuredGrams(8.0f)
                .build());

        calibration.confirmCalibration(ConfirmCalibrationRequestDto.builder()
                .sessionId(started.getSessionId())
                .accept(true)
                .build());

        assertEquals(4.0f, device.getFeedConsumption(), 0.001f);
        verify(deviceRepository, times(1)).save(device);
        verify(mockMainSchedule, times(1)).reschedule();
    }
}
