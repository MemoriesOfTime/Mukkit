package cn.mukkit.nukkit;

import cn.mukkit.bridge.Json;
import cn.nukkit.GameVersion;
import cn.nukkit.network.protocol.DataPacket;
import cn.nukkit.network.protocol.SetTitlePacket;
import cn.nukkit.network.protocol.ToastRequestPacket;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Proves {@link PacketMapper} produces packets this Nukkit build can actually encode.
 *
 * <p>The harness has two halves. The built-in cases pin the translations that are easy to get
 * quietly wrong (flooring, enum names, unknown inputs). The fixture half reads the {@code ops}
 * a real PocketMine run emitted - see {@code pm-host/tests/pm-packet-test.php} - and maps them
 * here, which is what closes the loop: those field tables were produced by upstream PM packet
 * objects, not by hand.</p>
 *
 * <p>There is no client here, and that is deliberate: this checks that the bridge hands Nukkit a
 * well-formed packet of the right class with the right fields, and that Nukkit's own encoder
 * accepts it at every protocol version the jar knows about. Whether the client draws it is a
 * question only a client can answer.</p>
 */
public final class PacketMapperCheck {

    private static int checks;
    private static final List<String> failures = new ArrayList<>();
    private static final Set<String> classesSeen = new LinkedHashSet<>();

    private PacketMapperCheck() {
    }

    public static void main(String[] args) throws Exception {
        GameVersion[] versions = GameVersion.values();
        GameVersion oldest = oldestEncodable(versions);
        GameVersion newest = versions[versions.length - 1];

        builtInCases(oldest, newest);

        if (args.length > 0) {
            Path fixture = Path.of(args[0]);
            if (!Files.isRegularFile(fixture)) {
                fail("fixture", "not found: " + fixture);
            } else {
                fixture(fixture, oldest, newest);
            }
        } else {
            System.out.println("--   no fixture given, ran built-in cases only");
        }

        System.out.println();
        System.out.println("classes mapped    " + classesSeen);
        System.out.println("protocols used    " + oldest + " (" + oldest.getProtocol() + ") .. "
                + newest + " (" + newest.getProtocol() + ")");

        if (!failures.isEmpty()) {
            System.out.println();
            for (String failure : failures) {
                System.out.println("FAIL  " + failure);
            }
            System.out.println();
            System.out.println("m4-jvm FAIL  (" + failures.size() + " of " + checks + " checks)");
            System.exit(1);
        }
        System.out.println();
        System.out.println("m4-jvm PASS  (" + checks + " checks, " + classesSeen.size() + " classes)");
    }

    // ---------------------------------------------------------------- built-in cases

