package io.execvori.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.Writer;
import java.util.HashSet;
import java.util.Locale;
import java.util.zip.ZipInputStream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;

/** Isolated, read-only document extraction. The worker never receives a path or credentials. */
public final class DocumentExtractionWorker {
    static final int MAX_FILE_BYTES = 10 * 1024 * 1024;
    static final int MAX_TEXT_CHARS = 131_072;
    static final int MAX_PDF_PAGES = 200;
    private static final int MAX_ZIP_ENTRIES = 4096;
    private static final long MAX_ZIP_ENTRY_BYTES = 16L * 1024 * 1024;
    private static final long MAX_ZIP_TOTAL_BYTES = 64L * 1024 * 1024;
    private static final int MAX_SHEETS = 64;
    private static final int MAX_ROWS = 10_000;
    private static final int MAX_CELLS = 100_000;
    private static final String DOCX_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml";
    private static final String XLSX_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml";

    record Reply(String error, String text, boolean truncated) { }
    private DocumentExtractionWorker() { }

    public static void main(String[] args) {
        // Only the bounded response protocol uses stdout. Library diagnostics are not returned.
        PrintStream protocol = System.out;
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        Reply reply;
        try {
            byte[] data = System.in.readNBytes(MAX_FILE_BYTES + 1);
            if (args.length != 1 || data.length == 0 || data.length > MAX_FILE_BYTES) {
                reply = new Reply("INVALID", "", false);
            } else {
                reply = extract(args[0], data);
            }
        } catch (InvalidPasswordException | RestrictedDocument encrypted) {
            reply = new Reply("ENCRYPTED", "", false);
        } catch (Exception | LinkageError invalid) {
            // Never expose parser messages, paths or document contents in error diagnostics.
            reply = new Reply("INVALID", "", false);
        }
        try {
            protocol.write(new ObjectMapper().writeValueAsBytes(reply));
            protocol.flush();
        } catch (IOException ignored) {
            // The parent may have timed out or canceled the request.
        }
    }

    static Reply extract(String format, byte[] data) throws IOException {
        Excerpt output = new Excerpt();
        switch (format) {
            case "pdf" -> pdf(data, output);
            case "docx" -> { inspectZip(data); word(data, output); }
            case "xlsx" -> { inspectZip(data); workbook(data, output); }
            default -> throw new IOException("Unsupported format");
        }
        String text = output.cleanText();
        return text.isBlank() ? new Reply("EMPTY", "", output.truncated)
                : new Reply("", text, output.truncated);
    }

    private static void pdf(byte[] data, Excerpt output) throws IOException {
        if (data.length < 5 || data[0]!='%' || data[1]!='P' || data[2]!='D' || data[3]!='F' || data[4]!='-')
            throw new IOException("Not a PDF");
        try (var document = Loader.loadPDF(data)) {
            if (document.isEncrypted() || !document.getCurrentAccessPermission().canExtractContent())
                throw new RestrictedDocument();
            int pages = document.getNumberOfPages();
            if (pages < 1) throw new IOException("No pages");
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            stripper.setEndPage(Math.min(pages, MAX_PDF_PAGES));
            try {
                stripper.writeText(document, new Writer() {
                    @Override public void write(char[] value, int offset, int length) throws IOException {
                        output.append(new String(value, offset, length));
                        if (output.full()) throw new ExcerptComplete();
                    }
                    @Override public void flush() { }
                    @Override public void close() { }
                });
            } catch (ExcerptComplete limit) { output.truncated = true; }
            if (pages > MAX_PDF_PAGES) output.truncated = true;
        }
    }

