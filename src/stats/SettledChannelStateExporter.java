package stats;

import misc.CryptoKit;
import misc.json.Json;
import misc.json.JsonArray;
import misc.json.JsonObject;
import network.LNChannel;
import network.UVChannel;
import network.UVNetwork;
import network.UVNode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Public graph, balance truth and private state at a settled checkpoint. */
public final class SettledChannelStateExporter {
    public record Records(JsonArray nodes, JsonArray channels, JsonArray truth, String fingerprint) {}
    public record Capture(JsonObject publicGraph, JsonObject truth, JsonObject privateState) {}

    private SettledChannelStateExporter() {}

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static JsonObject policy(LNChannel.Policy policy, String context) {
        require(policy != null, "Missing directional policy: " + context);
        require(policy.getBaseFee() >= 0 && policy.getFeePpm() >= 0,
                "Negative directional fee: " + context);
        return JsonObject.of("fee_base_msat", policy.getBaseFee(), "fee_rate_milli_msat", policy.getFeePpm());
    }

    private static void checkEndpointGraph(UVNode node, UVChannel channel, String source, String destination) {
        var edges = node.getChannelGraph().getAdjMap().get(source);
        require(edges != null, "Missing endpoint graph vertex: " + source);
        var matching = edges.stream().filter(edge -> edge.id().equals(channel.getChannelId())).toList();
        require(matching.size() == 1, "Missing/duplicate endpoint graph channel: " + channel.getChannelId());
        var edge = matching.getFirst();
        require(edge.source().equals(source) && edge.destination().equals(destination)
                        && edge.capacity() == channel.getCapacity(), "Endpoint graph topology mismatch");
        require(policy(edge.policy(), source).equals(policy(channel.getPolicy(source), source))
                        && edge.policy().getCLTVDelta() == channel.getPolicy(source).getCLTVDelta(),
                "Endpoint graph policy mismatch: " + node.getPubKey() + "/" + channel.getChannelId());
    }

    /** Pure validation/serialization, also usable with handcrafted test fixtures.
     * Calling this alone is NOT evidence of a stopped simulator; build() enforces that boundary.
     */
    public static Records validateRecords(List<UVNode> nodeList) {
        Map<String, UVNode> nodes = new TreeMap<>();
        Map<String, UVChannel> channels = new TreeMap<>();
        for (UVNode node : nodeList) {
            require(node.getPubKey() != null && node.getPubKey().matches("[A-Za-z0-9_-]+"), "Noncanonical node ID");
            require(nodes.putIfAbsent(node.getPubKey(), node) == null, "Duplicate node ID");
            require(node.unsettledState().isEmpty(), "Unsettled node: " + node.getPubKey());
            for (var entry : node.getChannels().entrySet()) {
                UVChannel channel = entry.getValue();
                require(entry.getKey().equals(channel.getChannelId()), "Channel map key mismatch");
                require(node.getPubKey().equals(channel.getNode1PubKey())
                        || node.getPubKey().equals(channel.getNode2PubKey()), "Channel in unrelated node");
                var previous = channels.putIfAbsent(channel.getChannelId(), channel);
                require(previous == null || previous == channel, "Duplicate channel ID with distinct objects");
            }
        }
        require(!nodes.isEmpty() && !channels.isEmpty(), "Empty public graph");
        // Opaque public IDs do not encode the opening funder as UV's original channel names do.
        Map<String, UVChannel> opaqueChannels = new TreeMap<>();
        channels.forEach((id, channel) -> {
            String opaqueId = "jch-" + CryptoKit.sha256Hex(id.getBytes(StandardCharsets.UTF_8));
            require(opaqueChannels.putIfAbsent(opaqueId, channel) == null, "Opaque channel ID collision");
        });
        JsonArray publicNodes = new JsonArray();
        publicNodes.addAll(nodes.keySet());
        JsonArray publicChannels = new JsonArray();
        JsonArray truth = new JsonArray();
        for (var entry : opaqueChannels.entrySet()) {
            String id = entry.getKey();
            UVChannel channel = entry.getValue();
            String a = channel.getNode1PubKey(), b = channel.getNode2PubKey();
            require(a.compareTo(b) < 0 && nodes.containsKey(a) && nodes.containsKey(b), "Invalid channel endpoints");
            require(nodes.get(a).getChannels().get(channel.getChannelId()) == channel
                    && nodes.get(b).getChannels().get(channel.getChannelId()) == channel, "Endpoint channel views disagree");
            int ba = channel.getBalance(a), bb = channel.getBalance(b), capacity = channel.getCapacity();
            require(ba >= 0 && bb >= 0 && capacity > 0 && (long) ba + bb == capacity, "Capacity conservation violation");
            require(channel.getReserve() == capacity / 100, "Unexpected channel reserve");
            require(channel.getPending(a) == 0 && channel.getPending(b) == 0, "Pending channel HTLC amount");
            for (UVNode node : List.of(nodes.get(a), nodes.get(b))) {
                checkEndpointGraph(node, channel, a, b);
                checkEndpointGraph(node, channel, b, a);
            }
            publicChannels.add(JsonObject.of("channel_id", id, "a", a, "b", b, "capacity_sat", capacity,
                    "a_to_b", policy(channel.getPolicy(a), a), "b_to_a", policy(channel.getPolicy(b), b)));
            truth.add(JsonObject.of("channel_id", id, "balance_a_sat", ba, "balance_b_sat", bb,
                    "reserve_sat", channel.getReserve(), "pending_a_sat", 0, "pending_b_sat", 0,
                    "commitment_number", channel.getLastCommitNumber()));
        }
        String fingerprint = CryptoKit.sha256Hex(Json.canonical(JsonObject.of("nodes", publicNodes, "channels", publicChannels)).getBytes(StandardCharsets.UTF_8));
        return new Records(publicNodes, publicChannels, truth, fingerprint);
    }

