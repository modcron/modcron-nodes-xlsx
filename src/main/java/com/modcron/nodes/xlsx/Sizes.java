// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import java.util.Locale;

/** Numbers in the words of an error message. */
final class Sizes {
  static final long KIB = 1024;
  static final long MIB = 1024 * KIB;

  private Sizes() {}

  static String bytes(long n) {
    if (n >= MIB) return String.format(Locale.ROOT, "%.2f MiB", n / (double) MIB);
    if (n >= KIB) return String.format(Locale.ROOT, "%.1f KiB", n / (double) KIB);
    return n + " bytes";
  }

  static String count(long n) {
    return String.format(Locale.ROOT, "%,d", n);
  }
}
