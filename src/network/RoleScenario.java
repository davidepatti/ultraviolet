package network;

import misc.UVConfig;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Rules resolved once for a synthetic network. Role indices follow the declared order. */
public final class RoleScenario {
    public record Range(int min, int max) {
        public Range {
            if (min < 0 || max < min || max == Integer.MAX_VALUE)
                throw new IllegalArgumentException("Invalid channel opening range " + min + ".." + max);
        }
    }
    public record Endpoints(String sender, String recipient) {}

    final List<String> names;
    final long seed;
    final Map<String, double[]> probabilities = new TreeMap<>();
    final double[] peerWeights;
    private final List<Map<String, Range>> openings = new ArrayList<>();
    private final List<LNChannel.Policy> policies = new ArrayList<>();
    private final double[][] feeProbabilities;
    private final double[] sendWeights;
    private final double[] receiveWeights;
    private final double[][] affinity;
    private final String amountLaw;
    public final double rate;

    RoleScenario(UVConfig config) {
        var remaining = new TreeMap<>(config.getEffectiveSettings());
        for (var key : remaining.keySet()) {
            if (key.startsWith("journal.roles.")
                    || key.equals("base_fee_set") || key.matches("profile\\.[^.]+\\.(min|max|mean|median)_ppm_fee"))
                throw new IllegalArgumentException("Unsupported setting " + key
                        + ". Define roles and forwarding policies in the scenario properties.");
        }
        names = Arrays.stream(take(remaining, "role.names").split(",", -1)).map(String::trim).toList();
        if (new HashSet<>(names).size() != names.size()) throw new IllegalArgumentException("Duplicate role name");
        names.forEach(RoleScenario::validateName);
        seed = Long.parseLong(take(remaining, "role.seed"));
        if (seed <= 0) throw new IllegalArgumentException("role.seed must be positive");
        for (String profile : config.getNodeProfiles().keySet()) {
            double[] row = new double[names.size()];
            for (int i = 0; i < row.length; i++) {
                row[i] = weight(remaining, "profile." + profile + ".role_probability." + names.get(i));
            }
            if (Math.abs(Arrays.stream(row).sum() - 1) > 1e-9)
                throw new IllegalArgumentException("Role probabilities must sum to one for profile " + profile);
            probabilities.put(profile, row);
        }
        var policyNames = new TreeSet<String>();
        for (var key : remaining.keySet()) {
            if (key.startsWith("fee_policy.")) {
                String[] parts = key.split("\\.", -1);
                if (parts.length != 3) throw new IllegalArgumentException("Invalid key " + key);
                validateName(parts[1]);
                policyNames.add(parts[1]);
            }
        }
        if (policyNames.isEmpty()) throw new IllegalArgumentException("Define at least one fee_policy");
        for (var name : policyNames) {
            var prefix = "fee_policy." + name;
            int base = Integer.parseInt(take(remaining, prefix + ".base_msat"));
            int ppm = Integer.parseInt(take(remaining, prefix + ".rate_ppm"));
            if (base < 0 || ppm < 0) throw new IllegalArgumentException("Negative forwarding fee in " + prefix);
            policies.add(new LNChannel.Policy(40, base, ppm));
        }
        amountLaw = take(remaining, "demand.amount_law");
        if (!Set.of("uniform_1k_100k", "loguniform_1k_1m", "mixture_90_8_2").contains(amountLaw))
            throw new IllegalArgumentException("Unknown demand.amount_law " + amountLaw);
        rate = weight(remaining, "demand.rate_per_node_per_block");
        if (rate == 0) throw new IllegalArgumentException("Demand rate must be positive");
        double defaultAffinity = remaining.containsKey("demand.default_affinity") ? weight(remaining, "demand.default_affinity") : 1;
        int n = names.size();
        peerWeights = new double[n];
        sendWeights = new double[n];
        receiveWeights = new double[n];
        affinity = new double[n][n];
        feeProbabilities = new double[n][policyNames.size()];
        for (int i = 0; i < n; i++) {
            var prefix = "role." + names.get(i) + ".";
            peerWeights[i] = weight(remaining, prefix + "peer_target_weight");
            if (peerWeights[i] == 0) throw new IllegalArgumentException(prefix + "peer_target_weight must be positive");
            sendWeights[i] = weight(remaining, prefix + "send_weight");
            receiveWeights[i] = weight(remaining, prefix + "receive_weight");
            int j = 0;
            for (var policy : policyNames) {
                String key = prefix + "fee_probability." + policy;
                feeProbabilities[i][j++] = remaining.containsKey(key) ? weight(remaining, key) : 0;
            }
            if (Math.abs(Arrays.stream(feeProbabilities[i]).sum() - 1) > 1e-9)
                throw new IllegalArgumentException(prefix + "fee_probability must sum to one");
            var ranges = new HashMap<String, Range>();
            for (var profile : config.getNodeProfiles().values()) {
                String key = prefix + "open." + profile.getName() + ".";
                int min = remaining.containsKey(key + "min_channels") ? Integer.parseInt(take(remaining, key + "min_channels")) : profile.getIntAttribute("min_channels");
                int max = remaining.containsKey(key + "max_channels") ? Integer.parseInt(take(remaining, key + "max_channels")) : profile.getIntAttribute("max_channels");
                ranges.put(profile.getName(), new Range(min, max));
            }
            openings.add(ranges);
            for (int dest = 0; dest < n; dest++) {
                String key = "demand.affinity." + names.get(i) + "." + names.get(dest);
                affinity[i][dest] = remaining.containsKey(key) ? weight(remaining, key) : defaultAffinity;
            }
        }
        for (var key : remaining.keySet()) {
            if (key.startsWith("role.") || key.startsWith("fee_policy.") || key.startsWith("demand.")
                    || key.matches("profile\\.[^.]+\\.role_.*"))
                throw new IllegalArgumentException("Unknown or conflicting role setting " + key);
        }
        if (Arrays.stream(peerWeights).max().orElseThrow() / Arrays.stream(peerWeights).min().orElseThrow() > Integer.MAX_VALUE / 50)
            throw new IllegalArgumentException("Opening weight ratio exceeds simulator retry limit");
    }

