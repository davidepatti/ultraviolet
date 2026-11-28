package network;

import misc.UVConfig;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * Journal payment roles, assigned once per node at creation, conditionally on
 * the node's structural profile. Roles are private oracle data: they shape opening-target choice here and
 * request demand, and are never exported as public features.
 *
 * Disabled unless {@code journal.roles.enabled=true}; when disabled, bootstrap is unchanged.
 * Assignment uses its own named seed ({@code journal.roles.seed}) so the network RNG stream is untouched.
 */
public final class PaymentRoles {
    public static final List<String> ROLES = List.of("payer", "merchant", "router");
    public static final String VERSION = "journal-payment-roles-v1";

    private final RoleScenario scenario;
    private final List<String> names;
    private final Map<String, LNChannel.Policy> nodeFees = new HashMap<>();
    private final Random rng;
    private final long seed;
    private final Map<String, double[]> probabilities;   // profile -> P(role) in declared order
    private final double[] openWeights;                    // declared order
    private final double maxOpenWeight;
    private final Map<String, String> assigned = new LinkedHashMap<>();

    private PaymentRoles(long seed, Map<String, double[]> probabilities, double[] openWeights, RoleScenario scenario) {
        this.scenario = scenario;
        this.names = scenario == null ? ROLES : scenario.names;
        this.seed = seed;
        this.rng = new Random(seed);
        this.probabilities = probabilities;
        this.openWeights = openWeights;
        this.maxOpenWeight = Arrays.stream(openWeights).max().orElseThrow();
    }

    /** Returns null when roles are disabled. Rejects incomplete or invalid settings explicitly. */
    public static PaymentRoles fromConfig(UVConfig config) {
        var settings = config.getEffectiveSettings();
        String enabled = String.valueOf(settings.getOrDefault("journal.roles.enabled", "false")).trim();
        if (enabled.equals("false")) return null;
        if (!enabled.equals("true")) throw new IllegalArgumentException("journal.roles.enabled must be true or false");
        long seed = Long.parseLong(required(settings, "journal.roles.seed"));
        if (seed <= 0) throw new IllegalArgumentException("journal.roles.seed must be positive");
        RoleScenario scenario = settings.containsKey("journal.roles.names") ? new RoleScenario(config) : null;
        List<String> names = scenario == null ? ROLES : scenario.names;
        double[] weights = scenario == null ? new double[names.size()] : scenario.peerWeights;
        if (scenario == null) {
            for (int i = 0; i < names.size(); i++) {
                weights[i] = finite(Double.parseDouble(required(settings, "journal.roles.open_weight." + names.get(i))), "open weight");
                if (weights[i] <= 0) throw new IllegalArgumentException("Opening weights must be positive");
            }
        }
        Map<String, double[]> probs = new TreeMap<>();
        double explicitProfileMass = config.getNodeProfiles().keySet().stream().filter(p -> !p.equals("default"))
                .mapToDouble(p -> Double.parseDouble(config.getProfileAttribute(p, "prob"))).sum();
        for (String profile : new TreeSet<>(config.getNodeProfiles().keySet())) {
            if (profile.equals("default") && (scenario == null || (explicitProfileMass >= 1 - 1e-12
                    && !settings.containsKey("profile.default.role_" + names.getFirst())))) continue;
            double[] p = new double[names.size()];
            double sum = 0;
            for (int i = 0; i < names.size(); i++) {
                String value;
                try { value = config.getProfileAttribute(profile, "role_" + names.get(i)); }
                catch (IllegalArgumentException missing) { throw new IllegalArgumentException("Missing profile." + profile + ".role_" + names.get(i)); }
                p[i] = finite(Double.parseDouble(value), "role probability");
                if (p[i] < 0) throw new IllegalArgumentException("Negative role probability for " + profile);
                sum += p[i];
            }
            if (Math.abs(sum - 1.0) > 1e-9) throw new IllegalArgumentException("Role probabilities for " + profile + " sum to " + sum);
            probs.put(profile, p);
        }
        if (probs.isEmpty()) throw new IllegalArgumentException("No profiles with role probabilities");
        return new PaymentRoles(seed, probs, weights, scenario);
    }

