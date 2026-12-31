package com.xiantrimble.xon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xiantrimble.xon.XonWriter.Layout;
import java.io.ByteArrayInputStream;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;

/** Broken documents are repaired as RECOVERY.md says, and valid ones are left alone. */
class BestEffortTest {

  private static final int DOCUMENTS = Integer.getInteger("documents", 1_000);

  private record Repaired(String xon, List<String> repairs) {}

  private static final class Repairs extends DefaultHandler2 {
    final List<String> list = new ArrayList<>();

    @Override
    public void error(SAXParseException e) {
      list.add(e.getLineNumber() + ":" + e.getColumnNumber() + " " + e.getMessage());
    }
  }

  private static Repaired repair(String xon, Layout layout) throws Exception {
    StringWriter out = new StringWriter();
    Repairs repairs = new Repairs();
    Saxes.copy(Documents.text(xon), new XonWriter(out, layout), repairs);
    return new Repaired(out.toString(), repairs.list);
  }

  /** One row for each rule about small mistakes, the prolog and brackets. */
  @ParameterizedTest
  @ValueSource(strings = {
      // Small mistakes
      "a[\"\\q\"]~a[\"\\\\q\"]~unknown escape",
      "a[\"C:\\dir\"]~a[\"C:\\\\dir\"]~unknown escape",
      "a[\"\\u00\"]~a[\"\\\\u00\"]~unknown escape",
      "a[\"\\u0001\"]~a[\"\ufffd\"]~can't appear in XML",
      "a[\"\\ud83d\"]~a[\"\ufffd\"]~can't appear in XML",
      "<?xml version=\"1.1\"?> a[\"\u0001\"]~<?xml version=\"1.1\"?>a[\"\\u0001\"]~escaped",
      "a x='1' y=\"2\"~a x=\"1\" y=\"2\"~double quotes",
      "a x=1 y=2px~a x=\"1\" y=\"2px\"~double quotes",
      "a x=1\" y=\"2\"~a x=\"1\" y=\"2\"~double quotes",
      "a x=0 0 9\" y=\"2\"~a x=\"0 0 9\" y=\"2\"~double quotes",
      "a x=c:#fff\" y=\"2\"~a x=\"c:#fff\" y=\"2\"~double quotes",
      "a[b x=1 \"t\"]~a[b x=\"1\" \"t\"]~double quotes",
      "a x= y=\"2\"~a x=\"\" y=\"2\"~no value",
      "a[b x=]~a[b x=\"\"]~no value",
      "a x=\"1\"y=\"2\"~a x=\"1\" y=\"2\"~needs whitespace",
      "a x=\"1\" x=\"2\"~a x=\"1\"~appears twice",
      "a xmlns:p=\"u\" xmlns:q=\"u\" p:x=\"1\" q:x=\"2\"~a xmlns:p=\"u\" xmlns:q=\"u\" p:x=\"1\"~appears twice",
      "a[x=\"1\" y=\"2\" \"t\"]~a x=\"1\" y=\"2\"[\"t\"]~in front of the '['",
      "a z=\"0\"[x=\"1\" b]~a z=\"0\" x=\"1\"[b]~in front of the '['",
      "a[b[\"t\"]x=\"1\"]~a[b[\"t\"]x[\"1\"]]~isn't right after",
      "a[\"t\" xmlns=\"u\"]~a[\"t\"]~declares a namespace",
      "p:a[p:b]~p:a xmlns:p=\"urn:undeclared:p\"[p:b]~not declared",
      "a[p:b q:x=\"1\"]~a[p:b q:x=\"1\" xmlns:p=\"urn:undeclared:p\" xmlns:q=\"urn:undeclared:q\"]~not declared",
      "a xmlns:p=\"\"~a~undeclared in version 1.1",
      "a xmlns:xml=\"u\"~a~belong only to each other",
      "xmlns:a~a~prefix 'xmlns'",
      "a[p: b]~a[p b]~no name after 'p:'",
      "a[# \"c\"b]~a[/*c*/b]~written /* text */",
      "a[#\"c\nb \"d\"]~a[/*c*/b\"d\"]~closing quote",
      "a[#  why not \nb]~a[/* why not */b]~written /* text */",
      "a[#\nb]~a[/**/b]~written /* text */",
      "!doctype a[#\"c\"]a~<!DOCTYPE a[<!--c-->]>a~written /* text */",
      "a[/*x--y-*/]~a[/*x- -y- */]~XML can't",
      "a // ---\n~a/* - - - */~XML can't",
      "<?xml version=\"1.1\"?> a[/*\u0001*/]~<?xml version=\"1.1\"?>a[/*\ufffd*/]~XML can't",
      "a[/ b * c]~a[b c]~starts nothing",
      "a[/*c*/ */ b]~a[/*c*/b]~starts nothing",
      "a[b[/*  why ]\nc]~a[b[/* why */]c]~never closes. Read as the rest of the line",
      "a[b]/* cut\noff, he~a[b]/* cut\noff, he */~never closes. Read as the rest of the document",
      "a[b]/*~a[b]/**/~never closes",
      "a/*c*/[b]~/*c*/a[b]~Moved in front",
      "a//c\n//d\n[b]~/* c *//* d */a[b]~Moved in front",
      "a[b x=\"1\"/*c*/ y=\"2\"/*d*/ e]~a[/*c*/b x=\"1\" y=\"2\"/*d*/e]~Moved in front",
      "a[b/*c*/{d}]~a[/*c*/b[d]]~Moved in front",
      "a[b x/*c*/=/*d*/\"1\"]~a[/*c*//*d*/b x=\"1\"]~Moved in front",
      "a[/*c*/x=\"1\" b]~/*c*/a x=\"1\"[b]~Moved in front",
      "a[?p/*c*/\"d\"]~a[/*c*/<?p d?>]~Moved in front",
      "<?xml/*c*/version=\"1.0\"?> a~<?xml version=\"1.0\"?>/*c*/a~Moved in front",
      "!doctype/*c*/a//d\n[]a~/*c*//* d */<!DOCTYPE a>a~Moved in front",
      "!doctype a[!element a/*c*/\"ANY\"]a~<!DOCTYPE a[<!--c--><!ELEMENT a ANY>]>a~Moved in front",
      "!doctype a!doctype b[/*]*/!element b\"ANY\"]a~<!DOCTYPE a>a~a second DOCTYPE",
      "a[?p]~a[<?p?>]~an instruction is written <?target data?>",
      "a[?p \" x\n?>y \\\"z\\\"\"]~a[<?p x\n? >y \"z\"?>]~XML can't",
      "a[?p x=\"1\"?>b]~a[<?p x=\"1\"?>b]~an instruction is written <?target data?>",
      "a[?p b] <?q?>~a[<?p?>b]<?q?>~an instruction is written <?target data?>",
      "a[<? p x?>b]~a[b]~needs a name right after it",
      "a[<?p/x?>b]~a[<?p /x?>b]~needs whitespace",
      "a[\n<?p x \nb]~a[<?p x?>b]~the rest of the line",
      "a <?p x \n~a<?p x?>~the rest of the document",
      "a[<?p \u0001?>]~a[<?p \ufffd?>]~can't appear in XML",
      "!foo [ <?p ]?> x ] a~a~means nothing here",
      "a[<?XML x?> b]~a[b]~reserved",
      "a[<?xml version=\"1.0\"?> b]~a[b]~before everything else",
      "!doctype a[<?xml version=\"1.0\"?> <?p?>]a~<!DOCTYPE a[<?p?>]>a~before everything else",
      "?xml version=\"1.0\" a~<?xml version=\"1.0\"?>a~written <?xml version=\"1.0\"?> in XON, not ?xml",
      "?xml version=\"1.0\"?> a~<?xml version=\"1.0\"?>a~written <?xml version=\"1.0\"?> in XON, not ?xml",
      "<?xml version=\"1.0\"\na~<?xml version=\"1.0\"?>a~is missing. Added",
      "<?xml version=\"1.0\" a [ ]~<?xml version=\"1.0\"?>a~is missing. Added",
      "<?xml version=\"1.0?>\na x=\"1\"~<?xml version=\"1.0\"?>a x=\"1\"~closing quote of this string is missing",
      "<?xml version='1.0' b c?>a~<?xml version=\"1.0\"?>a~has only attributes",
      "a[<?xml version=\"1.0\" b c?>d]~a[d]~has only attributes",
      "!document version=\"1.1\" a~<?xml version=\"1.1\"?>a~written <?xml version=\"1.0\"?> in XON, not !document",
      "!doctype a[!entity %p\"\"&%p]a~<!DOCTYPE a[<!ENTITY % p \"\">%p;]>a~written <!DOCTYPE",
      "!doctype a[!entity %p\"\"%p;%]a~<!DOCTYPE a[<!ENTITY % p \"\">%p;]>a~written <!DOCTYPE",
      "a !document version=\"1.0\"~a~before everything else",
      "a[? b]~a[b]~right after it",
      "a[\"x\" &amp; \"y\"]~a[\"x&y\"]~goes in a string in XON",
      "a[&lt &gt &quot &apos]~a[\"<>\\\"'\"]~goes in a string in XON",
      "a[&nbsp]~a[\"&nbsp;\"]~not declared",
      "a[& b]~a[b]~right after it",
      "!doctype a[!entity e\"x\"]a[&e]~<!DOCTYPE a[<!ENTITY e \"x\">]>a[\"&e;\"]~never expands",
      "a{b{\"x\"}}~a[b[\"x\"]]~no curly braces",
      "{a x=\"1\" {b} {c \"t\"}}~a x=\"1\"[b c\"t\"]~no curly braces",
      "a[b, c; d]~a[b c d]~starts nothing",
      "a x=\"1\", y=\"2\"[b]~a x=\"1\" y=\"2\"[b]~starts nothing",
      "a] x=\"1\"[b]~a x=\"1\"[b]~in front of an attribute",
      "a[b ! x=\"1\" ? y=\"2\"]~a[b x=\"1\" y=\"2\"]~in front of an attribute",
      // The prolog
      "/*c*/<?xml version=\"1.0\"?> a~/*c*/a~before everything else",
      "!doctype a[!element a\"ANY\"]!doctype b[!element b\"ANY\"]a~<!DOCTYPE a[<!ELEMENT a ANY>]>a~a second DOCTYPE",
      "a[!doctype a[!element a\"ANY\"]b]~a[b]~before the root",
      "a[!foo bar=\"1\" [b[c]] d]~a[d]~means nothing here",
      "<?xml version=\"3\" standalone=\"no\"?> a~<?xml version=\"1.0\" standalone=\"no\"?>a~version is",
      "<?xml version=\"1.0\" encoding=\"?\"?> a~<?xml version=\"1.0\"?>a~not an encoding name",
      "<?xml version=\"1.0\" foo=\"1\"?> a~<?xml version=\"1.0\"?>a~has no 'foo'",
      "!doctype a public=\"p\" a~<!DOCTYPE a>a~system identifier",
      "!doctype~document~needs the root element's name",
      "!doctype a[!element a\"(b\" !element b\"ANY\"]a~<!DOCTYPE a[<!ELEMENT b ANY>]>a~is dropped",
      "!doctype a[!attribute a b use=\"?\" !foo x!element b\"ANY\"]a~<!DOCTYPE a[<!ELEMENT b ANY>]>a~is dropped",
      "!doctype a[!entity e system=1 public=\"{\"]a[&e]~<!DOCTYPE a>a[\"&e;\"]~is dropped",
      "!doctype a[!attribute a b typo=\"ID\" use=\"#IMPLIED\"]a~<!DOCTYPE a>a~has no 'typo'",
      "!doctype a[\"x\" , [!element a\"ANY\"]a~<!DOCTYPE a[<!ELEMENT a ANY>]>a~among the declarations",
      "!doctype a[!element a\"ANY\" a[b]~<!DOCTYPE a[<!ELEMENT a ANY>]>a[b]~missing in front of this",
      "!doctype a[!element a\"ANY\"~<!DOCTYPE a[<!ELEMENT a ANY>]>document~ends inside the DOCTYPE",
      "<!DOCTYPE a[<!ELEMENT a ANY>]><!DOCTYPE b[<!ELEMENT b ANY>]>a~<!DOCTYPE a[<!ELEMENT a ANY>]>a~a second DOCTYPE",
      "a[<!DOCTYPE a[<!ELEMENT a ANY>]>b]~a[b]~before the root",
      "<!DOCTYPE a PUBLIC \"p\">a~<!DOCTYPE a>a~system identifier",
      "<!DOCTYPE a system=\"s\" [ <!ELEMENT a ANY> ]>a~<!DOCTYPE a[<!ELEMENT a ANY>]>a~rest of the line is dropped",
      "<!DOCTYPE~document~expected whitespace after <!DOCTYPE",
      "<!DOCTYPE [ <!ELEMENT a ANY> ]> a~a~root element name",
      "<!DOCTYPE a[<!ELEMENT a ANY>]a~<!DOCTYPE a[<!ELEMENT a ANY>]>a~is missing. Added",
      "<!DOCTYPE a\na~<!DOCTYPE a>a~expected '>'",
      "<!DOCTYPE a[<!ELEMENT a (b><!ELEMENT b ANY>]>a~<!DOCTYPE a[<!ELEMENT b ANY>]>a~is dropped",
      "<!DOCTYPE a[<!ELEMENT a (b)\n<!ELEMENT b ANY]>a~<!DOCTYPE a[<!ELEMENT a (b)><!ELEMENT b ANY>]>a~'>' at the end of the declaration of 'a' is missing",
      "<!DOCTYPE a[<!ATTLIST a b CDATA '1' c DATA '2'>]>a~<!DOCTYPE a[<!ATTLIST a b CDATA \"1\">]>a~is dropped",
      "<!DOCTYPE a[<!ENTITY e \"x>\n<!ENTITY f \"y\">]>a[&e;]~<!DOCTYPE a[<!ENTITY f \"y\">]>a[\"&e;\"]~never closes. This declaration is dropped",
      "<!DOCTYPE a[<!element a ANY>]>a~<!DOCTYPE a>a~is dropped",
      "<!DOCTYPE a[<![INCLUDE[<!ELEMENT a ANY>]]>]>a~<!DOCTYPE a>a~is dropped",
      "<!DOCTYPE a[<!ENTITY % p '<!ELEMENT a ANY><!ELEMENT b>'>%p;]>a~<!DOCTYPE a[<!ENTITY % p \"<!ELEMENT a ANY><!ELEMENT b>\">]>a~the reference is dropped",
      "<!DOCTYPE a[/*c*/ //d\n]>a~<!DOCTYPE a[<!--c--><!-- d -->]>a~written <!-- text -->",
      "<!DOCTYPE a[!element a \"ANY\" !attribute a b use=\"#IMPLIED\"]>a~<!DOCTYPE a[<!ELEMENT a ANY><!ATTLIST a b CDATA #IMPLIED>]>a~written <!ELEMENT ...> in XON",
      "<!DOCTYPE a[<!ENTITY % p SYSTEM \"s\">&%p; %p]>a~<!DOCTYPE a[<!ENTITY % p SYSTEM \"s\">%p;%p;]>a~written %p; in XON",
      "<!DOCTYPE a[&p; x]>a~<!DOCTYPE a>x[a]~like %name;. Dropped",
      "<!DOCTYPE a[\"x\" [ <!ELEMENT a ANY>]>a~<!DOCTYPE a[<!ELEMENT a ANY>]>a~among the declarations",
      "<!DOCTYPE a[<!ELEMENT a ANY> a[b]~<!DOCTYPE a[<!ELEMENT a ANY>]>a[b]~missing in front of this",
      "<!DOCTYPE a[<!ELEMENT a ANY>~<!DOCTYPE a[<!ELEMENT a ANY>]>document~ends inside the DOCTYPE",
      "<!--c--> a[<!-- d -->]~/*c*/a[/* d */]~written /* text */ in XON",
      "<!DOCTYPE a SYSTEM \"s\">a[&e \"x\"]~<!DOCTYPE a SYSTEM \"s\">a[&e;\"x\"]~written &e; in XON",
      "a[&#169;&#xA9;]~a[\"\u00a9\u00a9\"]~goes in a string in XON",
      "<!DOCTYPE a PUBLIC \"p\" \"s>\nb=\"1\" c~<!DOCTYPE a>b[\"1\"c]~never closes. The rest of the line is dropped",
      "<!DOCTYPE a PUBLIC \"p\" s\"[<!ELEMENT a ANY>]>a~<!DOCTYPE a[<!ELEMENT a ANY>]>a~in quotes",
      "<!DOCTYPE a\n  SYSTEM \"s\"\n  <!ELEMENT a ANY>\n]>a~<!DOCTYPE a SYSTEM \"s\"[<!ELEMENT a ANY>]>a~the '[' in front of the declarations is missing",
      "<!DOCTYPE a[<!ELEMENT a ANY>\n>\n/*c*/ a~<!DOCTYPE a[<!ELEMENT a ANY>]>/*c*/a~the ']' at the end of the declarations is missing",
      "<!DOCTYPE a[<!ELEMENT a ANY>> <!ELEMENT b ANY>]>a~<!DOCTYPE a[<!ELEMENT a ANY><!ELEMENT b ANY>]>a~starts nothing",
      // Brackets
      "~document~no element",
      "\"x\"~document[\"x\"]~in front of the root",
      "\"x\" /*c*/ a[b]~/*c*/a[\"x\"b]~in front of the root",
      "title \"Dune\"~title[\"Dune\"]~only one root",
      "a b/*c*/ c[d]~a[b/*c*/c[d]]~only one root",
      "a[b]/*c*/ c~a[b/*c*/c]~more follows",
      "a[b]]~a[b]~nothing is open",
      "]a~a~nothing is open",
      "a[[b][c]]~a[b c]~goes right after",
      "a[b[c~a[b[c]]~has no ']'",
      "a[b[\"x\"~a[b[\"x\"]]~has no ']'",
      // Strings
      "a[\"cut off, he~a[\"cut off, he\"]~closing quote",
      "a[\"Dune ]~a[\"Dune\"]~closing quote",
      "a[b[\"Dune ] // why\nc[\"t\"]]~a[b[\"Dune\"]/* why */c[\"t\"]]~closing quote",
      "a[b[\"Dune ]/*why*/ \nc[\"t\"]]~a[b[\"Dune\"]/*why*/c[\"t\"]]~closing quote",
      "a[b x=\"http://x.com/ y\nc[\"t\"]]~a[b x=\"http://x.com/ y\" c[\"t\"]]~closing quote",
      "a[\"one /* two */ three\nb[\"t\"]]~a[\"one /* two */ three\"b[\"t\"]]~closing quote",
      "a[b id=\"x[ c ] d[\"y\"]]~a[b id=\"x[ c ] d\"[\"y\"]]~closing quote",
      "a id=\"x y;z [ \"t\" ]~a id=\"x y;z\"[\"t\"]~closing quote",
      "a id=\"x pages=\"4\" b=\"5\"~a id=\"x\" pages=\"4\" b=\"5\"~closing quote",
      "a[\"Hello em x=\"1\"[\"y\"]]~a[\"Hello\"em x=\"1\"[\"y\"]]~closing quote",
      "a[b[Dune\"]c[\"x\"]]~a[b[Dune]c[\"x\"]]~quote",
  })
  void rules(String row) throws Exception {
    String broken = row.split("~")[0];
    String minified = row.split("~")[1];
    String message = row.split("~")[2];
    Repaired repaired = repair(broken, Layout.MINIFIED);
    assertEquals(minified, repaired.xon(), repaired.repairs().toString());
    assertTrue(repaired.repairs().stream().anyMatch(r -> r.contains(message)),
        repaired.repairs().toString());
  }

