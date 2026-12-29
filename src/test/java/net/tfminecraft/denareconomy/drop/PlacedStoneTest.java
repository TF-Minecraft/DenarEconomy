package net.tfminecraft.denareconomy.drop;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

class PlacedStoneTest {
  private ServerMock server;
  private World world;

  @BeforeEach
  void setup() {
    server = MockBukkit.mock();
    world = server.addSimpleWorld("mine");
    server.getPluginManager().registerEvents(new PlacedStone(), MockBukkit.createMockPlugin());
  }

  @AfterEach
  void cleanup() {
    MockBukkit.unmock();
  }

  @ParameterizedTest
  @EnumSource(
      value = Material.class,
      names = {"STONE", "DEEPSLATE", "ANDESITE", "DIORITE", "GRANITE", "TUFF"})
  void placedStoneIsRememberedAndNaturalStoneNextToItIsNot(Material type) {
    Block placed = place(-1, 5, -1, type);
    assertTrue(PlacedStone.isPlaced(placed));
    for (Block other :
        List.of(
            set(-2, 5, -1, type),
            set(-1, 6, -1, type),
            set(-1, 5, -2, type),
            set(-1, 21, -1, type), // same spot one section up
            set(15, 5, -1, type))) { // same spot one chunk over
      assertFalse(PlacedStone.isPlaced(other), other.getLocation()::toString);
    }
  }

  @Test
  void everyBlockOfASectionHasItsOwnMarkAndTheSectionStaysSmall() {
    for (int i = 0; i < 4096; i += 2) {
      place(i & 15, i >> 8, i >> 4 & 15, Material.STONE);
    }
    for (int i = 0; i < 4096; i++) {
      Block block = set(i & 15, i >> 8, i >> 4 & 15, Material.STONE);
      assertEquals(i % 2 == 0, PlacedStone.isPlaced(block));
    }
    assertEquals(1, world.getChunkAt(0, 0).getPersistentDataContainer().getKeys().size());
  }

  @Test
  void otherBlocksAndRefusedPlacementsLeaveNoMark() {
    assertFalse(PlacedStone.isPlaced(place(0, 5, 0, Material.DIRT)));
    BlockPlaceEvent refused = placement(set(1, 5, 0, Material.STONE));
    call(refused, true);
    assertFalse(PlacedStone.isPlaced(refused.getBlock()));
    assertTrue(world.getChunkAt(0, 0).getPersistentDataContainer().isEmpty());
  }

  @Test
  void aPermissionProbeAgainstExistingStoneDoesNotMarkIt() {
    Block natural = set(0, 5, 0, Material.STONE);
    BlockPlaceEvent probe = placement(natural);
    when(probe.getBlockReplacedState().getType()).thenReturn(Material.STONE);
    call(probe, false);
    assertFalse(PlacedStone.isPlaced(natural));
  }

  @Test
  void breaksAndExplosionsThatMayBeFakedOrRolledBackKeepTheMark() {
    Block block = place(0, 5, 0, Material.ANDESITE);
    call(new BlockBreakEvent(block, mock(Player.class)), false);
    assertTrue(PlacedStone.isPlaced(block));
    BlockExplodeEvent explosion = mock(BlockExplodeEvent.class);
    when(explosion.getHandlers()).thenReturn(BlockExplodeEvent.getHandlerList());
    when(explosion.blockList()).thenReturn(List.of(block));
    server.getPluginManager().callEvent(explosion);
    assertTrue(PlacedStone.isPlaced(block));
  }

  @Test
  void stoneThatFormsInAMinedSpotIsNaturalAgain() {
    Block block = place(0, 5, 0, Material.STONE);
    call(formed(block, Material.STONE), true);
    assertTrue(PlacedStone.isPlaced(block));
    call(formed(block, Material.COBBLESTONE), false);
    assertTrue(PlacedStone.isPlaced(block));
    call(formed(block, Material.STONE), false);
    assertFalse(PlacedStone.isPlaced(block));
    assertTrue(block.getChunk().getPersistentDataContainer().isEmpty(), "An empty section is dropped");
  }

