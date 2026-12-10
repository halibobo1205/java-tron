package org.tron.core.db;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.tron.core.config.Parameter.ChainConstant.BLOCK_PRODUCED_INTERVAL;
import static org.tron.protos.contract.Common.ResourceCode.BANDWIDTH;

import com.google.protobuf.ByteString;
import java.util.HashMap;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.tron.common.BaseTest;
import org.tron.common.TestConstants;
import org.tron.common.utils.ByteArray;
import org.tron.core.Wallet;
import org.tron.core.capsule.AccountCapsule;
import org.tron.core.config.args.Args;
import org.tron.core.store.DynamicPropertiesStore;
import org.tron.protos.Protocol.AccountType;

public class BandwidthProcessorUpdateUsageTest extends BaseTest {

  private static final String OWNER_ADDRESS;
  private static final int ASSET_COUNT = 64;
  private static final long HEAD_SLOT = 100_000L;
  private static final long EXPIRED_SLOT = HEAD_SLOT - 40_000L;
  private static final String SOLD_TOKEN = "1999999";
  private static final long SOLD_TOKEN_USAGE = 5_000L;

  static {
    Args.setParam(new String[]{"--output-directory", dbPath()}, TestConstants.TEST_CONF);
    OWNER_ADDRESS = Wallet.getAddressPreFixString() + "548794500882809695a8a687866e76d4271a1abc";
  }

  private DynamicPropertiesStore dynamicStore;
  private BandwidthProcessor processor;
  private long originalAllowSameTokenName;
  private long originalHeaderTimestamp;

  @Before
  public void setUp() {
    dynamicStore = chainBaseManager.getDynamicPropertiesStore();
    originalAllowSameTokenName = dynamicStore.getAllowSameTokenName();
    originalHeaderTimestamp = dynamicStore.getLatestBlockHeaderTimestamp();
    long genesisTimestamp = chainBaseManager.getGenesisBlock().getTimeStamp();
    dynamicStore.saveLatestBlockHeaderTimestamp(
        genesisTimestamp + HEAD_SLOT * BLOCK_PRODUCED_INTERVAL);
    processor = new BandwidthProcessor(chainBaseManager);
  }

  @After
  public void tearDown() {
    dynamicStore.saveAllowSameTokenName(originalAllowSameTokenName);
    dynamicStore.saveLatestBlockHeaderTimestamp(originalHeaderTimestamp);
  }

  @Test
  public void testUpdateUsageV2MatchesPerAssetRefresh() {
    dynamicStore.saveAllowSameTokenName(1);
    AccountCapsule account = accountWithAssetsV2(ASSET_COUNT);
    account.putFreeAssetNetUsageV2(SOLD_TOKEN, SOLD_TOKEN_USAGE);
    account.putLatestAssetOperationTimeMapV2(SOLD_TOKEN, HEAD_SLOT - 10L);

    AccountCapsule refreshed = assertRefreshMatchesPerAssetRefresh(account);

    verify(refreshed, times(1)).addAllFreeAssetNetUsageV2(anyMap());
    assertEquals(ASSET_COUNT + 1, refreshed.getAllFreeAssetNetUsageV2().size());
    long soldTokenUsage = refreshed.getFreeAssetNetUsageV2(SOLD_TOKEN);
    assertTrue(soldTokenUsage > 0 && soldTokenUsage < SOLD_TOKEN_USAGE);
  }

  @Test
  public void testUpdateUsageV2WritesOnceForEachAssetCount() {
    dynamicStore.saveAllowSameTokenName(1);
    for (int count : new int[]{1, 2, 16, 64, 128}) {
      AccountCapsule refreshed = assertRefreshMatchesPerAssetRefresh(accountWithAssetsV2(count));
      boolean single = count == 1;
      verify(refreshed, times(single ? 1 : 0)).putFreeAssetNetUsageV2(anyString(), anyLong());
      verify(refreshed, times(single ? 0 : 1)).addAllFreeAssetNetUsageV2(anyMap());
      assertEquals(count, refreshed.getAllFreeAssetNetUsageV2().size());
    }
  }

  @Test
  public void testUpdateUsageV1MatchesPerAssetRefresh() {
    dynamicStore.saveAllowSameTokenName(0);
    AccountCapsule account = newAccount();
    for (int i = 0; i < ASSET_COUNT; i++) {
      String assetName = "asset" + tokenId(i);
      account.addAsset(assetName.getBytes(), i + 1L);
      account.addAssetV2(ByteArray.fromString(tokenId(i)), i + 1L);
      if (i % 3 == 0) {
        account.putFreeAssetNetUsage(assetName, 1_000L * (i + 1));
        account.putLatestAssetOperationTimeMap(assetName, latestOperationSlot(i));
      }
    }

    AccountCapsule refreshed = assertRefreshMatchesPerAssetRefresh(account);

    verify(refreshed, times(1)).addAllFreeAssetNetUsage(anyMap());
    verify(refreshed, times(1)).addAllFreeAssetNetUsageV2(anyMap());
    assertEquals(ASSET_COUNT, refreshed.getAllFreeAssetNetUsage().size());
    assertEquals(ASSET_COUNT, refreshed.getAllFreeAssetNetUsageV2().size());
  }

