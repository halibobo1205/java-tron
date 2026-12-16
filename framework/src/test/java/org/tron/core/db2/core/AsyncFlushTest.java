package org.tron.core.db2.core;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;

import com.google.common.primitives.Bytes;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.protobuf.ByteString;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.tron.common.BaseMethodTest;
import org.tron.common.es.ExecutorServiceManager;
import org.tron.common.exit.ExitManager;
import org.tron.common.exit.ExitManagerTestUtil;
import org.tron.common.utils.ReflectUtils;
import org.tron.common.utils.Sha256Hash;
import org.tron.core.capsule.BlockCapsule;
import org.tron.core.config.args.Args;
import org.tron.core.db2.ISession;
import org.tron.core.db2.common.DB;
import org.tron.core.db2.common.Flusher;
import org.tron.core.db2.common.WrappedByteArray;
import org.tron.core.exception.TronError;

public class AsyncFlushTest extends BaseMethodTest {

  private static final byte[] KEY = "key".getBytes();
  private static final String DB_NAME = "gated";

  private SnapshotManager manager;
  private GatedDb gatedDb;
  private Chainbase chainbase;

  @Override
  protected void beforeContext() {
    Args.getInstance().getStorage().setAsyncFlush(true);
  }

  @Override
  protected void afterInit() {
    manager = context.getBean(SnapshotManager.class);
    while (manager.size() != 0) {
      manager.pop();
    }
    gatedDb = new GatedDb();
    chainbase = new Chainbase(new SnapshotRoot(gatedDb));
    manager.add(chainbase);
    manager.enable();
    manager.setUnChecked(false);
    manager.setMaxSize(1);
    manager.setMaxFlushCount(2);
  }

  @Override
  protected void beforeDestroy() {
    gatedDb.gate.countDown();
  }

  @Test(timeout = 60_000)
  public void testReadsWhileFlushIsRunning() throws Exception {
    applyBlocks(1, 4);
    gatedDb.awaitFlush();

    Assert.assertTrue(gatedDb.rows.isEmpty());
    assertReads(4);
    chainbase.setCursor(Chainbase.Cursor.SOLIDITY);
    Assert.assertArrayEquals(value(2), chainbase.getUnchecked(KEY));
    chainbase.setCursor(Chainbase.Cursor.PBFT, 100);
    Assert.assertArrayEquals(value(2), chainbase.getUnchecked(KEY));
    chainbase.setCursor(Chainbase.Cursor.HEAD);

    gatedDb.gate.countDown();
    manager.shutdown();
    Assert.assertArrayEquals(value(2), gatedDb.get(KEY));
    assertReads(4);
    Assert.assertEquals(2, layerCount());
  }

  @Test(timeout = 60_000)
  public void testCheckpointIsWrittenBeforeDatabases() throws Exception {
    applyBlocks(1, 4);
    gatedDb.awaitFlush();

    byte[] name = DB_NAME.getBytes();
    byte[] checkpointKey = Bytes.concat(new byte[]{0, 0, 0, (byte) name.length}, name, KEY);
    byte[] row = manager.getCheckTmpStore().getDbSource().getData(checkpointKey);
    Assert.assertArrayEquals(value(2), Arrays.copyOfRange(row, 1, row.length));
    Assert.assertTrue(gatedDb.rows.isEmpty());
  }

  @Test(timeout = 60_000)
  public void testNextFlushWaitsForRunningFlush() throws Exception {
    applyBlocks(1, 5);
    gatedDb.awaitFlush();

    ExecutorService blockThread = ExecutorServiceManager.newSingleThreadExecutor("block", true);
    try {
      Future<?> sixth = blockThread.submit(() -> applyBlocks(6, 6));
      Assert.assertThrows(TimeoutException.class, () -> sixth.get(500, TimeUnit.MILLISECONDS));
      Assert.assertEquals(1, gatedDb.flushes);
      gatedDb.gate.countDown();
      sixth.get();
    } finally {
      ExecutorServiceManager.shutdownAndAwaitTermination(blockThread, "block");
    }
    manager.shutdown();
    Assert.assertEquals(2, gatedDb.flushes);
    Assert.assertArrayEquals(value(4), gatedDb.get(KEY));
    assertReads(6);
    Assert.assertEquals(2, layerCount());
  }

  @Test(timeout = 60_000)
  public void testPopWhileFlushIsRunning() throws Exception {
    applyBlocks(1, 4);
    gatedDb.awaitFlush();
    manager.pop();
    manager.pop();
    assertReads(2);

    gatedDb.gate.countDown();
    applyBlocks(3, 6);
    manager.shutdown();
    Assert.assertArrayEquals(value(4), gatedDb.get(KEY));
    assertReads(6);
  }

