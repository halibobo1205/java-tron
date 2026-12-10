package org.tron.core.capsule;

import com.google.protobuf.InvalidProtocolBufferException;
import java.util.List;
import org.tron.core.exception.BadItemException;
import org.tron.protos.contract.BalanceContract.BlockBalanceTrace;
import org.tron.protos.contract.BalanceContract.TransactionBalanceTrace;

import java.util.Objects;

public class BlockBalanceTraceCapsule implements ProtoCapsule<BlockBalanceTrace> {
  private BlockBalanceTrace balanceTrace;
  private BlockBalanceTrace.Builder pendingBalanceTrace;

  public BlockBalanceTraceCapsule() {
    balanceTrace = BlockBalanceTrace.newBuilder().build();
  }

  public BlockBalanceTraceCapsule(BlockCapsule blockCapsule) {
    this();
    BlockBalanceTrace.BlockIdentifier blockIdentifier = BlockBalanceTrace.BlockIdentifier.newBuilder()
        .setHash(blockCapsule.getBlockId().getByteString())
        .setNumber(blockCapsule.getNum())
        .build();

    balanceTrace = balanceTrace.toBuilder()
        .setBlockIdentifier(blockIdentifier)
        .setTimestamp(blockCapsule.getTimeStamp())
        .build();
  }

  public BlockBalanceTraceCapsule(byte[] data) throws BadItemException {
    try {
      this.balanceTrace = BlockBalanceTrace.parseFrom(data);
    } catch (InvalidProtocolBufferException e) {
      throw new BadItemException("TransactionInfoCapsule proto data parse exception");
    }
  }

  public BlockBalanceTraceCapsule(BlockBalanceTrace blockBalanceTrace) {
    this.balanceTrace = blockBalanceTrace;
  }

  public void addTransactionBalanceTrace(TransactionBalanceTrace transactionBalanceTrace) {
    pendingBalanceTrace().addTransactionBalanceTrace(transactionBalanceTrace);
  }

  public void setTransactionBalanceTrace(int index, TransactionBalanceTrace transactionBalanceTrace) {
    pendingBalanceTrace().setTransactionBalanceTrace(index, transactionBalanceTrace);
  }

  private BlockBalanceTrace.Builder pendingBalanceTrace() {
    if (pendingBalanceTrace == null) {
      pendingBalanceTrace = balanceTrace.toBuilder();
    }
    return pendingBalanceTrace;
  }

//  public void setParentBlockIdentifier(BlockBalanceTrace.BlockIdentifier blockIdentifier) {
//    balanceTrace = balanceTrace.toBuilder()
//        .setParentBlockIdentifier(blockIdentifier)
//        .build();
//  }

  @Override
  public byte[] getData() {
    BlockBalanceTrace instance = getInstance();
    if (Objects.isNull(instance)) {
      return null;
    }
    return instance.toByteArray();
  }

  @Override
  public BlockBalanceTrace getInstance() {
    if (pendingBalanceTrace != null) {
      balanceTrace = pendingBalanceTrace.build();
      pendingBalanceTrace = null;
    }
    return balanceTrace;
  }

  public BlockBalanceTrace.BlockIdentifier getBlockIdentifier() {
    return getInstance().getBlockIdentifier();
  }

  public long getTimestamp() {
    return getInstance().getTimestamp();
  }

  public List<TransactionBalanceTrace> getTransactions() {
    return getInstance().getTransactionBalanceTraceList();
  }
}
