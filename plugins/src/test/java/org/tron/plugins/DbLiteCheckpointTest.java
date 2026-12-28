package org.tron.plugins;

import com.google.common.primitives.Bytes;
import com.google.common.primitives.Longs;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.rocksdb.RocksDBException;
import org.tron.common.arch.Arch;
import org.tron.plugins.utils.DBUtils;
import org.tron.plugins.utils.db.CheckpointV2;
import org.tron.plugins.utils.db.DBInterface;
import org.tron.plugins.utils.db.DbTool;
import picocli.CommandLine;

public class DbLiteCheckpointTest {

  private static final long NOW = 1_700_000_000_000L;
  private static final long MINUTE = 60_000L;
  private static final String PROPERTIES = "properties";
  private static final byte[] HEIGHT_KEY =
      "latest_block_header_number".getBytes(StandardCharsets.UTF_8);

  @Rule
  public final TemporaryFolder folder = new TemporaryFolder();

  private final DbTool.DbType engine =
      Arch.isArm64() ? DbTool.DbType.RocksDB : DbTool.DbType.LevelDB;
  private File database;
  private File checkpoints;

  @Before
  public void init() throws IOException, RocksDBException {
    database = folder.newFolder("database");
    checkpoints = new File(database, DBUtils.CHECKPOINT_DB_V2);
    DbTool.getDB(database.getPath(), PROPERTIES, engine).put(HEIGHT_KEY, Longs.toByteArray(7));
    DbTool.close();
  }

  @After
  public void clear() {
    DbTool.close();
  }

  @Test
  public void testOrderedByHeight() throws IOException, RocksDBException {
    Assert.assertEquals(Collections.emptyList(), list());
    writeCheckpoint(NOW + 2, 7L);
    writeCheckpoint(NOW + 1, 8L);
    writeCheckpoint(NOW, 9L);
    Assert.assertEquals(Arrays.asList(name(NOW + 2), name(NOW + 1), name(NOW)), list());
  }

  @Test
  public void testSkipsLeftovers() throws IOException, RocksDBException {
    damage(writeCheckpoint(NOW, 5L));
    Assert.assertTrue(
        new File(writeCheckpoint(NOW + 1, 6L), CheckpointV2.INCOMPLETE_MARKER).createNewFile());
    Assert.assertTrue(new File(checkpoints, name(NOW + 2)).mkdir());
    Assert.assertTrue(new File(checkpoints, "backup").mkdir());
    Assert.assertTrue(new File(checkpoints, name(NOW + 3)).createNewFile());
    File broken = writeCheckpoint(NOW + 2 * MINUTE, 7L);
    Assert.assertTrue(new File(broken, CheckpointV2.INCOMPLETE_MARKER).createNewFile());
    damage(broken);
    writeCheckpoint(NOW + 3 * MINUTE, 8L);
    Assert.assertEquals(Collections.singletonList(name(NOW + 3 * MINUTE)), list());
  }

  @Test
  public void testUnopenableCheckpoint() throws IOException, RocksDBException {
    damage(writeCheckpoint(NOW, 8L));
    writeCheckpoint(NOW + 2 * MINUTE, 9L);
    assertFails(name(NOW) + " cannot be opened");
  }

  @Test
  public void testCheckpointWithoutHeight() throws IOException, RocksDBException {
    writeCheckpoint(NOW, null);
    assertFails(name(NOW) + " has no block height");
  }

  @Test
  public void testCheckpointsBehindMainDb() throws IOException, RocksDBException {
    writeCheckpoint(NOW, 5L);
    writeCheckpoint(NOW + 1, 6L);
    assertFails("at block 6", "at block 7");
    DbTool.close();
    File dataset = folder.newFolder("dataset");
    StringWriter err = new StringWriter();
    CommandLine cli = new CommandLine(new Toolkit());
    cli.setErr(new PrintWriter(err));
    Assert.assertEquals(1, cli.execute("db", "lite", "-o", "split", "-t", "snapshot",
        "--fn-data-path", database.getPath(), "--dataset-path", dataset.getPath()));
    Assert.assertTrue(err.toString(),
        err.toString().contains("main database is already at block 7"));
    Assert.assertEquals(0, dataset.list().length);
  }

  private List<String> list() throws IOException, RocksDBException {
    return CheckpointV2.listByHeight(database.getPath());
  }

  private void assertFails(String... expected) {
    String message = Assert.assertThrows(IllegalStateException.class, this::list).getMessage();
    for (String text : expected) {
      Assert.assertTrue(message, message.contains(text));
    }
  }

  private File writeCheckpoint(long name, Long height) throws IOException, RocksDBException {
    Assert.assertTrue(checkpoints.isDirectory() || checkpoints.mkdir());
    DBInterface db = DbTool.getDB(checkpoints.getPath(), name(name), engine);
    db.put(Bytes.concat(DBUtils.simpleEncode("account"), new byte[] {1}), new byte[] {3, 1});
    if (height != null) {
      db.put(Bytes.concat(DBUtils.simpleEncode(PROPERTIES), HEIGHT_KEY),
          Bytes.concat(new byte[] {3}, Longs.toByteArray(height)));
    }
    DbTool.close();
    return new File(checkpoints, name(name));
  }

  private static void damage(File dir) throws IOException {
    File[] manifests = dir.listFiles((parent, file) -> file.startsWith("MANIFEST-"));
    Assert.assertEquals(1, manifests.length);
    Files.delete(manifests[0].toPath());
  }

  private static String name(long name) {
    return String.valueOf(name);
  }
}
