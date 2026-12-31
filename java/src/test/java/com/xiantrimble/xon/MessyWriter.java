package com.xiantrimble.xon;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Writes XON as a careless person might, with every freedom the grammar allows. */
final class MessyWriter extends SaxSerializer {

  private static final String[] SPACES =
      {"", " ", "  ", "\n", "\n\n", "\n  ", "\n      ", "\t", "\r\n", "\r\n\t", " \n ",
          "\r", "\n\r", "\r    "};

  private final Random random;
  private final Writer out;
  private final Deque<Boolean> open = new ArrayDeque<>(); // whether each has its bracket yet
  private char last = '[';
  private boolean value; // whether the last token was a string that isn't text
  private boolean lineOpen; // whether a comment goes on to the end of the line
  private boolean inDoctype;
  private String attributesOf; // the element whose <!ATTLIST> is still open

  MessyWriter(long seed, Writer out) {
    this.random = new Random(~seed);
    this.out = out;
  }

  private String space() {
    return SPACES[random.nextInt(SPACES.length)];
  }

  private String someSpace() {
    return SPACES[1 + random.nextInt(SPACES.length - 1)];
  }

  private String sameLine() {
    return List.of("", " ", "\t", "   ").get(random.nextInt(4));
  }

  /** Writes one token or header, after space that is only there for certain where it has to be. */
  private void token(String token, boolean isValue) throws IOException {
    if (attributesOf != null) {
      out.write(space() + '>');
      attributesOf = null;
      last = '>';
    }
    boolean name = "[]\"/<!&%".indexOf(token.charAt(0)) < 0;
    boolean needed = name && (value || "[]\">;".indexOf(last) < 0) || token.startsWith("\"") && value;
    out.write(lineBreak() + (needed ? someSpace() : space()) + token);
    last = token.charAt(token.length() - 1);
    value = isValue;
  }

  private String lineBreak() {
    String lineBreak = lineOpen ? List.of("\n", "\r", "\r\n").get(random.nextInt(3)) : "";
    lineOpen = false;
    return lineBreak;
  }

  private void node(String node) throws IOException {
    child();
    token(node, node.endsWith("\""));
  }

  /** Opens the parent's bracket, if this is the first child. */
  private void child() throws IOException {
    if (!open.isEmpty() && !open.peek()) {
      open.pop();
      open.push(true);
      token("[", false);
    }
  }

  /** An empty pair of brackets, or one around an empty string, is the same as none. */
  private void end(boolean mayHoldText) throws IOException {
    if (!open.peek() && random.nextInt(3) == 0) {
      child();
      if (mayHoldText && random.nextBoolean()) {
        token("\"\"", false);
      }
    }
    if (open.pop()) {
      token("]", false);
    }
  }

  private String attributes(Object... namesAndValues) {
    StringBuilder s = new StringBuilder();
    for (int i = 0; i < namesAndValues.length; i += 2) {
      if (namesAndValues[i + 1] != null) {
        s.append(someSpace()).append(namesAndValues[i]).append(space()).append('=')
            .append(space()).append(string((String) namesAndValues[i + 1]));
      }
    }
    return s.toString();
  }

