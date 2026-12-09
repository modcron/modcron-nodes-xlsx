// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.dhatim.fastexcel.reader.Cell;
import org.dhatim.fastexcel.reader.CellType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/** One cell of a sheet as a JSON value, and the addresses a Range names. */
final class Cells {
  private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
  private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

  private Cells() {}

  /** The cell's value; null JSON for an empty cell. {@code dates}: "iso" or "serial". */
  static JsonNode value(Cell c, boolean isoDates, boolean date1904) {
    if (c == null) return JSON.nullNode();
    Object v = c.getValue();
    switch (c.getType()) {
      case EMPTY:
        return JSON.nullNode();
      case BOOLEAN:
        return v == null ? JSON.nullNode() : JSON.booleanNode((Boolean) v);
      case STRING:
      case ERROR:
        return v == null ? JSON.nullNode() : JSON.stringNode(v.toString());
      case NUMBER:
      case FORMULA:
      default:
        if (v instanceof BigDecimal n) {
          if (isoDates && isDate(c)) {
            String d = date(c, n, date1904);
            if (d != null) return JSON.stringNode(d);
          }
          return number(n);
        }
        if (v instanceof Boolean b) return JSON.booleanNode(b);
        return v == null ? JSON.nullNode() : JSON.stringNode(v.toString());
    }
  }

  static JsonNode number(BigDecimal n) {
    BigDecimal s = n.stripTrailingZeros();
    if (s.scale() <= 0 && s.precision() - s.scale() <= 18) return JSON.numberNode(s.longValueExact());
    return JSON.numberNode(n);
  }

  /** The text of a cell, as a column name. */
  static String text(Cell c, boolean isoDates, boolean date1904) {
    JsonNode v = value(c, isoDates, date1904);
    return v.isNull() ? "" : v.isString() ? v.asString() : v.toString();
  }

  private static String date(Cell c, BigDecimal n, boolean date1904) {
    try {
      double d = n.doubleValue();
      if (!date1904 && d >= 0 && d < 1) {
        long ms = Math.round(d * 86_400_000d);
        return LocalTime.ofNanoOfDay(Math.min(ms, 86_399_999L) * 1_000_000L).format(TIME);
      }
      LocalDateTime t = c.asDate();
      if (t == null) return null;
      if (t.toLocalTime().equals(LocalTime.MIDNIGHT)) return t.toLocalDate().toString();
      return t.format(DATE_TIME);
    } catch (RuntimeException e) {
      return null;
    }
  }

  private static final Pattern QUOTED_OR_BRACKETED = Pattern.compile("\"[^\"]*\"|\\[[^\\]]*]|\\\\.|_.|\\*.");

  /** Whether the cell's number format is a date or time format. */
  static boolean isDate(Cell c) {
    Integer id = c.getDataFormatId();
    String f = c.getDataFormatString();
    if (id == null) return false;
    if (f == null) return (id >= 14 && id <= 22) || (id >= 27 && id <= 36) || (id >= 45 && id <= 47) || (id >= 50 && id <= 58);
    if (f.equalsIgnoreCase("General")) return false;
    String first = QUOTED_OR_BRACKETED.matcher(f.split(";", 2)[0]).replaceAll("");
    // an elapsed-time format such as [h]:mm:ss is a length of time, not a moment
    if (f.matches("(?s).*\\[(h+|m+|s+)].*")) return false;
    return first.matches("(?is).*[ymdhs].*");
  }

  /** The column letters of a zero-based column: 0 = A. */
  static String letters(int column) {
    StringBuilder b = new StringBuilder();
    for (int n = column; n >= 0; n = n / 26 - 1) b.insert(0, (char) ('A' + n % 26));
    return b.toString();
  }

  /** A zero-based column from its letters, or -1. */
  static int column(String letters) {
    if (letters == null || letters.isEmpty() || letters.length() > 3) return -1;
    int n = 0;
    for (char ch : letters.toUpperCase(java.util.Locale.ROOT).toCharArray()) {
      if (ch < 'A' || ch > 'Z') return -1;
      n = n * 26 + (ch - 'A' + 1);
    }
    return n - 1;
  }

  /** The range of a sheet a Range setting names; every bound is optional. Columns zero-based, rows from 1. */
  record Range(int firstColumn, int lastColumn, int firstRow, int lastRow, boolean columnsGiven) {
    static final Range ALL = new Range(0, 16_383, 1, Integer.MAX_VALUE, false);
    private static final Pattern P = Pattern.compile("\\s*([A-Za-z]{1,3})?(\\d{1,7})?\\s*:\\s*([A-Za-z]{1,3})?(\\d{1,7})?\\s*");

    static Range parse(String text) {
      if (text == null || text.isBlank()) return ALL;
      Matcher m = P.matcher(text);
      String how = "Range '" + text.strip() + "' is not a range: write it as A1:F100, A:F (columns), 2:100 (rows) or B2: (from B2 to the end).";
      if (!m.matches() || (m.group(1) == null && m.group(2) == null && m.group(3) == null && m.group(4) == null))
        throw new IllegalArgumentException(how);
      int c1 = m.group(1) == null ? 0 : column(m.group(1));
      int c2 = m.group(3) == null ? 16_383 : column(m.group(3));
      int r1 = m.group(2) == null ? 1 : Integer.parseInt(m.group(2));
      int r2 = m.group(4) == null ? Integer.MAX_VALUE : Integer.parseInt(m.group(4));
      if (c1 < 0 || c2 < 0 || c1 > 16_383 || c2 > 16_383 || r1 < 1 || r2 < 1 || r2 > 1_048_576 && r2 != Integer.MAX_VALUE)
        throw new IllegalArgumentException(how + " (Columns run A to XFD, rows 1 to 1,048,576.)");
      if (c2 < c1 || r2 < r1) throw new IllegalArgumentException("Range '" + text.strip() + "' ends before it starts.");
      return new Range(c1, c2, r1, r2, m.group(1) != null || m.group(3) != null);
    }
  }
}
