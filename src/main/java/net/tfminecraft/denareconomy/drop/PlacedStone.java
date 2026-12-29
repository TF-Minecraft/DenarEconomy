package net.tfminecraft.denareconomy.drop;

import java.util.BitSet;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.PistonMoveReaction;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.block.BlockState;
import net.tfminecraft.denareconomy.loaders.DropLoader;
import org.bukkit.persistence.PersistentDataType;

/**
 * Remembers which reward block was put there by someone, so it pays no denars again.
 *
 * <p>The marks are one bit per block, at most 512 bytes per 16-block section, in the chunk's own
 * data: they are saved with the blocks they describe and never written on their own. Stone placed
 * before this existed has no mark and counts as natural.
 *
 * <p>A mark is only looked at while a tracked block is in that spot, so a mark left behind by a broken
 * or exploded block does no harm. It is deliberately not cleared there: a faked break event, or an
 * explosion that is rolled back, would turn placed stone into natural stone. Only a block that grows, forms
 * or is pushed into the spot replaces the mark.
 */
public class PlacedStone implements Listener {

    private static final Set<Material> TRACKED = EnumSet.of(Material.STONE, Material.DEEPSLATE,
            Material.ANDESITE, Material.DIORITE, Material.GRANITE, Material.TUFF);

    public static boolean isTracked(Material material) {
        if (material == null) return false;
        return switch (material) {
            case WHEAT, CARROTS, POTATOES, BEETROOTS -> false;
            default -> TRACKED.contains(material) || DropLoader.getByBlock(material) != null;
        };
    }

    public static boolean isPlaced(Block block) {
        return isTracked(block.getType()) && section(block).get(index(block));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Material type = event.getBlockPlaced().getType();
        if (!event.canBuild() || !isTracked(type)) return;
        if (event instanceof BlockMultiPlaceEvent multi) {
            for (BlockState half : multi.getReplacedBlockStates()) mark(half.getBlock(), true);
        } else if (event.getBlockReplacedState().getType() != type) {
            // Other plugins ask "may I build here?" with a placement of the block that is already there.
            mark(event.getBlockPlaced(), true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTree(StructureGrowEvent event) {
        if (!event.isFromBonemeal()) clearGrowth(event.getBlocks());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFertilize(BlockFertilizeEvent event) {
        clearGrowth(event.getBlocks());
    }

    /** Bone-mealed kelp, grass and ferns change material but are still the planted block. */
    private static Material plant(Material type) {
        return switch (type) {
            case KELP_PLANT -> Material.KELP;
            case TALL_GRASS -> Material.SHORT_GRASS;
            case LARGE_FERN -> Material.FERN;
            default -> type;
        };
    }

    private static void clearGrowth(Iterable<BlockState> growth) {
        for (BlockState state : growth) {
            // A block that only ages is still the planted one.
            if (isTracked(state.getType()) && plant(state.getBlock().getType()) != plant(state.getType())) {
                mark(state.getBlock(), false);
            }
        }
    }

    // Growing, spreading and forming each have their own handler list.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent event) {
        clearGrowth(List.of(event.getNewState()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent event) {
        clearGrowth(List.of(event.getNewState()));
    }

    /** Debris of an explosion lands as a new block, wherever it was thrown from. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent event) {
        if (isTracked(event.getTo())) mark(event.getBlock(), true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onForm(BlockFormEvent event) {
        if (isTracked(event.getNewState().getType())) mark(event.getBlock(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExtend(BlockPistonExtendEvent event) {
        move(event, event.getBlocks());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRetract(BlockPistonRetractEvent event) {
        move(event, event.getBlocks());
    }

    /** The direction is the way the blocks move, for both extending and retracting. */
    private static void move(BlockPistonEvent event, Iterable<Block> blocks) {
        // Read everything first: a block often moves into the spot another one leaves.
        Map<Block, Boolean> arrivals = new LinkedHashMap<>();
        for (Block block : blocks) {
            // Paper also lists the blocks a piston breaks; those do not arrive anywhere.
            if (isTracked(block.getType()) && block.getPistonMoveReaction() != PistonMoveReaction.BREAK) {
                arrivals.put(block.getRelative(event.getDirection()), isPlaced(block));
            }
        }
        arrivals.forEach(PlacedStone::mark);
    }

    private static void mark(Block block, boolean placed) {
        BitSet marks = section(block);
        int index = index(block);
        if (marks.get(index) == placed) return;
        marks.set(index, placed);
        var data = block.getChunk().getPersistentDataContainer();
        if (marks.isEmpty()) {
            data.remove(key(block));
        } else {
            data.set(key(block), PersistentDataType.LONG_ARRAY, marks.toLongArray());
        }
    }

    private static BitSet section(Block block) {
        long[] marks = block.getChunk().getPersistentDataContainer()
                .get(key(block), PersistentDataType.LONG_ARRAY);
        return marks == null ? new BitSet() : BitSet.valueOf(marks);
    }

    private static NamespacedKey key(Block block) {
        return new NamespacedKey("denareconomy", "placed_stone/" + (block.getY() >> 4));
    }

    private static int index(Block block) {
        return (block.getY() & 15) << 8 | (block.getZ() & 15) << 4 | (block.getX() & 15);
    }
}
