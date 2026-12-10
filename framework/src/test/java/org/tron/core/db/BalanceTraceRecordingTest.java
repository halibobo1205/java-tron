package org.tron.core.db;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.google.protobuf.ByteString;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.tron.common.BaseTest;
import org.tron.common.TestConstants;
import org.tron.common.parameter.CommonParameter;
import org.tron.common.utils.Sha256Hash;
import org.tron.core.capsule.AccountCapsule;
import org.tron.core.capsule.BlockBalanceTraceCapsule;
import org.tron.core.capsule.BlockCapsule;
import org.tron.core.capsule.TransactionCapsule;
import org.tron.core.config.args.Args;
import org.tron.core.store.AccountStore;
import org.tron.core.store.BalanceTraceStore;
import org.tron.protos.Protocol.AccountType;
import org.tron.protos.Protocol.Transaction.Contract.ContractType;
import org.tron.protos.contract.BalanceContract.BlockBalanceTrace;
import org.tron.protos.contract.BalanceContract.TransactionBalanceTrace;
import org.tron.protos.contract.BalanceContract.TransactionBalanceTrace.Operation;
import org.tron.protos.contract.BalanceContract.TransferContract;

public class BalanceTraceRecordingTest extends BaseTest {

  private static final long BLOCK_NUM = 4_000L;
  private static final long BLOCK_TIME = 1_700_000_000_000L;
  private static final String TRANSFER = ContractType.TransferContract.name();

  static {
    Args.setParam(new String[]{"--output-directory", dbPath()}, TestConstants.TEST_CONF);
  }

  private AccountStore accountStore;
  private BalanceTraceStore traceStore;

  @Before
  public void setUp() {
    accountStore = chainBaseManager.getAccountStore();
    traceStore = chainBaseManager.getBalanceTraceStore();
  }

  @After
  public void tearDown() {
    CommonParameter.getInstance().setHistoryBalanceLookup(false);
  }

  @Test
  public void testStoredBlockTraceKeepsOrderAndSkipsEmptyTransactions() throws Exception {
    byte[] alice = address(1);
    byte[] bob = address(2);
    byte[] carol = address(3);
    byte[] dave = address(4);
    putAccount(alice, 100L);
    putAccount(bob, 50L);
    putAccount(dave, 7L);

    CommonParameter.getInstance().setHistoryBalanceLookup(true);
    BlockCapsule block = new BlockCapsule(BLOCK_NUM, Sha256Hash.ZERO_HASH, BLOCK_TIME,
        ByteString.EMPTY);
    TransactionCapsule first = transfer(1L);
    TransactionCapsule empty = transfer(2L);
    TransactionCapsule third = transfer(3L);

    traceStore.initCurrentBlockBalanceTrace(block);
    traceStore.initCurrentTransactionBalanceTrace(first);
    putAccount(alice, 90L);
    putAccount(bob, 60L);
    putAccount(bob, 60L);
    traceStore.updateCurrentTransactionStatus("");
    traceStore.resetCurrentTransactionTrace();

    traceStore.initCurrentTransactionBalanceTrace(empty);
    traceStore.updateCurrentTransactionStatus("OUT_OF_ENERGY");
    traceStore.resetCurrentTransactionTrace();

    traceStore.initCurrentTransactionBalanceTrace(third);
    putAccount(carol, 5L);
    accountStore.delete(dave);
    putAccount(alice, 95L);
    traceStore.updateCurrentTransactionStatus("REVERT");
    traceStore.resetCurrentTransactionTrace();

    putAccount(bob, 61L);
    traceStore.resetCurrentBlockTrace();

    BlockBalanceTrace expected = BlockBalanceTrace.newBuilder()
        .setBlockIdentifier(BlockBalanceTrace.BlockIdentifier.newBuilder()
            .setHash(block.getBlockId().getByteString())
            .setNumber(BLOCK_NUM))
        .setTimestamp(BLOCK_TIME)
        .addTransactionBalanceTrace(trace(first, "SUCCESS",
            operation(alice, -10L, 0), operation(bob, 10L, 1)))
        .addTransactionBalanceTrace(trace(third, "REVERT",
            operation(carol, 5L, 0), operation(dave, -7L, 1), operation(alice, 5L, 2)))
        .build();
    BlockBalanceTraceCapsule stored = traceStore.getBlockBalanceTrace(block.getBlockId());
    assertArrayEquals(expected.toByteArray(), stored.getData());
  }

