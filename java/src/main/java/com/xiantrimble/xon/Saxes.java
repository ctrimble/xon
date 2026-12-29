package com.xiantrimble.xon;

import java.io.IOException;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import org.apache.xerces.parsers.SAXParser;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;

/** Converts between the two formats, by joining a reader of one to a writer of the other. */
public final class Saxes {

  private static final String FEATURES = "http://xml.org/sax/features/";

  private Saxes() {}

  /**
   * Apache Xerces, set up to report a document as it was written: xmlns attributes in their place,
   * identifiers unresolved, and references to other files left as references. The JDK's own copy of
   * Xerces leaves out processing instructions inside a DOCTYPE. Both lose characters from an entity's
   * text, which {@link XercesConfiguration} puts right in this one.
   */
  public static XMLReader xmlReader() throws SAXException {
    return documentReader(new SAXParser(new XercesConfiguration()));
  }

  /** The same from another parser, with whatever that parser leaves out. */
  public static XMLReader xmlReader(SAXParserFactory factory) throws SAXException {
    try {
      factory.setNamespaceAware(true);
      return documentReader(factory.newSAXParser().getXMLReader());
    } catch (ParserConfigurationException e) {
      throw new SAXException(e);
    }
  }

  private static XMLReader documentReader(XMLReader parser) throws SAXException {
    parser.setFeature(FEATURES + "namespace-prefixes", true);
    parser.setFeature(FEATURES + "resolve-dtd-uris", false);
    parser.setFeature(FEATURES + "external-general-entities", false);
    parser.setFeature(FEATURES + "external-parameter-entities", false);
    parser.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
    return new DocumentXmlReader(parser);
  }

  /** A reader of XON that reports xmlns attributes in their place, and layout. */
  public static XMLReader xonReader() throws SAXException {
    XMLReader reader = new XonReader();
    reader.setFeature(FEATURES + "namespace-prefixes", true);
    reader.setFeature(XonReader.LAYOUT, true);
    return reader;
  }

  /** Sends every kind of event that SAX has from the reader to the handler. */
  public static XMLReader connect(XMLReader reader, DefaultHandler2 handler) throws SAXException {
    reader.setContentHandler(handler);
    reader.setDTDHandler(handler);
    reader.setErrorHandler(handler);
    reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler);
    reader.setProperty("http://xml.org/sax/properties/declaration-handler", handler);
    return reader;
  }

  /** Has the reader guess the style of its input, and the writer follow it. */
  public static void guessStyle(XMLReader reader, SaxSerializer writer) throws SAXException {
    reader.setFeature(Style.GUESS, true);
    writer.guessStyleFrom(reader);
  }

  /** Converts XML, in the writer's own layout and with the attributes laid out as they were. */
  public static void toXon(InputSource xml, XonWriter out, boolean tidy)
      throws IOException, SAXException {
    XMLReader reader = xmlReader();
    guessStyle(reader, out);
    connect(reader, tidy
        ? new IndentationHandler(out, IndentationHandler.Mode.DROP) : out).parse(xml);
  }

  /** Converts to XML, with the attributes laid out as they were. */
  public static void toXml(InputSource xon, XmlWriter out, boolean tidy)
      throws IOException, SAXException {
    toXml(xon, out, tidy, null);
  }

  /** The same, repairing a broken document if there is someone to tell about each repair. */
  public static void toXml(InputSource xon, XmlWriter out, boolean tidy, ErrorHandler repairs)
      throws IOException, SAXException {
    XMLReader reader = xonReader();
    guessStyle(reader, out);
    connect(reader, tidy ? new IndentationHandler(out, IndentationHandler.Mode.ADD) : out);
    repair(reader, repairs);
    reader.parse(xon);
  }

  private static void repair(XMLReader reader, ErrorHandler repairs) throws SAXException {
    if (repairs != null) {
      reader.setFeature(XonReader.BEST_EFFORT, true);
      reader.setErrorHandler(repairs);
    }
  }

  /** Copies an XON document, hand-made spacing between nodes included. */
  public static void copy(InputSource xon, XonWriter out) throws IOException, SAXException {
    copy(xon, out, null);
  }

  /** The same, repairing a broken document if there is someone to tell about each repair. */
  public static void copy(InputSource xon, XonWriter out, ErrorHandler repairs)
      throws IOException, SAXException {
    XMLReader reader = xonReader();
    guessStyle(reader, out);
    connect(reader, out);
    repair(reader, repairs);
    reader.parse(xon);
  }

  /** Lays an XON document out afresh. Only blank lines between nodes stay. */
  public static void format(InputSource xon, XonWriter out) throws IOException, SAXException {
    format(xon, out, null);
  }

  /** The same, repairing a broken document if there is someone to tell about each repair. */
  public static void format(InputSource xon, XonWriter out, ErrorHandler repairs)
      throws IOException, SAXException {
    XMLReader reader = xonReader();
    out.keepOnlyBlankLines();
    guessStyle(reader, out);
    connect(reader, out);
    repair(reader, repairs);
    reader.parse(xon);
  }
}
