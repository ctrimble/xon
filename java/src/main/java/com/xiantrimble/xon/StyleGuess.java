package com.xiantrimble.xon;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Picks the style that reproduces the most line breaks among a document's attributes.
 *
 * <p>Only a tag with two or more attributes says anything, and only when they are all on one line,
 * all on lines of their own, or all but the first.
 */
final class StyleGuess {

  /** Widths worth preferring when the evidence allows several. */
  private static final int[] USUAL = {80, 120, 72, 90, 110, 60, 132, 140, 160, 200};

  enum Breaks { ONE_LINE, OWN_LINES, HANGING, OTHER }

  record Tag(int width, Breaks breaks) {}

  private final List<Tag> tags = new ArrayList<>();
  private final Map<String, Integer> indents = new HashMap<>();
  /** What less likely places say, for a document that shows its indentation nowhere else. */
  private final Map<String, Integer> otherIndents = new HashMap<>();
  private final Map<String, Integer> attributeIndents = new HashMap<>();
  private final Map<String, Integer> listIndents = new HashMap<>();

  List<Tag> tags() {
    return tags;
  }

  /**
   * @param spaces the whitespace in front of each attribute
   * @param lineIndent the whitespace that starts the line the tag is on
   */
  void tag(String name, List<SaxSerializer.Attribute> attributes, List<String> spaces,
      String lineIndent) {
    if (attributes.size() < 2) {
      return;
    }
    long broken = spaces.stream().filter(StyleGuess::breaksLine).count();
    boolean firstBroken = breaksLine(spaces.get(0));
    Breaks breaks = broken == 0 ? Breaks.ONE_LINE
        : broken == spaces.size() ? Breaks.OWN_LINES
        : broken == spaces.size() - 1 && !firstBroken ? Breaks.HANGING : Breaks.OTHER;
    tags.add(new Tag(Style.width(name, attributes), breaks));
    if (breaks == Breaks.OWN_LINES) {
      vote(attributeIndents, lineIndent, spaces.get(0));
    }
  }

  /**
   * Notes how far a child that starts a line sits from its parent.
   *
   * <p>The writer indents children in the other places too. They count when nothing else does,
   * or a document could lose its indentation the next time it is laid out.
   *
   * @param parentIndent the whitespace that starts the line the parent is on
   * @param usual whether the parent starts that line, and the child is a node other than text
   */
  void child(String parentIndent, String space, boolean usual) {
    if (breaksLine(space)) {
      vote(usual ? indents : otherIndents, parentIndent, space);
    }
  }

  /**
   * Notes where the attributes stand in an {@code <!ATTLIST>} that has a line for each.
   *
   * @param space the whitespace in front of the first
   */
  void list(String lineIndent, String space) {
    if (breaksLine(space)) {
      vote(listIndents, lineIndent, space);
    }
  }

  private static boolean breaksLine(String space) {
    return lineBreaks(space).indexOf('\n') >= 0;
  }

  /** The same with every line break a {@code \n}, as an XML parser makes them. */
  private static String lineBreaks(String s) {
    return s.indexOf('\r') < 0 ? s : s.replace("\r\n", "\n").replace('\r', '\n');
  }

  private static void vote(Map<String, Integer> votes, String outer, String space) {
    String lines = lineBreaks(space);
    String inner = lines.substring(lines.lastIndexOf('\n') + 1);
    if (inner.startsWith(outer) && inner.length() > outer.length()) {
      votes.merge(inner.substring(outer.length()), 1, Integer::sum);
    }
  }

  private static String winner(Map<String, Integer> votes, String otherwise) {
    return votes.entrySet().stream()
        .max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
        .map(Map.Entry::getKey).orElse(otherwise);
  }

