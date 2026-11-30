package org.tron.core.db;

import com.google.protobuf.ByteString;
import java.util.Collections;
import org.junit.Assert;
import org.junit.Test;
import org.tron.common.BaseMethodTest;
import org.tron.common.crypto.ECKey;
import org.tron.common.utils.ForkController;
import org.tron.common.utils.Utils;
import org.tron.core.WitnessSupportHelper;
import org.tron.core.capsule.AccountCapsule;
import org.tron.core.capsule.BlockCapsule;
import org.tron.core.capsule.TransactionCapsule;
import org.tron.core.capsule.WitnessCapsule;
import org.tron.core.config.Parameter.ForkBlockVersionEnum;
import org.tron.core.consensus.ConsensusService;
import org.tron.core.exception.ContractValidateException;
import org.tron.core.exception.ValidateSignatureException;
import org.tron.core.utils.ProposalUtil.ProposalType;
import org.tron.protos.Protocol;
import org.tron.protos.Protocol.Transaction.Contract.ContractType;
import org.tron.protos.contract.ProposalContract.ProposalCreateContract;

/**
 * The version-40 witness support through real {@code pushBlock} and
 * {@code switchFork} with a single active witness, whose latest block alone decides the support.
 */
public class ForkVersionWitnessSupportTest extends BaseMethodTest {

  private static final ForkBlockVersionEnum RULE_CHANGE =
      ForkBlockVersionEnum.getForkBlockVersionEnum(ForkController.HARD_FORK_RULE_CHANGE_VERSION);
  private static final int V40 = RULE_CHANGE.getValue();

  private ECKey key;
  private ByteString witness;
  private long start;

  @Override
  protected void afterInit() {
    context.getBean(ConsensusService.class).start();
    key = new ECKey(Utils.getRandom());
    witness = ByteString.copyFrom(key.getAddress());
    chainBaseManager.getAccountStore().put(key.getAddress(),
        new AccountCapsule(Protocol.Account.newBuilder().setAddress(witness).build()));
    chainBaseManager.getWitnessStore().put(key.getAddress(), new WitnessCapsule(witness));
    chainBaseManager.getWitnessScheduleStore()
        .saveActiveWitnesses(Collections.singletonList(witness));
    start = WitnessSupportHelper.hardForkTime(chainBaseManager, RULE_CHANGE);
  }

  @Test
  public void pushBlockGatesProposalOnParentState() throws Exception {
    BlockCapsule b1 = block(head(), 1, V40 - 1);
    dbManager.pushBlock(b1);

    BlockCapsule rejected = block(b1, 5, V40, proposal(b1));
    ContractValidateException e = Assert.assertThrows(ContractValidateException.class,
        () -> dbManager.pushBlock(rejected));
    Assert.assertEquals("Bad chain parameter id [ALLOW_STRICT_ECDSA_VALIDATION]", e.getMessage());
    Assert.assertEquals(b1.getBlockId(), headId());
    Assert.assertFalse(forkController().pass(V40));

    BlockCapsule b2 = block(b1, 6, V40);
    dbManager.pushBlock(b2);
    Assert.assertTrue(forkController().pass(V40));
    Assert.assertEquals(V40, chainBaseManager.getDynamicPropertiesStore().getLatestVersion());

    BlockCapsule b3 = block(b2, 7, V40, proposal(b2));
    dbManager.pushBlock(b3);
    Assert.assertEquals(b3.getBlockId(), headId());
    Assert.assertEquals(1, chainBaseManager.getDynamicPropertiesStore().getLatestProposalNum());
  }

  @Test
  public void switchForkAppliesWitnessSupport() throws Exception {
    BlockCapsule b1 = block(head(), 1, V40 - 1);
    dbManager.pushBlock(b1);
    BlockCapsule b2 = block(b1, 5, V40 - 1);
    dbManager.pushBlock(b2);
    Assert.assertFalse(forkController().pass(V40));

    BlockCapsule f2 = block(b1, 6, V40);
    dbManager.pushBlock(f2);
    Assert.assertEquals(b2.getBlockId(), headId());
    BlockCapsule f3 = block(f2, 9, V40);
    allowShallowFork();
    dbManager.pushBlock(f3);
    Assert.assertEquals(f3.getBlockId(), headId());
    Assert.assertTrue(forkController().pass(V40));
    Assert.assertEquals(V40, chainBaseManager.getDynamicPropertiesStore().getLatestVersion());
  }

