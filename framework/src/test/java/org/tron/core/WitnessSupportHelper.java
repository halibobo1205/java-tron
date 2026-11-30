package org.tron.core;

import com.google.protobuf.ByteString;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.tron.common.utils.ByteArray;
import org.tron.core.capsule.BlockCapsule;
import org.tron.core.capsule.BytesCapsule;
import org.tron.core.capsule.WitnessCapsule;
import org.tron.core.config.Parameter.ForkBlockVersionEnum;
import org.tron.core.store.DynamicPropertiesStore;
import org.tron.protos.Protocol;

/**
 * Seeds the chain state the witness support count reads: active witnesses whose latest blocks
 * are stored above the current head, with the head advanced to the last of them.
 * {@link #restore()} puts every touched key back.
 */
public final class WitnessSupportHelper {

  public static final int WITNESS_COUNT = 27;
  private static final byte[] ACTIVE_WITNESSES = "active_witnesses".getBytes();

  private final ChainBaseManager manager;
  private final byte[] previousActive;
  private final long previousHead;
  private final long previousHeadTime;
  private final Map<ByteString, WitnessCapsule> previousWitnesses = new LinkedHashMap<>();
  private final Map<Long, BytesCapsule> previousIndex = new LinkedHashMap<>();
  private final List<byte[]> addedBlocks = new ArrayList<>();

  private WitnessSupportHelper(ChainBaseManager manager) {
    this.manager = manager;
    BytesCapsule active = manager.getWitnessScheduleStore().getUnchecked(ACTIVE_WITNESSES);
    this.previousActive = active == null ? null : active.getData();
    this.previousHead = props().getLatestBlockHeaderNumber();
    this.previousHeadTime = props().getLatestBlockHeaderTimestamp();
  }

  public static WitnessSupportHelper on(ChainBaseManager manager) {
    return new WitnessSupportHelper(manager);
  }

  /** All {@value #WITNESS_COUNT} active witnesses produce a {@code version} block. */
  public static WitnessSupportHelper activate(ChainBaseManager manager,
      ForkBlockVersionEnum version) {
    WitnessSupportHelper helper = on(manager);
    for (ByteString witness : helper.activeWitnesses(WITNESS_COUNT)) {
      helper.produce(witness, version.getValue());
    }
    helper.passHardForkTime(version);
    return helper;
  }

  public static ByteString address(int i) {
    byte[] address = new byte[21];
    address[0] = 0x41;
    address[1] = (byte) 0x7f;
    address[19] = (byte) (i >> 8);
    address[20] = (byte) i;
    return ByteString.copyFrom(address);
  }

  public static long hardForkTime(ChainBaseManager manager, ForkBlockVersionEnum version) {
    long interval = manager.getDynamicPropertiesStore().getMaintenanceTimeInterval();
    return ((version.getHardForkTime() - 1) / interval + 1) * interval;
  }

  public List<ByteString> activeWitnesses(int count) {
    List<ByteString> witnesses = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      ByteString address = address(i);
      witness(address);
      witnesses.add(address);
    }
    manager.getWitnessScheduleStore().saveActiveWitnesses(witnesses);
    return witnesses;
  }

  public void witness(ByteString address) {
    if (!previousWitnesses.containsKey(address)) {
      previousWitnesses.put(address, manager.getWitnessStore().get(address.toByteArray()));
    }
    manager.getWitnessStore().put(address.toByteArray(), new WitnessCapsule(address));
  }

  /** Stores a {@code version} block by {@code witness} at head + 1 and advances the head. */
  public BlockCapsule produce(ByteString witness, int version) {
    long num = props().getLatestBlockHeaderNumber() + 1;
    BlockCapsule block = block(num, witness, version);
    store(block);
    setLatestBlockNum(witness, num);
    props().saveLatestBlockHeaderNumber(num);
    return block;
  }

  public BlockCapsule block(long num, ByteString witness, int version) {
    Protocol.BlockHeader.raw raw = Protocol.BlockHeader.raw.newBuilder()
        .setNumber(num)
        .setVersion(version)
        .setWitnessAddress(witness)
        .setTimestamp(props().getLatestBlockHeaderTimestamp())
        .build();
    return new BlockCapsule(Protocol.Block.newBuilder()
        .setBlockHeader(Protocol.BlockHeader.newBuilder().setRawData(raw)).build());
  }

  /** Puts {@code block} in the block store and points the block index at it. */
  public void store(BlockCapsule block) {
    long num = block.getNum();
    if (!previousIndex.containsKey(num)) {
      previousIndex.put(num,
          manager.getBlockIndexStore().getUnchecked(ByteArray.fromLong(num)));
    }
    byte[] id = block.getBlockId().getBytes();
    manager.getBlockStore().put(id, block);
    manager.getBlockIndexStore().put(block.getBlockId());
    addedBlocks.add(id);
  }

  public void setLatestBlockNum(ByteString witness, long num) {
    WitnessCapsule capsule = manager.getWitnessStore().get(witness.toByteArray());
    capsule.setLatestBlockNum(num);
    manager.getWitnessStore().put(witness.toByteArray(), capsule);
  }

  public void advanceHead(long blocks) {
    props().saveLatestBlockHeaderNumber(props().getLatestBlockHeaderNumber() + blocks);
  }

  public void passHardForkTime(ForkBlockVersionEnum version) {
    long time = hardForkTime(manager, version);
    if (props().getLatestBlockHeaderTimestamp() < time) {
      props().saveLatestBlockHeaderTimestamp(time);
    }
  }

  public void restore() {
    addedBlocks.forEach(id -> manager.getBlockStore().delete(id));
    previousIndex.forEach((num, id) -> {
      if (id == null || id.getData() == null) {
        manager.getBlockIndexStore().delete(ByteArray.fromLong(num));
      } else {
        manager.getBlockIndexStore().put(ByteArray.fromLong(num), id);
      }
    });
    previousWitnesses.forEach((address, capsule) -> {
      if (capsule == null) {
        manager.getWitnessStore().delete(address.toByteArray());
      } else {
        manager.getWitnessStore().put(address.toByteArray(), capsule);
      }
    });
    if (previousActive == null) {
      manager.getWitnessScheduleStore().delete(ACTIVE_WITNESSES);
    } else {
      manager.getWitnessScheduleStore().put(ACTIVE_WITNESSES, new BytesCapsule(previousActive));
    }
    props().saveLatestBlockHeaderNumber(previousHead);
    props().saveLatestBlockHeaderTimestamp(previousHeadTime);
  }

  private DynamicPropertiesStore props() {
    return manager.getDynamicPropertiesStore();
  }
}