  private String string(String value) {
    StringBuilder s = new StringBuilder("\"");
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c == '\n' && random.nextBoolean()) {
        s.append(random.nextBoolean() ? "\n" : "\r\n");
      } else if (c < 0x20 && c != '\t' || c == '"' || c == '\\' || random.nextInt(6) == 0) {
        s.append(String.format("\\u%04X", (int) c));
      } else {
        s.append(c);
      }
    }
    return s.append('"').toString();
  }

  @Override
  void writeDocumentStart() {}

  @Override
  void writeDocumentEnd() throws IOException {
    if (!lineOpen || random.nextBoolean()) {
      out.write(lineBreak() + space());
    }
  }

  @Override
  void writeDeclaration(String version, String encoding, String standalone) throws IOException {
    node("<?xml" + attributes(
        "standalone", standalone, "version", version, "encoding", encoding) + space() + "?>");
  }

  @Override
  void writeStart(String name, List<Attribute> attributes) throws IOException {
    List<Object> flat = new ArrayList<>();
    for (Attribute a : attributes) {
      flat.add(a.name());
      flat.add(a.value());
    }
    node(name + attributes(flat.toArray()));
    open.push(false);
  }

  @Override
  void writeEnd(String name) throws IOException {
    end(true);
  }

  @Override
  void writeText(String text, boolean lastChild) throws IOException {
    int split = text.offsetByCodePoints(0, random.nextInt(text.codePointCount(0, text.length()) + 1));
    child();
    token(string(text.substring(0, split)), false);
    token(string(text.substring(split)), false);
  }

  @Override
  void writeComment(String text) throws IOException {
    if (!inDoctype && text.equals(XonParser.lineComment(text)) && text.indexOf('\n') < 0) {
      node("//" + sameLine() + text.strip() + sameLine());
      lineOpen = true;
      value = false;
      return;
    }
    if (inDoctype) {
      node("<!--" + lineBreaks(text) + "-->");
      return;
    }
    StringBuilder s = new StringBuilder();
    Matcher escaped = Pattern.compile("\\*(\\\\*)/").matcher(text);
    while (escaped.find()) {
      escaped.appendReplacement(s, Matcher.quoteReplacement("*\\" + escaped.group(1) + "/"));
    }
    escaped.appendTail(s);
    node("/*" + (random.nextBoolean() ? s : s.toString().replace("\n", random.nextBoolean() ? "\r" : "\r\n")) + "*/");
    value = false;
  }

  @Override
  void writeInstruction(String target, String data) throws IOException {
    node("<?" + target + (data.isEmpty() ? space() : someSpace())
        + (random.nextBoolean() ? data : data.replace("\n", random.nextBoolean() ? "\r" : "\r\n")) + "?>");
  }

  @Override
  void writeEntity(String name) throws IOException {
    node((name.startsWith("%") ? name : "&" + name) + ";");
  }

  @Override
  void writeDoctypeStart(String name, String publicId, String systemId) throws IOException {
    node("<!DOCTYPE" + someSpace() + name + externalId(publicId, systemId));
    value = false;
    open.push(false);
    inDoctype = true;
  }

  @Override
  void writeDoctypeEnd() throws IOException {
    if (!open.peek() && random.nextInt(3) == 0) {
      child();
    }
    if (open.pop()) {
      token("]" + space() + ">", false);
    } else {
      token(">", false);
    }
    inDoctype = false;
  }

  @Override
  void writeElementDeclaration(String name, String model) throws IOException {
    node("<!ELEMENT" + someSpace() + name + someSpace() + model.replace("|", space() + "|" + space())
        .replace("(", "(" + space()) + space() + ">");
  }

  @Override
  void writeAttributeDeclaration(
      String element, String name, String type, String use, String value) throws IOException {
    if (!element.equals(attributesOf) || random.nextBoolean()) {
      node("<!ATTLIST" + someSpace() + element);
    }
    attributesOf = element;
    out.write(someSpace() + name + someSpace() + type.replace("|", space() + "|" + space())
        + (use == null ? "" : someSpace() + use)
        + (value == null ? "" : someSpace() + xmlString(value, false)));
  }

  @Override
  void writeEntityDeclaration(String name, String value, String publicId, String systemId,
      String notation) throws IOException {
    node("<!ENTITY" + someSpace() + name.replace("%", "%" + someSpace())
        + (value != null ? someSpace() + xmlString(value, true) : externalId(publicId, systemId))
        + (notation == null ? "" : someSpace() + "NDATA" + someSpace() + notation) + space() + ">");
  }

  @Override
  void writeNotation(String name, String publicId, String systemId) throws IOException {
    node("<!NOTATION" + someSpace() + name + externalId(publicId, systemId) + space() + ">");
  }

  private String externalId(String publicId, String systemId) {
    String quote = systemId != null && systemId.contains("'") || random.nextBoolean() ? "\"" : "'";
    return (publicId == null ? systemId == null ? "" : someSpace() + "SYSTEM"
        : someSpace() + "PUBLIC" + someSpace() + '"' + publicId + '"')
        + (systemId == null ? "" : someSpace() + quote + systemId + quote);
  }

  /** A value in a declaration, in either kind of quotes. */
  private String xmlString(String value, boolean entity) {
    char quote = random.nextBoolean() ? '"' : '\'';
    boolean refers = !entity || value.indexOf('&') < 0;
    StringBuilder s = new StringBuilder().append(quote);
    for (int i = 0; i < value.length(); ) {
      int c = value.codePointAt(i);
      boolean reference = entity && c == '&' && value.substring(i).matches("(?s)&[a-z]+;.*");
      if (c == '\n' && entity && random.nextBoolean()) {
        s.append(random.nextBoolean() ? "\n" : "\r\n");
      } else if (!reference && (c == quote || c == '&' || c < 0x20 || c == (entity ? '%' : '<')
          || XmlChars.needsReference(c, isXml11()) || refers && random.nextInt(6) == 0)) {
        s.append(random.nextBoolean() ? "&#" + c + ";" : "&#x" + Integer.toHexString(c) + ";");
      } else {
        s.appendCodePoint(c);
      }
      i += Character.charCount(c);
    }
    return s.append(quote).toString();
  }

  private String lineBreaks(String text) {
    return random.nextBoolean() ? text : text.replace("\n", random.nextBoolean() ? "\r" : "\r\n");
  }
}