  @Test
  public void switchForkRevertsWitnessSupport() throws Exception {
    BlockCapsule b1 = block(head(), 1, V40 - 1);
    dbManager.pushBlock(b1);
    BlockCapsule b2 = block(b1, 5, V40);
    dbManager.pushBlock(b2);
    Assert.assertTrue(forkController().pass(V40));
    Assert.assertEquals(V40, chainBaseManager.getDynamicPropertiesStore().getLatestVersion());

    BlockCapsule f2 = block(b1, 6, V40 - 1);
    dbManager.pushBlock(f2);
    BlockCapsule f3 = block(f2, 9, V40 - 1);
    allowShallowFork();
    dbManager.pushBlock(f3);
    Assert.assertEquals(f3.getBlockId(), headId());
    Assert.assertFalse(forkController().pass(V40));
    // the fork's second v39 block records 39 by slot stats; b2's record of 40 is gone
    Assert.assertEquals(V40 - 1, chainBaseManager.getDynamicPropertiesStore().getLatestVersion());
  }

  @Test
  public void failedSwitchForkRestoresWitnessSupport() throws Exception {
    BlockCapsule b1 = block(head(), 1, V40 - 1);
    dbManager.pushBlock(b1);
    BlockCapsule b2 = block(b1, 5, V40 - 1);
    dbManager.pushBlock(b2);
    int mainVersion = chainBaseManager.getDynamicPropertiesStore().getLatestVersion();

    BlockCapsule f2 = block(b1, 6, V40);
    dbManager.pushBlock(f2);
    BlockCapsule f3 = block(f2, 9, V40, ByteString.copyFrom(new ECKey().getAddress()));
    allowShallowFork();
    Assert.assertThrows(ValidateSignatureException.class, () -> dbManager.pushBlock(f3));

    Assert.assertEquals(b2.getBlockId(), headId());
    Assert.assertFalse(forkController().pass(V40));
    Assert.assertEquals(mainVersion,
        chainBaseManager.getDynamicPropertiesStore().getLatestVersion());
  }

  // a single witness solidifies every block; lower the mark so a one-block fork may switch
  private void allowShallowFork() {
    chainBaseManager.getDynamicPropertiesStore().saveLatestSolidifiedBlockNum(0);
  }

  private BlockCapsule head() throws Exception {
    return chainBaseManager.getHead();
  }

  private BlockCapsule.BlockId headId() {
    return chainBaseManager.getHeadBlockId();
  }

  private ForkController forkController() {
    return chainBaseManager.getForkController();
  }

  private TransactionCapsule proposal(BlockCapsule parent) {
    ProposalCreateContract contract = ProposalCreateContract.newBuilder()
        .setOwnerAddress(witness)
        .putParameters(ProposalType.ALLOW_STRICT_ECDSA_VALIDATION.getCode(), 1L)
        .build();
    TransactionCapsule tx = new TransactionCapsule(contract, ContractType.ProposalCreateContract);
    tx.setReference(parent.getNum(), parent.getBlockId().getBytes());
    tx.setExpiration(parent.getTimeStamp() + 60_000L);
    tx.sign(key.getPrivKeyBytes());
    return tx;
  }

  private BlockCapsule block(BlockCapsule parent, int slot, int version,
      TransactionCapsule... txs) {
    return block(parent, slot, version, witness, txs);
  }

  private BlockCapsule block(BlockCapsule parent, int slot, int version, ByteString producer,
      TransactionCapsule... txs) {
    Protocol.BlockHeader.raw raw = Protocol.BlockHeader.raw.newBuilder()
        .setNumber(parent.getNum() + 1)
        .setParentHash(parent.getBlockId().getByteString())
        .setTimestamp(start + slot * 3_000L)
        .setVersion(version)
        .setWitnessAddress(producer)
        .build();
    Protocol.Block.Builder builder = Protocol.Block.newBuilder()
        .setBlockHeader(Protocol.BlockHeader.newBuilder().setRawData(raw));
    for (TransactionCapsule tx : txs) {
      builder.addTransactions(tx.getInstance());
    }
    BlockCapsule block = new BlockCapsule(builder.build());
    block.setMerkleRoot();
    block.sign(key.getPrivKeyBytes());
    block.generatedByMyself = true;
    return block;
  }
}
