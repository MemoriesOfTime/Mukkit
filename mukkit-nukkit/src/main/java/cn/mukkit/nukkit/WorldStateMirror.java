package cn.mukkit.nukkit;

import cn.nukkit.Player;
import cn.nukkit.Server;
import cn.nukkit.level.Level;
import cn.nukkit.level.Position;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * Keeps the host's view of a world's clock aligned with Nukkit's.
 *
 * <p>PocketMine's {@code World::tick()} never runs under this bridge, so its clock is frozen at
 * whatever it was created with unless somebody sets it. A plugin asking {@code $world->getTime()}
 * would get 6000 forever, and {@code $world->setTime(0)} would change a number nobody sees. Both
 * are fixed by the same mirror.</p>
 *
 * <p>Only worlds with a bridged player are polled: the host would otherwise create a {@code World}
 * for every level on the server, including the ones no plugin can reach. Time advances every tick
 * on the Nukkit side, so this writes one small op per world per interval - that is the cost of a
 * clock that agrees, and it is why the interval is a second rather than a tick.</p>
 */
final class WorldStateMirror {

    /** A world clock is not a physics simulation; one second is plenty for day/night logic. */
    private static final int INTERVAL = Math.max(1, Integer.getInteger("mukkit.worldInterval", 20));

    /** Sub-millimetre: two coordinate pipelines disagree below this. */
    private static final double POSITION_EPSILON = 0.001;

    private final Server server;
    private final Queue<Map<String, Object>> inbound;
    private final java.util.function.BooleanSupplier enabled;

    private final Map<String, Map<String, Object>> shadow = new LinkedHashMap<>();
    private final Set<String> reported = new HashSet<>();

    private int tick;

    WorldStateMirror(Server server, Queue<Map<String, Object>> inbound, java.util.function.BooleanSupplier enabled) {
        this.server = server;
        this.inbound = inbound;
        this.enabled = enabled;
    }

    /** A new host knows nothing about any clock; the next poll sends every world it can see. */
    void forgetAll() {
        shadow.clear();
        reported.clear();
    }

    void poll() {
        if (!enabled.getAsBoolean()) {
            return;
        }
        if (++tick % INTERVAL != 0) {
            return;
        }

        Map<String, Level> levels = new LinkedHashMap<>();
        for (Player player : server.getOnlinePlayers().values()) {
            Level level = player.getLevel();
            if (level != null) {
                levels.putIfAbsent(level.getName(), level);
            }
        }

        for (Map.Entry<String, Level> entry : levels.entrySet()) {
            Map<String, Object> after = snapshot(entry.getValue());
            Map<String, Object> before = shadow.put(entry.getKey(), after);
            // No shadow means the host has never been told this world's clock; an empty map makes
            // the diff report every field, which is exactly the first copy.
            Map<String, Object> changed = diff(before == null ? Map.of() : before, after);
            if (changed.isEmpty()) {
                continue;
            }
            Map<String, Object> frame = new LinkedHashMap<>(4);
            frame.put("k", "world.state");
            frame.put("world", entry.getKey());
            frame.put("s", changed);
            inbound.add(frame);
        }
        shadow.keySet().retainAll(levels.keySet());
    }

