package de.antiesp;

import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import java.util.List;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.world.ChunkUnloadEvent;

final class Listeners implements Listener {
    private final FakeManager m;

    Listeners(FakeManager m) { this.m = m; }

    @EventHandler
    public void load(PlayerChunkLoadEvent e) {
        m.enqueue(e.getPlayer(), e.getWorld(), e.getChunk().getX(), e.getChunk().getZ());
    }

    @EventHandler
    public void unload(PlayerChunkUnloadEvent e) {
        m.forget(e.getPlayer().getUniqueId(), e.getWorld(), e.getChunk().getChunkKey());
    }

    @EventHandler public void quit(PlayerQuitEvent e) { m.forgetPlayer(e.getPlayer().getUniqueId()); }
    @EventHandler public void chunk(ChunkUnloadEvent e) { m.unload(e.getChunk()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        m.unplaced(e.getBlock());
        m.changed(e.getBlock());
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) { m.placed(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) { m.changed(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent e) { m.changed(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent e) { m.changed(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) {
        m.changed(e.getBlock());
        m.changed(e.getSource());
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onForm(BlockFormEvent e) { m.changed(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) { m.changed(e.getToBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntity(EntityChangeBlockEvent e) { m.changed(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) { m.changed(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) { m.changed(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) { e.blockList().forEach(m::changed); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) { e.blockList().forEach(m::changed); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExtend(BlockPistonExtendEvent e) { piston(e.getBlocks(), e.getDirection(), e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRetract(BlockPistonRetractEvent e) { piston(e.getBlocks(), e.getDirection(), e.getBlock()); }

    private void piston(List<Block> blocks, BlockFace dir, Block piston) {
        m.changed(piston);
        for (Block b : blocks) {
            m.changed(b);
            m.placed(b);
            Block destination = b.getRelative(dir);
            m.changed(destination);
            m.placed(destination);
        }
    }
}