  @Test
  void configuredWoodSurvivesDeniedBuildsAndClearsOnlyForRealGrowth() {
    var drops = net.tfminecraft.denareconomy.loaders.DropLoader.get();
    var previous = drops.put(Material.OAK_LOG, mock(Drop.class));
    try {
      Block block = place(2, 50, 0, Material.OAK_LOG);
      assertTrue(PlacedStone.isPlaced(block));
      var state = mock(BlockState.class);
      when(state.getBlock()).thenReturn(block);
      when(state.getType()).thenReturn(Material.OAK_LOG);
      var tree = mock(org.bukkit.event.world.StructureGrowEvent.class);
      when(tree.getBlocks()).thenReturn(List.of(state));
      var tracker = new PlacedStone();
      tracker.onTree(tree);
      assertTrue(PlacedStone.isPlaced(block));
      block.setType(Material.AIR);
      when(tree.isFromBonemeal()).thenReturn(true);
      tracker.onTree(tree);
      block.setType(Material.OAK_LOG);
      assertTrue(PlacedStone.isPlaced(block));
      block.setType(Material.AIR);
      var fertilize = mock(org.bukkit.event.block.BlockFertilizeEvent.class);
      when(fertilize.getBlocks()).thenReturn(List.of(state));
      tracker.onFertilize(fertilize);
      block.setType(Material.OAK_LOG);
      assertFalse(PlacedStone.isPlaced(block));
      var denied = placement(block);
      denied.setBuild(false);
      tracker.onPlace(denied);
      assertFalse(PlacedStone.isPlaced(block));
      when(state.getType()).thenReturn(Material.DIRT);
      tracker.onFertilize(fertilize);
      assertFalse(PlacedStone.isTracked(null));
      for (Material crop : List.of(Material.WHEAT, Material.POTATOES, Material.CARROTS, Material.BEETROOTS)) {
        assertFalse(PlacedStone.isTracked(crop));
      }
    } finally {
      if (previous == null) drops.remove(Material.OAK_LOG);
      else drops.put(Material.OAK_LOG, previous);
    }
  }

  @Test
  void regrownBlocksAreNaturalAndBothHalvesOfATallPlacementAreMarked() {
    Block lower = place(2, 60, 0, Material.TUFF);
    var state = mock(BlockState.class);
    when(state.getBlock()).thenReturn(lower);
    when(state.getType()).thenReturn(Material.TUFF);
    var tracker = new PlacedStone();
    tracker.onGrow(new org.bukkit.event.block.BlockGrowEvent(lower, state));
    assertTrue(PlacedStone.isPlaced(lower), "Aging keeps the mark");
    lower.setType(Material.AIR);
    tracker.onGrow(new org.bukkit.event.block.BlockGrowEvent(lower, state));
    lower.setType(Material.TUFF);
    assertFalse(PlacedStone.isPlaced(lower));

    Block upper = set(2, 61, 0, Material.TUFF);
    var upperState = mock(BlockState.class);
    when(upperState.getBlock()).thenReturn(upper);
    var tall = mock(org.bukkit.event.block.BlockMultiPlaceEvent.class);
    when(tall.canBuild()).thenReturn(true);
    when(tall.getBlockPlaced()).thenReturn(lower);
    when(tall.getReplacedBlockStates()).thenReturn(List.of(state, upperState));
    tracker.onPlace(tall);
    assertTrue(PlacedStone.isPlaced(lower));
    assertTrue(PlacedStone.isPlaced(upper));

    upper.setType(Material.WATER);
    when(upperState.getType()).thenReturn(Material.TUFF);
    tracker.onSpread(new org.bukkit.event.block.BlockSpreadEvent(upper, lower, upperState));
    upper.setType(Material.TUFF);
    assertFalse(PlacedStone.isPlaced(upper));
  }

  @Test
  void bonemealedPlantsStayPlacedAndATreeReplacesAPlacedSapling() {
    var drops = net.tfminecraft.denareconomy.loaders.DropLoader.get();
    var before = new java.util.HashMap<>(drops);
    try {
      for (Material type : List.of(Material.KELP, Material.KELP_PLANT, Material.SHORT_GRASS, Material.TALL_GRASS,
          Material.FERN, Material.LARGE_FERN, Material.OAK_SAPLING, Material.OAK_LOG)) {
        drops.put(type, mock(Drop.class));
      }
      assertTrue(placedAfterGrowth(Material.KELP, Material.KELP_PLANT));
      assertTrue(placedAfterGrowth(Material.SHORT_GRASS, Material.TALL_GRASS));
      assertTrue(placedAfterGrowth(Material.FERN, Material.LARGE_FERN));
      assertFalse(placedAfterGrowth(Material.OAK_SAPLING, Material.OAK_LOG));
    } finally {
      drops.clear();
      drops.putAll(before);
    }
  }

