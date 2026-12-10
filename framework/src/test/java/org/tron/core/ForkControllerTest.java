package org.tron.core;

import com.google.protobuf.ByteString;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Assert;
import org.junit.Test;
import org.tron.common.BaseMethodTest;
import org.tron.common.utils.ByteArray;
import org.tron.common.utils.ForkController;
import org.tron.core.capsule.BlockCapsule;
import org.tron.core.capsule.BlockCapsule.BlockId;
import org.tron.core.config.Parameter;
import org.tron.core.config.Parameter.ForkBlockVersionEnum;
import org.tron.core.db2.ISession;
import org.tron.core.store.DynamicPropertiesStore;
import org.tron.protos.Protocol;

public class ForkControllerTest extends BaseMethodTest {
  private static DynamicPropertiesStore dynamicPropertiesStore;
  private static final ForkController forkController = ForkController.instance();
  private static long ENERGY_LIMIT_BLOCK_NUM = 4727890L;
  private static final ForkBlockVersionEnum RULE_CHANGE =
      ForkBlockVersionEnum.getForkBlockVersionEnum(ForkController.HARD_FORK_RULE_CHANGE_VERSION);
  private static final int V40 = RULE_CHANGE.getValue();

  @Override
  protected void afterInit() {
    dynamicPropertiesStore = context.getBean(DynamicPropertiesStore.class);
    forkController.init(chainBaseManager);
  }

  @Test
  public void testPass() {
    boolean flag = forkController.pass(Parameter.ForkBlockVersionEnum.ENERGY_LIMIT);
    Assert.assertFalse(flag);

    dynamicPropertiesStore.saveLatestBlockHeaderNumber(ENERGY_LIMIT_BLOCK_NUM);
    flag = forkController.pass(Parameter.ForkBlockVersionEnum.ENERGY_LIMIT);
    Assert.assertTrue(flag);

    flag = forkController.pass(Parameter.ForkBlockVersionEnum.VERSION_3_5);
    Assert.assertFalse(flag);

    byte[] stats = new byte[3];
    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_3_5.getValue(), stats);
    flag = forkController.pass(Parameter.ForkBlockVersionEnum.VERSION_3_5);
    Assert.assertFalse(flag);

