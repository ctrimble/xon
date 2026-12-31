package com.xiantrimble.xon;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.xml.sax.SAXException;
import org.xml.sax.ext.Attributes2Impl;
import org.xml.sax.ext.DefaultHandler2;

/** Sends a random document to a handler. The same seed always gives the same document. */
final class RandomDocument {

  private static final String[] NAMES =
      {"a", "b", "item", "x-y", "_z", "n.1", "\u00e9t\u00e9", "\u540d", "title"};
  private static final String[] PREFIXES = {"", "p", "q", "ns"};
  private static final String[] URIS = {"urn:1", "urn:2", "http://example.org/a?b=1&c=\"2\""};
  private static final String[] TEXT = {"a", "word", " ", "  ", "\n", "\n  ", "\t", "\r", "\r\n",
      "\"", "'", "\\", "\\n", "\\u0041", "<", ">", "&", "&amp;", "]]>", "]]", "]", ">", "{", "}",
      "[", "]", "{ x }", "/*", "*/", "#", "\u00e9", "\u4e2d", "\ud83d\ude00", "\u0085", "\u2028",
      "\ufeff", "\ufffd", "%", "%p;"};

  private final Random random;
  private final DefaultHandler2 out;
  private int budget;
  private boolean entities;
  private boolean xml11;
  private boolean ascii; // Names and comments fit any encoding the document may name.

  private RandomDocument(long seed, DefaultHandler2 out) {
    this.random = new Random(seed);
    this.out = out;
    this.budget = 1 + random.nextInt(40);
  }

  static void send(long seed, DefaultHandler2 out) throws SAXException {
    new RandomDocument(seed, out).document();
  }

  private void document() throws SAXException {
    out.startDocument();
    if (chance(2)) {
      xml11 = chance(3);
      out.declaration(xml11 ? "1.1" : "1.0",
          chance(2) ? null : pick("UTF-8", "ISO-8859-1", "US-ASCII", "UTF-16"),
          chance(3) ? null : chance(2) ? "yes" : "no");
      ascii = true;
    } else {
      ascii = false;
    }
    misc();
    if (chance(3)) {
      doctype();
      misc();
    }
    element(Map.of("", ""), 0);
    misc();
    out.endDocument();
  }

  private void doctype() throws SAXException {
    out.startDTD(pick(NAMES), null, chance(2) ? "a.dtd" : null);
    if (chance(2)) {
      out.elementDecl("a", pick("EMPTY", "ANY", "(#PCDATA)", "(#PCDATA|b)*", "((a,b?)|c+)*"));
      out.attributeDecl("nosuch", "x", pick("CDATA", "ID", "(l|r)", "NMTOKENS"), "#IMPLIED", null);
      for (int i = 0; chance(2) && i < 3; i++) {
        out.attributeDecl(pick("nosuch", "other"), "y" + i, "CDATA", chance(4) ? "#FIXED" : null, text(4));
      }
      if (chance(2)) {
        parameterEntities();
      }
      out.internalEntityDecl("int", pick("plain", "\ud83d\ude00x\ud83d\ude00", "a &amp; b", "&#60;", "\"", "100% &other;", "it's \"it\"", "a\nb", "& &a &#1; &lt;"));
      out.externalEntityDecl("ext", chance(2) ? "pub" : null, "ext.xml");
      out.notationDecl("gif", null, "gif");
      out.unparsedEntityDecl("pic", null, "pic.gif", "gif");
      comment();
      entities = true;
    }
    out.endDTD();
  }

  private void parameterEntities() throws SAXException {
    out.internalEntityDecl("%p", "<!ELEMENT none ANY>\n<!-- c --><!ATTLIST none n CDATA 'v'> <?p?>");
    out.externalEntityDecl("%q", null, "q.mod");
    if (chance(2)) {
      out.startEntity("%p");
      out.elementDecl("none", "ANY");
      out.comment(" c ".toCharArray(), 0, 3);
      out.attributeDecl("none", "n", "CDATA", null, "v");
      out.processingInstruction("p", "");
      out.endEntity("%p");
    }
    if (chance(2)) {
      out.skippedEntity("%q");
    }
    instruction();
  }

  private void misc() throws SAXException {
    while (chance(4)) {
      if (chance(2)) {
        comment();
      } else {
        instruction();
      }
    }
  }

