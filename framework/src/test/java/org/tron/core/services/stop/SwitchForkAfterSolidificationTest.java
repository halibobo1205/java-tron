package org.tron.core.services.stop;

import static java.util.Arrays.asList;
import static java.util.Collections.emptyList;
import static java.util.Collections.singletonList;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import com.google.protobuf.ByteString;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongFunction;
import java.util.stream.Collectors;
import org.junit.Test;
import org.springframework.util.ReflectionUtils;
import org.tron.common.crypto.ECKey;
import org.tron.common.logsfilter.EventPluginLoader;
import org.tron.common.logsfilter.capsule.BlockFilterCapsule;
import org.tron.common.logsfilter.capsule.BlockLogTriggerCapsule;
import org.tron.common.logsfilter.capsule.LogsFilterCapsule;
import org.tron.common.logsfilter.queue.FilterCapsuleQueue;
import org.tron.common.logsfilter.trigger.BlockLogTrigger;
import org.tron.common.logsfilter.trigger.ContractEventTrigger;
import org.tron.common.logsfilter.trigger.ContractLogTrigger;
import org.tron.common.logsfilter.trigger.ContractTrigger;
import org.tron.common.parameter.CommonParameter;
import org.tron.common.runtime.TvmTestUtils;
import org.tron.common.utils.ReflectUtils;
import org.tron.common.utils.Utils;
import org.tron.consensus.Consensus;
import org.tron.core.capsule.AccountCapsule;
import org.tron.core.capsule.BlockCapsule;
import org.tron.core.capsule.BlockCapsule.BlockId;
import org.tron.core.capsule.TransactionCapsule;
import org.tron.core.config.args.Args;
import org.tron.core.exception.BadBlockException;
import org.tron.core.exception.P2pException;
import org.tron.core.exception.P2pException.TypeEnum;
import org.tron.core.exception.ReceiptCheckErrException;
import org.tron.core.exception.ValidateScheduleException;
import org.tron.core.store.DynamicPropertiesStore;
import org.tron.core.vm.config.ConfigLoader;
import org.tron.protos.Protocol.AccountType;
import org.tron.protos.Protocol.Transaction;
import org.tron.protos.Protocol.Transaction.Contract.ContractType;
import org.tron.protos.Protocol.Transaction.Result;
import org.tron.protos.Protocol.Transaction.Result.contractResult;
import org.tron.protos.contract.BalanceContract.TransferContract;

public class SwitchForkAfterSolidificationTest extends ConditionallyStopTest {

  private static final int COMMON_CHAIN_LENGTH = 60;
  private static final int SOLIDIFYING_FORK_LENGTH = 24;
  private static final int SOLID_AT_ANCESTOR_FORK_LENGTH = 18;
  private static final int MINORITY_WITNESS_COUNT = 3;
  private static final int RESTORED_BLOCK_COUNT = 5;
  private static final long SLOT_INTERVAL = 3000L;
  private static final long SENDER_BALANCE = 1_000_000_000_000L;
  private static final long TRANSACTION_LIFETIME = 60_000L;
  private static final long DEPLOY_FEE_LIMIT = 1_000_000_000L;
  private static final String TRANSFER_EVENT_ABI = "[{\"anonymous\":false,\"inputs\":["
      + "{\"indexed\":true,\"name\":\"from\",\"type\":\"address\"},"
      + "{\"indexed\":true,\"name\":\"to\",\"type\":\"address\"},"
      + "{\"indexed\":false,\"name\":\"value\",\"type\":\"uint256\"}],"
      + "\"name\":\"Transfer\",\"type\":\"event\"}]";
  private static final String TRANSFER_EMITTING_CONSTRUCTOR = "608060405234801561000f575f80fd5b"
      + "50d3801561001b575f80fd5b50d28015610027575f80fd5b503373ffffffffffffffffffffffffffffff"
      + "ffffffffff165f73ffffffffffffffffffffffffffffffffffffffff167fddf252ad1be2c89b69c2b068"
      + "fc378daa952ba7f163c4a11628f55a4df523b3ef6402540be40060405161008a91906100e2565b604051"
      + "80910390a36100fb565b5f819050919050565b5f819050919050565b5f819050919050565b5f6100cc"
      + "6100c76100c284610097565b6100a9565b6100a0565b9050919050565b6100dc816100b2565b825250"
      + "50565b5f6020820190506100f55f8301846100d3565b92915050565b603e806101075f395ff3fe6080"
      + "6040525f80fdfea26474726f6e582212200c57c973388f044038eff0e6474425b38037e75e66d6b304"
      + "7647290605449c7764736f6c63430008140033";

