package org.tron.core.db2.core;

import com.google.common.primitives.Bytes;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.tron.common.TestConstants;
import org.tron.common.utils.ByteArray;
import org.tron.common.utils.FileUtil;
import org.tron.common.utils.ReflectUtils;
import org.tron.core.capsule.BytesCapsule;
import org.tron.core.config.args.Args;
import org.tron.core.db.TronDatabase;
import org.tron.core.db.TronStoreWithRevoking;
import org.tron.core.db2.ISession;
import org.tron.core.db2.common.Value;
import org.tron.core.exception.TronError;
import org.tron.core.store.CheckTmpStore;

public class CheckpointManagerTest {

  private static final long NOW = 1_700_000_000_000L;
  private static final long SECOND = TimeUnit.SECONDS.toMillis(1);
  private static final long MINUTE = TimeUnit.MINUTES.toMillis(1);
  private static final long HOUR = TimeUnit.HOURS.toMillis(1);
  private static final byte[] LAST = ByteArray.fromString("last");

  @Rule
  public final TemporaryFolder temporaryFolder = new TemporaryFolder();

  private SnapshotManager manager;
  private TestStore properties;
  private TestStore contract;
  private CheckTmpStore tmp;
  private long wall = NOW;
  private long elapsed;

  @BeforeClass
  public static void setParam() {
    Args.setParam(new String[0], TestConstants.TEST_CONF);
  }

  @AfterClass
  public static void clearParam() {
    Args.clearParam();
  }

  @Before
  public void setUp() throws IOException {
    Args.getInstance().outputDirectory = temporaryFolder.newFolder().toString();
    open();
    manager.check();
  }

  @After
  public void tearDown() {
    close();
  }

  @Test
  public void testClockMovesBack() {
    applyBlocks(1, 3);
    wall -= 8 * HOUR;
    applyBlocks(4, 5);
    manager.getCheckpointManager().prune();
    Assert.assertEquals(names(NOW, NOW + SECOND, NOW + 2 * SECOND, NOW + 2 * SECOND + 1,
        NOW + 2 * SECOND + 2), manager.getCheckpointList());
    restart();
    assertHead(5);
    applyBlocks(6, 6);
    Assert.assertEquals(String.valueOf(NOW + 2 * SECOND + 3), latestName());
  }

  @Test
  public void testClockMovesForwardAndBack() {
    applyBlocks(1, 3);
    wall += 8 * HOUR;
    applyBlocks(4, 5);
    manager.getCheckpointManager().prune();
    Assert.assertEquals(5, manager.getCheckpointList().size());
    wall -= 8 * HOUR;
    applyBlocks(6, 8);
    manager.getCheckpointManager().prune();
    Assert.assertEquals(8, manager.getCheckpointList().size());
    restart();
    assertHead(8);
  }

  @Test
  public void testKeepsThreeAndTwoMinutes() {
    applyBlocks(1, 5);
    pass(2 * MINUTE - 5 * SECOND);
    manager.getCheckpointManager().prune();
    Assert.assertEquals(5, manager.getCheckpointList().size());
    pass(SECOND);
    manager.getCheckpointManager().prune();
    Assert.assertEquals(4, manager.getCheckpointList().size());
    pass(HOUR);
    manager.getCheckpointManager().prune();
    Assert.assertEquals(names(NOW + 2 * SECOND, NOW + 3 * SECOND, NOW + 4 * SECOND),
        manager.getCheckpointList());
    restart();
    assertHead(5);
  }

  @Test
  public void testExistingCheckpointsAreTimedFromStartup() {
    applyBlocks(1, 5);
    pass(HOUR);
    restart();
    manager.getCheckpointManager().prune();
    Assert.assertEquals(5, manager.getCheckpointList().size());
    pass(2 * MINUTE + 1);
    manager.getCheckpointManager().prune();
    Assert.assertEquals(3, manager.getCheckpointList().size());
  }

