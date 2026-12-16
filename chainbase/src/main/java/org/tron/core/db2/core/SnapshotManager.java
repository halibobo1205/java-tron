package org.tron.core.db2.core;

import com.google.common.collect.Maps;
import com.google.common.primitives.Bytes;
import com.google.common.primitives.Ints;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.google.common.util.concurrent.MoreExecutors;
import java.io.File;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import javax.annotation.PostConstruct;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.tron.common.error.TronDBException;
import org.tron.common.es.ExecutorServiceManager;
import org.tron.common.exit.ExitManager;
import org.tron.common.parameter.CommonParameter;
import org.tron.common.utils.FileUtil;
import org.tron.common.utils.StorageUtils;
import org.tron.core.db.RevokingDatabase;
import org.tron.core.db.TronDatabase;
import org.tron.core.db2.ISession;
import org.tron.core.db2.common.DB;
import org.tron.core.db2.common.IRevokingDB;
import org.tron.core.db2.common.Key;
import org.tron.core.db2.common.Value;
import org.tron.core.db2.common.WrappedByteArray;
import org.tron.core.exception.RevokingStoreIllegalStateException;
import org.tron.core.exception.TronError;
import org.tron.core.store.CheckPointV2Store;
import org.tron.core.store.CheckTmpStore;

@Slf4j(topic = "DB")
public class SnapshotManager implements RevokingDatabase {

  public static final int DEFAULT_MIN_FLUSH_COUNT = 1;
  private static final int DEFAULT_STACK_MAX_SIZE = 256;
  private static final long ONE_MINUTE_MILLS = 60*1000L;
  private static final String CHECKPOINT_V2_DIR = "checkpoint";
  @Getter
  private List<Chainbase> dbs = new ArrayList<>();
  @Getter
  private int size = 0;
  private AtomicInteger maxSize = new AtomicInteger(DEFAULT_STACK_MAX_SIZE);

  private boolean disabled = true;
  // for test
  @Getter
  private int activeSession = 0;
  // for test
  @Setter
  private boolean unChecked = true;

  private volatile int flushCount = 0;

  private volatile boolean  hitDown;

  private Map<String, ListeningExecutorService> flushServices = new HashMap<>();

  private ScheduledExecutorService pruneCheckpointThread = null;
  private final String pruneName = "checkpoint-prune";

  private boolean asyncFlush = false;
  private ExecutorService flushWorker = null;
  private final String flushWorkerName = "flush-worker";
  private PendingFlush pendingFlush = null;

  @Autowired
  @Setter
  @Getter
  private CheckTmpStore checkTmpStore;

  @Setter
  private volatile int maxFlushCount = DEFAULT_MIN_FLUSH_COUNT;

  private int checkpointVersion = 1;   // default v1

  public SnapshotManager(String checkpointPath) {
  }

  @PostConstruct
  public void init() {
    checkpointVersion = CommonParameter.getInstance().getStorage().getCheckpointVersion();
    asyncFlush = CommonParameter.getInstance().getStorage().isAsyncFlush();
    if (asyncFlush) {
      flushWorker = ExecutorServiceManager.newSingleThreadExecutor(flushWorkerName);
    }
    // prune checkpoint
    if (isV2Open()) {
      pruneCheckpointThread = ExecutorServiceManager.newSingleThreadScheduledExecutor(pruneName);
      pruneCheckpointThread.scheduleWithFixedDelay(() -> {
        try {
          if (!unChecked) {
            pruneCheckpoint();
          }
        } catch (Throwable t) {
          logger.error("Exception in prune checkpoint", t);
        }
      }, 10000, 3600, TimeUnit.MILLISECONDS);
    }
  }

  public static String simpleDecode(byte[] bytes) {
    byte[] lengthBytes = Arrays.copyOf(bytes, 4);
    int length = Ints.fromByteArray(lengthBytes);
    byte[] value = Arrays.copyOfRange(bytes, 4, 4 + length);
    return new String(value);
  }

  public ISession buildSession() {
    return buildSession(false);
  }

  public synchronized ISession buildSession(boolean forceEnable) {
    if (disabled && !forceEnable) {
      return new Session(this);
    }

    boolean disableOnExit = disabled && forceEnable;
    if (forceEnable) {
      disabled = false;
    }

    if (pendingFlush != null && pendingFlush.isDone()) {
      completePendingFlush();
    }

    if (size > maxSize.get() && !hitDown) {
      flushCount = flushCount + (size - maxSize.get());
      updateSolidity(size - maxSize.get());
      size = maxSize.get();
      flush();
    }

    advance();
    ++activeSession;
    return new Session(this, disableOnExit);
  }

