# Modcron XLSX nodes

A [Modcron](https://github.com/modcron) plugin with two nodes for Excel (`.xlsx`) workbooks, as made by Excel, LibreOffice and most other programs. Plugin id: `modcron-nodes-xlsx`. It bundles [fastexcel](https://github.com/dhatim/fastexcel) (Apache-2.0) and the libraries it needs: see [NOTICE](NOTICE).

Contains fastexcel and fastexcel-reader (Apache-2.0), opczip (Apache-2.0), Aalto XML (Apache-2.0), Stax2 API (BSD-2-Clause) and Apache Commons Compress, Codec, IO and Lang (Apache-2.0), all relocated into the plugin's own package.

## XLSX Read

Reads one sheet and sends its rows.

- **From:** a message's attachment (what File Read sends by default), a file in a file area (`files:in/orders.xlsx`), or a **stream** (File Read with *Read as: stream*, wired to this node's stream input). A stream is how a large workbook is read: its rows come out **one message at a time, as the flow has room**, and a workbook of any size goes through the smallest server.
- **Sheet:** by name, or by number from 1 (empty: the first). **Range:** `A1:F100`, `A:F`, `2:100` or `B2:`.
- **Header row** (on by default): the first row gives the column names and each row is an object (`{"name": "Ann", "amount": 12.5}`); off, each row is a list. A blank name becomes `column_C`, a repeated one `name_2`.
- **Types:** numbers are numbers, TRUE/FALSE are booleans, an empty cell is `null`, a formula gives the value Excel last worked out, an error cell gives its text (`#DIV/0!`). A cell with a date or time format is text in ISO form (`2026-12-09`, `2026-12-09T13:45:00`, `13:45:00`), or the number Excel keeps with *Dates: serial*.
- **Out:** one message per row, `{row, number, sheet}` (`number` is the row's number in the sheet), marked as Split marks its parts so Join can put them back; then one message on `done` with `{sheet, headers, rows, cells, skipped}`. Or one message with all rows (*Send as: table*). From a message's workbook, at most 10,000 rows and about 4 MB at a time; a larger sheet is read as a stream, or in parts with *Range*.

### Limits

A workbook is a zip of XML, so a small file can unpack to a very large one. Everything is refused in words, nothing is cut short, and the node never exits.

| Setting | Default | What it bounds |
|---|---|---|
| Largest file | 64 MB (up to 2,048) | the workbook file itself |
| Largest unpacked size | 256 MB (up to 4,096) | what its parts come to, **counted as every part is unpacked** (not what the zip says), before any row is read |
| Most rows | 1,000,000 | rows read from the sheet (in the range) |
| Most cells | 10,000,000 | cells in those rows |

A workbook over 1 MB is kept in a temporary file in the plugin's data folder while it is read, never in memory, and the file is deleted when the read ends. The reader keeps the workbook's shared strings (every distinct text) in memory, so the node asks the server for about five times their unpacked size as working memory first; a workbook with too many distinct texts for the server is refused in words.

External entities in the XML are never read. A password-protected or old `.xls` workbook is refused in words.

## XLSX Write

Writes rows from the message as a workbook with one sheet, as an attachment or as a file in a file area (written whole and put in place at the end, so a reader never sees half of it).

- **Rows:** a list of objects (columns from their keys, or *Columns*) or a list of lists. The first row holds the column names, in bold and kept in view when you scroll.
- **Types:** numbers, booleans and text as they are (a text that begins with `=` is text, never a formula); `null` is an empty cell; a text that is exactly an ISO date or timestamp becomes a date cell (*Dates*); a list or object is written as its JSON text.
- **Limits** (refused in words, nothing written): *Most rows* 100,000, *Most cells* 200,000, *Largest file* 16 MB, a text of at most 32,767 characters, a sheet name Excel accepts.
- In the *File* of both nodes, a value from the message that brings a `..` into the path, or that leaves the end of the path empty (`files:out/{{payload.name}}` with an empty name), is refused in words.
- The message goes on with a summary as its payload: `{name, sheet, rows, cells, size}`, or `{file, sheet, rows, cells, size}` for a file.

## Simulate

Simulating reads and writes nothing outside: XLSX Read opens no stream and shows the first rows in the node log; XLSX Write writes no file and says what it would write.

## Building and testing

```
mvn verify
```

The tests use real workbooks made by Excel and LibreOffice (from fastexcel's own test files, Apache-2.0), workbooks made by the tests, a real engine for the stream flows, and, in a JVM at `-Xmx128m -XX:+ExitOnOutOfMemoryError`, a sheet of a million rows streamed by two flows at once.

## Licence

Apache License 2.0, Copyright 2026 Luumo Factory Limited. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
