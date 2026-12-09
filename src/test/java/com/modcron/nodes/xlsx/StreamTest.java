// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import static org.assertj.core.api.Assertions.assertThat;

import com.modcron.node.Message;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** XLSX Read behind a stream, in a real engine: every row arrives, one message at a time. */
class StreamTest {
  @TempDir Path area;
  @TempDir Path data;
  Flows f;

  @AfterEach
  void stop() {
    if (f != null) f.close();
  }

  Flows flow(Map<String, Object> read) {
    return new Flows(area, data, null)
        .node("feed", "xlsx-test-feed", Map.of())
        .node("read", "xlsx-read", read)
        .sink("rows", 10)
        .sink("done")
        .sink("ended", 5)
        .sink("error")
        .wire("start", "out", "feed")
        .pipe("feed", "stream", "read", "in")
        .wire("read", "out", "rows")
        .wire("read", "done", "done")
        .wire("read", "ended", "ended")
        .wire("feed", "error", "error")
        .wire("read", "error", "error");
  }

  @Test
  void everyRowOfALargeSheetArrivesAsOneMessageEach() throws Exception {
    Books.sheetFile(area.resolve("big.xlsx"), 120_000);
    f = flow(Map.of());
    f.deploy();
    f.fire(Map.of("file", "files:big.xlsx"));
    Flows.awaitCount("done", 1, Duration.ofSeconds(120));
    Flows.awaitCount("rows", 120_000, Duration.ofSeconds(120));
    assertThat(Flows.count("rows")).isEqualTo(120_000);
    assertThat(Flows.Sink.LAST_NUMBER.get("rows").get()).isEqualTo(120_001);
    Message first = Flows.all("rows").getFirst();
    assertThat(first.payload().toString()).isEqualTo("{\"row\":{\"id\":1,\"name\":\"name 1\",\"amount\":0.25,\"on\":false},\"number\":2,\"sheet\":\"Data\"}");
    assertThat(Flows.all("done").getFirst().payload().get("rows").asLong()).isEqualTo(120_000);
    Flows.awaitCount("ended", 1, Duration.ofSeconds(20));
    assertThat(Flows.all("ended").getFirst().payload().get("status").asString()).isEqualTo("ended");
    assertThat(Flows.count("error")).isZero();
    // the temporary file is gone
    try (var all = Files.walk(data)) {
      assertThat(all.filter(p -> p.toString().endsWith(".tmp")).toList()).isEmpty();
    }
  }

  @Test
  void aStreamThatFailsPartWayLeavesNoRowsAfterItAndNoFile() throws Exception {
    Books.sheetFile(area.resolve("big.xlsx"), 60_000);
    f = flow(Map.of());
    f.deploy();
    Flows.Feed.failAfter = 100_000;
    f.fire(Map.of("file", "files:big.xlsx"));
    Flows.awaitCount("error", 1, Duration.ofSeconds(60));
    assertThat(Flows.count("done")).isZero();
    assertThat(Flows.count("rows")).isZero(); // the workbook never arrived whole, so no row was read
    try (var all = Files.walk(data)) {
      assertThat(all.filter(p -> p.toString().endsWith(".tmp")).toList()).isEmpty();
    }
  }

  @Test
  void aWorkbookOverTheLargestFileIsRefusedFromTheStreamInWords() throws Exception {
    Books.sheetFile(area.resolve("big.xlsx"), 60_000);
    f = flow(Map.of("largestFileMib", 1));
    f.deploy();
    f.fire(Map.of("file", "files:big.xlsx"));
    Flows.awaitCount("error", 1, Duration.ofSeconds(60));
    assertThat(Flows.all("error").getFirst().error().what()).contains("over this node's Largest file of 1.00 MiB");
    assertThat(Flows.count("rows")).isZero();
  }

  @Test
  void theSheetAndRangeAreChosenForAStream() throws Exception {
    Books.sheetFile(area.resolve("a.xlsx"), 50);
    f = flow(Map.of("sheet", "Data", "range", "A1:B6", "mostRows", 5));
    f.deploy();
    f.fire(Map.of("file", "files:a.xlsx"));
    Flows.awaitCount("done", 1, Duration.ofSeconds(30));
    Flows.awaitCount("rows", 5, Duration.ofSeconds(30));
    assertThat(Flows.count("rows")).isEqualTo(5);
    assertThat(Flows.all("rows").get(4).payload().get("row").toString()).isEqualTo("{\"id\":5,\"name\":\"name 5\"}");
  }
}