  @Override
  public void setCursor(Chainbase.Cursor cursor) {
    dbs.forEach(db -> db.setCursor(cursor));
  }

  @Override
  public void setCursor(Chainbase.Cursor cursor, long offset) {
    dbs.forEach(db -> db.setCursor(cursor, offset));
  }

  @Override
  public void add(IRevokingDB db) {
    Chainbase revokingDB = (Chainbase) db;
    dbs.add(revokingDB);
    flushServices.put(revokingDB.getDbName(),
        MoreExecutors.listeningDecorator(ExecutorServiceManager.newSingleThreadExecutor(
            "flush-service-" + revokingDB.getDbName())));
  }

  private void advance() {
    dbs.forEach(db -> db.setHead(db.getHead().advance()));
    ++size;
  }

  private void retreat() {
    dbs.forEach(db -> db.setHead(db.getHead().retreat()));
    --size;
  }

  public void merge() {
    if (activeSession <= 0) {
      throw new RevokingStoreIllegalStateException(activeSession);
    }

    if (size < 2) {
      return;
    }

    dbs.forEach(db -> db.getHead().getPrevious().merge(db.getHead()));
    retreat();
    --activeSession;
  }

  public synchronized void revoke() {
    if (disabled) {
      return;
    }

    if (activeSession <= 0) {
      throw new RevokingStoreIllegalStateException(activeSession);
    }

    if (size <= 0) {
      return;
    }

    disabled = true;

    try {
      retreat();
    } finally {
      disabled = false;
    }
    --activeSession;
  }

  public synchronized void commit() {
    if (activeSession <= 0) {
      throw new RevokingStoreIllegalStateException(activeSession);
    }

    --activeSession;

    dbs.forEach(db -> {
      if (db.getHead().isOptimized()) {
        db.getHead().reloadToMem();
      }
    });
  }

  public synchronized void pop() {
    if (activeSession != 0) {
      throw new RevokingStoreIllegalStateException(
          String.format("activeSession has to be equal 0, current %d", activeSession));
    }

    if (size <= 0) {
      throw new RevokingStoreIllegalStateException(
          String.format("there is not snapshot to be popped, current: %d", size));
    }

    disabled = true;

    try {
      retreat();
    } finally {
      disabled = false;
    }
  }

  @Override
  public void fastPop() {
    pop();
  }

  public synchronized void enable() {
    disabled = false;
  }

  @Override
  public int size() {
    return size;
  }

  public int getMaxSize() {
    return maxSize.get();
  }

  @Override
  public void setMaxSize(int maxSize) {
    this.maxSize.set(maxSize);
  }

  public synchronized void disable() {
    disabled = true;
  }

  @Override
  public void shutdown() {
    drainPendingFlush();
    ExecutorServiceManager.shutdownAndAwaitTermination(flushWorker, flushWorkerName);
    ExecutorServiceManager.shutdownAndAwaitTermination(pruneCheckpointThread, pruneName);
    flushServices.forEach((key, value) -> ExecutorServiceManager.shutdownAndAwaitTermination(value,
        "flush-service-" + key));
  }

  public void updateSolidity(int hops) {
    for (int i = 0; i < hops; i++) {
      for (Chainbase db : dbs) {
        db.getHead().updateSolidity();
      }
    }
  }

  public boolean shouldBeRefreshed() {
    return flushCount >= maxFlushCount;
  }

  private void refresh() {
    List<ListenableFuture<?>> futures = new ArrayList<>(dbs.size());
    for (Chainbase db : dbs) {
      futures.add(flushServices.get(db.getDbName()).submit(() -> refreshOne(db)));
    }
    awaitAll(futures);
  }

  private void awaitAll(List<ListenableFuture<?>> futures) {
    Future<?> future = Futures.allAsList(futures);
    try {
      future.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TronDBException(e);
    } catch (ExecutionException e) {
      throw new TronDBException(e);
    }
  }

  private void refreshOne(Chainbase db) {
    if (Snapshot.isRoot(db.getHead())) {
      return;
    }

    List<Snapshot> snapshots = new ArrayList<>();

    SnapshotRoot root = (SnapshotRoot) db.getHead().getRoot();
    Snapshot next = root;
    for (int i = 0; i < flushCount; ++i) {
      next = next.getNext();
      snapshots.add(next);
    }

    root.merge(snapshots);

    root.resetSolidity();
    if (db.getHead() == next) {
      db.setHead(root);
    } else {
      next.getNext().setPrevious(root);
      root.setNext(next.getNext());
    }
  }

