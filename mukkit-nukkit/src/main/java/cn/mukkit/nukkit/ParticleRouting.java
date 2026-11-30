package cn.mukkit.nukkit;

import cn.nukkit.GameVersion;
import cn.nukkit.Player;
import cn.nukkit.level.Level;
import cn.nukkit.level.particle.Particle;
import cn.nukkit.math.Vector3f;
import cn.nukkit.network.protocol.DataPacket;
import cn.nukkit.network.protocol.LevelEventPacket;
import cn.nukkit.network.protocol.SpawnParticleEffectPacket;

import java.util.Map;
import java.util.Optional;

/**
 * The two packet shapes Bedrock uses for particles.
 *
 * <p>A built-in particle is a {@code LevelEventPacket} whose id has the particle bit set: the
 * client looks the id up in its own table and reads one int of extra data (a colour for dust, a
 * count or scale for critical). A named effect is a {@code SpawnParticleEffectPacket}, where the
 * string is looked up by the client and the packet says which dimension it belongs to.</p>
 *
 * <p>Two things are the recipient's, not the sender's, and both are fixed up in
 * {@link #forPlayer(DataPacket, Player)}:</p>
 *
 * <ul>
 *   <li>the particle id. Nukkit's own {@code Particle::encode()} remaps a handful of ids per
 *       protocol version, and shifts everything past a certain point by one for NetEase clients.
 *       PocketMine's table is the current-version one, so an id that is not remapped here is a
 *       <em>different particle</em> on an old or NetEase client - not a missing one.</li>
 *   <li>the dimension. PocketMine's packet carries whatever the plugin put in it (overworld by
 *       default); a client drops an effect that claims to be in another dimension.</li>
 * </ul>
 */
final class ParticleRouting {

    private ParticleRouting() {
    }

    /**
     * @throws IllegalArgumentException when the particle name is not one Nukkit knows
     */
    static LevelEventPacket levelEvent(Map<String, Object> fields) {
        String name = string(fields, "particle", "");
        Integer id = Particle.getParticleIdByName(name);
        if (id == null) {
            //Not "skip it quietly": a name that does not resolve is a bridge bug or a plugin
            //typo, and both are worth one line in the log.
            throw new IllegalArgumentException("unknown particle name: '" + name + "'");
        }
        LevelEventPacket packet = new LevelEventPacket();
        packet.evid = LevelEventPacket.EVENT_ADD_PARTICLE_MASK | id;
        packet.data = integer(fields, "data", 0);
        packet.x = (float) number(fields.get("x"));
        packet.y = (float) number(fields.get("y"));
        packet.z = (float) number(fields.get("z"));
        return packet;
    }

    /**
     * The named-effect shape. The dimension is the overworld here and is replaced per recipient by
     * {@link #forPlayer}: the mapper has no player to ask, and inventing "whatever level this is"
     * would be inventing data.
     */
    static SpawnParticleEffectPacket effect(Map<String, Object> fields) {
        SpawnParticleEffectPacket packet = new SpawnParticleEffectPacket();
        packet.identifier = string(fields, "particleName", "");
        if (packet.identifier.isEmpty()) {
            throw new IllegalArgumentException("named particle without an identifier");
        }
        packet.uniqueEntityId = (long) integer(fields, "actorUniqueId", -1);
        packet.position = new Vector3f(
                (float) number(fields.get("x")),
                (float) number(fields.get("y")),
                (float) number(fields.get("z")));
        packet.dimensionId = Level.DIMENSION_OVERWORLD;
        Object molang = fields.get("molang");
        packet.molangVariablesJson = molang instanceof String text && !text.isEmpty()
                ? Optional.of(text)
                : Optional.empty();
        return packet;
    }

    /**
     * The same packet, adjusted for one recipient. Returns the argument itself when nothing needs
     * changing, so the common case stays allocation-free. A fresh packet is returned otherwise:
     * one packet object is shared by every recipient, and mutating it would hand the next player
     * the previous player's id.
     */
    static DataPacket forPlayer(DataPacket packet, GameVersion version, int dimensionId) {
        if (packet instanceof LevelEventPacket event) {
            if ((event.evid & LevelEventPacket.EVENT_ADD_PARTICLE_MASK)
                    != LevelEventPacket.EVENT_ADD_PARTICLE_MASK) {
                //A sound, not a particle. Its id is a protocol constant that means the same thing
                //to every client (see SoundRouting), so there is nothing to remap — and masking
                //one would OR the particle bit on and turn a sound into an unrelated particle.
                return event;
            }
            int base = event.evid & ~LevelEventPacket.EVENT_ADD_PARTICLE_MASK;
            int evid = LevelEventPacket.EVENT_ADD_PARTICLE_MASK
                    | Particle.getMultiversionId(version, base);
            if (evid == event.evid) {
                return event;
            }
            LevelEventPacket copy = new LevelEventPacket();
            copy.evid = evid;
            copy.x = event.x;
            copy.y = event.y;
            copy.z = event.z;
            copy.data = event.data;
            return copy;
        }
        if (packet instanceof SpawnParticleEffectPacket effect) {
            if (effect.dimensionId == dimensionId) {
                return effect;
            }
            SpawnParticleEffectPacket copy = new SpawnParticleEffectPacket();
            copy.identifier = effect.identifier;
            copy.uniqueEntityId = effect.uniqueEntityId;
            copy.position = effect.position;
            copy.molangVariablesJson = effect.molangVariablesJson;
            copy.dimensionId = dimensionId;
            return copy;
        }
        return packet;
    }

    /**
     * The recipient's version and the dimension of the level it is standing in.
     *
     * <p>Both come from the player because the packet cannot know them: a plugin sends one packet
     * to a session, and the session belongs to exactly one client in exactly one level.</p>
     */
    static DataPacket forPlayer(DataPacket packet, Player player) {
        Level level = player.getLevel();
        int dimension = level != null ? level.getDimension() : Level.DIMENSION_OVERWORLD;
        GameVersion version = player.getGameVersion() != null
                ? player.getGameVersion()
                : GameVersion.getLastVersion();
        return forPlayer(packet, version, dimension);
    }

    private static String string(Map<String, Object> fields, String key, String fallback) {
        Object value = fields.get(key);
        return value instanceof String text ? text : fallback;
    }

    private static int integer(Map<String, Object> fields, String key, int fallback) {
        Object value = fields.get(key);
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static double number(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0.0d;
    }
}
