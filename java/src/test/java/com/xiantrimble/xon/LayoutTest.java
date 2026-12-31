package com.xiantrimble.xon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xiantrimble.xon.XonWriter.Layout;
import java.io.ByteArrayInputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.helpers.AttributesImpl;
import org.xml.sax.helpers.XMLFilterImpl;

/** What happens to the spacing of a document that someone laid out by hand. */
class LayoutTest {

  private static final int DOCUMENTS = Integer.getInteger("documents", 1_000);

  private static String copy(String xon) throws Exception {
    StringWriter out = new StringWriter();
    Saxes.copy(Documents.text(xon), new XonWriter(out, Layout.INDENTED));
    return out.toString();
  }

  /** The spacing between nodes comes back on the first pass. */
  @Test
  void spacingBetweenNodesIsKept() throws Exception {
    for (long seed = 0; seed < DOCUMENTS; seed++) {
      StringWriter out = new StringWriter();
      RandomDocument.send(seed, new RandomGaps(seed, new XonWriter(out, Layout.INDENTED)));
      String document = out.toString();
      assertEquals(document, copy(document), "seed " + seed);
    }
  }

  /** Spacing inside a tag, escapes and split strings settle on the first pass, losing nothing. */
  @Test
  void everythingElseSettles() throws Exception {
    for (long seed = 0; seed < DOCUMENTS; seed++) {
      StringWriter out = new StringWriter();
      RandomDocument.send(seed, new MessyWriter(seed, out));
      String messy = out.toString();
      String first = copy(messy);
      assertEquals(Documents.xonEvents(messy), Documents.xonEvents(first), "seed " + seed);
      assertEquals(first, copy(first), "seed " + seed);
      EventRecorder sent = new EventRecorder();
      RandomDocument.send(seed, sent);
      assertEquals(sent.events(), Documents.xonEvents(messy), "seed " + seed);
    }
  }

  /** The rules in the README. A | is a line break, and the input has them to spare. */
  @ParameterizedTest
  @ValueSource(strings = {
      "a [|b||c|]~a [|  b||  c|]",
      "a [||b||||c||]~a [|  b||  c|]",
      "a [|b| \t |c|]~a [|  b||  c|]",
      "a [|b||||c|d||e|]~a [|  b||  c|  d||  e|]",
      "a [|b|c|]~a [|  b|  c|]",
      "||a||~a",
      "<?xml version=\"1.0\"?>|||/*c*/||a|| ||<?p q?>||"
          + "~<?xml version=\"1.0\"?>||/*c*/||a||<?p q?>",
      "<!DOCTYPE a [||<!ELEMENT a ANY>||<!--c-->|<!NOTATION n PUBLIC \"p\">|||]>|a"
          + "~<!DOCTYPE a [|  <!ELEMENT a ANY>||  <!--c-->|  <!NOTATION n PUBLIC \"p\">|]>|a",
      // Where the node would have stayed on the line
      "a [ \"t\" ||b [ \"u\" ] \"v\" c [ \"w\" ] ]"
          + "~a [ \"t\"||  b [ \"u\" ]|  \"v\"|  c [ \"w\" ]|]",
      "a [ \"t\" b [ \"u\" ]||\"v\" ]~a [ \"t\" b [ \"u\" ]||  \"v\"|]",
      "a [ b [ \"t\" ]||\"\\n\"||c ]~a [|  b [ \"t\" ]||  \"\\n\"||  c|]",
      // Strings side by side, and empty ones
      "a [ b||\"t\"||\"u\"|c ]~a [|  b||  \"tu\"|  c|]",
      "a [ b|\"t\"||\"u\"||c ]~a [|  b|  \"tu\"||  c|]",
      "a [ b||\"\"|c \"\"||d ||\"\" ]~a [|  b||  c||  d|]",
      "a [ \"\"||b ||\"\" ]~a [|  b|]",
      "a [ b [||] c ]~a [|  b|  c|]",
  })
  void blankLinesStay(String row) throws Exception {
    String formatted = row.split("~")[1].replace('|', '\n') + '\n';
    for (String lineBreak : List.of("\n", "\r\n", "\r")) {
      String xon = row.split("~")[0].replace("|", lineBreak);
      assertEquals(formatted, format(xon, Layout.INDENTED));
      assertFalse(format(xon, Layout.MINIFIED).contains("\n\n"));
    }
    assertEquals(formatted, format(formatted, Layout.INDENTED));
  }

