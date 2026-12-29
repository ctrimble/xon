package com.xiantrimble.xon;

import java.io.IOException;
import java.lang.reflect.Field;
import org.apache.xerces.impl.XML11DTDScannerImpl;
import org.apache.xerces.impl.XMLDTDScannerImpl;
import org.apache.xerces.parsers.XIncludeAwareParserConfiguration;
import org.apache.xerces.util.XMLStringBuffer;

/**
 * Apache Xerces without a bug that loses text.
 *
 * <p>Xerces 2.12.2 scans an entity's text into two buffers, one with character references expanded
 * and one without. A character beyond U+FFFF goes only into the second, and everything after that
 * uses the first, so {@code <!ENTITY e "x😀">} is reported and expanded as {@code x}. The scanners
 * here put the character into both.
 */
final class XercesConfiguration extends XIncludeAwareParserConfiguration {

  /** The two buffers are private, and the method that fills them is final. */
  private static final Field EXPANDED = buffer("fStringBuffer");
  private static final Field WRITTEN = buffer("fStringBuffer2");

  private static Field buffer(String name) {
    try {
      Field field = XMLDTDScannerImpl.class.getDeclaredField(name);
      field.setAccessible(true);
      return field;
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("This version of Apache Xerces is not the one expected", e);
    }
  }

  /** Only the scan of an entity's text puts such a character into the second buffer. */
  private static void copyToExpanded(XMLDTDScannerImpl scanner, XMLStringBuffer filled, int from) {
    try {
      if (filled == WRITTEN.get(scanner)) {
        ((XMLStringBuffer) EXPANDED.get(scanner))
            .append(filled.ch, filled.offset + from, filled.length - from);
      }
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  private static final class Scanner extends XMLDTDScannerImpl {
    @Override
    protected boolean scanSurrogates(XMLStringBuffer buffer) throws IOException {
      int length = buffer.length;
      boolean valid = super.scanSurrogates(buffer);
      copyToExpanded(this, buffer, length);
      return valid;
    }
  }

  private static final class Scanner11 extends XML11DTDScannerImpl {
    @Override
    protected boolean scanSurrogates(XMLStringBuffer buffer) throws IOException {
      int length = buffer.length;
      boolean valid = super.scanSurrogates(buffer);
      copyToExpanded(this, buffer, length);
      return valid;
    }
  }

  private final Scanner scanner = new Scanner();

  XercesConfiguration() {
    addComponent(scanner);
  }

  @Override
  protected void configurePipeline() {
    super.configurePipeline();
    fCurrentDTDScanner = scanner;
    setProperty(DTD_SCANNER, scanner);
    scanner.setDTDHandler(fDTDProcessor);
    fDTDProcessor.setDTDSource(scanner);
    scanner.setDTDContentModelHandler(fDTDProcessor);
    fDTDProcessor.setDTDContentModelSource(scanner);
  }

  @Override
  protected void configureXML11Pipeline() {
    if (!(fXML11DTDScanner instanceof Scanner11)) {
      fXML11DTDScanner = new Scanner11();
      addXML11Component(fXML11DTDScanner);
    }
    super.configureXML11Pipeline();
  }
}