  @Test(timeout = 60_000)
  public void testLatestBlocksWhileFlushIsRunning() throws Exception {
    for (int i = 1; i <= 4; i++) {
      BlockCapsule block = new BlockCapsule(i, Sha256Hash.ZERO_HASH, i, ByteString.EMPTY);
      try (ISession session = manager.buildSession()) {
        chainBaseManager.getBlockStore().put(block.getBlockId().getBytes(), block);
        chainbase.put(KEY, value(i));
        session.commit();
      }
    }
    gatedDb.awaitFlush();
    SnapshotRoot blockRoot = (SnapshotRoot) manager.getDbs().stream()
        .filter(db -> "block".equals(db.getDbName())).findFirst().get().getHead().getRoot();
    while (blockRoot.get(new BlockCapsule(2, Sha256Hash.ZERO_HASH, 2, ByteString.EMPTY)
        .getBlockId().getBytes()) == null) {
      Thread.sleep(10);
    }

    Assert.assertEquals(Arrays.asList(2L, 3L, 4L), latestBlocks(3));
    Assert.assertEquals(Arrays.asList(0L, 1L, 2L, 3L, 4L), latestBlocks(5));
    Assert.assertTrue(latestBlocks(-1).isEmpty());
  }

  @Test(timeout = 60_000)
  public void testFlushErrorRequestsExitAndStillCloses() {
    ExecutorService worker = ReflectUtils.getFieldValue(manager, "flushWorker");
    worker.shutdown();
    ReflectUtils.setFieldValue(manager, "flushWorker", MoreExecutors.newDirectExecutorService());
    gatedDb.failure = new IllegalStateException("disk error");
    gatedDb.gate.countDown();

    try (MockedStatic<ExitManager> exit = ExitManagerTestUtil.suppressExit()) {
      applyBlocks(1, 4);
      exit.verify(() -> ExitManager.logAndExit(any()), times(1));
      TronError thrown = Assert.assertThrows(TronError.class, () -> applyBlocks(5, 5));
      Assert.assertEquals(TronError.ErrCode.DB_FLUSH, thrown.getErrCode());
      assertReads(4);
      manager.shutdown();
      exit.verify(() -> ExitManager.logAndExit(any()), times(1));
    }
    Assert.assertTrue(gatedDb.rows.isEmpty());
    Assert.assertEquals(4, layerCount());
  }

  private void applyBlocks(int from, int to) {
    for (int i = from; i <= to; i++) {
      try (ISession session = manager.buildSession()) {
        chainbase.put(KEY, value(i));
        chainbase.put(("key" + i).getBytes(), value(i));
        session.commit();
      }
    }
  }

  private void assertReads(int height) {
    Assert.assertArrayEquals(value(height), chainbase.getUnchecked(KEY));
    for (int i = 1; i <= height; i++) {
      Assert.assertArrayEquals(value(i), chainbase.getUnchecked(("key" + i).getBytes()));
    }
  }

  private int layerCount() {
    int count = 0;
    for (Snapshot s = chainbase.getHead(); Snapshot.isImpl(s); s = s.getPrevious()) {
      count++;
    }
    return count;
  }

  private List<Long> latestBlocks(long limit) {
    return chainBaseManager.getBlockStore().getBlockByLatestNum(limit).stream()
        .map(BlockCapsule::getNum).collect(Collectors.toList());
  }

  private static byte[] value(int i) {
    return ("value" + i).getBytes();
  }

  private static class GatedDb implements DB<byte[], byte[]>, Flusher {

    private final Map<WrappedByteArray, byte[]> rows = new ConcurrentHashMap<>();
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch gate = new CountDownLatch(1);
    private volatile RuntimeException failure;
    private volatile int flushes;

    private void awaitFlush() throws InterruptedException {
      entered.await();
    }

    @Override
    public void flush(Map<WrappedByteArray, WrappedByteArray> batch) {
      flushes++;
      entered.countDown();
      try {
        gate.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      if (failure != null) {
        throw failure;
      }
      batch.forEach((k, v) -> {
        if (v.getBytes() == null) {
          rows.remove(k);
        } else {
          rows.put(k, v.getBytes());
        }
      });
    }

    @Override
    public byte[] get(byte[] key) {
      return rows.get(WrappedByteArray.of(key));
    }

    @Override
    public void put(byte[] key, byte[] value) {
      rows.put(WrappedByteArray.of(key), value);
    }

    @Override
    public void remove(byte[] key) {
      rows.remove(WrappedByteArray.of(key));
    }

    @Override
    public long size() {
      return rows.size();
    }

    @Override
    public boolean isEmpty() {
      return rows.isEmpty();
    }

    @Override
    public Iterator<Entry<byte[], byte[]>> iterator() {
      return rows.entrySet().stream().collect(Collectors.toMap(
          e -> e.getKey().getBytes(), Entry::getValue)).entrySet().iterator();
    }

    @Override
    public String getDbName() {
      return DB_NAME;
    }

    @Override
    public DB<byte[], byte[]> newInstance() {
      return new GatedDb();
    }

    @Override
    public void close() {
    }

    @Override
    public void reset() {
    }

    @Override
    public void stat() {
    }
  }
}