  /** Between the parts of XML's own prolog and the root, XON has its own form only for the comment. */
  @Test
  void prologIsAsInXml() throws Exception {
    String xon = """
        <?xml version="1.0"?>
        <!DOCTYPE book [
          <!ENTITY chapter2 SYSTEM "chapter2.xml">
        ]>
        <?xml-stylesheet type="text/xsl" href="book.xsl"?>
        /* The part XON changes starts here. */
        book id="b1" [
          title [ "Dune" ]
          &chapter2;
        ]
        """;
    assertEquals(xon, copy(xon));
    assertEquals(xon, format(xon, Layout.INDENTED));
    String xml = toXml(xon, true);
    assertTrue(xml.contains("<title>Dune</title>&chapter2;"), xml);
    int root = xon.indexOf("/*");
    assertEquals(xon.substring(0, root).replace("  <!", "<!"), xml.substring(0, xml.indexOf("<!--")));
  }

  /** Declarations of attributes come out as one as long as nothing is in between. A | is a line break. */
  @ParameterizedTest
  @ValueSource(strings = {
      "<!ATTLIST a b CDATA '1'><!ATTLIST a c ID #IMPLIED>~  <!ATTLIST a|    b CDATA \"1\"|    c ID #IMPLIED>",
      "<!ATTLIST a b CDATA '1'><!ATTLIST d c ID #IMPLIED>~  <!ATTLIST a b CDATA \"1\">|  <!ATTLIST d c ID #IMPLIED>",
      "<!ATTLIST a b CDATA '1'><!--c--><!ATTLIST a c ID #IMPLIED>"
          + "~  <!ATTLIST a b CDATA \"1\">|  <!--c-->|  <!ATTLIST a c ID #IMPLIED>",
      "<!ATTLIST a b CDATA '1'>||<!ATTLIST a c ID #IMPLIED>"
          + "~  <!ATTLIST a b CDATA \"1\">||  <!ATTLIST a c ID #IMPLIED>",
      "<!ATTLIST a b CDATA '\"' c (x|y) 'x'>~  <!ATTLIST a|    b CDATA '\"'|    c (x|y) \"x\">",
      "<!ENTITY % p '<!ATTLIST a b CDATA \"1\">'>%p;~  <!ENTITY % p '<!ATTLIST a b CDATA \"1\">'>|  %p;",
      "<!ENTITY e 'a &f; &#38;amp; 100&#37;'>~  <!ENTITY e \"a &f; &amp; 100&#37;\">",
  })
  void declarationsHaveOneForm(String row) throws Exception {
    String choice = "(x|y)";
    String[] both = row.replace(choice, "(x\0y)").split("~");
    String input = "<!DOCTYPE a [" + both[0].replace('|', '\n').replace('\0', '|') + "]>";
    String formatted =
        "<!DOCTYPE a [\n" + both[1].replace('|', '\n').replace('\0', '|') + "\n]>\na\n";
    assertEquals(formatted, format(input + "a", Layout.INDENTED));
    assertEquals(formatted, format(formatted, Layout.INDENTED));
    if (!row.contains("||")) {
      assertEquals(formatted, toXon(input + "<a/>", false));
    }
  }

  /** Blank lines stay where they were, and nothing else depends on the spacing. */
  @Test
  void formattingKeepsOnlyBlankLines() throws Exception {
    for (long seed = 0; seed < DOCUMENTS; seed++) {
      StringWriter out = new StringWriter();
      RandomDocument.send(seed, seed % 2 == 0
          ? new RandomGaps(seed, new XonWriter(out, Layout.INDENTED)) : new MessyWriter(seed, out));
      String document = out.toString();
      String formatted = format(document, Layout.INDENTED);
      String message = "seed " + seed;
      assertEquals(Documents.xonEvents(document), Documents.xonEvents(formatted), message);
      assertEquals(blankLines(document), blankLines(formatted), message);
      assertEquals(formatted, format(formatted, Layout.INDENTED), message);

      // With no blank lines, it is what the writer does when it hears of no spacing at all.
      StringWriter plain = new StringWriter();
      XonWriter writer = new XonWriter(plain, Layout.INDENTED);
      XMLReader reader = new XonReader();
      reader.setFeature("http://xml.org/sax/features/namespace-prefixes", true);
      Saxes.guessStyle(reader, writer);
      Saxes.connect(reader, writer).parse(Documents.text(document));
      if (!blankLines(document).contains("blank")) {
        assertEquals(plain.toString(), formatted, message);
      }
    }
  }

