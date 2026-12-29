package com.xiantrimble.xon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.xiantrimble.xon.XonWriter.Layout;
import com.xiantrimble.xon.Documents.Parser;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Every property of the XML Information Set that a document states, one at a time: how it is
 * written, that the reader reports it, and that it comes back in XML. The properties that aren't
 * here follow from these, as GRAMMAR.md lists.
 */
class InfosetTest {

  @ParameterizedTest(name = "{0}")
  @CsvSource(delimiter = '~', quoteCharacter = '`', textBlock = """
      document: children ~ <!--c--><?p?><a/> ~ /*c*/?p"" a ~ comment | c
      document: version ~ <?xml version="1.1"?><a/> ~ !document version="1.1" a ~ document | 1.1 | null | null
      document: no version ~ <a/> ~ a ~ element |  | a | a | prefixes {}
      document: encoding ~ <?xml version="1.0" encoding="US-ASCII"?><a/> ~ !document version="1.0" encoding="US-ASCII" a ~ document | 1.0 | US-ASCII | null
      document: standalone ~ <?xml version="1.0" standalone="no"?><a/> ~ !document version="1.0" standalone="no" a ~ document | 1.0 | null | no
      element: namespace name, local name, prefix ~ <p:a xmlns:p="u"/> ~ p:a xmlns:p="u" ~ element | u | a | p:a | prefixes {p=u}
      element: children ~ <a>x<b/>y</a> ~ a["x"b"y"] ~ text y
      element: attributes ~ <a c="1" b="2"/> ~ a c="1" b="2" ~ attribute |  | c | CDATA | specified | 1
      element: namespace attributes ~ <a xmlns="u"><b xmlns=""/></a> ~ a xmlns="u"[b xmlns=""] ~ attribute | xmlns | xmlns | CDATA | specified |\u0020
      element: namespace undeclared in 1.1 ~ <?xml version="1.1"?><a xmlns:p="u"><b xmlns:p=""/></a> ~ !document version="1.1" a xmlns:p="u"[b xmlns:p=""] ~ element |  | b | b | prefixes {p=}
      attribute: namespace name, local name, prefix ~ <a xmlns:p="u" p:b="1"/> ~ a xmlns:p="u" p:b="1" ~ attribute | u | p:b | CDATA | specified | 1
      attribute: normalized value ~ <a b=" 1&quot;&#x20;"/> ~ a b=" 1\\" " ~ attribute |  | b | CDATA | specified |  1"\u0020
      attribute: specified ~ <!DOCTYPE a [<!ATTLIST a b CDATA "1">]><a/> ~ !doctype a[!attribute a b type="CDATA" default="1"]a ~ attribute |  | b | CDATA | default | 1
      attribute: attribute type ~ <!DOCTYPE a [<!ATTLIST a b ID #IMPLIED>]><a b="1"/> ~ !doctype a[!attribute a b type="ID" use="#IMPLIED"]a b="1" ~ attribute |  | b | ID | specified | 1
      instruction: target, content ~ <a><?t c d?></a> ~ a[?t"c d"] ~ instruction | t | c d
      entity reference: name, system identifier, public identifier ~ <!DOCTYPE a [<!ENTITY e PUBLIC "p" "s">]><a>&e;</a> ~ !doctype a[!entity e public="p" system="s"]a[&e] ~ external entity | e | p | s
      character: character code ~ <a>&#x1F600;&lt;</a> ~ a["\ud83d\ude00<"] ~ text \ud83d\ude00<
      character: element content whitespace ~ <!DOCTYPE a [<!ELEMENT a (b)>]><a> <b/></a> ~ !doctype a[!element a"(b)"]a[" "b] ~ element declaration | a | (b)
      comment: the end of a comment ~ <a><!--*/ *\\/ /* " // \\--></a> ~ a[/**\\/ *\\\\/ /* " // \\*/] ~ comment | */ *\\/ /* " // \\
      comment: content ~ <a><!-- c --></a> ~ a[/* c */] ~ comment |  c\u0020
      doctype: system identifier, public identifier ~ <!DOCTYPE a PUBLIC "p" "s"><a/> ~ !doctype a public="p" system="s" a ~ doctype | a | p | s
      doctype: children ~ <!DOCTYPE a [<?p c?>]><a/> ~ !doctype a[?p"c"]a ~ instruction | p | c
      unparsed entity: name, identifiers, notation name ~ <!DOCTYPE a [<!NOTATION n SYSTEM "m"><!ENTITY e PUBLIC "p" "s" NDATA n>]><a/> ~ !doctype a[!notation n system="m"!entity e public="p" system="s" notation="n"]a ~ unparsed entity | e | p | s | n
      notation: name, identifiers ~ <!DOCTYPE a [<!NOTATION n PUBLIC "p" "s">]><a/> ~ !doctype a[!notation n public="p" system="s"]a ~ notation | n | p | s
      namespace: prefix, namespace name ~ <a xmlns:p="u" xmlns="v"/> ~ a xmlns:p="u" xmlns="v" ~ element | v | a | a | prefixes {=v, p=u}
      """)
  void property(String name, String xml, String xon, String event) throws Exception {
    List<String> original = Documents.xmlEvents(Parser.APACHE, Documents.text(xml));
    assertEquals(xon, Documents.xmlToXon(Parser.APACHE, Documents.text(xml), Layout.MINIFIED));
    List<String> read = Documents.xonEvents(xon);
    assertTrue(read.stream().map(String::strip).toList().contains(event.strip()), read.toString());
    assertEquals(original, read);
    assertEquals(original, Documents.xmlEvents(
        Parser.APACHE, Documents.text(Documents.xonToXml(xon))));
  }
}