  /** Where indentation and brackets disagree, and the brackets don't add up. */
  @ParameterizedTest
  @ValueSource(strings = {
      // One missing: in front of text, an element and a bracket
      "ul [|  li [|    em [ `x`|    `y`|  ]|  li|]~ul[li[em[`x`]`y`]li]~3:5",
      "a [|  b [|    c|  b [|    d|  ]|  e|]~a[b[c]b[d]e]~2:3",
      "a [|  b [|    c [|      d|  ]|  e|]~a[b[c[d]]e]~3:5",
      // Two missing, in different places
      "a [|  b [|    c|  b [|    d|  e|]~a[b[c]b[d]e]~2:3 4:3",
      // The indentation has nothing to say
      "a [ b [ c ] d~a[b[c]d]~1:1",
      // One too many: at the end of a line, and on its own
      "a [|  b [|    c [ `x` ] ]|    d|  ]|  e|]~a[b[c[`x`]d]e]~3:15",
      "a [|  b [|    c|    ]|    d|  ]|  e|]~a[b[c d]e]~4:5",
      "a [|  b [ c ] ]|  d|]~a[b[c]d]~2:11",
      "a [|  b [|    c|  ]|]|]~a[b[c]]~6:1",
      // An opening one missing: its partner starts a line, or ends the same one
      "a [|  b x=`1`|    c|    d|  ]|  e|]~a[b x=`1`[c d]e]~2:3",
      "a [|  b [|    c|    d `x` ]|    e|  ]|  f|]~a[b[c d[`x`]e]f]~4:5",
      "a [|  b [|    c [|      d `x` ]|    ]|  ]|  e|]~a[b[c[d[`x`]]]e]~4:7",
      // No indentation at all
      "a [|b [|c|d|]~a[b[c d]]~1:1",
      // Brackets that close several lines at once are fine
      "a [|  b [|    c [|      d ] ] ]|e~a[b[c[d]]e]~4:13",
      "a [|  b [|    c ]|  d ]|  e ]~a[b[c]d e]~4:5",
  })
  void indentationIsAHint(String row) throws Exception {
    String minified = row.split("~")[1];
    String places = row.split("~")[2];
    Repaired repaired = repair(lines(row.split("~")[0]), Layout.MINIFIED);
    assertEquals(lines(minified), repaired.xon(), repaired.repairs().toString());
    assertEquals(places, String.join(" ", repaired.repairs().stream()
        .map(repair -> repair.substring(0, repair.indexOf(' '))).toList()));
  }

