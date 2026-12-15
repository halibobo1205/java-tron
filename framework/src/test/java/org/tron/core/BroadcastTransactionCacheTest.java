package org.tron.core;

import static org.junit.Assert.assertEquals;

import com.google.protobuf.ByteString;
import org.junit.Test;
import org.tron.api.GrpcAPI;
import org.tron.api.GrpcAPI.Return.response_code;
import org.tron.common.BaseMethodTest;
import org.tron.common.crypto.ECKey;
import org.tron.common.parameter.CommonParameter;
import org.tron.core.capsule.AccountCapsule;
import org.tron.core.capsule.TransactionCapsule;
import org.tron.protos.Protocol;
import org.tron.protos.Protocol.Transaction;
import org.tron.protos.Protocol.Transaction.Contract.ContractType;
import org.tron.protos.contract.BalanceContract.TransferContract;

public class BroadcastTransactionCacheTest extends BaseMethodTest {

  private static final long AMOUNT = 1_000_000L;

  private final ECKey owner = new ECKey();
  private final ECKey receiver = new ECKey();
  private Wallet wallet;

  @Override
  protected void beforeContext() {
    CommonParameter.getInstance().setMinEffectiveConnection(0);
    CommonParameter.getInstance().setP2pDisable(true);
    CommonParameter.getInstance().setTrxCacheEnable(true);
  }

  @Override
  protected void afterInit() {
    wallet = context.getBean(Wallet.class);
    saveBalance(receiver, AMOUNT);
  }

  @Test
  public void unsignedTransactionCanBeResentWithSignature() {
    saveBalance(owner, 10 * AMOUNT);
    TransactionCapsule trx = transfer();
    Transaction unsigned = trx.getInstance();
    trx.sign(owner.getPrivKeyBytes());

    assertEquals(response_code.SIGERROR, wallet.broadcastTransaction(unsigned).getCode());
    assertAcceptedOnce(trx.getInstance());
  }

  @Test
  public void underfundedTransactionCanBeResentAfterFunding() {
    saveBalance(owner, AMOUNT - 1);
    TransactionCapsule trx = transfer();
    trx.sign(owner.getPrivKeyBytes());

    assertEquals(response_code.CONTRACT_VALIDATE_ERROR,
        wallet.broadcastTransaction(trx.getInstance()).getCode());
    saveBalance(owner, 10 * AMOUNT);
    assertAcceptedOnce(trx.getInstance());
  }

  private void assertAcceptedOnce(Transaction transaction) {
    assertEquals(response_code.SUCCESS, wallet.broadcastTransaction(transaction).getCode());

    GrpcAPI.Return resent = wallet.broadcastTransaction(transaction);
    assertEquals(response_code.DUP_TRANSACTION_ERROR, resent.getCode());
    assertEquals("Transaction already exists.", resent.getMessage().toStringUtf8());
    assertEquals(1, dbManager.getPendingTransactions().size());
  }

  private void saveBalance(ECKey key, long balance) {
    AccountCapsule account = new AccountCapsule(Protocol.Account.newBuilder()
        .setAddress(ByteString.copyFrom(key.getAddress()))
        .setBalance(balance)
        .build());
    chainBaseManager.getAccountStore().put(key.getAddress(), account);
  }

  private TransactionCapsule transfer() {
    TransferContract contract = TransferContract.newBuilder()
        .setOwnerAddress(ByteString.copyFrom(owner.getAddress()))
        .setToAddress(ByteString.copyFrom(receiver.getAddress()))
        .setAmount(AMOUNT)
        .build();
    TransactionCapsule trx = new TransactionCapsule(contract, ContractType.TransferContract);
    trx.setReference(chainBaseManager.getHeadBlockNum(),
        chainBaseManager.getHeadBlockId().getBytes());
    trx.setExpiration(chainBaseManager.getNextBlockSlotTime() + 60_000);
    return trx;
  }
}
