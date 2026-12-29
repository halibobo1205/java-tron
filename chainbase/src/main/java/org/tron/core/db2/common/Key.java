package org.tron.core.db2.common;

import java.util.Arrays;

public final class Key implements Comparable<Key> {

  private final WrappedByteArray data;
  private final int hash;

  private Key(WrappedByteArray data) {
    this.data = data;
    this.hash = 59 + data.hashCode();
  }

  public static Key copyOf(byte[] bytes) {
    return new Key(WrappedByteArray.copyOf(bytes));
  }

  public static Key of(byte[] bytes) {
    return new Key(WrappedByteArray.of(bytes));
  }

  public byte[] getBytes() {
    byte[] key = data.getBytes();
    if (key == null) {
      return null;
    }

    return Arrays.copyOf(key, key.length);
  }

  @Override
  public int compareTo(Key o) {
    return data.compareTo(o.data);
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    return data.equals(((Key) o).data);
  }

  @Override
  public int hashCode() {
    return hash;
  }
}
