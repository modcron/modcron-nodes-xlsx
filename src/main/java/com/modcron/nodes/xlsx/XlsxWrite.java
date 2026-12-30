// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.FileRef;
import com.modcron.node.MemoryLease;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.NotWhenSimulating;
import com.modcron.node.Outputs;
import com.modcron.node.Path;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import com.modcron.node.WriteMode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.dhatim.fastexcel.Workbook;
import org.dhatim.fastexcel.Worksheet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@NodeType(
    id = "xlsx-write",
    name = "XLSX Write",
    category = "data",
    icon = "file-spreadsheet",
    outputs = {"out"},
    simulateSafe = true,
    description =
        "Writes rows from the message as an Excel (.xlsx) workbook with one sheet, as an attachment"
            + " or as a file in a file area. Rows is a list of objects (the column names come from"
            + " their keys, in the order they first appear, or from Columns) or a list of lists. A"
            + " number is a number, true and false are booleans, text is text (a text that begins"
            + " with = is text, never a formula), null is an empty cell, a date or timestamp"
            + " written in ISO form (2026-12-09, 2026-12-09T13:45:00) becomes a date cell when Dates"
            + " is on, and a list or object is written as its JSON text. The first row holds the"
            + " column names, in bold and kept in view when you scroll. It sends the message on with"
            + " a summary as its payload ({name, sheet, rows, cells, size}, or {file, sheet, rows,"
            + " cells, size} for a file, so File Read and XLSX Read can follow). Refused in words, never"
            + " cut short: more than Most rows or Most cells, a workbook over Largest file, a text"
            + " longer than a cell may hold (32,767 characters), a sheet name Excel does not accept."
            + " A file is written whole and put in place at the end, so a reader never sees half of"
            + " it. Simulating writes nothing: the node log shows what it would write.")
public class XlsxWrite implements ProcessNode<XlsxWrite.Config> {
  static final int DEFAULT_ROWS = 100_000;
  static final int DEFAULT_CELLS = 200_000;
  static final int DEFAULT_FILE_MIB = 16;
  static final int MAX_CELL_TEXT = 32_767;
  static final String TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