  private final Set<ByteString> minorityWitnesses = new HashSet<>();
  private final List<BlockId> headsAtContractTriggerReorg = new ArrayList<>();
  private final List<ContractTrigger> postedContractTriggers = new ArrayList<>();
  private final ECKey sender = new ECKey(Utils.getRandom());
  private final ByteString recipient =
      ByteString.copyFrom(new ECKey(Utils.getRandom()).getAddress());
  private long ancestorNum;
  private long ancestorTime;
  private ByteString ancestorHash;
  private EventPluginLoader originalEventPluginLoader;
  private boolean eventPluginReplaced;
  private Long staleSolidityTriggerBlockNum;

  @Override
  protected void initParameter(CommonParameter parameter) {
    parameter.getStorage().setMaxFlushCount(1);
  }

  @Override
  protected void beforeDestroy() {
    if (eventPluginReplaced) {
      setEventPluginLoader(originalEventPluginLoader);
    }
    if (staleSolidityTriggerBlockNum != null) {
      Args.getSolidityContractLogTriggerMap().remove(staleSolidityTriggerBlockNum);
    }
  }

  @Override
  protected void check() {
  }

  @Override
  @Test(timeout = 180_000)
  public void testStop() throws Exception {
    buildCommonChain();
    enableFullNodeFilters();
    List<BlockCapsule> minority = minorityBranch(SOLIDIFYING_FORK_LENGTH);
    List<BlockCapsule> majority = majorityBranch(SOLIDIFYING_FORK_LENGTH);
    BlockCapsule majorityHead = last(majority);
    BlockCapsule badTail = wrongSlotChild(majorityHead);
    BlockCapsule honestNext = majorityBlockAfter(majorityHead);
    BlockCapsule afterSwitch = majorityBlockAfter(honestNext);
    pushAll(minority);
    pushAll(majority);
    long solidBeforeSwitch = solidifiedNum();
    long persistedBeforeSwitch = persistedNum();

    assertRejected(badTail, ValidateScheduleException.class);
    assertHead(last(minority));
    assertEquals(solidBeforeSwitch, solidifiedNum());
    assertEquals(persistedBeforeSwitch, persistedNum());
    assertTrue(persistedNum() <= ancestorNum);
    majority.forEach(block -> assertEquals(0, blockFilterCount(block)));
    majority.forEach(block -> assertTrue(inKhaosDb(block)));
    assertFalse(inKhaosDb(badTail));

    push(honestNext);
    assertHead(honestNext);
    assertTrue(solidifiedNum() > ancestorNum + 1);
    majority.forEach(block -> assertEquals(1, blockFilterCount(block)));

    push(afterSwitch);
    assertHead(afterSwitch);
    assertTrue(persistedNum() > ancestorNum);
  }

  @Test(timeout = 180_000)
  public void minorityBlockAfterFailedSwitchExtendsRestoredChain() throws Exception {
    buildCommonChain();
    List<BlockCapsule> minority = minorityBranch(SOLIDIFYING_FORK_LENGTH);
    List<BlockCapsule> majority = majorityBranch(SOLIDIFYING_FORK_LENGTH);
    BlockCapsule majorityHead = last(majority);
    BlockCapsule badTail = wrongSlotChild(majorityHead);
    BlockCapsule minorityNext = minorityBlockAfter(last(minority));
    BlockCapsule honestNext = majorityBlockAfter(majorityHead);
    BlockCapsule honestLonger = majorityBlockAfter(honestNext);
    pushAll(minority);
    pushAll(majority);
    assertRejected(badTail, ValidateScheduleException.class);
    assertHead(last(minority));

    push(minorityNext);
    assertHead(minorityNext);

    push(honestNext);
    assertHead(minorityNext);
    push(honestLonger);
    assertHead(honestLonger);
  }

