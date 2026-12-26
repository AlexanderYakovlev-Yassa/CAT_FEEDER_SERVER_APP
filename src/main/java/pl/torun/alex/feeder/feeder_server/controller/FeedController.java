package pl.torun.alex.feeder.feeder_server.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import pl.torun.alex.feeder.feeder_server.dto.FeedRequestDto;
import pl.torun.alex.feeder.feeder_server.service.FeedService;

import java.util.NoSuchElementException;

@RestController
@RequestMapping("/feed")
@RequiredArgsConstructor
public class FeedController {

    private final FeedService feedService;

    /**
     * Sends an immediate feeding command to the device identified by its serial number.
     *
     * @param request DTO containing {@code serialNumber} and {@code amountInGrams}
     * @return 204 No Content on success, 404 Not Found if the device serial is unknown
     */
    @PostMapping
    @PreAuthorize("hasAuthority('read-feeders')")
    public ResponseEntity<Void> feed(
            @Valid @RequestBody FeedRequestDto request,
            Authentication authentication) {
        try {
            String username = authentication != null ? authentication.getName() : null;
            boolean canManageAny = authentication != null && authentication.getAuthorities().stream()
                    .anyMatch(a -> "manage-feeders".equals(a.getAuthority()));
            feedService.feed(request, username, canManageAny);
            return ResponseEntity.noContent().build();
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        } catch (NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        }
    }
}

