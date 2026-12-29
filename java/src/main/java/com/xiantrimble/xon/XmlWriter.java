package com.xiantrimble.xon;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.xml.sax.SAXException;

/**
 * Writes SAX events as XML, in the encoding the document names. A character that the encoding lacks
 * becomes a character reference.
 *
 * <p>The JDK's own serializer drops the DOCTYPE and skipped entities, which would hide exactly what
 * this project is trying to show.
 */
public final class XmlWriter extends SaxSerializer {

  private enum Doctype { NONE, STARTED, IN_SUBSET }

  private final OutputStream bytes;
  private LineWriter out;
  private CharsetEncoder encoder;
  private int depth;
  private boolean tagOpen;
  private Doctype doctype = Doctype.NONE;

  /** Writes the bytes of an XML file. */
  public XmlWriter(OutputStream out) {
    this.bytes = out;
  }

  /** Writes text. The caller encodes it, in the encoding the document names or UTF-8. */
  public XmlWriter(Writer out) {
    this.bytes = null;
    this.out = new LineWriter(out);
  }

  @Override
  void writeDocumentStart() {}

  @Override
  void writeDeclaration(String version, String encoding, String standalone)
      throws IOException, SAXException {
    open(encoding);
    if (version != null) {
      out.write("<?xml version=\"" + version + '"'
          + (encoding == null ? "" : " encoding=\"" + encoding + '"')
          + (standalone == null ? "" : " standalone=\"" + standalone + '"')
          + "?>\n");
    }
  }

  private void open(String encoding) throws SAXException {
    Charset charset = StandardCharsets.UTF_8;
    if (encoding != null) {
      try {
        charset = Charset.forName(encoding);
        encoder = charset.name().startsWith("UTF-") ? null : charset.newEncoder();
      } catch (IllegalArgumentException | UnsupportedOperationException e) {
        throw new SAXException("Java can't write the encoding " + encoding, e);
      }
    }
    if (out == null) {
      out = new LineWriter(new OutputStreamWriter(bytes, charset));
    }
  }

  private LineWriter out() throws SAXException {
    if (out == null) {
      open(null);
    }
    return out;
  }

  @Override
  void writeDocumentEnd() throws IOException, SAXException {
    out().flush();
  }

  @Override
  void writeStart(String name, List<Attribute> attributes) throws IOException, SAXException {
    closeTag();
    String indent = out().indent();
    out.write('<');
    raw(name);
    String between = " ";
    if (style().wraps(name, attributes)) {
      between = '\n' + (style().hanging()
          ? indent + " ".repeat(out.column() + 1 - indent.length())
          : indent + style().attributeIndent());
    }
    for (int i = 0; i < attributes.size(); i++) {
      Attribute a = attributes.get(i);
      out.write(i == 0 && style().hanging() ? " " : between);
      raw(a.name());
      out.write("=\"");
      escape(a.value(), true);
      out.write('"');
    }
    tagOpen = true;
    depth++;
  }

  @Override
  void writeEnd(String name) throws IOException {
    depth--;
    if (tagOpen) {
      out.write("/>");
      tagOpen = false;
    } else {
      out.write("</" + name + '>');
    }
    endOfNode();
  }

  @Override
  void writeText(String text, boolean lastChild) throws IOException {
    closeTag();
    escape(text, false);
  }

  @Override
  void writeComment(String text) throws IOException, SAXException {
    beginNode();
    raw("<!--" + text + "-->");
    endOfNode();
  }

  @Override
  void writeInstruction(String target, String data) throws IOException, SAXException {
    beginNode();
    raw("<?" + target + (data.isEmpty() ? "" : ' ' + data) + "?>");
    endOfNode();
  }

  @Override
  void writeDoctypeStart(String name, String publicId, String systemId)
      throws IOException, SAXException {
    out();
    raw("<!DOCTYPE " + name + externalId(publicId, systemId));
    doctype = Doctype.STARTED;
  }

  @Override
  void writeDoctypeEnd() throws IOException {
    out.write(doctype == Doctype.IN_SUBSET ? "]>\n" : ">\n");
    doctype = Doctype.NONE;
  }

