package com.xiantrimble.xon;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Pattern;
import org.xml.sax.SAXException;

/**
 * Writes SAX events in XON. Give it a UTF-8 writer when the output is a file.
 *
 * <p>Whitespace between nodes comes from {@code ignorableWhitespace} events when the source sends
 * them, even empty ones, and is written exactly as it came. Where no event came, because the source
 * was XML or a filter added a node, the writer copies the spacing in front of the node before, or
 * starts a layout of its own: a line for each child, except in an element that starts with text.
 * Text that is only whitespace, as indentation from XML is, goes at the end of the line before. The
 * spacing between a name, its attributes and the {@code [} has no event, so that always follows
 * the {@link Style}.
 *
 * <p>An empty element has no brackets, so text after one looks at a glance as if it belonged to it.
 * The writer's own layout therefore starts a line for text that follows an empty element or a comment,
 * unless that text is a line break that indents the XML.
 *
 * <p>When a document is laid out afresh, all that stays of its old spacing is a blank line between two
 * nodes. The next nodes are laid out as if it weren't there.
 *
 * <p>Layout never changes the data, because only quoted strings are text.
 */
public final class XonWriter extends SaxSerializer {

  public enum Layout {
    /** Lays out the document for reading and for line-based diffs. */
    INDENTED,
    /** Writes only the whitespace the format needs. */
    MINIFIED
  }

  private static final class Node {
    final String indent;
    final boolean startsLine;
    /** Whether the attributes have lines of their own, so that the children need them too. */
    final boolean wrapped;
    /** What the node ends with, if it has children. */
    String end = "]";
    boolean hasChildren;
    /** Whether the last child ended without a bracket, so that text needs a line of its own. */
    boolean afterBareNode;
    /** The space in front of the last child, other than whitespace at the end of a line. */
    String lastGap;

    Node(String indent, boolean startsLine, boolean wrapped) {
      this.indent = indent;
      this.startsLine = startsLine;
      this.wrapped = wrapped;
    }
  }

  /** What can't stand right against what: a name or a value against a name, a value against text. */
  private enum Token { NAME, VALUE, TEXT, OTHER }

  /** What would end a comment, or be taken for an escape of it. */
  private static final Pattern STAR_SLASH = Pattern.compile("\\*(\\\\*)/");

  private final LineWriter out;
  private final boolean minified;
  private final Deque<Node> open = new ArrayDeque<>();
  private boolean first = true;
  private Token last = Token.OTHER;
  private String reportedGap;
  private boolean onlyBlankLines;
  /** Whether a blank line came after the last node, or after the last text that waits. */
  private boolean blankLine;
  private boolean blankLineBeforeText;
  private boolean inDoctype;
  /** The element whose {@code <!ATTLIST>} is still open, and how its line is indented. */
  private String attributesOf;
  private String attributesIndent;
  private String firstAttribute;

  public XonWriter(Writer out, Layout layout) {
    this.out = new LineWriter(out);
    this.minified = layout == Layout.MINIFIED;
  }

  /** Lays the document out afresh, so that only the blank lines of the reported spacing stay. */
  void keepOnlyBlankLines() {
    onlyBlankLines = true;
  }

  @Override
  void blankLine() throws SAXException {
    if (!minified) {
      run(this::endAttributes);
      blankLine = true;
    }
  }

  @Override
  public void characters(char[] ch, int start, int length) {
    if (length > 0) {
      if (!hasText()) {
        blankLineBeforeText = blankLine;
      }
      blankLine = false;
    }
    super.characters(ch, start, length);
  }

  /**
   * Takes the whitespace between two nodes. When a filter has removed the node between two of these,
   * the later one stands.
   */
  @Override
  public void ignorableWhitespace(char[] ch, int start, int length)
      throws SAXException {
    String gap = new String(ch, start, length);
    if (onlyBlankLines) {
      if (XmlChars.hasBlankLine(gap)) {
        blankLine();
      }
    } else if (!minified && XmlChars.isWhitespace(gap)) {
      flushText(false);
      run(this::endAttributes);
      reportedGap = gap;
    }
  }

  @Override
  void writeDocumentStart() {}

  @Override
  void writeDocumentEnd() throws IOException {
    out.write(gap(minified ? "" : "\n"));
    out.flush();
  }

  @Override
  void writeDeclaration(String version, String encoding, String standalone) throws IOException {
    beginChild(Child.NODE, Token.OTHER);
    start("<?xml", options("version", version, "encoding", encoding, "standalone", standalone),
        false);
    out.write("?>");
    last = Token.OTHER;
  }