  @Test
  public void testUpdateUsageWithoutAssetsSkipsAssetBatches() {
    for (long allowSameTokenName : new long[]{0L, 1L}) {
      dynamicStore.saveAllowSameTokenName(allowSameTokenName);
      AccountCapsule refreshed = assertRefreshMatchesPerAssetRefresh(newAccount());
      verify(refreshed, never()).addAllFreeAssetNetUsage(anyMap());
      verify(refreshed, never()).addAllFreeAssetNetUsageV2(anyMap());
      assertTrue(refreshed.getAllFreeAssetNetUsage().isEmpty());
      assertTrue(refreshed.getAllFreeAssetNetUsageV2().isEmpty());
    }
  }

  @Test
  public void testUpdateUsageRefreshesSoldTokenWithoutHeldAssets() {
    dynamicStore.saveAllowSameTokenName(0);
    AccountCapsule account = newAccount();
    account.putFreeAssetNetUsageV2(SOLD_TOKEN, SOLD_TOKEN_USAGE);
    account.putLatestAssetOperationTimeMapV2(SOLD_TOKEN, HEAD_SLOT - 10L);

    AccountCapsule refreshed = assertRefreshMatchesPerAssetRefresh(account);

    verify(refreshed, never()).addAllFreeAssetNetUsage(anyMap());
    verify(refreshed, never()).addAllFreeAssetNetUsageV2(anyMap());
    verify(refreshed, times(1)).putFreeAssetNetUsageV2(anyString(), anyLong());
    long soldTokenUsage = refreshed.getFreeAssetNetUsageV2(SOLD_TOKEN);
    assertTrue(soldTokenUsage > 0 && soldTokenUsage < SOLD_TOKEN_USAGE);
  }

  private AccountCapsule assertRefreshMatchesPerAssetRefresh(AccountCapsule account) {
    AccountCapsule expected = new AccountCapsule(account.getInstance());
    refreshPerAsset(expected);
    AccountCapsule actual = spy(new AccountCapsule(account.getInstance()));
    processor.updateUsage(actual);
    assertArrayEquals(expected.getData(), actual.getData());
    return actual;
  }

  private void refreshPerAsset(AccountCapsule account) {
    long now = chainBaseManager.getHeadSlot();
    account.setNetUsage(processor.increase(account, BANDWIDTH,
        account.getNetUsage(), 0, account.getLatestConsumeTime(), now));
    account.setFreeNetUsage(processor.increase(account.getFreeNetUsage(), 0,
        account.getLatestConsumeFreeTime(), now));
    if (dynamicStore.getAllowSameTokenName() == 0) {
      account.getAssetMap().forEach((assetName, balance) ->
          account.putFreeAssetNetUsage(assetName, processor.increase(
              account.getFreeAssetNetUsage(assetName), 0,
              account.getLatestAssetOperationTime(assetName), now)));
    }
    Map<String, Long> assetNames = new HashMap<>(account.getAssetMapV2());
    account.getAllFreeAssetNetUsageV2().forEach((assetName, usage) -> {
      if (!assetNames.containsKey(assetName)) {
        assetNames.put(assetName, 0L);
      }
    });
    assetNames.forEach((assetName, balance) ->
        account.putFreeAssetNetUsageV2(assetName, processor.increase(
            account.getFreeAssetNetUsageV2(assetName), 0,
            account.getLatestAssetOperationTimeV2(assetName), now)));
  }

  private static AccountCapsule accountWithAssetsV2(int count) {
    AccountCapsule account = newAccount();
    for (int i = 0; i < count; i++) {
      String tokenId = tokenId(i);
      account.addAssetV2(ByteArray.fromString(tokenId), i + 1L);
      if (i % 3 == 0) {
        account.putFreeAssetNetUsageV2(tokenId, 1_000L * (i + 1));
        account.putLatestAssetOperationTimeMapV2(tokenId, latestOperationSlot(i));
      }
    }
    return account;
  }

  private static AccountCapsule newAccount() {
    return new AccountCapsule(
        ByteString.copyFromUtf8("owner"),
        ByteString.copyFrom(ByteArray.fromHexString(OWNER_ADDRESS)),
        AccountType.Normal,
        0L);
  }

  private static String tokenId(int index) {
    return String.valueOf(1_000_000 + (index * 37) % 997);
  }

  private static long latestOperationSlot(int index) {
    return index % 2 == 0 ? HEAD_SLOT - 100L * index : EXPIRED_SLOT;
  }
}
