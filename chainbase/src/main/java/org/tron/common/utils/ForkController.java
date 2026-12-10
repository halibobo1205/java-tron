package org.tron.common.utils;

import static org.tron.common.math.Maths.ceil;
import static org.tron.common.utils.StringUtil.encode58Check;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.collect.Maps;
import com.google.common.collect.Streams;
import com.google.protobuf.ByteString;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.tron.common.parameter.CommonParameter;
import org.tron.core.ChainBaseManager;
import org.tron.core.capsule.BlockCapsule;
import org.tron.core.capsule.BlockCapsule.BlockId;
import org.tron.core.capsule.WitnessCapsule;
import org.tron.core.config.Parameter.ForkBlockVersionConsts;
import org.tron.core.config.Parameter.ForkBlockVersionEnum;
import org.tron.core.exception.BadItemException;
import org.tron.core.exception.ItemNotFoundException;
import org.tron.core.store.DynamicPropertiesStore;
import org.tron.core.store.WitnessScheduleStore;

@Slf4j(topic = "utils")
public class ForkController {

  /**
   * The fork version from which activation follows the new rules; lower versions keep the
   * per-slot statistics. This version passes while enough active witnesses have recently
   * produced a block of at least this version (not latched, only gates proposal creation);
   * each higher version is latched in latestVersion when that count first reaches its rate.
   */
  public static final int HARD_FORK_RULE_CHANGE_VERSION =
      ForkBlockVersionEnum.VERSION_4_8_3.getValue();
  // A witness counts only if its latest block is within this many rounds of the active list.
  // Assumes maintenance intervals much longer than a round (mainnet 6 h), so an online witness
  // never waits more than about two rounds for its slot.
  // Frozen for VERSION_4_8_3; a later version needing another window must pick it by version.
  public static final int SUPPORT_WINDOW_ROUNDS = 3;
  private static final List<ForkBlockVersionEnum> WITNESS_SUPPORT_VERSIONS =
      Arrays.stream(ForkBlockVersionEnum.values())
          .filter(v -> v.getValue() >= HARD_FORK_RULE_CHANGE_VERSION)
          .sorted(Comparator.comparingInt(ForkBlockVersionEnum::getValue).reversed())
          .collect(Collectors.toList());
  private static final List<ForkBlockVersionEnum> SLOT_STATS_VERSIONS =
      Arrays.stream(ForkBlockVersionEnum.values())
          .filter(v -> v.getValue() < HARD_FORK_RULE_CHANGE_VERSION)
          .collect(Collectors.toList());

  // A block ID hashes the header that holds the version, so an entry never goes stale.
  private static final Cache<BlockId, Integer> BLOCK_VERSIONS =
      CacheBuilder.newBuilder().maximumSize(1_024).build();

  private static final byte VERSION_DOWNGRADE = (byte) 0;
  private static final byte VERSION_UPGRADE = (byte) 1;
  private static final byte[] check;

  static {
    check = new byte[1024];
    Arrays.fill(check, VERSION_UPGRADE);
  }

  @Getter
  private volatile ChainBaseManager manager;

  // touched only by update()
  private final Map<Integer, Integer> loggedSupport = new HashMap<>();

  public void init(ChainBaseManager manager) {
    this.manager = manager;
    DynamicPropertiesStore store = manager.getDynamicPropertiesStore();
    int latestVersion = store.getLatestVersion();
    if (latestVersion == 0) {
      for (ForkBlockVersionEnum version : SLOT_STATS_VERSIONS) {
        int v = version.getValue();
        if (pass(v) && latestVersion < v) {
          latestVersion = v;
        }
      }
      store.saveLatestVersion(latestVersion);
    }
  }

  public boolean pass(ForkBlockVersionEnum forkBlockVersionEnum) {
    return pass(forkBlockVersionEnum.getValue());
  }