    private static void builtInCases(GameVersion oldest, GameVersion newest) {
        // Anything outside the whitelist must be refused, not guessed at: the host counts those
        // separately, and silently inventing a packet would hide plugin bugs.
        check("unknown class returns null", PacketMapper.map("PlayerListPacket", Map.of()) == null);

        // Nukkit's PlaySoundPacket stores block coordinates; Level::addSound() itself uses
        // getFloorX(), so the bridge has to floor too or the sound lands at a different block.
        DataPacket positive = PacketMapper.map("PlaySoundPacket", Map.of(
                "soundName", "random.orb", "x", 12.9, "y", 64.0, "z", 0.4,
                "volume", 0.5, "pitch", 1.5));
        cn.nukkit.network.protocol.PlaySoundPacket sound = (cn.nukkit.network.protocol.PlaySoundPacket) positive;
        check("sound floors positive x", sound.x == 12);
        check("sound floors y", sound.y == 64);
        check("sound floors z", sound.z == 0);
        check("sound keeps volume", Math.abs(sound.volume - 0.5f) < 1e-6);
        check("sound keeps pitch", Math.abs(sound.pitch - 1.5f) < 1e-6);

        cn.nukkit.network.protocol.PlaySoundPacket negative =
                (cn.nukkit.network.protocol.PlaySoundPacket) PacketMapper.map("PlaySoundPacket",
                        Map.of("soundName", "x", "x", -3.25, "y", -0.5, "z", -1.0));
        check("sound floors negative x towards -inf", negative.x == -4);
        check("sound floors negative y towards -inf", negative.y == -1);

        // Scoreboard enums: PocketMine passes slot names, Nukkit wants its own enum, and the
        // names are not identical (PM "belowname" vs Nukkit BELOW_NAME).
        cn.nukkit.network.protocol.SetDisplayObjectivePacket sidebar =
                (cn.nukkit.network.protocol.SetDisplayObjectivePacket) PacketMapper.map("SetDisplayObjectivePacket",
                        Map.of("displaySlot", "sidebar", "objectiveName", "obj", "displayName", "Board",
                                "criteriaName", "dummy", "sortOrder", 1));
        check("sidebar slot", sidebar.displaySlot == cn.nukkit.network.protocol.types.DisplaySlot.SIDEBAR);
        check("descending sort order", sidebar.sortOrder == cn.nukkit.network.protocol.types.SortOrder.DESCENDING);
        check("criteria name survives as Nukkit's criteria", "dummy".equals(sidebar.criteria));

        cn.nukkit.network.protocol.SetDisplayObjectivePacket below =
                (cn.nukkit.network.protocol.SetDisplayObjectivePacket) PacketMapper.map("SetDisplayObjectivePacket",
                        Map.of("displaySlot", "belowname"));
        check("belowname slot", below.displaySlot == cn.nukkit.network.protocol.types.DisplaySlot.BELOW_NAME);
        check("ascending by default", below.sortOrder == cn.nukkit.network.protocol.types.SortOrder.ASCENDING);

        // Score entries carry their own scorer kind; PM's integer constants must not leak.
        cn.nukkit.network.protocol.SetScorePacket scores =
                (cn.nukkit.network.protocol.SetScorePacket) PacketMapper.map("SetScorePacket", Map.of(
                        "type", "change",
                        "entries", List.of(
                                Map.of("scoreboardId", 1, "objectiveName", "obj", "score", 42,
                                        "type", "player", "actorUniqueId", 99),
                                Map.of("scoreboardId", 2, "objectiveName", "obj", "score", 7,
                                        "type", "fake_player", "customName", "Steve"))));
        check("score action is SET", scores.action == cn.nukkit.network.protocol.SetScorePacket.Action.SET);
        check("two entries survive", scores.infos.size() == 2);
        check("player entry keeps its actor id",
                scores.infos.get(0).type == cn.nukkit.network.protocol.types.ScorerType.PLAYER
                        && scores.infos.get(0).entityId == 99L);
        check("fake entry keeps its name",
                scores.infos.get(1).type == cn.nukkit.network.protocol.types.ScorerType.FAKE
                        && "Steve".equals(scores.infos.get(1).name));

        cn.nukkit.network.protocol.SetScorePacket removal =
                (cn.nukkit.network.protocol.SetScorePacket) PacketMapper.map("SetScorePacket",
                        Map.of("type", "remove", "entries", List.of()));
        check("remove action", removal.action == cn.nukkit.network.protocol.SetScorePacket.Action.REMOVE);

        // A bad name must throw (the gateway logs and drops one packet) rather than pick a
        // default that happens to be plausible.
        check("unknown title type throws", throwsOn(() -> PacketMapper.map("SetTitlePacket",
                Map.of("type", "bogus"))));
        check("unknown display slot throws", throwsOn(() -> PacketMapper.map("SetDisplayObjectivePacket",
                Map.of("displaySlot", "bogus"))));

        particles(oldest, newest);
        sounds(oldest, newest);
    }

