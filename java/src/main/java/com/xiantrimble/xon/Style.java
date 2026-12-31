package com.xiantrimble.xon;

import java.util.List;

/**
 * How a writer lays out what the source doesn't say.
 *
 * @param indent what each level of children adds
 * @param attributeWidth a tag's attributes get a line each when there are two or more and the tag is
 *     longer than this. The indentation in front of the tag doesn't count, so moving an element
 *     doesn't change how it is laid out
 * @param hanging whether the first of those attributes stays beside the name, with the others lined
 *     up under it
 * @param attributeIndent what the lines of attributes add to the tag's own indentation, when they
 *     don't hang
 * @param listIndent what the lines of an {@code <!ATTLIST>} add to its own indentation
 */
public record Style(String indent, int attributeWidth, boolean hanging, String attributeIndent,
    String listIndent) {

  public static final Style DEFAULT = new Style("  ", 100, false, "    ");
  public static final int ONE_LINE = Integer.MAX_VALUE;
  public static final int OWN_LINES = 0;

  /**
   * The name of the reader property that holds a style guessed from the input. It is there from
   * {@code startDocument} on, if the {@link #GUESS} feature was on.
   */
  public static final String PROPERTY = "urn:xon:style";

  /**
   * The name of the reader feature that guesses the style. The first tag has to be written before
   * the last has been read, so guessing holds the whole input in memory.
   */
  public static final String GUESS = "urn:xon:guess-style";

  public Style(String indent, int attributeWidth, boolean hanging, String attributeIndent) {
    this(indent, attributeWidth, hanging, attributeIndent, indent);
  }

  public Style withAttributeWidth(int width) {
    return new Style(indent, width, hanging, attributeIndent, listIndent);
  }

  boolean wraps(String name, List<SaxSerializer.Attribute> attributes) {
    return attributes.size() > 1 && attributeWidth < ONE_LINE
        && width(name, attributes) > attributeWidth;
  }

  /** One measure for both formats, so that a document gets the same breaks in each. */
  static int width(String name, List<SaxSerializer.Attribute> attributes) {
    int width = name.length();
    for (SaxSerializer.Attribute a : attributes) {
      width += 2 + a.name().length() + XonWriter.quoted(a.value(), true).length();
    }
    return width;
  }
}