  /**
   * Whether fork {@code version} has passed on the current chain.
   * <ul>
   *   <li>Below {@link #HARD_FORK_RULE_CHANGE_VERSION}: per-slot stats, latched once passed.</li>
   *   <li>{@link #HARD_FORK_RULE_CHANGE_VERSION}: the current support among the active
   *   witnesses' latest blocks, which turns false again when the support drops. Many nodes still
   *   ran a release that did not count it when its blocks appeared, so the latest version does
   *   not reach it at the same height everywhere; gate only proposal creation on it.</li>
   *   <li>Above: the latest version recorded when the support first reached the rate, latched.
   *   Every node that runs a release knowing the version before it passes records it at the same
   *   block. A node upgraded later replays the blocks above its persisted head and records it at
   *   the first support count there that passes; if none does before a block depending on it,
   *   the node stops at that block and needs a resync or a snapshot from an upgraded node.</li>
   * </ul>
   */
  public boolean pass(int version) {
    if (manager == null) {
      throw new IllegalStateException("not inited");
    }
    if (version > HARD_FORK_RULE_CHANGE_VERSION) {
      return manager.getDynamicPropertiesStore().getLatestVersion() >= version;
    }
    if (version == HARD_FORK_RULE_CHANGE_VERSION) {
      return passByWitnessSupport(version);
    }
    return passBySlotStats(version);
  }

  private synchronized boolean passBySlotStats(int version) {
    if (version > ForkBlockVersionEnum.VERSION_4_0.getValue()) {
      return passNew(version);
    } else {
      return passOld(version);
    }
  }

  private boolean passOld(int version) {
    if (version == ForkBlockVersionConsts.ENERGY_LIMIT) {
      return checkForEnergyLimit();
    }

    byte[] stats = manager.getDynamicPropertiesStore().statsByVersion(version);
    return check(stats);
  }

  private boolean passNew(int version) {
    ForkBlockVersionEnum versionEnum = ForkBlockVersionEnum.getForkBlockVersionEnum(version);
    if (versionEnum == null) {
      logger.warn("Not exist block version: {}.", version);
      return false;
    }
    if (!reachedHardForkTime(versionEnum)) {
      return false;
    }
    byte[] stats = manager.getDynamicPropertiesStore().statsByVersion(version);
    if (stats == null || stats.length == 0) {
      return false;
    }
    int count = 0;
    for (int i = 0; i < stats.length; i++) {
      if (check[i] == stats[i]) {
        ++count;
      }
    }
    return count >= ceil((double) versionEnum.getHardForkRate() * stats.length / 100,
        manager.getDynamicPropertiesStore().disableJavaLangMath());
  }

  private boolean reachedHardForkTime(ForkBlockVersionEnum versionEnum) {
    DynamicPropertiesStore store = manager.getDynamicPropertiesStore();
    long latestBlockTime = store.getLatestBlockHeaderTimestamp();
    long maintenanceTimeInterval = store.getMaintenanceTimeInterval();
    long hardForkTime = ((versionEnum.getHardForkTime() - 1) / maintenanceTimeInterval + 1)
        * maintenanceTimeInterval;
    return latestBlockTime >= hardForkTime;
  }

  private boolean passByWitnessSupport(int version) {
    ForkBlockVersionEnum versionEnum = ForkBlockVersionEnum.getForkBlockVersionEnum(version);
    if (versionEnum == null) {
      logger.warn("Not exist block version: {}.", version);
      return false;
    }
    if (!reachedHardForkTime(versionEnum)) {
      return false;
    }
    WitnessScheduleStore scheduleStore = manager.getWitnessScheduleStore();
    if (!scheduleStore.hasActiveWitnesses()) {
      return false;
    }
    List<ByteString> witnesses = scheduleStore.getActiveWitnesses();
    int count = countSupport(version, witnesses, null, false);
    return reachesRate(versionEnum, count, witnesses.size());
  }

  private static boolean reachesRate(ForkBlockVersionEnum versionEnum, int count, int size) {
    return size > 0 && (long) count * 100 >= (long) versionEnum.getHardForkRate() * size;
  }