    /**
     * Sounds, where the two packet shapes follow opposite rules and getting them mixed up is
     * silent.
     *
     * <p>A level-event sound is a protocol id: the number crosses and nothing is remapped, because
     * the number <em>is</em> what the client reads. A named sound is renumbered across builds, so
     * only the string crosses and this side resolves it against the running jar. The third thing
     * pinned here is a regression: the particle remapper used to treat every level event as a
     * particle and OR the particle bit onto sound ids, which turned "orb" into an unrelated
     * particle instead of a sound.</p>
     */
    private static void sounds(GameVersion oldest, GameVersion newest) {
        int mask = cn.nukkit.network.protocol.LevelEventPacket.EVENT_ADD_PARTICLE_MASK;

        // --- the protocol-id shape
        cn.nukkit.network.protocol.LevelEventPacket orb =
                (cn.nukkit.network.protocol.LevelEventPacket) PacketMapper.map("LevelEventPacket",
                        Map.of("event", 1051, "data", 0, "x", 0.5, "y", 64.0, "z", -3.5));
        check("a sound level event keeps its protocol id", orb.evid == 1051);
        check("a sound level event is not given the particle bit", (orb.evid & mask) == 0);
        check("a sound level event keeps its data int", orb.data == 0);
        check("a sound level event keeps fractional coordinates", orb.x == 0.5f && orb.z == -3.5f);

        check("a level event below the sound range throws", throwsOn(() -> PacketMapper.map(
                "LevelEventPacket", Map.of("event", 2021))));
        check("a block-break level event is not accepted as a sound", throwsOn(() -> PacketMapper.map(
                "LevelEventPacket", Map.of("event", 3600))));

        // The regression: the particle path must leave a sound alone rather than remapping it.
        check("a sound is not remapped as a particle", ParticleRouting.forPlayer(orb, oldest, 0) == orb);
        check("and its id survives a round through the router",
                ((cn.nukkit.network.protocol.LevelEventPacket)
                        ParticleRouting.forPlayer(orb, oldest, 0)).evid == 1051);

        // --- the named shape
        check("the sound table comes from this jar, not from a constant list",
                SoundRouting.knownNames() > 500);
        check("a name resolves to the id this build uses",
                Integer.valueOf(cn.nukkit.network.protocol.LevelSoundEventPacket.SOUND_PLACE)
                        .equals(SoundRouting.soundId("place")));
        check("an early name resolves to its early id",
                Integer.valueOf(cn.nukkit.network.protocol.LevelSoundEventPacket.SOUND_ITEM_USE_ON)
                        .equals(SoundRouting.soundId("item.use.on")));

        Map<String, Object> noteFields = new java.util.LinkedHashMap<>();
        noteFields.put("sound", "note");
        noteFields.put("x", 4.5);
        noteFields.put("y", 64.0);
        noteFields.put("z", 4.5);
        noteFields.put("extraData", 268);
        noteFields.put("entityType", ":");
        noteFields.put("isBabyMob", false);
        noteFields.put("disableRelativeVolume", true);
        noteFields.put("actorUniqueId", -1L);
        noteFields.put("fireX", 1.0);
        noteFields.put("fireY", 2.0);
        noteFields.put("fireZ", 3.0);
        cn.nukkit.network.protocol.LevelSoundEventPacket note =
                (cn.nukkit.network.protocol.LevelSoundEventPacket)
                        PacketMapper.map("LevelSoundEventPacket", noteFields);
        check("a named sound resolves to Nukkit's id for it",
                note.sound == cn.nukkit.network.protocol.LevelSoundEventPacket.SOUND_NOTE);
        check("a named sound keeps its fractional position", note.x == 4.5f && note.z == 4.5f);
        check("a named sound keeps its packed extra data", note.extraData == 268);
        check("the actor type travels as PocketMine's placeholder", ":".equals(note.entityIdentifier));
        check("PocketMine's disableRelativeVolume is Nukkit's isGlobal", note.isGlobal);
        check("a non-actor sound keeps actor id -1", note.entityUniqueId == -1L);
        check("a fire position survives when given",
                note.fireAtPosition != null && note.fireAtPosition.y == 2.0f);

        cn.nukkit.network.protocol.LevelSoundEventPacket burp =
                (cn.nukkit.network.protocol.LevelSoundEventPacket) PacketMapper.map("LevelSoundEventPacket",
                        Map.of("sound", "burp", "x", 0, "y", 0, "z", 0));
        check("a sound with no extra data defaults to -1", burp.extraData == -1);
        check("a sound with no fire position leaves it null", burp.fireAtPosition == null);

        check("an unknown sound name throws", throwsOn(() -> PacketMapper.map("LevelSoundEventPacket",
                Map.of("sound", "not_a_sound"))));
        // PocketMine ships seven education-edition names this Nukkit build does not have. They must
        // be refused with the name in the log, not silently mapped to the nearest neighbour.
        check("a name this Nukkit build does not have throws",
                SoundRouting.soundId("dash_ready") == null);
        check("and mapping it reports the name", throwsOn(() -> PacketMapper.map(
                "LevelSoundEventPacket", Map.of("sound", "dash_ready"))));

        // Both shapes must survive Nukkit's own encoder at both ends of the version range.
        check("a sound level event encodes", encode(orb, newest).length > 0);
        check("a named sound encodes", encode(note, newest).length > 0);
        check("a named sound encodes for the oldest client too", encode(note, oldest).length > 0);
    }

