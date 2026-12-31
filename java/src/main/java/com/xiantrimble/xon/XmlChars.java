package com.xiantrimble.xon;

import java.util.Map;

/** The character classes of XML, which this format shares. */
final class XmlChars {

  /** What XML's own five entities stand for. */
  static final Map<String, String> PREDEFINED =
      Map.of("amp", "&", "lt", "<", "gt", ">", "quot", "\"", "apos", "'");

  private XmlChars() {}

  static boolean isWhitespace(int c) {
    return c == ' ' || c == '\n' || c == '\t' || c == '\r';
  }

  /** Whether whitespace has a blank line in it, which takes two line breaks. */
  static boolean hasBlankLine(CharSequence whitespace) {
    int breaks = 0;
    for (int i = 0; i < whitespace.length(); i++) {
      char c = whitespace.charAt(i);
      if (c == '\n' && !(i > 0 && whitespace.charAt(i - 1) == '\r') || c == '\r') {
        breaks++;
      }
    }
    return breaks > 1;
  }

  static boolean isWhitespace(CharSequence s) {
    for (int i = 0; i < s.length(); i++) {
      if (!isWhitespace(s.charAt(i))) {
        return false;
      }
    }
    return true;
  }

  /** XML 1.1 adds the control characters, though only as references. */
  static boolean isChar(int c, boolean xml11) {
    return xml11 && c > 0 && c < 0x20
        || c >= 0x20 && c <= 0xD7FF
        || c == '\t' || c == '\n' || c == '\r'
        || c >= 0xE000 && c <= 0xFFFD
        || c >= 0x10000 && c <= 0x10FFFF;
  }

  /** NameStartChar without the colon, which only ever separates a prefix. */
  static boolean isNameStart(int c) {
    return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_'
        || c >= 0xC0 && c <= 0x2FF && c != 0xD7 && c != 0xF7
        || c >= 0x370 && c <= 0x1FFF && c != 0x37E
        || c >= 0x200C && c <= 0x200D
        || c >= 0x2070 && c <= 0x218F
        || c >= 0x2C00 && c <= 0x2FEF
        || c >= 0x3001 && c <= 0xD7FF
        || c >= 0xF900 && c <= 0xFDCF
        || c >= 0xFDF0 && c <= 0xFFFD
        || c >= 0x10000 && c <= 0xEFFFF;
  }

  static boolean isNamePart(int c) {
    return isNameStart(c)
        || c >= '0' && c <= '9' || c == '-' || c == '.' || c == 0xB7
        || c >= 0x300 && c <= 0x36F
        || c >= 0x203F && c <= 0x2040;
  }

  static boolean isNcName(String s) {
    if (s.isEmpty() || !isNameStart(s.codePointAt(0))) {
      return false;
    }
    return s.codePoints().allMatch(XmlChars::isNamePart);
  }

  static boolean isQName(String s) {
    int colon = s.indexOf(':');
    return colon < 0
        ? isNcName(s)
        : isNcName(s.substring(0, colon)) && isNcName(s.substring(colon + 1));
  }

  /**
   * Whether XML can only hold the character as a reference, because a parser would refuse it or
   * turn it into a line break.
   */
  static boolean needsReference(int c, boolean xml11) {
    return c == '\r'
        || xml11 && (c < 0x20 && c != '\t' && c != '\n' || c >= 0x7F && c <= 0x9F || c == 0x2028);
  }

  /** Index of the first character XML can't hold, or -1. */
  static int firstIllegal(CharSequence s, boolean xml11) {
    for (int i = 0; i < s.length(); ) {
      int c = Character.codePointAt(s, i);
      if (!isChar(c, xml11)) {
        return i;
      }
      i += Character.charCount(c);
    }
    return -1;
  }

  /** Says why XML can't hold this comment, or returns null when it can. */
  static String commentProblem(String text, boolean xml11) {
    return text.contains("--") || text.endsWith("-")
        ? "a comment can't contain \"--\" or end with \"-\", because XML can't hold it"
        : referenceProblem("a comment", text, xml11);
  }

  /** These places have no references, so a character that needs one can't be there at all. */
  private static String referenceProblem(String place, String text, boolean xml11) {
    return text.chars().anyMatch(c -> needsReference(c, xml11))
        ? place + " can't contain a carriage return or a control character, because XML can't hold it"
        : null;
  }

  /** Says why XML can't hold this processing instruction, or returns null when it can. */
  static String instructionProblem(String target, String data, boolean xml11) {
    if (!isNcName(target)) {
      return "'" + target + "' is not a processing instruction target";
    }
    if (target.equalsIgnoreCase("xml")) {
      return "the processing instruction target '" + target + "' is reserved by XML";
    }
    if (data.contains("?>")) {
      return "processing instruction data can't contain \"?>\", because XML can't hold it";
    }
    if (!data.isEmpty() && isWhitespace(data.charAt(0))) {
      return "processing instruction data can't start with whitespace, because XML drops it";
    }
    return referenceProblem("processing instruction data", data, xml11);
  }

  /** Says why XML can't hold this pair of identifiers, or returns null when it can. */
  static String externalIdProblem(
      String publicId, String systemId, boolean notation, boolean xml11) {
    if (notation && publicId == null && systemId == null) {
      return "a notation needs a public or a system identifier";
    }
    if (!notation && publicId != null && systemId == null) {
      return "a public identifier needs a system identifier beside it";
    }
    if (publicId != null
        && !publicId.chars().allMatch(c -> c == ' ' || c < 0x80 && Character.isLetterOrDigit(c)
            || "-'()+,./:=?;!*#@$_%".indexOf(c) >= 0)) {
      return "the public identifier holds a character XML doesn't allow there";
    }
    if (publicId != null && !publicId.equals(publicId.strip().replaceAll(" +", " "))) {
      return "a public identifier can't have spaces at its ends or side by side, because XML drops"
          + " them";
    }
    if (systemId != null && systemId.indexOf('"') >= 0 && systemId.indexOf('\'') >= 0) {
      return "a system identifier can't hold both kinds of quote, because XML can't escape them";
    }
    return systemId == null ? null : referenceProblem("a system identifier", systemId, xml11);
  }

  /** Says why XML can't hold this declaration, or returns null when it can. */
  static String documentProblem(String version, String encoding, String standalone) {
    if (version != null && !version.equals("1.0") && !version.equals("1.1")) {
      return "the version is \"1.0\" or \"1.1\", not \"" + version + "\"";
    }
    if (standalone != null && !standalone.equals("yes") && !standalone.equals("no")) {
      return "standalone is \"yes\" or \"no\", not \"" + standalone + "\"";
    }
    if (encoding != null && !encoding.matches("[A-Za-z][A-Za-z0-9._-]*")) {
      return "\"" + encoding + "\" is not an encoding name";
    }
    if (version == null && (standalone != null || encoding != null && !encoding.equals("UTF-16"))) {
      return "standalone, and any encoding but UTF-16, need a version, because XML only says them in"
          + " a declaration that starts with one";
    }
    return null;
  }
}
