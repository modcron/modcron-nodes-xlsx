// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import com.modcron.node.Attachment;
import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.FileRef;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.Path;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import com.modcron.node.StreamHost;
import com.modcron.node.StreamIn;
import com.modcron.node.StreamNode;
import com.modcron.node.StreamOuts;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@NodeType(
    id = "xlsx-read",
    name = "XLSX Read",
    category = "data",
    icon = "file-spreadsheet",
    outputs = {"out", "done"},
    streamInputs = {"in"},
    simulateSafe = true,
    description =
        "Reads one sheet of an Excel (.xlsx) workbook, from LibreOffice or Excel, and sends its rows."
            + " The workbook comes from an attachment (File Read's default), from a file named by an"
            + " area and a path such as files:in/orders.xlsx, or as a stream (File Read, Read as:"
            + " stream, into this node's stream input), which is how a large workbook is read: its"
            + " rows are then sent one message at a time, as the flow has room, and nothing is held"
            + " but the row in hand. The first row of the Range gives the column names, so a row"
            + " becomes an object (turn Header row off to get a row as a list). Numbers are numbers,"
            + " TRUE and FALSE are booleans, dates and times are text in ISO form (2026-12-09,"
            + " 2026-12-09T13:45:00; or the number Excel keeps, with Dates: serial), an empty cell is"
            + " null, and a formula gives the value Excel last worked out. A message's workbook gives"
            + " one message per row ({row, number, sheet}, marked as Split marks its parts, so Join"
            + " puts them back) and, after them, one message on 'done' with the totals, or one message"
            + " with all rows; at most 10,000 rows (and about 4 MB) at a time: read a larger sheet as"
            + " a stream, or by Range. Refused in words, never cut short: a workbook over Largest file"
            + " or that unpacks to more than Largest unpacked size (a workbook is a zip of XML, so"
            + " this is counted as it is unpacked), a sheet over Most rows or Most cells, a file that"
            + " is not a workbook, an encrypted or old .xls workbook. External entities in the XML"
            + " are never read. It only reads, so it is safe to simulate: simulating opens no stream,"
            + " holds the workbook in memory and shows the first rows in the node log.")
public class XlsxRead implements ProcessNode<XlsxRead.Config>, StreamNode<XlsxRead.Config> {
  static final int DEFAULT_FILE_MIB = 64;
  static final int MAX_FILE_MIB = 2048;
  static final int DEFAULT_UNPACKED_MIB = 256;
  static final int MAX_UNPACKED_MIB = 4096;
  static final long DEFAULT_ROWS = 1_000_000;
  static final long DEFAULT_CELLS = 10_000_000;
  /** What a message's rows may be at most: how many, and what the inboxes would count them as. */
  static final int PAGE_ROWS = 10_000;

  static final long PAGE_COST = 4 * Sizes.MIB;
  static final int SIMULATED_ROWS = 5;

