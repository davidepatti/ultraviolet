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
 * Assignment uses its own named seed ({@code journal.roles.seed}) so the network RNG stream is untouched.
 */
public final class PaymentRoles {
    private final RoleScenario scenario;
    private final Map<String, LNChannel.Policy> nodeFees = new HashMap<>();
    private final long seed;
    private final Map<String, double[]> probabilities;   // profile -> P(role) in declared order
    private final double maxOpenWeight;
    private final Map<String, String> assigned = new LinkedHashMap<>();

    private PaymentRoles(long seed, RoleScenario scenario, Map<String, double[]> probabilities) {
        this.seed = seed;
        this.scenario = scenario;
        this.probabilities = probabilities;
        this.maxOpenWeight = Arrays.stream(scenario.peerWeights).max().orElseThrow();
    }

    /** Synthetic networks must declare an ordered registry and a conditional distribution per profile. */
    public static PaymentRoles fromConfig(UVConfig config) {
        var settings = config.getEffectiveSettings();
        var scenario = new RoleScenario(config);
        long seed = Long.parseLong(required(settings, "journal.roles.seed"));
        if (seed <= 0) throw new IllegalArgumentException("journal.roles.seed must be positive");
        Map<String, double[]> probabilities = new TreeMap<>();
        for (String profile : config.getNodeProfiles().keySet()) {
            double[] row = new double[scenario.names.size()];
            for (int i = 0; i < row.length; i++) {
                String key = "profile." + profile + ".role_" + scenario.names.get(i);
                row[i] = Double.parseDouble(required(settings, key));
                if (!Double.isFinite(row[i]) || row[i] < 0)
                    throw new IllegalArgumentException("Invalid role probability for " + key);
            }
            if (Math.abs(Arrays.stream(row).sum() - 1) > 1e-9)
                throw new IllegalArgumentException("Role probabilities must sum to one for profile " + profile);
            probabilities.put(profile, row);
        }
        return new PaymentRoles(seed, scenario, probabilities);
    }

    private static String required(Map<String, Object> settings, String key) {
        Object value = settings.get(key);
        if (value == null || String.valueOf(value).isBlank()) throw new IllegalArgumentException("Missing " + key);
        return String.valueOf(value).trim();
    }

    /** Called once per node, in creation order, on the single bootstrap thread. */
    public synchronized String assign(String pubkey, UVConfig.NodeProfile profile) {
        if (assigned.containsKey(pubkey)) throw new IllegalStateException("Role already assigned: " + pubkey);
        double[] p = probabilities.get(profile.getName());
        if (p == null) throw new IllegalStateException("No role probabilities for profile " + profile.getName());
        int index = RoleScenario.draw(p, stream(seed, "role:" + pubkey));
        String role = scenario.names.get(index);
        nodeFees.put(pubkey, scenario.fee(index, stream(seed, "fee:" + pubkey)));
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

    public List<String> names() { return scenario.names; }
    public RoleScenario scenario() { return scenario; }
    public RoleScenario.Demand demand() { return scenario.new Demand(assignments()); }
    public RoleScenario.Range openings(UVNode node) {
        return scenario.openings(node.getProfile().getName(), scenario.names.indexOf(roleOf(node.getPubKey())));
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
        return scenario.peerWeights[scenario.names.indexOf(roleOf(pubkey))] / maxOpenWeight;
    }

    /** Retry multiplier keeping the expected number of profile matches comparable to the role-free bootstrap. */
    public int retryMultiplier() {
        double min = Arrays.stream(scenario.peerWeights).min().orElseThrow();
        return (int) Math.ceil(maxOpenWeight / min);
    }

    public synchronized Map<String, String> assignments() { return Collections.unmodifiableMap(new TreeMap<>(assigned)); }

    public Map<String, Object> description() {
        var result = new TreeMap<String, Object>();
        result.put("version", "journal-payment-roles-v2");
        var names = scenario.names;
        result.put("names", names);
        result.put("seed", seed);
        var p = new TreeMap<String, Object>();
        probabilities.forEach((profile, values) -> {
            var row = new TreeMap<String, Object>();
            for (int i = 0; i < names.size(); i++) row.put(names.get(i), values[i]);
            p.put(profile, row);
        });
        result.put("role_probabilities", p);
        var w = new TreeMap<String, Object>();
        for (int i = 0; i < names.size(); i++) w.put(names.get(i), scenario.peerWeights[i]);
        result.put("open_weights", w);
        result.put("retry_multiplier", retryMultiplier());
        return result;
    }
}
