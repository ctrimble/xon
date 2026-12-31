package com.xiantrimble.xon;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.Attributes2;
import org.xml.sax.ext.DefaultHandler2;

/**
 * Turns SAX events into the calls a text writer needs: names settled, namespace declarations back
 * among the attributes, adjacent text joined, and anything XML 1.0 can't hold refused.
 *
 * <p>Attributes are written in the order the source reports them and never sorted. A source puts
 * xmlns attributes in their place among the others only when its namespace-prefixes feature is on.
 * Otherwise they arrive as separate events and are written last.
 *
 * <p>Register it as the content handler, the DTD handler, and the lexical-handler and
 * declaration-handler properties, or call {@link Saxes#connect}.
 */
abstract class SaxSerializer extends DefaultHandler2 {

  record Attribute(String name, String value) {}

  private final Deque<String> open = new ArrayDeque<>();
  private final NamespaceScopes scopes = new NamespaceScopes();
  private final Map<String, String> mappings = new LinkedHashMap<>();
  private final StringBuilder text = new StringBuilder();
  private final Set<String> externalEntities = new HashSet<>();
  private final Set<String> defaults = new HashSet<>();
  private boolean inDtd;
  private boolean inExternalSubset;
  private boolean undeclaredEntitiesAllowed;
  private boolean standalone;
  private boolean xml11;
  private XMLReader styleSource;
  private Style style = Style.DEFAULT;
  private Integer attributeWidth;
  private String unreadParameterEntity;
  private final Set<String> internalEntities = new HashSet<>();
  /** How many parameter entities the declarations now come from. */
  private int insideEntities;

  abstract void writeStart(String name, List<Attribute> attributes)
      throws IOException, SAXException;

  abstract void writeEnd(String name) throws IOException, SAXException;

  /** @param lastChild whether the element ends right after this text */
  abstract void writeText(String text, boolean lastChild) throws IOException, SAXException;

  abstract void writeComment(String text) throws IOException, SAXException;

  abstract void writeInstruction(String target, String data) throws IOException, SAXException;

  abstract void writeDoctypeStart(String name, String publicId, String systemId)
      throws IOException, SAXException;

  abstract void writeDoctypeEnd() throws IOException, SAXException;

  abstract void writeElementDeclaration(String name, String model)
      throws IOException, SAXException;

  abstract void writeAttributeDeclaration(
      String element, String name, String type, String use, String defaultValue)
      throws IOException, SAXException;

  /** The value is null for an external entity, and the notation for a parsed one. */
  abstract void writeEntityDeclaration(
      String name, String value, String publicId, String systemId, String notation)
      throws IOException, SAXException;

  abstract void writeNotation(String name, String publicId, String systemId)
      throws IOException, SAXException;

  abstract void writeEntity(String name) throws IOException, SAXException;

  /** Comes first, and only when there is something to say. Any value can be null. */
  abstract void writeDeclaration(String version, String encoding, String standalone)
      throws IOException, SAXException;

  abstract void writeDocumentStart() throws IOException, SAXException;

  abstract void writeDocumentEnd() throws IOException, SAXException;

  public void setStyle(Style style) {
    this.style = style;
  }

  /** Takes the style that the reader guesses from its input, when the document starts. */
  public void guessStyleFrom(XMLReader reader) {
    styleSource = reader;
  }

  /** Settles where attributes go, and leaves the rest of the style as it is or is guessed. */
  public void setAttributeWidth(int width) {
    attributeWidth = width;
  }

  final Style style() {
    return style;
  }

  /** Whether the document follows XML 1.1, which allows more characters. */
  final boolean isXml11() {
    return xml11;
  }

  /** Whether XML can only hold the character as a reference. */
  boolean refers(int c) {
    return XmlChars.needsReference(c, xml11);
  }

  @Override
  public void startDocument() throws SAXException {
    if (styleSource != null) {
      style = (Style) styleSource.getProperty(Style.PROPERTY);
    }
    if (attributeWidth != null) {
      style = style.withAttributeWidth(attributeWidth);
    }
    run(this::writeDocumentStart);
  }

  @Override
  public void declaration(String version, String encoding, String standalone)
      throws SAXException {
    reject(XmlChars.documentProblem(version, encoding, standalone));
    this.xml11 = "1.1".equals(version);
    this.standalone = "yes".equals(standalone);
    run(() -> writeDeclaration(version, encoding, standalone));
  }

  @Override
  public void endDocument() throws SAXException {
    run(this::writeDocumentEnd);
  }

  @Override
  public void startPrefixMapping(String prefix, String uri) {
    if (!prefix.equals("xml")) {
      mappings.put(prefix, uri);
    }
  }

