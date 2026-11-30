package cn.mukkit.nukkit;

import java.util.Map;

/**
 * Offline checks for {@link WorldStateMirror}'s diff.
 *
 * <p>The two fields are independent: a clock that keeps running must not drag the "stopped" flag
 * along, and a plugin pausing the clock must not send a time value that then overwrites Nukkit's
 * (which is a tick ahead by the time it arrives). Getting the grouping wrong would be invisible
 * in normal play - the world would just occasionally jump - so it is pinned here.</p>
 */
public final class WorldStateCheck {

    private static int checks;
    private static int failures;

    public static void main(String[] args) {
        check("an unchanged clock reports nothing",
                WorldStateMirror.diff(clock(1000L, false), clock(1000L, false)).isEmpty());

        Map<String, Object> running = WorldStateMirror.diff(clock(1000L, false), clock(1020L, false));
        check("a running clock reports time alone", running.keySet().equals(java.util.Set.of("time")));
        check("and carries the new value", number(running.get("time")) == 1020.0);

        Map<String, Object> stopped = WorldStateMirror.diff(clock(1000L, false), clock(1000L, true));
        check("pausing reports the flag alone", stopped.keySet().equals(java.util.Set.of("stopped")));
        check("and the flag is true", Boolean.TRUE.equals(stopped.get("stopped")));

        Map<String, Object> resumed = WorldStateMirror.diff(clock(1000L, true), clock(1000L, false));
        check("resuming reports the flag alone", resumed.keySet().equals(java.util.Set.of("stopped")));
        check("and the flag is false", Boolean.FALSE.equals(resumed.get("stopped")));

        Map<String, Object> both = WorldStateMirror.diff(clock(5L, false), clock(6L, true));
        check("a jump and a pause travel together",
                both.keySet().equals(java.util.Set.of("time", "stopped")));

        // JSON gives Long for an integral value and Double for a fractional one; the compare must
        // not depend on which.
        check("integers and doubles compare as numbers",
                WorldStateMirror.diff(clock(1000L, false), clock(1000.0, false)).isEmpty());

        // ---------------------------------------------------------------- spawn and difficulty
        Map<String, Object> here = world(1000L, false, 0.5, 64.0, 0.5, 1);
        Map<String, Object> moved = WorldStateMirror.diff(here, world(1000L, false, 10.5, 70.0, -4.25, 1));
        check("a spawn move reports the whole spawn", moved.keySet().equals(java.util.Set.of("spawn")));
        check("and carries all three coordinates", WorldStateMirror.vector(moved.get("spawn"))[2] == -4.25);
        check("sub-millimetre spawn jitter is not a move",
                WorldStateMirror.diff(here, world(1000L, false, 0.5005, 64.0, 0.5, 1)).isEmpty());
        check("the spawn is three numbers, never two",
                WorldStateMirror.vector(java.util.List.of(1, 2)) == null);

        check("a difficulty change travels alone",
                WorldStateMirror.diff(here, world(1000L, false, 0.5, 64.0, 0.5, 3))
                        .keySet().equals(java.util.Set.of("difficulty")));

        // A frame from an older adapter has neither field. "Missing" must not read as "moved to
        // zero", or every world would jump its spawn on the first tick after an upgrade.
        check("a frame without the new fields reports nothing",
                WorldStateMirror.diff(clock(1000L, false), clock(1000L, false)).isEmpty());
        check("a frame that gains them reports both",
                WorldStateMirror.diff(clock(1000L, false), world(1000L, false, 0.5, 64.0, 0.5, 1))
                        .keySet().equals(java.util.Set.of("spawn", "difficulty")));

        System.out.println("world-state " + (failures == 0 ? "PASS" : "FAILED")
                + " (" + checks + " checks)");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static Map<String, Object> clock(Number time, boolean stopped) {
        return Map.of("time", time, "stopped", stopped);
    }

    /** A full world snapshot, in the shape {@code WorldStateMirror.snapshot()} produces. */
    private static Map<String, Object> world(Number time, boolean stopped,
                                             double spawnX, double spawnY, double spawnZ, int difficulty) {
        Map<String, Object> state = new java.util.LinkedHashMap<>();
        state.put("time", time);
        state.put("stopped", stopped);
        state.put("spawn", java.util.List.of(spawnX, spawnY, spawnZ));
        state.put("difficulty", difficulty);
        return state;
    }

    private static double number(Object value) {
        return value instanceof Number n ? n.doubleValue() : 0.0;
    }

    private static void check(String label, boolean ok) {
        checks++;
        if (ok) {
            System.out.println("ok    " + label);
        } else {
            failures++;
            System.out.println("FAIL  " + label);
        }
    }

    private WorldStateCheck() {
    }
}
