package org.tron.core.db2.common;

import java.util.Arrays;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.tron.common.utils.FastByteComparisons;

@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class WrappedByteArray implements Comparable<WrappedByteArray> {

  @Getter
  private byte[] bytes;

  public static WrappedByteArray of(byte[] bytes) {
    return new WrappedByteArray(bytes);
  }

  public static WrappedByteArray copyOf(byte[] bytes) {
    byte[] value = null;
    if (bytes != null) {
      value = Arrays.copyOf(bytes, bytes.length);
    }

    return new WrappedByteArray(value);
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    WrappedByteArray byteArray = (WrappedByteArray) o;
    return Arrays.equals(bytes, byteArray.bytes);
  }

  @Override
  public int hashCode() {
    return Arrays.hashCode(bytes);
  }

  @Override
  public int compareTo(WrappedByteArray o) {
    if (bytes == o.bytes) {
      return 0;
    }
    if (bytes == null) {
      return -1;
    }
    if (o.bytes == null) {
      return 1;
    }
    return FastByteComparisons.compareTo(bytes, 0, bytes.length, o.bytes, 0, o.bytes.length);
  }
}