  @Override
  public void startElement(String uri, String localName, String qName, Attributes atts)
      throws SAXException {
    flushText(false);

    // A source reports declarations as mappings, as xmlns attributes, or as both.
    Map<String, String> declared = new LinkedHashMap<>(mappings);
    mappings.clear();
    for (int i = 0; i < atts.getLength(); i++) {
      String prefix = NamespaceScopes.declaredPrefix(atts.getQName(i));
      if (prefix != null) {
        declared.put(prefix, atts.getValue(i));
      }
    }
    for (Map.Entry<String, String> e : declared.entrySet()) {
      if (!xml11 && !e.getKey().isEmpty() && e.getValue().isEmpty()) {
        throw new SAXException("Only XML 1.1 can undeclare the prefix '" + e.getKey() + "'");
      }
    }
    scopes.push(declared);

    Map<String, String> added = new LinkedHashMap<>();
    String name = name(uri, localName, qName, false, declared, added);
    List<Attribute> attributes = new ArrayList<>(atts.getLength());
    Set<String> written = new HashSet<>();
    for (int i = 0; i < atts.getLength(); i++) {
      String attributeName = atts.getQName(i);
      if (atts instanceof Attributes2 a && !a.isSpecified(i)
          && defaults.contains(qName + ' ' + attributeName)) {
        written.add(attributeName); // Its declaration is in the output and supplies it again.
        continue;
      }
      if (NamespaceScopes.declaredPrefix(attributeName) == null) {
        attributeName =
            name(atts.getURI(i), atts.getLocalName(i), attributeName, true, declared, added);
      }
      written.add(attributeName);
      attributes.add(new Attribute(attributeName, legal(atts.getValue(i))));
    }
    declared.putAll(added);
    declared.forEach((prefix, namespace) -> {
      if (written.add(NamespaceScopes.declaration(prefix))) {
        attributes.add(new Attribute(NamespaceScopes.declaration(prefix), namespace));
      }
    });
    if (!added.isEmpty()) {
      scopes.pop();
      scopes.push(declared);
    }

    open.push(name);
    run(() -> writeStart(name, attributes));
  }

  /**
   * The name to write. Usually that is the qName as given, but a pipeline can build events with no
   * qName, or with a prefix nobody declared, and those get a declaration of their own.
   */
  private String name(String uri, String localName, String qName, boolean attribute,
      Map<String, String> declared, Map<String, String> added) throws SAXException {
    if (localName == null || localName.isEmpty()) {
      return checked(qName); // The source doesn't process namespaces, so there is nothing to fix.
    }
    int colon = qName.indexOf(':');
    String prefix = colon < 0 ? "" : qName.substring(0, colon);
    String bound = added.getOrDefault(prefix, scopes.uri(prefix));
    if (uri.isEmpty()) {
      if (!attribute && !bound.isEmpty()) {
        added.put("", "");
      }
      return checked(localName);
    }
    if (!qName.isEmpty() && uri.equals(bound) && !(attribute && prefix.isEmpty())) {
      return checked(qName);
    }
    String usable = scopes.prefix(uri);
    if (usable == null) {
      for (Map.Entry<String, String> e : added.entrySet()) {
        if (!e.getKey().isEmpty() && e.getValue().equals(uri)) {
          usable = e.getKey();
        }
      }
    }
    if (usable == null) {
      boolean free = !declared.containsKey(prefix) && !added.containsKey(prefix);
      usable = free && !prefix.isEmpty() ? prefix : unusedPrefix(added);
      added.put(usable, uri);
    }
    return checked(usable + ':' + localName);
  }

  private String unusedPrefix(Map<String, String> added) {
    int i = 1;
    while (scopes.uri("ns" + i) != null || added.containsKey("ns" + i)) {
      i++;
    }
    return "ns" + i;
  }

  @Override
  public void endElement(String uri, String localName, String qName) throws SAXException {
    flushText(true);
    scopes.pop();
    String name = open.pop();
    run(() -> writeEnd(name));
  }

  @Override
  public void characters(char[] ch, int start, int length) {
    text.append(ch, start, length);
  }

  /** Whitespace that only separates nodes. It is no part of the document, so it is dropped. */
  @Override
  public void ignorableWhitespace(char[] ch, int start, int length) throws SAXException {}

  /** Says that a blank line comes before the next node, though its spacing was dropped. */
  void blankLine() throws SAXException {}

  /** Whether text has come that isn't written yet, because more of it may follow. */
  final boolean hasText() {
    return !text.isEmpty();
  }

  @Override
  public void comment(char[] ch, int start, int length) throws SAXException {
    if (inExternalSubset) {
      return;
    }
    flushText(false);
    String comment = legal(new String(ch, start, length));
    reject(XmlChars.commentProblem(comment, xml11));
    run(() -> writeComment(comment));
  }

  @Override
  public void processingInstruction(String target, String data) throws SAXException {
    if (inExternalSubset) {
      return;
    }
    flushText(false);
    String present = legal(data == null ? "" : data);
    reject(XmlChars.instructionProblem(target, present, xml11));
    run(() -> writeInstruction(target, present));
  }