  public record Config(
      @Field(
              label = "Workbook from",
              kind = FieldKind.SELECT,
              options = {"attachment", "file"},
              defaultValue = "\"attachment\"",
              help =
                  "attachment: the message's .xlsx attachment, as File Read sends it. file: a file"
                      + " named by File. A workbook that arrives on the stream input is read whatever"
                      + " this says.")
          String source,
      @Field(
              label = "Attachment name",
              kind = FieldKind.TEXT,
              templates = true,
              showWhen = "source=attachment",
              help = "Which attachment, when the message has several. Empty: the only one.")
          String attachment,
      @Field(
              label = "File",
              kind = FieldKind.FILE,
              templates = true,
              defaultValue = "\"{{payload.file}}\"",
              showWhen = "source=file",
              help =
                  "The workbook: an area and a path, such as files:in/orders.xlsx; a whole path from"
                      + " the root where the server allows any path. The default, {{payload.file}}, is"
                      + " the file the message names (File Watch sends it as payload.file). A path"
                      + " from a message is checked when it is read."
                      + " Refused: a value from the message that brings a .. into the path, or that"
                      + " leaves the end of the path empty. {{vars.x}} and {{secrets.x}} are not"
                      + " checked. A value such as C:/a or //host/a after other text stays inside"
                      + " the folder.")
          String file,
      @Field(
              label = "Only in area",
              kind = FieldKind.TEXT,
              showWhen = "source=file",
              help =
                  "Optional: the name of one file area, such as files. A message that names a file"
                      + " in another area, or a whole path, goes to the error output. Set it when"
                      + " File is taken from a message you do not control, such as an HTTP In"
                      + " request.")
          String onlyInArea,
      @Field(
              label = "Sheet",
              kind = FieldKind.TEXT,
              templates = true,
              help =
                  "The sheet's name, or its number from 1 in the workbook's order. Empty: the first"
                      + " sheet. A sheet whose name is a number is found by its name first.")
          String sheet,
      @Field(
              label = "Range",
              kind = FieldKind.TEXT,
              templates = true,
              help =
                  "Optional: the part of the sheet to read: A1:F100, A:F (whole columns), 2:100"
                      + " (whole rows) or B2: (from B2 to the end). Empty: everything in the sheet."
                      + " With Header row on, the first row of the range is the header.")
          String range,
      @Field(
              label = "Header row",
              kind = FieldKind.BOOLEAN,
              defaultValue = "true",
              help =
                  "On: the first row (of the range) gives the column names, and each row is an"
                      + " object. A blank name becomes column_C (C being the column), and a name"
                      + " that repeats is numbered (name_2). Off: each row is a list of values.")
          Boolean headerRow,
      @Field(
              label = "Dates",
              kind = FieldKind.SELECT,
              options = {"iso", "serial"},
              defaultValue = "\"iso\"",
              help =
                  "iso: a cell with a date or time format becomes text: 2026-12-09, or"
                      + " 2026-12-09T13:45:00 when it has a time, or 13:45:00 for a time alone"
                      + " (a workbook has no time zone, so none is given). serial: the number Excel"
                      + " keeps (days since 1899-12-30, with the day's fraction).")
          String dates,
      @Field(
              label = "Skip empty rows",
              kind = FieldKind.BOOLEAN,
              defaultValue = "true",
              help = "On: a row with no value in the range sends nothing (counted in 'done' as skipped).")
          Boolean skipEmptyRows,
      @Field(
              label = "Send as",
              kind = FieldKind.SELECT,
              options = {"rows", "table"},
              defaultValue = "\"rows\"",
              help =
                  "For a message's workbook. rows: one message per row ({row, number, sheet}), then"
                      + " one on 'done' with {sheet, headers, rows, cells, skipped}. table: one"
                      + " message with {sheet, headers, rows (a list), count}. A stream always sends"
                      + " one message per row.")
          String sendAs,
      @Field(
              label = "Largest file (MB)",
              kind = FieldKind.NUMBER,
              defaultValue = "64",
              help =
                  "The largest workbook file, 1 to 2,048 MB. A bigger one is refused in words."
                      + " A workbook over 1 MB is kept in a temporary file in the plugin's data"
                      + " folder while it is read, never in memory.")
          Integer largestFileMib,
      @Field(
              label = "Largest unpacked size (MB)",
              kind = FieldKind.NUMBER,
              defaultValue = "256",
              help =
                  "What the workbook may unpack to, 1 to 4,096 MB, counted as every part is"
                      + " unpacked (a workbook is a zip of XML, and a small file can unpack to a very"
                      + " large one). A workbook over it is refused before any row is read.")
          Integer largestUnpackedMib,
      @Field(
              label = "Most rows",
              kind = FieldKind.NUMBER,
              defaultValue = "1000000",
              help = "The most rows read from the sheet (in the range), 1 to 1,048,576. More is refused in words.")
          Long mostRows,
      @Field(
              label = "Most cells",
              kind = FieldKind.NUMBER,
              defaultValue = "10000000",
              help = "The most cells the sheet may hold (in the range's rows), 1 to 100,000,000. More is refused in words.")
          Long mostCells) {}

  @Override
  public void start(NodeHost<Config> host) {
    Source.sweep(host);
  }