  private static String lines(String s) {
    return s.replace('|', '\n').replace('`', '"');
  }

  /** A stray character is reported where it is, not after it. */
  @ParameterizedTest
  @ValueSource(strings = {"=", "]", "}", "?", "!", "&"})
  void strayInFrontOfAttribute(String stray) throws Exception {
    Repaired repaired = repair("a x=\"1\" " + stray + " y=\"2\"", Layout.MINIFIED);
    assertEquals("a x=\"1\" y=\"2\"", repaired.xon());
    assertEquals(List.of("1:9 a stray '" + stray + "' in front of an attribute. Dropped"),
        repaired.repairs());
  }

  /** Quotes missing in several places of one document, among strings that do hold line breaks. */
  @Test
  void missingQuotes() throws Exception {
    String xon = """
        list [
          book id="dune" [
            note [ "Two lines,
          and a second one." ]
            title [ "Dune" ]
            note [ "Two lines,
          and a third." ]
            author [ "Frank Herbert" ]
          ]
          book id="emma" pages="474" [ title [ "Emma" ] ]
        ]
        """;
    assertEquals(xon, repair(xon.replace("Dune\"", "Dune"), Layout.INDENTED).xon());
    assertEquals(xon, repair(xon.replace("dune\"", "dune").replace("Dune\"", "Dune")
        .replace("emma\"", "emma"), Layout.INDENTED).xon());
    assertEquals(xon, repair(xon.replace("\"emma", "emma"), Layout.INDENTED).xon());
    assertEquals(3, repair(xon.replace("dune\"", "dune").replace("Dune\"", "Dune")
        .replace("emma\"", "emma"), Layout.INDENTED).repairs().size());
  }