  @Test(timeout = 180_000)
  public void failureInsideNewBranchRestoresPreviousChain() throws Exception {
    buildCommonChain();
    enableFullNodeFilters();
    List<BlockCapsule> minority = minorityBranch(SOLIDIFYING_FORK_LENGTH);
    List<BlockCapsule> prefix = majorityBranch(SOLIDIFYING_FORK_LENGTH - 3);
    BlockCapsule prefixHead = last(prefix);
    BlockCapsule bad = wrongSlotChild(prefixHead);
    List<BlockCapsule> badChildren = branch(bad, slotAfter(prefixHead), 3, false);
    BlockCapsule trigger = badChildren.remove(badChildren.size() - 1);
    List<BlockCapsule> honest = branch(prefixHead, slotAfter(prefixHead), 4, false);
    pushAll(minority);
    pushAll(prefix);
    push(bad);
    pushAll(badChildren);
    long persistedBeforeSwitch = persistedNum();

    assertRejected(trigger, ValidateScheduleException.class);
    assertHead(last(minority));
    assertEquals(persistedBeforeSwitch, persistedNum());
    prefix.forEach(block -> assertTrue(inKhaosDb(block)));
    prefix.forEach(block -> assertEquals(0, blockFilterCount(block)));
    assertFalse(inKhaosDb(bad));
    badChildren.forEach(block -> assertFalse(inKhaosDb(block)));

    pushAll(honest);
    assertHead(last(honest));
    prefix.forEach(block -> assertEquals(1, blockFilterCount(block)));
    assertEquals(0, blockFilterCount(bad));
  }

  @Test(timeout = 180_000)
  public void failedSwitchAboveSolidKeepsFlushingRestoredChain() throws Exception {
    buildCommonChain();
    List<BlockCapsule> majority = majorityBranch(SOLIDIFYING_FORK_LENGTH);
    BlockCapsule forkParent = majority.get(majority.size() - 5);
    List<BlockCapsule> candidate = branch(forkParent, slotAfter(forkParent), 4, true);
    BlockCapsule badTail = wrongSlotChild(last(candidate));
    List<BlockCapsule> majorityNext = branch(last(majority), slotAfter(last(majority)), 3, false);
    pushAll(majority);
    pushAll(candidate);
    long persistedBeforeSwitch = persistedNum();

    assertRejected(badTail, ValidateScheduleException.class);
    assertHead(last(majority));
    assertEquals(persistedBeforeSwitch, persistedNum());

    pushAll(majorityNext);
    assertHead(last(majorityNext));
    assertEquals(persistedBeforeSwitch + majorityNext.size(), persistedNum());
  }

  @Test(timeout = 180_000)
  public void switchPastStopHeightStillStopsAtIt() throws Exception {
    buildCommonChain();
    long stopHeight = ancestorNum + 2;
    ReflectUtils.setFieldValue(dbManager, "latestSolidityNumShutDown", stopHeight);
    List<BlockCapsule> majority = majorityBranch(SOLIDIFYING_FORK_LENGTH);
    BlockCapsule honestNext = majorityBlockAfter(last(majority));
    pushAll(minorityBranch(SOLIDIFYING_FORK_LENGTH));
    pushAll(majority);

    push(honestNext);
    assertHead(honestNext);
    assertTrue(solidifiedNum() > stopHeight + 1);
    assertFalse(tronNetDelegate.isHitDown());

    pushAll(branch(honestNext, slotAfter(honestNext), 3, false));
    assertTrue(tronNetDelegate.isHitDown());
    assertEquals(stopHeight, persistedNum());
  }