  public void flush() {
    if (unChecked) {
      return;
    }

    if (shouldBeRefreshed()) {
      if (asyncFlush) {
        flushAsync();
        return;
      }
      try {
        long start = System.currentTimeMillis();
        if (!isV2Open()) {
          deleteCheckpoint();
        }
        createCheckpoint();

        long checkPointEnd = System.currentTimeMillis();
        refresh();
        flushCount = 0;
        logger.info("Flush cost: {} ms, create checkpoint cost: {} ms, refresh cost: {} ms.",
            System.currentTimeMillis() - start,
            checkPointEnd - start,
            System.currentTimeMillis() - checkPointEnd
        );
      } catch (TronDBException | TronError e) {
        throw fatalFlushError(e);
      }
    }
  }

  private TronError fatalFlushError(Throwable e) {
    logger.error(" Find fatal error, program will be exited soon.", e);
    hitDown = true;
    return ExitManager.requestExit(new TronError(e, TronError.ErrCode.DB_FLUSH));
  }

  private void flushAsync() {
    long start = System.currentTimeMillis();
    completePendingFlush();
    long waited = System.currentTimeMillis() - start;
    if (waited > 0) {
      logger.info("Wait for previous async flush cost: {} ms.", waited);
    }
    if (flushCount == 0) {
      return;
    }

    List<FrozenLayers> frozen = dbs.stream()
        .filter(db -> !Snapshot.isRoot(db.getHead()))
        .map(db -> new FrozenLayers(db, oldestLayers(db)))
        .collect(Collectors.toList());
    frozen.forEach(FrozenLayers::markFlushing);
    try {
      pendingFlush = new PendingFlush(flushWorker.submit(() -> writeFrozen(frozen)), frozen);
    } catch (RejectedExecutionException e) {
      throw fatalFlushError(e);
    }
    flushCount = 0;
  }

  private void writeFrozen(List<FrozenLayers> frozen) {
    try {
      long start = System.currentTimeMillis();
      if (!isV2Open()) {
        deleteCheckpoint();
      }
      Map<WrappedByteArray, WrappedByteArray> batch = new HashMap<>();
      frozen.forEach(f -> collectCheckpoint(batch, f.root.getDbName(), f.layers));
      writeCheckpoint(batch);

      long checkPointEnd = System.currentTimeMillis();
      awaitAll(frozen.stream()
          .map(f -> flushServices.get(f.root.getDbName()).submit(() -> f.root.merge(f.layers)))
          .collect(Collectors.toList()));
      long end = System.currentTimeMillis();
      logger.info("Async flush cost: {} ms, create checkpoint cost: {} ms, refresh cost: {} ms.",
          end - start, checkPointEnd - start, end - checkPointEnd);
    } catch (Throwable t) {
      throw fatalFlushError(t);
    }
  }

  private void completePendingFlush() {
    if (pendingFlush == null) {
      return;
    }
    try {
      pendingFlush.future.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw fatalFlushError(e);
    } catch (ExecutionException e) {
      throw ExitManager.findTronError(e).orElseGet(() -> fatalFlushError(e));
    }
    pendingFlush.frozen.forEach(FrozenLayers::unlink);
    pendingFlush = null;
  }

  private synchronized void drainPendingFlush() {
    try {
      completePendingFlush();
    } catch (TronError e) {
      logger.error("Pending flush failed, close without unlinking its layers.", e);
    }
  }

  private List<Snapshot> oldestLayers(Chainbase db) {
    List<Snapshot> layers = new ArrayList<>(flushCount);
    Snapshot next = db.getHead().getRoot();
    for (int i = 0; i < flushCount; ++i) {
      next = next.getNext();
      layers.add(next);
    }
    return layers;
  }

  public void createCheckpoint() {
    try {
      Map<WrappedByteArray, WrappedByteArray> batch = new HashMap<>();
      for (Chainbase db : dbs) {
        if (Snapshot.isRoot(db.getHead())) {
          return;
        }
        collectCheckpoint(batch, db.getDbName(), oldestLayers(db));
      }
      writeCheckpoint(batch);
    } catch (Exception e) {
      throw new TronDBException(e);
    }
  }

  private void collectCheckpoint(Map<WrappedByteArray, WrappedByteArray> batch, String dbName,
      List<Snapshot> layers) {
    if (Objects.equals(dbName, "trans-cache")) {
      // trans-cache is deprecated
      return;
    }
    for (Snapshot layer : layers) {
      DB<Key, Value> keyValueDB = ((SnapshotImpl) layer).getDb();
      for (Map.Entry<Key, Value> e : keyValueDB) {
        Key k = e.getKey();
        Value v = e.getValue();
        batch.put(WrappedByteArray.of(Bytes.concat(simpleEncode(dbName), k.getBytes())),
            WrappedByteArray.of(v.encode()));
      }
    }
  }