    /** Applies a clock the host pushed, then re-reads the level into the shadow. */
    @SuppressWarnings("unchecked")
    void apply(Map<String, Object> op) {
        String world = String.valueOf(op.get("world"));
        Level level = server.getLevelByName(world);
        if (level == null) {
            // The host only names worlds it was told about, so this is a host that is older than
            // the level list or a level that was unloaded under it. Say it once; do not invent.
            report("no level named " + world);
            return;
        }
        if (!(op.get("s") instanceof Map<?, ?> raw)) {
            return;
        }
        Map<String, Object> state = (Map<String, Object>) raw;

        if (state.containsKey("time")) {
            level.setTime((int) number(state.get("time")));
        }
        if (state.containsKey("stopped")) {
            if (Boolean.TRUE.equals(state.get("stopped"))) {
                level.stopTime();
            } else {
                level.startTime();
            }
        }
        if (state.containsKey("spawn")) {
            double[] spawn = vector(state.get("spawn"));
            if (spawn == null) {
                report("spawn must be [x, y, z]");
            } else {
                level.setSpawnLocation(new Position(spawn[0], spawn[1], spawn[2]));
            }
        }
        if (state.containsKey("difficulty")) {
            int difficulty = (int) number(state.get("difficulty"));
            // Bedrock's range. Clamping would turn a broken frame into a difficulty nobody asked
            // for; the host hears about it instead.
            if (difficulty < 0 || difficulty > 3) {
                report("difficulty " + state.get("difficulty") + " is outside 0-3");
            } else {
                // Nukkit has one difficulty for the whole server, PocketMine one per world. The
                // collapse is deliberate: writing any world's value sets the server's, and the
                // next poll reports that value for every world (see protocol.md).
                server.setDifficulty(difficulty);
            }
        }

        shadow.put(world, snapshot(level));
    }

    // ---------------------------------------------------------------- pure helpers

    /**
     * What changed, field by field.
     *
     * <p>Package-private and static so the grouping can be checked without a server: which fields
     * travel together is the part that silently breaks, not the two getters.</p>
     */
    static Map<String, Object> diff(Map<String, Object> before, Map<String, Object> after) {
        Map<String, Object> changed = new LinkedHashMap<>(5);
        if (number(before.get("time")) != number(after.get("time"))) {
            changed.put("time", after.get("time"));
        }
        if (Boolean.TRUE.equals(before.get("stopped")) != Boolean.TRUE.equals(after.get("stopped"))) {
            changed.put("stopped", after.get("stopped"));
        }
        if (!sameSpawn(before.get("spawn"), after.get("spawn"))) {
            changed.put("spawn", after.get("spawn"));
        }
        if (number(before.get("difficulty")) != number(after.get("difficulty"))) {
            changed.put("difficulty", after.get("difficulty"));
        }
        return changed;
    }

    /**
     * A spawn is three numbers that belong together: reporting them separately would let a
     * half-applied frame exist, and a spawn is a place, not three independent settings.
     */
    static boolean sameSpawn(Object before, Object after) {
        double[] left = vector(before);
        double[] right = vector(after);
        if (left == null || right == null) {
            return left == right;
        }
        return Math.abs(left[0] - right[0]) <= POSITION_EPSILON
                && Math.abs(left[1] - right[1]) <= POSITION_EPSILON
                && Math.abs(left[2] - right[2]) <= POSITION_EPSILON;
    }

    /** @return double[]|null null when the value is not three numbers */
    static double[] vector(Object value) {
        if (!(value instanceof List<?> list) || list.size() != 3) {
            return null;
        }
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            if (!(list.get(i) instanceof Number number)) {
                return null;
            }
            out[i] = number.doubleValue();
        }
        return out;
    }

    private static Map<String, Object> snapshot(Level level) {
        Position spawn = level.getSpawnLocation();
        Map<String, Object> state = new LinkedHashMap<>(5);
        state.put("time", level.getTime());
        state.put("stopped", level.stopTime);
        state.put("spawn", List.of(spawn.getX(), spawn.getY(), spawn.getZ()));
        // Server-wide on this side, per-world on the host's. Reported for every world so a
        // plugin's `getDifficulty()` is not a constant; the collapse is documented in protocol.md.
        state.put("difficulty", level.getServer().getDifficulty());
        return state;
    }

    private static double number(Object value) {
        return value instanceof Number n ? n.doubleValue() : 0.0;
    }

    private void report(String message) {
        if (reported.add(message)) {
            System.out.println("[mukkit] world.state: " + message + " (further occurrences suppressed)");
        }
    }
}