  @Override
  void writeStart(String name, List<Attribute> attributes) throws IOException {
    beginChild(Child.NODE, Token.NAME);
    if (out.isEmpty() && name.charAt(0) == '\uFEFF') {
      out.write('\n'); // A name may start with this, but a file that does has a byte order mark.
    }
    open.push(start(name, attributes, !minified && style().wraps(name, attributes)));
  }

  @Override
  void writeEnd(String name) throws IOException {
    close(open.pop());
  }

  @Override
  void writeText(String text, boolean lastChild) throws IOException {
    boolean blank = XmlChars.isWhitespace(text);
    boolean indentation = blank && text.indexOf('\n') >= 0;
    beginChild(blank && (indentation || !open.element().afterBareNode) ? Child.BLANK : Child.TEXT,
        Token.TEXT);
    out.write(quoted(text, blank && !minified));
    last = Token.TEXT;
  }

  @Override
  void writeComment(String text) throws IOException {
    beginChild(Child.NODE, Token.OTHER);
    out.write(inDoctype ? "<!--" + text + "-->"
        : "/*" + STAR_SLASH.matcher(text).replaceAll("*$1\\\\/") + "*/");
    last = Token.OTHER;
    ended(true);
  }

  @Override
  void writeInstruction(String target, String data) throws IOException {
    beginChild(Child.NODE, Token.OTHER);
    out.write("<?" + target + (data.isEmpty() ? "" : ' ' + data) + "?>");
    last = Token.OTHER;
  }

  @Override
  void writeEntity(String name) throws IOException {
    beginChild(name.startsWith("%") ? Child.NODE : Child.REFERENCE, Token.OTHER);
    out.write((name.startsWith("%") ? name : "&" + name) + ';');
    last = Token.OTHER;
  }

  @Override
  void writeDoctypeStart(String name, String publicId, String systemId) throws IOException {
    beginChild(Child.NODE, Token.OTHER);
    Node node =
        start("<!DOCTYPE " + name + DtdMarkup.externalId(publicId, systemId), List.of(), false);
    node.end = "]>";
    open.push(node);
    inDoctype = true;
  }

  @Override
  void writeDoctypeEnd() throws IOException {
    endAttributes();
    Node node = open.pop();
    close(node);
    if (!node.hasChildren) {
      out.write('>');
    }
    last = Token.OTHER;
    inDoctype = false;
  }

  @Override
  void writeElementDeclaration(String name, String model) throws IOException {
    declaration(DtdMarkup.element(name, model));
  }

  /**
   * The attributes of one element that come one after the other share a declaration, with a line for
   * each if there are more than one. The first waits until it is clear which it is.
   */
  @Override
  void writeAttributeDeclaration(
      String element, String name, String type, String use, String value) throws IOException {
    String attribute = DtdMarkup.attribute(name, type, use, value, this::refers);
    if (!element.equals(attributesOf)) {
      declaration("<!ATTLIST " + element);
      attributesOf = element;
      attributesIndent = out.indent();
      firstAttribute = attribute;
      return;
    }
    String between = minified ? " " : '\n' + attributesIndent + style().listIndent();
    if (firstAttribute != null) {
      out.write(between + firstAttribute);
      firstAttribute = null;
    }
    out.write(between + attribute);
  }

  private void endAttributes() throws IOException {
    if (attributesOf != null) {
      out.write((firstAttribute == null ? "" : ' ' + firstAttribute) + '>');
      attributesOf = null;
    }
  }

  @Override
  void writeEntityDeclaration(String name, String value, String publicId, String systemId,
      String notation) throws IOException {
    declaration(DtdMarkup.entity(name, value, publicId, systemId, notation, this::refers));
  }

  @Override
  void writeNotation(String name, String publicId, String systemId) throws IOException {
    declaration(DtdMarkup.notation(name, publicId, systemId));
  }

  private void declaration(String markup) throws IOException {
    beginChild(Child.NODE, Token.OTHER);
    out.write(markup);
    last = Token.OTHER;
    ended(true);
  }

  private static List<Attribute> options(String... namesAndValues) {
    List<Attribute> present = new ArrayList<>();
    for (int i = 0; i < namesAndValues.length; i += 2) {
      if (namesAndValues[i + 1] != null) {
        present.add(new Attribute(namesAndValues[i], namesAndValues[i + 1]));
      }
    }
    return present;
  }

