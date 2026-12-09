// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The 128 MB rule: a large sheet streamed through XLSX Read, two flows at once, in a JVM that exits on any out-of-memory. */
class SmallHeapTest {
  static final int HEAP_MIB = 128;
  @TempDir Path area;
  @TempDir Path data;

  @Test
  void aLargeSheetStreamsTwiceAtOnceAtTheSmallestHeap() throws Exception {
    int rows = Integer.getInteger("xlsx.rows", 1_000_000);
    Books.sheetFile(area.resolve("large.xlsx"), rows);
    System.out.println("large.xlsx: " + Sizes.bytes(Files.size(area.resolve("large.xlsx"))));
    List<String> cmd =
        List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx" + HEAP_MIB + "m",
            "-XX:+ExitOnOutOfMemoryError",
            "-cp",
            System.getProperty("java.class.path"),
            SmallHeapMain.class.getName(),
            area.toString(),
            data.toString(),
            "large.xlsx",
            String.valueOf(rows),
            String.valueOf(HEAP_MIB));
    Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
    String out = new String(p.getInputStream().readAllBytes());
    assertThat(p.waitFor(15, TimeUnit.MINUTES)).isTrue();
    System.out.println(out);
    assertThat(p.exitValue()).as("the JVM must not exit on its own: " + out).isZero();
    assertThat(out).contains("rows a: " + rows).contains("rows b: " + rows).contains("errors: 0").contains("finished");
  }

  @Test
  void aTableOfSharedStringsTooLargeForTheServerIsRefusedInWordsNotByAnExit() throws Exception {
    Books.uniqueStrings(area.resolve("words.xlsx"), 600_000);
    Process p =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx" + HEAP_MIB + "m",
                "-XX:+ExitOnOutOfMemoryError",
                "-cp",
                System.getProperty("java.class.path"),
                SmallHeapMain.class.getName(),
                area.toString(),
                data.toString(),
                "words.xlsx",
                "600000",
                String.valueOf(HEAP_MIB),
                "refusal")
            .redirectErrorStream(true)
            .start();
    String out = new String(p.getInputStream().readAllBytes());
    assertThat(p.waitFor(15, TimeUnit.MINUTES)).isTrue();
    System.out.println(out);
    assertThat(p.exitValue()).as("the JVM must not exit on its own: " + out).isZero();
    assertThat(out).contains("errors: 2").contains("finished").containsPattern("error: .*working memory");
  }
}