  private static String format(String xon, Layout layout) throws Exception {
    StringWriter out = new StringWriter();
    Saxes.format(Documents.text(xon), new XonWriter(out, layout));
    return out.toString();
  }

  /** The nodes in order, with "blank" between those that have a blank line between them. */
  private static List<String> blankLines(String xon) throws Exception {
    List<String> nodes = new ArrayList<>();
    boolean[] blank = new boolean[1];
    DefaultHandler2 ignored = new DefaultHandler2();
    Saxes.connect(Saxes.xonReader(), new NodeListener(ignored) {
      private void node(String kind) {
        boolean first = nodes.isEmpty() || nodes.get(nodes.size() - 1).equals("[");
        if (blank[0] && !first && !kind.equals("]")
            && !(kind.equals("text") && nodes.get(nodes.size() - 1).equals("text"))) {
          nodes.add("blank");
        }
        if (!kind.equals("text") || !nodes.get(nodes.size() - 1).equals("text")) {
          nodes.add(kind);
        }
        blank[0] = false;
      }

      @Override
      void beforeNode() {
        node("node");
      }

      @Override
      public void startElement(String uri, String localName, String qName, Attributes atts) {
        node("node");
        nodes.add("[");
      }

      @Override
      public void startDTD(String name, String publicId, String systemId) {
        node("node");
        nodes.add("[");
      }

      @Override
      public void endElement(String uri, String localName, String qName) {
        node("]");
      }

      @Override
      public void endDTD() {
        node("]");
      }

      @Override
      public void endDocument() {}

      @Override
      public void characters(char[] ch, int start, int length) {
        if (length > 0) {
          node("text");
        }
      }

      @Override
      public void ignorableWhitespace(char[] ch, int start, int length) {
        String gap = new String(ch, start, length).replace("\r\n", "\n").replace('\r', '\n');
        blank[0] |= gap.indexOf('\n') != gap.lastIndexOf('\n');
      }
    }).parse(Documents.text(xon));
    return nodes;
  }

  /** Blank lines in the indentation of XML become blank lines in XON, and the other way round. */
  @Test
  void blankLinesGoThroughXml() throws Exception {
    String xml = """
        <?xml version="1.0"?>
        <a>
          <b/>

          <!--c-->
          <d x="1">t<i>u</i>

          <i>v</i></d>

          <e xml:space="preserve">

            <f/>

            <g/></e>
        </a>
        """;
    String xon = """
        <?xml version="1.0"?>
        a [
          b

          /*c*/
          d x="1" [ "t" i [ "u" ] "\\n\\n  " i [ "v" ] ]

          e xml:space="preserve" [ "\\n\\n    "
            f "\\n\\n    "
            g
          ]
        ]
        """;
    StringWriter out = new StringWriter();
    Saxes.toXon(Documents.text(xml.replace("  <b/>", "\n\n  <b/>\n")),
        new XonWriter(out, Layout.INDENTED), true);
    assertEquals(xon, out.toString());
    assertEquals(xon, format(xon, Layout.INDENTED));
    out = new StringWriter();
    Saxes.toXml(Documents.text(xon.replace("a [", "a [\n")), new XmlWriter(out), true);
    assertEquals(xml, out.toString());
  }

  private static Style style(Random random) {
    int[] widths = {Style.ONE_LINE, Style.OWN_LINES, 10, 25, 40, 60, 100};
    String[] indents = {"  ", "    ", "\t"};
    return new Style(indents[random.nextInt(3)], widths[random.nextInt(widths.length)],
        random.nextBoolean(), indents[random.nextInt(3)]);
  }

