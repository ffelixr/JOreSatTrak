package jsattrak.awareness.gnss.sbas;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Supported regional Satellite-Based Augmentation Systems (SBAS).
 */
public enum SbasSystem {
    EGNOS(
            "EGNOS",
            "Europe",
            "EU / EUSPA / ESSP",
            List.of("OS", "SoL", "LPV-200"),
            5,
            7,
            0x1E88E5,
            List.of(120, 121, 123, 124, 126, 136)),
    WAAS(
            "WAAS",
            "North America",
            "FAA",
            List.of("NPA", "APV-I", "LPV-200"),
            5,
            7,
            0x00897B,
            List.of(131, 133, 135, 138)),
    MSAS(
            "MSAS",
            "Japan",
            "JCAB",
            List.of("NPA", "APV-I"),
            6,
            8,
            0x8E24AA,
            List.of(129, 137)),
    GAGAN(
            "GAGAN",
            "India",
            "ISRO / AAI",
            List.of("NPA", "APV-I"),
            6,
            8,
            0xFB8C00,
            List.of(127, 128, 132, 139)),
    SDCM(
            "SDCM",
            "Russia",
            "Roscosmos",
            List.of("OS", "Test"),
            7,
            9,
            0xE53935,
            List.of(125, 140, 141));

    private static final Map<Integer, SbasSystem> PRN_LOOKUP = buildPrnLookup();

    private final String displayName;
    private final String region;
    private final String operator;
    private final List<String> serviceLevels;
    private final int nominalUdrei;
    private final int nominalGivei;
    private final int accentColorRgb;
    private final List<Integer> prns;

    SbasSystem(
            String displayName,
            String region,
            String operator,
            List<String> serviceLevels,
            int nominalUdrei,
            int nominalGivei,
            int accentColorRgb,
            List<Integer> prns) {
        this.displayName = displayName;
        this.region = region;
        this.operator = operator;
        this.serviceLevels = List.copyOf(serviceLevels);
        this.nominalUdrei = nominalUdrei;
        this.nominalGivei = nominalGivei;
        this.accentColorRgb = accentColorRgb;
        this.prns = List.copyOf(prns);
    }

    private static Map<Integer, SbasSystem> buildPrnLookup() {
        java.util.HashMap<Integer, SbasSystem> map = new java.util.HashMap<>();
        for (SbasSystem sys : values()) {
            for (Integer prn : sys.prns) {
                map.put(prn, sys);
            }
        }
        return Map.copyOf(map);
    }

    public String displayName() {
        return displayName;
    }

    public String region() {
        return region;
    }

    public String operator() {
        return operator;
    }

    public List<String> serviceLevels() {
        return serviceLevels;
    }

    public int nominalUdrei() {
        return nominalUdrei;
    }

    public int nominalGivei() {
        return nominalGivei;
    }

    public int accentColorRgb() {
        return accentColorRgb;
    }

    public List<Integer> prns() {
        return prns;
    }

    /**
     * Resolves an SBAS PRN (120..158 range) to its corresponding system, if known.
     */
    public static Optional<SbasSystem> fromPrn(int prn) {
        return Optional.ofNullable(PRN_LOOKUP.get(prn));
    }

    /**
     * Parses a system name (case-insensitive) or returns {@code fallback} when unrecognized.
     */
    public static SbasSystem fromNameOrDefault(String name, SbasSystem fallback) {
        if (name == null || name.isBlank()) {
            return fallback;
        }
        String norm = name.trim().toUpperCase(Locale.US);
        for (SbasSystem sys : values()) {
            if (sys.name().equals(norm) || sys.displayName.toUpperCase(Locale.US).equals(norm)) {
                return sys;
            }
        }
        return fallback;
    }
}