  @Test(timeout = 180_000)
  public void failureWithSolidAtAncestorRestoresPreviousChain() throws Exception {
    buildCommonChain();
    List<BlockCapsule> minority = minorityBranch(SOLID_AT_ANCESTOR_FORK_LENGTH);
    List<BlockCapsule> majority = majorityBranch(SOLID_AT_ANCESTOR_FORK_LENGTH);
    BlockCapsule badTail = wrongSlotChild(last(majority));
    pushAll(minority);
    pushAll(majority);
    AtomicLong solidAtFailure = solidWhenValidating(badTail);

    assertRejected(badTail, ValidateScheduleException.class);
    assertEquals(ancestorNum, solidAtFailure.get());
    assertHead(last(minority));
  }

  @Test(timeout = 180_000)
  public void failureWithSolidOneAboveAncestorRestoresPreviousChain() throws Exception {
    buildCommonChain();
    List<BlockCapsule> minority = minorityBranch(SOLID_AT_ANCESTOR_FORK_LENGTH + 1);
    List<BlockCapsule> majority = majorityBranch(SOLID_AT_ANCESTOR_FORK_LENGTH + 1);
    BlockCapsule badTail = wrongSlotChild(last(majority));
    BlockCapsule honestNext = majorityBlockAfter(last(majority));
    pushAll(minority);
    pushAll(majority);
    long solidBeforeSwitch = solidifiedNum();
    AtomicLong solidAtFailure = solidWhenValidating(badTail);

    assertRejected(badTail, ValidateScheduleException.class);
    assertEquals(ancestorNum + 1, solidAtFailure.get());
    assertHead(last(minority));
    assertEquals(solidBeforeSwitch, solidifiedNum());

    push(honestNext);
    assertHead(honestNext);
    assertTrue(solidifiedNum() > ancestorNum);
  }

  @Test(timeout = 180_000)
  public void restoreRetractsNewBranchAndAnnouncesPreviousChainAgain() throws Exception {
    buildCommonChain();
    enableFullNodeFilters();
    installEventPlugin(0, false);
    List<BlockCapsule> minority = minorityBranch(SOLID_AT_ANCESTOR_FORK_LENGTH);
    List<BlockCapsule> majority = majorityBranch(SOLID_AT_ANCESTOR_FORK_LENGTH);
    BlockCapsule badTail = wrongSlotChild(last(majority));
    pushAll(minority);
    pushAll(majority);

    assertRejected(badTail, ValidateScheduleException.class);
    assertHead(last(minority));
    minority.forEach(block -> assertEvents(block, asList(false, true, false)));
    majority.forEach(block -> assertEvents(block, emptyList()));
    List<BlockId> erasedHeads = idsTipFirst(minority);
    erasedHeads.addAll(idsTipFirst(majority));
    assertEquals(erasedHeads, headsAtContractTriggerReorg);
  }

  @Test(timeout = 180_000)
  public void restoreWithFiltersOffAndNonV0PluginPostsNoEvents() throws Exception {
    buildCommonChain();
    installEventPlugin(1, false);
    List<BlockCapsule> minority = minorityBranch(SOLID_AT_ANCESTOR_FORK_LENGTH);
    List<BlockCapsule> majority = majorityBranch(SOLID_AT_ANCESTOR_FORK_LENGTH);
    BlockCapsule badTail = wrongSlotChild(last(majority));
    pushAll(minority);
    pushAll(majority);

    assertRejected(badTail, ValidateScheduleException.class);
    assertHead(last(minority));
    minority.forEach(block -> assertEvents(block, emptyList()));
    majority.forEach(block -> assertEvents(block, emptyList()));
    assertTrue(headsAtContractTriggerReorg.isEmpty());
  }

