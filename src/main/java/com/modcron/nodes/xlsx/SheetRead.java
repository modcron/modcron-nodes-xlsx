// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import com.modcron.node.MemoryLease;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.Overloaded;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.dhatim.fastexcel.reader.Cell;
import org.dhatim.fastexcel.reader.ReadableWorkbook;
import org.dhatim.fastexcel.reader.ReadingOptions;
import org.dhatim.fastexcel.reader.Row;
import org.dhatim.fastexcel.reader.Sheet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** Reads one sheet of a workbook, row by row, inside this node's limits. */
final class SheetRead {
  private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

  /** What one read is asked for. */
  record Asked(
      String sheet,
      Cells.Range range,
      boolean headerRow,
      boolean isoDates,
      boolean skipEmpty,
      long maxUnpacked,
      long maxRows,
      long maxCells,
      long reserveExtra) {}

  /** Where each row goes. A thrown exception ends the read. */
  interface Sink {
    void row(String sheet, JsonNode row, int number, long cost) throws Exception;
  }

  /** What was read. */
  record Done(String sheet, int sheetNumber, int sheets, List<String> headers, long rows, long cells, long skipped) {}

  private SheetRead() {}

  static Done read(Source src, Asked a, NodeHost<?> host, boolean wait, Sink sink) throws Exception {
    Zips.Found found = Zips.check(src.file, src.bytes, a.maxUnpacked(), src.what);
    // the shared strings the reader keeps (about five times their XML), what it parses a row in,
    // and what the caller asked to hold besides; an in-memory workbook is copied once more
    long ask =
        256 * Sizes.KIB
            + 5 * found.sharedStrings()
            + a.reserveExtra()
            + (src.bytes == null ? 0 : 2L * src.bytes.length);
    MemoryLease held;
    try {
      held = wait ? host.memory().reserve(ask, Duration.ofSeconds(30)) : host.memory().reserve(ask);
    } catch (Overloaded e) {
      throw new NodeError(
          src.what + " needs " + Sizes.bytes(ask) + " of working memory to be read (the reader keeps the workbook's shared"
              + " strings, " + Sizes.bytes(found.sharedStrings()) + " unpacked, in memory): " + e.getMessage()
              + " A workbook with fewer different texts asks for less.",
          e);
    }
    try (MemoryLease lease = held) {
      ReadingOptions opts = new ReadingOptions(true, true);
      try (ReadableWorkbook wb =
          src.file != null
              ? new ReadableWorkbook(src.file.toFile(), opts)
              : new ReadableWorkbook(new ByteArrayInputStream(src.bytes), opts)) {
        Sheet sheet = pick(wb, a.sheet(), src.what);
        return rows(wb, sheet, wb.getSheets().count(), a, src.what, sink);
      } catch (SinkFailed e) {
        throw e.inner;
      } catch (NodeError e) {
        throw e;
      } catch (IOException | RuntimeException e) {
        String why = Words.ofFile(e, "a part of the workbook is missing or not what a workbook's part should be");
        throw new NodeError(
            src.what + " could not be read as a workbook: " + why
                + ". It may be damaged, or not an .xlsx file.",
            e);
      }
    }
  }

  /** The sink's own failure, carried through the library's code unchanged. */
  private static final class SinkFailed extends RuntimeException {
    final Exception inner;

    SinkFailed(Exception inner) {
      super(null, null, false, false);
      this.inner = inner;
    }
  }

  private static Sheet pick(ReadableWorkbook wb, String want, String what) throws NodeError {
    List<Sheet> all = wb.getSheets().toList();
    if (all.isEmpty()) throw new NodeError(what + " has no sheets.");
    if (want == null || want.isBlank()) return all.get(0);
    String w = want.strip();
    for (Sheet s : all) if (s.getName().equals(w)) return s;
    if (w.matches("\\d{1,6}")) {
      int i = Integer.parseInt(w);
      if (i >= 1 && i <= all.size()) return all.get(i - 1);
    }
    StringBuilder names = new StringBuilder();
    for (int i = 0; i < Math.min(all.size(), 20); i++) names.append(i == 0 ? "" : ", ").append("'").append(all.get(i).getName()).append("'");
    if (all.size() > 20) names.append(", … ").append(all.size() - 20).append(" more");
    throw new NodeError(
        what + " has no sheet '" + w + "' (a name, or a number from 1 to " + all.size() + "). Its sheets: " + names + ".");
  }

