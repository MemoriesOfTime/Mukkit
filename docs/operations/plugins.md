# 真实插件清单（测试服）

桥内那 300+ 条断言用的都是自己写的探针（`examples/pm-*-probe`）。这一页是另一回事：
**Poggit 上的真实插件**，钉版本下载，用来回答"真插件到底能不能跑"。

## 当前装了什么

`bash scripts/fetch-plugins.sh` 下到 `run/server/plugins/`，`scripts/serve.sh` 起服时一起加载。
Docker 默认走 `PLUGINS=real`（`scripts/docker-serve.sh`）：只装下面这 14 个真实插件，
不装任何探针，数据落在 `run/docker-real/`。

| 插件 | 版本 | 覆盖的桥能力 | 进服后的命令 |
|---|---|---|---|
| MultiWorld | 2.1.2 | 世界创建/加载/传送、`WorldManager`、命令与权限 | `/multiworld`（`/mw`） |
| Texter | 4.3.3 | 悬浮文字：实体/名牌、`world` 定位、命令 | `/txt` |
| Wilderness | 2.1.3 | 区域保护：方块事件、玩家位置、命令 | `/wilderness` |
| BedcoreProtect | 1.2.4 | 方块日志/回滚；libasynql SQLite **worker 线程** | `/bedcoreprotect` |
| ChestShop | 5.3.9 | 牌子商店：经济、容器、libasynql **worker 线程** | `/chestshop` |
| ScoreHud | 8.0.0 | 计分板；走 `SetDisplayObjective` / `SetScore` 包映射 | `/scorehud` |
| EconomyAPI | 5.7.2-Dev | 经济 API、命令、数据落在 `plugins/EconomyAPI/` | `/money`、`/setmoney` |
| PlayerVaults | 3.5.3 | 个人仓库：InvMenu 虚拟容器、库存事务、每玩家多页 | `/pv` |
| PortableCrafting | 0.1.4 | 便携合成台：虚拟容器 + 合成格 | `/pc` |
| Trash_Can | 2.0.0 | 垃圾桶：虚拟容器、清空背包 | `/trash` |
| KygekRanksUI | 2.2.0 | 段位菜单：纯表单，18 个表单控件 | `/ranks` |
| DeathInventoryLog | 1.0.3 | 死亡掉落记录：`PlayerDeathEvent` + 护甲清单 | `/deathinventorylog` |
| OfflinePlayerTP | 0.0.2 | 离线玩家传送：`teleport()` 到存档坐标 | `/otp` |
| PerWorldViewDistance | 0.0.3 | 每世界视距：`Player::setViewDistance()` | — |

宿主测试服默认是 `MUKKIT_PLUGINS=all`：上面 14 个加上 11 个探针，共 **25 个 PM 插件**。
Docker 的 `PLUGINS=real` 只有 7 个，日志里应当是：

```
Mukkit: 宿主已连接（profile=pm）, 7 个 PM 插件 (BedcoreProtect, ChestShop, EconomyAPI, MultiWorld, ScoreHud, Texter, Wilderness)
```

宿主全量模式（18 个）的日志：

```
Mukkit: 宿主已连接（profile=pm）, 25 个 PM 插件 (... BedcoreProtect, ChestShop, MultiWorld, ScoreHud, Texter, Wilderness)
```

后两个（BedcoreProtect / ChestShop）**只有在带 pmmpthread 的 PHP 下才能启**：它们各自带一份
libasynql，`onEnable` 会起 SQLite worker 线程。stock PHP 下前者让宿主崩、后者让宿主 20 秒内答不出
插件列表；官方 pmmp PHP 下两者都正常。见下面「带线程的 PHP」。

## 怎么验一个新插件

Poggit 上标了 API 5 不代表能跑。一个坏 phar 会把整个宿主带走（见下），所以先用隔离探针：

```bash
# 1) 逐个起服：每个 phar 一个数据目录、一次启动、一份日志
bash scripts/probe-plugins.sh run/plugins-catalog/*.phar

# 2) 共存：全部装进同一个服务端，验证能不能一起活
PROBE_COMBO=1 bash scripts/probe-plugins.sh run/plugins-catalog/A.phar run/plugins-catalog/B.phar

# 3) 能力面：它用到的 API 里，哪些桥还没有（只扫插件自己的命名空间，跳过 libs/virion）
php scripts/audit-plugin-apis.php run/plugins-catalog/*.phar

# 4) 真服：按需把候选挂进常驻测试服
PLUGINS=extra MUKKIT_PLUGIN_EXTRA="$PWD/run/plugins-catalog/A.phar" bash scripts/docker-serve.sh
```

[`scripts/probe-plugins.sh`](../../scripts/probe-plugins.sh) 的判定分四档：`enabled`（onEnable
跑完且在宿主统计里）、`loaded`（加载了但宿主没列出来）、`boot-fail`（把宿主带崩）、
`load-fail`（PM 明确拒绝）。它顺便收集 `packet.unsupported` / `unknown sound name` 这类
"插件想做但桥还不会"的信号。