  @Test
  public void testReplaysByHeight() {
    setMainDb(7);
    writeCheckpoint(NOW + 2, 8, 8);
    writeCheckpoint(NOW + 1, 9, 9);
    writeCheckpoint(NOW, 10, 10);
    restart();
    assertHead(10);
  }

  @Test
  public void testLargerNameWinsAtSameHeight() {
    setMainDb(9);
    writeCheckpoint(NOW + 1, 10, 2);
    writeCheckpoint(NOW, 10, 1);
    restart();
    Assert.assertEquals(2, last());
  }

  @Test
  public void testCheckpointsBehindMainDb() {
    setMainDb(9);
    writeCheckpoint(NOW, 7, 7);
    writeCheckpoint(NOW + 1, 8, 8);
    String message = restartFails().getMessage();
    Assert.assertTrue(message, message.contains("block 8") && message.contains("block 9"));
    Assert.assertEquals(9, last());
  }

  @Test
  public void testInterruptedPrune() throws IOException {
    setMainDb(9);
    writeCheckpoint(NOW + 100, 10, 10);
    int states = path(NOW + 100).toFile().list().length + 1;
    for (int deleted = 0; deleted < states; deleted++) {
      Path dir = writeCheckpoint(NOW + deleted, 5, 5);
      Files.createFile(dir.resolve(CheckpointManager.INCOMPLETE_MARKER));
      File[] files = dir.toFile().listFiles();
      Arrays.sort(files);
      Arrays.stream(files).limit(deleted)
          .forEach(file -> Assert.assertTrue(FileUtil.recursiveDelete(file.getPath())));
    }
    Path broken = writeCheckpoint(NOW + 50, 5, 5);
    Files.createFile(broken.resolve(CheckpointManager.INCOMPLETE_MARKER));
    damage(broken);
    restart();
    assertHead(10);
    Assert.assertEquals(names(NOW + 100), manager.getCheckpointList());
  }

  @Test
  public void testInterruptedCreate() throws IOException {
    setMainDb(9);
    writeCheckpoint(NOW, 9, 9);
    Files.createFile(writeCheckpoint(NOW + 1, 10, 10).resolve(
        CheckpointManager.INCOMPLETE_MARKER));
    Files.createDirectory(path(NOW + 2));
    restart();
    assertHead(9);
    Assert.assertEquals(names(NOW), manager.getCheckpointList());
    applyBlocks(10, 10);
    Assert.assertEquals(String.valueOf(NOW + 3), latestName());
  }

  @Test
  public void testLeftoverOfOlderVersion() throws IOException {
    setMainDb(9);
    damage(writeCheckpoint(NOW, 6, 6));
    writeCheckpoint(NOW + 2 * MINUTE + 1, 9, 9);
    writeCheckpoint(NOW + 2 * MINUTE + 2, 10, 10);
    restart();
    assertHead(10);
    Assert.assertEquals(2, manager.getCheckpointList().size());
  }

  @Test
  public void testUnopenableCheckpoint() throws IOException {
    setMainDb(9);
    Path dir = writeCheckpoint(NOW, 9, 9);
    damage(dir);
    writeCheckpoint(NOW + 2 * MINUTE, 10, 10);
    TronError error = restartFails();
    Assert.assertTrue(error.getMessage(), error.getMessage().contains(dir.toString()));
    Assert.assertEquals(9, last());
  }

  @Test
  public void testCheckpointWithoutHeight() {
    setMainDb(9);
    Map<byte[], byte[]> rows = new HashMap<>();
    rows.put(key("contract", LAST), stored(10));
    Path dir = writeRows(NOW, rows);
    TronError error = restartFails();
    Assert.assertTrue(error.getMessage(), error.getMessage().contains(dir.toString()));
    Assert.assertEquals(9, last());
  }

  @Test
  public void testIgnoresOtherEntries() throws IOException {
    applyBlocks(1, 2);
    Files.createFile(path(NOW).resolveSibling(String.valueOf(NOW + HOUR)));
    Files.createDirectory(path(NOW).resolveSibling("backup"));
    Files.createDirectory(path(NOW).resolveSibling("0" + NOW));
    restart();
    applyBlocks(3, 6);
    pass(3 * MINUTE);
    manager.getCheckpointManager().prune();
    Assert.assertEquals(3, manager.getCheckpointList().size());
    Assert.assertEquals(6, path(NOW).getParent().toFile().list().length);
    restart();
    assertHead(6);
  }

