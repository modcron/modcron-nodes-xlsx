// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import com.modcron.testing.NodeHarness;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** XLSX Read on a message's workbook: real files from Excel and LibreOffice, and refusals in words. */
class ReadTest {
  @TempDir Path data;
  @TempDir Path area;

  NodeHarness harness(Map<String, Object> config) {
    return NodeHarness.of(XlsxRead.class).config(config).pluginData(data).fileArea("files", area).smallestServer().start();
  }

  Message send(NodeHarness h, byte[] book) {
    h.send(h.message("{}").withAttachment("book.xlsx", "application/octet-stream", book));
    return null;
  }

  String error(NodeHarness h) {
    return h.nextError().error().what();
  }

  @Test
  void libreOfficeFileGivesTypedRows() throws Exception {
    try (NodeHarness h = harness(Map.of("sendAs", "table"))) {
      send(h, Books.fixture("simple"));
      var p = h.next("out").payload();
      assertThat(p.get("sheet").asString()).isEqualTo("Feuil1");
      var first = p.get("rows").get(0);
      assertThat(first.get("Lorem").asString()).isEqualTo("ipsum");
      assertThat(first.get("1").isIntegralNumber()).isTrue();
      assertThat(first.get("1").asLong()).isEqualTo(2);
      assertThat(first.get("2018-01-01").asString()).isEqualTo("2018-01-02"); // a date cell
      assertThat(first.get("true").isBoolean()).isTrue();
    }
  }

  @Test
  void excelFileWithBlankRowsAndHebrewText() throws Exception {
    try (NodeHarness h = harness(Map.of("sendAs", "table"))) {
      send(h, Books.fixture("text_and_numbers"));
      var p = h.next("out").payload();
      assertThat(p.get("headers").toString()).isEqualTo("[\"English\",\"Hello\",\"World\"]");
      assertThat(p.get("rows").get(0).get("Hello").asString()).isEqualTo("שלום");
      assertThat(p.get("rows").get(1).get("Hello").asDouble()).isEqualTo(13.37);
      assertThat(p.get("skipped").asLong()).isEqualTo(2);
    }
  }

  @Test
  void datesAreIsoTextOrTheSerialNumber() throws Exception {
    try (NodeHarness h = harness(Map.of("sendAs", "table"))) {
      send(h, Books.fixture("dates"));
      var row = h.next("out").payload().get("rows").get(0);
      assertThat(row.get("2016-08-01").asString()).isEqualTo("2016-08-01");
      assertThat(row.get("2016-09-30").asString()).isEqualTo("2016-09-30T01:00:00");
    }
    try (NodeHarness h = harness(Map.of("sendAs", "table", "dates", "serial"))) {
      send(h, Books.fixture("dates"));
      var row = h.next("out").payload().get("rows").get(0);
      assertThat(row.get("42583").isNumber()).isTrue();
      assertThat(row.get("42583").asLong()).isEqualTo(42583);
    }
  }

  @Test
  void errorCellsAndFormulaResults() throws Exception {
    try (NodeHarness h = harness(Map.of("sendAs", "table"))) {
      send(h, Books.fixture("formulae_test_simple"));
      var rows = h.next("out").payload().get("rows");
      assertThat(rows.get(0).get("1").asLong()).isEqualTo(2); // the value Excel last worked out
      assertThat(rows.get(4).get("1").asString()).isEqualTo("#VALUE!");
    }
  }

  @Test
  void aSheetByNameByNumberAndWhenThereIsNone() throws Exception {
    try (NodeHarness h = harness(Map.of("sendAs", "table", "sheet", "2"))) {
      send(h, Books.fixture("mixed_sheets"));
      assertThat(h.next("out").payload().get("sheet").asString()).isNotEqualTo("survey");
    }
    try (NodeHarness h = harness(Map.of("sendAs", "table", "sheet", "survey"))) {
      send(h, Books.fixture("mixed_sheets"));
      assertThat(h.next("out").payload().get("sheet").asString()).isEqualTo("survey");
    }
    try (NodeHarness h = harness(Map.of("sheet", "Nope"))) {
      send(h, Books.fixture("mixed_sheets"));
      assertThat(error(h)).contains("has no sheet 'Nope'").contains("Its sheets: 'survey'");
    }
  }