  /** Notes how the node ended that its parent has to put something after. */
  private void ended(boolean bare) {
    if (!open.isEmpty()) {
      open.element().afterBareNode = bare;
    }
  }

  private Node start(String name, List<Attribute> attributes, boolean wraps) throws IOException {
    boolean startsLine = out.isBlank();
    String indent = out.indent();
    out.write(name);
    String between = " ";
    if (wraps) {
      between = '\n' + (style().hanging()
          ? indent + " ".repeat(out.column() + 1 - indent.length())
          : indent + style().attributeIndent());
    }
    for (int i = 0; i < attributes.size(); i++) {
      Attribute a = attributes.get(i);
      out.write(i == 0 && style().hanging() ? " " : between);
      out.write(a.name());
      out.write('=');
      out.write(quoted(a.value(), !minified));
    }
    last = attributes.isEmpty() ? Token.NAME : Token.VALUE;
    return new Node(indent, startsLine, wraps && !style().hanging());
  }

  private void close(Node node) throws IOException {
    blankLine = false;
    if (node.hasChildren) {
      String own = node.wrapped
          || node.startsLine && node.lastGap != null && node.lastGap.indexOf('\n') >= 0
          ? '\n' + node.indent : " ";
      out.write(gap(minified ? "" : own));
      out.write(node.end);
      last = Token.OTHER;
    } else {
      reportedGap = null; // It was inside an empty pair of brackets, which isn't written.
    }
    ended(!node.hasChildren);
  }

  private enum Child { NODE, REFERENCE, TEXT, BLANK }

  /** Writes the space in front of a child, and the bracket before the first. */
  private void beginChild(Child child, Token token) throws IOException {
    endAttributes();
    Node parent = open.peek();
    boolean afterBlankLine = afterBlankLine(child);
    if (parent == null) {
      out.write(apart(gap(first || minified ? "" : afterBlankLine ? "\n\n" : "\n"), token));
      first = false;
      return;
    }
    if (!parent.hasChildren) {
      out.write(minified ? "[" : " [");
      last = Token.OTHER;
    }
    String own = minified ? "" : ownGap(parent, child);
    if (afterBlankLine && parent.hasChildren) {
      own = '\n' + (own.indexOf('\n') >= 0 ? own : ownLine(parent));
    }
    String gap = apart(gap(own), token);
    parent.hasChildren = true;
    parent.afterBareNode = false;
    if (child != Child.BLANK) {
      parent.lastGap = gap;
    }
    out.write(gap);
  }

  private boolean afterBlankLine(Child child) {
    boolean text = child == Child.TEXT || child == Child.BLANK;
    boolean after = text ? blankLineBeforeText : blankLine;
    if (!text) {
      blankLine = false;
    }
    return after;
  }

  private String ownLine(Node parent) {
    return '\n' + parent.indent + style().indent();
  }

  /** The space itself, or one character where nothing at all would run two tokens together. */
  private String apart(String gap, Token next) {
    boolean needed = next == Token.NAME ? last == Token.NAME || last == Token.VALUE
        : next == Token.TEXT && last == Token.VALUE;
    return gap.isEmpty() && needed ? " " : gap;
  }

  private String ownGap(Node parent, Child child) {
    if (child == Child.BLANK) {
      return " ";
    }
    String line = ownLine(parent);
    if (parent.lastGap != null) { // Copy the indentation, but no blank lines.
      String last = parent.lastGap;
      int start = last.lastIndexOf('\n');
      if (start < 0 && child == Child.TEXT && parent.afterBareNode) {
        return line;
      }
      return start <= 0 ? last
          : (last.charAt(start - 1) == '\r' ? "\r" : "") + last.substring(start);
    }
    return parent.wrapped || parent.startsLine && child == Child.NODE ? line : " ";
  }

  private String gap(String own) {
    String gap = reportedGap == null ? own : reportedGap;
    reportedGap = null;
    return gap;
  }

  /** Line breaks and tabs are legal as they are, so they are escaped only to be seen. */
  static String quoted(String value, boolean showLines) {
    StringBuilder s = new StringBuilder(value.length() + 2).append('"');
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '"' -> s.append("\\\"");
        case '\\' -> s.append("\\\\");
        case '\r' -> s.append("\\r");
        case '\n' -> s.append(showLines ? "\\n" : "\n");
        case '\t' -> s.append(showLines ? "\\t" : "\t");
        default -> {
          if (c < 0x20) {
            s.append(String.format("\\u%04x", (int) c));
          } else {
            s.append(c);
          }
        }
      }
    }
    return s.append('"').toString();
  }
}
