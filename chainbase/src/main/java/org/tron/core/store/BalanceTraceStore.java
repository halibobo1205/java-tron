package org.tron.core.store;

import com.google.protobuf.ByteString;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.tron.common.parameter.CommonParameter;
import org.tron.common.utils.ByteArray;
import org.tron.common.utils.Sha256Hash;
import org.tron.core.capsule.BlockBalanceTraceCapsule;
import org.tron.core.capsule.BlockCapsule;
import org.tron.core.capsule.TransactionCapsule;
import org.tron.core.db.TronStoreWithRevoking;
import org.tron.core.exception.BadItemException;
import org.tron.protos.contract.BalanceContract.TransactionBalanceTrace;

import java.util.Objects;


@Component
@Slf4j(topic = "DB")
public class BalanceTraceStore extends TronStoreWithRevoking<BlockBalanceTraceCapsule>  {

  @Getter
  private BlockCapsule.BlockId currentBlockId;

  @Getter
  private Sha256Hash currentTransactionId;

  @Getter
  @Setter
  private BlockBalanceTraceCapsule currentBlockBalanceTraceCapsule;

  private TransactionBalanceTrace.Builder currentTransactionBalanceTrace;

  @Autowired
  protected BalanceTraceStore(@Value("balance-trace") String dbName) {
    super(dbName);
  }

  public void setCurrentTransactionId(TransactionCapsule transactionCapsule) {
    if (currentBlockId == null) {
      return;
    }
    currentTransactionId = transactionCapsule.getTransactionId();
  }

  public void setCurrentBlockId(BlockCapsule blockCapsule) {
    currentBlockId = blockCapsule.getBlockId();
  }

  public void resetCurrentTransactionTrace() {
    if (!CommonParameter.getInstance().isHistoryBalanceLookup()) {
      return;
    }

    if (currentBlockId == null) {
      return;
    }

    if (currentTransactionBalanceTrace.getOperationCount() > 0) {
      currentBlockBalanceTraceCapsule.addTransactionBalanceTrace(
          currentTransactionBalanceTrace.build());
    }

    currentTransactionId = null;
    currentTransactionBalanceTrace = null;
  }

  public void resetCurrentBlockTrace() {
    if (CommonParameter.getInstance().isHistoryBalanceLookup()) {
      putBlockBalanceTrace(currentBlockBalanceTraceCapsule);
      currentBlockId = null;
      currentBlockBalanceTraceCapsule = null;
    }
  }

  public void initCurrentBlockBalanceTrace(BlockCapsule blockCapsule) {
    if (CommonParameter.getInstance().isHistoryBalanceLookup()) {
      setCurrentBlockId(blockCapsule);
      currentBlockBalanceTraceCapsule = new BlockBalanceTraceCapsule(blockCapsule);
    }
  }

  public void initCurrentTransactionBalanceTrace(TransactionCapsule transactionCapsule) {
    if (!CommonParameter.getInstance().isHistoryBalanceLookup()) {
      return;
    }

    if (currentBlockId == null) {
      return;
    }

    setCurrentTransactionId(transactionCapsule);
    currentTransactionBalanceTrace = TransactionBalanceTrace.newBuilder()
        .setTransactionIdentifier(transactionCapsule.getTransactionId().getByteString())
        .setType(transactionCapsule.getInstance().getRawData().getContract(0).getType().name());
  }

  public TransactionBalanceTrace getCurrentTransactionBalanceTrace() {
    return currentTransactionBalanceTrace == null ? null : currentTransactionBalanceTrace.build();
  }

  public void addCurrentTransactionOperation(ByteString address, long amount) {
    if (currentTransactionBalanceTrace == null) {
      return;
    }
    currentTransactionBalanceTrace.addOperation(TransactionBalanceTrace.Operation.newBuilder()
        .setAddress(address)
        .setAmount(amount)
        .setOperationIdentifier(currentTransactionBalanceTrace.getOperationCount())
        .build());
  }

  public void updateCurrentTransactionStatus(String status) {
    if (!CommonParameter.getInstance().isHistoryBalanceLookup()) {
      return;
    }
      if (currentBlockId == null) {
      return;
    }

    currentTransactionBalanceTrace.setStatus(StringUtils.isEmpty(status) ? "SUCCESS" : status);
  }

  private void putBlockBalanceTrace(BlockBalanceTraceCapsule blockBalanceTrace) {
    byte[] key = ByteArray.fromLong(getCurrentBlockId().getNum());
    put(key, blockBalanceTrace);
  }

  public BlockBalanceTraceCapsule getBlockBalanceTrace(BlockCapsule.BlockId blockId) throws BadItemException {
    long blockNumber = blockId.getNum();
    if (blockNumber == -1) {
      return null;
    }

    byte[] key = ByteArray.fromLong(blockNumber);
    byte[] value = revokingDB.getUnchecked(key);
    if (Objects.isNull(value)) {
      return null;
    }

    BlockBalanceTraceCapsule blockBalanceTraceCapsule = new BlockBalanceTraceCapsule(value);
    if (Objects.isNull(blockBalanceTraceCapsule.getInstance())) {
      return null;
    }

    return blockBalanceTraceCapsule;
  }

  public TransactionBalanceTrace getTransactionBalanceTrace(BlockCapsule.BlockId blockId, Sha256Hash transactionId) throws BadItemException {
    long blockNumber = blockId.getNum();
    if (blockNumber == -1) {
      return null;
    }

    byte[] key = ByteArray.fromLong(blockNumber);
    byte[] value = revokingDB.getUnchecked(key);
    if (Objects.isNull(value)) {
      return null;
    }

    BlockBalanceTraceCapsule blockBalanceTraceCapsule = new BlockBalanceTraceCapsule(value);
    if (Objects.isNull(blockBalanceTraceCapsule.getInstance())) {
      return null;
    }

    for (TransactionBalanceTrace transactionBalanceTrace : blockBalanceTraceCapsule.getInstance().getTransactionBalanceTraceList()) {
      if (transactionBalanceTrace.getTransactionIdentifier().equals(transactionId.getByteString())) {
        return transactionBalanceTrace;
      }
    }

    return null;
  }
}
