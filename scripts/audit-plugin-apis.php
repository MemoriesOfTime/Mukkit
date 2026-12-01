<?php

declare(strict_types=1);

/*
 * 插件能力面审计：一个 phar 用到了哪些 PocketMine API，其中哪些桥还没有。
 *
 * 为什么要有这个：`probe-plugins.sh` 只回答"能不能启用"——一个插件可以不碰任何桥缺口
 * 就启用成功，然后在玩家点一下的时候安静地什么都不做。那种失败在日志里没有痕迹，
 * 只能对着源码看它调了什么。这个脚本把"看"变成可重复的计数。
 *
 * 两条刻意的约束：
 *
 *  1. **只扫插件自己的命名空间**（plugin.yml 的 `main` 所在目录）。phar 里通常还塞着
 *     libs/ 与 virion，那些是通用库：PlayerVaults 内嵌的 InvMenu 会让每个用它做菜单的
 *     插件都"命中方块读写"，噪声足以让整张表失去意义。
 *  2. **gap 命中要给样本**（文件:行 + 那一行代码）。符号计数会有误报，人一眼能判断
 *     "这是转账不是传送"；只给数字的表没法核对，也就没人会信。
 *
 * 用法：
 *   php scripts/audit-plugin-apis.php run/plugins-catalog/*.phar
 *   php scripts/audit-plugin-apis.php --json run/plugins-catalog/*.phar
 */

$json = false;
$files = [];
foreach (array_slice($argv, 1) as $arg) {
    if ($arg === '--json') {
        $json = true;
        continue;
    }
    $files[] = $arg;
}
if ($files === []) {
    fwrite(STDERR, "用法: php scripts/audit-plugin-apis.php [--json] <phar>...\n");
    exit(2);
}

/*
 * 三组标记。
 *
 * `ok`     桥已经通了 —— 插件用这些不会因为桥而失效。
 * `gap`    桥还没接 —— 这就是这张表要输出的东西。
 * `event`  只是事件名，回答"这个插件吃哪些事件"，不判断桥支持与否。
 */
const MARKS = [
    // ---- 桥已实现：用来确认"这个插件没有超出能力面" ----
    'teleport'        => ['ok',    ['->teleport\(']],
    'health'          => ['ok',    ['->setHealth\(']],
    'gamemode'        => ['ok',    ['->setGamemode\(']],
    'flight'          => ['ok',    ['->setAllowFlight\(', '->setFlying\(']],
    'nametag'         => ['ok',    ['->setNameTag\(', '->setScoreTag\(']],
    'scale'           => ['ok',    ['->setScale\(']],
    'invisible'       => ['ok',    ['->setInvisible\(']],
    'particle'        => ['ok',    ['->addParticle\(', 'SpawnParticleEffectPacket']],
    'sound'           => ['ok',    ['->addSound\(', '->addLevelSoundEvent\(']],
    'scoreboard'      => ['ok',    ['SetDisplayObjectivePacket', 'SetScorePacket']],
    'forms'           => ['ok',    ['ModalForm', 'SimpleForm', 'CustomForm']],
    'title/toast'     => ['ok',    ['SetTitlePacket', 'ToastRequestPacket']],
    'items'           => ['ok',    ['->getInventory\(\)']],

    // ---- 桥的缺口：这就是要排序的东西 ----
    'ev.interact'     => ['gap',   ['PlayerInteractEvent']],
    'ev.block.break'  => ['gap',   ['BlockBreakEvent']],
    'ev.block.place'  => ['gap',   ['BlockPlaceEvent']],
    'ev.damage'       => ['gap',   ['EntityDamageEvent', 'EntityDamageByEntityEvent']],
    'ev.death'        => ['gap',   ['PlayerDeathEvent']],
    'ev.move'         => ['gap',   ['PlayerMoveEvent']],
    'ev.item.consume' => ['gap',   ['PlayerItemConsumeEvent']],
    'ev.bed'          => ['gap',   ['PlayerBedEnterEvent']],
    'ev.sign'         => ['gap',   ['SignChangeEvent']],
    'cursor'          => ['gap',   ['getCursorInventory', 'CursorInventory']],
    'crafting'        => ['gap',   ['getCraftingGrid', 'CraftingGrid']],
    'ender'           => ['gap',   ['getEnderInventory', 'EnderInventory']],
    // 只认玩家自己的视距：PerWorldViewDistance 这类插件有自己的 config 对象也叫 setViewDistance
    'view.distance'   => ['gap',   ['\$player->setViewDistance\(', 'Player::setViewDistance']],
    'player.spawn'    => ['gap',   ['->setSpawn\(', '->getSpawn\(\)']],
    'bossbar'         => ['gap',   ['BossBar', 'BossEventPacket']],
    'playerlist'      => ['gap',   ['PlayerListPacket', '->setDisplayName\(']],
    'entity.spawn'    => ['gap',   ['->addEntity\(', '->spawnEntity\(']],
    'item.drop'       => ['gap',   ['->dropItem\(']],
    'transfer'        => ['gap',   ['\$player->transfer\(', 'Player::transfer']],
    'xp.total'        => ['gap',   ['getLifetimeTotalXp']],
    'exhaustion'      => ['gap',   ['setExhaustion', 'getExhaustion']],
    // `Inventory::setItemInHand()` 是背包操作（桥支持），不是实体装备库；只认 getArmorInventory
    'entity.equip'    => ['gap',   ['->getArmorInventory\(']],

    // ---- 事件面：只统计，不下结论 ----
    'on.join'         => ['event', ['PlayerJoinEvent']],
    'on.quit'         => ['event', ['PlayerQuitEvent']],
    'on.chat'         => ['event', ['PlayerChatEvent']],
    'on.inv.tx'       => ['event', ['InventoryTransactionEvent']],
    'on.inv.click'    => ['event', ['InventoryClickEvent']],
    'on.container'    => ['event', ['InventoryOpenEvent', 'InventoryCloseEvent']],
    'on.block'        => ['event', ['BlockBreakEvent', 'BlockPlaceEvent']],
    'on.interact'     => ['event', ['PlayerInteractEvent']],
    'on.damage'       => ['event', ['EntityDamageEvent']],
    'on.death'        => ['event', ['PlayerDeathEvent', 'EntityDeathEvent']],
    'on.level-sound'  => ['event', ['LevelSoundEventPacket']],
];

