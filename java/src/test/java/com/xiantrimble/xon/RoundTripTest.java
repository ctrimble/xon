package com.xiantrimble.xon;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xiantrimble.xon.XonWriter.Layout;
import com.xiantrimble.xon.Documents.Parser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/** Awkward documents come back equal, and the text stops changing after the first pass. */
class RoundTripTest {

  @ParameterizedTest
  @ValueSource(strings = {
      "<a/>",
      "<a></a>",
      "<a> </a>",
      "<a>\n</a>",
      "<a> <b/> </a>",
      "<p>Hello <b>world</b>!</p>",
      "<p><b>one</b> <i>two</i></p>",
      "<p><b/>tail</p>",
      // Escapes, on both sides
      "<a b='\"' c=\"'\" d='&lt;&amp;&gt;' e='\\'>\" ' \\ \\n &lt;&amp;&gt; ]]&gt; {}[]</a>",
      "<a b='&#9;&#10;&#13; x'>&#9;&#10;&#13; x</a>",
      "<a b=' two  spaces '> two  spaces </a>",
      "<a>\u00e9\u4e2d\ud83d\ude00&#x1F600;\u0085\u2028\ufeff</a>",
      "<\u00e9l\u00e9ment \u540d='x'/>",
      "<a><![CDATA[<b>&amp;</b>]]></a>",
      "<a>x<![CDATA[]]>y<![CDATA[z]]></a>",
      // Namespaces
      "<ns:a xmlns:ns='urn:1' b='1' ns:b='2'><ns:c/></ns:a>",
      "<a xmlns='urn:1'><b xmlns=''><c/></b><b xmlns='urn:2'/></a>",
      "<p:a xmlns:p='urn:1'><p:a xmlns:p='urn:2'/><p:b/></p:a>",
      "<a xmlns:p='urn:1' xmlns:q='urn:1' p:x='1' q:y='2' unused:z='3' xmlns:unused='urn:3'/>",
      "<a xml:lang='en' xml:space='preserve'> </a>",
      // Attribute order, xmlns among the rest
      "<z:r z='1' xmlns:z='urn:z' a='2' xmlns='urn:d' m='3' xmlns:b='urn:b' b:k='4'/>",
      // Comments and processing instructions
      "<!--before--><?p before?><a><!-- in - side */ \"q\" --><?p?><?q  a=\"1\" ?></a><!--after-->",
      "<a><!----></a>",
      "<?xml version='1.0'?><a/>",
      "<?xml version='1.0' standalone='yes'?><a/>",
      "<?xml version='1.0' standalone='no'?><a/>",
      // DTDs
      "<!DOCTYPE a><a/>",
      "<!DOCTYPE a []><a/>",
      "<!DOCTYPE html PUBLIC '-//W3C//DTD XHTML 1.0 Strict//EN' 'xhtml1-strict.dtd'><html>&nbsp;x</html>",
      "<!DOCTYPE a SYSTEM 'has\"quote'><a/>",
      "<!DOCTYPE a [<!ELEMENT a (b?,(c|d)*,e+)><!ELEMENT b EMPTY><!ELEMENT c ANY>"
          + "<!ELEMENT d (#PCDATA)><!ELEMENT e (#PCDATA|b)*>]><a> <e/> </a>",
      "<!DOCTYPE a [<!ATTLIST a i ID #IMPLIED n NMTOKENS #IMPLIED f CDATA #FIXED 'v'"
          + " e (x|y) 'x' z CDATA 'a&#10;b&lt;\"'>]><a n=' 1  2 ' i='k'/>",
      "<!DOCTYPE a [<!ATTLIST a e (x|y) 'x'>]><a e='x'/>",
      "<!DOCTYPE a [<!ATTLIST a n NMTOKENS '&#10; 1  2 &#9;'>]><a n='&#10;1 &#13;'/>",
      "<!DOCTYPE a [<!ATTLIST a xmlns CDATA 'urn:1' xmlns:p CDATA #FIXED 'urn:2'>]><a p:x='1'/>",
      "<!DOCTYPE a [<!NOTATION n PUBLIC 'p'><!NOTATION m SYSTEM 's'><!NOTATION o PUBLIC 'p' 's'>"
          + "<!ENTITY u PUBLIC 'p' 's' NDATA n><!ATTLIST a t NOTATION (n|m) #IMPLIED"
          + " e ENTITY #IMPLIED>]><a t='n' e='u'/>",
      "<!DOCTYPE a [<!ENTITY e 'x &amp; &#38;#60; &#37; \"q\"'><!ENTITY f '&e;&e;'>]><a b='&f;'>&f;</a>",
      "<!DOCTYPE a [<!ENTITY m '<b>one</b> two'>]><a>&m;</a>",
      "<!DOCTYPE a [<!ENTITY ch1 SYSTEM 'ch1.xml'><!ENTITY ch2 PUBLIC 'p' 'ch2.xml'>]>"
          + "<a>x&ch1;y&ch2;</a>",
      "<!DOCTYPE a [<!ENTITY % d 'INCLUDE'><!ENTITY % q '<!ELEMENT a ANY>'>%q;<!--c-->]><a/>",
      "<!DOCTYPE a [<!ENTITY % ext SYSTEM 'x.ent'>%ext;<!ENTITY g 'h'>]><a>&g;</a>",
  })
  void awkwardDocuments(String xml) throws Exception {
    for (Parser parser : Parser.values()) {
      check(parser, xml);
    }
  }