  private int countSupport(int version, List<ByteString> witnesses, List<String> notSupporting,
      boolean blockThread) {
    long head = manager.getDynamicPropertiesStore().getLatestBlockHeaderNumber();
    long window = (long) SUPPORT_WINDOW_ROUNDS * witnesses.size();
    int count = 0;
    for (ByteString address : witnesses) {
      if (latestBlockSupports(address.toByteArray(), version, head, window, blockThread)) {
        ++count;
      } else if (notSupporting != null) {
        notSupporting.add(ByteArray.toHexString(address.toByteArray()));
      }
    }
    return count;
  }

  private boolean latestBlockSupports(byte[] address, int version, long head, long window,
      boolean blockThread) {
    WitnessCapsule witness = manager.getWitnessStore().get(address);
    if (witness == null) {
      return false;
    }
    long blockNum = witness.getLatestBlockNum();
    if (blockNum <= 0 || blockNum > head || head - blockNum > window) {
      return false;
    }
    Integer blockVersion = storedBlockVersion(blockNum, head, blockThread);
    return blockVersion != null && blockVersion >= version;
  }

  private Integer storedBlockVersion(long blockNum, long head, boolean blockThread) {
    try {
      BlockId blockId = manager.getBlockIdByNum(blockNum);
      Integer version = BLOCK_VERSIONS.getIfPresent(blockId);
      if (version == null) {
        version = manager.getBlockById(blockId)
            .getInstance().getBlockHeader().getRawData().getVersion();
        BLOCK_VERSIONS.put(blockId, version);
      }
      return version;
    } catch (ItemNotFoundException | BadItemException e) {
      if (blockThread && blockNum <= head) {
        logger.error("Hard fork support cannot read block {}, head: {}: {}.",
            blockNum, head, e.getMessage());
      }
      return null;
    }
  }


  // when block.version = 5,
  // it make block use new energy to handle transaction when block number >= 4727890L.
  // version !=5, skip this.
  private boolean checkForEnergyLimit() {
    long blockNum = manager.getDynamicPropertiesStore().getLatestBlockHeaderNumber();
    return blockNum >= CommonParameter.getInstance().getBlockNumForEnergyLimit();
  }

  private boolean check(byte[] stats) {
    if (stats == null || stats.length == 0) {
      return false;
    }

    for (int i = 0; i < stats.length; i++) {
      if (check[i] != stats[i]) {
        return false;
      }
    }

    return true;
  }

  private void downgrade(int version, int slot) {
    for (ForkBlockVersionEnum versionEnum : SLOT_STATS_VERSIONS) {
      int versionValue = versionEnum.getValue();
      if (versionValue > version && !pass(versionValue)) {
        byte[] stats = manager.getDynamicPropertiesStore().statsByVersion(versionValue);
        if (Objects.nonNull(stats)) {
          stats[slot] = VERSION_DOWNGRADE;
          manager.getDynamicPropertiesStore().statsByVersion(versionValue, stats);
        }
      }
    }
  }

  private void upgrade(int version, int slotSize) {
    for (ForkBlockVersionEnum versionEnum : SLOT_STATS_VERSIONS) {
      int versionValue = versionEnum.getValue();
      if (versionValue < version && !pass(versionValue)) {
        byte[] stats = manager.getDynamicPropertiesStore().statsByVersion(versionValue);
        if (stats == null || stats.length == 0) {
          stats = new byte[slotSize];
        }
        Arrays.fill(stats, VERSION_UPGRADE);
        manager.getDynamicPropertiesStore().statsByVersion(versionValue, stats);
      }
    }
  }