  /** Whatever style a file was written in, guessing the style writes the same bytes again. */
  @Test
  void guessedStyleReproducesTheFile() throws Exception {
    for (long seed = 0; seed < DOCUMENTS; seed++) {
      Style style = style(new Random(seed));
      StringWriter xon = new StringWriter();
      XonWriter xonWriter = new XonWriter(xon, Layout.INDENTED);
      xonWriter.setStyle(style);
      RandomDocument.send(seed, xonWriter);
      assertEquals(xon.toString(), copy(xon.toString()), "seed " + seed + ", " + style);

      StringWriter xml = new StringWriter();
      XmlWriter xmlWriter = new XmlWriter(xml);
      xmlWriter.setStyle(style);
      RandomDocument.send(seed, xmlWriter);
      StringWriter again = new StringWriter();
      XmlWriter againWriter = new XmlWriter(again);
      XMLReader reader = Saxes.xmlReader();
      Saxes.guessStyle(reader, againWriter);
      Saxes.connect(reader, againWriter).parse(Documents.text(xml.toString()));
      assertEquals(xml.toString(), again.toString(), "seed " + seed + ", " + style);
    }
  }

  /** The style survives the other format as well. */
  @Test
  void guessedStyleIsStableAcrossFormats() throws Exception {
    for (long seed = 0; seed < DOCUMENTS; seed++) {
      StringWriter xml = new StringWriter();
      XmlWriter writer = new XmlWriter(xml);
      writer.setStyle(style(new Random(seed)));
      RandomDocument.send(seed, writer);
      String current = there(xml.toString());
      String back = back(current);
      for (int i = 0; i < 3; i++) {
        assertEquals(current, there(back), "seed " + seed);
        assertEquals(back, back(current), "seed " + seed);
        current = there(back);
        back = back(current);
      }
    }
  }

  private static String there(String xml) throws Exception {
    StringWriter out = new StringWriter();
    Saxes.toXon(Documents.text(xml), new XonWriter(out, Layout.INDENTED), false);
    return out.toString();
  }

  private static String back(String xon) throws Exception {
    StringWriter out = new StringWriter();
    Saxes.toXml(Documents.text(xon), new XmlWriter(out), false);
    return out.toString();
  }

  @ParameterizedTest
  @CsvSource(delimiter = '~', quoteCharacter = '`', value = {
      "<a b='1'/> ~ 100 ~ false",
      "<a b='1' c='2'/> ~ 100 ~ false",
      "<a b='1'| c='2'/> ~ 0 ~ true",
      "<a| b='1'| c='2'/> ~ 0 ~ false",
      "<a><b c='1' d='2'/><b| c='12345678901234567890'| d='12345678901234567890'/></a> ~ 13 ~ false",
      "<a><b c='1' d='2'/><b| c='1'| d='2'/><b c='1' d='2'/></a> ~ 100 ~ false",
      "<a b='1' c='2'| d='3' e='4'/> ~ 100 ~ false",
  })
  void guesses(String xml, int width, boolean hanging) { // | stands for a line break
    Style style = StyleGuess.ofXml(xml.replace('|', '\n')).best();
    assertEquals(width, style.attributeWidth());
    assertEquals(hanging, style.hanging());
  }

  @Test
  void guessesIndentation() throws Exception {
    assertEquals("\t", StyleGuess.ofXml("<a>\n\t<b>\n\t\t<c/>\n\t</b>\n</a>").best().indent());
    assertEquals("    ",
        XonReader.guess("a [\n    b\n    c [\n        d\n    ]\n]").best().indent());
  }

  /** Places that count only when no others do. A | is a line break and a ^ is a tab. */
  @ParameterizedTest
  @ValueSource(strings = {
      "a [|^\"t\"|]",
      "a [ \"t\" b [ c ] d|^\"u\"|]",
      "<!DOCTYPE a [|^<!ELEMENT a ANY>|^<?p q?>|]>|a",
      "a [ \"t\" b [ \"u\"||^c [ \"v\" ]|] ]",
      "a [ \"t\"|^<?p?>|\"u\" ]",
  })
  void guessesIndentationFromLittle(String row) throws Exception {
    String xon = row.replace('|', '\n').replace('^', '\t');
    assertEquals("\t", XonReader.guess(xon).best().indent());
    assertEquals("  ", XonReader.guess(xon.replace("\t", "")).best().indent());
    String formatted = format(xon, Layout.INDENTED);
    assertEquals(formatted, format(formatted, Layout.INDENTED));
  }

