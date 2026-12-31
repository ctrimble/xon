package com.xiantrimble.xon;

import java.util.function.IntPredicate;

/**
 * The declarations of a DOCTYPE, which both formats write alike. The predicate says whether a
 * character has to be written as a reference.
 */
final class DtdMarkup {

  private DtdMarkup() {}

  static String element(String name, String model) {
    return "<!ELEMENT " + name + ' ' + model + '>';
  }

  /** What stands for one attribute between {@code <!ATTLIST name} and the end. */
  static String attribute(
      String name, String type, String use, String value, IntPredicate refers) {
    return name + ' ' + type + (use == null ? "" : ' ' + use)
        + (value == null ? "" : ' ' + value(value, refers));
  }

  /** The text is null for an entity in another file, and the notation for one that is text. */
  static String entity(String name, String text, String publicId, String systemId, String notation,
      IntPredicate refers) {
    return "<!ENTITY " + (name.startsWith("%") ? "% " + name.substring(1) : name)
        + (text == null ? externalId(publicId, systemId) : ' ' + text(text, refers))
        + (notation == null ? ">" : " NDATA " + notation + '>');
  }

  static String notation(String name, String publicId, String systemId) {
    return "<!NOTATION " + name + externalId(publicId, systemId) + '>';
  }

  static String externalId(String publicId, String systemId) {
    String text = publicId != null ? " PUBLIC \"" + publicId + '"'
        : systemId != null ? " SYSTEM" : "";
    if (systemId == null) {
      return text;
    }
    char quote = systemId.indexOf('"') < 0 ? '"' : '\'';
    return text + ' ' + quote + systemId + quote;
  }

  private static String value(String value, IntPredicate refers) {
    char quote = quote(value);
    StringBuilder s = new StringBuilder().append(quote);
    value.codePoints().forEach(c -> {
      switch (c) {
        case '&' -> s.append("&amp;");
        case '<' -> s.append("&lt;");
        case '"' -> s.append(quote == '"' ? "&quot;" : "\"");
        case '\n' -> s.append("&#10;");
        case '\t' -> s.append("&#9;");
        default -> character(s, c, refers);
      }
    });
    return s.append(quote).toString();
  }

  /**
   * An entity's text is parsed where the entity is used, so what looks like a reference to another
   * stays one. Any other {@code &} would be a mistake there, unless it is a reference itself.
   */
  private static String text(String text, IntPredicate refers) {
    char quote = quote(text);
    StringBuilder s = new StringBuilder().append(quote);
    for (int i = 0; i < text.length(); ) {
      int c = text.codePointAt(i);
      switch (c) {
        case '&' -> {
          int end = text.indexOf(';', i);
          s.append(end > 0 && XmlChars.isNcName(text.substring(i + 1, end)) ? "&" : "&#38;");
        }
        case '%' -> s.append("&#37;");
        case '"' -> s.append(quote == '"' ? "&#34;" : "\"");
        default -> character(s, c, refers);
      }
      i += Character.charCount(c);
    }
    return s.append(quote).toString();
  }

  /** The quotes that need fewer escapes. */
  private static char quote(String value) {
    return value.indexOf('"') >= 0 && value.indexOf('\'') < 0 ? '\'' : '"';
  }

  private static void character(StringBuilder s, int c, IntPredicate refers) {
    if (refers.test(c)) {
      s.append("&#").append(c).append(';');
    } else {
      s.appendCodePoint(c);
    }
  }
}
