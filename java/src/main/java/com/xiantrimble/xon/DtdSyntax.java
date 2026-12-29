package com.xiantrimble.xon;

import java.util.Set;
import java.util.regex.Pattern;

/** Checks the pieces of DTD syntax that the format carries as they are. */
final class DtdSyntax {

  private static final Set<String> SIMPLE_TYPES = Set.of("CDATA", "ID", "IDREF", "IDREFS",
      "ENTITY", "ENTITIES", "NMTOKEN", "NMTOKENS");
  private static final Set<String> USES = Set.of("#REQUIRED", "#IMPLIED", "#FIXED");

  private static final Pattern TWO_NAMES =
      Pattern.compile("[^\\s()|,?*+][ \\t\\r\\n]+[^\\s()|,?*+]");

  private final String text;
  private int position;

  private DtdSyntax(String text) {
    this.text = text;
  }

  static String contentModelProblem(String model) {
    if (model.equals("EMPTY") || model.equals("ANY")) {
      return null;
    }
    DtdSyntax s = new DtdSyntax(model);
    return s.group() && s.position == model.length()
        ? null : "'" + model + "' is not an element content model";
  }

  static String attributeProblem(String type, String use, String value) {
    if (!SIMPLE_TYPES.contains(type)) {
      DtdSyntax s = new DtdSyntax(type);
      boolean notation = type.startsWith("NOTATION ");
      s.position = notation ? 9 : 0;
      if (!s.choices(notation) || s.position != type.length()) {
        return "'" + type + "' is not an attribute type";
      }
    }
    if (use != null && !USES.contains(use)) {
      return "'" + use + "' is not one of #REQUIRED, #IMPLIED and #FIXED";
    }
    if ((use == null || use.equals("#FIXED")) != (value != null)) {
      return value == null
          ? "an attribute declaration needs a default, #REQUIRED or #IMPLIED"
          : "an attribute that is " + use + " can't have a default";
    }
    return null;
  }

  /** Taking the whitespace out would join two names into one, which means something else. */
  static String spacingProblem(String syntax) {
    return TWO_NAMES.matcher(syntax).find()
        ? "'" + syntax + "' needs a separator between its names" : null;
  }

  /** Takes out the whitespace, which means nothing here and which XML parsers don't report. */
  static String compact(String syntax) {
    String compact = syntax.replaceAll("[ \\t\\r\\n]+", "");
    return compact.startsWith("NOTATION(") ? "NOTATION " + compact.substring(8) : compact;
  }

  /** The type SAX reports on an attribute, which spells out neither kind of enumeration. */
  static String reportedType(String type) {
    return type.startsWith("NOTATION") ? "NOTATION" : type.startsWith("(") ? "NMTOKEN" : type;
  }

  /**
   * Collapses the spaces in a value whose type is not CDATA, as an XML parser does. Line breaks and
   * tabs stay, since in XML they can only be there as references, which a parser leaves alone.
   */
  static String normalize(String type, String value) {
    return type.equals("CDATA") ? value : value.replaceAll(" +", " ").replaceAll("^ | \\z", "");
  }

  /** '(' item (separator item)* ')' with an occurrence mark, for element and mixed content. */
  private boolean group() {
    if (!take('(')) {
      return false;
    }
    space();
    if (text.startsWith("#PCDATA", position)) {
      position += 7;
      return mixed();
    }
    char separator = 0;
    while (true) {
      space();
      if (peek() == '(' ? !group() : !name(false) || !occurrence()) {
        return false;
      }
      space();
      if (take(')')) {
        return occurrence();
      }
      char c = peek();
      if (c != ',' && c != '|' || separator != 0 && separator != c) {
        return false;
      }
      separator = c;
      position++;
    }
  }

  private boolean mixed() {
    boolean names = false;
    while (true) {
      space();
      if (take(')')) {
        return take('*') || !names;
      }
      if (!take('|')) {
        return false;
      }
      space();
      if (!name(false)) {
        return false;
      }
      names = true;
    }
  }

  private boolean choices(boolean names) {
    if (!take('(')) {
      return false;
    }
    while (true) {
      space();
      if (!name(!names)) {
        return false;
      }
      space();
      if (take(')')) {
        return true;
      }
      if (!take('|')) {
        return false;
      }
    }
  }

  private boolean occurrence() {
    if (!take('?') && !take('*')) {
      take('+');
    }
    return true;
  }

  private boolean name(boolean token) {
    int start = position;
    while (position < text.length()) {
      int c = text.codePointAt(position);
      if (c != ':' && !XmlChars.isNamePart(c)) {
        break;
      }
      position += Character.charCount(c);
    }
    String name = text.substring(start, position);
    return token ? !name.isEmpty() : XmlChars.isQName(name);
  }

  private void space() {
    while (XmlChars.isWhitespace(peek()) && position < text.length()) {
      position++;
    }
  }

  private char peek() {
    return position < text.length() ? text.charAt(position) : 0;
  }

  private boolean take(char c) {
    if (peek() != c) {
      return false;
    }
    position++;
    return true;
  }
}
