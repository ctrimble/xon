package com.xiantrimble.xon;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import org.xml.sax.Attributes;
import org.xml.sax.ext.Attributes2;
import org.xml.sax.ext.DefaultHandler2;

/**
 * Lists what a document says, one line per item, so two documents can be compared.
 *
 * <p>It leaves out only what a parser is free to vary: how text is split into events, and the
 * order in which one element's prefixes are announced. Attribute order is in.
 */
public final class EventRecorder extends DefaultHandler2 {

  private final List<String> events = new ArrayList<>();
  private final StringBuilder text = new StringBuilder();
  private final TreeMap<String, String> prefixes = new TreeMap<>();
  private final Set<String> externalEntities = new HashSet<>();
  private String unreadParameterEntity;

  public List<String> events() {
    return events;
  }

  private void add(Object... parts) {
    unreadParameterEntity = null;
    if (!text.isEmpty()) {
      String joined = "text " + text;
      text.setLength(0);
      events.add(joined);
    }
    List<String> line = new ArrayList<>();
    for (Object part : parts) {
      line.add(String.valueOf(part));
    }
    events.add(String.join(" | ", line));
  }

  @Override
  public void declaration(String version, String encoding, String standalone) {
    add("document", version, encoding, standalone);
  }

  @Override
  public void startEntity(String name) {
    if (name.startsWith("%") && externalEntities.contains(name)) {
      unreadParameterEntity = name;
    }
  }

  @Override
  public void endEntity(String name) {
    if (name.equals(unreadParameterEntity)) {
      skippedEntity(name);
    }
  }

  @Override
  public void startPrefixMapping(String prefix, String uri) {
    prefixes.put(prefix, uri);
  }

  @Override
  public void startElement(String uri, String localName, String qName, Attributes atts) {
    add("element", uri, localName, qName, "prefixes " + prefixes);
    prefixes.clear();
    for (int i = 0; i < atts.getLength(); i++) {
      boolean declaration = NamespaceScopes.declaredPrefix(atts.getQName(i)) != null;
      add("attribute", declaration ? "xmlns" : atts.getURI(i), atts.getQName(i), atts.getType(i),
          !(atts instanceof Attributes2 a) || a.isSpecified(i) ? "specified" : "default",
          atts.getValue(i));
    }
  }

  @Override
  public void endElement(String uri, String localName, String qName) {
    add("end", qName);
  }

  @Override
  public void characters(char[] ch, int start, int length) {
    text.append(ch, start, length);
  }

  @Override
  public void comment(char[] ch, int start, int length) {
    add("comment", new String(ch, start, length));
  }

  @Override
  public void processingInstruction(String target, String data) {
    add("instruction", target, data == null ? "" : data);
  }

  @Override
  public void skippedEntity(String name) {
    add("entity reference", name);
  }

  @Override
  public void startDTD(String name, String publicId, String systemId) {
    add("doctype", name, publicId, systemId);
  }

  @Override
  public void endDTD() {
    add("end doctype");
  }

  @Override
  public void elementDecl(String name, String model) {
    add("element declaration", name, model);
  }

  @Override
  public void attributeDecl(String element, String name, String type, String use, String value) {
    add("attribute declaration", element, name, type, use, value);
  }

  @Override
  public void internalEntityDecl(String name, String value) {
    add("entity", name, value);
  }

  @Override
  public void externalEntityDecl(String name, String publicId, String systemId) {
    add("external entity", name, publicId, systemId);
    externalEntities.add(name);
  }

  @Override
  public void notationDecl(String name, String publicId, String systemId) {
    add("notation", name, publicId, systemId);
  }

  @Override
  public void unparsedEntityDecl(
      String name, String publicId, String systemId, String notation) {
    add("unparsed entity", name, publicId, systemId, notation);
  }
}