  @Test
  void badBytes() throws Exception {
    StringWriter out = new StringWriter();
    Repairs repairs = new Repairs();
    byte[] latin1 = {'a', '[', '"', 'c', (byte) 0xE9, '"', ']'};
    Saxes.copy(new InputSource(new ByteArrayInputStream(latin1)),
        new XonWriter(out, Layout.MINIFIED), repairs);
    assertEquals("a[\"c\ufffd\"]", out.toString());
    assertTrue(repairs.list.get(0).contains("bytes"), repairs.list.toString());
  }

  @Test
  void aHandlerCanStillStop() throws Exception {
    XMLReader reader = Saxes.xonReader();
    reader.setFeature(XonReader.BEST_EFFORT, true);
    Saxes.connect(reader, new DefaultHandler2() {
      @Override
      public void error(SAXParseException e) throws SAXException {
        throw e;
      }
    });
    assertThrows(SAXParseException.class, () -> reader.parse(Documents.text("a[b,c]")));
    reader.parse(Documents.text("a[b c]"));
  }

  /** Everything SAX reports, whitespace and positions included, and any complaint. */
  private static final class Everything extends NodeListener {
    final StringBuilder seen = new StringBuilder();
    private final EventRecorder events;
    private Locator locator;

    Everything() {
      this(new EventRecorder());
    }

