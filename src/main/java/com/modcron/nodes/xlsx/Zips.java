// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import com.modcron.node.NodeError;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;

/**
 * Looks into a workbook (a zip of XML parts) before it is read, and refuses one that unpacks to
 * more than a limit. Every part is inflated and its real bytes counted, never what the zip says
 * it holds, and a part that several entries share is counted for each entry.
 */
final class Zips {
  /** The most parts a workbook may have; Excel and LibreOffice write a few dozen. */
  static final int MOST_ENTRIES = 5_000;

  private Zips() {}

  /** What the look found: the unpacked bytes of the parts the reader holds in memory or reads. */
  record Found(long unpacked, long sharedStrings, long largestSheet) {}

  static Found check(Path file, byte[] bytes, long limit, String what) throws NodeError {
    try (ZipFile zip =
        file != null
            ? ZipFile.builder().setPath(file).get()
            : ZipFile.builder().setSeekableByteChannel(new SeekableInMemoryByteChannel(bytes)).get()) {
      return count(zip, limit, what);
    } catch (NodeError e) {
      throw e;
    } catch (IOException | RuntimeException e) {
      throw new NodeError(
          what + " is not a readable .xlsx workbook: it is not a zip file, or it is damaged.",
          e);
    }
  }

  private static Found count(ZipFile zip, long limit, String what) throws IOException, NodeError {
    long total = 0;
    long shared = 0;
    long sheet = 0;
    int entries = 0;
    boolean workbook = false;
    byte[] buffer = new byte[64 * 1024];
    Enumeration<ZipArchiveEntry> all = zip.getEntries();
    while (all.hasMoreElements()) {
      ZipArchiveEntry e = all.nextElement();
      if (++entries > MOST_ENTRIES)
        throw new NodeError(
            what + " has more than " + Sizes.count(MOST_ENTRIES) + " parts: a workbook has a few dozen.");
      if (e.isDirectory()) continue;
      String name = e.getName().toLowerCase(Locale.ROOT);
      if (name.equals("xl/workbook.xml")) workbook = true;
      if (e.getGeneralPurposeBit().usesEncryption() || e.getGeneralPurposeBit().usesStrongEncryption())
        throw new NodeError(what + " is an encrypted workbook: save it without a password first.");
      long size = 0;
      try (InputStream in = zip.getInputStream(e)) {
        for (int n; (n = in.read(buffer)) > 0; ) {
          size += n;
          if (total + size > limit)
            throw new NodeError(
                what
                    + " unpacks to more than "
                    + Sizes.bytes(limit)
                    + " (counted while unpacking it, at the part "
                    + e.getName()
                    + "): this node's Largest unpacked size is the limit. Raise it if the file is"
                    + " one you trust, or split the workbook.");
        }
      }
      total += size;
      if (name.endsWith("sharedstrings.xml")) shared += size;
      else if (name.startsWith("xl/worksheets/")) sheet = Math.max(sheet, size);
    }
    if (!workbook)
      throw new NodeError(
          what + " is a zip file, but not an .xlsx workbook: it has no xl/workbook.xml.");
    return new Found(total, shared, sheet);
  }
}
