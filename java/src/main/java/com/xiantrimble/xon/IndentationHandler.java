package com.xiantrimble.xon;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import javax.xml.XMLConstants;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.ext.Attributes2Impl;
import org.xml.sax.ext.DefaultHandler2;

/**
 * Drops the whitespace that only indents an XML document, or adds it. Blank lines between nodes
 * stay.
 *
 * <p>XML can't say which whitespace is indentation, so dropping it is a guess: a run of whitespace
 * goes when it holds a line break and its element has child nodes but no other text. Anything under
 * {@code xml:space="preserve"} stays. The guess needs the whole element, so this holds the document
 * in memory until it ends.
 */
public final class IndentationHandler extends DefaultHandler2 {

  public enum Mode { DROP, ADD }

  private interface Event {
    void replay(DefaultHandler2 target) throws SAXException;
  }

  private static final class Element {
    final boolean preserve;
    boolean hasText;
    boolean hasNodes;

    Element(boolean preserve) {
      this.preserve = preserve;
    }

    boolean indentable() {
      return hasNodes && !hasText && !preserve;
    }
  }

  /**
   * An event, the element it sits in, and what it does to the depth.
   *
   * @param blankLine whether there is a blank line in front of it, or in it if it is a BLANK
   */
  private record Recorded(
      Event event, Element parent, Kind kind, Element self, boolean blankLine) {}

  private enum Kind { START, END, NODE, BLANK, OTHER }

  private final SaxSerializer target;
  private final Mode mode;
  private final List<Recorded> events = new ArrayList<>();
  private final Deque<Element> open = new ArrayDeque<>();
  private final List<Event> mappings = new ArrayList<>();
  private final StringBuilder text = new StringBuilder();
  private boolean blankLine;
  private boolean inDtd;

  public IndentationHandler(SaxSerializer target, Mode mode) {
    this.target = target;
    this.mode = mode;
  }

  @Override
  public void declaration(String version, String encoding, String standalone)
      throws SAXException {
    target.declaration(version, encoding, standalone);
  }

  @Override
  public void startDocument() throws SAXException {
    target.startDocument();
  }

  @Override
  public void startPrefixMapping(String prefix, String uri) {
    mappings.add(t -> t.startPrefixMapping(prefix, uri));
  }

  @Override
  public void startElement(String uri, String localName, String qName, Attributes atts) {
    flushText();
    Element parent = parentOfNode();
    String space = atts.getValue("xml:space");
    if (space == null) {
      space = atts.getValue(XMLConstants.XML_NS_URI, "space");
    }
    boolean preserve = space == null
        ? parent != null && parent.preserve : space.equals("preserve");
    Element self = new Element(preserve);
    Attributes2Impl copy = new Attributes2Impl(atts);
    List<Event> declared = List.copyOf(mappings);
    mappings.clear();
    add(t -> {
      for (Event e : declared) {
        e.replay(t);
      }
      t.startElement(uri, localName, qName, copy);
    }, parent, Kind.START, self);
    open.push(self);
  }

  @Override
  public void endElement(String uri, String localName, String qName) {
    flushText();
    Element self = open.pop();
    add(t -> t.endElement(uri, localName, qName), open.peek(), Kind.END, self);
  }

  @Override
  public void characters(char[] ch, int start, int length) {
    text.append(ch, start, length);
  }

  /** This is indentation already, and the document's own is what is being replaced. */
  @Override
  public void ignorableWhitespace(char[] ch, int start, int length) {
    blankLine |= XmlChars.hasBlankLine(new String(ch, start, length));
  }

  private void add(Event event, Element parent, Kind kind, Element self) {
    events.add(new Recorded(event, parent, kind, self, blankLine));
    blankLine = false;
  }

  private void flushText() {
    if (text.isEmpty()) {
      return;
    }
    char[] chars = text.toString().toCharArray();
    boolean blank = XmlChars.isWhitespace(text) && text.indexOf("\n") >= 0;
    blankLine |= blank && XmlChars.hasBlankLine(text);
    text.setLength(0);
    if (!blank) {
      open.element().hasText = true;
    }
    add(t -> t.characters(chars, 0, chars.length),
        open.element(), blank ? Kind.BLANK : Kind.OTHER, null);
  }