  Style best() {
    long own = tags.stream().filter(t -> t.breaks() == Breaks.OWN_LINES).count();
    long hanging = tags.stream().filter(t -> t.breaks() == Breaks.HANGING).count();
    boolean hang = hanging > own;
    String indent = winner(indents.isEmpty() ? otherIndents : indents, Style.DEFAULT.indent());
    return new Style(indent, width(hang ? Breaks.HANGING : Breaks.OWN_LINES), hang,
        winner(attributeIndents, indent + indent), winner(listIndents, indent));
  }

  private int width(Breaks broken) {
    List<Tag> evidence = new ArrayList<>(tags.stream()
        .filter(t -> t.breaks() == Breaks.ONE_LINE || t.breaks() == broken)
        .sorted(Comparator.comparingInt(Tag::width)).toList());
    // Moving the limit up past a tag gains it if it is on one line, and loses it if it is broken.
    int score = (int) evidence.stream().filter(t -> t.breaks() == broken).count();
    int best = score;
    List<int[]> scores = new ArrayList<>(); // from a limit on, this many tags come out right
    scores.add(new int[] {0, score});
    for (int i = 0; i < evidence.size(); i++) {
      score += evidence.get(i).breaks() == broken ? -1 : 1;
      if (i + 1 == evidence.size() || evidence.get(i + 1).width() > evidence.get(i).width()) {
        scores.add(new int[] {evidence.get(i).width(), score});
        best = Math.max(best, score);
      }
    }
    List<Integer> choices = new ArrayList<>(List.of(
        Style.DEFAULT.attributeWidth(), Style.ONE_LINE, Style.OWN_LINES));
    for (int usual : USUAL) {
      choices.add(usual);
    }
    for (int[] s : scores) {
      choices.add(s[0]);
    }
    for (int choice : choices) {
      int at = Collections.binarySearch(
          scores, new int[] {choice}, Comparator.comparingInt((int[] s) -> s[0]));
      if (scores.get(at >= 0 ? at : -at - 2)[1] == best) {
        return choice;
      }
    }
    throw new AssertionError("the limits in the scores include the best one");
  }

  /** An open XML element. What is inside tells of indentation only where there is no other text. */
  private static final class Element {
    final String lineIndent;
    /** For each child at any depth, the indentation of its parent and the space in front of it. */
    final List<String[]> children = new ArrayList<>();
    boolean hasText;

    Element(String lineIndent) {
      this.lineIndent = lineIndent;
    }

    void text(String text) {
      hasText |= !text.isEmpty() && (text.indexOf('\n') < 0 || !XmlChars.isWhitespace(text));
    }
  }

  /** Reads the tags of an XML document, leniently, since the parser proper judges it later. */
  static StyleGuess ofXml(String xml) {
    StyleGuess guess = new StyleGuess();
    Deque<Element> open = new ArrayDeque<>();
    int i = 0;
    int start;
    xml = xml.startsWith("\uFEFF") ? xml.substring(1) : xml; // A byte order mark indents nothing.
    xml = lineBreaks(xml);
    while ((start = xml.indexOf('<', i)) >= 0) {
      if (!open.isEmpty()) {
        open.element().text(xml.substring(i, start));
      }
      i = start;
      if (xml.startsWith("<!--", i)) {
        i = after(xml, "-->", i + 4);
      } else if (xml.startsWith("<![CDATA[", i)) {
        i = after(xml, "]]>", i);
        if (!open.isEmpty()) {
          open.element().hasText = true;
        }
      } else if (xml.startsWith("<!", i)) {
        i = afterDoctype(xml, i);
      } else if (xml.startsWith("<?", i)) {
        i = after(xml, "?>", i);
      } else if (xml.startsWith("</", i)) {
        if (!open.isEmpty()) {
          Element closed = open.pop();
          if (!closed.hasText && !open.isEmpty()) {
            open.element().children.addAll(closed.children);
          } else if (!closed.hasText) {
            closed.children.stream().filter(child -> child[0] != null)
                .forEach(child -> guess.child(child[0], child[1], true));
          }
        }
        i = after(xml, ">", i);
      } else {
        i = guess.xmlTag(xml, i, open);
      }
    }
    return guess;
  }