  private boolean placedAfterGrowth(Material planted, Material grown) {
    Block block = place(4, 80, 0, planted);
    var state = mock(BlockState.class);
    when(state.getBlock()).thenReturn(block);
    when(state.getType()).thenReturn(grown);
    new PlacedStone().onGrow(new org.bukkit.event.block.BlockGrowEvent(block, state));
    block.setType(grown);
    return PlacedStone.isPlaced(block);
  }

  @Test
  void aBlockThatBreaksOnAPistonDoesNotTouchTheNextMark() {
    Block next = place(3, 70, 0, Material.TUFF);
    Block broken = mock(Block.class);
    when(broken.getType()).thenReturn(Material.TUFF);
    when(broken.getPistonMoveReaction()).thenReturn(org.bukkit.block.PistonMoveReaction.BREAK);
    when(broken.getRelative(BlockFace.EAST)).thenReturn(next);
    new PlacedStone().onExtend(new BlockPistonExtendEvent(broken, List.of(broken), BlockFace.EAST));
    assertTrue(PlacedStone.isPlaced(next));
  }

  @Test
  void landedDebrisCountsAsPlaced() {
    Block block = set(0, 5, 0, Material.TUFF);
    FallingBlock debris = mock(FallingBlock.class);
    call(new EntityChangeBlockEvent(debris, block, Material.SAND.createBlockData()), false);
    assertFalse(PlacedStone.isPlaced(block));
    call(new EntityChangeBlockEvent(debris, block, Material.TUFF.createBlockData()), true);
    assertFalse(PlacedStone.isPlaced(block));
    call(new EntityChangeBlockEvent(debris, block, Material.TUFF.createBlockData()), false);
    assertTrue(PlacedStone.isPlaced(block));
  }

  @Test
  void otherBlocksOnAPistonAreIgnored() {
    Block dirt = set(0, 5, 0, Material.DIRT);
    call(new BlockPistonExtendEvent(dirt, List.of(dirt), BlockFace.EAST), false);
    assertTrue(dirt.getChunk().getPersistentDataContainer().isEmpty());
  }

  @Test
  void pistonsCarryMarksAcrossChunksAndNaturalStoneReplacesOldOnes() {
    // placed, natural, then a spot with an old mark: pushed east over the chunk border.
    Block first = place(14, 5, 0, Material.GRANITE);
    Block second = set(15, 5, 0, Material.DIORITE);
    Block third = place(16, 5, 0, Material.STONE);
    third.setType(Material.AIR);
    var push = new BlockPistonExtendEvent(first, List.of(movable(first), movable(second)), BlockFace.EAST);
    call(push, true);
    assertTrue(PlacedStone.isPlaced(first));
    assertFalse(PlacedStone.isPlaced(second));

    call(push, false);
    first.setType(Material.AIR);
    second.setType(Material.GRANITE);
    third.setType(Material.DIORITE);
    assertTrue(PlacedStone.isPlaced(second));
    assertFalse(PlacedStone.isPlaced(third));

    // Pulled back in the direction of movement, as Paper reports it.
    call(new BlockPistonRetractEvent(first, List.of(movable(second), movable(third)), BlockFace.WEST), false);
    first.setType(Material.GRANITE);
    second.setType(Material.DIORITE);
    assertTrue(PlacedStone.isPlaced(first));
    assertFalse(PlacedStone.isPlaced(second));
  }

  /** MockBukkit has no piston reactions. */
  private static Block movable(Block block) {
    Block moved = spy(block);
    doReturn(org.bukkit.block.PistonMoveReaction.MOVE).when(moved).getPistonMoveReaction();
    return moved;
  }

  private Block set(int x, int y, int z, Material type) {
    Block block = world.getBlockAt(x, y, z);
    block.setType(type);
    return block;
  }

  private Block place(int x, int y, int z, Material type) {
    Block block = set(x, y, z, type);
    call(placement(block), false);
    return block;
  }

  private static BlockPlaceEvent placement(Block block) {
    return new BlockPlaceEvent(
        block, mock(BlockState.class), block, new ItemStack(Material.STONE), mock(Player.class),
        true, EquipmentSlot.HAND);
  }

  private static BlockFormEvent formed(Block block, Material type) {
    BlockState state = mock(BlockState.class);
    when(state.getType()).thenReturn(type);
    return new BlockFormEvent(block, state);
  }

  /** Through the real dispatcher, so skipping cancelled events is tested too. */
  private <E extends Event & Cancellable> void call(E event, boolean cancelled) {
    event.setCancelled(cancelled);
    server.getPluginManager().callEvent(event);
  }
}
