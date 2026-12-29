package org.tron.plugins;

import com.google.common.primitives.Bytes;
import com.google.common.primitives.Longs;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.rocksdb.RocksDBException;
import org.tron.plugins.utils.DBUtils;
import org.tron.plugins.utils.FileUtils;
import org.tron.plugins.utils.db.DbTool;
import org.tron.protos.Protocol;
import picocli.CommandLine;

public class DbLiteSplitSourceTest {

  private static final String BLOCK = "block";
  private static final String BLOCK_INDEX = "block-index";
  private static final String TRANS = "trans";
  private static final String PROPERTIES = "properties";
  private static final String CHECKPOINT_V2 = DBUtils.CHECKPOINT_DB_V2 + "/1";
  private static final byte[] HEAD_KEY =
      "latest_block_header_number".getBytes(StandardCharsets.UTF_8);
  private static final byte[] EMPTY_BLOCK = Protocol.Block.newBuilder()
      .setBlockHeader(Protocol.BlockHeader.getDefaultInstance()).build().toByteArray();
  private static final long HEAD = 6;

  @Rule
  public final TemporaryFolder folder = new TemporaryFolder();

  private final CommandLine cli = new CommandLine(new Toolkit());

  @Before
  public void init() {
    DbLite.setRecentBlks(3);
  }

  @After
  public void clear() {
    DbLite.reSetRecentBlks();
    DbTool.close();
  }

  @Test
  public void testSnapshotForRocksDB() throws IOException, RocksDBException {
    assertSourceClosedBeforeCopy("snapshot", DbTool.DbType.RocksDB, DBUtils.TMP);
    assertSourceClosedBeforeCopy("snapshot", DbTool.DbType.RocksDB, CHECKPOINT_V2);
  }

  @Test
  public void testHistoryForRocksDB() throws IOException, RocksDBException {
    assertSourceClosedBeforeCopy("history", DbTool.DbType.RocksDB, DBUtils.TMP);
    assertSourceClosedBeforeCopy("history", DbTool.DbType.RocksDB, CHECKPOINT_V2);
  }

  @Test
  public void testSnapshotForLevelDB() throws IOException, RocksDBException {
    assertSourceClosedBeforeCopy("snapshot", DbTool.DbType.LevelDB, DBUtils.TMP);
    assertSourceClosedBeforeCopy("snapshot", DbTool.DbType.LevelDB, CHECKPOINT_V2);
  }

  @Test
  public void testHistoryForLevelDB() throws IOException, RocksDBException {
    assertSourceClosedBeforeCopy("history", DbTool.DbType.LevelDB, DBUtils.TMP);
    assertSourceClosedBeforeCopy("history", DbTool.DbType.LevelDB, CHECKPOINT_V2);
  }

  private void assertSourceClosedBeforeCopy(String type, DbTool.DbType engine, String checkpoint)
      throws IOException, RocksDBException {
    File source = createSource(engine, checkpoint);
    File dataset = folder.newFolder();
    try (MockedStatic<FileUtils> files =
             Mockito.mockStatic(FileUtils.class, Mockito.CALLS_REAL_METHODS)) {
      files.when(() -> FileUtils.copyDatabases(Mockito.any(), Mockito.any(), Mockito.anyList()))
          .thenAnswer(invocation -> {
            openAndCloseAll(source.toPath());
            return invocation.callRealMethod();
          });
      Assert.assertEquals(0, cli.execute("db", "lite", "-o", "split", "-t", type,
          "--fn-data-path", source.getPath(), "--dataset-path", dataset.getPath()));
      files.verify(
          () -> FileUtils.copyDatabases(Mockito.any(), Mockito.any(), Mockito.anyList()));
    }
    String output = new File(dataset, type).getPath();
    Assert.assertArrayEquals(blockId(HEAD),
        DbTool.getDB(output, BLOCK_INDEX).get(Longs.toByteArray(HEAD)));
    Assert.assertArrayEquals(EMPTY_BLOCK, DbTool.getDB(output, BLOCK).get(blockId(HEAD)));
  }

  private File createSource(DbTool.DbType engine, String checkpoint)
      throws IOException, RocksDBException {
    File source = folder.newFolder();
    File checkpointDir = new File(source, checkpoint);
    Files.createDirectories(checkpointDir.getParentFile().toPath());
    DbTool.getDB(checkpointDir.getParent(), checkpointDir.getName(), engine);
    for (long number = 0; number <= HEAD; number++) {
      DbTool.getDB(source.getPath(), BLOCK_INDEX, engine)
          .put(Longs.toByteArray(number), blockId(number));
      DbTool.getDB(source.getPath(), BLOCK, engine).put(blockId(number), EMPTY_BLOCK);
    }
    DbTool.getDB(source.getPath(), TRANS, engine);
    DbTool.getDB(source.getPath(), PROPERTIES, engine).put(HEAD_KEY, Longs.toByteArray(HEAD));
    DbTool.close();
    return source;
  }

  private static void openAndCloseAll(Path source) throws IOException {
    List<Path> databases;
    try (Stream<Path> paths = Files.walk(source)) {
      databases = paths.filter(path -> path.endsWith("CURRENT")).map(Path::getParent)
          .collect(Collectors.toList());
    }
    Assert.assertEquals(5, databases.size());
    for (Path database : databases) {
      try {
        DbTool.getDB(database.getParent(), database.getFileName().toString()).close();
      } catch (IOException | RocksDBException e) {
        throw new AssertionError("source database is still open: " + database, e);
      }
    }
  }

  private static byte[] blockId(long number) {
    return Bytes.concat(Longs.toByteArray(number), new byte[24]);
  }
}