    private static void validateName(String name) {
        if (!name.matches("[a-z][a-z0-9_]*")) throw new IllegalArgumentException("Invalid scenario identifier: " + name);
    }

    private static String take(Map<String, Object> settings, String key) {
        var value = settings.remove(key);
        if (value == null) throw new IllegalArgumentException("Missing " + key);
        return value.toString().trim();
    }

    private static double weight(Map<String, Object> settings, String key) {
        double value = Double.parseDouble(take(settings, key));
        if (!Double.isFinite(value) || value < 0) throw new IllegalArgumentException("Invalid weight for " + key);
        return value;
    }

    static int draw(double[] weights, Random rng) {
        double total = Arrays.stream(weights).sum();
        if (!Double.isFinite(total) || total <= 0) throw new IllegalArgumentException("No feasible weighted draw");
        double u = rng.nextDouble(total);
        for (int i = 0; i < weights.length; i++) {
            if (u < weights[i]) return i;
            u -= weights[i];
        }
        for (int i = weights.length - 1; i >= 0; i--) if (weights[i] > 0) return i;
        throw new AssertionError();
    }

    Range openings(String profile, int role) { return openings.get(role).get(profile); }
    LNChannel.Policy fee(int role, Random rng) { return policies.get(draw(feeProbabilities[role], rng)); }

    public int maxAmount() { return amountLaw.equals("uniform_1k_100k") ? 100_000 : 1_000_000; }

    public int amount(Random rng) {
        return switch (amountLaw) {
            case "uniform_1k_100k" -> rng.nextInt(1_000, 100_001);
            case "loguniform_1k_1m" -> (int) Math.round(Math.exp(rng.nextDouble(Math.log(1_000), Math.log(1_000_000))));
            case "mixture_90_8_2" -> {
                double u = rng.nextDouble();
                if (u < 0.90) yield rng.nextInt(1_000, 100_001);
                if (u < 0.98) yield rng.nextInt(100_001, 500_001);
                yield rng.nextInt(500_001, 1_000_001);
            }
            default -> throw new AssertionError(amountLaw);
        };
    }

    /** Choose a role by total eligible node weight, then a uniform node of that role. */
    public final class Demand {
        private final List<List<String>> groups = new ArrayList<>();
        private final double[] senderMass = new double[names.size()];
        private final double[][] recipientMass = new double[names.size()][names.size()];

        Demand(Map<String, String> assignments) {
            for (var ignored : names) groups.add(new ArrayList<>());
            new TreeMap<>(assignments).forEach((node, role) -> groups.get(names.indexOf(role)).add(node));
            for (int i = 0; i < names.size(); i++) {
                senderMass[i] = groups.get(i).size() * sendWeights[i];
                if (senderMass[i] == 0) continue;
                for (int j = 0; j < names.size(); j++) {
                    int count = groups.get(j).size() - (i == j ? 1 : 0);
                    recipientMass[i][j] = count * receiveWeights[j] * affinity[i][j];
                }
                requirePool(recipientMass[i], "recipients for " + names.get(i));
            }
            requirePool(senderMass, "senders");
        }

        private void requirePool(double[] mass, String pool) {
            double total = Arrays.stream(mass).sum();
            if (!Double.isFinite(total) || total <= 0) throw new IllegalArgumentException("Invalid pool of " + pool);
        }

        public Endpoints sample(Random send, Random receive) {
            int sourceRole = draw(senderMass, send);
            var sources = groups.get(sourceRole);
            int source = send.nextInt(sources.size());
            int destRole = draw(recipientMass[sourceRole], receive);
            var destinations = groups.get(destRole);
            int dest = receive.nextInt(destinations.size() - (sourceRole == destRole ? 1 : 0));
            if (sourceRole == destRole && dest >= source) dest++;
            return new Endpoints(sources.get(source), destinations.get(dest));
        }
    }
}
