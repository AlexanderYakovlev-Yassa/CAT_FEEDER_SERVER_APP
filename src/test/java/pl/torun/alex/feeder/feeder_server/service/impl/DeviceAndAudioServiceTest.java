package pl.torun.alex.feeder.feeder_server.service.impl;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ResourceLoader;
import pl.torun.alex.feeder.feeder_server.config.SpeakerProperties;
import pl.torun.alex.feeder.feeder_server.dto.AudioPresetDto;
import pl.torun.alex.feeder.feeder_server.dto.DeviceDto;
import pl.torun.alex.feeder.feeder_server.entity.AppUser;
import pl.torun.alex.feeder.feeder_server.entity.Device;
import pl.torun.alex.feeder.feeder_server.mapper.DeviceMapper;
import pl.torun.alex.feeder.feeder_server.repository.AppUserRepository;
import pl.torun.alex.feeder.feeder_server.repository.CustomAudioRepository;
import pl.torun.alex.feeder.feeder_server.repository.DeviceRepository;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeviceAndAudioServiceTest {

    @Test
    void assignAndRemoveDeviceUpdatesOwningUserSide() {
        DeviceRepository deviceRepo = mock(DeviceRepository.class);
        AppUserRepository userRepo = mock(AppUserRepository.class);
        DeviceMapper mapper = mock(DeviceMapper.class);

        AppUser user = AppUser.builder().id(1L).username("alex").devices(new HashSet<>()).build();
        DeviceDto dto = DeviceDto.builder().name("Feeder 1").serialNumber("FEED001").build();
        Device entity = Device.builder().id(10L).name("Feeder 1").serialNumber("FEED001").users(new HashSet<>()).build();

        when(userRepo.findById(1L)).thenReturn(Optional.of(user));
        when(mapper.toEntity(dto)).thenReturn(entity);
        when(deviceRepo.save(entity)).thenReturn(entity);
        when(mapper.toDto(entity)).thenReturn(dto);
        when(deviceRepo.findById(10L)).thenReturn(Optional.of(entity));

        DeviceServiceImpl svc = new DeviceServiceImpl(deviceRepo, userRepo, mapper);
        svc.assignToUser(1L, dto);

        assertTrue(user.getDevices().contains(entity));
        verify(userRepo, times(1)).save(user);

        svc.removeFromUser(1L, 10L);
        assertFalse(user.getDevices().contains(entity));
        verify(userRepo, times(2)).save(user);
        verify(deviceRepo, times(1)).delete(entity);
    }

    @Test
    void getPresetsUsesMetadataProjectionWithoutLoadingBlobs() {
        CustomAudioRepository audioRepo = mock(CustomAudioRepository.class);
        CustomAudioRepository.CustomAudioMetadata meta = new CustomAudioRepository.CustomAudioMetadata() {
            @Override public Long getId() { return 42L; }
            @Override public String getName() { return "Кисы обедать"; }
            @Override public Integer getDurationSeconds() { return 5; }
        };
        when(audioRepo.findAllMetadataByOrderByCreatedAtDesc()).thenReturn(List.of(meta));

        AudioServiceImpl svc = new AudioServiceImpl(new SpeakerProperties(), mock(ResourceLoader.class), audioRepo);
        List<AudioPresetDto> presets = svc.getPresets();

        assertEquals(5, presets.size());
        assertEquals("custom_42", presets.get(4).getId());
        assertEquals("Кисы обедать", presets.get(4).getName());
        assertEquals(5, presets.get(4).getDurationSeconds());
        verify(audioRepo, never()).findAllByOrderByCreatedAtDesc();
    }
}
