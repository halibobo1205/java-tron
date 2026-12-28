package org.tron.plugins.utils.db;

import com.google.common.primitives.Bytes;
import com.google.common.primitives.Longs;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.rocksdb.RocksDBException;
import org.tron.plugins.utils.DBUtils;

@Slf4j(topic = "tool")
public final class CheckpointV2 {

  public static final String INCOMPLETE_MARKER = "INCOMPLETE";
  private static final String PROPERTIES_DB = "properties";
  private static final byte[] HEIGHT_KEY =
      "latest_block_header_number".getBytes(StandardCharsets.UTF_8);
  private static final byte[] CHECKPOINT_HEIGHT_KEY =
      Bytes.concat(DBUtils.simpleEncode(PROPERTIES_DB), HEIGHT_KEY);
  private static final String NAME_PATTERN = "[1-9][0-9]{0,17}";
  private static final long RETENTION_MILLIS = 120_000L;

  private CheckpointV2() {
  }

  public static List<String> listByHeight(String databaseDir)
      throws IOException, RocksDBException {
    String root = Paths.get(databaseDir, DBUtils.CHECKPOINT_DB_V2).toString();
    File[] dirs = new File(root).listFiles(
        file -> file.isDirectory() && file.getName().matches(NAME_PATTERN));
    if (dirs == null || dirs.length == 0) {
      return new ArrayList<>();
    }
    Arrays.sort(dirs, Comparator.comparingLong(dir -> Long.parseLong(dir.getName())));
    long latestName = Long.parseLong(dirs[dirs.length - 1].getName());
    DbTool.DbType engine = DbTool.getDbType(databaseDir, PROPERTIES_DB);
    Map<String, Long> heights = new HashMap<>();
    List<String> names = new ArrayList<>();
    for (File dir : dirs) {
      Long height = readHeight(root, dir.getName(), engine, latestName);
      if (height != null) {
        heights.put(dir.getName(), height);
        names.add(dir.getName());
      }
    }
    names.sort(Comparator.comparing(heights::get));
    if (!names.isEmpty()) {
      requireNotBehind(databaseDir, heights.get(names.get(names.size() - 1)));
    }
    return names;
  }

  private static Long readHeight(String root, String name, DbTool.DbType engine, long latestName) {
    if (Paths.get(root, name, INCOMPLETE_MARKER).toFile().exists()) {
      return null;
    }
    DBInterface db;
    try {
      db = DbTool.getDB(root, name, engine);
    } catch (IOException | RocksDBException | RuntimeException e) {
      if (latestName - Long.parseLong(name) > RETENTION_MILLIS) {
        logger.warn("Skip checkpoint {}, an older version was deleting it.", name);
        return null;
      }
      throw new IllegalStateException(String.format("Checkpoint %s cannot be opened.", name), e);
    }
    byte[] value = db.get(CHECKPOINT_HEIGHT_KEY);
    if (value != null && value.length == Long.BYTES + 1) {
      return Longs.fromByteArray(Arrays.copyOfRange(value, 1, value.length));
    }
    if (isEmpty(db)) {
      return null;
    }
    throw new IllegalStateException(String.format("Checkpoint %s has no block height.", name));
  }

  private static boolean isEmpty(DBInterface db) {
    try (DBIterator rows = db.iterator()) {
      rows.seekToFirst();
      return !rows.hasNext();
    } catch (IOException e) {
      throw new IllegalStateException(String.format("Checkpoint %s cannot be read.", db.getName()),
          e);
    }
  }

  private static void requireNotBehind(String databaseDir, long checkpointHeight)
      throws IOException, RocksDBException {
    byte[] value = DbTool.getDB(databaseDir, PROPERTIES_DB).get(HEIGHT_KEY);
    DbTool.closeDB(databaseDir, PROPERTIES_DB);
    if (value != null && checkpointHeight < Longs.fromByteArray(value)) {
      throw new IllegalStateException(String.format("The latest checkpoint is at block %d, but "
          + "the main database is already at block %d. Please restore the database from a "
          + "snapshot.", checkpointHeight, Longs.fromByteArray(value)));
    }
  }
}