  @ParameterizedTest
  @EnumSource(Parser.class)
  void sampleFiles(Parser parser) throws Exception {
    for (String file : List.of("samples/everything.xml", "pom.xml")) {
      check(parser, Files.readString(Path.of(file)));
    }
  }

  private static void check(Parser parser, String xml) throws Exception {
    List<String> original = Documents.xmlEvents(parser, Documents.text(xml));
    for (Layout layout : Layout.values()) {
      String xon = Documents.xmlToXon(parser, Documents.text(xml), layout);
      String back = Documents.xonToXml(xon);

      assertEquals(original, Documents.xonEvents(xon), xon);
      assertEquals(original, Documents.xmlEvents(parser, Documents.text(back)), xon);

      String again = Documents.xmlToXon(parser, Documents.text(back), layout);
      assertEquals(xon, again);
      assertEquals(back, Documents.xonToXml(again));
      assertEquals(xon, Documents.xonToXon(xon, layout));
    }
  }

  @Test
  void attributesKeepTheirPlace() throws Exception {
    String xml = "<z:r z=\"1\" xmlns:z=\"urn:z\" a=\"2\" xmlns=\"urn:d\" b:k=\"4\" xmlns:b=\"urn:b\"/>";
    assertEquals("z:r z=\"1\" xmlns:z=\"urn:z\" a=\"2\" xmlns=\"urn:d\" b:k=\"4\""
        + " xmlns:b=\"urn:b\"\n", Documents.xmlToXon(xml));
    assertEquals(xml + "\n", Documents.xonToXml(Documents.xmlToXon(xml)));
  }

  /** The JDK's parser swallows these. Apache Xerces reports them, and then they are kept. */
  @Test
  void instructionsInsideTheDoctype() throws Exception {
    String xml = "<!DOCTYPE a [<?p data?>]><a/>";
    check(Parser.APACHE, xml);
    assertTrue(Documents.xmlToXon(Parser.APACHE, Documents.text(xml), Layout.MINIFIED)
        .contains("<?p data?>"));
    assertEquals("<!DOCTYPE a>a",
        Documents.xmlToXon(Parser.JDK, Documents.text(xml), Layout.MINIFIED));
  }

  /**
   * Apache Xerces loses these from an entity's text, both as declared and where it is used. The
   * reader puts them back. The JDK's copy has the same fault, and stays out of this test.
   */
  @ParameterizedTest
  @ValueSource(strings = {
      "<!DOCTYPE a [<!ENTITY e 'x\ud83d\ude00y'>]><a b='&e;'>&e;</a>",
      "<?xml version='1.1'?><!DOCTYPE a [<!ENTITY e '\ud83d\ude00\ud83d\ude01&#1;'>]><a>&e;</a>",
      "<!DOCTYPE a [<!ENTITY e \"\ud83d\ude00 &#x1F601; &f; 'q'\"><!ENTITY f '<b>\ud83d\ude02</b>'>]>"
          + "<a>&e;&f;</a>",
      "<!DOCTYPE a [<!ENTITY % p '<!--\ud83d\ude00-->'>%p;<!ENTITY s SYSTEM '\ud83d\ude00'>"
          + "<!ATTLIST a b CDATA '\ud83d\ude00'>]><a>&s;</a>",
  })
  void charactersBeyondFourDigitsInAnEntity(String xml) throws Exception {
    check(Parser.APACHE, xml);
  }