  @Test(timeout = 180_000)
  public void partialRestoreAnnouncesOnlyRestoredBlocks() throws Exception {
    enableVm();
    buildCommonChain();
    enableFullNodeFilters();
    when(installEventPlugin(0, true).isSolidityLogTriggerEnable()).thenReturn(true);
    List<BlockCapsule> minority = minorityBranch(RESTORED_BLOCK_COUNT);
    BlockCapsule unrestorable = blockAfter(last(minority), true, this::eventEmitter);
    minority.add(unrestorable);
    minority.addAll(branch(unrestorable, slotAfter(unrestorable),
        SOLID_AT_ANCESTOR_FORK_LENGTH - RESTORED_BLOCK_COUNT - 1, true));
    List<BlockCapsule> majority = majorityBranch(SOLID_AT_ANCESTOR_FORK_LENGTH);
    BlockCapsule badTail = wrongSlotChild(last(majority));
    pushAll(minority);
    pushAll(majority);
    failConsensusApplyOf(unrestorable, () -> leaveSolidityTriggerAt(unrestorable.getNum()));

    assertRejected(badTail, BadBlockException.class);
    assertHead(minority.get(RESTORED_BLOCK_COUNT - 1));
    assertFalse(Args.getSolidityContractLogTriggerMap().containsKey(unrestorable.getNum()));
    assertEquals(asList(false, true, false, true), contractTriggerRemovedFlags(unrestorable, 0));
    minority.subList(0, RESTORED_BLOCK_COUNT)
        .forEach(block -> assertEvents(block, asList(false, true, false)));
    minority.subList(RESTORED_BLOCK_COUNT, minority.size())
        .forEach(block -> assertEvents(block, asList(false, true)));
    majority.forEach(block -> assertEvents(block, emptyList()));
  }

  @Test(timeout = 180_000)
  public void failedBlockRetractsContractEventsOfExecutedTransactions() throws Exception {
    enableVm();
    buildCommonChain();
    installEventPlugin(0, true);
    BlockCapsule committed = branch(null, 1, 1, false, this::eventEmitter).get(0);
    BlockCapsule failing = blockAfter(committed, false, this::emitterThenReceiptMismatch);
    push(committed);

    assertRejected(failing, ReceiptCheckErrException.class);
    assertHead(committed);
    assertEquals(singletonList(false), contractTriggerRemovedFlags(committed, 0));
    assertEquals(asList(false, true), contractTriggerRemovedFlags(failing, 0));
    assertTrue(contractTriggerRemovedFlags(failing, 1).isEmpty());
  }

  @Test(timeout = 180_000)
  public void errorWhileApplyingBlockRetractsContractEvents() throws Exception {
    enableVm();
    buildCommonChain();
    installEventPlugin(0, true);
    BlockCapsule failing = branch(null, 1, 1, false, this::eventEmitter).get(0);
    failConsensusApplyOf(failing, () -> {
      throw new StackOverflowError();
    });

    assertThrows(StackOverflowError.class, () -> push(failing));
    assertEquals(ancestorNum, chainManager.getHeadBlockNum());
    assertEquals(asList(false, true), contractTriggerRemovedFlags(failing, 0));
  }

  @Test(timeout = 180_000)
  public void failedForkBlockRetractsContractEventsOfExecutedTransactions() throws Exception {
    enableVm();
    buildCommonChain();
    installEventPlugin(0, true);
    List<BlockCapsule> minority = minorityBranch(SOLID_AT_ANCESTOR_FORK_LENGTH);
    List<BlockCapsule> majority = majorityBranch(SOLID_AT_ANCESTOR_FORK_LENGTH);
    BlockCapsule failing = blockAfter(last(majority), false, this::emitterThenReceiptMismatch);
    pushAll(minority);
    pushAll(majority);

    assertRejected(failing, ReceiptCheckErrException.class);
    assertHead(last(minority));
    assertEquals(asList(false, true), contractTriggerRemovedFlags(failing, 0));
    assertTrue(contractTriggerRemovedFlags(failing, 1).isEmpty());
  }

  private void enableVm() {
    ConfigLoader.disable = false;
    DynamicPropertiesStore properties = dbManager.getDynamicPropertiesStore();
    properties.saveAllowTvmTransferTrc10(1);
    properties.saveAllowTvmConstantinople(1);
    properties.saveAllowTvmShangHai(1);
  }