  // ------------------------------------------------------------ a message's workbook

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws Exception {
    Config c = host.config();
    SheetRead.Asked asked = asked(c, in, PAGE_COST);
    boolean fromFile = "file".equals(c.source());
    String[] chosen = {null};
    List<Integer> rowNumbers = new ArrayList<>();
    try (Source src = fromFile ? fromFile(in, c, host) : fromAttachment(in, c, host, chosen)) {
      String what = src.what;
      List<JsonNode> rows = new ArrayList<>();
      long[] cost = {0};
      boolean sim = host.simulating();
      SheetRead.Done done =
          SheetRead.read(
              src,
              asked,
              host,
              false,
              (sheet, row, number, c1) -> {
                if (sim && rows.size() >= SIMULATED_ROWS) return;
                if (rows.size() >= PAGE_ROWS || (cost[0] += c1) > PAGE_COST)
                  throw new NodeError(
                      "The sheet has more than one message can carry: this node sends at most "
                          + Sizes.count(PAGE_ROWS)
                          + " rows, or about "
                          + Sizes.bytes(PAGE_COST)
                          + " as the inboxes count them, from a message's workbook, and the sheet goes past that at row "
                          + Sizes.count(number)
                          + ". Nothing was sent. Read it as a stream (File Read, Read as: stream, into this node's stream input), or read part of it with Range.");
                rows.add(row);
                rowNumbers.add(number);
              });
      return result(in, c, done, rows, rowNumbers, chosen[0], what, sim, host);
    }
  }

  private Outputs result(
      Message in,
      Config c,
      SheetRead.Done done,
      List<JsonNode> rows,
      List<Integer> rowNumbers,
      String chosen,
      String what,
      boolean sim,
      NodeHost<Config> host)
      throws NodeError {
    Message base = chosen == null ? in : in.withoutAttachment(chosen);
    if (sim) {
      host.log()
          .info(
              "Simulated: sheet '"
                  + done.sheet()
                  + "' of "
                  + what
                  + ", the first "
                  + rows.size()
                  + " rows, held in memory: "
                  + rows);
    }
    ObjectNode totals = host.json().objectNode();
    totals.put("sheet", done.sheet());
    ArrayNode h = totals.putArray("headers");
    done.headers().forEach(h::add);
    if ("table".equals(c.sendAs())) {
      ArrayNode all = totals.putArray("rows");
      rows.forEach(all::add);
      totals.put("count", rows.size());
      totals.put("cells", done.cells());
      totals.put("skipped", done.skipped());
      return Outputs.to("out", base.withPayload(totals));
    }
    totals.put("rows", done.rows());
    totals.put("cells", done.cells());
    totals.put("skipped", done.skipped());
    List<Message> parts = new ArrayList<>(rows.size());
    for (int i = 0; i < rows.size(); i++) {
      ObjectNode p = host.json().objectNode();
      p.set("row", rows.get(i));
      p.put("number", rowNumbers.get(i));
      p.put("sheet", done.sheet());
      parts.add(mark(base.withPayload(p), in.id(), i, rows.size()));
    }
    Outputs o = parts.isEmpty() ? Outputs.none() : Outputs.toAll("out", parts);
    return o.and("done", base.withPayload(totals)).allOrNothing();
  }

  /** The tag Split puts on each part ({@code split:<depth>:<index>:<count>:<kind>:<group>}), so Join puts them back. */
  static Message mark(Message part, String group, int index, int count) {
    int depth = 1;
    for (String t : part.tags()) {
      if (t.startsWith("split:")) {
        String[] f = t.substring(6).split(":", 5);
        if (f.length == 5) {
          try {
            depth = Math.max(depth, Integer.parseInt(f[0]) + 1);
          } catch (NumberFormatException e) {
            // not a mark of Split's
          }
        }
      }
    }
    Set<String> tags = new LinkedHashSet<>(part.tags());
    tags.add("split:" + depth + ":" + index + ":" + count + ":array:" + group);
    return part.withTags(tags);
  }

