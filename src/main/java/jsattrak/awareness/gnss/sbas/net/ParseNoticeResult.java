package jsattrak.awareness.gnss.sbas.net;

import java.util.List;
import jsattrak.awareness.gnss.sbas.SbasServiceNotice;

/**
 * Result of parsing an operator SBAS service-notice feed, including explicit SPA/JS shell detection.
 */
public record ParseNoticeResult(
        List<SbasServiceNotice> notices,
        boolean htmlShellDetected) {

    public ParseNoticeResult {
        notices = notices != null ? List.copyOf(notices) : List.of();
    }
}
