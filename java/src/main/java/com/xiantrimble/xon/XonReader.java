package com.xiantrimble.xon;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.xml.sax.ContentHandler;
import org.xml.sax.DTDHandler;
import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DeclHandler;
import org.xml.sax.ext.LexicalHandler;

/**
 * Parses XON, the XML Object Notation, and reports it as SAX events.
 *
 * <p>It is an ordinary {@link XMLReader}, so anything that takes one (a {@code SAXSource}, a
 * {@code Transformer}, an {@code XMLFilter}) can read the format without knowing about it. It
 * accepts only documents that XML with namespaces can also hold.
 */
public final class XonReader implements XMLReader {

  private static final String FEATURES = "http://xml.org/sax/features/";
  private static final String PROPERTIES = "http://xml.org/sax/properties/";

  /**
   * The name of the feature that reports the whitespace between nodes through {@code
   * ignorableWhitespace}, the empty string where nodes touch. It is off by default, because the
   * JDK's Transformer writes such whitespace out as text, which changes mixed content.
   */
  public static final String LAYOUT = "urn:xon:layout";

  /**
   * The name of the feature that repairs a broken document instead of stopping at its first mistake.
   * What comes out is always complete and balanced, and every repair goes to {@link
   * ErrorHandler#error}. A valid document gives the same events either way.
   */
  public static final String BEST_EFFORT = "urn:xon:best-effort";

  private boolean namespaces = true;
  private boolean namespacePrefixes;
  private boolean layout;
  private boolean guess;
  private boolean bestEffort;
  private Style style;
  private ContentHandler contentHandler;
  private LexicalHandler lexicalHandler;
  private DeclHandler declHandler;
  private DTDHandler dtdHandler;
  private EntityResolver entityResolver;
  private ErrorHandler errorHandler;

  @Override
  public boolean getFeature(String name) throws SAXNotRecognizedException {
    return switch (name) {
      case FEATURES + "namespaces" -> namespaces;
      case FEATURES + "namespace-prefixes" -> namespacePrefixes;
      case LAYOUT -> layout;
      case Style.GUESS -> guess;
      case BEST_EFFORT -> bestEffort;
      case FEATURES + "validation",
          FEATURES + "external-general-entities",
          FEATURES + "external-parameter-entities",
          FEATURES + "string-interning" -> false;
      default -> throw new SAXNotRecognizedException(name);
    };
  }

  @Override
  public void setFeature(String name, boolean value)
      throws SAXNotRecognizedException, SAXNotSupportedException {
    switch (name) {
      case FEATURES + "namespaces" -> namespaces = value;
      case FEATURES + "namespace-prefixes" -> namespacePrefixes = value;
      case LAYOUT -> layout = value;
      case Style.GUESS -> guess = value;
      case BEST_EFFORT -> bestEffort = value;
      default -> {
        if (getFeature(name) != value) {
          throw new SAXNotSupportedException(name + " can't be " + value);
        }
      }
    }
  }

  @Override
  public Object getProperty(String name) throws SAXNotRecognizedException {
    return switch (name) {
      case PROPERTIES + "lexical-handler" -> lexicalHandler;
      case PROPERTIES + "declaration-handler" -> declHandler;
      case Style.PROPERTY -> style;
      default -> throw new SAXNotRecognizedException(name);
    };
  }

  @Override
  public void setProperty(String name, Object value)
      throws SAXNotRecognizedException, SAXNotSupportedException {
    try {
      switch (name) {
        case PROPERTIES + "lexical-handler" -> lexicalHandler = (LexicalHandler) value;
        case PROPERTIES + "declaration-handler" -> declHandler = (DeclHandler) value;
        default -> throw new SAXNotRecognizedException(name);
      }
    } catch (ClassCastException e) {
      throw new SAXNotSupportedException(name + " can't be a " + value.getClass().getName());
    }
  }

  @Override
  public void setContentHandler(ContentHandler handler) {
    contentHandler = handler;
  }

  @Override
  public ContentHandler getContentHandler() {
    return contentHandler;
  }

  @Override
  public void setErrorHandler(ErrorHandler handler) {
    errorHandler = handler;
  }

  @Override
  public ErrorHandler getErrorHandler() {
    return errorHandler;
  }

  @Override
  public void setDTDHandler(DTDHandler handler) {
    dtdHandler = handler;
  }

  @Override
  public DTDHandler getDTDHandler() {
    return dtdHandler;
  }

  /** Kept for callers that set one. The format loads nothing from outside, so it is never called. */
  @Override
  public void setEntityResolver(EntityResolver resolver) {
    entityResolver = resolver;
  }

  @Override
  public EntityResolver getEntityResolver() {
    return entityResolver;
  }

  @Override
  public void parse(String systemId) throws IOException, SAXException {
    parse(new InputSource(systemId));
  }

  @Override
  public void parse(InputSource source) throws IOException, SAXException {
    if (source.getCharacterStream() != null) {
      parse(source.getCharacterStream(), source);
      return;
    }
    Charset charset = source.getEncoding() == null
        ? StandardCharsets.UTF_8 : Charset.forName(source.getEncoding());
    if (source.getByteStream() != null) {
      parse(decode(source.getByteStream(), charset), source);
      return;
    }
    if (source.getSystemId() == null) {
      throw new IOException("The input source has no stream and no system identifier");
    }
    URI uri = Path.of("").toUri().resolve(source.getSystemId());
    try (InputStream in = uri.toURL().openStream()) {
      parse(decode(in, charset), source);
    }
  }

  private void parse(Reader in, InputSource source) throws IOException, SAXException {
    style = null;
    if (!guess) {
      parser(in, source).document();
      return;
    }
    StringWriter whole = new StringWriter();
    try {
      in.transferTo(whole);
    } catch (CharacterCodingException e) {
      throw parser(Reader.nullReader(), source).badBytes();
    }
    style = guess(whole.toString()).best();
    parser(new StringReader(whole.toString()), source).document();
  }

  private XonParser parser(Reader in, InputSource source) {
    XonParser.Output out = new XonParser.Output(contentHandler, lexicalHandler, declHandler,
        dtdHandler, errorHandler, namespaces, namespacePrefixes, layout);
    return bestEffort ? new BestEffortParser(in, source, out)
        : new XonParser(in, source, null, out);
  }

  /** Parses once just to look at the layout. If the document is wrong, the real pass will say. */
  static StyleGuess guess(String document) throws IOException {
    StyleGuess found = new StyleGuess();
    try {
      new XonParser(new StringReader(document), new InputSource(), found,
          new XonParser.Output(null, null, null, null, null, true, false, false)).document();
    } catch (SAXException e) {
      // What came before the mistake still counts.
    }
    return found;
  }

  /** Malformed bytes are an error, not a replacement character. */
  private Reader decode(InputStream in, Charset charset) {
    if (bestEffort) {
      return new InputStreamReader(in, charset.newDecoder()
          .replaceWith(BestEffortParser.BAD_BYTES)
          .onMalformedInput(CodingErrorAction.REPLACE)
          .onUnmappableCharacter(CodingErrorAction.REPLACE));
    }
    return new InputStreamReader(in, charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT));
  }
}