  private void element(Map<String, String> inherited, int depth) throws SAXException {
    budget--;
    Map<String, String> scope = new HashMap<>(inherited);
    // An xmlns attribute goes anywhere among the others, as it can in a file.
    List<String[]> attributes = new ArrayList<>();
    List<String> declared = new ArrayList<>();
    for (String prefix : PREFIXES) {
      if (chance(6)) {
        String uri = prefix.isEmpty() && chance(3) ? "" : pick(URIS);
        scope.put(prefix, uri);
        declared.add(prefix);
        attributes.add(new String[] {"", "", NamespaceScopes.declaration(prefix), uri});
      }
    }
    Set<String> used = new HashSet<>();
    for (int i = random.nextInt(5); i > 0; i--) {
      String prefix = pick(List.copyOf(scope.keySet()));
      String name = pick(NAMES);
      String uri = prefix.isEmpty() ? "" : scope.get(prefix);
      if (used.add(uri + ' ' + name)) {
        attributes.add(random.nextInt(attributes.size() + 1),
            new String[] {uri, name, prefix.isEmpty() ? name : prefix + ':' + name, text(4)});
      }
    }
    Attributes2Impl atts = new Attributes2Impl();
    for (String[] a : attributes) {
      atts.addAttribute(a[0], a[1], a[2], "CDATA", a[3]);
    }

    String prefix = pick(List.copyOf(scope.keySet()));
    String name = pick(NAMES);
    String qName = prefix.isEmpty() ? name : prefix + ':' + name;
    for (String p : declared) {
      out.startPrefixMapping(p, scope.get(p));
    }
    out.startElement(scope.get(prefix), name, qName, atts);
    while (budget > 0 && depth < 12 && !chance(3)) {
      switch (random.nextInt(9)) {
        case 0, 1, 2 -> element(scope, depth + 1);
        case 3 -> comment();
        case 4 -> instruction();
        case 5 -> {
          if (entities) {
            out.skippedEntity("ext");
          }
        }
        default -> {
          char[] text = text(6).toCharArray();
          out.characters(text, 0, text.length);
        }
      }
      budget--;
    }
    out.endElement(scope.get(prefix), name, qName);
    for (String p : declared) {
      out.endPrefixMapping(p);
    }
  }

  private void comment() throws SAXException {
    StringBuilder s = new StringBuilder(plain(5));
    while (chance(3)) {
      s.append(pick("*/", "*\\/", "*\\\\/", "*", "/", "\\", "//", "/*", " ", "\n", "\"", "x"));
    }
    if (chance(4)) {
      s = new StringBuilder(" " + s.toString().replace('\n', ' ').strip() + " ");
    }
    char[] text = s.toString().toCharArray();
    out.comment(text, 0, text.length);
  }

  private void instruction() throws SAXException {
    String data = plain(4).replace("?>", "").stripLeading();
    while (!data.isEmpty() && XmlChars.isWhitespace(data.charAt(0))) {
      data = data.substring(1);
    }
    out.processingInstruction(pick("target", "xml-stylesheet", "p"), data);
  }

  /** Text without the characters that XML can't have in a comment, or that ASCII lacks. */
  private String plain(int pieces) {
    return text(pieces).codePoints()
        .filter(c -> c == '\n' || c == '\t' || c >= 0x20 && c < (ascii ? 0x7F : 0x110000))
        .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
        .toString();
  }

  private String text(int pieces) {
    StringBuilder s = new StringBuilder();
    if (xml11 && chance(5)) {
      s.append(pick("\u0001", "\b", "\u001f", "\u007f", "\u0085"));
    }
    for (int i = random.nextInt(pieces); i > 0; i--) {
      s.append(pick(TEXT));
    }
    return s.toString();
  }

  private boolean chance(int in) {
    return random.nextInt(in) == 0;
  }

  private String pick(String... from) {
    String picked = from[random.nextInt(from.length)];
    // Only the arrays of names hold letters beyond ASCII that would need an encoding to match.
    return from == NAMES && ascii && picked.codePointAt(0) > 0x7F ? "a" : picked;
  }

  private String pick(List<String> from) {
    return from.stream().sorted().toList().get(random.nextInt(from.size()));
  }
}
