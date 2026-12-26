package pl.torun.alex.feeder.feeder_server.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import pl.torun.alex.feeder.feeder_server.dto.CameraDto;
import pl.torun.alex.feeder.feeder_server.entity.AppUser;
import pl.torun.alex.feeder.feeder_server.entity.Camera;
import pl.torun.alex.feeder.feeder_server.mapper.CameraMapper;
import pl.torun.alex.feeder.feeder_server.repository.AppUserRepository;
import pl.torun.alex.feeder.feeder_server.repository.CameraRepository;
import pl.torun.alex.feeder.feeder_server.service.CameraService;

import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CameraServiceImpl implements CameraService {

    private static final Pattern SAFE_CAMERA_NAME = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");
    private static final Set<String> FORBIDDEN_STORAGE_PREFIXES = Set.of(
            "/etc", "/root", "/proc", "/sys", "/dev", "/boot", "/bin", "/sbin", "/usr", "/lib", "/var/lib"
    );

    private final CameraRepository cameraRepository;
    private final AppUserRepository userRepository;
    private final CameraMapper mapper;

    @Override
    public List<CameraDto> findAll() {
        return cameraRepository.findAll().stream()
                .map(mapper::toDto)
                .collect(Collectors.toList());
    }

    @Override
    public Optional<CameraDto> findById(Long id) {
        return cameraRepository.findById(id).map(mapper::toDto);
    }

    @Override
    public List<CameraDto> findByUserId(Long userId) {
        return cameraRepository.findByUsersId(userId).stream()
                .map(mapper::toDto)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public CameraDto create(CameraDto dto) {
        validateCameraFields(dto.getName(), dto.getRtspUrl(), dto.getStoragePath());
        Camera entity = mapper.toEntity(dto);
        entity.setId(null);
        return mapper.toDto(cameraRepository.save(entity));
    }

    @Override
    @Transactional
    public CameraDto update(Long id, CameraDto dto) {
        Camera existing = cameraRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Camera not found: " + id));

        String nextName = StringUtils.hasText(dto.getName()) ? dto.getName().trim() : existing.getName();
        String incomingRtsp = dto.getRtspUrl();
        boolean preserveRtsp = !StringUtils.hasText(incomingRtsp) || incomingRtsp.startsWith("rtsp://***:***@");
        String nextRtsp = preserveRtsp ? existing.getRtspUrl() : incomingRtsp.trim();
        String nextStorage = StringUtils.hasText(dto.getStoragePath()) ? dto.getStoragePath().trim() : existing.getStoragePath();

        validateCameraFields(nextName, nextRtsp, nextStorage);

        existing.setName(nextName);
        existing.setRtspUrl(nextRtsp);
        existing.setStoragePath(nextStorage);
        existing.setAutoStart(dto.isAutoStart());
        if (dto.getDetectionZones() != null) {
            existing.setDetectionZones(dto.getDetectionZones());
        }
        return mapper.toDto(cameraRepository.save(existing));
    }

    private void validateCameraFields(String name, String rtspUrl, String storagePath) {
        if (!StringUtils.hasText(name) || !SAFE_CAMERA_NAME.matcher(name.trim()).matches()) {
            throw new IllegalArgumentException("Camera name must match [A-Za-z0-9_-]{1,64}");
        }
        if (StringUtils.hasText(rtspUrl)) {
            URI uri;
            try {
                uri = URI.create(rtspUrl.trim());
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid RTSP URL syntax");
            }
            if (!"rtsp".equalsIgnoreCase(uri.getScheme()) || !StringUtils.hasText(uri.getHost())) {
                throw new IllegalArgumentException("Camera URL must use rtsp:// scheme with a valid host");
            }
            String host = uri.getHost().toLowerCase();
            if ("localhost".equals(host) || host.endsWith(".localhost")) {
                throw new IllegalArgumentException("Loopback camera host is not allowed");
            }
            try {
                InetAddress addr = InetAddress.getByName(host);
                if (addr.isLoopbackAddress() || addr.isLinkLocalAddress() || addr.isAnyLocalAddress() || addr.isMulticastAddress()) {
                    throw new IllegalArgumentException("Restricted camera host address is not allowed");
                }
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("Unable to resolve camera host: " + host);
            }
        }
        if (StringUtils.hasText(storagePath)) {
            if (storagePath.contains("..")) {
                throw new IllegalArgumentException("Storage path must not contain '..'");
            }
            Path normalized = Path.of(storagePath).toAbsolutePath().normalize();
            String normStr = normalized.toString();
            if ("/".equals(normStr) || FORBIDDEN_STORAGE_PREFIXES.stream()
                    .anyMatch(p -> normStr.equals(p) || normStr.startsWith(p + "/"))) {
                throw new IllegalArgumentException("Forbidden camera storage path: " + normStr);
            }
        }
    }

    @Override
    public void delete(Long id) {
        cameraRepository.deleteById(id);
    }

    @Override
    @Transactional
    public CameraDto assignToUser(Long cameraId, Long userId) {
        Camera camera = cameraRepository.findById(cameraId)
                .orElseThrow(() -> new NoSuchElementException("Camera not found: " + cameraId));
        AppUser user = userRepository.findById(userId)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + userId));

        user.getCameras().add(camera);
        userRepository.save(user);
        return mapper.toDto(cameraRepository.findById(cameraId).orElseThrow());
    }

    @Override
    @Transactional
    public void removeFromUser(Long cameraId, Long userId) {
        Camera camera = cameraRepository.findById(cameraId)
                .orElseThrow(() -> new NoSuchElementException("Camera not found: " + cameraId));
        AppUser user = userRepository.findById(userId)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + userId));

        if (!user.getCameras().contains(camera)) {
            throw new IllegalArgumentException(
                    "Camera " + cameraId + " is not assigned to user " + userId);
        }
        user.getCameras().remove(camera);
        userRepository.save(user);
    }

    @Override
    public boolean hasAccess(String cameraName, String username) {
        return cameraRepository.findByName(cameraName)
                .map(cam -> cam.getUsers().stream()
                        .anyMatch(u -> u.getUsername().equals(username)))
                .orElse(false);
    }
}