    /** Refuse hostile/oversize archives before allowing the OOXML library to read them.
     * The library retains its own ZIP guards; no file is ever extracted to a filesystem. */
    private static void inspectZip(byte[] data) throws IOException {
        if (data.length < 4 || data[0]!='P' || data[1]!='K' || data[2]!=3 || data[3]!=4)
            throw new IOException("Not an OOXML package");
        var names = new HashSet<String>();
        long total = 0;
        byte[] buffer = new byte[8192];
        try (var zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                if (names.size() >= MAX_ZIP_ENTRIES || !names.add(name) || name.isBlank()
                        || name.startsWith("/") || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0
                        || java.util.Arrays.asList(name.split("/")).contains("..")
                        || name.toLowerCase(Locale.ROOT).endsWith("vbaproject.bin"))
                    throw new IOException("Unsupported archive entry");
                long count = 0;
                for (int n; (n = zip.read(buffer)) != -1;) {
                    count += n;
                    total += n;
                    if (count > MAX_ZIP_ENTRY_BYTES || total > MAX_ZIP_TOTAL_BYTES)
                        throw new IOException("Expanded package exceeds bounds");
                }
                zip.closeEntry();
            }
        }
        if (!names.contains("[Content_Types].xml")) throw new IOException("Not an OOXML package");
        ZipSecureFile.setMaxEntrySize(MAX_ZIP_ENTRY_BYTES);
        ZipSecureFile.setMaxTextSize(MAX_ZIP_TOTAL_BYTES);
        ZipSecureFile.setMaxFileCount(MAX_ZIP_ENTRIES);
        // Require the default library compression-ratio guard as well.
        ZipSecureFile.setMinInflateRatio(0.01);
    }

    private static void word(byte[] data, Excerpt output) throws IOException {
        try (var document = new XWPFDocument(new ByteArrayInputStream(data))) {
            if (!DOCX_TYPE.equals(document.getPackagePart().getContentType()))
                throw new IOException("Not a standard DOCX document");
            body(document.getBodyElements(), output, 0);
        }
    }

    private static void body(java.util.List<IBodyElement> elements, Excerpt output, int depth) throws IOException {
        if (depth > 32) throw new IOException("Table nesting exceeds bounds");
        for (IBodyElement element : elements) {
            if (output.full()) { output.truncated = true; return; }
            if (element instanceof XWPFParagraph paragraph) {
                output.append(paragraph.getText()); output.append("\n");
            } else if (element instanceof XWPFTable table) {
                for (var row : table.getRows()) {
                    if (output.full()) { output.truncated = true; return; }
                    boolean first = true;
                    for (var cell : row.getTableCells()) {
                        if (!first) output.append(" | ");
                        first = false;
                        body(cell.getBodyElements(), output, depth + 1);
                        if (output.full()) { output.truncated = true; return; }
                    }
                    output.append("\n");
                }
            }
        }
    }

    private static void workbook(byte[] data, Excerpt output) throws IOException {
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(data))) {
            if (!XLSX_TYPE.equals(workbook.getPackagePart().getContentType()))
                throw new IOException("Not a standard XLSX workbook");
            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            formatter.setUseCachedValuesForFormulaCells(true);
            int rows = 0, cells = 0, visible = 0;
            sheets:
            for (int index=0; index<workbook.getNumberOfSheets(); index++) {
                // Hidden worksheets are not silently imported into a task.
                if (workbook.isSheetHidden(index) || workbook.isSheetVeryHidden(index)) { output.truncated = true; continue; }
                if (++visible > MAX_SHEETS || output.full()) { output.truncated = true; break; }
                var sheet = workbook.getSheetAt(index);
                output.append("[Sheet: " + sheet.getSheetName() + "]\n");
                for (var row : sheet) {
                    if (row.getZeroHeight()) { output.truncated = true; continue; }
                    if (++rows > MAX_ROWS || output.full()) { output.truncated = true; break sheets; }
                    boolean first = true;
                    for (var cell : row) {
                        if (sheet.isColumnHidden(cell.getColumnIndex())) { output.truncated = true; continue; }
                        if (++cells > MAX_CELLS || output.full()) { output.truncated = true; break sheets; }
                        if (cell.getCellType() == CellType.BLANK) continue;
                        if (!first) output.append(" | ");
                        first = false;
                        output.append(cell.getAddress().formatAsString() + "=");
                        // Never instantiate an evaluator or recalculate formulas.
                        if (cell.getCellType() == CellType.FORMULA) {
                            output.append("[formula: =" + cell.getCellFormula() + "; cached: " + formatter.formatCellValue(cell) + "]");
                        } else output.append(formatter.formatCellValue(cell));
                    }
                    if (!first) output.append("\n");
                }
                output.append("\n");
            }
        }
    }

    private static final class RestrictedDocument extends IOException { }
    private static final class ExcerptComplete extends IOException { }

    private static final class Excerpt {
        final StringBuilder text = new StringBuilder();
        boolean truncated;
        boolean full() { return text.length() >= MAX_TEXT_CHARS; }
        void append(String value) {
            if (value == null || value.isEmpty()) return;
            int remaining = MAX_TEXT_CHARS - text.length();
            int take = Math.min(remaining, value.length());
            text.append(value, 0, take);
            if (take < value.length()) truncated = true;
        }
        String cleanText() {
            StringBuilder result = new StringBuilder(text.length());
            for (int i=0; i<text.length();) {
                int c = text.codePointAt(i); i += Character.charCount(c);
                if (c == '\n' || c == '\r' || c == '\t') result.appendCodePoint(c);
                else if (Character.isISOControl(c) || c >= 0xd800 && c <= 0xdfff) result.append(' ');
                else result.appendCodePoint(c);
            }
            return result.toString().strip();
        }
    }
}