  @Override
  void writeElementDeclaration(String name, String model) throws IOException, SAXException {
    beginNode();
    raw("<!ELEMENT " + name + ' ' + model + ">\n");
  }

  @Override
  void writeAttributeDeclaration(String element, String name, String type, String use,
      String value) throws IOException, SAXException {
    beginNode();
    raw("<!ATTLIST " + element + ' ' + name + ' ' + type + (use == null ? "" : ' ' + use));
    if (value != null) {
      out.write(" \"");
      escape(value, true);
      out.write('"');
    }
    out.write(">\n");
  }

  @Override
  void writeEntityDeclaration(String name, String value, String publicId, String systemId,
      String notation) throws IOException, SAXException {
    beginNode();
    raw("<!ENTITY " + (name.startsWith("%") ? "% " + name.substring(1) : name));
    if (value != null) {
      out.write(" \"");
      entityValue(value);
      out.write('"');
    }
    raw(externalId(publicId, systemId) + (notation == null ? "" : " NDATA " + notation) + ">\n");
  }

  @Override
  void writeNotation(String name, String publicId, String systemId)
      throws IOException, SAXException {
    beginNode();
    raw("<!NOTATION " + name + externalId(publicId, systemId) + ">\n");
  }

  @Override
  void writeEntity(String name) throws IOException, SAXException {
    beginNode();
    raw(name.startsWith("%") ? name + ";\n" : '&' + name + ';');
  }

  private static String externalId(String publicId, String systemId) {
    String text = publicId != null ? " PUBLIC \"" + publicId + '"'
        : systemId != null ? " SYSTEM" : "";
    if (systemId == null) {
      return text;
    }
    char quote = systemId.indexOf('"') < 0 ? '"' : '\'';
    return text + ' ' + quote + systemId + quote;
  }

  /** Closes a start tag, or opens the list of declarations, if this is the first thing inside. */
  private void beginNode() throws IOException, SAXException {
    out();
    closeTag();
    if (doctype == Doctype.STARTED) {
      out.write(" [\n");
      doctype = Doctype.IN_SUBSET;
    }
  }

  private void closeTag() throws IOException {
    if (tagOpen) {
      out.write('>');
      tagOpen = false;
    }
  }

  /** Outside the root element a line break is not data, so it is free to use. */
  private void endOfNode() throws IOException {
    if (depth == 0) {
      out.write('\n');
    }
  }

  /** Writes markup, where XML has no way to refer to a character that the encoding lacks. */
  private void raw(String markup) throws IOException, SAXException {
    if (encoder != null && !encoder.canEncode(markup)) {
      throw new SAXException("The encoding " + encoder.charset().name() + " can't hold all of "
          + markup.strip());
    }
    out.write(markup);
  }

  private void escape(String value, boolean attribute) throws IOException {
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '&' -> out.write("&amp;");
        case '<' -> out.write("&lt;");
        case '>' -> out.write(!attribute && i > 0 && value.charAt(i - 1) == ']' ? "&gt;" : ">");
        case '"' -> out.write(attribute ? "&quot;" : "\"");
        case '\n' -> out.write(attribute ? "&#10;" : "\n");
        case '\t' -> out.write(attribute ? "&#9;" : "\t");
        default -> i += character(value, i) - 1;
      }
    }
  }

  /** An entity's text is itself parsed later, so only this first layer is undone here. */
  private void entityValue(String value) throws IOException {
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c == '&' || c == '%' || c == '"') {
        out.write("&#" + (int) c + ';');
      } else {
        i += character(value, i) - 1;
      }
    }
  }

  /** Writes one character, or a reference to it, and returns its length in the string. */
  private int character(String value, int i) throws IOException {
    int c = value.codePointAt(i);
    int length = Character.charCount(c);
    if (XmlChars.needsReference(c, isXml11())
        || encoder != null && !encoder.canEncode(value.substring(i, i + length))) {
      out.write("&#" + c + ';');
    } else {
      out.write(value, i, length);
    }
    return length;
  }
}