    stats[0] = 1;
    stats[1] = 1;
    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_3_5.getValue(), stats);
    flag = forkController.pass(Parameter.ForkBlockVersionEnum.VERSION_3_5);
    Assert.assertFalse(flag);

    stats[2] = 1;
    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_3_5.getValue(), stats);
    flag = forkController.pass(Parameter.ForkBlockVersionEnum.VERSION_3_5);
    Assert.assertTrue(flag);

    stats = new byte[5];
    flag = forkController.pass(Parameter.ForkBlockVersionEnum.VERSION_4_4);
    Assert.assertFalse(flag);

    stats[0] = 1;
    stats[1] = 1;
    stats[2] = 1;
    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_4.getValue(), stats);
    flag = forkController.pass(Parameter.ForkBlockVersionEnum.VERSION_4_4);
    Assert.assertFalse(flag);

    stats[3] = 1;
    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_4.getValue(), stats);
    flag = forkController.pass(Parameter.ForkBlockVersionEnum.VERSION_4_4);
    Assert.assertFalse(flag);

    dynamicPropertiesStore.saveLatestBlockHeaderTimestamp(1596780000000L);
    flag = forkController.pass(Parameter.ForkBlockVersionEnum.VERSION_4_4);
    Assert.assertTrue(flag);
  }

  @Test
  public void testReset() {
    List<ByteString> list = new ArrayList<>();
    list.add(ByteString.copyFrom(getBytes(0)));
    list.add(ByteString.copyFrom(getBytes(0)));
    list.add(ByteString.copyFrom(getBytes(0)));
    list.add(ByteString.copyFrom(getBytes(0)));
    list.add(ByteString.copyFrom(getBytes(0)));

    chainBaseManager.getWitnessScheduleStore().saveActiveWitnesses(list);

    byte[] stats1 = {1, 1, 1, 1, 1};
    byte[] stats2 = {1, 1, 1, 1, 0};
    byte[] stats3 = {1, 1, 1, 0, 0};
    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_3_5.getValue(), stats1);
    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_3_6.getValue(), stats2);
    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_4.getValue(), stats2);
    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_5.getValue(), stats3);

    dynamicPropertiesStore.saveLatestBlockHeaderTimestamp(1596780000000L);
    forkController.reset();

    byte[] bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_3_5.getValue());
    Assert.assertEquals(getSum(bytes), 5);

    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_3_6.getValue());
    Assert.assertEquals(getSum(bytes), 0);

    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_4.getValue());
    Assert.assertEquals(getSum(bytes), 4);

    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_5.getValue());
    Assert.assertEquals(getSum(bytes), 0);
    list.add(ByteString.copyFrom(new byte[32]));
    chainBaseManager.getWitnessScheduleStore().saveActiveWitnesses(list);
    forkController.reset();
    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_4.getValue());
    Assert.assertEquals(bytes.length, 5);
    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_5.getValue());
    Assert.assertEquals(bytes.length, 6);
  }

  @Test
  public void testUpdate() {
    List<ByteString> list = new ArrayList<>();
    list.add(ByteString.copyFrom(getBytes(1)));
    list.add(ByteString.copyFrom(getBytes(2)));
    list.add(ByteString.copyFrom(getBytes(3)));
    list.add(ByteString.copyFrom(getBytes(4)));
    list.add(ByteString.copyFrom(getBytes(5)));

    chainBaseManager.getWitnessScheduleStore().saveActiveWitnesses(list);

    byte[] stats1 = {1, 1, 1, 1, 1};
    byte[] stats2 = {1, 1, 1, 1, 0};
    byte[] stats3 = {1, 1, 1, 0, 0};

    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_3_5.getValue(), stats1);
    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_3_6.getValue(), stats2);
    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_4.getValue(), stats2);
    dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_5.getValue(), stats3);

    BlockCapsule blockCapsule = getBlock(1, Parameter.ForkBlockVersionEnum.VERSION_3_5);

    forkController.update(blockCapsule);

    byte[] bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_3_6.getValue());
    Assert.assertEquals(0, bytes[0]);
    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_4.getValue());
    Assert.assertEquals(0, bytes[0]);
    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_5.getValue());
    Assert.assertEquals(0, bytes[0]);

    blockCapsule = getBlock(1, Parameter.ForkBlockVersionEnum.VERSION_4_5);
    forkController.update(blockCapsule);
    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_3_6.getValue());
    Assert.assertEquals(0, bytes[0]);
    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_4.getValue());
    Assert.assertEquals(0, bytes[0]);
    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_5.getValue());
    Assert.assertEquals(1, bytes[0]);

    blockCapsule = getBlock(4, Parameter.ForkBlockVersionEnum.VERSION_4_5);
    forkController.update(blockCapsule);
    blockCapsule = getBlock(5, Parameter.ForkBlockVersionEnum.VERSION_4_5);

    dynamicPropertiesStore.saveLatestBlockHeaderTimestamp(1596780000000L);
    forkController.update(blockCapsule);

    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_3_6.getValue());
    Assert.assertEquals(getSum(bytes), 5);
    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_3.getValue());
    Assert.assertEquals(getSum(bytes), 5);
    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_4.getValue());
    Assert.assertEquals(getSum(bytes), 5);
    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_5.getValue());
    Assert.assertEquals(getSum(bytes), 4);

    blockCapsule = getBlock(1, Parameter.ForkBlockVersionEnum.VERSION_4_3);
    forkController.update(blockCapsule);
    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_4.getValue());
    Assert.assertEquals(getSum(bytes), 5);
    bytes = dynamicPropertiesStore
        .statsByVersion(Parameter.ForkBlockVersionEnum.VERSION_4_5.getValue());
    Assert.assertEquals(getSum(bytes), 4);
  }

  @Test
  public void testWitnessSupportCountsLatestBlocksInWindow() {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    List<ByteString> witnesses = helper.activeWitnesses(27);
    helper.passHardForkTime(RULE_CHANGE);
    for (int i = 0; i < 21; i++) {
      helper.produce(witnesses.get(i), V40);
    }
    helper.produce(witnesses.get(21), V40 - 1);
    Assert.assertFalse(forkController.pass(V40));

    helper.produce(witnesses.get(22), V40 + 1);
    Assert.assertTrue(forkController.pass(V40));

    long oldest = chainBaseManager.getWitnessStore().get(witnesses.get(0).toByteArray())
        .getLatestBlockNum();
    helper.advanceHead(oldest + ForkController.SUPPORT_WINDOW_ROUNDS * 27L
        - dynamicPropertiesStore.getLatestBlockHeaderNumber());
    Assert.assertTrue(forkController.pass(V40));
    helper.advanceHead(1);
    Assert.assertFalse(forkController.pass(V40));
  }

  @Test
  public void testWitnessSupportWindowIsFrozen() {
    Assert.assertEquals("consensus constant of VERSION_4_8_3", 3,
        ForkController.SUPPORT_WINDOW_ROUNDS);
  }

  @Test
  public void testWitnessSupportWindowScalesWithActiveCount() {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    List<ByteString> witnesses = helper.activeWitnesses(5);
    helper.passHardForkTime(RULE_CHANGE);
    for (int i = 0; i < 5; i++) {
      helper.produce(witnesses.get(i), i < 4 ? V40 : V40 - 1);
    }
    Assert.assertTrue(forkController.pass(V40));

    long oldest = chainBaseManager.getWitnessStore().get(witnesses.get(0).toByteArray())
        .getLatestBlockNum();
    helper.advanceHead(oldest + ForkController.SUPPORT_WINDOW_ROUNDS * 5L
        - dynamicPropertiesStore.getLatestBlockHeaderNumber());
    Assert.assertTrue(forkController.pass(V40));
    helper.advanceHead(1);
    Assert.assertFalse(forkController.pass(V40));
  }

  @Test
  public void testWitnessSupportNeedsKnownVersionAndHardForkTime() {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    for (ByteString witness : helper.activeWitnesses(27)) {
      helper.produce(witness, V40 + 1);
    }
    dynamicPropertiesStore.saveLatestBlockHeaderTimestamp(
        WitnessSupportHelper.hardForkTime(chainBaseManager, RULE_CHANGE)
            - 1);
    Assert.assertFalse(forkController.pass(V40));

    helper.passHardForkTime(RULE_CHANGE);
    Assert.assertTrue(forkController.pass(V40));
    Assert.assertFalse(forkController.pass(V40 + 1));
  }

  @Test
  public void testWitnessSupportIgnoresSlotStats() {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    List<ByteString> witnesses = helper.activeWitnesses(27);
    helper.passHardForkTime(RULE_CHANGE);
    byte[] stale = new byte[27];
    Arrays.fill(stale, (byte) 1);
    stale[0] = 0;
    dynamicPropertiesStore.statsByVersion(V40, stale);
    dynamicPropertiesStore.saveLatestVersion(ForkBlockVersionEnum.VERSION_4_8_2_2.getValue());
    Assert.assertFalse(forkController.pass(V40));

    forkController.update(helper.produce(witnesses.get(0), V40));
    forkController.update(helper.produce(witnesses.get(1), V40 - 1));
    forkController.reset();
    Assert.assertArrayEquals(stale, dynamicPropertiesStore.statsByVersion(V40));
    Assert.assertFalse(forkController.pass(V40));
  }

  @Test
  public void testWitnessSupportNeedsActiveWitnesses() {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    helper.passHardForkTime(RULE_CHANGE);
    chainBaseManager.getWitnessScheduleStore().delete("active_witnesses".getBytes());
    Assert.assertFalse(chainBaseManager.getWitnessScheduleStore().hasActiveWitnesses());
    Assert.assertFalse(forkController.pass(V40));
    forkController.update(getBlock(1, RULE_CHANGE));

    chainBaseManager.getWitnessScheduleStore().saveActiveWitnesses(new ArrayList<>());
    Assert.assertTrue(chainBaseManager.getWitnessScheduleStore().hasActiveWitnesses());
    Assert.assertFalse(forkController.pass(V40));
  }

  @Test
  public void testWitnessSupportSkipsBlockNotYetStored() {
    WitnessSupportHelper helper = activateWithUpgraded(22);
    Assert.assertTrue(forkController.pass(V40));

    helper.setLatestBlockNum(WitnessSupportHelper.address(0),
        dynamicPropertiesStore.getLatestBlockHeaderNumber() + 1);
    Assert.assertFalse(forkController.pass(V40));
  }

  @Test
  public void testWitnessSupportSkipsUnreadableBlock() {
    WitnessSupportHelper helper = activateWithUpgraded(21);
    // a block no support count has read, so its version is not cached
    dynamicPropertiesStore.saveLatestBlockHeaderTimestamp(
        dynamicPropertiesStore.getLatestBlockHeaderTimestamp() + 7_919);
    BlockCapsule block = helper.produce(WitnessSupportHelper.address(21), V40);
    chainBaseManager.getBlockStore().delete(block.getBlockId().getBytes());
    Assert.assertFalse(forkController.pass(V40));

    helper.store(block);
    Assert.assertTrue(forkController.pass(V40));

    chainBaseManager.getBlockIndexStore().delete(ByteArray.fromLong(block.getNum()));
    Assert.assertFalse(forkController.pass(V40));
  }

  @Test
  public void testWitnessSupportCachesVersionByBlockId() throws Exception {
    WitnessSupportHelper helper = activateWithUpgraded(21);
    Assert.assertFalse(forkController.pass(V40));
    // before the hard-fork time update() counts no support, so only its own put caches the block
    long time = dynamicPropertiesStore.getLatestBlockHeaderTimestamp();
    dynamicPropertiesStore.saveLatestBlockHeaderTimestamp(time - 1);
    BlockCapsule block = helper.produce(WitnessSupportHelper.address(21), V40);
    forkController.update(block);
    chainBaseManager.getBlockStore().delete(block.getBlockId().getBytes());
    dynamicPropertiesStore.saveLatestBlockHeaderTimestamp(time);
    Assert.assertTrue(forkController.pass(V40));

    long num = latestBlockNum(0);
    BlockId id = chainBaseManager.getBlockIndexStore().get(num);
    chainBaseManager.getBlockStore().delete(id.getBytes());
    Assert.assertTrue(forkController.pass(V40));
  }

  @Test
  public void testWitnessSupportFollowsBlockIndex() {
    WitnessSupportHelper helper = activateWithUpgraded(22);
    long num = latestBlockNum(0);
    ByteString witness = WitnessSupportHelper.address(0);
    BlockCapsule upgraded = helper.block(num, witness, V40);
    BlockCapsule other = helper.block(num, witness, V40 - 1);

    helper.store(other);
    Assert.assertFalse(forkController.pass(V40));
    helper.store(upgraded);
    Assert.assertTrue(forkController.pass(V40));
  }

  @Test
  public void testUpdateRecordsLatestVersionByWitnessSupport() {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    List<ByteString> witnesses = helper.activeWitnesses(27);
    helper.passHardForkTime(RULE_CHANGE);
    int lower = ForkBlockVersionEnum.VERSION_4_8_2_2.getValue();
    dynamicPropertiesStore.statsByVersion(lower, new byte[27]);
    dynamicPropertiesStore.saveLatestVersion(V40 - 1);
    for (int i = 0; i < 21; i++) {
      forkController.update(helper.produce(witnesses.get(i), V40));
    }
    Assert.assertEquals(V40 - 1, dynamicPropertiesStore.getLatestVersion());
    Assert.assertFalse(forkController.pass(lower));

    forkController.update(helper.produce(witnesses.get(21), V40));
    Assert.assertEquals(V40, dynamicPropertiesStore.getLatestVersion());
    Assert.assertTrue(forkController.pass(lower));
  }

  @Test
  public void testUpdateRecordsLatestVersionOnlyOnNewVersionBlocks() {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    List<ByteString> witnesses = helper.activeWitnesses(27);
    long time = WitnessSupportHelper.hardForkTime(chainBaseManager, RULE_CHANGE);
    dynamicPropertiesStore.saveLatestBlockHeaderTimestamp(time - 1);
    dynamicPropertiesStore.saveLatestVersion(V40 - 1);
    for (int i = 0; i < 22; i++) {
      forkController.update(helper.produce(witnesses.get(i), V40));
    }
    Assert.assertEquals(V40 - 1, dynamicPropertiesStore.getLatestVersion());

    // the first block at the hard-fork time is a lower-version maintenance block
    dynamicPropertiesStore.saveLatestBlockHeaderTimestamp(time);
    dynamicPropertiesStore.saveStateFlag(1);
    forkController.update(helper.produce(witnesses.get(26), V40 - 1));
    Assert.assertTrue(forkController.pass(V40));
    Assert.assertEquals(V40 - 1, dynamicPropertiesStore.getLatestVersion());

    dynamicPropertiesStore.saveStateFlag(0);
    forkController.update(helper.produce(witnesses.get(0), V40));
    Assert.assertEquals(V40, dynamicPropertiesStore.getLatestVersion());
  }

  @Test
  public void testInitLeavesWitnessTalliedVersionToUpdate() {
    activateWithUpgraded(27);
    byte[] passed = new byte[27];
    Arrays.fill(passed, (byte) 1);
    dynamicPropertiesStore.statsByVersion(V40 - 1, passed);
    dynamicPropertiesStore.saveLatestVersion(0);
    Assert.assertTrue(forkController.pass(V40));

    forkController.init(chainBaseManager);
    Assert.assertEquals(V40 - 1, dynamicPropertiesStore.getLatestVersion());
  }

  @Test
  public void testWitnessSupportIsNotMonotonic() {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    List<ByteString> witnesses = helper.activeWitnesses(27);
    helper.passHardForkTime(RULE_CHANGE);
    dynamicPropertiesStore.saveLatestVersion(V40 - 1);
    for (int i = 0; i < 22; i++) {
      forkController.update(helper.produce(witnesses.get(i), V40));
    }
    Assert.assertEquals(V40, dynamicPropertiesStore.getLatestVersion());

    forkController.update(helper.produce(witnesses.get(0), V40 - 1));
    Assert.assertFalse(forkController.pass(V40));
    Assert.assertEquals(V40, dynamicPropertiesStore.getLatestVersion());
  }

  @Test
  public void testRecordedLatestVersionIsRevokedWithBlock() {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    List<ByteString> witnesses = helper.activeWitnesses(27);
    helper.passHardForkTime(RULE_CHANGE);
    dynamicPropertiesStore.saveLatestVersion(V40 - 1);
    for (int i = 0; i < 21; i++) {
      forkController.update(helper.produce(witnesses.get(i), V40));
    }
    dbManager.getRevokingStore().enable();
    try (ISession ignored = dbManager.getRevokingStore().buildSession()) {
      forkController.update(helper.produce(witnesses.get(21), V40));
      Assert.assertEquals(V40, dynamicPropertiesStore.getLatestVersion());
    }
    Assert.assertEquals(V40 - 1, dynamicPropertiesStore.getLatestVersion());
    Assert.assertFalse(forkController.pass(V40));
  }

  @Test
  public void testWitnessSupportThresholdIsInclusive() {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    List<ByteString> witnesses = helper.activeWitnesses(5);
    helper.passHardForkTime(RULE_CHANGE);
    for (int i = 0; i < 5; i++) {
      helper.produce(witnesses.get(i), i < 3 ? V40 : V40 - 1);
    }
    Assert.assertFalse(forkController.pass(V40));
    helper.produce(witnesses.get(3), V40);
    Assert.assertTrue(forkController.pass(V40));
  }

  @Test
  public void testUpdateWaitsForHardForkTime() {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    List<ByteString> witnesses = helper.activeWitnesses(27);
    dynamicPropertiesStore.saveLatestVersion(V40 - 1);
    dynamicPropertiesStore.saveLatestBlockHeaderTimestamp(
        WitnessSupportHelper.hardForkTime(chainBaseManager, RULE_CHANGE)
            - 1);
    for (int i = 0; i < 22; i++) {
      forkController.update(helper.produce(witnesses.get(i), V40));
    }
    Assert.assertEquals(V40 - 1, dynamicPropertiesStore.getLatestVersion());
    Assert.assertFalse(forkController.pass(V40));
  }

  @Test
  public void testUpdateNeverRecordsUnknownVersion() {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    List<ByteString> witnesses = helper.activeWitnesses(27);
    helper.passHardForkTime(RULE_CHANGE);
    dynamicPropertiesStore.saveLatestVersion(V40 - 1);
    for (ByteString witness : witnesses) {
      forkController.update(helper.produce(witness, V40 + 1));
    }
    Assert.assertEquals(V40, dynamicPropertiesStore.getLatestVersion());
    Assert.assertTrue(forkController.pass(V40));
    Assert.assertFalse(forkController.pass(V40 + 1));
    Assert.assertNull(dynamicPropertiesStore.statsByVersion(V40 + 1));
  }

  @Test
  public void testPassAboveRuleChangeVersionFollowsLatestVersion() {
    activateWithUpgraded(27);
    Assert.assertTrue(forkController.pass(V40));
    Assert.assertFalse(forkController.pass(V40 + 1));

    dynamicPropertiesStore.saveLatestVersion(V40 + 1);
    Assert.assertTrue(forkController.pass(V40 + 1));
    Assert.assertFalse(forkController.pass(V40 + 2));
    chainBaseManager.getWitnessScheduleStore().delete("active_witnesses".getBytes());
    Assert.assertFalse(forkController.pass(V40));
    Assert.assertTrue(forkController.pass(V40 + 1));
  }

  @Test
  public void testWitnessSupportIgnoresLatestBlockAboveHead() {
    WitnessSupportHelper helper = activateWithUpgraded(21);
    Assert.assertFalse(forkController.pass(V40));

    ByteString witness = WitnessSupportHelper.address(21);
    long above = dynamicPropertiesStore.getLatestBlockHeaderNumber() + 1;
    helper.store(helper.block(above, witness, V40));
    helper.setLatestBlockNum(witness, above);
    Assert.assertFalse(forkController.pass(V40));
  }

  private WitnessSupportHelper activateWithUpgraded(int upgraded) {
    WitnessSupportHelper helper = WitnessSupportHelper.on(chainBaseManager);
    List<ByteString> witnesses = helper.activeWitnesses(27);
    helper.passHardForkTime(RULE_CHANGE);
    for (int i = 0; i < 27; i++) {
      helper.produce(witnesses.get(i), i < upgraded ? V40 : V40 - 1);
    }
    return helper;
  }

  private long latestBlockNum(int witness) {
    return chainBaseManager.getWitnessStore()
        .get(WitnessSupportHelper.address(witness).toByteArray()).getLatestBlockNum();
  }

  private BlockCapsule getBlock(int i, Parameter.ForkBlockVersionEnum versionEnum) {
    org.tron.protos.Protocol.BlockHeader.raw rawData =
        org.tron.protos.Protocol.BlockHeader.raw.newBuilder()
            .setVersion(versionEnum.getValue())
            .setWitnessAddress(ByteString.copyFrom(getBytes(i)))
            .build();

    Protocol.BlockHeader blockHeader = Protocol.BlockHeader.newBuilder()
        .setRawData(rawData).build();

    Protocol.Block block = Protocol.Block.newBuilder().setBlockHeader(blockHeader).build();

    return new BlockCapsule(block);
  }

  private int getSum(byte[] bytes) {
    int sum = 0;
    for (byte aByte : bytes) {
      sum += aByte;
    }
    return sum;
  }

  private byte[] getBytes(int i) {
    byte[] bytes = new byte[21];
    bytes[i] = 1;
    return bytes;
  }

}
