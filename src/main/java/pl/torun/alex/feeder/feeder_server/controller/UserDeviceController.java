package pl.torun.alex.feeder.feeder_server.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import pl.torun.alex.feeder.feeder_server.dto.DeviceDto;
import pl.torun.alex.feeder.feeder_server.repository.AppUserRepository;
import pl.torun.alex.feeder.feeder_server.service.DeviceService;

import java.net.URI;
import java.util.List;

/**
 * Nested resource: operations on devices that belong to a specific user.
 * Routes: /users/{userId}/devices
 */
@RestController
@RequestMapping("/users/{userId}/devices")
@RequiredArgsConstructor
public class UserDeviceController {

    private final DeviceService deviceService;
    private final AppUserRepository appUserRepository;

    /** GET /users/{userId}/devices — list all devices for the given user. */
    @GetMapping
    @PreAuthorize("hasAuthority('read-feeders')")
    public ResponseEntity<List<DeviceDto>> listByUser(
            @PathVariable Long userId,
            Authentication authentication) {
        boolean isAdmin = authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> "manage-users".equals(a.getAuthority()) || "manage-feeders".equals(a.getAuthority()));
        if (!isAdmin) {
            String username = authentication != null ? authentication.getName() : null;
            boolean isSelf = username != null && appUserRepository.findByUsername(username)
                    .map(u -> userId.equals(u.getId()))
                    .orElse(false);
            if (!isSelf) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
        }
        return ResponseEntity.ok(deviceService.findByUserId(userId));
    }

    /** POST /users/{userId}/devices — create a new device and assign it to the user. */
    @PostMapping
    @PreAuthorize("hasAuthority('manage-feeders')")
    public ResponseEntity<DeviceDto> addToUser(
            @PathVariable Long userId,
            @RequestBody DeviceDto device) {
        DeviceDto created = deviceService.assignToUser(userId, device);
        return ResponseEntity
                .created(URI.create("/api/users/" + userId + "/devices/" + created.getId()))
                .body(created);
    }

    /** DELETE /users/{userId}/devices/{id} — remove (delete) a device from the user. */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('manage-feeders')")
    public ResponseEntity<Void> removeFromUser(
            @PathVariable Long userId,
            @PathVariable Long id) {
        deviceService.removeFromUser(userId, id);
        return ResponseEntity.noContent().build();
    }
}

