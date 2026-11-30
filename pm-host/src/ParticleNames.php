<?php

declare(strict_types=1);

namespace Mukkit\Host;

use pocketmine\network\mcpe\protocol\types\ParticleIds;

/**
 * Particle id to the name the protocol gives it.
 *
 * The wire form is `ADD_PARTICLE_MASK | id`, and that id is a protocol number - the one kind of
 * value this bridge never puts in a frame. Both sides have the same names for the same ids
 * (PocketMine's `ParticleIds` constants, Nukkit's `Particle::TYPE_*` fields), because both were
 * written against the same protocol document. So the frame carries the name and each side resolves
 * it against its own table, exactly as text types and display slots already do.
 *
 * The table is read from the constants instead of being written out here: a hundred hand-typed
 * rows would drift from the protocol the day it moves, and this one cannot. The only judgement is
 * aliases - PocketMine lists both `SPLASH` and `WATER_SPLASH` for id 25 - and the first name in
 * the file wins, which is also the one a plugin author would use.
 */
final class ParticleNames
{
    /** @var array<int, string>|null */
    private static ?array $byId = null;

    private function __construct()
    {
    }

    public static function of(int $id): ?string
    {
        return self::table()[$id] ?? null;
    }

    /**
     * @return array<int, string>
     */
    private static function table(): array
    {
        if (self::$byId !== null) {
            return self::$byId;
        }

        $names = [];
        /** @var array<string, int> $constants */
        $constants = (new \ReflectionClass(ParticleIds::class))->getConstants();
        foreach ($constants as $name => $value) {
            $names[(int) $value] ??= strtolower($name);
        }

        return self::$byId = $names;
    }
}
