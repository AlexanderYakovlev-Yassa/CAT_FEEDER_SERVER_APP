package pl.torun.alex.feeder.feeder_server.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import pl.torun.alex.feeder.feeder_server.config.MetricsScrapeAuthFilter;
import pl.torun.alex.feeder.feeder_server.dto.FeederStatusDto;
import pl.torun.alex.feeder.feeder_server.entity.Device;
import pl.torun.alex.feeder.feeder_server.mqtt.MqttService;
import pl.torun.alex.feeder.feeder_server.repository.DeviceRepository;
import pl.torun.alex.feeder.feeder_server.service.CameraRecordingService;
import pl.torun.alex.feeder.feeder_server.service.FeederHealthService;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FeederMetricsTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void refreshesFeederMqttAndCameraGauges() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        DeviceRepository deviceRepo = mock(DeviceRepository.class);
        FeederHealthService healthService = mock(FeederHealthService.class);
        MqttService mqttService = mock(MqttService.class);
        CameraRecordingService recService = mock(CameraRecordingService.class);

        Device d1 = new Device();
        d1.setSerialNumber("FEED001");
        Device d2 = new Device();
        d2.setSerialNumber("FEED002");

        when(deviceRepo.findAll()).thenReturn(List.of(d1, d2));
        when(healthService.getStatus("FEED001")).thenReturn(Optional.of(
                FeederStatusDto.builder()
                        .deviceId("FEED001")
                        .online(true)
                        .rssi(-58)
                        .uptimeMs(125_000L)
                        .freeHeap(180_000L)
                        .build()
        ));
        when(healthService.getStatus("FEED002")).thenReturn(Optional.of(
                FeederStatusDto.builder()
                        .deviceId("FEED002")
                        .online(false)
                        .build()
        ));
        when(mqttService.isConnected()).thenReturn(true);
        when(recService.getRecordingStatus()).thenReturn(Map.of("CatCamMaster", true));
        when(recService.getReachabilityStatus()).thenReturn(Map.of("CatCamMaster", true));

        FeederMetrics metrics = new FeederMetrics(
                registry, deviceRepo, healthService, Optional.of(mqttService), Optional.of(recService)
        );
        metrics.refreshMetrics();

        assertEquals(1.0, registry.get("feeder_mqtt_connected").gauge().value());
        assertEquals(1.0, registry.get("feeder_online").tag("serial", "FEED001").gauge().value());
        assertEquals(0.0, registry.get("feeder_online").tag("serial", "FEED002").gauge().value());
        assertEquals(-58.0, registry.get("feeder_rssi_dbm").tag("serial", "FEED001").gauge().value());
        assertEquals(125.0, registry.get("feeder_uptime_seconds").tag("serial", "FEED001").gauge().value());
        assertEquals(180_000.0, registry.get("feeder_free_heap_bytes").tag("serial", "FEED001").gauge().value());
        assertEquals(1.0, registry.get("feeder_camera_recording").tag("camera", "CatCamMaster").gauge().value());
        assertEquals(1.0, registry.get("feeder_camera_reachable").tag("camera", "CatCamMaster").gauge().value());
    }

    @Test
    void scrapeAuthFilterAuthenticatesOnlyMatchingToken() throws Exception {
        MetricsScrapeAuthFilter filter = new MetricsScrapeAuthFilter("super-secret-token");
        FilterChain chain = mock(FilterChain.class);

        MockHttpServletRequest validReq = new MockHttpServletRequest("GET", "/actuator/prometheus");
        validReq.setServletPath("/actuator/prometheus");
        validReq.addHeader("Authorization", "Bearer super-secret-token");
        filter.doFilter(validReq, new MockHttpServletResponse(), chain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertNotNull(auth);
        assertTrue(auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("read-metrics")));

        SecurityContextHolder.clearContext();

        MockHttpServletRequest badReq = new MockHttpServletRequest("GET", "/actuator/prometheus");
        badReq.setServletPath("/actuator/prometheus");
        badReq.addHeader("Authorization", "Bearer wrong-token");
        filter.doFilter(badReq, new MockHttpServletResponse(), chain);

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }
}