  private Source fromAttachment(Message in, Config c, NodeHost<Config> host, String[] chosen) throws NodeError, IOException {
    String name = c.attachment() == null || c.attachment().isBlank() ? null : render(c.attachment(), in, "Attachment name");
    Attachment a;
    if (name != null) {
      a = in.attachments().get(name);
      if (a == null)
        throw new NodeError(
            "The message has no attachment '" + name + "'. It has: "
                + (in.attachments().isEmpty() ? "none" : String.join(", ", in.attachments().keySet())) + ".");
    } else if (in.attachments().size() == 1) {
      a = in.attachments().values().iterator().next();
    } else {
      throw new NodeError(
          in.attachments().isEmpty()
              ? "The message has no attachment: this node reads a workbook from an attachment (File Read sends"
                  + " one), from a file (Workbook from: file) or from a stream."
              : "The message has several attachments (" + String.join(", ", in.attachments().keySet())
                  + "): name the workbook in Attachment name.");
    }
    chosen[0] = a.name();
    long limit = limit(c);
    if (a.size() > limit) throw tooLarge("Attachment " + a.name(), a.size(), limit);
    if (host.simulating() && a.size() > Source.SIMULATED_LIMIT) throw Source.tooBigToSimulate("Attachment " + a.name(), a.size(), true);
    if (a.size() <= Source.IN_MEMORY || host.simulating()) return Source.ofBytes(a.copyBytes(), "Attachment " + a.name());
    try (InputStream s = a.openStream()) {
      return Source.from(s, limit, host, "Attachment " + a.name());
    }
  }

  private static NodeError tooLarge(String what, long size, long limit) {
    return new NodeError(
        what + " is " + Sizes.bytes(size) + ", over this node's Largest file of " + Sizes.bytes(limit)
            + ": raise the limit (at most 2,048 MB), or save a smaller workbook.");
  }

  private Source fromFile(Message in, Config c, NodeHost<Config> host) throws NodeError, IOException {
    FileRef f = file(host, c.file(), in, c.onlyInArea());
    if (!f.exists()) throw new NodeError("There is no file " + f.text() + ".");
    if (f.isDirectory()) throw new NodeError(f.text() + " is a folder, not a workbook.");
    long limit = limit(c);
    if (f.size() > limit) throw tooLarge("File " + f.text(), f.size(), limit);
    if (host.simulating() && f.size() > Source.SIMULATED_LIMIT) throw Source.tooBigToSimulate("File " + f.text(), f.size(), true);
    try (InputStream s = f.read()) {
      return Source.from(s, limit, host, "File " + f.text());
    }
  }

  static FileRef file(NodeHost<?> host, String template, Message in, String onlyArea) throws NodeError {
    if (template == null || template.isBlank())
      throw new NodeError("No file given: write it as area:path, such as files:in/orders.xlsx.");
    String text = render(template, in, "File");
    MessagePath.check("File", template, in);
    boolean whole = text.startsWith("/") || text.startsWith("\\") || text.matches("[A-Za-z]:[/\\\\].*");
    if (onlyArea != null && !onlyArea.isBlank()) {
      String only = onlyArea.strip();
      if (whole)
        throw new NodeError(
            "The file '" + text + "' is a whole path, which names no area: this node reads only in the area '"
                + only + "' (its Only in area setting).");
      int colon = text.indexOf(':');
      if (!only.equals(colon < 0 ? text : text.substring(0, colon)))
        throw new NodeError(
            "The file '" + text + "' is not in the area '" + only + "': this node reads only in that area (its Only in area setting).");
    }
    return host.files().file(text);
  }

  static String render(String template, Message in, String field) throws NodeError {
    try {
      return Path.render(template, in);
    } catch (IllegalArgumentException e) {
      throw new NodeError(field + ": " + e.getMessage(), e);
    }
  }

  // ------------------------------------------------------------ a stream

  @Override
  public void onStream(StreamIn in, StreamOuts outs, StreamHost<Config> host) throws Exception {
    Config c = host.config();
    Message origin = in.origin();
    String name = in.info() == null || in.info().name() == null || in.info().name().isBlank() ? "the stream" : "Stream " + in.info().name();
    long limit = limit(c);
    if (in.info() != null && in.info().length() > limit) throw tooLarge(name, in.info().length(), limit);
    SheetRead.Asked asked = asked(c, origin, 1 * Sizes.MIB);
    try (Source src = Source.from(in.body(), limit, host, name)) {
      long[] sent = {0};
      SheetRead.Done done =
          SheetRead.read(
              src,
              asked,
              host,
              true,
              (sheet, row, number, cost) -> {
                ObjectNode p = host.json().objectNode();
                p.set("row", row);
                p.put("number", number);
                p.put("sheet", sheet);
                host.send("out", origin.withPayload(p));
                sent[0]++;
              });
      ObjectNode totals = host.json().objectNode();
      totals.put("sheet", done.sheet());
      ArrayNode h = totals.putArray("headers");
      done.headers().forEach(h::add);
      totals.put("rows", done.rows());
      totals.put("cells", done.cells());
      totals.put("skipped", done.skipped());
      host.send("done", origin.withPayload(totals));
    }
  }

