// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NotWhenSimulating;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * A workbook's bytes, held in memory (small ones, and every one while simulating) or in a
 * temporary file in the plugin's own data folder (the rest), so a large workbook never sits in
 * memory whole. Closing it deletes the file.
 */
final class Source implements AutoCloseable {
  /** A workbook up to this size is held in memory. */
  static final int IN_MEMORY = (int) Sizes.MIB;

  /** The largest workbook a simulation holds in memory: it keeps no temporary file. */
  static final long SIMULATED_LIMIT = 4 * Sizes.MIB;

  private static final String FOLDER = "xlsx-read";

  final Path file;
  final byte[] bytes;
  final long size;
  final String what;

  private Source(Path file, byte[] bytes, long size, String what) {
    this.file = file;
    this.bytes = bytes;
    this.size = size;
    this.what = what;
  }

  static Source ofBytes(byte[] bytes, String what) {
    return new Source(null, bytes, bytes.length, what);
  }

  /**
   * Reads the workbook from a stream, at most {@code limit} bytes: more is refused in words, with
   * nothing left behind.
   */
  static Source from(InputStream in, long limit, NodeHost<?> host, String what) throws NodeError, IOException {
    if (host.simulating()) {
      byte[] all = in.readNBytes((int) Math.min(limit, SIMULATED_LIMIT) + 1);
      if (all.length > limit) throw tooLarge(what, all.length, limit, false);
      if (all.length > SIMULATED_LIMIT) throw tooBigToSimulate(what, all.length, false);
      return ofBytes(all, what);
    }
    int first = (int) Math.min(limit + 1, IN_MEMORY + 1L);
    byte[] head = in.readNBytes(first);
    if (head.length > limit) throw tooLarge(what, head.length, limit, false);
    if (head.length <= IN_MEMORY) {
      return ofBytes(head, what);
    }
    Path folder = folder(host);
    Path tmp = folder.resolve("read-" + UUID.randomUUID() + ".tmp");
    long total = head.length;
    try (OutputStream out = Files.newOutputStream(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
      out.write(head);
      byte[] buf = new byte[64 * 1024];
      for (int n; (n = in.read(buf)) > 0; ) {
        total += n;
        if (total > limit) throw tooLarge(what, total, limit, true);
        out.write(buf, 0, n);
      }
    } catch (NodeError | IOException | RuntimeException | Error e) {
      Files.deleteIfExists(tmp);
      throw e;
    }
    return new Source(tmp, null, total, what);
  }

  /** The folder for temporary workbooks; left-overs of a stopped server are swept when a node starts. */
  static Path folder(NodeHost<?> host) throws NodeError {
    try {
      Path p = host.pluginData().resolve(FOLDER);
      Files.createDirectories(p);
      return p;
    } catch (NotWhenSimulating e) {
      throw e;
    } catch (IOException e) {
      throw new NodeError("The plugin's data folder could not be used for a temporary file: " + Words.of(e), e);
    }
  }

  static void sweep(NodeHost<?> host) {
    try {
      Path p = folder(host);
      Instant old = Instant.now().minus(Duration.ofMinutes(30));
      try (var list = Files.list(p)) {
        for (Path f : (Iterable<Path>) list::iterator)
          if (f.getFileName().toString().endsWith(".tmp") && Files.getLastModifiedTime(f).toInstant().isBefore(old))
            Files.deleteIfExists(f);
      }
    } catch (Exception e) {
      // nothing to sweep, or no folder here: not a reason to stop a node
    }
  }

  static NodeError tooBigToSimulate(String what, long size, boolean exact) {
    return new NodeError(
        what + " is " + (exact ? "" : "over ") + Sizes.bytes(size) + ": a simulation holds the workbook in memory, so it reads"
            + " at most " + Sizes.bytes(SIMULATED_LIMIT) + ". Nothing was read. Run it for real to read larger workbooks (up to Largest file), or simulate with a smaller one.");
  }

  private static NodeError tooLarge(String what, long size, long limit, boolean atLeast) {
    return new NodeError(
        what
            + " is "
            + (atLeast ? "at least " : "")
            + Sizes.bytes(size)
            + ", over this node's Largest file of "
            + Sizes.bytes(limit)
            + ": raise the limit (at most 2,048 MiB), or save a smaller workbook.");
  }

  @Override
  public void close() {
    if (file != null)
      try {
        Files.deleteIfExists(file);
      } catch (IOException e) {
        // swept at the next start
      }
  }
}
