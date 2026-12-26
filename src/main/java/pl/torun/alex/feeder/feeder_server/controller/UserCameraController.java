package pl.torun.alex.feeder.feeder_server.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import pl.torun.alex.feeder.feeder_server.dto.CameraDto;
import pl.torun.alex.feeder.feeder_server.repository.AppUserRepository;
import pl.torun.alex.feeder.feeder_server.service.CameraService;

import java.util.List;

/**
 * Nested resource: cameras that belong to a specific user.
 * Routes: /users/{userId}/cameras
 */
@RestController
@RequestMapping("/users/{userId}/cameras")
@RequiredArgsConstructor
public class UserCameraController {

    private final CameraService cameraService;
    private final AppUserRepository appUserRepository;

    /** GET /users/{userId}/cameras — list all cameras for the given user. */
    @GetMapping
    @PreAuthorize("hasAuthority('read-schedule')")
    public ResponseEntity<List<CameraDto>> listByUser(
            @PathVariable Long userId,
            Authentication authentication) {
        boolean isAdmin = authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> "manage-users".equals(a.getAuthority()) || "manage-schedule".equals(a.getAuthority()));
        if (!isAdmin) {
            String username = authentication != null ? authentication.getName() : null;
            boolean isSelf = username != null && appUserRepository.findByUsername(username)
                    .map(u -> userId.equals(u.getId()))
                    .orElse(false);
            if (!isSelf) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
        }
        return ResponseEntity.ok(cameraService.findByUserId(userId));
    }

    /** POST /users/{userId}/cameras/{cameraId} — assign an existing camera to the user. */
    @PostMapping("/{cameraId}")
    @PreAuthorize("hasAuthority('manage-schedule')")
    public ResponseEntity<CameraDto> assignToUser(
            @PathVariable Long userId,
            @PathVariable Long cameraId) {
        return ResponseEntity.ok(cameraService.assignToUser(cameraId, userId));
    }

    /** DELETE /users/{userId}/cameras/{cameraId} — remove the camera-user association. */
    @DeleteMapping("/{cameraId}")
    @PreAuthorize("hasAuthority('manage-schedule')")
    public ResponseEntity<Void> removeFromUser(
            @PathVariable Long userId,
            @PathVariable Long cameraId) {
        cameraService.removeFromUser(cameraId, userId);
        return ResponseEntity.noContent().build();
    }
}

