// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** XLSX Write, checked by reading its workbooks back with XLSX Read. */
class WriteTest {
  static final JsonMapper JSON = JsonMapper.builder().build();
  @TempDir Path data;
  @TempDir Path area;

  NodeHarness writer(Map<String, Object> config) {
    return NodeHarness.of(XlsxWrite.class).config(config).pluginData(data).fileArea("files", area).smallestServer().start();
  }

  /** What XLSX Read says the workbook holds. */
  JsonNode readBack(byte[] book, Map<String, Object> config) throws Exception {
    java.util.Map<String, Object> c = new java.util.HashMap<>(Map.of("sendAs", "table"));
    c.putAll(config);
    try (NodeHarness h = NodeHarness.of(XlsxRead.class).config(c).pluginData(data).smallestServer().start()) {
      h.send(h.message("{}").withAttachment("b.xlsx", "x/y", book));
      return h.next("out").payload();
    }
  }

  @Test
  void rowsRoundTripWithTheirTypes() throws Exception {
    String rows = "[{\"id\":1,\"name\":\"Ann\",\"paid\":true,\"amount\":12.5,\"day\":\"2026-12-09\",\"at\":\"2026-12-09T13:45:00\",\"note\":null,\"tags\":[\"a\",\"b\"]},"
        + "{\"id\":2,\"name\":\"=SUM(A1)\",\"paid\":false,\"amount\":-3,\"day\":\"2026-02-30\",\"at\":\"x\",\"note\":\"hi\"}]";
    try (NodeHarness h = writer(Map.of("sheet", "Orders"))) {
      h.send(rows);
      Message out = h.next("out");
      assertThat(out.payload().get("rows").asInt()).isEqualTo(2);
      assertThat(out.payload().get("name").asString()).isEqualTo("workbook.xlsx");
      var book = out.attachments().get("workbook.xlsx");
      assertThat(book.contentType()).contains("spreadsheetml.sheet");
      var back = readBack(book.copyBytes(), Map.of());
      assertThat(back.get("sheet").asString()).isEqualTo("Orders");
      assertThat(back.get("headers").toString()).isEqualTo("[\"id\",\"name\",\"paid\",\"amount\",\"day\",\"at\",\"note\",\"tags\"]");
      var a = back.get("rows").get(0);
      assertThat(a.get("id").asLong()).isEqualTo(1);
      assertThat(a.get("paid").asBoolean()).isTrue();
      assertThat(a.get("amount").asDouble()).isEqualTo(12.5);
      assertThat(a.get("day").asString()).isEqualTo("2026-12-09"); // a date cell
      assertThat(a.get("at").asString()).isEqualTo("2026-12-09T13:45:00");
      assertThat(a.get("note").isNull()).isTrue();
      assertThat(a.get("tags").asString()).isEqualTo("[\"a\",\"b\"]");
      var b = back.get("rows").get(1);
      assertThat(b.get("name").asString()).isEqualTo("=SUM(A1)"); // text, never a formula
      assertThat(b.get("paid").asBoolean()).isFalse();
      assertThat(b.get("day").asString()).isEqualTo("2026-02-30"); // not a real date: stays text
    }
  }

  @Test
  void datesOffKeepsTextAsText() throws Exception {
    try (NodeHarness h = writer(Map.of("dates", false))) {
      h.send("[{\"day\":\"2026-12-09\"}]");
      var back = readBack(h.next("out").attachments().get("workbook.xlsx").copyBytes(), Map.of("dates", "serial"));
      assertThat(back.get("rows").get(0).get("day").asString()).isEqualTo("2026-12-09");
    }
  }

  @Test
  void listsOfListsWithColumnsAndWithout() throws Exception {
    try (NodeHarness h = writer(Map.of("columns", java.util.List.of("a", "b")))) {
      h.send("[[1,\"x\"],[2,\"y\"]]");
      var back = readBack(h.next("out").attachments().get("workbook.xlsx").copyBytes(), Map.of());
      assertThat(back.get("rows").toString()).isEqualTo("[{\"a\":1,\"b\":\"x\"},{\"a\":2,\"b\":\"y\"}]");
    }
    try (NodeHarness h = writer(Map.of())) {
      h.send("[[1,\"x\"],[2,\"y\"]]");
      var back = readBack(h.next("out").attachments().get("workbook.xlsx").copyBytes(), Map.of("headerRow", false));
      assertThat(back.get("rows").toString()).isEqualTo("[[1,\"x\"],[2,\"y\"]]");
    }
  }

  @Test
  void columnsChooseAndOrderTheKeys() throws Exception {
    try (NodeHarness h = writer(Map.of("columns", java.util.List.of("b", "zzz", "a"), "rows", "payload.items"))) {
      h.send("{\"items\":[{\"a\":1,\"b\":2,\"c\":3}]}");
      var back = readBack(h.next("out").attachments().get("workbook.xlsx").copyBytes(), Map.of());
      assertThat(back.get("headers").toString()).isEqualTo("[\"b\",\"zzz\",\"a\"]");
      assertThat(back.get("rows").get(0).toString()).isEqualTo("{\"b\":2,\"zzz\":null,\"a\":1}");
    }
  }

