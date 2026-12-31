package pl.torun.alex.feeder.feeder_server.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import pl.torun.alex.feeder.feeder_server.config.CameraProperties;
import pl.torun.alex.feeder.feeder_server.dto.CameraDayNightDto;
import pl.torun.alex.feeder.feeder_server.dto.CameraDayNightUpdateDto;
import pl.torun.alex.feeder.feeder_server.entity.Camera;
import pl.torun.alex.feeder.feeder_server.mqtt.MqttService;
import pl.torun.alex.feeder.feeder_server.repository.CameraRepository;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CameraDayNightServiceTest {

    @Mock
    private CameraRepository cameraRepository;
    @Mock
    private MqttService mqttService;
    @Mock
    private HttpClient httpClient;

    private ObjectMapper objectMapper;
    private CameraStreamServiceImpl service;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        service = new CameraStreamServiceImpl(
                new CameraProperties(),
                cameraRepository,
                mqttService,
                objectMapper,
                httpClient
        );
    }

    private void stubCamera() {
        Camera cam = Camera.builder()
                .id(1L)
                .name("CatCamMaster")
                .rtspUrl("rtsp://thingino:secret@192.168.100.37:554/ch0")
                .storagePath("/recordings/CatCamMaster")
                .build();
        when(cameraRepository.findByName("CatCamMaster")).thenReturn(Optional.of(cam));
    }

    @SuppressWarnings("unchecked")
    private HttpResponse<String> mockResponse(int statusCode, String body) {
        HttpResponse<String> resp = mock(HttpResponse.class);
        when(resp.statusCode()).thenReturn(statusCode);
        when(resp.body()).thenReturn(body);
        return resp;
    }

    @Test
    @SuppressWarnings("unchecked")
    void getCameraDayNightReturnsConfigAndSensorReading() throws Exception {
        stubCamera();
        HttpResponse<String> cfgResp = mockResponse(200,
                "{\"enabled\":true,\"force_mode\":\"\",\"night_threshold\":15,\"day_threshold\":30}");
        HttpResponse<String> sensorsResp = mockResponse(200,
                "{\"daynight_brightness\":43,\"mode\":\"day\",\"night_threshold_pct\":15,\"day_threshold_pct\":30}");

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(cfgResp, sensorsResp);

        CameraDayNightDto dto = service.getCameraDayNight("CatCamMaster");

        assertThat(dto.isOnline()).isTrue();
        assertThat(dto.getMode()).isEqualTo("auto");
        assertThat(dto.getNightThreshold()).isEqualTo(15);
        assertThat(dto.getDayThreshold()).isEqualTo(30);
        assertThat(dto.getCurrentMode()).isEqualTo("day");
        assertThat(dto.getCurrentBrightness()).isEqualTo(43);
    }

    @Test
    @SuppressWarnings("unchecked")
    void getCameraDayNightReturnsOfflineWhenCameraUnreachable() throws Exception {
        stubCamera();
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new IOException("No route to host"));

        CameraDayNightDto dto = service.getCameraDayNight("CatCamMaster");

        assertThat(dto.isOnline()).isFalse();
        assertThat(dto.getCurrentBrightness()).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateCameraDayNightPostsThinginoPatchAndParsesResponse() throws Exception {
        stubCamera();
        HttpResponse<String> postResp = mockResponse(200,
                "{\"enabled\":true,\"force_mode\":\"\",\"night_threshold\":22,\"day_threshold\":40}");
        HttpResponse<String> sensorsResp = mockResponse(200,
                "{\"daynight_brightness\":35,\"mode\":\"day\"}");

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(postResp, sensorsResp);

        CameraDayNightDto result = service.updateCameraDayNight("CatCamMaster",
                CameraDayNightUpdateDto.builder()
                        .mode("auto")
                        .nightThreshold(22)
                        .dayThreshold(40)
                        .build());

        ArgumentCaptor<HttpRequest> reqCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient, org.mockito.Mockito.times(2))
                .send(reqCaptor.capture(), any(HttpResponse.BodyHandler.class));

        HttpRequest postReq = reqCaptor.getAllValues().get(0);
        assertThat(postReq.method()).isEqualTo("POST");
        assertThat(postReq.uri().toString()).isEqualTo("http://192.168.100.37/x/json-config-daynight.cgi");
        JsonNode sentJson = objectMapper.readTree(readBody(postReq));
        assertThat(sentJson.path("daynight").path("enabled").asBoolean()).isTrue();
        assertThat(sentJson.path("daynight").path("force_mode").asText()).isEqualTo("");
        assertThat(sentJson.path("daynight").path("night_threshold").asInt()).isEqualTo(22);
        assertThat(sentJson.path("daynight").path("day_threshold").asInt()).isEqualTo(40);

        assertThat(result.isOnline()).isTrue();
        assertThat(result.getMode()).isEqualTo("auto");
        assertThat(result.getNightThreshold()).isEqualTo(22);
        assertThat(result.getDayThreshold()).isEqualTo(40);
        assertThat(result.getCurrentBrightness()).isEqualTo(35);
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateCameraDayNightForceNightSetsForceMode() throws Exception {
        stubCamera();
        HttpResponse<String> postResp = mockResponse(200,
                "{\"enabled\":true,\"force_mode\":\"night\",\"night_threshold\":15,\"day_threshold\":30}");
        HttpResponse<String> sensorsResp = mockResponse(200,
                "{\"daynight_brightness\":10,\"mode\":\"night\"}");

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(postResp, sensorsResp);

        CameraDayNightDto result = service.updateCameraDayNight("CatCamMaster",
                CameraDayNightUpdateDto.builder().mode("night").build());

        ArgumentCaptor<HttpRequest> reqCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient, org.mockito.Mockito.times(2))
                .send(reqCaptor.capture(), any(HttpResponse.BodyHandler.class));

        JsonNode sentJson = objectMapper.readTree(readBody(reqCaptor.getAllValues().get(0)));
        assertThat(sentJson.path("daynight").path("force_mode").asText()).isEqualTo("night");
        assertThat(sentJson.path("daynight").has("night_threshold")).isFalse();
        assertThat(result.getMode()).isEqualTo("night");
    }

    @Test
    void updateCameraDayNightRejectsInvalidModeAndThresholds() {
        assertThatThrownBy(() -> service.updateCameraDayNight("CatCamMaster",
                CameraDayNightUpdateDto.builder().mode("invalid").build()))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> service.updateCameraDayNight("CatCamMaster",
                CameraDayNightUpdateDto.builder().mode("auto").nightThreshold(-1).dayThreshold(30).build()))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> service.updateCameraDayNight("CatCamMaster",
                CameraDayNightUpdateDto.builder().mode("auto").nightThreshold(35).dayThreshold(30).build()))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> service.updateCameraDayNight("CatCamMaster",
                CameraDayNightUpdateDto.builder().mode("auto").nightThreshold(30).dayThreshold(30).build()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateCameraDayNightThrowsBadGatewayOnCameraFailure() throws Exception {
        stubCamera();
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new IOException("Connection refused"));

        assertThatThrownBy(() -> service.updateCameraDayNight("CatCamMaster",
                CameraDayNightUpdateDto.builder().mode("day").build()))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    private String readBody(HttpRequest request) {
        StringBuilder sb = new StringBuilder();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer item) {
                byte[] bytes = new byte[item.remaining()];
                item.get(bytes);
                sb.append(new String(bytes, StandardCharsets.UTF_8));
            }

            @Override
            public void onError(Throwable throwable) {
                throw new RuntimeException(throwable);
            }

            @Override
            public void onComplete() {
            }
        });
        return sb.toString();
    }
}