  /** A carriage return ends a line too, so it indents nothing. */
  @Test
  void carriageReturnsAreNoIndentation() throws Exception {
    assertEquals("a [\n  b\n  c\n]\n", format("a [\n\rb c ]", Layout.INDENTED));
    assertEquals("a [\n\tb\n\tc\n]\n", format("a [\r\tb\r\tc\r]", Layout.INDENTED));
    assertEquals("a [\n  b\n]\n", toXon("<a>\n\r<b/>\n</a>", true));
    assertEquals("a [\n\tb\n\t  x=\"1\"\n\t  y=\"2\"\n]\n",
        toXon("<a>\r\t<b\r\t  x='1'\r\t  y='2'/>\r</a>", true));
  }

  @Test
  void usualPlacesSettleTheIndentation() throws Exception {
    assertEquals("   ",
        XonReader.guess("a [\n   b\n\t\"t\"\n\t\"u\"\n]").best().indent());
  }

  /** Going to XML and back settles too, whatever style the document starts with. */
  @Test
  void anyStyleSettlesThroughXml() throws Exception {
    for (long seed = 0; seed < DOCUMENTS; seed++) {
      StringWriter out = new StringWriter();
      RandomDocument.send(seed, seed % 2 == 0
          ? new RandomGaps(seed, new XonWriter(out, Layout.INDENTED)) : new MessyWriter(seed, out));
      for (boolean tidy : new boolean[] {false, true}) {
        String xml = toXml(out.toString(), tidy);
        String xon = toXon(xml, tidy);
        String nextXml = toXml(xon, tidy);
        assertEquals(xon, toXon(nextXml, tidy), "seed " + seed);
        assertEquals(nextXml, toXml(toXon(nextXml, tidy), tidy), "seed " + seed);
        assertEquals(xon, format(xon, Layout.INDENTED), "seed " + seed);
      }
    }
  }

  private static String toXml(String xon, boolean tidy) throws Exception {
    StringWriter out = new StringWriter();
    Saxes.toXml(Documents.text(xon), new XmlWriter(out), tidy);
    return out.toString();
  }

  private static String toXon(String xml, boolean tidy) throws Exception {
    StringWriter out = new StringWriter();
    Saxes.toXon(Documents.text(xml), new XonWriter(out, Layout.INDENTED), tidy);
    return out.toString();
  }

  @Test
  void byteOrderMarkIsNoIndentation() throws Exception {
    assertEquals("\t",
        XonReader.guess("\ufeffa [\n\tb\n]").best().indent());
    assertEquals("\t", StyleGuess.ofXml("\ufeff<a>\n\t<b/>\n</a>").best().indent());
    StringWriter out = new StringWriter();
    Saxes.toXon(new InputSource(new ByteArrayInputStream(
            "\ufeff<a>\n\t<b/>\n</a>".getBytes(StandardCharsets.UTF_8))),
        new XonWriter(out, Layout.INDENTED), true);
    assertEquals("a [\n\tb\n]\n", out.toString());
  }

  /** Passes elements on, dropping those named "drop" and adding a "new" one before "before". */
  private static final class Edit extends XMLFilterImpl {
    private int dropping;

    @Override
    public void startElement(String uri, String localName, String qName, Attributes atts)
        throws SAXException {
      if (qName.equals("drop")) {
        dropping++;
      }
      if (dropping > 0) {
        return;
      }
      if (qName.equals("before")) {
        AttributesImpl added = new AttributesImpl();
        added.addAttribute("", "x", "x", "CDATA", "1");
        super.startElement("", "new", "new", added);
        super.endElement("", "new", "new");
      }
      super.startElement(uri, localName, qName, atts);
    }

    @Override
    public void endElement(String uri, String localName, String qName) throws SAXException {
      if (dropping == 0) {
        super.endElement(uri, localName, qName);
      }
      if (qName.equals("drop")) {
        dropping--;
      }
    }
  }

