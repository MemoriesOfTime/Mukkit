package cn.mukkit.nukkit;

import cn.nukkit.Player;
import cn.nukkit.inventory.ContainerInventory;
import cn.nukkit.inventory.InventoryType;
import cn.nukkit.item.Item;
import cn.nukkit.network.protocol.ContainerClosePacket;
import cn.nukkit.network.protocol.ContainerOpenPacket;
import cn.nukkit.network.protocol.types.inventory.ContainerType;

import java.util.HashMap;

/**
 * A container window whose contents belong to the PocketMine side.
 *
 * <p>Nukkit's own containers are backed by block entities and are ticked by the level. A
 * PocketMine plugin's chest is a plain object in the PHP process; the only thing Nukkit needs is
 * a real {@link ContainerInventory} registered under the same window id, so the client's item
 * moves arrive as an {@code InventoryTransactionEvent} instead of being dropped as an unknown
 * window.</p>
 *
 * <p>{@link #onOpen} sends the window with PocketMine's own network type and anchor, not the
 * type of the Java inventory object: the client draws a furnace because PM said furnace, even
 * though the Java side only cares about slot count.</p>
 *
 * <p><b>One open packet, not two.</b> {@link ContainerInventory#onOpen} already sends a
 * {@code ContainerOpenPacket} and a content packet, using the Java inventory type's network id.
 * Calling it and then sending our own used to put two open packets for the same window id on the
 * wire; a Bedrock client accepts the first and discards the second, so a bridged window opened on
 * the server and never appeared on the client. The superclass call is therefore skipped and only
 * its viewer bookkeeping is repeated here.</p>
 */
final class BridgedWindowInventory extends ContainerInventory {

    private final int windowId;
    private final int networkType;
    private final int x;
    private final int y;
    private final int z;
    private final long entityId;

    BridgedWindowInventory(Player holder, InventoryType type, int windowId, int networkType,
                           int x, int y, int z, long entityId) {
        super(holder, type, new HashMap<>(), null, null);
        this.windowId = windowId;
        this.networkType = networkType;
        this.x = x;
        this.y = y;
        this.z = z;
        this.entityId = entityId;
    }

    int bridgeWindowId() {
        return windowId;
    }

    /**
     * Container size is not part of a Bedrock open packet. A double chest (54) or a modded
     * inventory announces its size with the first content packet, so the mirror grows the Java
     * inventory then. {@code size} is protected in {@code BaseInventory}; a subclass is the
     * intended way to change it.
     */
    void resize(int size) {
        if (size > 0 && size != this.size) {
            this.size = size;
        }
    }

    /** Replaces the whole window without sending one packet per slot. */
    void replaceContents(Iterable<Item> items) {
        this.slots.clear();
        int slot = 0;
        for (Item item : items) {
            if (item != null && !item.isNull()) {
                this.slots.put(slot, item.clone());
            }
            slot++;
        }
    }

    @Override
    public void onOpen(Player who) {
        // Not `super.onOpen(who)`: see the class comment. `BaseInventory.onOpen()` would also add
        // the viewer; that part is the only thing needed here, and no vibration is emitted
        // because a bridged window has no source block to vibrate from.
        getViewers().add(who);
        int id = who.getWindowId(this);
        if (id < 0) {
            // Removed between `addWindow()` and here; sending a packet with id -1 would close
            // whatever window the client has instead of opening this one.
            return;
        }
        who.dataPacket(openPacket(id, networkType, x, y, z, entityId));
        sendContents(who);
    }

    @Override
    public void onClose(Player who) {
        // Again not `super.onClose(who)`: it sends ContainerClosePacket, and this method sends
        // one too. The `closingWindowId` dance is upstream's, kept because it decides whether
        // the client considers the close its own action (no echo) or the server's.
        int id = who.getWindowId(this);
        if (id >= 0 && who.getClosingWindowId() != Integer.MAX_VALUE) {
            who.dataPacket(closePacket(id, networkType, who.getClosingWindowId() != id));
        }
        getViewers().remove(who);
    }

    /**
     * The open packet for a bridged window.
     *
     * <p>{@code isIgnoreBlock} is the NetEase-only extension added in 1.21.124. Without it the
     * client validates that the anchor block really is the container it is told to draw; a
     * bridged window's anchor is whatever position the plugin named (often air), so the window
     * is refused and nothing appears. Every window that reaches this class is virtual - a real
     * block entity takes the binding path in {@link ContainerMirror} - so the flag is always on.
     * Non-NetEase clients do not encode the field at all.</p>
     */
    static ContainerOpenPacket openPacket(int windowId, int networkType, int x, int y, int z, long entityId) {
        ContainerOpenPacket packet = new ContainerOpenPacket();
        packet.windowId = windowId;
        packet.type = networkType;
        packet.x = x;
        packet.y = y;
        packet.z = z;
        packet.entityId = entityId;
        packet.isIgnoreBlock = true;
        return packet;
    }

    static ContainerClosePacket closePacket(int windowId, int networkType, boolean serverInitiated) {
        ContainerClosePacket packet = new ContainerClosePacket();
        packet.windowId = windowId;
        packet.wasServerInitiated = serverInitiated;
        try {
            packet.type = ContainerType.from(networkType);
        } catch (RuntimeException e) {
            packet.type = ContainerType.CONTAINER;
        }
        return packet;
    }
}