  // ------------------------------------------------------------ shared

  private static long limit(Config c) {
    return (c.largestFileMib() == null ? DEFAULT_FILE_MIB : c.largestFileMib()) * Sizes.MIB;
  }

  private static SheetRead.Asked asked(Config c, Message in, long extra) throws NodeError {
    Cells.Range range;
    try {
      range = Cells.Range.parse(c.range() == null ? null : render(c.range(), in, "Range"));
    } catch (IllegalArgumentException e) {
      throw new NodeError(e.getMessage(), e);
    }
    String sheet = c.sheet() == null ? null : render(c.sheet(), in, "Sheet");
    return new SheetRead.Asked(
        sheet,
        range,
        !Boolean.FALSE.equals(c.headerRow()),
        !"serial".equals(c.dates()),
        !Boolean.FALSE.equals(c.skipEmptyRows()),
        (c.largestUnpackedMib() == null ? DEFAULT_UNPACKED_MIB : c.largestUnpackedMib()) * Sizes.MIB,
        c.mostRows() == null ? DEFAULT_ROWS : c.mostRows(),
        c.mostCells() == null ? DEFAULT_CELLS : c.mostCells(),
        extra);
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    for (String[] t : new String[][] {{"file", c.file()}, {"sheet", c.sheet()}, {"range", c.range()}, {"attachment", c.attachment()}}) {
      if (t[1] == null) continue;
      for (String p : Path.templatePaths(t[1])) {
        try {
          Path.parse(p);
        } catch (IllegalArgumentException e) {
          problems.add(Problem.error(t[0], "Invalid path in {{" + p + "}}: " + e.getMessage()));
        }
      }
    }
    if (c.range() != null && !c.range().isBlank() && !c.range().contains("{{")) {
      try {
        Cells.Range.parse(c.range());
      } catch (IllegalArgumentException e) {
        problems.add(Problem.error("range", e.getMessage()));
      }
    }
    if (c.source() != null && !List.of("attachment", "file").contains(c.source()))
      problems.add(Problem.error("source", "Choose attachment or file."));
    if (c.dates() != null && !List.of("iso", "serial").contains(c.dates()))
      problems.add(Problem.error("dates", "Choose iso or serial."));
    if (c.sendAs() != null && !List.of("rows", "table").contains(c.sendAs()))
      problems.add(Problem.error("sendAs", "Choose rows or table."));
    if (c.largestFileMib() != null && (c.largestFileMib() < 1 || c.largestFileMib() > MAX_FILE_MIB))
      problems.add(Problem.error("largestFileMib", "Largest file is 1 to 2,048 MB."));
    if (c.largestUnpackedMib() != null && (c.largestUnpackedMib() < 1 || c.largestUnpackedMib() > MAX_UNPACKED_MIB))
      problems.add(Problem.error("largestUnpackedMib", "Largest unpacked size is 1 to 4,096 MB."));
    if (c.mostRows() != null && (c.mostRows() < 1 || c.mostRows() > 1_048_576))
      problems.add(Problem.error("mostRows", "Most rows is 1 to 1,048,576."));
    if (c.mostCells() != null && (c.mostCells() < 1 || c.mostCells() > 100_000_000L))
      problems.add(Problem.error("mostCells", "Most cells is 1 to 100,000,000."));
    boolean fromMessage = c.file() == null || c.file().isBlank() || c.file().strip().matches("\\{\\{[^{}]+}}");
    if ("file".equals(c.source()) && fromMessage && (c.onlyInArea() == null || c.onlyInArea().isBlank()) && draft != null) {
      List<String> callers = draft.outsideInputTriggersUpstream();
      if (!callers.isEmpty())
        problems.add(
            Problem.warning(
                "onlyInArea",
                "A caller of " + String.join(" or ", callers)
                    + " can choose which file this node reads, in any area this namespace may use, or anywhere on the"
                    + " machine if the server allows any path: set Only in area, or give the File a fixed folder."));
    }
    return problems;
  }
}
