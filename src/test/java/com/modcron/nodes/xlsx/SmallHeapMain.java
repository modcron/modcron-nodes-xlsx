// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

/**
 * Run by {@link SmallHeapTest} in a JVM of its own at a 128 MB heap, with the working memory a server
 * of that heap has: two flows at once, each streaming the same large workbook into XLSX Read. Prints
 * how many rows each flow got, and how many errors, then "finished".
 */
public final class SmallHeapMain {
  public static void main(String[] args) throws Exception {
    Path area = Path.of(args[0]);
    Path data = Path.of(args[1]);
    String file = args[2];
    long rows = Long.parseLong(args[3]);
    long heapMib = Long.parseLong(args[4]);
    boolean refusal = args.length > 5 && args[5].equals("refusal");
    Flows f =
        new Flows(area, data, b -> b.workBytes(heapMib << 17, heapMib << 17))
            .node("feed-a", "xlsx-test-feed", Map.of())
            .node("read-a", "xlsx-read", Map.of())
            .node("feed-b", "xlsx-test-feed", Map.of())
            .node("read-b", "xlsx-read", Map.of())
            .sink("rows-a", 0)
            .sink("rows-b", 0)
            .sink("done-a", 1)
            .sink("done-b", 1)
            .sink("error", 5)
            .wire("start", "out", "feed-a")
            .wire("start", "out", "feed-b")
            .pipe("feed-a", "stream", "read-a", "in")
            .pipe("feed-b", "stream", "read-b", "in")
            .wire("read-a", "out", "rows-a")
            .wire("read-b", "out", "rows-b")
            .wire("read-a", "done", "done-a")
            .wire("read-b", "done", "done-b")
            .wire("read-a", "error", "error")
            .wire("read-b", "error", "error")
            .wire("feed-a", "error", "error")
            .wire("feed-b", "error", "error");
    f.deploy();
    f.fire(Map.of("file", "files:" + file));
    long end = System.nanoTime() + Duration.ofMinutes(10).toNanos();
    while (System.nanoTime() < end
        && (refusal
            ? Flows.count("error") < 2
            : ((Flows.count("rows-a") < rows || Flows.count("rows-b") < rows) && Flows.count("error") == 0))) Thread.sleep(50);
    Thread.sleep(500);
    System.out.println("rows a: " + Flows.count("rows-a"));
    System.out.println("rows b: " + Flows.count("rows-b"));
    System.out.println("errors: " + Flows.count("error"));
    for (var m : Flows.all("error")) System.out.println("error: " + m.error().what());
    System.out.println("finished");
    f.close();
  }
}
