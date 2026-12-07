package com.wms.builder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import com.wms.common.api.ApiException;

/**
 * Reads the documents people attach, such as a requirements document: a PDF goes to the agent as it is, so it sees its
 * pictures and tables too; a Word document or a text file goes as its text. Anything else is refused, saying why.
 */
final class Documents {

    private Documents() {
    }

    enum Kind {
        PDF("application/pdf"),
        WORD("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        TEXT("text/plain;charset=UTF-8");

        /** What it is sent back as when someone downloads it. */
        final String mediaType;

        Kind(String mediaType) {
            this.mediaType = mediaType;
        }
    }

    /**
     * A document, read.
     *
     * @param text  what the agent reads of it; none for a PDF, which it reads itself
     * @param pages how many pages a PDF has, where that can be told
     */
    record Read(Kind kind, String text, Integer pages) {
    }

    /** Most pages of a PDF: the most the model reads of one. */
    static final int MOST_PAGES = 100;
    /** Most characters of a Word or text document: about a third of what the agent can keep in mind at once. */
    static final int LONGEST_TEXT = 300_000;
    /** The most of a Word document's own text that is unpacked, so a file built to blow up when unpacked can't. */
    private static final int MOST_UNPACKED = 40_000_000;

    private static final Pattern PAGE = Pattern.compile("/Type\\s*/Page(?![a-zA-Z])");
    private static final Pattern HEADING = Pattern.compile("(?i)heading\\s*([1-6])");