[`scripts/audit-plugin-apis.php`](../../scripts/audit-plugin-apis.php) 数的是**符号出现次数**，
不是调用图，并且 gap 命中会给 `文件:行` 样本 —— 因为一定会有误报（"转账"与"传送"都叫
`transfer`），只给数字的表没人能核对。

## 2026-12-01：11 个经典插件的实测

从 Poggit 归档按 API 5.x 筛了一批高使用量的插件，跑上面的 1、2、3 步。环境是
`linux/amd64` 容器 + jar 自带的 pmmp PHP 8.4（真线程）。

| 插件 | 版本 | 隔离起服 | 共存 | 用到的事件面 | 审计出的缺口 |
|---|---|---|---|---|---|
| PlayerVaults | 3.5.3 | enabled | ✅ | inv.tx、container、quit | 无 |
| PortableCrafting | 0.1.4 | enabled | ✅ | inv.tx、container | 无 |
| Trash_Can | 2.0.0 | enabled | ✅ | inv.tx、container | 无 |
| KygekRanksUI | 2.2.0 | enabled | ✅ | —（纯表单） | 无 |
| DeathInventoryLog | 1.0.3 | enabled | ✅ | death、container | `getArmorInventory()` |
| OfflinePlayerTP | 0.0.2 | enabled | ✅ | — | 无 |
| PerWorldViewDistance | 0.0.3 | enabled | ✅ | join、quit | `Player::setViewDistance()` |
| BedrockEconomy | 4.0.4 | enabled | ✅ | quit | 无 |
| BankGUI | 1.0.0 | 需经济先启用 | ✅ | inv.tx、container、chat | 无（`setItemInHand` 是背包方法） |
| WarpGUI | 1.3.0 | ❌ 插件自身 bug | — | — | — |
| XPShop | 2.1.0 | ❌ 依赖版本不匹配 | — | — | — |

9 个能启的放进同一个服务端（+EconomyAPI）= **10 个 PM 插件共存**，11.7 s 到 `Done`，
日志里零条 `packet.unsupported`。把其中 6 个并进默认清单后，`PLUGINS=real` 是 14 个插件、
11.7 s 就绪。

三个"启不了"的，原因都不是桥：

- **WarpGUI 1.3.0** 打包的 CortexPE\Commando 要求 `BaseSubCommand(PluginBase $plugin, string $name, ...)`，
  而它自己按旧签名 `new CreateWarpCommand("create", "desc")` 调用 → `TypeError`。
  在任何 PM5 服务端都会崩，与桥无关。
- **XPShop 2.1.0** 用 libPiggyEconomy 探测 `bedrockeconomy` provider，而 BedrockEconomy 4.x
  的类名/API 已经换了，探测失败 → 视为缺依赖。要么等插件更新，要么配 BedrockEconomy 2.x。
- **BankGUI 1.0.0** 能启，但 `onEnable` 里立刻取经济单例，要求 EconomyAPI **已启用**。
  它的 `plugin.yml` 没声明 `depend`，所以按文件名字母序 `BankGUI` 排在 `EconomyAPI` 前面就崩。
  实测把经济插件改名成 `0EconomyAPI.phar`（或用 `zBankGUI.phar`）即可。

### 这批插件真正压在哪

审计的结论有点反直觉：**它们几乎不碰桥的 API 缺口**——11 个插件加起来只捞到 2 个
（护甲清单、视距）。能启、能共存、enable 阶段零告警。

但其中 4 个（PlayerVaults / PortableCrafting / Trash_Can / BankGUI）的核心功能是**虚拟容器
窗口**：开一个 27 格界面、往里填物品、接住点击。这条路桥是通的（`window.open` op、
`BridgedWindowInventory`），**但网易客户端不显示**——就是 `smoke.md` 里 C1 那条未修项。

所以"这些插件能不能用"的答案不在 API 表里，而在容器窗口那一环。这反过来印证了
`roadmap.md` 的判断：下一步不是继续扩 API 面，是先把窗口修好。

**没验到的**：进服、点开菜单、看客户端到底画没画。`mcpy` 0.8.1 在当前机器上起客户端时报
`游戏启动失败: 启动器准备失败`（worker.log 为空），真机层这次只做到启停与共存。

## 试过、装不上的（这是数据，不是抱怨）

