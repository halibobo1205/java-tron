package org.tron.common.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

public class SaltedSipHasherTest {

  // SipHash-1-3 vectors for key 00..0f and inputs 00..(length - 1).
  private static final long[] SIP_HASH_13_VECTORS = {
      0xabac0158050fc4dcL, 0xc9f49bf37d57ca93L, 0x82cb9b024dc7d44dL,
      0x8bf80ab8e7ddf7fbL, 0xcf75576088d38328L, 0xdef9d52f49533b67L,
      0xc50d2b50c59f22a7L, 0xd3927d989bb11140L, 0x369095118d299a8eL,
      0x25a48eb36c063de4L, 0x79de85ee92ff097fL, 0x70c118c1f94dc352L,
      0x78a384b157b4d9a2L, 0x306f760c1229ffa7L, 0x605aa111c0f95d34L,
      0xd320d86d2a519956L, 0xcc4fdd1a7d908b66L, 0x9cf2689063dbd80cL,
      0x8ffc389cb473e63eL, 0xf21f9de58d297d1cL, 0xc0dc2f46a6cce040L,
      0xb992abfe2b45f844L, 0x7ffe7b9ba320872eL, 0x525a0e7fdae6c123L,
      0xf464aeb267349c8cL, 0x45cd5928705b0979L, 0x3a3e35e3ca9913a5L,
      0xa91dc74e4ade3b35L, 0xfb0bed02ef6cd00dL, 0x88d93cb44ab1e1f4L,
      0x540f11d643c5e663L, 0x2370dd1f8c21d1bcL, 0x81157b6c16a7b60dL,
      0x4d54b9e57a8ff9bfL, 0x759f12781f2a753eL, 0xcea1a3bebf186b91L,
      0x2cf508d3ada26206L, 0xb6101c2da3c33057L, 0xb3f47496ae3a36a1L,
      0x626b57547b108392L, 0xc1d2363299e41531L, 0x667cc1923f1ad944L,
      0x65704ffec8138825L, 0x24f280d1c28949a6L, 0xc2ca1cedfaf8876bL,
      0xc2164bfc9f042196L, 0xa16e9c9368b1d623L, 0x49fb169c8b5114fdL,
      0x9f3143f8df074c46L, 0xc6fdaf2412cc86b3L, 0x7eaf49d10a52098fL,
      0x1cf313559d292f9aL, 0xc44a30dda2f41f12L, 0x36fae98943a71ed0L,
      0x318fb34c73f0bce6L, 0xa27abf3670a7e980L, 0xb4bcc0db243c6d75L,
      0x23f8d852fdb71513L, 0x8f035f4da67d8a08L, 0xd89cd0e5b7e8f148L,
      0xf6f4e6bcf7a644eeL, 0xaec59ad80f1837f2L, 0xc3b2f6154b6694e0L,
      0x9d199062b7bbb3a8L
  };

  @Test
  public void testSipHash13Vectors() {
    SaltedSipHasher hasher = new SaltedSipHasher(sequence(16));
    for (int length = 0; length < SIP_HASH_13_VECTORS.length; length++) {
      byte[] data = sequence(length);
      assertEquals(SIP_HASH_13_VECTORS[length], hasher.sipHash13(data));
      assertEquals((int) SIP_HASH_13_VECTORS[length], hasher.hash(data));
    }
  }

  @Test
  public void testNullHashesToZero() {
    assertEquals(0, new SaltedSipHasher().hash(null));
  }

  @Test
  public void testInstancesUseIndependentKeys() {
    byte[] data = sequence(32);
    assertNotEquals(new SaltedSipHasher().sipHash13(data),
        new SaltedSipHasher().sipHash13(data));
  }

  private static byte[] sequence(int length) {
    byte[] bytes = new byte[length];
    for (int i = 0; i < length; i++) {
      bytes[i] = (byte) i;
    }
    return bytes;
  }
}