    /**
     * Reads a document someone attached.
     *
     * @param field where it was sent, to say which one is wrong
     */
    static Read read(String name, byte[] bytes, String field) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (starts(bytes, "%PDF-")) {
            return pdf(bytes, field);
        }
        if (bytes.length > 4 && bytes[0] == 'P' && bytes[1] == 'K' && bytes[2] == 3 && bytes[3] == 4) {
            return word(bytes, field);
        }
        if (bytes.length >= 4 && (bytes[0] & 0xFF) == 0xD0 && (bytes[1] & 0xFF) == 0xCF && (bytes[2] & 0xFF) == 0x11
                && (bytes[3] & 0xFF) == 0xE0) {
            throw refused(field, "is an old Word document (.doc). Save it as .docx or PDF and attach that");
        }
        if (lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".csv")) {
            return text(bytes, field);
        }
        throw refused(field, "isn't a document the agent can read. Attach a PDF, a Word document (.docx) or a text file");
    }

    private static Read pdf(byte[] bytes, String field) {
        String raw = new String(bytes, StandardCharsets.ISO_8859_1);
        if (raw.contains("/Encrypt")) {
            throw refused(field, "is a protected PDF, which can't be read. Attach a copy without a password");
        }
        // Pages are counted where the PDF says them plainly; a compressed one keeps its count to itself.
        int pages = 0;
        Matcher page = PAGE.matcher(raw);
        while (page.find()) {
            pages++;
        }
        if (pages > MOST_PAGES) {
            throw refused(field, "has " + pages + " pages; the agent reads at most " + MOST_PAGES
                    + ". Attach the part that matters");
        }
        return new Read(Kind.PDF, null, pages == 0 ? null : pages);
    }

    private static Read word(byte[] bytes, String field) {
        String text;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            text = null;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.getName().equals("word/document.xml")) {
                    text = wordText(zip);
                    break;
                }
            }
        } catch (IOException | XMLStreamException | IllegalArgumentException e) {
            throw refused(field, "couldn't be read as a Word document");
        }
        if (text == null) {
            throw refused(field, "isn't a Word document. Attach a PDF, a Word document (.docx) or a text file");
        }
        return new Read(Kind.WORD, within(text.strip(), field), null);
    }

    /**
     * The text of a Word document, keeping what shows its shape: headings as {@code #}, list items as {@code -}, and
     * table rows with their cells between {@code |}.
     */
    static String wordText(InputStream xml) throws XMLStreamException {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        // Nothing outside the document is ever fetched or expanded.
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        XMLStreamReader reader = factory.createXMLStreamReader(new Bounded(xml, MOST_UNPACKED));
        StringBuilder out = new StringBuilder();
        StringBuilder paragraph = new StringBuilder();
        StringBuilder row = new StringBuilder();
        StringBuilder cell = new StringBuilder();
        int cells = 0;
        // A text box sits inside a paragraph; its text joins that paragraph's.
        int paragraphs = 0;
        // Word keeps an older copy of some shapes beside them; that copy is skipped.
        int fallback = 0;
        String prefix = "";
        boolean inText = false;
        try {
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT && (fallback > 0 || reader.getLocalName().equals("Fallback"))) {
                    fallback++;
                } else if (event == XMLStreamConstants.END_ELEMENT && fallback > 0) {
                    fallback--;
                } else if (fallback > 0) {
                    continue;
                } else if (event == XMLStreamConstants.START_ELEMENT) {
                    switch (reader.getLocalName()) {
                        case "p" -> {
                            if (paragraphs++ == 0) {
                                paragraph.setLength(0);
                                prefix = "";
                            }
                        }
                        case "pStyle" -> {
                            Matcher heading = HEADING.matcher(String.valueOf(attribute(reader, "val")));
                            if (heading.find()) {
                                prefix = "#".repeat(Integer.parseInt(heading.group(1))) + " ";
                            } else if ("Title".equalsIgnoreCase(attribute(reader, "val"))) {
                                prefix = "# ";
                            }
                        }
                        case "numPr" -> prefix = prefix.isEmpty() ? "- " : prefix;
                        case "t" -> inText = true;
                        case "tab" -> paragraph.append('\t');
                        case "br", "cr" -> paragraph.append('\n');
                        case "tc" -> cells++;
                        default -> {
                        }
                    }
                } else if (event == XMLStreamConstants.CHARACTERS && inText) {
                    paragraph.append(reader.getText());
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    switch (reader.getLocalName()) {
                        case "t" -> inText = false;
                        case "p" -> {
                            if (--paragraphs > 0) {
                                paragraph.append(' ');
                                continue;
                            }
                            String line = paragraph.toString().strip();
                            if (cells > 0) {
                                cell.append(cell.isEmpty() || line.isEmpty() ? "" : " ").append(line);
                            } else if (!line.isEmpty()) {
                                out.append(prefix).append(line).append('\n');
                            } else {
                                out.append('\n');
                            }
                            paragraph.setLength(0);
                        }
                        case "tc" -> {
                            cells--;
                            row.append("| ").append(cell.toString().replace("|", "/")).append(' ');
                            cell.setLength(0);
                        }
                        case "tr" -> {
                            if (cells == 0) {
                                out.append(row).append("|\n");
                                row.setLength(0);
                            }
                        }
                        default -> {
                        }
                    }
                }
            }
        } finally {
            reader.close();
        }
        // Empty paragraphs become at most one blank line.
        return out.toString().replaceAll("\n{3,}", "\n\n");
    }

    private static String attribute(XMLStreamReader reader, String name) {
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            if (reader.getAttributeLocalName(i).equals(name)) {
                return reader.getAttributeValue(i);
            }
        }
        return null;
    }

    private static Read text(byte[] bytes, String field) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            // Saved the older Windows way.
            text = new String(bytes, java.nio.charset.Charset.forName("windows-1252"));
        }
        if (text.indexOf('\0') >= 0) {
            throw refused(field, "isn't a text file");
        }
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        return new Read(Kind.TEXT, within(text.strip(), field), null);
    }

    private static String within(String text, String field) {
        if (text.isBlank()) {
            throw refused(field, "has no text in it");
        }
        if (text.length() > LONGEST_TEXT) {
            throw refused(field, "is too long for the agent to read: " + String.format(Locale.ROOT, "%,d", text.length())
                    + " characters, and it reads at most " + String.format(Locale.ROOT, "%,d", LONGEST_TEXT)
                    + ". Attach the part that matters");
        }
        return text;
    }

    private static boolean starts(byte[] bytes, String with) {
        if (bytes.length < with.length()) {
            return false;
        }
        for (int i = 0; i < with.length(); i++) {
            if (bytes[i] != with.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static ApiException refused(String field, String why) {
        return ApiException.invalid("The document " + why, Map.of(field, why));
    }

    /** Stops reading past a size, so an unpacked file can't grow without end. */
    private static final class Bounded extends java.io.FilterInputStream {
        private long left;

        Bounded(InputStream in, long most) {
            super(in);
            this.left = most;
        }

        @Override
        public int read() throws IOException {
            if (left <= 0) {
                throw new IOException("too big");
            }
            int b = super.read();
            if (b >= 0) {
                left--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) {
                throw new IOException("too big");
            }
            int n = super.read(b, off, (int) Math.min(len, left));
            if (n > 0) {
                left -= n;
            }
            return n;
        }
    }
}
