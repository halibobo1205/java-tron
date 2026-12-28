package org.tron.core.db2.core;

import com.google.common.primitives.Bytes;
import com.google.common.primitives.Longs;
import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.tron.common.math.StrictMathWrapper;
import org.tron.common.parameter.CommonParameter;
import org.tron.common.utils.FileUtil;
import org.tron.common.utils.StorageUtils;
import org.tron.core.db.TronDatabase;
import org.tron.core.db.common.iterator.DBIterator;
import org.tron.core.exception.TronError;
import org.tron.core.store.CheckPointV2Store;

@Slf4j(topic = "DB")
class CheckpointManager {

  static final String INCOMPLETE_MARKER = "INCOMPLETE";
  static final byte[] HEIGHT_KEY =
      "latest_block_header_number".getBytes(StandardCharsets.UTF_8);
  private static final byte[] CHECKPOINT_HEIGHT_KEY =
      Bytes.concat(SnapshotManager.simpleEncode("properties"), HEIGHT_KEY);
  private static final String CHECKPOINT_V2_DIR = "checkpoint";
  private static final String NAME_PATTERN = "[1-9][0-9]{0,17}";
  private static final int RETAINED_COUNT = 3;
  private static final long RETENTION_MILLIS = TimeUnit.MINUTES.toMillis(2);

  private final BlockingDeque<Checkpoint> checkpoints = new LinkedBlockingDeque<>();
  private final List<String> leftovers = new ArrayList<>();
  private volatile long latestName;

  @Setter
  private LongSupplier wallClock = System::currentTimeMillis;
  @Setter
  private LongSupplier monotonicClock = System::nanoTime;

  List<String> list() {
    File[] files = root().toFile().listFiles();
    if (files == null) {
      return Collections.emptyList();
    }
    List<String> names = new ArrayList<>();
    for (File file : files) {
      if (file.isDirectory() && file.getName().matches(NAME_PATTERN)) {
        names.add(file.getName());
      } else {
        logger.warn("Ignore {}, it is not a checkpoint.", file);
      }
    }
    names.sort(Comparator.comparingLong(Long::parseLong));
    return names;
  }

  TronDatabase<byte[]> open(String name) {
    return new CheckPointV2Store(CHECKPOINT_V2_DIR + "/" + name);
  }

  List<String> load(long mainHeight) {
    List<String> names = list();
    if (names.isEmpty()) {
      return names;
    }
    latestName = Long.parseLong(names.get(names.size() - 1));
    Map<String, Long> heights = new ConcurrentHashMap<>();
    names.parallelStream().forEach(name -> {
      Long height = readHeight(name);
      if (height != null) {
        heights.put(name, height);
      }
    });
    leftovers.clear();
    names.stream().filter(name -> !heights.containsKey(name)).forEach(leftovers::add);
    names.removeAll(leftovers);
    names.sort(Comparator.comparing(heights::get));
    if (!names.isEmpty() && heights.get(names.get(names.size() - 1)) < mainHeight) {
      throw recoverError(String.format("The latest checkpoint in %s is at block %d, but the main "
          + "database is already at block %d. Please restore the database from a snapshot.",
          root(), heights.get(names.get(names.size() - 1)), mainHeight), null);
    }
    return names;
  }

  private Long readHeight(String name) {
    if (Files.exists(marker(name))) {
      return null;
    }
    TronDatabase<byte[]> store;
    try {
      store = open(name);
    } catch (TronError | RuntimeException e) {
      if (latestName - Long.parseLong(name) > RETENTION_MILLIS) {
        logger.warn("Skip checkpoint {}, an older version was deleting it. "
            + "Any error logged when opening it can be ignored.", name);
        return null;
      }
      throw recoverError(String.format("Checkpoint %s cannot be opened.", resolve(name)), e);
    }
    try {
      byte[] value = store.getDbSource().getData(CHECKPOINT_HEIGHT_KEY);
      if (value != null && value.length == Long.BYTES + 1) {
        return Longs.fromByteArray(Arrays.copyOfRange(value, 1, value.length));
      }
      if (isEmpty(store)) {
        return null;
      }
      throw recoverError(String.format("Checkpoint %s has no block height.", resolve(name)), null);
    } finally {
      store.close();
    }
  }

  private static boolean isEmpty(TronDatabase<byte[]> store) {
    try (DBIterator rows = (DBIterator) store.getDbSource().iterator()) {
      return !rows.hasNext();
    } catch (IOException e) {
      throw recoverError(String.format("Checkpoint %s cannot be read.", store.getDbName()), e);
    }
  }

  void start(List<String> names) {
    checkpoints.clear();
    names.forEach(this::register);
    leftovers.forEach(this::delete);
  }

  void create(Map<byte[], byte[]> rows) throws IOException {
    latestName = StrictMathWrapper.max(latestName + 1, wallClock.getAsLong());
    String name = String.valueOf(latestName);
    Files.createDirectories(resolve(name));
    Files.write(marker(name), new byte[0]);
    TronDatabase<byte[]> store = open(name);
    try {
      store.updateByBatch(rows);
    } finally {
      store.close();
    }
    Files.delete(marker(name));
    sync(name);
    register(name);
  }

  void prune() {
    while (checkpoints.size() > RETAINED_COUNT) {
      Checkpoint oldest = checkpoints.getFirst();
      long age = TimeUnit.NANOSECONDS.toMillis(monotonicClock.getAsLong() - oldest.createdAt);
      if (age <= RETENTION_MILLIS || !delete(oldest.name)) {
        return;
      }
      checkpoints.removeFirst();
    }
  }

  private void register(String name) {
    checkpoints.addLast(new Checkpoint(name, monotonicClock.getAsLong()));
  }

  private boolean delete(String name) {
    File dir = resolve(name).toFile();
    if (!dir.exists()) {
      return true;
    }
    try {
      Files.write(marker(name), new byte[0]);
      sync(name);
    } catch (IOException e) {
      logger.error("checkpoint prune failed, cannot mark {}", name, e);
      return false;
    }
    File[] files = dir.listFiles((parent, file) -> !INCOMPLETE_MARKER.equals(file));
    boolean deleted = files != null
        && Arrays.stream(files).allMatch(file -> FileUtil.recursiveDelete(file.getPath()))
        && FileUtil.recursiveDelete(dir.getPath());
    if (deleted) {
      logger.debug("checkpoint prune success, name: {}", name);
    } else {
      logger.error("checkpoint prune failed, name: {}", name);
    }
    return deleted;
  }

  private static void sync(String name) throws IOException {
    if (CommonParameter.getInstance().getStorage().isCheckpointSync()) {
      try (FileChannel channel = FileChannel.open(resolve(name), StandardOpenOption.READ)) {
        channel.force(true);
      }
    }
  }

  private static Path root() {
    return Paths.get(StorageUtils.getOutputDirectory(),
        CommonParameter.getInstance().getStorage().getDbDirectory(), CHECKPOINT_V2_DIR);
  }

  static Path resolve(String name) {
    return root().resolve(name);
  }

  private static Path marker(String name) {
    return resolve(name).resolve(INCOMPLETE_MARKER);
  }

  private static TronError recoverError(String message, Throwable cause) {
    return new TronError(message, cause, TronError.ErrCode.CHECKPOINT_RECOVER);
  }

  @RequiredArgsConstructor
  private static class Checkpoint {
    private final String name;
    private final long createdAt;
  }
}
