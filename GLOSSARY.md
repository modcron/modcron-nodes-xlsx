# Glossary

The words of the Modcron XLSX nodes. The Modcron core's own glossary (node, flow, stream, working memory, simulate …)
applies too; these are the words this plugin adds.

**Workbook** — An `.xlsx` file: a zip of XML parts holding sheets. _Avoid_: spreadsheet (the program's word), file
(when the bytes are meant), document.

**Sheet** — One table of a workbook, named and numbered from 1 in the workbook's order. A node reads or writes one.
_Avoid_: tab, worksheet, page.

**Range** — The part of a sheet to read: `A1:F100`, `A:F`, `2:100` or `B2:`. Empty means everything in the sheet.

**Header row** — The first row of the range when it gives the column names, so each row is an object; off, each row
is a list. _Avoid_: titles, caption.

**Row** — One line of a sheet, as sent: `{row, number, sheet}` where `number` is the row's number in the sheet.

**Unpacked size** — What a workbook's parts come to once unpacked. A small file can unpack to a very large one, so it
is counted as the parts are unpacked, never taken from what the zip says, and refused over *Largest unpacked size*
before any row is read. _Avoid_: uncompressed size, inflated size.

**Largest file** — The most bytes of the workbook file itself (the zip) a node takes, or, for XLSX Write, writes.

**Most rows / Most cells** — The most rows, or cells, a node reads from a sheet or writes into one. Past them the
node refuses in words and sends nothing; it never cuts a sheet short.

**Temporary file** — Where a workbook over 1 MiB is kept while it is read, in the plugin's own data folder, so a
large workbook is never in memory whole. Deleted when the read ends; left-overs of a stopped server are swept when a
node starts.

**Serial** — The number Excel keeps for a date or time: days since 1899-12-30 (or 1904-01-01 in a workbook that says
so), with the day's fraction. *Dates: serial* gives it as it is; *iso* gives text.

**Page (of a message's workbook)** — What one XLSX Read message may send: at most 10,000 rows and about 4 MiB as the
inboxes count them. A larger sheet is read as a stream.
