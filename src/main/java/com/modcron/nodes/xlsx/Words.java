// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

/** A library's failure in a few plain words. */
final class Words {
  private Words() {}

  static String of(Throwable e) {
    Throwable t = e;
    while (t.getCause() != null && t.getCause() != t && (t.getMessage() == null || t instanceof RuntimeException && t.getClass() == RuntimeException.class)) t = t.getCause();
    String m = t.getMessage();
    if (m == null || m.isBlank()) m = t.getClass().getSimpleName();
    m = m.replace('\n', ' ').replace('\r', ' ').strip();
    return m.length() > 300 ? m.substring(0, 300) + "…" : m;
  }

  /**
   * What a library said, when it is fit to show: not when it names a Java class or says "null" (it then
   * describes the library's insides, not the file), and then {@code instead}.
   */
  static String ofFile(Throwable e, String instead) {
    String m = of(e);
    if (m.matches("(?s).*\\bnull\\b.*|(?s).*\\b(java|javax|org|com)\\.[a-z].*|(?s).*[A-Z][A-Za-z]*(Channel|Exception|Error|Stream)\\b.*"))
      return instead;
    return m;
  }
}