  /** An edit in the middle of a file laid out by hand touches only its own lines. */
  @Test
  void editsLeaveTheRestAlone() throws Exception {
    String xon = """
        list [    odd

           one [ "1" ]
           drop

           before [ "2" ]
           c   ]
        """;
    Edit edit = new Edit();
    edit.setParent(Saxes.xonReader());
    StringWriter out = new StringWriter();
    edit.setContentHandler(new XonWriter(out, Layout.INDENTED));
    edit.parse(Documents.text(xon));
    assertEquals("""
        list [    odd

           one [ "1" ]

           new x="1"
           before [ "2" ]
           c   ]
        """, out.toString());
  }

  /** Text on the same line as an empty element, or a comment, would look as if it belonged to it. */
  @ParameterizedTest
  @CsvSource(delimiter = '~', quoteCharacter = '`', value = {
      "<p>a<br/>b</p> ~ p [ \"a\" br|  \"b\"|]|",
      "<p>a<b x='1'/>c<i>d</i></p> ~ p [ \"a\" b x=\"1\"|  \"c\"|  i [ \"d\" ]|]|",
      "<p>a<b x='1'/> <i/></p> ~ p [ \"a\" b x=\"1\"|  \" \"|  i|]|",
      "<p>a<b>c</b> d</p> ~ p [ \"a\" b [ \"c\" ] \" d\" ]|",
      "<p><!--a-->b<?c d?>e</p> ~ p [|  /*a*/|  \"b\"|  <?c d?>|  \"e\"|]|",
      "<p>|  <b/>|  <i/>|</p> ~ p [ \"\\n  \"|  b \"\\n  \"|  i \"\\n\"|]|",
  })
  void textAfterAnEmptyElementStartsALine(String xml, String xon) throws Exception {
    String expected = xon.replace('|', '\n');
    assertEquals(expected, Documents.xmlToXon(xml.replace('|', '\n')));
    assertEquals(expected, copy(expected));
  }

  /** XON needs a space where XML has none, and that space isn't text. */
  @Test
  void neighborsStayApart() throws Exception {
    assertEquals("a[b c]", Documents.xmlToXon(
        Documents.Parser.APACHE, Documents.text("<a><b/><c/></a>"), Layout.MINIFIED));
    assertEquals("a[b\" \"c]", Documents.xmlToXon(
        Documents.Parser.APACHE, Documents.text("<a><b/> <c/></a>"), Layout.MINIFIED));
    assertEquals("<a><b/><c/></a>\n", Documents.xonToXml("a[b c]"));
    assertEquals("<a><b/> <c/></a>\n", Documents.xonToXml("a[b\" \"c]"));
    assertEquals("a [b c]", copy("a[b c]"));
  }

  /** A carriage return on its own ends a line too, so attributes under it don't drift. */
  @Test
  void carriageReturnsOnTheirOwn() throws Exception {
    String xon = "a [\r  b c=\"1\" d=\"2\"\r]\r";
    for (int i = 0; i < 3; i++) {
      StringWriter out = new StringWriter();
      XonWriter writer = new XonWriter(out, Layout.INDENTED);
      writer.setAttributeWidth(Style.OWN_LINES);
      Saxes.copy(Documents.text(xon), writer);
      xon = out.toString();
      assertEquals("a [\r  b\n      c=\"1\"\n      d=\"2\"\r]\r", xon);
    }
  }

  /** A name may start with U+FEFF, but at the start of a file that is a byte order mark. */
  @Test
  void rootNamedLikeAByteOrderMark() throws Exception {
    for (Layout layout : Layout.values()) {
      StringWriter out = new StringWriter();
      XonWriter writer = new XonWriter(out, layout);
      writer.startDocument();
      writer.startElement("", "\ufeffa", "\ufeffa", new AttributesImpl());
      writer.endElement("", "\ufeffa", "\ufeffa");
      writer.endDocument();
      assertTrue(Documents.xonEvents(out.toString()).get(0).contains("| \ufeffa |"),
          out.toString());
      assertEquals(out.toString(), Documents.xonToXon(out.toString(), layout));
    }
  }
}