  @Override
  public void comment(char[] ch, int start, int length) throws SAXException {
    if (inDtd) {
      target.comment(ch, start, length);
      return;
    }
    flushText();
    char[] chars = new String(ch, start, length).toCharArray();
    add(t -> t.comment(chars, 0, chars.length), parentOfNode(), Kind.NODE, null);
  }

  @Override
  public void processingInstruction(String name, String data) throws SAXException {
    if (inDtd) {
      target.processingInstruction(name, data);
      return;
    }
    flushText();
    add(t -> t.processingInstruction(name, data), parentOfNode(), Kind.NODE, null);
  }

  @Override
  public void skippedEntity(String name) throws SAXException {
    if (inDtd) {
      target.skippedEntity(name);
      return;
    }
    flushText();
    open.element().hasText = true;
    add(t -> t.skippedEntity(name), open.element(), Kind.OTHER, null);
  }

  private Element parentOfNode() {
    Element parent = open.peek();
    if (parent != null) {
      parent.hasNodes = true;
    }
    return parent;
  }

  @Override
  public void endDocument() throws SAXException {
    int depth = 0;
    boolean blankLine = false; // Since the last node, in what was dropped.
    boolean firstChild = false;
    for (Recorded r : events) {
      boolean indentable = r.parent() != null && r.parent().indentable();
      if (indentable) {
        blankLine |= r.blankLine();
      }
      if (r.kind() == Kind.BLANK && indentable) {
        continue;
      }
      if (mode == Mode.ADD) {
        if (r.kind() == Kind.END) {
          depth--;
          if (r.self().indentable()) {
            indent(depth, false);
          }
        } else if (indentable) {
          indent(depth, blankLine && !firstChild);
        }
        if (r.kind() == Kind.START) {
          depth++;
        }
      } else if (blankLine) {
        target.blankLine();
      }
      blankLine = false;
      firstChild = r.kind() == Kind.START;
      r.event().replay(target);
    }
    events.clear();
    target.endDocument();
  }

  private void indent(int depth, boolean blankLine) throws SAXException {
    String space = (blankLine ? "\n\n" : "\n") + target.style().indent().repeat(depth);
    target.characters(space.toCharArray(), 0, space.length());
  }

  @Override
  public void startDTD(String name, String publicId, String systemId) throws SAXException {
    // The prolog can hold comments before the DOCTYPE, so what was recorded so far goes first.
    for (Recorded r : events) {
      r.event().replay(target);
    }
    events.clear();
    inDtd = true;
    target.startDTD(name, publicId, systemId);
  }

  @Override
  public void endDTD() throws SAXException {
    inDtd = false;
    target.endDTD();
  }

  @Override
  public void startEntity(String name) throws SAXException {
    if (inDtd) {
      target.startEntity(name);
    }
  }

  @Override
  public void endEntity(String name) throws SAXException {
    if (inDtd) {
      target.endEntity(name);
    }
  }

  @Override
  public void elementDecl(String name, String model) throws SAXException {
    target.elementDecl(name, model);
  }

  @Override
  public void attributeDecl(String element, String name, String type, String use, String value)
      throws SAXException {
    target.attributeDecl(element, name, type, use, value);
  }

  @Override
  public void internalEntityDecl(String name, String value) throws SAXException {
    target.internalEntityDecl(name, value);
  }

  @Override
  public void externalEntityDecl(String name, String publicId, String systemId)
      throws SAXException {
    target.externalEntityDecl(name, publicId, systemId);
  }

  @Override
  public void notationDecl(String name, String publicId, String systemId) throws SAXException {
    target.notationDecl(name, publicId, systemId);
  }

  @Override
  public void unparsedEntityDecl(
      String name, String publicId, String systemId, String notation) throws SAXException {
    target.unparsedEntityDecl(name, publicId, systemId, notation);
  }
}