/**
 * @return array{plugin: string, ns: string, counts: array<string, int>, samples: array<string, list<string>>, error?: string}
 */
function scanPhar(string $path): array
{
    $counts = array_fill_keys(array_keys(MARKS), 0);
    $samples = [];
    $plugin = basename($path, '.phar');
    $ns = '';

    try {
        $phar = new Phar($path);
    } catch (Throwable $e) {
        return ['plugin' => $plugin, 'ns' => '', 'counts' => $counts, 'samples' => [], 'error' => $e->getMessage()];
    }

    if (isset($phar['plugin.yml'])) {
        $yml = $phar['plugin.yml']->getContent();
        if (preg_match('/^name:\s*"?([^"\r\n]+)"?/m', $yml, $m)) {
            $plugin = trim($m[1]);
        }
        if (preg_match('/^main:\s*"?([^"\r\n]+)"?/m', $yml, $m)) {
            $main = trim($m[1]);
            // `muqsit\playervaults\PlayerVaults` -> `muqsit/playervaults`
            $parts = explode('\\', $main);
            array_pop($parts);
            $ns = implode('/', $parts);
        }
    }

    $prefix = $ns !== '' ? "src/$ns/" : '';
    $scanned = 0;

    foreach (new RecursiveIteratorIterator($phar) as $file) {
        $name = $file->getPathname();
        if (!str_ends_with($name, '.php')) {
            continue;
        }
        $rel = substr($name, strlen('phar://' . realpath($path) . '/'));
        // 只扫插件自己的命名空间：libs/ 与 virion 是通用库，算进来会污染整张表。
        if ($prefix !== '' && !str_starts_with($rel, $prefix)) {
            continue;
        }
        $code = @file_get_contents($name);
        if ($code === false || $code === '') {
            continue;
        }
        $scanned++;
        $lines = explode("\n", $code);

        foreach (MARKS as $mark => [, $patterns]) {
            foreach ($patterns as $pattern) {
                $n = preg_match_all('/' . $pattern . '/', $code);
                if ($n === 0) {
                    continue;
                }
                $counts[$mark] += $n;
                // gap 才留样本：ok 组用来确认覆盖，不需要逐条核对。
                if (MARKS[$mark][0] === 'gap' && count($samples[$mark] ?? []) < 2) {
                    foreach ($lines as $i => $line) {
                        if (preg_match('/' . $pattern . '/', $line)) {
                            $samples[$mark][] = sprintf('%s:%d  %s', $rel, $i + 1, trim(preg_replace('/\s+/', ' ', $line)));
                            break;
                        }
                    }
                }
            }
        }
    }

    return ['plugin' => $plugin, 'ns' => $ns, 'scanned' => $scanned, 'counts' => $counts, 'samples' => $samples];
}

$rows = [];
foreach ($files as $f) {
    $rows[] = ['file' => basename($f)] + scanPhar($f);
}

if ($json) {
    echo json_encode($rows, JSON_UNESCAPED_SLASHES | JSON_PRETTY_PRINT), "\n";
    exit(0);
}

$order = array_keys(MARKS);
foreach ($rows as $row) {
    printf("%-26s %s\n", $row['file'], isset($row['error']) ? '（打不开：' . $row['error'] . '）' : '');
    if (isset($row['error'])) {
        continue;
    }
    $ok = $gap = $ev = [];
    foreach ($order as $mark) {
        $n = $row['counts'][$mark];
        if ($n === 0) {
            continue;
        }
        [$group] = MARKS[$mark];
        $label = $mark . ($n > 1 ? '×' . $n : '');
        if ($group === 'ok') {
            $ok[] = $label;
        } elseif ($group === 'gap') {
            $gap[] = $label;
        } else {
            $ev[] = $label;
        }
    }
    printf("    扫描 %d 个文件（命名空间 %s）\n", $row['scanned'], $row['ns'] !== '' ? $row['ns'] : '未声明，全量');
    if ($ok !== []) {
        printf("    ok    %s\n", implode(' ', $ok));
    }
    if ($ev !== []) {
        printf("    event %s\n", implode(' ', $ev));
    }
    if ($gap !== []) {
        printf("    gap   %s\n", implode(' ', $gap));
        foreach ($row['samples'] as $mark => $lines) {
            foreach ($lines as $line) {
                printf("          [%s] %s\n", $mark, $line);
            }
        }
    } else {
        printf("    gap   （无：这个插件没有碰桥的已知缺口）\n");
    }
    printf("\n");
}

$tally = [];
foreach ($rows as $row) {
    foreach ($order as $mark) {
        if (MARKS[$mark][0] === 'gap' && ($row['counts'][$mark] ?? 0) > 0) {
            $tally[$mark] = ($tally[$mark] ?? 0) + 1;
        }
    }
}
arsort($tally);
printf("%s\n", str_repeat('-', 100));
printf("缺口热度（多少插件用到）：\n");
foreach ($tally as $mark => $n) {
    printf("  %-18s %d\n", $mark, $n);
}
if ($tally === []) {
    printf("  （无）\n");
}