    public static Capture build(UVNetwork network, String topologyId, String checkpoint, JsonObject provenance) {
        return build(network, topologyId, checkpoint, provenance, "journal-ot");
    }

    public static Capture buildEvenSplit(UVNetwork network, String topologyId, String checkpoint, JsonObject provenance) {
        return build(network, topologyId, checkpoint, provenance, "journal-s50");
    }

    private static Capture build(UVNetwork network, String topologyId, String checkpoint, JsonObject provenance, String prefix) {
        require(network.isPaused(), "Settled traffic capture barrier not established");
        require(network.getUVNodeList().size() == network.getConfig().bootstrap_nodes, "Bootstrap node count mismatch");
        Records records = validateRecords(new ArrayList<>(network.getUVNodeList().values()));
        Map<String, Object> profiles = new TreeMap<>();
        Map<String, Object> policies = new TreeMap<>();
        for (UVNode node : network.getUVNodeList().values()) {
            require(node.getProfile() != null, "Missing persistent profile");
            profiles.put(node.getPubKey(), JsonObject.of("profile", node.getProfile().getName(),
                    "onchain_balance_sat", node.getOnChainBalance()));
            for (UVChannel channel : node.getChannels().values()) {
                String id = "jch-" + CryptoKit.sha256Hex(channel.getChannelId().getBytes(StandardCharsets.UTF_8));
                policies.put(id, JsonObject.of("a_cltv", channel.getPolicy(channel.getNode1PubKey()).getCLTVDelta(),
                        "b_cltv", channel.getPolicy(channel.getNode2PubKey()).getCLTVDelta()));
            }
        }
        JsonObject privateState = JsonObject.of("schema", prefix + "-private-v1", "topology_id", topologyId,
                "profiles", profiles, "routing_policies", policies);
        String structuralHash = CryptoKit.sha256Hex(Json.canonical(JsonObject.of("public_fingerprint", records.fingerprint(),
                "private_state", privateState)).getBytes(StandardCharsets.UTF_8));
        JsonObject publicGraph = JsonObject.of("schema", prefix + "-public-v1", "topology_id", topologyId,
                "nodes", records.nodes(), "channels", records.channels());
        JsonObject truth = JsonObject.of("schema", prefix + "-truth-v1", "topology_id", topologyId,
                "checkpoint", checkpoint, "public_fingerprint", records.fingerprint(),
                "structural_fingerprint", structuralHash, "settled", true,
                "channels", records.truth(), "provenance", provenance);
        return new Capture(publicGraph, truth, privateState);
    }
}
