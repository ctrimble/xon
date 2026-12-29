package com.xiantrimble.xon;

import java.util.List;

/**
 * One node, bracket or stretch of whitespace that the best effort parser has read.
 *
 * @param startLine where the item starts
 * @param line where it ends, which is where SAX's locator is when it is sent
 * @param text what the item says. An END has null if a {@code ]} was there, and a START has null if
 *     a {@code [} was
 * @param name an element's name, or an instruction's target
 * @param startsLine whether only whitespace is in front of it on its line
 * @param indent how wide the whitespace is that its line starts with
 */
record Item(Kind kind, int startLine, int startColumn, int line, int column, String text,
    XonParser.Name name, List<XonParser.Attribute> attributes, boolean startsLine, int indent) {

  enum Kind {
    GAP, TEXT, COMMENT, INSTRUCTION, ENTITY,
    /** An element's name and attributes. */
    START,
    /** The end of an element or a group. */
    END,
    /** A bracket that follows no name. */
    GROUP
  }

  /** An end with no bracket in the document. */
  static Item impliedEnd(int line, int column) {
    return new Item(Kind.END, line, column, line, column, "", null, null, false, 0);
  }

  boolean isBracket() {
    return kind == Kind.END && text == null;
  }

  boolean isEmptyElement() {
    return kind == Kind.START && text != null;
  }

  /** The start of the same element, as if it had a {@code [}. */
  Item opened() {
    return new Item(
        kind, startLine, startColumn, line, column, null, name, attributes, startsLine, indent);
  }

  /** Whether it can be where a line begins, and tell something by its indentation. */
  boolean isNodeOnNewLine() {
    return startsLine && kind != Kind.END && kind != Kind.GAP;
  }
}