  @Test
  public void testCurrentTransactionTraceSnapshotIsNotChangedByLaterOperations() {
    byte[] erin = address(5);
    putAccount(erin, 10L);

    CommonParameter.getInstance().setHistoryBalanceLookup(true);
    BlockCapsule block = new BlockCapsule(BLOCK_NUM + 1, Sha256Hash.ZERO_HASH, BLOCK_TIME,
        ByteString.EMPTY);
    traceStore.initCurrentBlockBalanceTrace(block);
    traceStore.initCurrentTransactionBalanceTrace(transfer(4L));
    putAccount(erin, 11L);
    TransactionBalanceTrace snapshot = traceStore.getCurrentTransactionBalanceTrace();
    putAccount(erin, 13L);

    assertEquals(1, snapshot.getOperationCount());
    assertEquals(2, traceStore.getCurrentTransactionBalanceTrace().getOperationCount());
    assertEquals(1, traceStore.getCurrentTransactionBalanceTrace().getOperation(1)
        .getOperationIdentifier());

    traceStore.resetCurrentTransactionTrace();
    assertNull(traceStore.getCurrentTransactionBalanceTrace());
    putAccount(erin, 17L);
    traceStore.resetCurrentBlockTrace();
  }

  @Test
  public void testCapsuleReadsReflectEveryWriteAndKeepEarlierSnapshots() throws Exception {
    TransactionBalanceTrace first = trace(transfer(5L), "SUCCESS",
        operation(address(6), 1L, 0));
    TransactionBalanceTrace second = trace(transfer(6L), "REVERT",
        operation(address(7), -2L, 0));
    TransactionBalanceTrace replacement = trace(transfer(7L), "SUCCESS",
        operation(address(8), 3L, 0));
    BlockCapsule block = new BlockCapsule(BLOCK_NUM + 2, Sha256Hash.ZERO_HASH, BLOCK_TIME,
        ByteString.EMPTY);

    BlockBalanceTraceCapsule capsule = new BlockBalanceTraceCapsule(block);
    capsule.addTransactionBalanceTrace(first);
    BlockBalanceTrace afterFirst = capsule.getInstance();
    capsule.addTransactionBalanceTrace(second);
    capsule.setTransactionBalanceTrace(0, replacement);

    assertEquals(1, afterFirst.getTransactionBalanceTraceCount());
    assertEquals(first, afterFirst.getTransactionBalanceTrace(0));
    assertEquals(2, capsule.getTransactions().size());
    BlockBalanceTrace expected = afterFirst.toBuilder()
        .setTransactionBalanceTrace(0, replacement)
        .addTransactionBalanceTrace(second)
        .build();
    assertArrayEquals(expected.toByteArray(), capsule.getData());

    BlockBalanceTraceCapsule reloaded = new BlockBalanceTraceCapsule(capsule.getData());
    reloaded.addTransactionBalanceTrace(first);
    assertArrayEquals(expected.toBuilder().addTransactionBalanceTrace(first).build().toByteArray(),
        reloaded.getData());
    assertEquals(expected.getBlockIdentifier(), reloaded.getBlockIdentifier());
    assertEquals(BLOCK_TIME, reloaded.getTimestamp());
  }

  private void putAccount(byte[] address, long balance) {
    AccountCapsule account = new AccountCapsule(ByteString.copyFrom(address),
        ByteString.copyFromUtf8("trace"), AccountType.Normal);
    account.setBalance(balance);
    accountStore.put(address, account);
  }

  private static TransactionCapsule transfer(long amount) {
    return new TransactionCapsule(TransferContract.newBuilder()
        .setOwnerAddress(ByteString.copyFrom(address(90)))
        .setToAddress(ByteString.copyFrom(address(91)))
        .setAmount(amount)
        .build(), ContractType.TransferContract);
  }

  private static TransactionBalanceTrace trace(TransactionCapsule transaction, String status,
      Operation... operations) {
    TransactionBalanceTrace.Builder builder = TransactionBalanceTrace.newBuilder()
        .setTransactionIdentifier(transaction.getTransactionId().getByteString())
        .setType(TRANSFER)
        .setStatus(status);
    for (Operation operation : operations) {
      builder.addOperation(operation);
    }
    return builder.build();
  }

  private static Operation operation(byte[] address, long amount, long identifier) {
    return Operation.newBuilder()
        .setAddress(ByteString.copyFrom(address))
        .setAmount(amount)
        .setOperationIdentifier(identifier)
        .build();
  }

  private static byte[] address(int index) {
    byte[] address = new byte[21];
    address[0] = 0x41;
    address[19] = 0x7A;
    address[20] = (byte) index;
    return address;
  }
}