  @Test
  void aRangeAndNoHeaderGiveLists() throws Exception {
    try (NodeHarness h = harness(Map.of("sendAs", "table", "headerRow", false, "range", "A2:B3"))) {
      send(h, Books.sheet(10));
      var rows = h.next("out").payload().get("rows");
      assertThat(rows.toString()).isEqualTo("[[1,\"name 1\"],[2,\"name 2\"]]");
    }
    try (NodeHarness h = harness(Map.of("sendAs", "table", "range", "B:C"))) {
      send(h, Books.sheet(3));
      var p = h.next("out").payload();
      assertThat(p.get("headers").toString()).isEqualTo("[\"name\",\"amount\"]");
      assertThat(p.get("rows").get(2).toString()).isEqualTo("{\"name\":\"name 3\",\"amount\":0.75}");
    }
  }

  @Test
  void rowsAreMessagesMarkedAsSplitMarksThemWithTotalsOnDone() throws Exception {
    try (NodeHarness h = harness(Map.of())) {
      send(h, Books.sheet(3));
      List<Message> rows = List.of(h.next("out"), h.next("out"), h.next("out"));
      assertThat(rows.get(1).payload().get("row").get("name").asString()).isEqualTo("name 2");
      assertThat(rows.get(1).payload().get("number").asInt()).isEqualTo(3);
      assertThat(rows.get(1).tags()).anyMatch(t -> t.matches("split:1:1:3:array:.+"));
      assertThat(rows.get(1).attachments()).isEmpty();
      var done = h.next("done").payload();
      assertThat(done.get("rows").asInt()).isEqualTo(3);
      assertThat(done.get("cells").asInt()).isEqualTo(16);
    }
  }

  /** A name from the message led to a workbook in another folder of the area. */
  @Test
  void aValueThatBringsDotsOrLeavesTheNameEmptyIsRefused() throws Exception {
    Files.write(area.resolve("a.xlsx"), Books.sheet(2));
    try (NodeHarness h = harness(Map.of("source", "file", "file", "files:in/{{payload.f}}", "sendAs", "table"))) {
      h.send("{\"f\":\"../a.xlsx\"}");
      assertThat(error(h)).startsWith("File is refused: the value of {{payload.f}} ").contains("brings a \"..\"");
      h.send("{\"f\":\"\"}");
      assertThat(error(h)).contains("leaves the end of the path empty");
    }
    try (NodeHarness h = harness(Map.of("source", "file", "sendAs", "table"))) { // the default, {{payload.file}}
      h.send("{\"file\":\"files:in/../a.xlsx\"}");
      assertThat(error(h)).contains("brings a \"..\"");
      h.send("{\"file\":\"files:a.xlsx\"}");
      assertThat(h.next("out").payload().get("count").asInt()).isEqualTo(2);
    }
  }

  @Test
  void aFileInAnAreaIsReadWhenAskedFor() throws Exception {
    Files.write(area.resolve("a.xlsx"), Books.sheet(2));
    try (NodeHarness h = harness(Map.of("source", "file", "file", "files:a.xlsx", "sendAs", "table"))) {
      h.send("{}");
      assertThat(h.next("out").payload().get("count").asInt()).isEqualTo(2);
    }
    try (NodeHarness h = harness(Map.of("source", "file", "file", "files:{{payload.f}}", "onlyInArea", "other"))) {
      h.send("{\"f\":\"a.xlsx\"}");
      assertThat(error(h)).contains("is not in the area 'other'");
    }
    try (NodeHarness h = harness(Map.of("source", "file", "file", "files:gone.xlsx"))) {
      h.send("{}");
      assertThat(error(h)).contains("There is no file files:gone.xlsx");
    }
  }

