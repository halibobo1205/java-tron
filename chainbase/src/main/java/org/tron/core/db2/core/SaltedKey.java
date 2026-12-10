package org.tron.core.db2.core;

import java.security.SecureRandom;
import java.util.Arrays;
import org.bouncycastle.crypto.macs.SipHash;
import org.bouncycastle.crypto.params.KeyParameter;

final class SaltedKey {

  private static final KeyParameter KEY = randomKey();

  private final byte[] bytes;
  private final int hash;

  SaltedKey(byte[] bytes) {
    this.bytes = bytes;
    this.hash = bytes == null ? 0 : (int) sipHash13(KEY, bytes);
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof SaltedKey)) {
      return false;
    }
    return Arrays.equals(bytes, ((SaltedKey) o).bytes);
  }

  @Override
  public int hashCode() {
    return hash;
  }

  static long sipHash13(KeyParameter key, byte[] data) {
    SipHash mac = new SipHash(1, 3);
    mac.init(key);
    mac.update(data, 0, data.length);
    return mac.doFinal();
  }

  private static KeyParameter randomKey() {
    byte[] key = new byte[16];
    new SecureRandom().nextBytes(key);
    return new KeyParameter(key);
  }
}
