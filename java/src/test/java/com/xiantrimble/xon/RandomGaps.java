package com.xiantrimble.xon;

import java.util.Random;
import org.xml.sax.SAXException;

/** Reports a gap of random spacing in front of every node, and at the end. */
final class RandomGaps extends NodeListener {

  private static final String[] GAPS =
      {"", " ", "   ", "\n", "\n\n", "\n  ", "\n        ", "\t", "\n\t", "\r\n  ", " \n\n\t ",
          "\r", "\n\r", "\r  ", "\n\r\t", "\r\r", "\r\n\r"};

  private final Random random;

  RandomGaps(long seed, SaxSerializer out) {
    super(out);
    random = new Random(seed * 31);
  }

  @Override
  void beforeNode() throws SAXException {
    String gap = GAPS[random.nextInt(GAPS.length)];
    out.ignorableWhitespace(gap.toCharArray(), 0, gap.length());
  }
}
