package com.xiantrimble.xon;

import java.io.ByteArrayInputStream;
import java.io.CharArrayReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.io.PushbackReader;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.ext.Locator2;
import org.xml.sax.helpers.XMLFilterImpl;

/**
 * An XML parser that always reports the document's version, encoding and standalone.
 *
 * <p>Apache Xerces has no event for them. The JDK's parser has one, but is silent about a UTF-16
 * file with no declaration. So this reads the start of the document twice: once with the JDK's
 * parser for the declaration alone, and once with the real parser for everything.
 */
final class DocumentXmlReader extends XMLFilterImpl {

  /** More than any XML declaration needs, in any encoding. */
  private static final int START = 1024;

  private static final class Declaration extends DefaultHandler2 {
    String version;
    String encoding;
    String standalone;

    @Override
    public void declaration(String version, String encoding, String standalone)
        throws SAXException {
      this.version = version;
      this.encoding = encoding;
      this.standalone = standalone;
      throw new Found();
    }

    @Override
    public void startElement(String uri, String localName, String qName, Attributes atts)
        throws SAXException {
      throw new Found();
    }

    @Override
    public void processingInstruction(String target, String data) throws SAXException {
      throw new Found();
    }

    @Override
    public void comment(char[] ch, int start, int length) throws SAXException {
      throw new Found();
    }

    /** Going on would print a stack trace if the start of the document ends inside the DOCTYPE. */
    @Override
    public void startDTD(String name, String publicId, String systemId) throws SAXException {
      throw new Found();
    }
  }

  /** Stops the first reading, which has nothing more to learn. */
  private static final class Found extends SAXException {
  }

  private Declaration declaration;
  private boolean guess;
  private Style style;
  private Locator locator;

  DocumentXmlReader(XMLReader parser) {
    super(parser);
  }

  @Override
  public boolean getFeature(String name)
      throws SAXNotRecognizedException, SAXNotSupportedException {
    return name.equals(Style.GUESS) ? guess : super.getFeature(name);
  }

  @Override
  public void setFeature(String name, boolean value)
      throws SAXNotRecognizedException, SAXNotSupportedException {
    if (name.equals(Style.GUESS)) {
      guess = value;
    } else {
      super.setFeature(name, value);
    }
  }

  @Override
  public Object getProperty(String name)
      throws SAXNotRecognizedException, SAXNotSupportedException {
    return name.equals(Style.PROPERTY) ? style : super.getProperty(name);
  }

  @Override
  public void parse(String systemId) throws IOException, SAXException {
    parse(new InputSource(systemId));
  }

  @Override
  public void parse(InputSource source) throws IOException, SAXException {
    InputSource whole = new InputSource(source.getSystemId());
    whole.setPublicId(source.getPublicId());
    whole.setEncoding(source.getEncoding());
    if (source.getCharacterStream() != null) {
      whole.setCharacterStream(peek(source.getCharacterStream()));
      super.parse(whole);
    } else if (source.getByteStream() != null) {
      whole.setByteStream(peek(source.getByteStream(), source.getEncoding()));
      super.parse(whole);
    } else {
      try (InputStream in =
          Path.of("").toUri().resolve(source.getSystemId()).toURL().openStream()) {
        whole.setByteStream(peek(in, source.getEncoding()));
        super.parse(whole);
      }
    }
  }

  private InputStream peek(InputStream in, String encoding) throws IOException, SAXException {
    byte[] start = in.readNBytes(START);
    InputSource source = new InputSource(new ByteArrayInputStream(start));
    source.setEncoding(encoding);
    declaration = declaration(source);
    if (guess) {
      byte[] rest = in.readAllBytes();
      byte[] whole = Arrays.copyOf(start, start.length + rest.length);
      System.arraycopy(rest, 0, whole, start.length, rest.length);
      style = StyleGuess.ofXml(new String(whole, charset(whole, encoding))).best();
      return new ByteArrayInputStream(whole);
    }
    PushbackInputStream whole = new PushbackInputStream(in, START);
    whole.unread(start);
    return whole;
  }

  private Reader peek(Reader in) throws IOException, SAXException {
    char[] start = new char[START];
    int length = 0;
    for (int n; length < START && (n = in.read(start, length, START - length)) > 0; ) {
      length += n;
    }
    start = Arrays.copyOf(start, length);
    declaration = declaration(new InputSource(new CharArrayReader(start)));
    if (guess) {
      StringWriter whole = new StringWriter();
      whole.write(start);
      in.transferTo(whole);
      style = StyleGuess.ofXml(whole.toString()).best();
      return new StringReader(whole.toString());
    }
    PushbackReader whole = new PushbackReader(in, START);
    whole.unread(start);
    return whole;
  }

  /** Good enough to count characters with. The parser works out the encoding for itself. */
  private Charset charset(byte[] start, String given) {
    int first = start.length < 2 ? 0 : (start[0] & 0xFF) << 8 | start[1] & 0xFF;
    if (first == 0xFEFF || first == 0xFFFE) {
      return StandardCharsets.UTF_16;
    }
    if (first == '<' || first == '<' << 8) {
      return first == '<' ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE;
    }
    try {
      String name = given != null ? given : declaration.encoding;
      return name == null ? StandardCharsets.UTF_8 : Charset.forName(name);
    } catch (IllegalArgumentException e) {
      return StandardCharsets.UTF_8;
    }
  }

  private static Declaration declaration(InputSource start) throws SAXException {
    Declaration found = new Declaration();
    try {
      XMLReader parser = SAXParserFactory.newDefaultInstance().newSAXParser().getXMLReader();
      parser.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
      parser.setFeature("http://xml.org/sax/features/external-general-entities", false);
      parser.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
      parser.setContentHandler(found);
      parser.setProperty("http://xml.org/sax/properties/lexical-handler", found);
      parser.setErrorHandler(found);
      parser.parse(start);
    } catch (SAXException | IOException e) {
      // The start of a document is rarely a document. If the whole is wrong, the parser will say.
    } catch (ParserConfigurationException e) {
      throw new SAXException(e);
    }
    return found;
  }

  @Override
  public void setDocumentLocator(Locator locator) {
    this.locator = locator;
    super.setDocumentLocator(locator);
  }

  @Override
  public void startDocument() throws SAXException {
    super.startDocument();
    String version = declaration.version;
    String encoding = declaration.encoding;
    if (encoding == null && locator instanceof Locator2 l && l.getEncoding() != null
        && l.getEncoding().startsWith("UTF-16")) {
      encoding = "UTF-16";
    }
    if (getContentHandler() != null && (version != null || encoding != null)) {
      getContentHandler().declaration(version, encoding, declaration.standalone);
    }
  }

  /** The JDK's parser reports it as well, and once is enough. */
  @Override
  public void declaration(String version, String encoding, String standalone) {}

  /** Whitespace in an XML file is part of the document, whatever a DTD says of its place. */
  @Override
  public void ignorableWhitespace(char[] ch, int start, int length) throws SAXException {
    characters(ch, start, length);
  }
}