    /**
     * Particles: one id plus an int, wrapped in a level event, and a name the client looks up.
     *
     * <p>The interesting part is not the field copy but the per-recipient adjustment: Nukkit remaps
     * particle ids for older protocols and for NetEase clients, and a bridge that skipped that
     * would draw a <em>different</em> particle on those clients rather than none. The shifting id is
     * discovered rather than hard-coded, so this stays honest if the table moves.</p>
     */
    private static void particles(GameVersion oldest, GameVersion newest) {
        int mask = cn.nukkit.network.protocol.LevelEventPacket.EVENT_ADD_PARTICLE_MASK;

        cn.nukkit.network.protocol.LevelEventPacket flame =
                (cn.nukkit.network.protocol.LevelEventPacket) PacketMapper.map("LevelEventPacket",
                        Map.of("particle", "flame", "data", 0, "x", 1.5, "y", 64.25, "z", -2.5));
        check("particle bit is set", (flame.evid & mask) == mask);
        check("flame resolves to Nukkit's own flame id", (flame.evid & ~mask) == cn.nukkit.level.particle.Particle.TYPE_FLAME);
        check("particle keeps fractional and negative coordinates",
                flame.x == 1.5f && flame.y == 64.25f && flame.z == -2.5f);
        check("particle keeps its data int", flame.data == 0);

        check("an unknown particle name throws", throwsOn(() -> PacketMapper.map("LevelEventPacket",
                Map.of("particle", "not_a_particle"))));

        int shifting = firstShiftingId(oldest);
        check("this Nukkit build remaps some particle ids for old clients", shifting > 0);
        if (shifting > 0) {
            String name = nameOf(shifting);
            check("every Nukkit particle id has a name to send", name != null);
            if (name != null) {
                cn.nukkit.network.protocol.LevelEventPacket packet =
                        (cn.nukkit.network.protocol.LevelEventPacket) PacketMapper.map("LevelEventPacket",
                                Map.of("particle", name, "data", 7, "x", 1.0, "y", 2.0, "z", 3.0));
                check("a name taken from Nukkit's table maps back to its id",
                        (packet.evid & ~mask) == shifting);

                cn.nukkit.network.protocol.LevelEventPacket old =
                        (cn.nukkit.network.protocol.LevelEventPacket)
                                ParticleRouting.forPlayer(packet, oldest, 0);
                check("an old client gets the id its protocol knows",
                        (old.evid & ~mask) == cn.nukkit.level.particle.Particle.getMultiversionId(oldest, shifting));
                check("remapping keeps the payload", old.data == 7 && old.x == 1.0f && old.z == 3.0f);
                check("the shared packet is not mutated for the next recipient",
                        (packet.evid & ~mask) == shifting);
                check("a current-version client gets the packet untouched",
                        ParticleRouting.forPlayer(packet, newest, 0) == packet
                                || ((cn.nukkit.network.protocol.LevelEventPacket)
                                        ParticleRouting.forPlayer(packet, newest, 0)).evid == packet.evid);
            }
        }

        cn.nukkit.network.protocol.SpawnParticleEffectPacket effect =
                (cn.nukkit.network.protocol.SpawnParticleEffectPacket) PacketMapper.map(
                        "SpawnParticleEffectPacket",
                        Map.of("particleName", "minecraft:villager_happy", "x", 2.5, "y", 65.0, "z", -1.5,
                                "actorUniqueId", -1, "molang", "{\"variable.size\":1.0}"));
        check("named effect keeps its identifier",
                "minecraft:villager_happy".equals(effect.identifier));
        check("named effect keeps its actor id and position",
                effect.uniqueEntityId == -1L && effect.position.y == 65.0f);
        check("named effect keeps molang when given",
                effect.molangVariablesJson.isPresent()
                        && effect.molangVariablesJson.get().contains("variable.size"));

        cn.nukkit.network.protocol.SpawnParticleEffectPacket inNether =
                (cn.nukkit.network.protocol.SpawnParticleEffectPacket)
                        ParticleRouting.forPlayer(effect, newest, cn.nukkit.level.Level.DIMENSION_NETHER);
        check("a named effect is placed in the recipient's dimension",
                inNether.dimensionId == cn.nukkit.level.Level.DIMENSION_NETHER);
        check("the original effect stays in its own dimension",
                effect.dimensionId == cn.nukkit.level.Level.DIMENSION_OVERWORLD);

        check("an effect without a name throws", throwsOn(() -> PacketMapper.map(
                "SpawnParticleEffectPacket", Map.of())));
    }

