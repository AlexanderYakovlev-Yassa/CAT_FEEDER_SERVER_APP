package pl.torun.alex.feeder.feeder_server.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Current day/night (night vision) configuration and live sensor reading for a Thingino camera.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CameraDayNightDto {

    /** Configured mode: {@code "auto"}, {@code "day"}, or {@code "night"}. */
    private String mode;

    /** Brightness percentage (0..100) below which the camera switches to night mode. */
    private int nightThreshold;

    /** Brightness percentage (0..100) above which the camera switches back to day mode. */
    private int dayThreshold;

    /** Active mode currently reported by daynightd sensors ({@code "day"} or {@code "night"}), if available. */
    private String currentMode;

    /** Current ambient brightness percentage (0..100) reported by daynightd sensors, if available. */
    private Integer currentBrightness;

    /** Whether the camera responded to the day/night config endpoint. */
    private boolean online;
}
