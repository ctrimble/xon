package com.xiantrimble.xon;

import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.ext.DefaultHandler2;

/** Passes every event to a writer, with a chance to act before each node. */
abstract class NodeListener extends DefaultHandler2 {

  final DefaultHandler2 out;

  NodeListener(DefaultHandler2 out) {
    this.out = out;
  }

  abstract void beforeNode() throws SAXException;

  @Override
  public void startDocument() throws SAXException {
    out.startDocument();
  }

  @Override
  public void endDocument() throws SAXException {
    beforeNode();
    out.endDocument();
  }

  @Override
  public void declaration(String version, String encoding, String standalone)
      throws SAXException {
    beforeNode();
    out.declaration(version, encoding, standalone);
  }

  @Override
  public void startPrefixMapping(String prefix, String uri) throws SAXException {
    out.startPrefixMapping(prefix, uri);
  }

  @Override
  public void startElement(String uri, String localName, String qName, Attributes atts)
      throws SAXException {
    beforeNode();
    out.startElement(uri, localName, qName, atts);
  }

  @Override
  public void endElement(String uri, String localName, String qName) throws SAXException {
    beforeNode();
    out.endElement(uri, localName, qName);
  }

  @Override
  public void characters(char[] ch, int start, int length) throws SAXException {
    if (length > 0) {
      beforeNode();
      out.characters(ch, start, length);
    }
  }

  @Override
  public void processingInstruction(String target, String data) throws SAXException {
    beforeNode();
    out.processingInstruction(target, data);
  }

  @Override
  public void skippedEntity(String name) throws SAXException {
    beforeNode();
    out.skippedEntity(name);
  }

  @Override
  public void comment(char[] ch, int start, int length) throws SAXException {
    beforeNode();
    out.comment(ch, start, length);
  }

  @Override
  public void startDTD(String name, String publicId, String systemId) throws SAXException {
    beforeNode();
    out.startDTD(name, publicId, systemId);
  }

  @Override
  public void endDTD() throws SAXException {
    beforeNode();
    out.endDTD();
  }

  @Override
  public void elementDecl(String name, String model) throws SAXException {
    beforeNode();
    out.elementDecl(name, model);
  }

  @Override
  public void attributeDecl(String element, String name, String type, String use, String value)
      throws SAXException {
    beforeNode();
    out.attributeDecl(element, name, type, use, value);
  }

  @Override
  public void internalEntityDecl(String name, String value) throws SAXException {
    beforeNode();
    out.internalEntityDecl(name, value);
  }

  @Override
  public void externalEntityDecl(String name, String publicId, String systemId)
      throws SAXException {
    beforeNode();
    out.externalEntityDecl(name, publicId, systemId);
  }

  @Override
  public void notationDecl(String name, String publicId, String systemId) throws SAXException {
    beforeNode();
    out.notationDecl(name, publicId, systemId);
  }

  @Override
  public void unparsedEntityDecl(String name, String publicId, String systemId, String notation)
      throws SAXException {
    beforeNode();
    out.unparsedEntityDecl(name, publicId, systemId, notation);
  }
}