| 插件 | 版本 | 卡在哪 |
|---|---|---|
| ShortSneak | 1.1.1 | `plugin.yml` 的 `mcpe-protocol` 只有 `594`，服务端是 `2225` → PM 直接拒绝 |
| PiggyShopUI | 3.0.3 | 只声明 API 4.x（PM4 时代），PM5 不兼容 |
| SimpleHome | 1.1.0 | 同上，API 4.0–4.21 |
| PiggyCustomEnchants | 3.0.9 | 同上，API 4.2–4.21 |
| FlyPE / AutoXP / LockIt | 3.8.3 / 1.1.0 / 1.3.5 | 只支持 API 3.x |
| WarpGUI | 1.3.0 | 打包的 Commando 与自己的调用签名不一致 → `TypeError`，真 PM 上也崩 |
| XPShop | 2.1.0 | libPiggyEconomy 认不出 BedrockEconomy 4.x 的 provider |
| BankGUI | 1.0.0 | 能启，但要求 EconomyAPI 先启用（`plugin.yml` 没写 `depend`） |

五类原因值得记住：

1. **PM4/PM3 的插件占多数**。Poggit 归档里 2023–2024 的发布物基本是 API 4.x，PM5 只认 5.x。
   挑插件时先看 `info.json` 的 `api` 范围（`from` 的 major 必须是 5）。
2. **自带 libasynql/SQLite 的插件要真线程**。stock PHP 下 fork 的 `pmmp\thread` 是单线程垫片：
   类存在、`start()` 不执行 `run()`，这类插件不是"慢"，是永远不会返回。换成官方 pmmp PHP
   就正常（`scripts/fetch-php.sh`）。
3. **协议号可以单独卡人**。`mcpe-protocol` 只写了一个旧版本号的插件，在 2225 的服务端直接拒。
4. **"API 5" 不等于"能跑"**。WarpGUI 声明 `5.15.0~5.36.0`，装上去 `TypeError` ——
   它内嵌的 Commando 版本和它自己的调用方式对不上。声明只是门槛，不是保证。
5. **插件之间还有加载顺序**。`libPiggyEconomy` 这类"运行时选 provider"的库不会去读别人的
   `plugin.yml`，它只看"现在有没有这个插件"。所以经济插件必须**先启用**：`depend` 能保证，
   文件名字母序只是碰运气。BankGUI 靠后者，实测会崩。

## 一个坏 phar 能拖垮整个服

PocketMine 的 `Server::__construct()` 在 `loadPlugins()` / `enablePlugins()` 任一步失败时
直接抛出，宿主进程退出，JVM 只看到 `plugin host closed the connection`。也就是说**装一个不兼容
的插件 = 整台服起不来**，不是"那一个插件不生效"。

所以这个清单只放能启的插件；试错的留在上面那张表里。

## 用法

```bash
bash scripts/fetch-plugins.sh                  # 幂等；已存在的跳过
PORT=19133 bash scripts/serve.sh --no-build    # 宿主机，真实插件 + 探针
bash scripts/docker-serve.sh                   # Docker，14 个真实插件（推荐）
PLUGINS=probe bash scripts/docker-serve.sh     # Docker，只装探针（L4 冒烟）
PLUGINS=extra MUKKIT_PLUGIN_EXTRA=/abs/x.phar bash scripts/docker-serve.sh   # 只装经济 + 指定的
```

想加新插件：先看 Poggit 归档的 `info.json`（`api` 的 major 是 5），再单独放进去起一次服确认，
最后才写进 `fetch-plugins.sh`。

## 下一步

真机逐条（`docs/operations/smoke.md`）之外，这几个插件各自能给出一批"桥外"的反馈：

- **PlayerVaults / PortableCrafting / Trash_Can / BankGUI**：`/pv`、`/pc`、`/trash`、`/bank`
  → 虚拟容器窗口在客户端到底画不画。这四个是目前最大的一块，全部压在同一个未修项上。
- MultiWorld：`/mw create` + `/mw tp` → 世界创建/卸载与传送是否真的落到 Nukkit
- Texter：`/txt add` → 悬浮文字的名牌与位置是否跟着实体镜像走
- Wilderness：圈一块地再挖 → 方块事件与 PM 侧的拒绝是否一致
- PerWorldViewDistance：进服后看渲染距离有没有跟着世界配置变（桥的视距是恒 −1 的已知缺口）

## 带线程的 PHP（可选，但推荐）

```bash
bash scripts/fetch-php.sh        # 下载官方 pmmp PHP 8.4 (ZTS + pmmpthread) 到 vendor/php/<platform>
```

`scripts/serve.sh` 检测到 `vendor/php/<platform>` 就会把 `MUKKIT_PHP_BINARY` 指过去（也可以用同名环境变量
手动指定）。此时宿主的 `AsyncPool` 是**真 worker 线程**，`AsyncTask` 与上游 PocketMine 一致：
并行执行、`publishProgress()` 有效、timings 记录。没有它则退回同步池 —— 功能都在，但任何在
`AsyncTask` 里做阻塞 I/O 的插件（更新检查、bStats、数据库）都会吃掉 tick，重则触发宿主硬超时。

这也是 BedcoreProtect / ChestShop 能不能启的分界线。`docs/design/pm-fork.md` 的
「两档 AsyncPool」记了原理与两条约束（ThreadSafe 里不能存闭包、任务里不能捕获非线程安全对象）。
