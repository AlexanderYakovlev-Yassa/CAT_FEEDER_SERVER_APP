package pl.torun.alex.feeder.feeder_server.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Request payload to update a camera's day/night (night vision) mode and/or auto thresholds.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CameraDayNightUpdateDto {

    /** Desired mode: {@code "auto"}, {@code "day"}, or {@code "night"}. */
    private String mode;

    /** Optional night threshold percentage (0..100). Applied when non-null. */
    private Integer nightThreshold;

    /** Optional day threshold percentage (0..100). Applied when non-null. */
    private Integer dayThreshold;
}
