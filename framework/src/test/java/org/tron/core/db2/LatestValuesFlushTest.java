package org.tron.core.db2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.apache.commons.lang3.ArrayUtils;
import org.junit.Test;
import org.tron.common.BaseMethodTest;
import org.tron.common.parameter.CommonParameter;
import org.tron.common.storage.leveldb.LevelDbDataSourceImpl;
import org.tron.common.storage.rocksdb.RocksDbDataSourceImpl;
import org.tron.common.utils.ByteArray;
import org.tron.common.utils.StorageUtils;
import org.tron.core.db.TronStoreWithRevoking;
import org.tron.core.db2.SnapshotRootTest.ProtoCapsuleTest;
import org.tron.core.db2.common.DB;
import org.tron.core.db2.common.LevelDB;
import org.tron.core.db2.common.RocksDB;
import org.tron.core.db2.core.Chainbase;
import org.tron.core.db2.core.SnapshotManager;

public class LatestValuesFlushTest extends BaseMethodTest {

  private SnapshotManager snapshots;

  @Override
  protected void afterInit() {
    snapshots = context.getBean(SnapshotManager.class);
    snapshots.enable();
    while (snapshots.size() != 0) {
      snapshots.pop();
    }
  }

  @Test
  public void latestValuesStayDistinctWhenTheRootGainsTheWalkedLayerAfterTheLookup() {
    AtomicReference<Runnable> afterRootLookup = new AtomicReference<>();
    HookedStore store = new HookedStore(hookedRoot("latest-values-flush-test",
        afterRootLookup));
    snapshots.add(store.getRevokingDB());
    try {
      store.put(key(1), value("b1"));
      store.put(key(2), value("b2"));
      try (ISession session = snapshots.buildSession()) {
        store.put(key(3), value("b3"));
        session.commit();
      }
      afterRootLookup.set(() -> ((Chainbase) store.getRevokingDB()).getHead().getRoot()
          .put(key(3), bytes("b3")));

      List<String> latest = store.getRevokingDB().getlatestValues(2).stream()
          .map(value -> new String(value, StandardCharsets.UTF_8)).sorted()
          .collect(Collectors.toList());

      assertNull("the root was never looked up by key", afterRootLookup.get());
      assertEquals(Arrays.asList("b2", "b3"), latest);
    } finally {
      store.close();
    }
  }

  private static DB<byte[], byte[]> hookedRoot(String name, AtomicReference<Runnable> hook) {
    String dir = StorageUtils.getOutputDirectoryByDbName(name);
    if ("LEVELDB".equalsIgnoreCase(CommonParameter.getInstance().getStorage().getDbEngine())) {
      return new LevelDB(new LevelDbDataSourceImpl(dir, name) {
        @Override
        public byte[] getData(byte[] key) {
          return runAfter(super.getData(key), hook);
        }
      });
    }
    String parent = Paths.get(dir, CommonParameter.getInstance().getStorage().getDbDirectory())
        .toString();
    return new RocksDB(new RocksDbDataSourceImpl(parent, name) {
      @Override
      public byte[] getData(byte[] key) {
        return runAfter(super.getData(key), hook);
      }
    });
  }

  private static <T> T runAfter(T result, AtomicReference<Runnable> hook) {
    Runnable action = hook.getAndSet(null);
    if (action != null) {
      action.run();
    }
    return result;
  }

  private static byte[] key(long number) {
    return ByteArray.fromLong(number);
  }

  private static ProtoCapsuleTest value(String value) {
    return new ProtoCapsuleTest(bytes(value));
  }

  private static byte[] bytes(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }

  private static final class HookedStore extends TronStoreWithRevoking<ProtoCapsuleTest> {

    private HookedStore(DB<byte[], byte[]> db) {
      super(db);
    }

    @Override
    public ProtoCapsuleTest get(byte[] key) {
      byte[] value = this.revokingDB.getUnchecked(key);
      return ArrayUtils.isEmpty(value) ? null : new ProtoCapsuleTest(value);
    }
  }
}
