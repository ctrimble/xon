package com.xiantrimble.xon;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMResult;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.sax.SAXResult;
import javax.xml.transform.sax.SAXSource;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;

/** The conversions the tests chain together, from text to text. */
final class Documents {

  enum Parser {
    JDK, APACHE;

    XMLReader reader() throws SAXException {
      return this == JDK
          ? Saxes.xmlReader(SAXParserFactory.newDefaultInstance()) : Saxes.xmlReader();
    }
  }

  private Documents() {}

  static String xmlToXon(Parser parser, InputSource xml, XonWriter.Layout layout)
      throws IOException, SAXException {
    StringWriter out = new StringWriter();
    Saxes.connect(parser.reader(), new XonWriter(out, layout)).parse(xml);
    return out.toString();
  }

  static String xmlToXon(String xml) throws IOException, SAXException {
    return xmlToXon(Parser.APACHE, text(xml), XonWriter.Layout.INDENTED);
  }

  static String xonToXml(String xon) throws IOException, SAXException {
    StringWriter out = new StringWriter();
    Saxes.toXml(text(xon), new XmlWriter(out), false);
    return out.toString();
  }

  static String xonToXon(String xon, XonWriter.Layout layout)
      throws IOException, SAXException {
    StringWriter out = new StringWriter();
    Saxes.connect(Saxes.xonReader(), new XonWriter(out, layout)).parse(text(xon));
    return out.toString();
  }

  /** Builds a JDK DOM from the reader's events, and writes it back out through the handler. */
  static void throughDom(XMLReader reader, InputSource source, SaxSerializer out)
      throws TransformerException {
    Transformer identity = TransformerFactory.newDefaultInstance().newTransformer();
    DOMResult dom = new DOMResult();
    identity.transform(new SAXSource(reader, source), dom);
    SAXResult result = new SAXResult(out);
    result.setLexicalHandler(out);
    identity.transform(new DOMSource(dom.getNode()), result);
  }

  static List<String> xmlEvents(Parser parser, InputSource xml) throws IOException, SAXException {
    return Main.events(parser.reader(), xml);
  }

  static List<String> xonEvents(String xon) throws IOException, SAXException {
    return Main.events(Saxes.xonReader(), text(xon));
  }

  static InputSource text(String document) {
    return new InputSource(new StringReader(document));
  }
}