    private Everything(EventRecorder events) {
      super(events);
      this.events = events;
    }

    @Override
    void beforeNode() {
      seen.append(locator.getLineNumber()).append(':').append(locator.getColumnNumber())
          .append(' ');
    }

    @Override
    public void setDocumentLocator(Locator locator) {
      this.locator = locator;
    }

    @Override
    public void ignorableWhitespace(char[] ch, int start, int length) {
      beforeNode();
      seen.append('"').append(ch, start, length).append("\" ");
    }

    @Override
    public void endPrefixMapping(String prefix) {
      seen.append("end ").append(prefix).append(' ');
    }

    @Override
    public void error(SAXParseException e) {
      seen.append("REPAIR ").append(e.getMessage());
    }

    @Override
    public String toString() {
      return seen + "\n" + events.events();
    }
  }

  static String everything(String xon, boolean bestEffort) throws Exception {
    Everything all = new Everything();
    XMLReader reader = Saxes.xonReader();
    reader.setFeature(XonReader.BEST_EFFORT, bestEffort);
    Saxes.connect(reader, all).parse(Documents.text(xon));
    return all.toString();
  }

  private interface Source {
    void send(long seed, StringWriter out) throws SAXException;
  }

  private static void validStaysTheSame(Source source) throws Exception {
    for (long seed = 0; seed < DOCUMENTS; seed++) {
      StringWriter out = new StringWriter();
      source.send(seed, out);
      String xon = out.toString();
      assertEquals(everything(xon, false), everything(xon, true), "seed " + seed);
    }
  }