  @Test
  void entityTextKeepsEveryCharacter() throws Exception {
    assertEquals("<!DOCTYPE a[<!ENTITY e \"x\ud83d\ude00y\">]>a b=\"x\ud83d\ude00y\"[\"x\ud83d\ude00y\"]",
        Documents.xmlToXon(Parser.APACHE, Documents.text(
            "<!DOCTYPE a [<!ENTITY e 'x\ud83d\ude00y'>]><a b='&e;'>&e;</a>"), Layout.MINIFIED));
  }

  /** Files, as bytes, in the encoding they name. */
  @ParameterizedTest
  @CsvSource(delimiter = '~', value = {
      "UTF-8 ~ <a>\u00e9\u4e2d</a>",
      "UTF-8 ~ <?xml version=\"1.0\"?><a>\u00e9\u4e2d</a>",
      "UTF-16 ~ <a>\u00e9\u4e2d</a>",
      "UTF-16 ~ <?xml version=\"1.0\" encoding=\"UTF-16\"?><a>\u00e9\u4e2d</a>",
      "UTF-16LE ~ <?xml version=\"1.0\" encoding=\"UTF-16LE\"?><a>\u4e2d</a>",
      "ISO-8859-1 ~ <?xml version=\"1.0\" encoding=\"iso-8859-1\" standalone=\"no\"?>"
          + "<a b=\"\u00e9&#20013;\">\u00e9&#20013;&#128512;<!--\u00e9--></a>",
      "windows-1252 ~ <?xml version=\"1.0\" encoding=\"windows-1252\"?><a>\u20ac&#20013;</a>",
      "US-ASCII ~ <?xml version=\"1.0\" encoding=\"US-ASCII\"?><a>&#233;</a>",
      "UTF-8 ~ <?xml version=\"1.1\" standalone=\"yes\"?><a b=\"&#1;\">&#1;&#133;&#8232;&#127;</a>",
      "UTF-8 ~ <?xml version=\"1.1\"?><a xmlns:p=\"u\"><b xmlns:p=\"\"/></a>",
  })
  void encodingsAndVersions(String charset, String xml) throws Exception {
    String lines = xml.replace("?><a", "?>\n<a") + "\n";
    byte[] file = lines.getBytes(charset);
    for (Parser parser : Parser.values()) {
      String xon = Documents.xmlToXon(
          parser, new InputSource(new ByteArrayInputStream(file)), Layout.INDENTED);
      ByteArrayOutputStream back = new ByteArrayOutputStream();
      Saxes.toXml(Documents.text(xon), new XmlWriter(back), false);
      assertArrayEquals(file, back.toByteArray(), xon);
      assertEquals(
          Documents.xmlEvents(parser, new InputSource(new ByteArrayInputStream(file))),
          Documents.xonEvents(xon));
    }
  }

  @Test
  void namesThatTheEncodingLacks() throws Exception {
    assertThrows(SAXException.class, () -> Documents.xonToXml(
        "<?xml version=\"1.0\" encoding=\"US-ASCII\"?> \u00e9"));
  }

  /** The JDK's parser stops at this one, though XML allows it. */
  @Test
  void entityThatAnUnreadParameterEntityMayDeclare() throws Exception {
    check(Parser.APACHE, "<!DOCTYPE a [<!ENTITY % ext SYSTEM 'x.ent'>%ext;]><a>&unknown;</a>");
  }

  @Test
  void deepNestingIsNoProblem() throws Exception {
    int depth = 200_000;
    String xon = "a[".repeat(depth) + "\"x\"" + "]".repeat(depth);
    assertEquals(xon, Documents.xonToXon(xon, Layout.MINIFIED));
  }
}