  private void open() {
    properties = new TestStore("properties");
    contract = new TestStore("contract");
    tmp = new CheckTmpStore(null);
    manager = new SnapshotManager("");
    ReflectUtils.setFieldValue(manager, "checkpointVersion", 2);
    manager.setCheckTmpStore(tmp);
    manager.add(properties.getRevokingDB());
    manager.add(contract.getRevokingDB());
    manager.setMaxSize(0);
    manager.enable();
    manager.getCheckpointManager().setWallClock(() -> wall);
    manager.getCheckpointManager().setMonotonicClock(
        () -> TimeUnit.MILLISECONDS.toNanos(elapsed));
  }

  private void close() {
    manager.shutdown();
    properties.close();
    contract.close();
    tmp.close();
  }

  private void restart() {
    close();
    open();
    manager.check();
  }

  private TronError restartFails() {
    close();
    open();
    TronError error = Assert.assertThrows(TronError.class, manager::check);
    Assert.assertEquals(TronError.ErrCode.CHECKPOINT_RECOVER, error.getErrCode());
    return error;
  }

  private void pass(long millis) {
    wall += millis;
    elapsed += millis;
  }

  private void applyBlocks(long first, long last) {
    for (long number = first; number <= last; number++) {
      try (ISession session = manager.buildSession()) {
        contract.put(LAST, capsule(number));
        properties.put(CheckpointManager.HEIGHT_KEY, capsule(number));
        session.commit();
      }
      manager.buildSession().close();
      pass(SECOND);
    }
  }

  private void setMainDb(long head) {
    contract.put(LAST, capsule(head));
    properties.put(CheckpointManager.HEIGHT_KEY, capsule(head));
  }

  private void assertHead(long head) {
    Assert.assertEquals(head,
        ByteArray.toLong(properties.getUnchecked(CheckpointManager.HEIGHT_KEY).getData()));
    Assert.assertEquals(head, last());
  }

  private long last() {
    return ByteArray.toLong(contract.getUnchecked(LAST).getData());
  }

  private String latestName() {
    List<String> names = manager.getCheckpointList();
    return names.get(names.size() - 1);
  }

  private static List<String> names(long... names) {
    return Arrays.stream(names).mapToObj(String::valueOf).collect(Collectors.toList());
  }

  private static Path path(long name) {
    return CheckpointManager.resolve(String.valueOf(name));
  }

  private Path writeCheckpoint(long name, long height, long last) {
    Map<byte[], byte[]> rows = new HashMap<>();
    rows.put(key("contract", LAST), stored(last));
    rows.put(key("properties", CheckpointManager.HEIGHT_KEY), stored(height));
    return writeRows(name, rows);
  }

  private Path writeRows(long name, Map<byte[], byte[]> rows) {
    TronDatabase<byte[]> store = manager.getCheckpointManager().open(String.valueOf(name));
    store.updateByBatch(rows);
    store.close();
    return path(name);
  }

  private static void damage(Path dir) throws IOException {
    File[] manifests = dir.toFile().listFiles((parent, file) -> file.startsWith("MANIFEST-"));
    Assert.assertEquals(1, manifests.length);
    Files.delete(manifests[0].toPath());
  }

  private static byte[] key(String db, byte[] key) {
    return Bytes.concat(SnapshotManager.simpleEncode(db), key);
  }

  private static byte[] stored(long value) {
    return Value.of(Value.Operator.PUT, ByteArray.fromLong(value)).encode();
  }

  private static BytesCapsule capsule(long value) {
    return new BytesCapsule(ByteArray.fromLong(value));
  }

  private static class TestStore extends TronStoreWithRevoking<BytesCapsule> {

    private TestStore(String dbName) {
      super(dbName);
    }
  }
}