  @Test
  void validDocumentsStayTheSame() throws Exception {
    validStaysTheSame((seed, out) ->
        RandomDocument.send(seed, new XonWriter(out, Layout.INDENTED)));
    validStaysTheSame((seed, out) ->
        RandomDocument.send(seed, new XonWriter(out, Layout.MINIFIED)));
  }

  /** Strings side by side after one that isn't text. */
  @Test
  void validStringsStayTheSame() throws Exception {
    for (String valid : List.of("a[/*\n*/ \"\"\"\n\"]", "a[<?p z\n?> \"x\"\"\n\"\"y\"b]",
        "a[b x=\"\n\" \"\"\"\n\"]", "<!DOCTYPE a[<!ELEMENT a\nANY><!ENTITY e \"\n\">]>a[\"x\"\"\n\"]")) {
      assertEquals(everything(valid, false), everything(valid, true));
    }
  }

  /** Indentation at random, tabs and blank lines included, never makes a valid document wrong. */
  @Test
  void validDocumentsStayTheSameHoweverTheyAreIndented() throws Exception {
    validStaysTheSame((seed, out) ->
        RandomDocument.send(seed, new RandomGaps(seed, new XonWriter(out, Layout.INDENTED))));
    validStaysTheSame((seed, out) -> RandomDocument.send(seed, new MessyWriter(seed, out)));
  }

