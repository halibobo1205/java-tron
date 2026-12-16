package org.tron.core.db2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.util.Arrays;
import java.util.Random;
import org.junit.Test;
import org.tron.core.db2.common.Key;

public class KeyTest {

  @Test
  public void testHashCodeFormula() {
    Random random = new Random(1);
    for (int i = 0; i < 1000; i++) {
      byte[] bytes = new byte[random.nextInt(65)];
      random.nextBytes(bytes);
      assertEquals(59 + Arrays.hashCode(bytes), Key.of(bytes).hashCode());
      assertEquals(59 + Arrays.hashCode(bytes), Key.copyOf(bytes).hashCode());
    }
    assertEquals(0, Key.of(new byte[]{-90}).hashCode());
  }

  @Test
  public void testEquals() {
    Key key = Key.of(new byte[]{1, 2, 3});
    assertEquals(key, Key.copyOf(new byte[]{1, 2, 3}));
    assertNotEquals(key, Key.copyOf(new byte[]{1, 2, 4}));
    assertNotEquals(key, null);
  }
}
