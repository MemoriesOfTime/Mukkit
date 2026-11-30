package cn.mukkit.nukkit;

import cn.nukkit.math.Vector3f;
import cn.nukkit.network.protocol.LevelEventPacket;
import cn.nukkit.network.protocol.LevelSoundEventPacket;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

/**
 * The two packet shapes Bedrock uses for sound.
 *
 * <p>They disagree about how much of the identity is a number, and that difference is the whole
 * reason this class exists:</p>
 *
 * <ul>
 *   <li>a {@code LevelEventPacket} in the {@code 1xxx}/{@code 35xx} range names the sound with a
 *       <em>protocol</em> id. The number is what the client reads, Nukkit writes {@code evid} to
 *       the wire untouched, and both sides take it from the same Bedrock table — so 1000 is "click"
 *       on every build. It crosses as an int, on purpose.</li>
 *   <li>a {@code LevelSoundEventPacket} names the sound with a string. Those ids <em>are</em>
 *       renumbered across builds (PocketMine's table has 571 entries, this Nukkit build 608), so
 *       the name is the only form that survives the crossing. {@link #soundId} turns it back into
 *       whatever number this server uses; Nukkit's own {@code encode()} then decides per client
 *       protocol whether to write the name or an older numeric id.</li>
 * </ul>
 *
 * <p>The name table is built by reflection rather than hardcoded: {@code getSoundName()} is
 * Nukkit's own id-to-name view, so the table can never drift from the jar this plugin is loaded
 * into. A name Nukkit does not have (PocketMine ships seven education-edition names it lacks) is
 * reported and dropped, never substituted.</p>
 */
final class SoundRouting {

    private SoundRouting() {
    }

    /**
     * A sound level event, where the id is already the wire value.
     *
     * @throws IllegalArgumentException when the id is outside the sound ranges
     */
    static LevelEventPacket levelEvent(Map<String, Object> fields) {
        int event = integer(fields, "event", -1);
        if (!isSoundEvent(event)) {
            //The host gates this too; checking again is cheap and keeps the guarantee local to
            //the code that actually writes the packet. 2xxx and 36xx must never land here: one is
            //a particle family, the other carries a block state id.
            throw new IllegalArgumentException("level event " + event + " is not in the sound ranges");
        }
        LevelEventPacket packet = new LevelEventPacket();
        packet.evid = event;
        packet.data = integer(fields, "data", 0);
        packet.x = (float) number(fields.get("x"));
        packet.y = (float) number(fields.get("y"));
        packet.z = (float) number(fields.get("z"));
        return packet;
    }

    /**
     * A named sound.
     *
     * @throws IllegalArgumentException when the name is not one Nukkit knows
     */
    static LevelSoundEventPacket levelSound(Map<String, Object> fields) {
        String name = string(fields, "sound", "");
        Integer sound = soundId(name);
        if (sound == null) {
            throw new IllegalArgumentException("unknown sound name: '" + name + "'");
        }
        LevelSoundEventPacket packet = new LevelSoundEventPacket();
        packet.sound = sound;
        packet.x = (float) number(fields.get("x"));
        packet.y = (float) number(fields.get("y"));
        packet.z = (float) number(fields.get("z"));
        packet.extraData = integer(fields, "extraData", -1);
        packet.entityIdentifier = string(fields, "entityType", ":");
        packet.isBabyMob = bool(fields, "isBabyMob", false);
        //Bedrock calls this field "disable relative volume"; the client uses it to skip distance
        //attenuation. Nukkit spells the same bit `isGlobal`. One wire field, two names.
        packet.isGlobal = bool(fields, "disableRelativeVolume", false);
        packet.entityUniqueId = longValue(fields, "actorUniqueId", -1L);
        Object fireX = fields.get("fireX");
        if (fireX instanceof Number fx) {
            packet.fireAtPosition = new Vector3f(
                    fx.floatValue(),
                    (float) number(fields.get("fireY")),
                    (float) number(fields.get("fireZ")));
        }
        return packet;
    }

    /**
     * The sound id this Nukkit build uses for a PocketMine name, or {@code null}.
     */
    static Integer soundId(String name) {
        return Names.BY_NAME.get(name);
    }

    /** How many names this build resolved — the check prints it, so drift is visible. */
    static int knownNames() {
        return Names.BY_NAME.size();
    }

    /**
     * `1xxx` is the sound block, `35xx` the cauldron and redstone sounds. `2xxx` is particles and
     * `36xx` is block-break progress, which carries a block state id and must not be forwarded as
     * a sound. Kept in step with `PmRuntime::isSoundEvent()`.
     */
    static boolean isSoundEvent(int id) {
        return (id >= 1000 && id < 2000) || (id >= 3500 && id < 3600);
    }

    /**
     * Nukkit's own name view, inverted.
     *
     * <p>Two ids can share a name — this build has forty aliases for {@code "undefined"} — so the
     * lowest id wins, which is the canonical entry. Aliases encode to the same string anyway for
     * any client new enough to receive names at all.</p>
     */
    private static final class Names {

        static final Map<String, Integer> BY_NAME = build();

        private static Map<String, Integer> build() {
            Map<String, Integer> byName = new HashMap<>(640);
            for (Field field : LevelSoundEventPacket.class.getFields()) {
                if (field.getType() != int.class || !field.getName().startsWith("SOUND_")) {
                    continue;
                }
                int id;
                try {
                    id = field.getInt(null);
                } catch (IllegalAccessException e) {
                    continue;
                }
                String name = LevelSoundEventPacket.getSoundName(id);
                if (name == null || name.isEmpty() || "undefined".equals(name)) {
                    continue;
                }
                byName.merge(name, id, Math::min);
            }
            return Map.copyOf(byName);
        }
    }

    private static String string(Map<String, Object> fields, String key, String fallback) {
        Object value = fields.get(key);
        return value instanceof String text ? text : fallback;
    }

    private static int integer(Map<String, Object> fields, String key, int fallback) {
        Object value = fields.get(key);
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static long longValue(Map<String, Object> fields, String key, long fallback) {
        Object value = fields.get(key);
        return value instanceof Number number ? number.longValue() : fallback;
    }

    private static boolean bool(Map<String, Object> fields, String key, boolean fallback) {
        Object value = fields.get(key);
        return value instanceof Boolean flag ? flag : fallback;
    }

    private static double number(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0.0d;
    }
}
