// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.xlsx;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.IntFunction;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.dhatim.fastexcel.Workbook;
import org.dhatim.fastexcel.Worksheet;

/** Workbooks the tests make: sheets of generated rows, and zips that are not workbooks. */
final class Books {
  private Books() {}

  static byte[] fixture(String name) throws IOException {
    try (var in = Books.class.getResourceAsStream("/fixtures/" + name + ".xlsx")) {
      return in.readAllBytes();
    }
  }

  /** A sheet "Data" with a header (id, name, amount, on) and {@code rows} rows, written as a stream. */
  static void sheet(OutputStream out, int rows) throws IOException {
    try (Workbook wb = new Workbook(out, "Test", "1.0000")) {
      Worksheet ws = wb.newWorksheet("Data");
      String[] head = {"id", "name", "amount", "on"};
      for (int c = 0; c < head.length; c++) ws.value(0, c, head[c]);
      for (int r = 1; r <= rows; r++) {
        ws.value(r, 0, (long) r);
        ws.value(r, 1, "name " + (r % 500));
        ws.value(r, 2, r * 0.25);
        ws.value(r, 3, r % 2 == 0);
        if (r % 1000 == 0) ws.flush();
      }
    }
  }

  static byte[] sheet(int rows) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    sheet(b, rows);
    return b.toByteArray();
  }

  static void sheetFile(Path file, int rows) throws IOException {
    try (OutputStream o = new java.io.BufferedOutputStream(Files.newOutputStream(file), 1 << 16)) {
      sheet(o, rows);
    }
  }

  /** A workbook whose one sheet holds {@code megabytes} MiB of the same text: small as a file, large unpacked. */
  static byte[] unpacksTo(int megabytes) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    try (Workbook wb = new Workbook(b, "Test", "1.0000")) {
      Worksheet ws = wb.newWorksheet("Big");
      ws.value(0, 0, "x");
      char[] c = new char[30_000];
      java.util.Arrays.fill(c, 'a');
      String s = new String(c);
      int rows = megabytes * 1024 * 1024 / 30_000;
      for (int r = 1; r <= rows; r++) {
        ws.inlineString(r, 0, s);
        if (r % 20 == 0) ws.flush();
      }
    }
    return b.toByteArray();
  }

  /** A zip that is no workbook. */
  static byte[] plainZip() throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    try (ZipOutputStream z = new ZipOutputStream(b)) {
      z.putNextEntry(new ZipEntry("readme.txt"));
      z.write("hello".getBytes());
      z.closeEntry();
    }
    return b.toByteArray();
  }

  /** A workbook in which a part names an external entity, a file on this machine. */
  static byte[] withEntity(byte[] workbook, Path secret) throws IOException {
    java.util.Map<String, byte[]> parts = new java.util.LinkedHashMap<>();
    Path tmp = Files.createTempFile("book", ".xlsx");
    try {
      Files.write(tmp, workbook);
      try (var z = new java.util.zip.ZipFile(tmp.toFile())) {
        for (var en = z.entries(); en.hasMoreElements(); ) {
          ZipEntry e = en.nextElement();
          try (var in = z.getInputStream(e)) {
            parts.put(e.getName(), in.readAllBytes());
          }
        }
      }
    } finally {
      Files.deleteIfExists(tmp);
    }
    String doctype = "<!DOCTYPE x [<!ENTITY secret SYSTEM \"" + secret.toUri() + "\">]>";
    String s = new String(parts.get("xl/sharedStrings.xml"), java.nio.charset.StandardCharsets.UTF_8);
    int at = s.indexOf("?>") + 2;
    s = s.substring(0, at) + doctype + s.substring(at);
    s = s.replaceFirst("</t>", "&secret;</t>");
    parts.put("xl/sharedStrings.xml", s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    try (ZipOutputStream z = new ZipOutputStream(b)) {
      for (var e : parts.entrySet()) {
        z.putNextEntry(new ZipEntry(e.getKey()));
        z.write(e.getValue());
        z.closeEntry();
      }
    }
    return b.toByteArray();
  }

  /** A sheet of {@code rows} rows with two texts each that occur nowhere else: a large table of shared strings. */
  static void uniqueStrings(Path file, int rows) throws IOException {
    try (OutputStream o = new java.io.BufferedOutputStream(Files.newOutputStream(file), 1 << 16);
        Workbook wb = new Workbook(o, "Test", "1.0000")) {
      Worksheet ws = wb.newWorksheet("Words");
      for (int r = 0; r < rows; r++) {
        ws.value(r, 0, "first text of row number " + r);
        ws.value(r, 1, "and the second text, no two alike: " + (r * 31L));
        if (r % 1000 == 0) ws.flush();
      }
    }
  }
}