  private static Done rows(ReadableWorkbook wb, Sheet sheet, long sheets, Asked a, String what, Sink sink)
      throws Exception {
    Cells.Range range = a.range();
    boolean date1904 = wb.isDate1904();
    List<String> headers = null;
    long rows = 0;
    long cells = 0;
    long skipped = 0;
    try (Stream<Row> stream = sheet.openStream()) {
      Iterator<Row> it = stream.iterator();
      while (it.hasNext()) {
        Row row = it.next();
        int number = row.getRowNum();
        if (number < range.firstRow()) continue;
        if (number > range.lastRow()) break;
        cells += row.getPhysicalCellCount();
        if (cells > a.maxCells())
          throw new NodeError(
              "Sheet '" + sheet.getName() + "' of " + what + " has more than " + Sizes.count(a.maxCells())
                  + " cells (counted to row " + Sizes.count(number) + "): this node's Most cells is the limit."
                  + " Raise it, or read part of the sheet with Range.");
        int last = Math.min(range.lastColumn(), row.getCellCount() - 1);
        JsonNode[] values = new JsonNode[Math.max(0, last - range.firstColumn() + 1)];
        boolean empty = true;
        int width = 0;
        for (int c = range.firstColumn(); c <= last; c++) {
          Cell cell = row.hasCell(c) ? row.getCell(c) : null;
          JsonNode v = cell == null ? JSON.nullNode() : Cells.value(cell, a.isoDates(), date1904);
          if (v.isString() && v.asString().isEmpty()) v = JSON.nullNode();
          values[c - range.firstColumn()] = v;
          if (!v.isNull()) {
            empty = false;
            width = c - range.firstColumn() + 1;
          }
        }
        if (empty) {
          if (a.skipEmpty()) {
            skipped++;
            continue;
          }
        }
        if (a.headerRow() && headers == null) {
          if (empty) continue;
          headers = names(values, width, range.firstColumn());
          continue;
        }
        if (rows >= a.maxRows())
          throw new NodeError(
              "Sheet '" + sheet.getName() + "' of " + what + " has more than " + Sizes.count(a.maxRows())
                  + " rows: this node's Most rows is the limit. Raise it, or read part of the sheet with Range.");
        JsonNode out;
        long cost = 64;
        if (headers != null) {
          ObjectNode o = JSON.objectNode();
          for (int i = 0; i < headers.size(); i++) o.set(headers.get(i), i < values.length ? values[i] : JSON.nullNode());
          for (int i = headers.size(); i < width; i++)
            if (!values[i].isNull()) o.set("column_" + Cells.letters(range.firstColumn() + i), values[i]);
          out = o;
          for (JsonNode v : values) cost += 56 + weight(v);
        } else {
          int len = range.columnsGiven() && range.lastColumn() < 16_383 ? range.lastColumn() - range.firstColumn() + 1 : width;
          ArrayNode arr = JSON.arrayNode();
          for (int i = 0; i < len; i++) arr.add(i < values.length ? values[i] : JSON.nullNode());
          out = arr;
          for (JsonNode v : arr) cost += 16 + weight(v);
        }
        rows++;
        try {
          sink.row(sheet.getName(), out, number, cost);
        } catch (Exception e) {
          throw new SinkFailed(e);
        }
      }
    }
    return new Done(sheet.getName(), sheet.getIndex() + 1, (int) sheets, headers == null ? List.of() : headers, rows, cells, skipped);
  }

  private static long weight(JsonNode v) {
    return v.isString() ? 2L * v.asString().length() + 40 : 24;
  }

  /** Column names from the header row: blank ones named after their column, repeated ones numbered. */
  private static List<String> names(JsonNode[] values, int width, int firstColumn) {
    List<String> names = new ArrayList<>(width);
    Set<String> used = new HashSet<>();
    for (int i = 0; i < width; i++) {
      JsonNode v = values[i];
      String n = v.isNull() ? "" : (v.isString() ? v.asString() : v.toString()).strip();
      if (n.isEmpty()) n = "column_" + Cells.letters(firstColumn + i);
      String base = n;
      for (int k = 2; !used.add(n); k++) n = base + "_" + k;
      names.add(n);
    }
    return names;
  }
}
