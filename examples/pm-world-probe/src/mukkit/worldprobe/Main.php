<?php

declare(strict_types=1);

namespace mukkit\worldprobe;

use pocketmine\block\VanillaBlocks;
use pocketmine\command\Command;
use pocketmine\command\CommandSender;
use pocketmine\permission\DefaultPermissions;
use pocketmine\player\Player;
use pocketmine\plugin\PluginBase;

/**
 * M5's probe: the world mirror is only real if ordinary plugin code can read and write blocks
 * through the ordinary API. Everything this plugin does is `$world->getBlockAt()` /
 * `$world->setBlockAt()` - no bridge-specific calls.
 */
final class Main extends PluginBase
{
    public function onEnable(): void
    {
        $commands = $this->getServer()->getCommandMap();
        $definitions = [
            'm5read' => ['Report the block at a position', '/m5read <x> <y> <z>'],
            'm5write' => ['Write a diamond block', '/m5write <x> <y> <z>'],
            'm5time' => ['Set the world time', '/m5time <ticks>'],
            'm5stop' => ['Stop the world clock', '/m5stop'],
            'm5start' => ['Start the world clock', '/m5start'],
            'm5clock' => ['Report the world clock', '/m5clock'],
            'm5spawn' => ['Move the world spawn', '/m5spawn <x> <y> <z>'],
            'm5diff' => ['Set the world difficulty', '/m5diff <0-3>'],
            'm5particle' => ['Particle for everyone in the world', '/m5particle <x> <y> <z> [flame|smoke|heart]'],
            'm5particleone' => ['Particle for one player only', '/m5particleone <x> <y> <z>'],
            'm5sound' => ['Sound at a position', '/m5sound <x> <y> <z> [orb|pop|burp|break|note]'],
            'm5worlds' => ['Report the worlds the manager knows', '/m5worlds'],
        ];
        foreach ($definitions as $name => [$description, $usage]) {
            $commands->register('mukkitworldprobe', new class ($name, $description, $usage) extends Command {
                public function __construct(string $name, string $description, string $usage)
                {
                    parent::__construct($name, $description, $usage);
                    //PM5 refuses to register a command without a permission; ROOT_USER is the
                    //one every player has, so the test does not need an ops entry.
                    $this->setPermission(DefaultPermissions::ROOT_USER);
                }

                public function execute(CommandSender $sender, string $label, array $args): bool
                {
                    //World discovery does not need a player: the manager is the thing under test.
                    if ($label === 'm5worlds') {
                        $manager = \pocketmine\Server::getInstance()->getWorldManager();
                        $names = array_map(
                            static fn (\pocketmine\world\World $world): string => $world->getFolderName(),
                            array_values($manager->getWorlds())
                        );
                        sort($names);
                        $sender->sendMessage(sprintf(
                            'm5worlds default=%s count=%d names=%s world=%s arena=%s',
                            $manager->getDefaultWorld()?->getFolderName() ?? 'none',
                            count($names),
                            implode(',', $names),
                            $manager->getWorldByName('world') !== null ? 'yes' : 'no',
                            $manager->getWorldByName('arena') !== null ? 'yes' : 'no'
                        ));
                        return true;
                    }

                    //Console has no world of its own; the world under test is the one the bridged
                    //player is in, which is also the one that matters for a plugin.
                    $world = $sender instanceof Player
                        ? $sender->getWorld()
                        : (array_values(\pocketmine\Server::getInstance()->getOnlinePlayers())[0] ?? null)?->getWorld();
                    if ($world === null) {
                        $sender->sendMessage('no world to probe');
                        return true;
                    }

                    if ($label === 'm5clock') {
                        $spawn = $world->getSpawnLocation();
                        $sender->sendMessage(sprintf(
                            'm5clock time=%d stopped=%s spawn=%.2f,%.2f,%.2f difficulty=%d',
                            $world->getTime(),
                            $world->stopTime ? 'yes' : 'no',
                            $spawn->x,
                            $spawn->y,
                            $spawn->z,
                            $world->getDifficulty()
                        ));
                        return true;
                    }

                    if ($label === 'm5spawn') {
                        if (count($args) < 3) {
                            $sender->sendMessage('usage: ' . $this->getUsage());
                            return true;
                        }
                        //Ordinary API: what a lobby plugin calls to move where players respawn.
                        $world->setSpawnLocation(new \pocketmine\math\Vector3(
                            (float) $args[0],
                            (float) $args[1],
                            (float) $args[2]
                        ));
                        $sender->sendMessage(sprintf('m5spawn %s,%s,%s done', $args[0], $args[1], $args[2]));
                        return true;
                    }

                    if ($label === 'm5diff') {
                        if (count($args) < 1) {
                            $sender->sendMessage('usage: ' . $this->getUsage());
                            return true;
                        }
                        try {
                            $world->setDifficulty((int) $args[0]);
                        } catch (\InvalidArgumentException $e) {
                            //Upstream validates 0-3 and throws; the probe reports rather than
                            //swallowing, so the test can tell "refused" from "applied".
                            $sender->sendMessage('m5diff: ' . $e->getMessage());
                            return true;
                        }
                        $sender->sendMessage('m5diff ' . (int) $args[0] . ' done');
                        return true;
                    }

                    if ($label === 'm5stop' || $label === 'm5start') {
                        $label === 'm5stop' ? $world->stopTime() : $world->startTime();
                        $sender->sendMessage($label . ' done');
                        return true;
                    }

                    if ($label === 'm5time') {
                        if (count($args) < 1) {
                            $sender->sendMessage('usage: ' . $this->getUsage());
                            return true;
                        }
                        $world->setTime((int) $args[0]);
                        $sender->sendMessage('m5time ' . (int) $args[0] . ' done');
                        return true;
                    }

                    if ($label === 'm5particle' || $label === 'm5particleone') {
                        if (count($args) < 3) {
                            $sender->sendMessage('usage: ' . $this->getUsage());
                            return true;
                        }
                        $kinds = [
                            'flame' => \pocketmine\world\particle\FlameParticle::class,
                            'smoke' => \pocketmine\world\particle\SmokeParticle::class,
                            'heart' => \pocketmine\world\particle\HeartParticle::class,
                        ];
                        $kind = $args[3] ?? 'flame';
                        if (!isset($kinds[$kind])) {
                            $sender->sendMessage('m5particle: unknown kind ' . $kind);
                            return true;
                        }
                        $position = new \pocketmine\math\Vector3(
                            (float) $args[0],
                            (float) $args[1],
                            (float) $args[2]
                        );
                        $particle = new ($kinds[$kind])();
                        if ($label === 'm5particle') {
                            //The broadcast form: `$players` is omitted, which is what almost every
                            //plugin does. Upstream answers it with "whoever is looking at this
                            //chunk", a question a headless host has to answer itself.
                            $world->addParticle($position, $particle);
                            $sender->sendMessage(sprintf('m5particle %s at %s,%s,%s done', $kind, $args[0], $args[1], $args[2]));
                            return true;
                        }
                        //The explicit form: a different branch inside `addParticle()`, and a
                        //different delivery path (`NetworkBroadcastUtils`). Worth its own command
                        //because "works for everyone, silently fails for one player" is the bug a
                        //stub broadcaster produces.
                        $target = $sender instanceof Player
                            ? $sender
                            : (array_values(\pocketmine\Server::getInstance()->getOnlinePlayers())[0] ?? null);
                        if (!$target instanceof Player) {
                            $sender->sendMessage('m5particleone needs a player');
                            return true;
                        }
                        $world->addParticle($position, $particle, [$target]);
                        $sender->sendMessage('m5particleone done');
                        return true;
                    }

                    if ($label === 'm5sound') {
                        if (count($args) < 3) {
                            $sender->sendMessage('usage: ' . $this->getUsage());
                            return true;
                        }
                        //Two packet shapes, and they are not interchangeable: `orb` and `pop` are
                        //level events (a protocol id plus one int of data), `burp`, `break` and
                        //`note` are named level sounds (a string the client resolves, plus extra
                        //data that means something to that sound). A bridge that only handles one
                        //of the two looks like it works until a plugin uses the other.
                        $kinds = [
                            'orb' => static fn (): \pocketmine\world\sound\Sound => new \pocketmine\world\sound\XpCollectSound(),
                            //Pitch lives in the data int: 0.5 -> 500. Proves data survives.
                            'pop' => static fn (): \pocketmine\world\sound\Sound => new \pocketmine\world\sound\PopSound(0.5),
                            'burp' => static fn (): \pocketmine\world\sound\Sound => new \pocketmine\world\sound\BurpSound(),
                            'break' => static fn (): \pocketmine\world\sound\Sound => new \pocketmine\world\sound\ItemBreakSound(),
                            //Instrument and note are packed into extraData as (id << 8) | note.
                            //Bass drum is instrument 1, so the high byte is not zero: a bridge
                            //that dropped the instrument would still pass with piano.
                            'note' => static fn (): \pocketmine\world\sound\Sound => new \pocketmine\world\sound\NoteSound(
                                \pocketmine\world\sound\NoteInstrument::BASS_DRUM(),
                                12
                            ),
                        ];
                        $kind = $args[3] ?? 'orb';
                        if (!isset($kinds[$kind])) {
                            $sender->sendMessage('m5sound: unknown kind ' . $kind);
                            return true;
                        }
                        $world->addSound(
                            new \pocketmine\math\Vector3((float) $args[0], (float) $args[1], (float) $args[2]),
                            ($kinds[$kind])()
                        );
                        $sender->sendMessage(sprintf('m5sound %s done', $kind));
                        return true;
                    }

                    if (count($args) < 3) {
                        $sender->sendMessage('usage: ' . $this->getUsage());
                        return true;
                    }
                    [$x, $y, $z] = [(int) $args[0], (int) $args[1], (int) $args[2]];

                    if ($label === 'm5read') {
                        $block = $world->getBlockAt($x, $y, $z);
                        $sender->sendMessage(sprintf('m5read %d,%d,%d = %s', $x, $y, $z, $block->getName()));
                        return true;
                    }

                    $world->setBlockAt($x, $y, $z, VanillaBlocks::DIAMOND());
                    $sender->sendMessage(sprintf('m5write %d,%d,%d done', $x, $y, $z));
                    return true;
                }
            });
        }
        $this->getLogger()->info('world probe enabled');
    }
}
