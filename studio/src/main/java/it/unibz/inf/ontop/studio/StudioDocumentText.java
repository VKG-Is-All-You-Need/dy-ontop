package it.unibz.inf.ontop.studio;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Reads document text locally, keeping the source location of each evidence block. */
final class StudioDocumentText {
    private static final Set<String> FORMATS = Set.of("pdf", "docx", "doc");
    static final int MAX_FILE_BYTES = 16 * 1024 * 1024;
    private static final int MAX_PAGES = 100;
    private static final int MAX_SECTIONS = 400;
    private static final int MAX_TEXT = 180_000;

    static final class Section {
        final String location;
        final String text;

        Section(String location, String text) {
            this.location = location;
            this.text = text;
        }
    }

    private final List<Section> sections = new ArrayList<>();
    private int characters;

    static boolean supports(String format) { return FORMATS.contains(format); }

    static List<Section> read(String format, byte[] contents) throws IOException {
        if (contents.length > MAX_FILE_BYTES) throw new IOException("Choose a document of up to 16 MiB.");
        var reader = new StudioDocumentText();
        switch (format) {
            case "pdf": reader.pdf(contents); break;
            case "docx": reader.docx(contents); break;
            case "doc": reader.doc(contents); break;
            default: throw new IllegalArgumentException("Choose a PDF or Word document.");
        }
        if (reader.sections.isEmpty()) {
            throw new IOException("The document has no selectable text. For a scanned PDF, run OCR and import the searchable copy.");
        }
        return List.copyOf(reader.sections);
    }

    private void pdf(byte[] contents) throws IOException {
        try (var document = Loader.loadPDF(contents)) {
            if (!document.getCurrentAccessPermission().canExtractContent()) {
                throw new IOException("This PDF restricts text extraction.");
            }
            if (document.getNumberOfPages() > MAX_PAGES) throw new IOException("Choose a PDF of up to 100 pages.");
            var pageText = new StringWriter();
            var stripper = new PDFTextStripper() {
                @Override
                protected void endPage(PDPage page) throws IOException {
                    super.endPage(page);
                    add("Page " + getCurrentPageNo(), pageText.toString());
                    pageText.getBuffer().setLength(0);
                }
            };
            stripper.setSortByPosition(true);
            stripper.writeText(document, pageText);
        } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException encrypted) {
            throw new IOException("Import an unlocked copy of the PDF.", encrypted);
        }
    }

    private void docx(byte[] contents) throws IOException {
        try (var document = new XWPFDocument(new ByteArrayInputStream(contents))) {
            int paragraph = 0;
            int table = 0;
            for (var element : document.getBodyElements()) {
                if (element instanceof XWPFParagraph) {
                    add("Paragraph " + (++paragraph), ((XWPFParagraph) element).getText());
                } else if (element instanceof XWPFTable) {
                    table++;
                    int row = 0;
                    for (var item : ((XWPFTable) element).getRows()) {
                        add("Table " + table + ", row " + (++row), item.getTableCells().stream()
                                .map(XWPFTableCell::getText).collect(Collectors.joining("\t")));
                    }
                }
            }
        }
    }

    private void doc(byte[] contents) throws IOException {
        try (var document = new HWPFDocument(new ByteArrayInputStream(contents))) {
            var range = document.getRange();
            for (int i = 0; i < range.numParagraphs(); i++) {
                String text = range.getParagraph(i).text().replace('\u0007', '\t');
                add("Paragraph " + (i + 1), text);
            }
        }
    }

    private void add(String location, String input) throws IOException {
        String text = input.replaceAll("[\\p{Cntrl}&&[^\\r\\n\\t]]", "").strip();
        if (text.isEmpty()) return;
        characters += text.length();
        if (characters > MAX_TEXT || sections.size() >= MAX_SECTIONS) {
            throw new IOException("This document has more than 180,000 text characters or 400 sections. Import a shorter extract.");
        }
        sections.add(new Section(location, text));
    }
}