  private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
  private static final Pattern DATE_TIME = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2})?(\\.\\d{1,9})?");
  private static final Pattern BAD_SHEET = Pattern.compile("[\\[\\]:*?/\\\\]");

  public record Config(
      @Field(
              label = "Rows",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              help =
                  "The path of the rows in the message: a list of objects or a list of lists. A"
                      + " single object is one row. The default is the payload.")
          String rows,
      @Field(
              label = "Columns",
              kind = FieldKind.LIST,
              help =
                  "Optional: the column names, in order. For objects, these keys only are written,"
                      + " in this order (a missing one is an empty cell). For lists of lists, these"
                      + " are the names in the header row. Empty: from the keys of the objects.")
          List<String> columns,
      @Field(
              label = "Header row",
              kind = FieldKind.BOOLEAN,
              defaultValue = "true",
              help =
                  "On: the first row holds the column names (for lists of lists, only when Columns"
                      + " is given). Off: data only.")
          Boolean headerRow,
      @Field(
              label = "Sheet name",
              kind = FieldKind.TEXT,
              templates = true,
              defaultValue = "\"Sheet1\"",
              help =
                  "The sheet's name: 1 to 31 characters, none of [ ] : * ? / \\ .")
          String sheet,
      @Field(
              label = "Dates",
              kind = FieldKind.BOOLEAN,
              defaultValue = "true",
              help =
                  "On: a text that is exactly an ISO date (2026-12-09) or timestamp"
                      + " (2026-12-09T13:45:00) becomes a date cell. Off: all text stays text.")
          Boolean dates,
      @Field(
              label = "Output",
              kind = FieldKind.SELECT,
              options = {"attachment", "file"},
              defaultValue = "\"attachment\"",
              help = "attachment: the workbook as an attachment of the message. file: a file in a file area.")
          String output,
      @Field(
              label = "Attachment name",
              kind = FieldKind.TEXT,
              templates = true,
              defaultValue = "\"workbook.xlsx\"",
              showWhen = "output=attachment",
              help = "The attachment's name.")
          String attachment,
      @Field(
              label = "File",
              kind = FieldKind.FILE,
              templates = true,
              showWhen = "output=file",
              help =
                  "The file to write: an area and a path, such as files:out/orders.xlsx (a whole path"
                      + " where the server allows any path). May hold {{path}} templates."
                      + " Refused: a value from the message that brings a .. into the path, or that"
                      + " leaves the end of the path empty. {{vars.x}} and {{secrets.x}} are not"
                      + " checked. A value such as C:/a or //host/a after other text stays inside"
                      + " the folder.")
          String file,
      @Field(
              label = "If the file exists",
              kind = FieldKind.SELECT,
              options = {"replace", "error"},
              defaultValue = "\"replace\"",
              showWhen = "output=file",
              help =
                  "replace: the new workbook is written beside it and moved into place, so a reader"
                      + " never sees half of it. error: an existing file goes to the error output.")
          String ifExists,
      @Field(
              label = "Most rows",
              kind = FieldKind.NUMBER,
              defaultValue = "100000",
              help = "The most rows written, 1 to 1,048,575. More is refused in words.")
          Integer mostRows,
      @Field(
              label = "Most cells",
              kind = FieldKind.NUMBER,
              defaultValue = "200000",
              help = "The most cells written, 1 to 5,000,000. More is refused in words.")
          Integer mostCells,
      @Field(
              label = "Largest file (MB)",
              kind = FieldKind.NUMBER,
              defaultValue = "16",
              help = "The largest workbook written, 1 to 256 MB. A workbook that comes out larger is refused in words.")
          Integer largestFileMib) {}

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    String sheet = XlsxRead.render(c.sheet() == null || c.sheet().isBlank() ? "Sheet1" : c.sheet(), in, "Sheet name").strip();
    String bad = sheetProblem(sheet);
    if (bad != null) throw new NodeError("Sheet name '" + sheet + "': " + bad);
    int mostRows = c.mostRows() == null ? DEFAULT_ROWS : c.mostRows();
    int mostCells = c.mostCells() == null ? DEFAULT_CELLS : c.mostCells();
    long limit = (c.largestFileMib() == null ? DEFAULT_FILE_MIB : c.largestFileMib()) * Sizes.MIB;
    Table t = table(in, c, mostRows, mostCells);
    boolean file = "file".equals(c.output());
    FileRef target = null;
    String name = null;
    if (file) {
      if (c.file() == null || c.file().isBlank())
        throw new NodeError("No file given: write it as area:path, such as files:out/orders.xlsx.");
      String path = XlsxRead.render(c.file(), in, "File");
      MessagePath.check("File", c.file(), in);
      target = host.files().file(path);
      if ("error".equals(c.ifExists()) && !host.simulating() && target.exists())
        throw new NodeError("File " + target.text() + " exists already (If the file exists: error).");
    } else {
      name = XlsxRead.render(c.attachment() == null || c.attachment().isBlank() ? "workbook.xlsx" : c.attachment(), in, "Attachment name").strip();
      if (name.isEmpty()) throw new NodeError("Attachment name is empty.");
    }
    // the rows being written, the library's strings and cells, and the bytes of the workbook
    long ask = 512 * Sizes.KIB + 64L * t.cells + (file ? 0 : 16L * t.cells);
    ObjectNode summary = host.json().objectNode();
    long size;
    try (MemoryLease lease = host.memory().reserve(ask)) {
      if (file && !host.simulating()) {
        long[] written = {0};
        try {
          target.write(
              "error".equals(c.ifExists()) ? WriteMode.CREATE_NEW : WriteMode.REPLACE,
              out -> written[0] = build(out, t, c, sheet, limit));
        } catch (NotWhenSimulating e) {
          throw e;
        }
        size = written[0];
        summary.put("file", target.text());
      } else {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream((int) Math.min(limit, 64 * Sizes.KIB));
        size = build(bytes, t, c, sheet, limit);
        if (file) {
          host.log()
              .info(
                  "Simulated: would write " + Sizes.bytes(size) + " to " + target.text() + " ("
                      + ("error".equals(c.ifExists()) ? "only if it does not exist" : "replacing any file there")
                      + "): sheet '" + sheet + "', " + Sizes.count(t.dataRows) + " rows, " + Sizes.count(t.cells)
                      + " cells. Nothing was written.");
          summary.put("file", target.text());
        } else {
          Message out = in.withPayload(summary)
              .withAttachment(lease.attachment(name, TYPE, bytes.toByteArray()));
          summary.put("name", name);
          summary.put("sheet", sheet);
          summary.put("rows", t.dataRows);
          summary.put("cells", t.cells);
          summary.put("size", size);
          return Outputs.to("out", out);
        }
      }
    }
    summary.put("sheet", sheet);
    summary.put("rows", t.dataRows);
    summary.put("cells", t.cells);
    summary.put("size", size);
    return Outputs.to("out", in.withPayload(summary));
  }

  /** The rows to write, checked against the limits. */
  private record Table(List<String> header, List<JsonNode> rows, long cells, long dataRows, boolean objects) {}

  private static Table table(Message in, Config c, int mostRows, int mostCells) throws NodeError {
    JsonNode src;
    String at = c.rows() == null || c.rows().isBlank() ? "payload" : c.rows().strip();
    try {
      src = at.equals("payload") ? in.payload() : in.valueAt(at);
    } catch (IllegalArgumentException e) {
      throw new NodeError("Rows: " + e.getMessage(), e);
    }
    if (src == null || src.isNull() || src.isMissingNode())
      throw new NodeError("There are no rows at '" + at + "' in the message.");
    List<JsonNode> rows = new ArrayList<>();
    if (src.isArray()) src.forEach(rows::add);
    else if (src.isObject()) rows.add(src);
    else throw new NodeError("The value at '" + at + "' is " + src.getNodeType().name().toLowerCase(java.util.Locale.ROOT) + ", not a list of rows: give a list of objects or a list of lists.");
    boolean headerOn = !Boolean.FALSE.equals(c.headerRow());
    boolean anyObject = false;
    for (int i = 0; i < rows.size(); i++) {
      JsonNode r = rows.get(i);
      if (r.isObject()) anyObject = true;
      else if (!r.isArray())
        throw new NodeError("Row " + Sizes.count(i + 1) + " is " + r.getNodeType().name().toLowerCase(java.util.Locale.ROOT) + ": every row is an object or a list.");
    }
    List<String> columns = c.columns() == null ? List.of() : c.columns().stream().filter(s -> s != null && !s.isBlank()).map(String::strip).toList();
    List<String> header = List.of();
    if (anyObject) {
      if (!columns.isEmpty()) header = columns;
      else {
        Set<String> keys = new LinkedHashSet<>();
        for (JsonNode r : rows) if (r.isObject()) r.propertyNames().forEach(keys::add);
        header = new ArrayList<>(keys);
      }
    } else if (!columns.isEmpty()) header = columns;
    boolean hasHeader = headerOn && !header.isEmpty() && (anyObject || !columns.isEmpty());
    long dataRows = rows.size();
    if (dataRows > mostRows)
      throw new NodeError("There are " + Sizes.count(dataRows) + " rows, over this node's Most rows of " + Sizes.count(mostRows) + ": raise it (at most 1,048,575), or write the rows in several workbooks. Nothing was written.");
    long cells = hasHeader ? header.size() : 0;
    for (JsonNode r : rows) cells += anyObject ? header.size() : r.size();
    if (cells > mostCells)
      throw new NodeError("The rows hold " + Sizes.count(cells) + " cells, over this node's Most cells of " + Sizes.count(mostCells) + ": raise it (at most 5,000,000), or write fewer rows or columns. Nothing was written.");
    return new Table(hasHeader ? header : (anyObject ? header : List.of()), rows, cells, dataRows, anyObject);
  }

  /** Writes the workbook and returns its size; refuses one over the limit while it is written. */
  private static long build(OutputStream to, Table t, Config c, String sheet, long limit)
      throws NodeError, IOException {
    boolean dates = !Boolean.FALSE.equals(c.dates());
    boolean headerOn = !Boolean.FALSE.equals(c.headerRow()) && !t.header.isEmpty();
    Counting out = new Counting(to, limit);
    try (Workbook wb = new Workbook(out, "Modcron", "1.0000")) {
      Worksheet ws = wb.newWorksheet(sheet);
      int r = 0;
      int[] width = new int[Math.max(t.header.size(), 1)];
      if (headerOn) {
        for (int i = 0; i < t.header.size(); i++) {
          String h = text(t.header.get(i), 0);
          ws.value(0, i, h);
          ws.style(0, i).bold().set();
          width[i] = h.length();
        }
        ws.freezePane(0, 1);
        r = 1;
      }
      int dataRow = 0;
      for (JsonNode row : t.rows) {
        if (t.objects) {
          for (int i = 0; i < t.header.size(); i++) put(ws, r, i, row.isObject() ? row.get(t.header.get(i)) : (i < row.size() ? row.get(i) : null), dates, dataRow);
        } else {
          for (int i = 0; i < row.size(); i++) put(ws, r, i, row.get(i), dates, dataRow);
        }
        if (dataRow < 100 && t.objects)
          for (int i = 0; i < t.header.size() && i < width.length; i++) {
            JsonNode v = row.isObject() ? row.get(t.header.get(i)) : null;
            if (v != null && !v.isNull()) width[i] = Math.max(width[i], v.isString() ? v.asString().length() : v.toString().length());
          }
        r++;
        dataRow++;
        if (dataRow % 1000 == 0) ws.flush();
      }
      if (headerOn)
        for (int i = 0; i < t.header.size(); i++) ws.width(i, Math.min(60, Math.max(8, width[i] + 2)));
    }
    return out.count;
  }

  private static void put(Worksheet ws, int r, int c, JsonNode v, boolean dates, int dataRow) throws NodeError {
    if (v == null || v.isNull() || v.isMissingNode()) return;
    if (v.isBoolean()) ws.value(r, c, v.asBoolean());
    else if (v.isIntegralNumber() && v.canConvertToLong()) ws.value(r, c, v.longValue());
    else if (v.isNumber()) ws.value(r, c, v.asDouble());
    else if (v.isString()) {
      String s = v.asString();
      if (dates && s.length() >= 10 && s.length() <= 29) {
        try {
          if (DATE.matcher(s).matches()) {
            ws.value(r, c, LocalDate.parse(s));
            ws.style(r, c).format("yyyy-mm-dd").set();
            return;
          }
          if (DATE_TIME.matcher(s).matches()) {
            ws.value(r, c, LocalDateTime.parse(s));
            ws.style(r, c).format("yyyy-mm-dd hh:mm:ss").set();
            return;
          }
        } catch (DateTimeParseException e) {
          // not a real date (2026-02-30): it stays text
        }
      }
      ws.value(r, c, text(s, dataRow));
    } else ws.value(r, c, text(v.toString(), dataRow));
  }

  private static String text(String s, int row) throws NodeError {
    if (s.length() > MAX_CELL_TEXT)
      throw new NodeError("A text of " + Sizes.count(s.length()) + " characters (row " + Sizes.count(row + 1) + ") is longer than a cell may hold, " + Sizes.count(MAX_CELL_TEXT) + ". Nothing was written.");
    return s;
  }

  /** Why Excel would not take this sheet name, or null. */
  static String sheetProblem(String s) {
    if (s.isEmpty()) return "a sheet needs a name.";
    if (s.length() > 31) return "a sheet's name is at most 31 characters, and this has " + s.length() + ".";
    if (BAD_SHEET.matcher(s).find()) return "a sheet's name may not hold any of [ ] : * ? / \\";
    if (s.startsWith("'") || s.endsWith("'")) return "a sheet's name may not begin or end with an apostrophe.";
    if (s.equalsIgnoreCase("History")) return "Excel keeps the name History for itself.";
    return null;
  }

  /** Counts what passes and refuses a workbook over the limit. */
  private static final class Counting extends OutputStream {
    private final OutputStream to;
    private final long limit;
    long count;

    Counting(OutputStream to, long limit) {
      this.to = to;
      this.limit = limit;
    }

    private void room(long n) throws IOException {
      count += n;
      if (count > limit)
        throw new IOException(new NodeError("The workbook is over this node's Largest file of " + Sizes.bytes(limit) + " (counted as it is written): raise it (at most 256 MB), or write fewer rows. Nothing was written."));
    }

    @Override
    public void write(int b) throws IOException {
      room(1);
      to.write(b);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      room(len);
      to.write(b, off, len);
    }

    @Override
    public void flush() throws IOException {
      to.flush();
    }

    @Override
    public void close() throws IOException {
      to.flush();
    }
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    for (String[] t : new String[][] {{"file", c.file()}, {"sheet", c.sheet()}, {"attachment", c.attachment()}}) {
      if (t[1] == null) continue;
      for (String p : Path.templatePaths(t[1])) {
        try {
          Path.parse(p);
        } catch (IllegalArgumentException e) {
          problems.add(Problem.error(t[0], "Invalid path in {{" + p + "}}: " + e.getMessage()));
        }
      }
    }
    if (c.rows() != null && !c.rows().isBlank() && !c.rows().strip().equals("payload")) {
      try {
        Path.parse(c.rows().strip());
      } catch (IllegalArgumentException e) {
        problems.add(Problem.error("rows", "Rows is not a path: " + e.getMessage()));
      }
    }
    if (c.sheet() != null && !c.sheet().contains("{{")) {
      String bad = sheetProblem(c.sheet().strip());
      if (bad != null) problems.add(Problem.error("sheet", "Sheet name: " + bad));
    }
    if (c.output() != null && !List.of("attachment", "file").contains(c.output()))
      problems.add(Problem.error("output", "Choose attachment or file."));
    if ("file".equals(c.output()) && (c.file() == null || c.file().isBlank()))
      problems.add(Problem.error("file", "Name the file to write, such as files:out/orders.xlsx."));
    if (c.ifExists() != null && !List.of("replace", "error").contains(c.ifExists()))
      problems.add(Problem.error("ifExists", "Choose replace or error."));
    if (c.mostRows() != null && (c.mostRows() < 1 || c.mostRows() > 1_048_575))
      problems.add(Problem.error("mostRows", "Most rows is 1 to 1,048,575."));
    if (c.mostCells() != null && (c.mostCells() < 1 || c.mostCells() > 5_000_000))
      problems.add(Problem.error("mostCells", "Most cells is 1 to 5,000,000."));
    if (c.largestFileMib() != null && (c.largestFileMib() < 1 || c.largestFileMib() > 256))
      problems.add(Problem.error("largestFileMib", "Largest file is 1 to 256 MB."));
    return problems;
  }
}
