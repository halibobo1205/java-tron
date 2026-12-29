package org.tron.common.utils;

import java.security.SecureRandom;
import org.bouncycastle.crypto.macs.SipHash;
import org.bouncycastle.crypto.params.KeyParameter;

public final class SaltedSipHasher {

  private static final int KEY_LENGTH = 16;

  private final KeyParameter key;

  public SaltedSipHasher() {
    this(randomKey());
  }

  SaltedSipHasher(byte[] key) {
    this.key = new KeyParameter(key);
  }

  public int hash(byte[] data) {
    return data == null ? 0 : (int) sipHash13(data);
  }

  long sipHash13(byte[] data) {
    SipHash mac = new SipHash(1, 3);
    mac.init(key);
    mac.update(data, 0, data.length);
    return mac.doFinal();
  }

  private static byte[] randomKey() {
    byte[] key = new byte[KEY_LENGTH];
    new SecureRandom().nextBytes(key);
    return key;
  }
}
