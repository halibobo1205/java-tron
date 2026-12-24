package org.tron.core.db;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.protobuf.ByteString;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.Test;
import org.tron.common.BaseMethodTest;
import org.tron.common.utils.Sha256Hash;
import org.tron.core.capsule.BlockCapsule;
import org.tron.core.db2.ISession;
import org.tron.core.db2.core.Chainbase;
import org.tron.core.db2.core.SnapshotManager;

public class BlockStoreLatestBlocksTest extends BaseMethodTest {

  private SnapshotManager snapshots;
  private BlockStore blocks;

  @Override
  protected void afterInit() {
    snapshots = context.getBean(SnapshotManager.class);
    snapshots.enable();
    while (snapshots.size() != 0) {
      snapshots.pop();
    }
    blocks = chainBaseManager.getBlockStore();
  }

  @Test
  public void latestBlocksStayDistinctWhenTheRootAlreadyHoldsAWalkedLayer() {
    putBlock(1);
    putBlock(2);
    putInRoot(putInLayer(3));

    assertEquals(Arrays.asList(1L, 2L, 3L), latestNumbers(3));
  }

  @Test
  public void latestBlocksStayDistinctWhenTheRootHoldsOnlyTheOldestWalkedLayers() {
    for (long number = 1; number <= 3; number++) {
      putBlock(number);
    }
    BlockCapsule fourth = putInLayer(4);
    BlockCapsule fifth = putInLayer(5);
    putInLayer(6);
    putInRoot(fourth);
    putInRoot(fifth);

    assertEquals(Arrays.asList(4L, 5L, 6L), latestNumbers(3));
    assertEquals(Arrays.asList(3L, 4L, 5L, 6L), latestNumbers(4));
    assertEquals(Arrays.asList(2L, 3L, 4L, 5L, 6L), latestNumbers(5));
  }

  @Test
  public void latestBlocksStayConsecutiveWhenTheRootHoldsBlocksNewerThanTheWalkedLayer() {
    for (long number = 1; number <= 3; number++) {
      putBlock(number);
    }
    putInRoot(putInLayer(4));
    putInRoot(newBlock(5));
    putInRoot(newBlock(6));

    assertEquals(Arrays.asList(5L, 6L), latestNumbers(2));
    assertEquals(Arrays.asList(4L, 5L, 6L), latestNumbers(3));
    assertEquals(Arrays.asList(3L, 4L, 5L, 6L), latestNumbers(4));
    assertEquals(Arrays.asList(1L, 2L, 3L, 4L, 5L, 6L), latestNumbers(6));
  }

  @Test
  public void latestValuesTakeOnlyTheMissingCountFromTheRoot() {
    for (long number = 1; number <= 3; number++) {
      putBlock(number);
    }
    putInLayer(4);
    putInLayer(5);

    assertEquals(3, blocks.getRevokingDB().getlatestValues(3).size());
    assertEquals(Arrays.asList(3L, 4L, 5L), latestNumbers(3));
    assertEquals(4, blocks.getRevokingDB().getlatestValues(4).size());
    assertEquals(Arrays.asList(2L, 3L, 4L, 5L), latestNumbers(4));
  }

  @Test
  public void nonPositiveCountsReturnNoBlocks() {
    for (long number = 1; number <= 3; number++) {
      putBlock(number);
    }

    for (long count : new long[] {0, -1, Integer.MIN_VALUE, Long.MIN_VALUE}) {
      assertTrue(String.valueOf(count), blocks.getBlockByLatestNum(count).isEmpty());
    }
  }

  private List<Long> latestNumbers(long count) {
    return blocks.getBlockByLatestNum(count).stream()
        .map(BlockCapsule::getNum).collect(Collectors.toList());
  }

  private void putBlock(long number) {
    BlockCapsule block = newBlock(number);
    blocks.put(block.getBlockId().getBytes(), block);
  }

  private BlockCapsule putInLayer(long number) {
    BlockCapsule block = newBlock(number);
    try (ISession session = snapshots.buildSession()) {
      blocks.put(block.getBlockId().getBytes(), block);
      session.commit();
    }
    return block;
  }

  private void putInRoot(BlockCapsule block) {
    ((Chainbase) blocks.getRevokingDB()).getHead().getRoot()
        .put(block.getBlockId().getBytes(), block.getData());
  }

  private static BlockCapsule newBlock(long number) {
    return new BlockCapsule(number, Sha256Hash.ZERO_HASH, number, ByteString.EMPTY);
  }
}