  public synchronized void update(BlockCapsule blockCapsule) {
    int version = blockCapsule.getInstance().getBlockHeader().getRawData().getVersion();
    BLOCK_VERSIONS.put(blockCapsule.getBlockId(), version);
    if (version >= HARD_FORK_RULE_CHANGE_VERSION) {
      recordLatestVersionBySupport();
      return;
    }

    List<ByteString> witnesses = manager.getWitnessScheduleStore().getActiveWitnesses();
    ByteString witness = blockCapsule.getWitnessAddress();
    int slot = witnesses.indexOf(witness);
    if (slot < 0) {
      return;
    }

    if (version < ForkBlockVersionConsts.ENERGY_LIMIT) {
      return;
    }

    if (manager.getDynamicPropertiesStore().getLatestVersion() >= version) {
      return;
    }

    downgrade(version, slot);

    byte[] stats = manager.getDynamicPropertiesStore().statsByVersion(version);
    if (Objects.isNull(stats) || stats.length != witnesses.size()) {
      stats = new byte[witnesses.size()];
    }

    if (pass(version)) {
      upgrade(version, stats.length);
      manager.getDynamicPropertiesStore().saveLatestVersion(version);
      return;
    }

    stats[slot] = VERSION_UPGRADE;
    manager.getDynamicPropertiesStore().statsByVersion(version, stats);
    logger.info(
        "Update hard fork: {}, witness size: {}, solt: {}, witness: {}, version: {}.",
        Streams.zip(witnesses.stream(), Stream.of(ArrayUtils.toObject(stats)), Maps::immutableEntry)
            .map(e -> Maps
                .immutableEntry(encode58Check(e.getKey().toByteArray()), e.getValue()))
            .map(e -> Maps
                .immutableEntry(StringUtils.substring(e.getKey(), e.getKey().length() - 4),
                    e.getValue()))
            .collect(Collectors.toList()),
        witnesses.size(),
        slot,
        encode58Check(witness.toByteArray()),
        version);
  }

  // Runs after the block is stored and the head advanced, so the block's own vote is counted.
  private void recordLatestVersionBySupport() {
    WitnessScheduleStore scheduleStore = manager.getWitnessScheduleStore();
    if (!scheduleStore.hasActiveWitnesses()) {
      return;
    }
    DynamicPropertiesStore store = manager.getDynamicPropertiesStore();
    List<ByteString> witnesses = null;
    for (ForkBlockVersionEnum versionEnum : WITNESS_SUPPORT_VERSIONS) {
      int version = versionEnum.getValue();
      if (store.getLatestVersion() >= version || !reachedHardForkTime(versionEnum)) {
        continue;
      }
      if (witnesses == null) {
        witnesses = scheduleStore.getActiveWitnesses();
      }
      List<String> notSupporting = new ArrayList<>();
      int count = countSupport(version, witnesses, notSupporting, true);
      if (!Objects.equals(loggedSupport.put(version, count), count)) {
        logger.info("Hard fork version {} support: {} of {} witnesses, not supporting: {}.",
            version, count, witnesses.size(), notSupporting);
      }
      if (reachesRate(versionEnum, count, witnesses.size())) {
        // A recorded version implies every lower one. Blocks of this version never vote for the
        // lower slot-stats versions (e.g. on a new chain that starts at this version), so fill the
        // stats of those not yet passed; pass() still reads them. On public networks they have all
        // passed, so this writes nothing.
        upgrade(version, witnesses.size());
        store.saveLatestVersion(version);
        logger.info("Hard fork version {} recorded as latest version.", version);
      }
    }
  }

  public synchronized void reset() {
    int size = manager.getWitnessScheduleStore().getActiveWitnesses().size();
    for (ForkBlockVersionEnum versionEnum : SLOT_STATS_VERSIONS) {
      int versionValue = versionEnum.getValue();
      byte[] stats = manager.getDynamicPropertiesStore().statsByVersion(versionValue);
      if (Objects.nonNull(stats) && !pass(versionValue)) {
        stats = new byte[size];
        manager.getDynamicPropertiesStore().statsByVersion(versionValue, stats);
      }
    }
  }

  public static ForkController instance() {
    return ForkControllerEnum.INSTANCE.getInstance();
  }

  private enum ForkControllerEnum {
    INSTANCE;

    private ForkController instance;

    ForkControllerEnum() {
      instance = new ForkController();
    }

    private ForkController getInstance() {
      return instance;
    }
  }

}
