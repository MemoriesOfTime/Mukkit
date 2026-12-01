package cn.mukkit.nukkit;

import cn.nukkit.block.Block;
import cn.nukkit.inventory.InventoryType;
import cn.nukkit.item.Item;
import cn.nukkit.network.protocol.ContainerClosePacket;
import cn.nukkit.network.protocol.ContainerOpenPacket;
import cn.nukkit.network.protocol.types.inventory.ContainerType;

import java.util.ArrayList;
import java.util.List;

/**
 * Offline checks for the Nukkit inventory that stands in for a PocketMine window, and for the two
 * packets that put it on the client.
 *
 * <p>The interesting part of the inventory is not "a map holds items"; it is that a chest starts
 * at 27 slots and a double chest's content packet can grow it to 54 without re-creating the
 * window. Getting that wrong drops every slot past 26 on the floor - silently, because `setItem`
 * on a missing slot is an air write, not an exception.</p>
 *
 * <p>The packets are built from the host's frame alone, so what the client is told can be pinned
 * without a client. Three things are checked, and all three were wrong or missing at some point:
 * {@code isIgnoreBlock} (a NetEase client refuses to draw a window whose anchor is not a real
 * block, and every bridged window's anchor is not), the close packet's {@code wasServerInitiated}
 * (a client-initiated close echoed as the server's makes the window flicker back), and the window
 * type falling back instead of throwing. That {@code onOpen} sends exactly one open packet is a
 * structural property, checked by {@code scripts/run-containers.sh} with {@code javap}.</p>
 *
 * <p>`Block.init()` is what makes this runnable without a server: `BaseInventory` builds one air
 * block in its constructor, and Nukkit's item palette is not populated until the block registry
 * is. No player and no client are involved.</p>
 */
public final class ContainerInventoryCheck {

    private static int checks;
    private static int failures;

    private ContainerInventoryCheck() {
    }

    public static void main(String[] args) {
        Block.init();

        BridgedWindowInventory inventory = new BridgedWindowInventory(
                null,
                InventoryType.CHEST,
                7,
                0,
                1,
                64,
                2,
                -1
        );

        check("a chest starts with 27 slots", inventory.getSize() == 27);
        check("the PocketMine window id is kept", inventory.bridgeWindowId() == 7);

        List<Item> single = new ArrayList<>();
        for (int slot = 0; slot < 27; slot++) {
            single.add(Item.AIR_ITEM.clone());
        }
        single.set(3, Item.get(Item.DIAMOND, 0, 5));
        inventory.replaceContents(single);
        check("a slot keeps its item", inventory.getItem(3).getId() == Item.DIAMOND);
        check("a slot keeps its count", inventory.getItem(3).getCount() == 5);
        check("an untouched slot is air", inventory.getItem(4).isNull());

        // A double chest announces 54 slots in the first content packet.
        inventory.resize(54);
        check("a content packet can grow the window to 54", inventory.getSize() == 54);

        List<Item> doubled = new ArrayList<>();
        for (int slot = 0; slot < 54; slot++) {
            doubled.add(Item.AIR_ITEM.clone());
        }
        doubled.set(3, Item.get(Item.DIAMOND, 0, 5));
        doubled.set(53, Item.get(Item.EMERALD, 0, 2));
        inventory.replaceContents(doubled);
        check("the last slot of a double chest is addressable", inventory.getItem(53).getId() == Item.EMERALD);
        check("the last slot keeps its count", inventory.getItem(53).getCount() == 2);
        check("a slot below the old size is still right", inventory.getItem(3).getId() == Item.DIAMOND);

        // ---------------------------------------------------------------- the open packet
        ContainerOpenPacket open = BridgedWindowInventory.openPacket(7, 2, 10, 64, -3, -1L);
        check("the window id is the one Nukkit registered", open.windowId == 7);
        check("the type is PocketMine's, not the Java inventory's", open.type == 2);
        check("the anchor travels as three integers",
                open.x == 10 && open.y == 64 && open.z == -3);
        check("a block-anchored window has no entity id", open.entityId == -1L);
        check("isIgnoreBlock is on: a bridged window has no real block behind it",
                open.isIgnoreBlock);
        check("an entity-anchored window keeps its actor id",
                BridgedWindowInventory.openPacket(8, 0, 0, 0, 0, 42L).entityId == 42L);

        // ---------------------------------------------------------------- the close packet
        ContainerClosePacket server = BridgedWindowInventory.closePacket(7, 0, true);
        check("a server-initiated close says so", server.wasServerInitiated);
        check("the close carries the window id", server.windowId == 7);
        check("the close carries the window type, not NONE", server.type == ContainerType.CONTAINER);
        check("a client-initiated close is not echoed as the server's",
                !BridgedWindowInventory.closePacket(7, 0, false).wasServerInitiated);
        check("the close names a furnace as a furnace",
                BridgedWindowInventory.closePacket(9, 2, true).type == ContainerType.FURNACE);

        // A window type Nukkit does not know (a modded or newer container) must still produce a
        // usable close packet. `ContainerType.from()` throws rather than returning null.
        check("an unknown window type falls back to a plain container",
                BridgedWindowInventory.closePacket(10, 999, true).type == ContainerType.CONTAINER);
        // -1 is PocketMine's INVENTORY, a real type, not an out-of-range one: it must survive as
        // itself. -99 is genuinely outside Nukkit's table and must not throw.
        check("the player's own inventory type survives",
                BridgedWindowInventory.closePacket(11, -1, true).type == ContainerType.INVENTORY);
        check("a type outside Nukkit's table does not throw",
                BridgedWindowInventory.closePacket(12, -99, true).type == ContainerType.CONTAINER);

        System.out.println();
        if (failures > 0) {
            System.out.println("container-inventory FAIL  (" + failures + " of " + checks + " checks)");
            System.exit(1);
        }
        System.out.println("container-inventory PASS  (" + checks + " checks)");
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
}