  private void buildCommonChain() throws Exception {
    chainManager.getAccountStore().put(sender.getAddress(), new AccountCapsule(
        ByteString.copyFromUtf8("sender"), ByteString.copyFrom(sender.getAddress()),
        AccountType.Normal, SENDER_BALANCE));
    chainManager.getAccountStore().put(recipient.toByteArray(), new AccountCapsule(
        ByteString.copyFromUtf8("recipient"), recipient, AccountType.Normal, 0L));
    dbManager.stopRePushThread();
    for (int i = 0; i < COMMON_CHAIN_LENGTH; i++) {
      generateBlock();
    }
    ancestorNum = chainManager.getHeadBlockNum();
    ancestorTime = chainManager.getHeadBlockTimeStamp();
    ancestorHash = chainManager.getHeadBlockId().getByteString();
    for (int slot = 1; slot <= MINORITY_WITNESS_COUNT; slot++) {
      minorityWitnesses.add(witnessAt(slotTime(slot)));
    }
  }

  private static void enableFullNodeFilters() {
    CommonParameter.getInstance().setJsonRpcHttpFullNodeEnable(true);
  }

  private EventPluginLoader installEventPlugin(int version, boolean contractTriggers) {
    EventPluginLoader loader = mock(EventPluginLoader.class);
    when(loader.getVersion()).thenReturn(version);
    when(loader.isBlockLogTriggerEnable()).thenReturn(true);
    when(loader.isContractEventTriggerEnable()).thenAnswer(invocation -> {
      if (calledFrom("reOrgContractTrigger")) {
        headsAtContractTriggerReorg.add(chainManager.getHeadBlockId());
      }
      return contractTriggers;
    });
    when(loader.isContractLogTriggerEnable()).thenReturn(contractTriggers);
    doAnswer(invocation -> postedContractTriggers.add(invocation.getArgument(0)))
        .when(loader).postContractEventTrigger(any(ContractEventTrigger.class));
    doAnswer(invocation -> postedContractTriggers.add(invocation.getArgument(0)))
        .when(loader).postContractLogTrigger(any(ContractLogTrigger.class));
    originalEventPluginLoader =
        (EventPluginLoader) ReflectionUtils.getField(eventPluginLoaderField(), null);
    setEventPluginLoader(loader);
    eventPluginReplaced = true;
    ReflectUtils.setFieldValue(dbManager, "eventPluginLoaded", true);
    return loader;
  }

  private static boolean calledFrom(String methodName) {
    return Arrays.stream(new Throwable().getStackTrace())
        .anyMatch(frame -> methodName.equals(frame.getMethodName()));
  }

  private static void setEventPluginLoader(EventPluginLoader loader) {
    ReflectionUtils.setField(eventPluginLoaderField(), null, loader);
  }

  private static Field eventPluginLoaderField() {
    Field field = ReflectionUtils.findField(EventPluginLoader.class, "instance");
    ReflectionUtils.makeAccessible(field);
    return field;
  }

  private void failConsensusApplyOf(BlockCapsule block, Runnable beforeFailing) {
    Consensus consensus = spy((Consensus) ReflectUtils.getFieldValue(dbManager, "consensus"));
    doAnswer(invocation -> {
      beforeFailing.run();
      return false;
    }).when(consensus)
        .applyBlock(argThat(candidate -> block.getBlockId().equals(candidate.getBlockId())));
    ReflectUtils.setFieldValue(dbManager, "consensus", consensus);
  }

  private AtomicLong solidWhenValidating(BlockCapsule block) {
    AtomicLong solid = new AtomicLong(-1);
    Consensus consensus = spy((Consensus) ReflectUtils.getFieldValue(dbManager, "consensus"));
    doAnswer(invocation -> {
      solid.set(solidifiedNum());
      return invocation.callRealMethod();
    }).when(consensus)
        .validBlock(argThat(candidate -> block.getBlockId().equals(candidate.getBlockId())));
    ReflectUtils.setFieldValue(dbManager, "consensus", consensus);
    return solid;
  }

  private void leaveSolidityTriggerAt(long blockNum) {
    staleSolidityTriggerBlockNum = blockNum;
    Args.getSolidityContractLogTriggerMap()
        .computeIfAbsent(blockNum, num -> new LinkedBlockingQueue<>())
        .offer(new ContractLogTrigger());
  }

  private List<BlockCapsule> minorityBranch(int length) {
    return branch(null, 1, length, true);
  }

  private List<BlockCapsule> majorityBranch(int length) {
    return branch(null, 1, length, false);
  }

