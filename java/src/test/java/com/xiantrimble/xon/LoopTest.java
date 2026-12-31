package com.xiantrimble.xon;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.xiantrimble.xon.XonWriter.Layout;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Parsing and writing in a loop gives the same document, byte for byte. */
class LoopTest {

  private static final int DOCUMENTS = Integer.getInteger("documents", 1_000);
  private static final int LOOPS = 5;

  private interface Step {
    String apply(String document) throws Exception;
  }

  private interface Check {
    void run(long seed) throws Exception;
  }

  private static void forRandomDocuments(Check check) {
    for (long seed = 0; seed < DOCUMENTS; seed++) {
      try {
        check.run(seed);
      } catch (Exception | AssertionError e) {
        throw new AssertionError("Random document with seed " + seed, e);
      }
    }
  }

  private static String xon(long seed, Layout layout) throws Exception {
    StringWriter out = new StringWriter();
    RandomDocument.send(seed, new XonWriter(out, layout));
    return out.toString();
  }

  private static String xml(long seed) throws Exception {
    StringWriter out = new StringWriter();
    RandomDocument.send(seed, new XmlWriter(out));
    return out.toString();
  }

  private static void assertStable(String document, Step step) throws Exception {
    String current = document;
    for (int i = 0; i < LOOPS; i++) {
      current = step.apply(current);
      assertEquals(document, current, "pass " + (i + 1));
    }
  }

  @Test
  void nothingIsLostOverSax() {
    forRandomDocuments(seed -> {
      EventRecorder sent = new EventRecorder();
      RandomDocument.send(seed, sent);
      for (Layout layout : Layout.values()) {
        assertEquals(sent.events(), Documents.xonEvents(xon(seed, layout)));
      }
      assertEquals(sent.events(),
          Documents.xmlEvents(Documents.Parser.APACHE, Documents.text(xml(seed))));
    });
  }

  @Test
  void xonAlone() {
    forRandomDocuments(seed -> {
      for (Layout layout : Layout.values()) {
        assertStable(xon(seed, layout), d -> Documents.xonToXon(d, layout));
      }
    });
  }

  @Test
  void xonThroughXml() {
    forRandomDocuments(seed -> assertStable(xon(seed, Layout.INDENTED),
        d -> Documents.xmlToXon(Documents.xonToXml(d))));
  }

  @Test
  void xmlThroughXon() {
    forRandomDocuments(seed -> assertStable(xml(seed),
        d -> Documents.xonToXml(Documents.xmlToXon(d))));
  }

  /** Dropping and adding indentation settles too, though the first pass may drop whitespace. */
  @Test
  void tidyThroughXml() {
    forRandomDocuments(seed -> {
      String tidy = tidyXmlToXon(xml(seed));
      assertStable(tidy, d -> tidyXmlToXon(tidyXonToXml(d)));
      assertStable(tidyXonToXml(tidy), d -> tidyXonToXml(tidyXmlToXon(d)));
    });
  }

  private static String tidyXmlToXon(String xml) throws Exception {
    StringWriter out = new StringWriter();
    Saxes.toXon(Documents.text(xml), new XonWriter(out, Layout.INDENTED), true);
    return out.toString();
  }

  private static String tidyXonToXml(String xon) throws Exception {
    StringWriter out = new StringWriter();
    Saxes.toXml(Documents.text(xon), new XmlWriter(out), true);
    return out.toString();
  }

  /** A DOM may lose something on the first pass, but no more after that. */
  @Test
  void xonThroughDom() {
    forRandomDocumentsThatADomCanHold(seed ->
        assertStable(xonDom(xon(seed, Layout.INDENTED)), LoopTest::xonDom));
  }

  @Test
  void xmlThroughDom() {
    forRandomDocumentsThatADomCanHold(seed -> assertStable(xmlDom(xml(seed)), LoopTest::xmlDom));
  }

  @Test
  void xonThroughDomAndXmlThroughDom() {
    forRandomDocumentsThatADomCanHold(seed -> assertStable(xonDom(xon(seed, Layout.INDENTED)),
        d -> Documents.xmlToXon(xmlDom(Documents.xonToXml(d)))));
  }

  /** A DOM forgets the version, and XML 1.0 has no place for what only 1.1 allows. */
  private static void forRandomDocumentsThatADomCanHold(Check check) {
    forRandomDocuments(seed -> {
      if (!xon(seed, Layout.INDENTED).contains("version=\"1.1\"")) {
        check.run(seed);
      }
    });
  }

  private static String xonDom(String xon) throws Exception {
    StringWriter out = new StringWriter();
    Documents.throughDom(
        Saxes.xonReader(), Documents.text(xon), new XonWriter(out, Layout.INDENTED));
    return out.toString();
  }

  private static String xmlDom(String xml) throws Exception {
    StringWriter out = new StringWriter();
    Documents.throughDom(Saxes.xmlReader(), Documents.text(xml), new XmlWriter(out));
    return out.toString();
  }

  @Test
  void whatADomLoses() throws Exception {
    assertEquals("a [ \"x\" ]\n",
        xonDom("<!DOCTYPE a SYSTEM \"a.dtd\"> a [ \"x\" &gone; ]"));
    assertEquals("r xmlns:p=\"urn:p\" a=\"2\" p:k=\"3\" z=\"1\"\n",
        xonDom("r z=\"1\" xmlns:p=\"urn:p\" a=\"2\" p:k=\"3\""));
  }
}
