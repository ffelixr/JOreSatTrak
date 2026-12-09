package jsattrak.awareness.gnss.sbas;

/**
 * Immutable SBAS operator service notice or planned/unplanned interruption advisory
 * (e.g. EGNOS Service Centre notices or FAA WAAS advisories).
 */
public record SbasServiceNotice(
        String noticeId,
        SbasSystem system,
        String title,
        String severity,
        long publishedEpochMillis,
        long effectiveStartMillis,
        long effectiveEndMillis,
        String summary,
        String sourceUrl) {

    public SbasServiceNotice {
        noticeId = noticeId != null ? noticeId : "";
        title = title != null ? title : "";
        severity = (severity != null && !severity.isBlank()) ? severity : "INFO";
        summary = summary != null ? summary : "";
        sourceUrl = sourceUrl != null ? sourceUrl : "";
    }

    /**
     * Returns {@code true} if this notice applies at {@code epochMillis}.
     */
    public boolean isActiveAt(long epochMillis) {
        if (effectiveStartMillis <= 0L) {
            return true;
        }
        return epochMillis >= effectiveStartMillis
                && (effectiveEndMillis <= 0L || epochMillis <= effectiveEndMillis);
    }
}