  @Test
  void aLargeSheetInAMessageIsRefusedWholeInWords() throws Exception {
    try (NodeHarness h = harness(Map.of())) {
      send(h, Books.sheet(10_001));
      assertThat(error(h)).contains("more than one message can carry").contains("Nothing was sent").contains("stream");
      h.expectNothing(Duration.ofMillis(200));
    }
  }

  @Test
  void rowAndCellLimitsAreRefusedInWords() throws Exception {
    try (NodeHarness h = harness(Map.of("mostRows", 5))) {
      send(h, Books.sheet(10));
      assertThat(error(h)).contains("has more than 5 rows").contains("Most rows");
    }
    try (NodeHarness h = harness(Map.of("mostCells", 20))) {
      send(h, Books.sheet(10));
      assertThat(error(h)).contains("more than 20 cells").contains("Most cells");
    }
  }

  @Test
  void aWorkbookThatUnpacksToTooMuchIsRefusedBeforeAnyRowIsRead() throws Exception {
    byte[] big = Books.unpacksTo(40);
    assertThat(big.length).isLessThan(1_000_000);
    try (NodeHarness h = harness(Map.of("largestUnpackedMib", 8))) {
      send(h, big);
      assertThat(error(h)).contains("unpacks to more than 8.00 MB").contains("Largest unpacked size");
      h.expectNothing(Duration.ofMillis(200));
    }
  }

  @Test
  void aFileOverTheLargestFileIsRefused() throws Exception {
    try (NodeHarness h = harness(Map.of("largestFileMib", 1))) {
      send(h, new byte[3 * 1024 * 1024]);
      assertThat(error(h)).contains("over this node's Largest file of 1.00 MB");
    }
  }

  @Test
  void whatIsNotAWorkbookIsSaidSo() throws Exception {
    try (NodeHarness h = harness(Map.of())) {
      send(h, "just text".getBytes());
      assertThat(error(h)).contains("not a readable .xlsx workbook");
      send(h, Books.plainZip());
      assertThat(error(h)).contains("not an .xlsx workbook").contains("xl/workbook.xml");
      send(h, new byte[] {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1, 0, 0, 0, 0});
      assertThat(error(h)).contains("not a readable .xlsx workbook");
    }
  }

  @Test
  void theAttachmentIsFoundByNameOrOnlyOne() throws Exception {
    try (NodeHarness h = harness(Map.of("sendAs", "table", "attachment", "b.xlsx"))) {
      h.send(h.message("{}").withAttachment("a.xlsx", "x/y", Books.sheet(1)).withAttachment("b.xlsx", "x/y", Books.sheet(2)));
      assertThat(h.next("out").payload().get("count").asInt()).isEqualTo(2);
    }
    try (NodeHarness h = harness(Map.of())) {
      h.send("{}");
      assertThat(error(h)).contains("The message has no attachment");
      h.send(h.message("{}").withAttachment("a", "x/y", Books.sheet(1)).withAttachment("b", "x/y", Books.sheet(1)));
      assertThat(error(h)).contains("several attachments");
    }
  }

  @Test
  void externalEntitiesStayOff() throws Exception {
    Path secret = area.resolve("secret.txt");
    Files.writeString(secret, "TOP-SECRET-VALUE");
    byte[] book = Books.withEntity(Books.sheet(2), secret);
    try (NodeHarness h = harness(Map.of("sendAs", "table"))) {
      send(h, book);
      Message m = h.poll("out", Duration.ofSeconds(10));
      String seen = m != null ? m.payload().toString() : h.nextError().error().what();
      assertThat(seen).doesNotContain("TOP-SECRET-VALUE");
      assertThat(seen).contains("entity"); // refused in words, not read
    }
  }

  @Test
  void aBigWorkbookIsKeptInATemporaryFileThatIsGoneAfter() throws Exception {
    try (NodeHarness h = harness(Map.of("sendAs", "table", "mostRows", 100_000))) {
      byte[] book = Books.sheet(60_000);
      assertThat(book.length).isGreaterThan(Source.IN_MEMORY);
      send(h, book);
      assertThat(error(h)).contains("more than one message can carry");
      try (var all = Files.walk(data)) {
        var found = all.toList();
        assertThat(found).anyMatch(p -> p.getFileName().toString().equals("xlsx-read")); // the file was made ...
        assertThat(found).noneMatch(p -> p.getFileName().toString().endsWith(".tmp")); // ... and removed
      }
    }
  }

