package jsattrak.awareness.gnss.ionosphere;

/**
 * Immutable timestamped scalar space-weather index observation (Kp, Dst, or F10.7).
 */
public record SpaceWeatherPoint(long epochMillis, double value) {
}
