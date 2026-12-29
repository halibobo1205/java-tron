package org.tron.core.db2.core;

import static org.tron.core.db2.common.WrappedByteArrayTest.collidingBytes;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import org.junit.Assert;
import org.junit.Test;

public class SaltedKeyTest {

  private static final int COLLIDING_KEYS = 4096;

  @Test
  public void testEqualsAndHashCode() {
    byte[] bytes = {1, 2, 3};
    SaltedKey key = new SaltedKey(bytes);
    Assert.assertEquals(key, new SaltedKey(bytes.clone()));
    Assert.assertNotEquals(key, new SaltedKey(new byte[] {1, 2, 3, 0}));
    Assert.assertNotEquals(key, new SaltedKey(null));
    Assert.assertEquals(new SaltedKey(null), new SaltedKey(null));
    Assert.assertEquals(new SaltedKey(null).hashCode(), new SaltedKey(null).hashCode());
  }

  @Test
  public void testHashStableAcrossCopies() {
    for (int length : new int[] {0, 1, 7, 8, 9, 21, 32, 300}) {
      byte[] bytes = new byte[length];
      new Random(length).nextBytes(bytes);
      SaltedKey key = new SaltedKey(bytes);
      SaltedKey copy = new SaltedKey(bytes.clone());
      Assert.assertEquals(key, copy);
      Assert.assertEquals(key.hashCode(), copy.hashCode());
    }
  }

  @Test
  public void testCollidingInputsSpread() {
    int plain = Arrays.hashCode(collidingBytes(0));
    Set<Integer> hashes = new HashSet<>();
    for (int i = 0; i < COLLIDING_KEYS; i++) {
      byte[] bytes = collidingBytes(i);
      Assert.assertEquals(plain, Arrays.hashCode(bytes));
      hashes.add(new SaltedKey(bytes).hashCode());
    }
    Assert.assertTrue(hashes.size() > COLLIDING_KEYS * 99 / 100);
  }
}