  @Test
  void simulatingShowsTheFirstRowsAndWritesNothing() throws Exception {
    try (NodeHarness h = NodeHarness.of(XlsxRead.class).config(Map.of("sendAs", "table")).simulating(true).pluginData(data).start()) {
      send(h, Books.sheet(50));
      assertThat(h.next("out").payload().get("count").asInt()).isEqualTo(5);
      assertThat(h.logLines().toString()).contains("Simulated: sheet 'Data'");
    }
  }

  @Test
  void theDraftCheckSaysWhatIsWrong() throws Exception {
    var problems = new XlsxRead().validate(
        com.modcron.node.Configs.build(XlsxRead.Config.class, Map.of("range", "ZZZZ9:A1", "largestFileMib", 5000, "mostRows", 0)), null);
    assertThat(problems.stream().map(p -> p.field() + ": " + p.message()).toList())
        .anyMatch(s -> s.startsWith("range"))
        .anyMatch(s -> s.startsWith("largestFileMib"))
        .anyMatch(s -> s.startsWith("mostRows"));
  }

  @Test
  void simulatingAWorkbookOverWhatItHoldsInMemoryIsRefusedBeforeItIsRead() throws Exception {
    java.util.Random r = new java.util.Random(7);
    byte[] big = new byte[6 * 1024 * 1024];
    r.nextBytes(big);
    Files.write(area.resolve("big.xlsx"), big);
    try (NodeHarness h = NodeHarness.of(XlsxRead.class).config(Map.of()).simulating(true).pluginData(data).smallestServer().start()) {
      send(h, big);
      assertThat(error(h)).contains("a simulation holds the workbook in memory").contains("4.00 MB").contains("Nothing was read");
    }
    try (NodeHarness h = NodeHarness.of(XlsxRead.class).config(Map.of("source", "file", "file", "files:big.xlsx")).fileArea("files", area).simulating(true).pluginData(data).smallestServer().start()) {
      h.send("{}");
      assertThat(error(h)).contains("a simulation holds the workbook in memory");
    }
  }

  @Test
  void aDamagedWorkbookIsDescribedWithoutTheLibrariesWords() throws Exception {
    try (NodeHarness h = harness(Map.of())) {
      send(h, "just text, not a zip file at all".getBytes());
      String notZip = error(h);
      assertThat(notZip).contains("it is not a zip file, or it is damaged.").doesNotContain("Channel").doesNotContain("null");
      byte[] whole = Books.sheet(500);
      send(h, java.util.Arrays.copyOf(whole, whole.length / 2)); // a workbook cut short
      String cut = error(h);
      assertThat(cut).contains("not a zip file, or it is damaged").doesNotContain("null").doesNotContain("Channel").doesNotContain("Exception");
      // a zip with a workbook whose sheet part is junk
      byte[] good = Books.sheet(3);
      java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
      Path tmp = Files.createTempFile("w", ".xlsx");
      Files.write(tmp, good);
      try (var z = new java.util.zip.ZipFile(tmp.toFile()); var o = new java.util.zip.ZipOutputStream(b)) {
        for (var en = z.entries(); en.hasMoreElements(); ) {
          var e = en.nextElement();
          o.putNextEntry(new java.util.zip.ZipEntry(e.getName()));
          if (e.getName().equals("xl/worksheets/sheet1.xml")) o.write("<<< junk".getBytes());
          else if (e.getName().equals("xl/styles.xml")) { /* a part missing its content */ }
          else z.getInputStream(e).transferTo(o);
          o.closeEntry();
        }
      } finally {
        Files.deleteIfExists(tmp);
      }
      send(h, b.toByteArray());
      String junk = error(h);
      assertThat(junk).contains("could not be read as a workbook").doesNotContain("null").doesNotContain("java.").doesNotContain("Exception");
    }
  }
}
