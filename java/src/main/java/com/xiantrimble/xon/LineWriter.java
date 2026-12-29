package com.xiantrimble.xon;

import java.io.FilterWriter;
import java.io.IOException;
import java.io.Writer;

/** A writer that knows how the line it is on begins. */
final class LineWriter extends FilterWriter {

  private final StringBuilder indent = new StringBuilder();
  private boolean blank = true;
  private int column;
  private boolean empty = true;

  LineWriter(Writer out) {
    super(out);
  }

  /** The whitespace the current line starts with. */
  String indent() {
    return indent.toString();
  }

  /** Whether the current line holds nothing but whitespace so far. */
  boolean isBlank() {
    return blank;
  }

  int column() {
    return column;
  }

  /** Whether nothing has been written yet. */
  boolean isEmpty() {
    return empty;
  }

  private void track(char c) {
    empty = false;
    if (c == '\n' || c == '\r') {
      indent.setLength(0);
      blank = true;
      column = 0;
      return;
    }
    column++;
    if (blank && XmlChars.isWhitespace(c)) {
      indent.append(c);
    } else {
      blank = false;
    }
  }

  @Override
  public void write(int c) throws IOException {
    track((char) c);
    out.write(c);
  }

  @Override
  public void write(char[] chars, int start, int length) throws IOException {
    for (int i = start; i < start + length; i++) {
      track(chars[i]);
    }
    out.write(chars, start, length);
  }

  @Override
  public void write(String s, int start, int length) throws IOException {
    for (int i = start; i < start + length; i++) {
      track(s.charAt(i));
    }
    out.write(s, start, length);
  }
}
