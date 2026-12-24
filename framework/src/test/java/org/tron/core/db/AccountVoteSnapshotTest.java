package org.tron.core.db;

import static org.junit.Assert.assertEquals;

import com.google.protobuf.ByteString;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.bouncycastle.util.encoders.Hex;
import org.junit.Test;
import org.tron.common.BaseMethodTest;
import org.tron.common.utils.ByteArray;
import org.tron.core.capsule.AccountCapsule;
import org.tron.core.capsule.BytesCapsule;
import org.tron.core.db2.ISession;
import org.tron.core.db2.core.SnapshotManager;
import org.tron.core.service.MortgageService;
import org.tron.core.store.AccountStore;
import org.tron.core.store.DelegationStore;
import org.tron.core.store.DynamicPropertiesStore;
import org.tron.core.store.StoreFactory;
import org.tron.core.vm.config.VMConfig;
import org.tron.core.vm.repository.RepositoryImpl;
import org.tron.core.vm.utils.VoteRewardUtil;
import org.tron.protos.Protocol.Account;
import org.tron.protos.Protocol.Vote;

public class AccountVoteSnapshotTest extends BaseMethodTest {

  private static final byte[] OWNER =
      ByteArray.fromHexString("41abd4b9367799eaa3197fecb144eb71de1e049abc");
  private static final byte[] WITNESS =
      ByteArray.fromHexString("41548794500882809695a8a687866e76d4271a1abc");
  private static final long CYCLE = 5;
  private static final int ASSET_COUNT = 65;
  private static final Account VOTES_ONLY = Account.newBuilder()
      .addVotes(Vote.newBuilder().setVoteAddress(ByteString.copyFrom(WITNESS)).setVoteCount(100))
      .build();

  private SnapshotManager revokingDatabase;
  private MortgageService mortgageService;
  private DynamicPropertiesStore propertiesStore;
  private AccountStore accountStore;
  private DelegationStore delegationStore;

  @Override
  protected void afterInit() {
    revokingDatabase = context.getBean(SnapshotManager.class);
    mortgageService = context.getBean(MortgageService.class);
    propertiesStore = chainBaseManager.getDynamicPropertiesStore();
    accountStore = chainBaseManager.getAccountStore();
    delegationStore = chainBaseManager.getDelegationStore();
    propertiesStore.saveChangeDelegation(1);
    propertiesStore.saveCurrentCycleNumber(CYCLE);
    VMConfig.initAllowTvmVote(1);
  }

  @Test
  public void testSnapshotDoesNotDependOnFlush() {
    propertiesStore.setAllowAssetOptimization(0);
    accountStore.put(OWNER, accountWithAssets());
    propertiesStore.setAllowAssetOptimization(1);
    revokingDatabase.enable();
    try (ISession block = revokingDatabase.buildSession()) {
      AccountCapsule account = accountStore.get(OWNER);
      account.setBalance(1);
      accountStore.put(OWNER, account);
      block.commit();
    }

    assertEquals(VOTES_ONLY, snapshotAfter(this::settleByActuator, ASSET_COUNT));
    assertEquals(VOTES_ONLY, snapshotAfter(this::settleByVm, ASSET_COUNT));

    revokingDatabase.setMaxFlushCount(1);
    revokingDatabase.setMaxSize(0);

    assertEquals(VOTES_ONLY, snapshotAfter(this::settleByActuator, 0));
    assertEquals(VOTES_ONLY, snapshotAfter(this::settleByVm, 0));
  }

  @Test
  public void testLegacySnapshotYieldsSameReward() {
    accountStore.put(OWNER, new AccountCapsule(
        Account.newBuilder().setAddress(ByteString.copyFrom(OWNER)).build()));
    delegationStore.setBeginCycle(OWNER, CYCLE);
    delegationStore.setEndCycle(OWNER, CYCLE + 1);
    delegationStore.addReward(CYCLE, WITNESS, 1_000_000);
    delegationStore.setWitnessVote(CYCLE, WITNESS, 1_000);
    propertiesStore.saveCurrentCycleNumber(CYCLE + 1);

    delegationStore.put(
        (CYCLE + "-" + Hex.toHexString(OWNER) + "-account-vote").getBytes(),
        new BytesCapsule(accountWithAssets().getData()));
    assertEquals(100_000, mortgageService.queryReward(OWNER));

    delegationStore.setAccountVote(CYCLE, OWNER, accountWithAssets());
    assertEquals(100_000, mortgageService.queryReward(OWNER));
  }

  private AccountCapsule accountWithAssets() {
    Map<String, Long> assets = LongStream.rangeClosed(1, ASSET_COUNT).boxed()
        .collect(Collectors.toMap(i -> String.valueOf(1_000_000 + i), Function.identity()));
    return new AccountCapsule(VOTES_ONLY.toBuilder()
        .setAddress(ByteString.copyFrom(OWNER)).putAllAssetV2(assets).build());
  }

  private Account snapshotAfter(Runnable settlement, int inlineAssets) {
    try (ISession ignored = revokingDatabase.buildSession()) {
      assertEquals(inlineAssets, accountStore.get(OWNER).getInstance().getAssetV2Count());
      settlement.run();
      return delegationStore.getAccountVote(CYCLE, OWNER).getInstance();
    }
  }

  private void settleByActuator() {
    mortgageService.withdrawReward(OWNER);
  }

  private void settleByVm() {
    RepositoryImpl repository = RepositoryImpl.createRoot(StoreFactory.getInstance());
    VoteRewardUtil.withdrawReward(OWNER, repository);
    repository.commit();
  }
}