  private BlockCapsule minorityBlockAfter(BlockCapsule parent) {
    return blockAfter(parent, true, this::transfer);
  }

  private BlockCapsule majorityBlockAfter(BlockCapsule parent) {
    return blockAfter(parent, false, this::transfer);
  }

  private BlockCapsule blockAfter(BlockCapsule parent, boolean byMinority,
      LongFunction<List<TransactionCapsule>> transactions) {
    return branch(parent, slotAfter(parent), 1, byMinority, transactions).get(0);
  }

  private List<BlockCapsule> branch(BlockCapsule parent, long fromSlot, int length,
      boolean byMinority) {
    return branch(parent, fromSlot, length, byMinority, this::transfer);
  }

  private List<BlockCapsule> branch(BlockCapsule parent, long fromSlot, int length,
      boolean byMinority, LongFunction<List<TransactionCapsule>> transactions) {
    ByteString parentHash = parent == null ? ancestorHash : parent.getBlockId().getByteString();
    long num = parent == null ? ancestorNum : parent.getNum();
    List<BlockCapsule> blocks = new ArrayList<>();
    for (long slot = fromSlot; blocks.size() < length; slot++) {
      long time = slotTime(slot);
      if (minorityWitnesses.contains(witnessAt(time)) != byMinority) {
        continue;
      }
      BlockCapsule block = createTestBlockCapsule(time, ++num, parentHash,
          transactions.apply(time));
      blocks.add(block);
      parentHash = block.getBlockId().getByteString();
    }
    return blocks;
  }

  private List<TransactionCapsule> transfer(long time) {
    TransferContract contract = TransferContract.newBuilder()
        .setOwnerAddress(ByteString.copyFrom(sender.getAddress()))
        .setToAddress(recipient)
        .setAmount(1L)
        .build();
    return Collections.singletonList(
        signed(new TransactionCapsule(contract, ContractType.TransferContract), time));
  }

  private List<TransactionCapsule> eventEmitter(long time) {
    return Collections.singletonList(deployEventEmitter(time, contractResult.SUCCESS));
  }

  private List<TransactionCapsule> emitterThenReceiptMismatch(long time) {
    return asList(deployEventEmitter(time, contractResult.SUCCESS),
        deployEventEmitter(time + 1, contractResult.REVERT));
  }

  private TransactionCapsule deployEventEmitter(long time, contractResult declaredResult) {
    Transaction deploy = TvmTestUtils.generateDeploySmartContractAndGetTransaction("Emitter",
        sender.getAddress(), TRANSFER_EVENT_ABI, TRANSFER_EMITTING_CONSTRUCTOR, 0L,
        DEPLOY_FEE_LIMIT, 100L, null);
    return signed(new TransactionCapsule(deploy.toBuilder()
        .addRet(Result.newBuilder().setContractRet(declaredResult)).build()), time);
  }

  private TransactionCapsule signed(TransactionCapsule transaction, long time) {
    transaction.setReference(ancestorNum, ancestorHash.toByteArray());
    transaction.setExpiration(time + TRANSACTION_LIFETIME);
    transaction.setTimestamp(time);
    transaction.sign(sender.getPrivKeyBytes());
    return transaction;
  }

  private BlockCapsule wrongSlotChild(BlockCapsule parent) {
    return childAt(parent, parent.getTimeStamp());
  }

  private BlockCapsule childAt(BlockCapsule parent, long time) {
    return createTestBlockCapsule(time, parent.getNum() + 1, parent.getBlockId().getByteString());
  }

  private ByteString witnessAt(long time) {
    return createTestBlockCapsule(time, ancestorNum + 1, ancestorHash).getWitnessAddress();
  }

  private long slotTime(long slot) {
    return ancestorTime + SLOT_INTERVAL * slot;
  }

  private long slotAfter(BlockCapsule block) {
    return (block.getTimeStamp() - ancestorTime) / SLOT_INTERVAL + 1;
  }

  private static BlockCapsule last(List<BlockCapsule> blocks) {
    return blocks.get(blocks.size() - 1);
  }