  /** More nodes than are ever held, with indentation that never fits. */
  @Test
  void aLongDocumentWithOddIndentationStaysTheSame() throws Exception {
    StringBuilder xon = new StringBuilder("a [\n  b [\n");
    for (int i = 0; i < Placement.LIMIT; i++) {
      xon.append("c [\n \"x\" ]\n");
    }
    String valid = xon + "]\n]\n";
    assertEquals(everything(valid, false), everything(valid, true));
    List<String> repairs = repair(xon.toString(), Layout.MINIFIED).repairs();
    assertEquals(List.of(
        "2:3 'b' has no ']'. Added at the end. The indentation stops fitting on line 3",
        "1:1 'a' has no ']'. Added at the end. The indentation stops fitting on line 3"), repairs);
  }

  /** Checks that the events make one document, whatever it says. */
  private static final class Balanced extends DefaultHandler2 {
    private final Deque<String> open = new ArrayDeque<>();
    private final Deque<String> prefixes = new ArrayDeque<>();
    private int roots;
    boolean ended;

    @Override
    public void startPrefixMapping(String prefix, String uri) {
      prefixes.push(prefix);
    }

    @Override
    public void endPrefixMapping(String prefix) {
      assertTrue(prefixes.remove(prefix));
    }

    @Override
    public void startElement(String uri, String localName, String qName, Attributes atts) {
      roots += open.isEmpty() ? 1 : 0;
      open.push(qName);
    }

    @Override
    public void endElement(String uri, String localName, String qName) {
      assertEquals(open.pop(), qName);
    }

    @Override
    public void characters(char[] ch, int start, int length) {
      assertFalse(open.isEmpty());
    }

    @Override
    public void endDocument() {
      assertEquals(1, roots);
      assertTrue(open.isEmpty() && prefixes.isEmpty());
      ended = true;
    }
  }

  /** Whatever is wrong, what comes out is a valid document that says the same from then on. */
  private static void survives(String broken) throws Exception {
    try {
      Balanced balanced = new Balanced();
      XMLReader reader = new XonReader();
      reader.setFeature(XonReader.BEST_EFFORT, true);
      Saxes.connect(reader, balanced).parse(Documents.text(broken));
      assertTrue(balanced.ended);

      Repaired repaired = repair(broken, Layout.INDENTED);
      StringWriter copy = new StringWriter();
      Saxes.copy(Documents.text(repaired.xon()), new XonWriter(copy, Layout.INDENTED));
      assertEquals(repaired.xon(), copy.toString());
      Repaired again = repair(repaired.xon(), Layout.INDENTED);
      assertEquals(new Repaired(repaired.xon(), List.of()), again);
      boolean valid = true;
      try {
        Documents.xonEvents(broken);
      } catch (SAXParseException e) {
        valid = false;
      }
      assertEquals(valid, repaired.repairs().isEmpty(), repaired.repairs().toString());
    } catch (Exception | AssertionError e) {
      throw new AssertionError("Broken document:\n" + broken, e);
    }
  }

  private static final String MISTAKES = "[]\"{}=,#/*?!&\\'x 1-:\n%\uffff\ud83d";

  /** Every small mistake at every place: cut off, one character less, and one more. */
  @Test
  void everyMistakeEverywhere() throws Exception {
    for (String xon : SMALL) {
      for (String broken : mistakes(xon)) {
        survives(broken);
      }
    }
  }