    private static String required(Map<String, Object> settings, String key) {
        Object value = settings.get(key);
        if (value == null || String.valueOf(value).isBlank()) throw new IllegalArgumentException("Missing " + key);
        return String.valueOf(value).trim();
    }

    private static double finite(double value, String what) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Non-finite " + what);
        return value;
    }

    /** Called once per node, in creation order, on the single bootstrap thread. */
    public synchronized String assign(String pubkey, UVConfig.NodeProfile profile) {
        if (assigned.containsKey(pubkey)) throw new IllegalStateException("Role already assigned: " + pubkey);
        double[] p = probabilities.get(profile.getName());
        if (p == null) throw new IllegalStateException("No role probabilities for profile " + profile.getName());
        double u = (scenario == null ? rng : stream(seed, "role:" + pubkey)).nextDouble(), cumulative = 0;
        String role = null;
        for (int i = 0; i < names.size(); i++) {
            cumulative += p[i];
            if (u < cumulative) { role = names.get(i); break; }
        }
        if (role == null) { // rounding at the upper end: last role with positive probability
            for (int i = names.size() - 1; i >= 0; i--) if (p[i] > 0) { role = names.get(i); break; }
        }
        if (scenario != null) nodeFees.put(pubkey, scenario.fee(names.indexOf(role), stream(seed, "fee:" + pubkey)));
        assigned.put(pubkey, role);
        return role;
    }

    /** Independent draws survive snapshot restore and are insensitive to map iteration order. */
    public static Random stream(long seed, String name) {
        try {
            byte[] key = ("uv-role-scenario-v2|" + seed + "|" + name).getBytes(StandardCharsets.UTF_8);
            return new Random(ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(key)).getLong());
        } catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    public List<String> names() { return names; }
    public RoleScenario scenario() { return scenario; }
    public RoleScenario.Demand demand() { return scenario.new Demand(assignments()); }
    public RoleScenario.Range openings(UVNode node) {
        return scenario.openings(node.getProfile().getName(), names.indexOf(roleOf(node.getPubKey())));
    }
    public synchronized LNChannel.Policy forwardingPolicy(String pubkey) {
        return Objects.requireNonNull(nodeFees.get(pubkey), "Missing role fee for " + pubkey);
    }

    public synchronized String roleOf(String pubkey) {
        String role = assigned.get(pubkey);
        if (role == null) throw new IllegalStateException("No role for " + pubkey);
        return role;
    }

    /** Acceptance probability for a profile-matching opening candidate (rejection sampling within profile). */
    public double openAcceptance(String pubkey) {
        return openWeights[names.indexOf(roleOf(pubkey))] / maxOpenWeight;
    }

    /** Retry multiplier keeping the expected number of profile matches comparable to the role-free bootstrap. */
    public int retryMultiplier() {
        double min = Arrays.stream(openWeights).min().orElseThrow();
        return (int) Math.ceil(maxOpenWeight / min);
    }

    public synchronized Map<String, String> assignments() { return Collections.unmodifiableMap(new TreeMap<>(assigned)); }

    public Map<String, Object> description() {
        var result = new TreeMap<String, Object>();
        result.put("version", scenario == null ? VERSION : "journal-payment-roles-v2");
        if (scenario != null) result.put("names", names);
        result.put("seed", seed);
        var p = new TreeMap<String, Object>();
        probabilities.forEach((profile, values) -> {
            var row = new TreeMap<String, Object>();
            for (int i = 0; i < names.size(); i++) row.put(names.get(i), values[i]);
            p.put(profile, row);
        });
        result.put("role_probabilities", p);
        var w = new TreeMap<String, Object>();
        for (int i = 0; i < names.size(); i++) w.put(names.get(i), openWeights[i]);
        result.put("open_weights", w);
        result.put("retry_multiplier", retryMultiplier());
        return result;
    }
}
