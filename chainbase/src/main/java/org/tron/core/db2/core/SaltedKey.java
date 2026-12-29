package org.tron.core.db2.core;

import java.util.Arrays;
import org.tron.common.utils.SaltedSipHasher;

final class SaltedKey {

  private static final SaltedSipHasher HASHER = new SaltedSipHasher();

  private final byte[] bytes;
  private final int hash;

  SaltedKey(byte[] bytes) {
    this.bytes = bytes;
    this.hash = HASHER.hash(bytes);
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
}