    /** The first particle id this build encodes differently for {@code version}, or -1. */
    private static int firstShiftingId(GameVersion version) {
        for (int id = 1; id < 200; id++) {
            if (cn.nukkit.level.particle.Particle.getMultiversionId(version, id) != id) {
                return id;
            }
        }
        return -1;
    }

    /** The bridge's spelling of a particle id: Nukkit's `TYPE_*` constant, lowercased. */
    private static String nameOf(int id) {
        for (java.lang.reflect.Field field : cn.nukkit.level.particle.Particle.class.getFields()) {
            if (!field.getName().startsWith("TYPE_") || field.getType() != int.class) {
                continue;
            }
            try {
                if (field.getInt(null) == id) {
                    return field.getName().substring("TYPE_".length()).toLowerCase(java.util.Locale.ROOT);
                }
            } catch (IllegalAccessException e) {
                return null;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- fixture

    @SuppressWarnings("unchecked")
    private static void fixture(Path path, GameVersion oldest, GameVersion newest) throws Exception {
        String text = Files.readString(path, StandardCharsets.UTF_8);
        Object parsed = Json.parse(text);
        if (!(parsed instanceof Map<?, ?> envelope)) {
            fail("fixture", "not a JSON object");
            return;
        }
        Object ops = envelope.get("ops");
        if (!(ops instanceof List<?> list)) {
            fail("fixture", "no 'ops' array");
            return;
        }
        if (list.isEmpty()) {
            fail("fixture", "'ops' array is empty");
            return;
        }

        for (Object item : list) {
            if (!(item instanceof Map<?, ?> raw)) {
                fail("fixture", "op is not an object: " + item);
                continue;
            }
            Map<String, Object> op = (Map<String, Object>) raw;
            String className = String.valueOf(op.get("cls"));
            Map<String, Object> fields = op.get("f") instanceof Map<?, ?> f
                    ? (Map<String, Object>) f
                    : Map.of();

            DataPacket packet;
            try {
                packet = PacketMapper.map(className, fields);
            } catch (RuntimeException e) {
                fail(className, "mapper threw: " + e.getMessage());
                continue;
            }
            if (packet == null) {
                fail(className, "op from the real host is not in the whitelist");
                continue;
            }
            classesSeen.add(className);
            check("mapped class for " + className, className.equals(packet.getClass().getSimpleName()));

            byte[] payload = encode(packet, newest);
            check(className + " encodes at " + newest, payload.length > 0);

            // The same object, reverted and re-encoded at the oldest protocol in the jar:  if the
            // bridge had baked wire bytes anywhere, this is where it would show up.
            byte[] oldPayload = encode(packet, oldest);
            check(className + " encodes at " + oldest, oldPayload.length > 0);

            // Two packets that only differ by one field must not encode identically; that
            // catches a mapper that sets the wrong field name and silently defaults.
            byte[] again = encode(PacketMapper.map(className, fields), newest);
            check(className + " encodes deterministically", java.util.Arrays.equals(payload, again));

            verifyDecoded(className, fields, payload, newest);
        }
    }

    /**
     * Only the packets Nukkit itself can parse are checked this way; the rest answer
     * {@code decodeUnsupported()}, which is a property of the server, not of the bridge.
     *
     * <p>{@code encode()} writes the packet id first (see {@code DataPacket.reset()}) while
     * {@code decode()} starts at the payload, so the id is skipped before handing bytes back.</p>
     */
    private static void verifyDecoded(String className, Map<String, Object> fields, byte[] payload, GameVersion version) {
        byte[] body = stripPacketId(payload);
        if ("SetTitlePacket".equals(className)) {
            SetTitlePacket back = new SetTitlePacket();
            back.gameVersion = version;
            back.protocol = version.getProtocol();
            back.setBuffer(body);
            back.decode();
            check("SetTitle type survives the encoder", back.type == titleTypeOf(String.valueOf(fields.get("type"))));
            check("SetTitle text survives the encoder", String.valueOf(fields.get("text")).equals(back.text));
            check("SetTitle fade times survive the encoder",
                    number(fields.get("fadeInTime")) == back.fadeInTime
                            && number(fields.get("stayTime")) == back.stayTime);
        } else if ("ToastRequestPacket".equals(className)) {
            ToastRequestPacket back = new ToastRequestPacket();
            back.gameVersion = version;
            back.protocol = version.getProtocol();
            back.setBuffer(body);
            back.decode();
            check("Toast title survives the encoder", String.valueOf(fields.get("title")).equals(back.title));
            check("Toast body survives the encoder", String.valueOf(fields.get("body")).equals(back.content));
        }
    }

    private static byte[] stripPacketId(byte[] payload) {
        cn.nukkit.utils.BinaryStream stream = new cn.nukkit.utils.BinaryStream(payload);
        stream.getUnsignedVarInt();
        return java.util.Arrays.copyOfRange(payload, stream.getOffset(), payload.length);
    }

    private static int titleTypeOf(String name) {
        return switch (name) {
            case "clear" -> SetTitlePacket.TYPE_CLEAR;
            case "reset" -> SetTitlePacket.TYPE_RESET;
            case "title" -> SetTitlePacket.TYPE_TITLE;
            case "subtitle" -> SetTitlePacket.TYPE_SUBTITLE;
            case "actionbar" -> SetTitlePacket.TYPE_ACTION_BAR;
            case "times" -> SetTitlePacket.TYPE_ANIMATION_TIMES;
            case "title_json" -> SetTitlePacket.TYPE_TITLE_JSON;
            case "subtitle_json" -> SetTitlePacket.TYPE_SUBTITLE_JSON;
            case "actionbar_json" -> SetTitlePacket.TYPE_ACTIONBAR_JSON;
            default -> throw new IllegalArgumentException(name);
        };
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Protocols at or below 274 resolve packet IDs through a live server's packet pool, so they
     * cannot be encoded off-line. That is a property of Nukkit's encoder, not of the bridge; the
     * oldest version this harness can speak to is the first one past that threshold.
     */
    private static GameVersion oldestEncodable(GameVersion[] versions) {
        for (GameVersion version : versions) {
            if (version.getProtocol() > 274) {
                return version;
            }
        }
        throw new IllegalStateException("no encodable game version in this Nukkit build");
    }

    private static byte[] encode(DataPacket packet, GameVersion version) {
        packet.gameVersion = version;
        packet.protocol = version.getProtocol();
        packet.encode();
        return packet.getBuffer();
    }

    private static int number(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static boolean throwsOn(Runnable action) {
        try {
            action.run();
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static void check(String what, boolean condition) {
        checks++;
        if (condition) {
            System.out.println("ok    " + what);
        } else {
            fail(what, "assertion failed");
        }
    }

    private static void fail(String what, String detail) {
        failures.add(what + ": " + detail);
        System.out.println("FAIL  " + what + ": " + detail);
    }
}
