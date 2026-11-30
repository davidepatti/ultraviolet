package misc;

/** Identifiers read only to diagnose retired settings or restore older save metadata. */
public final class LegacyFormats {
    private LegacyFormats() {}

    public static boolean retiredRoleSetting(String key) {
        return key.startsWith("journal.roles.") || key.equals("base_fee_set")
                || key.matches("profile\\.[^.]+\\.(min|max|mean|median)_ppm_fee");
    }

    public static boolean hasAllocationMetadata(String version) {
        return "journal-initial-s50-branch-v2".equals(version);
    }
}