  private void writeCheckpoint(Map<WrappedByteArray, WrappedByteArray> batch) {
    TronDatabase<byte[]> checkPointStore = null;
    try {
      if (isV2Open()) {
        String dbName = String.valueOf(System.currentTimeMillis());
        checkPointStore = getCheckpointDB(dbName);
      } else {
        checkPointStore = checkTmpStore;
      }

      checkPointStore.updateByBatch(batch.entrySet().stream()
              .map(e -> Maps.immutableEntry(e.getKey().getBytes(), e.getValue().getBytes()))
              .collect(HashMap::new, (m, k) -> m.put(k.getKey(), k.getValue()), HashMap::putAll));
    } finally {
      if (isV2Open() && checkPointStore != null) {
        checkPointStore.close();
      }
    }
  }

  private TronDatabase<byte[]> getCheckpointDB(String dbName) {
    return new CheckPointV2Store(CHECKPOINT_V2_DIR+"/"+dbName);
  }

  public List<String> getCheckpointList() {
    String dbPath = Paths.get(StorageUtils.getOutputDirectoryByDbName(CHECKPOINT_V2_DIR),
        CommonParameter.getInstance().getStorage().getDbDirectory()).toString();
    File file = new File(Paths.get(dbPath, CHECKPOINT_V2_DIR).toString());
    if (file.exists() && file.isDirectory()) {
      String[] subDirs = file.list();
      if (subDirs != null) {
        return Arrays.stream(subDirs).sorted().collect(Collectors.toList());
      }
    }
    return null;
  }

  private void deleteCheckpoint() {
    if(checkTmpStore == null) {
      // only occurs in mock test. TODO fix test
      return;
    }
    try {
      Map<byte[], byte[]> hmap = new HashMap<>();
      for (Map.Entry<byte[], byte[]> e : checkTmpStore.getDbSource()) {
        hmap.put(e.getKey(), null);
      }
      if (hmap.size() != 0) {
        checkTmpStore.getDbSource().updateByBatch(hmap);
      }
    } catch (Exception e) {
      throw new TronDBException(e);
    }
  }

  private void pruneCheckpoint() {
    if (unChecked) {
      return;
    }
    List<String> cpList = getCheckpointList();
    if (cpList == null) {
      return;
    }
    if (cpList.size() < 3) {
      return;
    }
    long latestTimestamp = Long.parseLong(cpList.get(cpList.size()-1));
    for (String cp: cpList.subList(0, cpList.size()-3)) {
      long timestamp = Long.parseLong(cp);
      if (latestTimestamp - timestamp <= ONE_MINUTE_MILLS*2) {
        break;
      }
      String checkpointPath = Paths.get(StorageUtils.getOutputDirectoryByDbName(CHECKPOINT_V2_DIR),
          CommonParameter.getInstance().getStorage().getDbDirectory(), CHECKPOINT_V2_DIR).toString();
      if (!FileUtil.recursiveDelete(Paths.get(checkpointPath, cp).toString())) {
        logger.error("checkpoint prune failed, timestamp: {}", timestamp);
        return;
      }
      logger.debug("checkpoint prune success, timestamp: {}", timestamp);
    }
  }

  // ensure run this method first after process start.
  @Override
  public void check() {
    if (!isV2Open()) {
      List<String> cpList = getCheckpointList();
      if (cpList != null && cpList.size() != 0) {
        String msg = "checkpoint check failed, the checkpoint version of database not match your "
            + "config file, please set storage.checkpoint.version = 2 in your config file "
            + "and restart the node.";
        throw new TronError(msg, TronError.ErrCode.CHECKPOINT_VERSION);
      }
      checkV1();
    } else {
      checkV2();
    }
  }

  private void checkV1() {
    for (Chainbase db: dbs) {
      if (!Snapshot.isRoot(db.getHead())) {
        throw new IllegalStateException("First check.");
      }
    }
    recover(checkTmpStore);
    logger.info("checkpoint v1 recover success");
    unChecked = false;
  }