  @Test
  void aFileIsWrittenWholeAndReplacesTheOldOne() throws Exception {
    try (NodeHarness h = writer(Map.of("output", "file", "file", "files:out/{{payload.n}}.xlsx"))) {
      h.send("{\"n\":\"a\"}"); // one object is one row
      var out = h.next("out");
      assertThat(out.payload().get("file").asString()).isEqualTo("files:out/a.xlsx");
      assertThat(out.attachments()).isEmpty();
      assertThat(Files.size(area.resolve("out/a.xlsx"))).isEqualTo(out.payload().get("size").asLong());
      assertThat(readBack(Files.readAllBytes(area.resolve("out/a.xlsx")), Map.of()).get("rows").get(0).get("n").asString()).isEqualTo("a");
    }
    try (NodeHarness h = writer(Map.of("output", "file", "file", "files:out/a.xlsx", "ifExists", "error"))) {
      h.send("[{\"x\":1}]");
      assertThat(h.nextError().error().what()).contains("exists already");
    }
  }

  /** A name from the message led the workbook to another folder of the area, or to a file called as the folder. */
  @Test
  void aValueThatBringsDotsOrLeavesTheNameEmptyIsRefused() throws Exception {
    try (NodeHarness h = writer(Map.of("output", "file", "file", "files:out/{{payload.n}}"))) {
      h.send("{\"n\":\"../a.xlsx\"}");
      assertThat(h.nextError().error().what()).startsWith("File is refused: the value of {{payload.n}} ").contains("brings a \"..\"");
      for (String empty : java.util.List.of("", ".")) {
        h.send("{\"n\":\"" + empty + "\"}");
        assertThat(h.nextError().error().what()).startsWith("File is refused: ").contains("leaves the end of the path empty");
      }
      assertThat(area).isEmptyDirectory();
      h.send("{\"n\":\"//host/a.xlsx\"}"); // inside the folder, as plain parts
      assertThat(h.next("out").payload().get("file").asString()).isEqualTo("files:out/host/a.xlsx");
    }
    try (NodeHarness h = writer(Map.of("output", "file", "file", "files:out/../{{payload.n}}"))) {
      h.send("{\"n\":\"b.xlsx\"}"); // typed by the author
      assertThat(h.next("out").payload().get("file").asString()).isEqualTo("files:b.xlsx");
    }
  }

  @Test
  void simulatingWritesNothingAndSaysWhatItWould() throws Exception {
    try (NodeHarness h = NodeHarness.of(XlsxWrite.class).config(Map.of("output", "file", "file", "files:sim.xlsx")).simulating(true).fileArea("files", area).start()) {
      h.send("[{\"x\":1}]");
      h.next("out");
      assertThat(Files.exists(area.resolve("sim.xlsx"))).isFalse();
      assertThat(h.logLines().toString()).contains("Simulated: would write").contains("files:sim.xlsx");
    }
  }

  @Test
  void limitsAndBadInputAreRefusedInWords() throws Exception {
    try (NodeHarness h = writer(Map.of("mostRows", 2))) {
      h.send("[{\"a\":1},{\"a\":2},{\"a\":3}]");
      assertThat(h.nextError().error().what()).contains("3 rows, over this node's Most rows of 2").contains("Nothing was written");
    }
    try (NodeHarness h = writer(Map.of("mostCells", 3))) {
      h.send("[{\"a\":1,\"b\":2},{\"a\":2,\"b\":3}]");
      assertThat(h.nextError().error().what()).contains("cells, over this node's Most cells of 3");
    }
    try (NodeHarness h = writer(Map.of())) {
      h.send("[{\"a\":\"" + "x".repeat(40_000) + "\"}]");
      assertThat(h.nextError().error().what()).contains("longer than a cell may hold");
      h.send("[1,2]");
      assertThat(h.nextError().error().what()).contains("Row 1 is number");
      h.send("\"text\"");
      assertThat(h.nextError().error().what()).contains("not a list of rows");
    }
    try (NodeHarness h = writer(Map.of("sheet", "{{payload.s}}"))) {
      h.send("{\"s\":\"a/b\"}");
      assertThat(h.nextError().error().what()).contains("Sheet name 'a/b'");
    }
    assertThat(new XlsxWrite().validate(com.modcron.node.Configs.build(XlsxWrite.Config.class, Map.of("sheet", "a/b")), null))
        .anyMatch(p -> p.field().equals("sheet"));
    try (NodeHarness h = NodeHarness.of(XlsxWrite.class).config(Map.of("largestFileMib", 1)).start()) {
      java.util.StringJoiner j = new java.util.StringJoiner(",", "[", "]");
      java.util.Random r = new java.util.Random(1);
      for (int i = 0; i < 90_000; i++) j.add("{\"a\":\"" + Long.toHexString(r.nextLong()) + Long.toHexString(r.nextLong()) + "\"}");
      h.send(j.toString());
      assertThat(h.nextError().error().what()).contains("over this node's Largest file of 1.00 MB");
    }
  }

  @Test
  void aLargeWriteIsWholeOrRefusedAtTheSmallestServer() throws Exception {
    try (NodeHarness h = writer(Map.of("mostRows", 50_000))) {
      java.util.StringJoiner j = new java.util.StringJoiner(",", "[", "]");
      for (int i = 0; i < 20_000; i++) j.add("{\"id\":" + i + ",\"name\":\"name " + i % 300 + "\",\"v\":" + i * 0.5 + "}");
      h.send(j.toString());
      var out = h.next("out");
      assertThat(out.payload().get("rows").asInt()).isEqualTo(20_000);
      var tail = readBack(out.attachments().get("workbook.xlsx").copyBytes(), Map.of("range", "A19999:C20001", "headerRow", false));
      assertThat(tail.get("rows").get(2).toString()).isEqualTo("[19999,\"name 199\",9999.5]");
    }
  }
}
