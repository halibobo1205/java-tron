package org.tron.core.db2.common;

import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntFunction;
import org.junit.Assert;
import org.junit.Test;

public class WrappedByteArrayTest {

  private static final int COLLIDING_KEYS = 4096;
  private static final int COLLIDING_BLOCKS = 4;

  @Test
  public void testSelfComparable() {
    assertSelfComparable(WrappedByteArray.class);
    assertSelfComparable(Key.class);
  }

  @Test
  public void testCompareToConsistentWithEquals() {
    List<byte[]> samples = Arrays.asList(
        null,
        new byte[0],
        new byte[] {0},
        new byte[] {1},
        new byte[] {(byte) 0x80},
        new byte[] {(byte) 0xff},
        new byte[] {1, 2},
        new byte[] {1, 2, 0},
        new byte[] {1, 3});
    for (byte[] a : samples) {
      for (byte[] b : samples) {
        assertConsistent(WrappedByteArray.of(a), WrappedByteArray.copyOf(b));
        assertConsistent(Key.of(a), Key.copyOf(b));
        Assert.assertEquals(
            Integer.signum(WrappedByteArray.of(a).compareTo(WrappedByteArray.of(b))),
            Integer.signum(Key.of(a).compareTo(Key.of(b))));
      }
    }
  }

  @Test
  public void testUnsignedLexicographicOrder() {
    Assert.assertTrue(wrap().compareTo(wrap(0)) < 0);
    Assert.assertTrue(wrap(1).compareTo(wrap(0x80)) < 0);
    Assert.assertTrue(wrap(0x7f).compareTo(wrap(0xff)) < 0);
    Assert.assertTrue(wrap(1, 2).compareTo(wrap(1, 2, 0)) < 0);
    Assert.assertTrue(wrap(1, 2, 0).compareTo(wrap(1, 3)) < 0);
    Assert.assertTrue(WrappedByteArray.of(null).compareTo(wrap()) < 0);
    Assert.assertEquals(0, WrappedByteArray.of(null).compareTo(WrappedByteArray.of(null)));
  }

  @Test
  public void testCollidingKeysInHashMap() {
    Map<WrappedByteArray, Integer> map = new HashMap<>();
    for (int i = 0; i < COLLIDING_KEYS; i++) {
      map.put(WrappedByteArray.of(collidingBytes(i)), i);
    }
    assertCollidingLookups(map, i -> WrappedByteArray.copyOf(collidingBytes(i)));
  }

  @Test
  public void testCollidingKeysInConcurrentHashMap() {
    Map<Key, Integer> map = new ConcurrentHashMap<>();
    for (int i = 0; i < COLLIDING_KEYS; i++) {
      map.put(Key.of(collidingBytes(i)), i);
    }
    assertCollidingLookups(map, i -> Key.copyOf(collidingBytes(i)));
  }

  private static <K> void assertCollidingLookups(Map<K, Integer> map, IntFunction<K> keyOf) {
    int hash = keyOf.apply(0).hashCode();
    Assert.assertEquals(COLLIDING_KEYS, map.size());
    for (int i = 0; i < COLLIDING_KEYS; i++) {
      K key = keyOf.apply(i);
      Assert.assertEquals(hash, key.hashCode());
      Assert.assertEquals(Integer.valueOf(i), map.get(key));
    }
    K absent = keyOf.apply(COLLIDING_KEYS);
    Assert.assertEquals(hash, absent.hashCode());
    Assert.assertNull(map.get(absent));
    for (int i = 0; i < COLLIDING_KEYS; i += 2) {
      Assert.assertEquals(Integer.valueOf(i), map.remove(keyOf.apply(i)));
    }
    Assert.assertEquals(COLLIDING_KEYS / 2, map.size());
    for (int i = 0; i < COLLIDING_KEYS; i++) {
      Assert.assertEquals(i % 2 == 0 ? null : Integer.valueOf(i), map.get(keyOf.apply(i)));
    }
  }

  private static byte[] collidingBytes(int index) {
    byte[] bytes = new byte[COLLIDING_BLOCKS * 2];
    for (int j = 0; j < COLLIDING_BLOCKS; j++) {
      int high = index % 9 - 4;
      index /= 9;
      bytes[2 * j] = (byte) high;
      bytes[2 * j + 1] = (byte) (-31 * high);
    }
    return bytes;
  }

  private static WrappedByteArray wrap(int... values) {
    byte[] bytes = new byte[values.length];
    for (int i = 0; i < values.length; i++) {
      bytes[i] = (byte) values[i];
    }
    return WrappedByteArray.of(bytes);
  }

  private static <T extends Comparable<T>> void assertConsistent(T a, T b) {
    int ab = a.compareTo(b);
    Assert.assertEquals(-Integer.signum(ab), Integer.signum(b.compareTo(a)));
    Assert.assertEquals(a.equals(b), ab == 0);
  }

  private static void assertSelfComparable(Class<?> type) {
    Assert.assertTrue(Modifier.isFinal(type.getModifiers()));
    boolean found = false;
    for (Type t : type.getGenericInterfaces()) {
      if (t instanceof ParameterizedType) {
        ParameterizedType p = (ParameterizedType) t;
        found |= p.getRawType() == Comparable.class && p.getActualTypeArguments()[0] == type;
      }
    }
    Assert.assertTrue(found);
  }
}