  @Override
  public void skippedEntity(String name) throws SAXException {
    if (inExternalSubset || name.equals("[dtd]")) {
      return;
    }
    if (name.startsWith("%")) {
      if (!inDtd) {
        return;
      }
      undeclaredEntitiesAllowed = !standalone;
    } else if (!externalEntities.contains(name) && !undeclaredEntitiesAllowed) {
      throw new SAXException("The reference &" + name + "; has no declaration in the output");
    }
    flushText(false);
    run(() -> writeEntity(name));
  }

  @Override
  public void startDTD(String name, String publicId, String systemId) throws SAXException {
    reject(XmlChars.externalIdProblem(publicId, systemId, false, xml11));
    inDtd = true;
    undeclaredEntitiesAllowed = systemId != null && !standalone;
    run(() -> writeDoctypeStart(name, publicId, systemId));
  }

  @Override
  public void endDTD() throws SAXException {
    inDtd = false;
    run(this::writeDoctypeEnd);
  }

  /**
   * What the external subset declares belongs to that file, not to this document. A parameter entity
   * is written as the reference that it was, and not what it stands for.
   */
  @Override
  public void startEntity(String name) throws SAXException {
    if (name.equals("[dtd]")) {
      inExternalSubset = true;
    } else if (inDtd && externalEntities.contains(name)) {
      unreadParameterEntity = name;
    } else if (inDtd && !inExternalSubset && name.startsWith("%")
        && internalEntities.contains(name)) {
      run(() -> writeEntity(name));
      insideEntities++;
    }
  }

  /**
   * The JDK's parser reports a parameter entity that it didn't read as one with nothing inside,
   * where SAX asks for a skipped entity.
   */
  @Override
  public void endEntity(String name) throws SAXException {
    if (name.equals("[dtd]")) {
      inExternalSubset = false;
    } else if (name.equals(unreadParameterEntity)) {
      skippedEntity(name);
    } else if (insideEntities > 0 && name.startsWith("%")) {
      insideEntities--;
    }
  }

  @Override
  public void elementDecl(String name, String model) throws SAXException {
    if (!inExternalSubset) {
      String compact = DtdSyntax.compact(model);
      reject(DtdSyntax.contentModelProblem(compact));
      reject(DtdSyntax.spacingProblem(model));
      run(() -> writeElementDeclaration(checked(name), compact));
    }
  }

  @Override
  public void attributeDecl(
      String element, String name, String type, String use, String value) throws SAXException {
    if (!inExternalSubset) {
      String compact = DtdSyntax.compact(type);
      reject(DtdSyntax.attributeProblem(compact, use, value));
      reject(DtdSyntax.spacingProblem(type));
      if (value != null) {
        legal(value);
        defaults.add(element + ' ' + name);
      }
      run(() -> writeAttributeDeclaration(
          checked(element), checked(name), compact, use, value));
    }
  }

  @Override
  public void internalEntityDecl(String name, String value) throws SAXException {
    if (!inExternalSubset) {
      internalEntities.add(name);
      run(() -> writeEntityDeclaration(name, legal(value), null, null, null));
    }
  }

  @Override
  public void externalEntityDecl(String name, String publicId, String systemId)
      throws SAXException {
    if (!inExternalSubset) {
      reject(XmlChars.externalIdProblem(publicId, systemId, false, xml11));
      externalEntities.add(name);
      run(() -> writeEntityDeclaration(name, null, publicId, systemId, null));
    }
  }

  @Override
  public void notationDecl(String name, String publicId, String systemId) throws SAXException {
    if (!inExternalSubset) {
      reject(XmlChars.externalIdProblem(publicId, systemId, true, xml11));
      run(() -> writeNotation(name, publicId, systemId));
    }
  }

  @Override
  public void unparsedEntityDecl(
      String name, String publicId, String systemId, String notation) throws SAXException {
    if (!inExternalSubset) {
      reject(XmlChars.externalIdProblem(publicId, systemId, false, xml11));
      run(() -> writeEntityDeclaration(name, null, publicId, systemId, notation));
    }
  }

  final void flushText(boolean lastChild) throws SAXException {
    if (!text.isEmpty()) {
      String joined = legal(text.toString());
      text.setLength(0);
      run(() -> writeText(joined, lastChild));
    }
  }

  private static String checked(String name) throws SAXException {
    if (!XmlChars.isQName(name)) {
      throw new SAXException("'" + name + "' is not a namespaced XML name");
    }
    return name;
  }

  private String legal(String value) throws SAXException {
    int i = XmlChars.firstIllegal(value, xml11);
    if (i >= 0) {
      throw new SAXException(
          String.format("The character U+%04X can't appear in XML %s",
              value.codePointAt(i), xml11 ? "1.1" : "1.0"));
    }
    return value;
  }

  private static void reject(String problem) throws SAXException {
    if (problem != null) {
      throw new SAXException(problem);
    }
  }

  interface Output {
    void write() throws IOException, SAXException;
  }

  final void run(Output output) throws SAXException {
    unreadParameterEntity = null;
    if (insideEntities > 0) {
      return;
    }
    try {
      output.write();
    } catch (IOException e) {
      throw new SAXException(e);
    }
  }
}