  private static final String OLD_PROLOG =
      "<?xml version=\"1.0\"?>\n!doctype a system=\"s\" [\n  !element a \"(b|c)*\"\n"
          + "  !attribute a x type=\"ID\" use=\"#IMPLIED\"\n  !entity e \"t\"\n  !entity f system=\"g\"\n"
          + "  !entity %p \"\"\n  %p\n  !notation n public=\"m\"\n]\na [ &f ]";

  static final List<String> SMALL = List.of(
      "a x=\"1\" xmlns:p=\"u\" [\n  p:b [ \"t\\n\" em [ \"u\" ] ]\n  /*c*/ <?p d?> br\n  \"v\"\n]\n",
      "<?xml version=\"1.0\"?>\n<!DOCTYPE a SYSTEM \"s\" [\n  <!ELEMENT a (b|c)*>\n"
          + "  <!ATTLIST a\n    x ID #IMPLIED\n    y CDATA '1'>\n  <!ENTITY e \"t\">\n  <!ENTITY f SYSTEM \"g\">\n"
          + "  <!ENTITY % p \"<!--c--><?p d?>\">\n  %p;\n  <!--c-->\n  <!NOTATION n PUBLIC \"m\">\n]>\na [ &f; ]",
      OLD_PROLOG,
      "a[b[\"x\"c d=\"\"]\"two\nlines\"]",
      "// one\na x=\"1\" [ // \"two\" [\n  /* thr*\\/ee\n */ b /*\"*/ \"t\" // ] *\\/\n]\n/**/");

  static List<String> mistakes(String xon) {
    List<String> broken = new ArrayList<>();
    for (int i = 0; i <= xon.length(); i++) {
      broken.add(xon.substring(0, i));
      broken.add(xon.substring(i));
      if (i < xon.length()) {
        broken.add(xon.substring(0, i) + xon.substring(i + 1));
      }
      for (char mistake : MISTAKES.toCharArray()) {
        broken.add(xon.substring(0, i) + mistake + xon.substring(i));
      }
      for (String mark : List.of("/*", "*/", "//", "/*c*/")) {
        broken.add(xon.substring(0, i) + mark + xon.substring(i));
      }
    }
    return broken;
  }

  /** Several mistakes at random in random documents. */
  @Test
  void manyMistakesAnywhere() throws Exception {
    for (long seed = 0; seed < DOCUMENTS * 5L; seed++) {
      Random random = new Random(seed);
      StringWriter out = new StringWriter();
      RandomDocument.send(seed, new XonWriter(
          out, random.nextBoolean() ? Layout.INDENTED : Layout.MINIFIED));
      StringBuilder xon = new StringBuilder(out.toString());
      for (int i = 1 + random.nextInt(6); i > 0 && !xon.isEmpty(); i--) {
        int at = random.nextInt(xon.length());
        switch (random.nextInt(4)) {
          case 0 -> xon.deleteCharAt(at);
          case 1 -> xon.insert(at, MISTAKES.charAt(random.nextInt(MISTAKES.length())));
          case 2 -> xon.delete(at, Math.min(xon.length(), at + random.nextInt(20)));
          default -> xon.insert(at, xon.substring(at, Math.min(xon.length(), at + random.nextInt(20))));
        }
      }
      survives(xon.toString());
    }
  }

  /** The samples, each cut off at every place. */
  @ParameterizedTest
  @ValueSource(strings = {"reading-list.xon", "everything.xon"})
  void samplesCutOffAnywhere(String name) throws Exception {
    String sample = Files.readString(Path.of("samples", name));
    for (int i = 0; i < sample.length(); i++) {
      survives(sample.substring(0, i));
    }
  }

  /** Nothing takes much longer because the document is long and very wrong. */
  @ParameterizedTest
  @ValueSource(strings = {"[", "]", "\"", "a[", "a[\"", "\" ]\n", "a [\n ] ]\n", "x=", "{", "\\\"",
      "\"\n\"", "a\"\nb\"", "#", "!a ", "/*", "/* ", "//", "//\n", "a/**/", "a //\n", "/**/", "a /* [", "x/**/", "*/", "a [ \"x\n\" ] ,\n"})
  void longNonsenseIsNoProblem(String piece) throws Exception {
    survives(piece.repeat(100_000 / piece.length()));
    survives("a [\n" + piece.repeat(100_000 / piece.length()));
    survives("a [ \"" + piece.repeat(100_000 / piece.length()) + "*/ b");
  }
}
