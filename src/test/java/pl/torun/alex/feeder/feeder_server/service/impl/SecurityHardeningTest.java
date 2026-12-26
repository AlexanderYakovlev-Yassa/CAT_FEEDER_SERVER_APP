package pl.torun.alex.feeder.feeder_server.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.ResourceLoader;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import pl.torun.alex.feeder.feeder_server.config.SpeakerProperties;
import pl.torun.alex.feeder.feeder_server.dto.AppUserDto;
import pl.torun.alex.feeder.feeder_server.dto.CameraDto;
import pl.torun.alex.feeder.feeder_server.entity.AppUser;
import pl.torun.alex.feeder.feeder_server.entity.Camera;
import pl.torun.alex.feeder.feeder_server.entity.Device;
import pl.torun.alex.feeder.feeder_server.mapper.AppUserMapper;
import pl.torun.alex.feeder.feeder_server.mapper.CameraMapper;
import pl.torun.alex.feeder.feeder_server.mqtt.MqttService;
import pl.torun.alex.feeder.feeder_server.repository.AppUserRepository;
import pl.torun.alex.feeder.feeder_server.repository.CameraRepository;
import pl.torun.alex.feeder.feeder_server.repository.CustomAudioRepository;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SecurityHardeningTest {

    @Mock
    private AppUserRepository appUserRepository;
    @Mock
    private AppUserMapper appUserMapper;
    @Mock
    private MqttService mqttService;
    @Mock
    private CameraRepository cameraRepository;
    @Mock
    private CameraMapper cameraMapper;
    @Mock
    private ResourceLoader resourceLoader;
    @Mock
    private CustomAudioRepository customAudioRepository;

    @Test
    void appUserDtoHidesPasswordOnSerialization() throws Exception {
        AppUserDto dto = AppUserDto.builder()
                .id(1L)
                .username("alex")
                .password("$2a$10$secretHash")
                .blocked(false)
                .build();

        String json = new ObjectMapper().writeValueAsString(dto);
        assertThat(json).doesNotContain("secretHash");
        assertThat(json).doesNotContain("\"password\"");
    }

    @Test
    void appUserCreateEncodesPasswordAndUpdatePreservesAssociations() {
        PasswordEncoder encoder = new BCryptPasswordEncoder();
        AppUserServiceImpl service = new AppUserServiceImpl(appUserRepository, appUserMapper, encoder);

        Device existingDevice = Device.builder().id(10L).name("Kuzya").serialNumber("FEED001").build();
        Camera existingCamera = Camera.builder().id(20L).name("CatCamMaster").build();
        AppUser existing = AppUser.builder()
                .id(1L)
                .username("alex")
                .password(encoder.encode("oldPass"))
                .blocked(false)
                .devices(new HashSet<>(Set.of(existingDevice)))
                .cameras(new HashSet<>(Set.of(existingCamera)))
                .build();

        when(appUserRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(appUserRepository.save(any(AppUser.class))).thenAnswer(inv -> inv.getArgument(0));
        when(appUserMapper.toDto(any(AppUser.class))).thenAnswer(inv -> {
            AppUser u = inv.getArgument(0);
            return AppUserDto.builder().id(u.getId()).username(u.getUsername()).blocked(u.isBlocked()).build();
        });

        AppUserDto patch = AppUserDto.builder().username("alex").password("").blocked(true).build();
        service.update(1L, patch);

        assertThat(existing.isBlocked()).isTrue();
        assertThat(encoder.matches("oldPass", existing.getPassword())).isTrue();
        assertThat(existing.getDevices()).containsExactly(existingDevice);
        assertThat(existing.getCameras()).containsExactly(existingCamera);
    }

    @Test
    void feederClientRejectsZeroConsumptionAndClampsDuration() {
        FeederClientServiceImpl client = new FeederClientServiceImpl(mqttService);

        Device brokenDevice = Device.builder().serialNumber("FEED001").feedConsumption(0.0f).build();
        assertThatThrownBy(() -> client.sendFeedingCommand(brokenDevice, 10))
                .isInstanceOf(IllegalStateException.class);

        Device slowDevice = Device.builder().serialNumber("FEED001").feedConsumption(0.5f).build();
        client.sendFeedingCommand(slowDevice, 100);
        verify(mqttService).publish(eq("catfeeder/FEED001/command"), eq("FEED:30000"), eq(1), eq(false));
    }

    @Test
    void cameraServiceRejectsSsrfAndUnsafePaths() {
        CameraServiceImpl service = new CameraServiceImpl(cameraRepository, appUserRepository, cameraMapper);

        CameraDto ssrf = CameraDto.builder()
                .name("Cam1")
                .rtspUrl("rtsp://user:pass@127.0.0.1:554/ch0")
                .storagePath("/var/cam-recordings")
                .build();
        assertThatThrownBy(() -> service.create(ssrf))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Restricted camera host");

        CameraDto badStorage = CameraDto.builder()
                .name("Cam1")
                .rtspUrl("rtsp://user:pass@192.168.100.37:554/ch0")
                .storagePath("/etc/nginx")
                .build();
        assertThatThrownBy(() -> service.create(badStorage))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Forbidden camera storage path");

        CameraDto badName = CameraDto.builder()
                .name("../evil")
                .rtspUrl("rtsp://user:pass@192.168.100.37:554/ch0")
                .storagePath("/var/cam-recordings")
                .build();
        assertThatThrownBy(() -> service.create(badName))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void cameraMapperMasksRtspCredentials() {
        CameraMapper mapper = new CameraMapper() {
            @Override
            public CameraDto toDto(Camera entity) { return null; }
            @Override
            public Camera toEntity(CameraDto dto) { return null; }
        };
        assertThat(mapper.maskRtspCredentials("rtsp://CatCamMaster:secret123@192.168.100.37:554/ch0"))
                .isEqualTo("rtsp://***:***@192.168.100.37:554/ch0");
    }

    @Test
    void audioServiceRejectsClasspathTraversalPreset() {
        SpeakerProperties props = new SpeakerProperties();
        props.setEnabled(true);
        AudioServiceImpl service = new AudioServiceImpl(props, resourceLoader, customAudioRepository);

        assertThatThrownBy(() -> service.playPreset("../application-prod"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