  private int xmlTag(String xml, int start, Deque<Element> open) {
    int lineStart = xml.lastIndexOf('\n', start) + 1;
    int blank = spaceEnd(xml, lineStart);
    String lineIndent = xml.substring(lineStart, Math.min(blank, start));
    if (!open.isEmpty() && blank == start && lineStart > 0) {
      open.element().children.add(
          new String[] {open.element().lineIndent, '\n' + lineIndent});
    }
    int i = nameEnd(xml, start + 1);
    String name = xml.substring(start + 1, i);
    List<SaxSerializer.Attribute> attributes = new ArrayList<>();
    List<String> spaces = new ArrayList<>();
    while (true) {
      int at = spaceEnd(xml, i);
      int nameEnd = nameEnd(xml, at);
      int equals = spaceEnd(xml, nameEnd);
      int quote = equals < xml.length() && xml.charAt(equals) == '='
          ? spaceEnd(xml, equals + 1) : xml.length();
      if (nameEnd == at || quote >= xml.length()) {
        i = at;
        break;
      }
      int end = xml.indexOf(xml.charAt(quote), quote + 1);
      if (end < 0) {
        i = xml.length();
        break;
      }
      spaces.add(xml.substring(i, at));
      attributes.add(new SaxSerializer.Attribute(
          xml.substring(at, nameEnd), unescape(xml.substring(quote + 1, end))));
      i = end + 1;
    }
    tag(name, attributes, spaces, lineIndent);
    if (!xml.startsWith("/", i)) {
      open.push(new Element(blank == start ? lineIndent : null));
    }
    return after(xml, ">", i);
  }

  private static int spaceEnd(String xml, int i) {
    while (i < xml.length() && XmlChars.isWhitespace(xml.charAt(i))) {
      i++;
    }
    return i;
  }

  private static int nameEnd(String xml, int i) {
    while (i < xml.length() && "=/><\"'".indexOf(xml.charAt(i)) < 0
        && !XmlChars.isWhitespace(xml.charAt(i))) {
      i++;
    }
    return i;
  }

  private static int after(String xml, String end, int from) {
    int i = xml.indexOf(end, from);
    return i < 0 ? xml.length() : i + end.length();
  }

  private static int afterDoctype(String xml, int i) {
    boolean subset = false;
    while (i < xml.length()) {
      char c = xml.charAt(i);
      if (c == '"' || c == '\'') {
        i = after(xml, String.valueOf(c), i + 1);
      } else if (xml.startsWith("<!--", i)) {
        i = after(xml, "-->", i + 4);
      } else if (xml.startsWith("<?", i)) {
        i = after(xml, "?>", i);
      } else {
        if (c == '>' && !subset) {
          return i + 1;
        }
        subset = c == '[' || subset && c != ']';
        i++;
      }
    }
    return i;
  }

  /** Line breaks and tabs in an attribute are spaces to a parser. Other entities stay as text. */
  private static String unescape(String value) {
    StringBuilder s = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      int end = c == '&' ? value.indexOf(';', i) : -1;
      if (end < 0) {
        s.append(XmlChars.isWhitespace(c) ? ' ' : c);
        continue;
      }
      String name = value.substring(i + 1, end);
      try {
        switch (name) {
          case "amp" -> s.append('&');
          case "lt" -> s.append('<');
          case "gt" -> s.append('>');
          case "quot" -> s.append('"');
          case "apos" -> s.append('\'');
          default -> s.appendCodePoint(name.startsWith("#x")
              ? Integer.parseInt(name.substring(2), 16)
              : Integer.parseInt(name.startsWith("#") ? name.substring(1) : ""));
        }
      } catch (IllegalArgumentException e) {
        s.append('&').append(name).append(';');
      }
      i = end;
    }
    return s.toString();
  }
}