  private void checkV2() {
    logger.info("checkpoint version: {}", CommonParameter.getInstance().getStorage().getCheckpointVersion());
    logger.info("checkpoint sync: {}", CommonParameter.getInstance().getStorage().isCheckpointSync());
    List<String> cpList = getCheckpointList();
    if (cpList == null || cpList.size() == 0) {
      logger.info("checkpoint size is 0, using v1 recover");
      checkV1();
      deleteCheckpoint();
      return;
    }

    long latestTimestamp = Long.parseLong(cpList.get(cpList.size()-1));
    for (String cp: cpList) {
      long timestamp = Long.parseLong(cp);
      if (latestTimestamp - timestamp > ONE_MINUTE_MILLS*2) {
        continue;
      }
      TronDatabase<byte[]> checkPointV2Store = getCheckpointDB(cp);
      recover(checkPointV2Store);
      checkPointV2Store.close();
    }
    logger.info("checkpoint v2 recover success");
    unChecked = false;
  }

  private void recover(TronDatabase<byte[]> tronDatabase) {
    Map<String, Chainbase> dbMap = dbs.stream()
        .map(db -> Maps.immutableEntry(db.getDbName(), db))
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    advance();
    for (Map.Entry<byte[], byte[]> e: tronDatabase.getDbSource()) {
      byte[] key = e.getKey();
      byte[] value = e.getValue();
      String db = simpleDecode(key);
      if (dbMap.get(db) == null) {
        continue;
      }
      byte[] realKey = Arrays.copyOfRange(key, db.getBytes().length + 4, key.length);
      byte[] realValue = value.length == 1 ? null : Arrays.copyOfRange(value, 1, value.length);
      if (realValue != null) {
        dbMap.get(db).getHead().put(realKey, realValue);
      } else {
        byte op = value[0];
        if (Value.Operator.DELETE.getValue() == op) {
          dbMap.get(db).getHead().remove(realKey);
        } else {
          dbMap.get(db).getHead().put(realKey, new byte[0]);
        }
      }
    }

    dbs.forEach(db -> db.getHead().getRoot().merge(db.getHead()));
    retreat();
  }

  private boolean isV2Open() {
    return checkpointVersion == 2;
  }

  private byte[] simpleEncode(String s) {
    byte[] bytes = s.getBytes();
    byte[] length = Ints.toByteArray(bytes.length);
    byte[] r = new byte[4 + bytes.length];
    System.arraycopy(length, 0, r, 0, 4);
    System.arraycopy(bytes, 0, r, 4, bytes.length);
    return r;
  }

  @AllArgsConstructor
  private static class PendingFlush {

    private final Future<?> future;
    private final List<FrozenLayers> frozen;

    private boolean isDone() {
      return future.isDone();
    }
  }

  private static class FrozenLayers {

    private final Chainbase db;
    private final SnapshotRoot root;
    private final List<Snapshot> layers;
    private final Snapshot newest;

    private FrozenLayers(Chainbase db, List<Snapshot> layers) {
      this.db = db;
      this.root = (SnapshotRoot) db.getHead().getRoot();
      this.layers = layers;
      this.newest = layers.get(layers.size() - 1);
    }

    private void markFlushing() {
      db.setFlushing(newest);
    }

    private void unlink() {
      if (root.getSolidity() == newest) {
        root.resetSolidity();
      }
      if (db.getHead() == newest) {
        db.setHead(root);
      } else {
        newest.getNext().setPrevious(root);
        root.setNext(newest.getNext());
      }
      db.setFlushing(null);
    }
  }

  @Slf4j(topic = "DB")
  @Getter // only for unit test
  public static class Session implements ISession {

    private SnapshotManager snapshotManager;
    private boolean applySnapshot = true;
    private boolean disableOnExit = false;

    public Session(SnapshotManager snapshotManager) {
      this(snapshotManager, false);
    }

    public Session(SnapshotManager snapshotManager, boolean disableOnExit) {
      this.snapshotManager = snapshotManager;
      this.disableOnExit = disableOnExit;
    }

    @Override
    public void commit() {
      applySnapshot = false;
      snapshotManager.commit();
    }

    @Override
    public void revoke() {
      if (applySnapshot) {
        snapshotManager.revoke();
      }

      applySnapshot = false;
    }

    @Override
    public void merge() {
      if (applySnapshot) {
        snapshotManager.merge();
      }

      applySnapshot = false;
    }

    @Override
    public void destroy() {
      try {
        if (applySnapshot) {
          snapshotManager.revoke();
        }
      } catch (Exception e) {
        logger.error("Revoke database error.", e);
      }
      if (disableOnExit) {
        snapshotManager.disable();
      }
    }

    @Override
    public void close() {
      try {
        if (applySnapshot) {
          snapshotManager.revoke();
        }
      } catch (Exception e) {
        logger.error("Revoke database error.", e);
        throw new RevokingStoreIllegalStateException(e);
      }
      if (disableOnExit) {
        snapshotManager.disable();
      }
    }
  }

}