  private static List<BlockId> idsTipFirst(List<BlockCapsule> blocks) {
    List<BlockId> ids = blocks.stream().map(BlockCapsule::getBlockId)
        .collect(Collectors.toList());
    Collections.reverse(ids);
    return ids;
  }

  private long solidifiedNum() {
    return chainManager.getDynamicPropertiesStore().getLatestSolidifiedBlockNum();
  }

  private long persistedNum() {
    return chainManager.getDynamicPropertiesStore().getLatestBlockHeaderNumberFromDB();
  }

  private boolean inKhaosDb(BlockCapsule block) {
    return chainManager.getKhaosDb().containBlockInMiniStore(block.getBlockId());
  }

  private void assertEvents(BlockCapsule block, List<Boolean> removedFlags) {
    assertEquals(removedFlags.isEmpty() ? 0 : 1, blockFilterCount(block));
    assertEquals(removedFlags, blockTriggerRemovedFlags(block));
    List<LogsFilterCapsule> logsFilters = logsFilters(block);
    assertEquals(removedFlags,
        logsFilters.stream().map(LogsFilterCapsule::isRemoved).collect(Collectors.toList()));
    logsFilters.forEach(capsule -> {
      assertFalse(capsule.isSolidified());
      assertEquals(1, capsule.getTxInfoList().size());
    });
  }

  private long blockFilterCount(BlockCapsule block) {
    String blockHash = block.getBlockId().toString();
    return context.getBean(FilterCapsuleQueue.class).stream()
        .filter(capsule -> capsule instanceof BlockFilterCapsule)
        .map(capsule -> (BlockFilterCapsule) capsule)
        .filter(capsule -> blockHash.equals(capsule.getBlockHash()))
        .count();
  }

  private List<LogsFilterCapsule> logsFilters(BlockCapsule block) {
    String blockHash = block.getBlockId().toString();
    return context.getBean(FilterCapsuleQueue.class).stream()
        .filter(capsule -> capsule instanceof LogsFilterCapsule)
        .map(capsule -> (LogsFilterCapsule) capsule)
        .filter(capsule -> blockHash.equals(capsule.getBlockHash()))
        .collect(Collectors.toList());
  }

  private List<Boolean> contractTriggerRemovedFlags(BlockCapsule block, int transactionIndex) {
    String transactionId =
        block.getTransactions().get(transactionIndex).getTransactionId().toString();
    List<ContractTrigger> triggers = postedContractTriggers.stream()
        .filter(trigger -> transactionId.equals(trigger.getTransactionId()))
        .collect(Collectors.toList());
    triggers.forEach(trigger ->
        assertEquals(block.getBlockId().toString(), trigger.getBlockHash()));
    return triggers.stream().map(ContractTrigger::isRemoved).collect(Collectors.toList());
  }

  private List<Boolean> blockTriggerRemovedFlags(BlockCapsule block) {
    String blockHash = block.getBlockId().toString();
    return dbManager.getTriggerCapsuleQueue().stream()
        .filter(capsule -> capsule instanceof BlockLogTriggerCapsule)
        .map(capsule -> ((BlockLogTriggerCapsule) capsule).getBlockLogTrigger())
        .filter(trigger -> blockHash.equals(trigger.getBlockHash()))
        .map(BlockLogTrigger::isRemoved)
        .collect(Collectors.toList());
  }

  private void push(BlockCapsule block) throws P2pException {
    tronNetDelegate.processBlock(block, false);
  }

  private void pushAll(List<BlockCapsule> blocks) throws P2pException {
    for (BlockCapsule block : blocks) {
      push(block);
    }
  }

  private void assertRejected(BlockCapsule block, Class<? extends Exception> cause) {
    P2pException e = assertThrows(P2pException.class, () -> push(block));
    assertEquals(TypeEnum.BAD_BLOCK, e.getType());
    assertTrue(cause.isInstance(e.getCause()));
  }

  private void assertHead(BlockCapsule expected) {
    assertEquals(expected.getBlockId(), chainManager.getHeadBlockId());
    assertEquals(expected.getBlockId(), chainManager.getKhaosDb().getHeadId());
  }
}
