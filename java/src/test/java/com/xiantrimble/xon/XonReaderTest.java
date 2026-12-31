package com.xiantrimble.xon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xiantrimble.xon.XonWriter.Layout;
import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMResult;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;
import javax.xml.xpath.XPathFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.helpers.AttributesImpl;

class XonReaderTest {

  /** The example this began with, less its braces. */
  @Test
  void theOriginalExample() throws Exception {
    String xon = """
        ns:name attr1="" ns2:attr2="" xmlns:ns="urn:a" xmlns:ns2="urn:b" [
          ns:child1
          ns:child2
        ]
        """;
    assertEquals("""
        <ns:name attr1="" ns2:attr2="" xmlns:ns="urn:a" xmlns:ns2="urn:b">\
        <ns:child1/><ns:child2/></ns:name>
        """, Documents.xonToXml(xon));
  }

  @ParameterizedTest
  @CsvSource(delimiter = '~', quoteCharacter = '`', value = {
      " a ~a",
      "a[]~a",
      " a [ ] ~a",
      "a[\"\"]~a",
      "a [ \"\" \"\" ]~a",
      "a[\"x\"\"y\" \"z\"]~a[\"xyz\"]",
      "a b=\"1\" [ \"x\" ]~a b=\"1\"[\"x\"]",
      "a b=\"1\"[c \"x\"]~a b=\"1\"[c\"x\"]",
      "a[b c]~a[b c]",
      "a[b[]c]~a[b c]",
      "a[b\" \"c]~a[b\" \"c]",
      "a [ li id=\"x\" br \"Hello\" em [ \"Dune\" ] ]~a[li id=\"x\" br\"Hello\"em[\"Dune\"]]",
      "a[b x=\"1\" y c]~a[b x=\"1\" y c]",
      "a[b x=\"1\" y = \"2\" c]~a[b x=\"1\" y=\"2\" c]",
      "a[b x=\"1\" /*c*/ \"d\"]~a[b x=\"1\"/*c*/\"d\"]",
      "a [ /*c*/ <?p d?> <?q?> \"t\" ]~a[/*c*/<?p d?><?q?>\"t\"]",
      "a b = \"\\u00e9\\/\"~a b=\"\u00e9/\"",
      "a[\"\\ud83d\\ude00\"]~a[\"\ud83d\ude00\"]",
      "<!DOCTYPE a [ <!ELEMENT a (b,c)> ]> a~<!DOCTYPE a[<!ELEMENT a (b,c)>]>a",
      "<!DOCTYPE a> a~<!DOCTYPE a>a",
      "<!DOCTYPE a [ ]> a~<!DOCTYPE a>a",
  })
  void sameMeaning(String loose, String minified) throws Exception {
    assertEquals(minified, Documents.xonToXon(loose, Layout.MINIFIED));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "a[/*c*/b/*d*/\"x\"/*e*/]~a[/*c*/b/*d*/\"x\"/*e*/]",
      "a[//c\n//\t\n//  d e\r\"x\"//f\r\n]//~a[/* c *//**//* d e */\"x\"/* f */]/**/",
      "a[/*1\r\n2\r3*/]~a[/*1\n2\n3*/]",
      "a[/*\\n \\\\ * / *\\ /* // \"*/]~a[/*\\n \\\\ * / *\\ /* // \"*/]",
      "a[//*\\/ */ x\n]~a[/* *\\\\/ *\\/ x */]",
      "a[/*/*/ /***/ /* **/]~a[/*/*//***//* **/]",
  })
  void comments(String row) throws Exception {
    sameMeaning(row.split("~")[0], row.split("~")[1]);
    sameMeaning(row.split("~")[1], row.split("~")[1]);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "a[/*--*/]~comment",
      "a[/* - ]~never closes",
      "a[/* *\\/ ]~never closes",
      "a // -----~comment",
      "a[/*\u0001*/]~can't appear",
      "a[/*\ud83d*/]~surrogate",
      "a[# \"c\"]~written /* text */",
      "<!DOCTYPE a[#\"c\"]>a~expected a declaration",
      "<!DOCTYPE a[/*c*/]>a~written <!-- text -->",
      "<!DOCTYPE a[//c\n]>a~written <!-- text -->",
      "<!--c-->a~written /* text */ in XON",
      "a[<!--c-->]~written /* text */ in XON",
      "a[/ b]~but found '/'",
      "<!DOCTYPE a[/]>a~but found '/'",
      "a/*c*/[b]~Move it in front",
      "a//c\n//d\n[b]~Move it in front",
      "a /*c*/ x=\"1\"~Move it in front",
      "a x=\"1\"/*c*/ y=\"2\"~Move it in front",
      "a x/*c*/=\"1\"~Move it in front",
      "a x=/*c*/\"1\"~Move it in front",
      "a[?p/*c*/\"d\"]~an instruction is written <?target data?>",
      "a[<?p/*c*/?>]~expected whitespace or '?>'",
      "<?xml/*c*/version=\"1.0\"?> a~Move it in front",
      "<!DOCTYPE/*c*/a>a~expected whitespace after <!DOCTYPE",
      "<!DOCTYPE a[<!ELEMENT a/*c*/ANY>]>a~expected whitespace after 'a'",
      "<!DOCTYPE a[<!--a--b-->]>a~can't contain \"--\"",
  })
  void mistakesInComments(String row) {
    mistakes(row.split("~")[0], row.split("~")[1]);
  }

  /** Only spaces are dropped from the ends of a value whose type is not CDATA. */
  @Test
  void typedValuesKeepLineBreaks() throws Exception {
    String xon = "<!DOCTYPE a[<!ATTLIST a b NMTOKENS \"&#10; 1  2 &#10;\">]>"
        + "a b=\"  \t1  2\n \"";
    assertTrue(Documents.xonEvents(xon)
        .contains("attribute |  | b | NMTOKENS | specified | \t1 2\n"));
    assertTrue(Documents.xonEvents(xon)
        .contains("attribute declaration | a | b | NMTOKENS | null | \n 1 2 \n"));
    assertEquals(Documents.xonEvents(xon), Documents.xmlEvents(
        Documents.Parser.APACHE, Documents.text(Documents.xonToXml(xon))));
  }

  @Test
  void lineBreaksInTextAreOneCharacter() throws Exception {
    assertEquals("a[\"1\n2\n3\n4\\r\"]",
        Documents.xonToXon("a[\"1\r\n2\r3\n4\\r\"]", Layout.MINIFIED));
  }

  @ParameterizedTest
  @CsvSource(delimiter = '~', quoteCharacter = '`', value = {
      "~no element",
      "a b~only one root",
      "a a~only one root",
      "\"x\"~only allowed inside",
      "title \"Dune\"~only allowed inside",
      "a[~ends inside 'a'",
      "a[b~ends inside 'a'",
      "a[b[]~ends inside 'a'",
      "a[b}]~no curly braces",
      "{a}~no curly braces",
      "a]~but found ']'",
      "a[]]~but found ']'",
      "a[(]~but found '('",
      "a[][]~expected an element but found '['",
      "a[b[][]]~goes right after an element",
      "a[\"x\"[\"y\"]]~goes right after an element",
      "a[b,c]~not commas",
      "a[\"x]~never closes",
      "a[\"x\" b=\"1\" =\"2\"]~Attributes go right after",
      "a[\"x\"] b=\"1\"~only one root",
      "a=\"1\"~Attributes go right after",
      "a[b=\"1\"]~Attributes go right after",
      "a b=\"1\"\"x\"~text needs whitespace",
      "a b=\"1\"c=\"2\"~a name needs whitespace",
      "a[b x=\"1\"c]~a name needs whitespace",
      "a b=\"1\" b=\"2\"~appears twice",
      "a xmlns:p=\"u\" xmlns:q=\"u\" p:x=\"\" q:x=\"\"~under different prefixes",
      "a b=1~double quotes",
      "p:a~not declared",
      "a xmlns:p=\"\"~undeclared in version 1.1",
      "a xmlns:a=\"u\"[a:b:c]~but found ':'",
      "1~but found '1'",
      "a[\"\\q\"]~unknown escape",
      "a[\"\\b\"]~can't appear in XML",
      "a[\"\\u0001\"]~U+0001",
      "a[\"\\u00\"]~four hexadecimal",
      "a[\"\\ud83d\"]~surrogate",
      "a[\"\\ude00\"]~surrogate",
      "a[<?XML x?>]~reserved",
      "a[<?xml version=\"1.0\"?>]~before everything else",
      "a <?xml version=\"1.0\"?>~before everything else",
      "<?xml version=\"1.0\"?> <?xml version=\"1.0\"?> a~only once",
      "<!DOCTYPE a[<?xml version=\"1.0\"?>]>a~before everything else",
      "?xml version=\"1.0\" a~written <?xml version=\"1.0\"?> in XON",
      "<?xml \"version=\\\"1.0\\\"\"?> a~expected '?>'",
      "<?xml version=\"1.0\" b?> a~found 'b'",
      "<?xml version=\"1.0\" a~found 'a'",
      "<?xml versoin=\"1.0\"?> a~<?xml has no 'versoin'",
      "!document version=\"1.0\" a~written <?xml version=\"1.0\"?> in XON",
      "!docktype a a~expected an element but found '!'",
      "!doctype a a~written <!DOCTYPE ...> in XON",
      "!doctype a [ !element a \"ANY\" ] a~written <!DOCTYPE ...> in XON",
      "<!DOCTYPE a [ !element a \"ANY\" ]> a~written <!ELEMENT ...> in XON",
      "<!DOCTYPE a [ !attribute a b ]> a~written <!ATTLIST ...> in XON",
      "a[<?p ?>?>]~?>",
      "a[?p]~an instruction is written <?target data?>",
      "a[<?p ]~never closes",
      "a[<? p?>]~expected a processing instruction target",
      "a[<?p:q?>]~expected whitespace or '?>'",
      "<!DOCTYPE a[&%p;]>a~like %name;",
      "<!DOCTYPE a[&p;]>a~like %name;",
      "<!DOCTYPE a[%p]>a~expected ';' after '%p'",
      "a[%p;]~found '%'",
      "a[&e;]~not declared",
      "a[&e]~written &e; in XON",
      "a[&lt;]~&lt; stands for a character, which goes in a string in XON: \"<\"",
      "a[&amp \"x\"]~goes in a string in XON: \"&\"",
      "a[&#169;]~goes in a string in XON: \"\u00a9\"",
      "a[&#xA;]~goes in a string in XON: \"\\n\"",
      "a[&#0;]~expected an entity name",
      "&e; a~only allowed inside an element",
      "<!DOCTYPE a[<!ENTITY e \"x\">]>a[&e;]~never expands",
      "<!DOCTYPE a[<!ENTITY e SYSTEM \"s\" NDATA n>]>a[&e;]~isn't text",
      "a<!DOCTYPE a>~before the root",
      "<!DOCTYPE a><!DOCTYPE a>a~a second DOCTYPE",
      "<!DOCTYPE a PUBLIC \"p\">a~system identifier",
      "<!DOCTYPE a SYSTEM \"it's \"s\"\">a~expected '>'",
      "<!DOCTYPE a system=\"s\">a~expected '>' at the end of the DOCTYPE",
      "<!DOCTYPE a]>a~expected '>' at the end of the DOCTYPE",
      "<!DOCTYPE a[<!ELEMENT a (b>]>a~content model",
      "<!DOCTYPE a[<!ELEMENT a (b)<!ELEMENT b ANY>]>a~expected '>' at the end of the declaration of 'a'",
      "<!DOCTYPE a[<!ATTLIST a b NOPE #IMPLIED>]>a~attribute type",
      "<!DOCTYPE a[<!ELEMENT a (b c)>]>a~content model",
      "<!DOCTYPE a[<!ELEMENT a (#PCDATA|b\t c)*>]>a~content model",
      "<!DOCTYPE a[<!ATTLIST a b (x y) #IMPLIED>]>a~attribute type",
      "<!DOCTYPE a[<!ATTLIST a b NOTATION (x y) #IMPLIED>]>a~attribute type",
      "<!DOCTYPE a[<!ATTLIST a b CDATA>]>a~expected whitespace after the type of 'b'",
      "<!DOCTYPE a[<!ATTLIST a b CDATA '<'>]>a~Write &lt;",
      "<!DOCTYPE a[<!ENTITY e '100%'>]>a~Write &#37;",
      "<!DOCTYPE a[<!ENTITY e 'a & b'>]>a~expected an entity name after '&'",
      "<!DOCTYPE a[<!ENTITY e 'x>]>a~never closes",
      "<!DOCTYPE a[<!ENTITY e '\u0001'>]>a~U+0001",
      "<!DOCTYPE a[<!ENTITY e '&e;'><!ATTLIST a b CDATA '&e;'>]>a~contains itself",
      "<!DOCTYPE a[<!ENTITY e SYSTEM 's'><!ATTLIST a b CDATA '&e;'>]>a~is in another file",
      "<!DOCTYPE a[%p;<!ATTLIST a b CDATA '&e;'>]>a~is not declared here",
      "<!DOCTYPE a[<!ENTITY % p '<!ELEMENT a'>%p; ANY>]>a~the end of the entity '%p'",
      "<!DOCTYPE a[\"x\"]>a~expected a declaration",
      "<!DOCTYPE a[b]>a~expected a declaration",
      "<!DOCTYPE a[<![INCLUDE[]]>]>a~only allowed in an external DTD",
      "<!DOCTYPE a[<!NOTATION n SYSTEM \"s\"~found the end of the document",
      "<!DOCTYPE a[~never closes",
      "/*c*/<?xml version=\"1.0\"?> a~before everything else",
      "<?xml version=\"2.0\"?> a~version is",
      "<?xml standalone=\"yes\"?> a~need a version",
      "<?xml encoding=\"US-ASCII\"?> a~need a version",
      "<?xml version=\"1.0\" encoding=\"?\"?> a~not an encoding name",
      "<?xml version=\"1.1\"?> a[\"\u0001\"]~has to be escaped",
      "<?xml version=\"1.1\"?> a[\"\\u0000\"]~U+0000",
  })
  void mistakes(String xon, String message) {
    SAXParseException e = assertThrows(SAXParseException.class,
        () -> Documents.xonEvents(xon == null ? "" : xon));
    assertTrue(e.getMessage().contains(message), e.getMessage());
  }

  @Test
  void mistakesSayWhere() {
    SAXParseException e =
        assertThrows(SAXParseException.class, () -> Documents.xonEvents("a [\n  b\n  , ]"));
    assertEquals("3:3", e.getLineNumber() + ":" + e.getColumnNumber());
  }

  /** An empty element ends before the whitespace after it, though the reader has to look past it. */
  @Test
  void emptyElementsEndWhereTheyStand() throws Exception {
    StringBuilder seen = new StringBuilder();
    DefaultHandler2 handler = new DefaultHandler2() {
      private Locator locator;

      @Override
      public void setDocumentLocator(Locator locator) {
        this.locator = locator;
      }

      private void see(String what) {
        seen.append(what).append(' ').append(locator.getLineNumber()).append(':')
            .append(locator.getColumnNumber()).append(", ");
      }

      @Override
      public void startElement(String uri, String localName, String qName, Attributes atts) {
        see("<" + qName);
      }

      @Override
      public void endElement(String uri, String localName, String qName) {
        see("/" + qName);
      }

      @Override
      public void ignorableWhitespace(char[] ch, int start, int length) {
        seen.append(length).append(", ");
      }
    };
    Saxes.connect(Saxes.xonReader(), handler)
        .parse(Documents.text("a [\n  b\n   c x=\"1\"\n\n  d y = \"2\"[ ]]"));
    assertEquals("0, <a 1:4, 3, <b 2:4, /b 2:4, 4, <c 3:11, /c 3:11, 4, <d 5:13, 1, /d 5:15, 0, "
        + "/a 5:16, 0, ", seen.toString());
  }

  @Test
  void badBytesAreAnError() {
    byte[] latin1 = {'a', '[', '"', (byte) 0xE9, '"', ']'};
    assertThrows(SAXParseException.class,
        () -> new XonReader().parse(new InputSource(new ByteArrayInputStream(latin1))));
  }

  /** XSLT and XPath take the format through the ordinary XMLReader interface. */
  @Test
  void worksWithStandardTools() throws Exception {
    String xon = "list xmlns=\"urn:l\" [ item n=\"1\" [ \"one\" ] item n=\"2\" [ \"two\" ] ]";
    String xslt = """
        <xsl:stylesheet version="1.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
            xmlns:l="urn:l">
          <xsl:output method="text"/>
          <xsl:template match="/"><xsl:value-of select="//l:item[@n='2']"/></xsl:template>
        </xsl:stylesheet>
        """;
    StringWriter out = new StringWriter();
    TransformerFactory factory = TransformerFactory.newDefaultInstance();
    factory.newTransformer(new StreamSource(new StringReader(xslt))).transform(
        new SAXSource(new XonReader(), Documents.text(xon)), new StreamResult(out));
    assertEquals("two", out.toString());

    DOMResult dom = new DOMResult();
    factory.newTransformer().transform(
        new SAXSource(new XonReader(), Documents.text(xon)), dom);
    assertEquals("3", XPathFactory.newDefaultInstance().newXPath()
        .evaluate("sum(//@n)", dom.getNode()));
  }

  /** A stylesheet and its input, both in XON, given to the JDK's own XSLT processor. */
  @Test
  void runsAStylesheet() throws Exception {
    StringWriter out = new StringWriter();
    TransformerFactory.newDefaultInstance().newTransformer(sample("reading-list.xsl.xon"))
        .transform(sample("reading-list.xon"), new StreamResult(out));
    assertEquals("<html><head><title>Summer reading</title></head><body><h1>Summer reading</h1><ul>"
        + "<li id=\"time-machine\" class=\"book read\"><em>The Time Machine</em> by H. G. Wells,"
        + " a short one</li>"
        + "<li id=\"dune\" class=\"book read\"><em>Dune</em> by Frank Herbert, a long one"
        + "<p>Worth it for the <strong>worms</strong>.</p></li>"
        + "<li id=\"emma\" class=\"book unread\"><em>Emma</em> by Jane Austen, a long one</li>"
        + "</ul></body></html>", out.toString());
  }

  private static SAXSource sample(String name) throws Exception {
    return new SAXSource(new XonReader(), Documents.text(Files.readString(Path.of("samples", name))));
  }

  @ParameterizedTest
  @ValueSource(strings =
      {"everything.xon", "pom.xon", "reading-list.xon", "reading-list.xsl.xon"})
  void samplesComeBackTheSame(String name) throws Exception {
    String sample = Files.readString(Path.of("samples", name));
    StringWriter out = new StringWriter();
    Saxes.copy(Documents.text(sample), new XonWriter(out, Layout.INDENTED));
    assertEquals(sample, out.toString());
  }

  /** The JDK's serializer would write layout out as text, so a plain reader doesn't report it. */
  @Test
  void layoutStaysOutOfOtherTools() throws Exception {
    String xon = "p [ \"Hello \"\n  b [ \"world\" ]\n  \"!\" ]";
    StringWriter out = new StringWriter();
    TransformerFactory.newDefaultInstance().newTransformer().transform(
        new SAXSource(new XonReader(), Documents.text(xon)), new StreamResult(out));
    assertTrue(out.toString().endsWith("<p>Hello <b>world</b>!</p>"), out.toString());
  }

  /** A pipeline may build events by namespace alone and leave the prefixes to the writer. */
  @Test
  void writerDeclaresWhatAPipelineLeavesOut() throws Exception {
    StringWriter out = new StringWriter();
    XonWriter writer = new XonWriter(out, Layout.MINIFIED);
    AttributesImpl atts = new AttributesImpl();
    atts.addAttribute("urn:b", "x", "", "CDATA", "1");
    atts.addAttribute("", "y", "y", "CDATA", "2");
    writer.startDocument();
    writer.startElement("urn:a", "r", "p:r", atts);
    writer.startElement("urn:a", "c", "", new AttributesImpl());
    writer.endElement("urn:a", "c", "");
    writer.endElement("urn:a", "r", "p:r");
    writer.endDocument();
    assertEquals("p:r ns1:x=\"1\" y=\"2\" xmlns:p=\"urn:a\" xmlns:ns1=\"urn:b\"[p:c]",
        out.toString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"a\u0001", "\ud83d"})
  void writerRefusesWhatXmlCantHold(String text) throws Exception {
    XonWriter writer = new XonWriter(new StringWriter(), Layout.INDENTED);
    writer.startElement("", "a", "a", new AttributesImpl());
    writer.characters(text.toCharArray(), 0, text.length());
    assertThrows(SAXException.class, () -> writer.endElement("", "a", "a"));
  }
}
