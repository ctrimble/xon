package com.xiantrimble.xon;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.xml.sax.SAXException;

/**
 * Makes sure that every bracket has a partner, and sends what it is sure of.
 *
 * <p>An event can't be taken back, so while the indentation disagrees with the brackets, nodes are
 * held here. If the brackets turn out to add up, everything goes out as it was written. If not, the
 * indentation says where the mistake probably is. It has no say in a document whose brackets do.
 */
final class Placement {

  /** How many nodes to hold before giving up on the indentation. */
  static final int LIMIT = 100_000;
  /** How many brackets too many to look for. Each one goes through all that is held again. */
  private static final int SEARCHES = 100;

  /** An open element or group. */
  private record Frame(Frame parent, Item start, long number) {
    boolean isRoot() {
      return parent == null;
    }
  }

  /** A bracket that closed an element from an earlier line, without starting a line itself. */
  private record Closing(Item bracket, int indent) {}

  private final BestEffortParser parser;
  private final int limit;

  private final List<Item> beforeRoot = new ArrayList<>();
  private boolean rootSeen;
  private Frame root;
  private Frame top;
  private long numbers;

  /** What has been read but not sent: all since the first doubt, or since the root ended. */
  private List<Item> held = new ArrayList<>();
  /** Where the root's end is in what is held, or -1 while it is open. */
  private int rootEnd = -1;

  private boolean doubting;
  /** The innermost open element, and the next number, when the doubt began. */
  private Frame topBefore;
  private long numbersBefore;
  /** An empty element that starts the line, and is one if the next is indented no further. */
  private Item emptyElement;
  /** Brackets that will look right if the next line is indented no further. */
  private final List<Closing> unsettled = new ArrayList<>();
  /** Whether there is more to the doubt than the unsettled brackets. */
  private boolean misplaced;
  /** Held brackets that look like one too many. */
  private final List<Item> suspects = new ArrayList<>();
  private Item firstDoubt;
  private Item gaveUpAt;
  private int searches;
  private boolean ignoreIndentation;
  /** The indentation of the first line, until another differs. */
  private int onlyIndent = -1;
  private boolean indented;
  /** Whether the root's own end was dropped, so that a new one is no news. */
  private boolean reopened;

  /** For each open element that has been sent, whether it is only a group. */
  private final Deque<Boolean> sent = new ArrayDeque<>();

  Placement(BestEffortParser parser) {
    this(parser, LIMIT);
  }

  Placement(BestEffortParser parser, int limit) {
    this.parser = parser;
    this.limit = limit;
  }

  boolean isInside() {
    return rootSeen && rootEnd < 0;
  }

  boolean beforeRoot() {
    return !rootSeen;
  }

  void put(Item item) throws SAXException {
    noteLine(item);
    if (!rootSeen) {
      putBeforeRoot(item);
    } else if (rootEnd >= 0) {
      putAfterRoot(item);
    } else {
      putInside(item);
    }
  }

  private void putBeforeRoot(Item item) throws SAXException {
    switch (item.kind()) {
      case GAP, COMMENT, INSTRUCTION -> send(item);
      case TEXT, ENTITY -> {
        repair(item, "text in front of the root element. Moved into it");
        beforeRoot.add(item);
      }
      case GROUP -> { }
      case END -> repair(item, "nothing is open here. Dropped the ']'");
      case START -> {
        rootSeen = true;
        root = new Frame(null, item, numbers++);
        top = root;
        send(item);
        for (Item early : beforeRoot) {
          send(early);
        }
      }
    }
  }

  private void putAfterRoot(Item item) throws SAXException {
    switch (item.kind()) {
      case GAP, COMMENT, INSTRUCTION -> held.add(item);
      case END -> {
        if (dropSuspect()) {
          put(item);
        } else {
          repair(item, "nothing is open here. Dropped the ']'");
        }
      }
      default -> {
        if (item.isNodeOnNewLine()) {
          settle(item.indent());
        }
        if (!dropSuspect()) {
          Item end = held.remove(rootEnd);
          String root = "'" + this.root.start().name().qName() + "'";
          if (end.isBracket()) {
            repair(end, "this ']' ends the root element " 
                + root + ", but more follows on line " + item.startLine() + ". Dropped the ']'"
                + whereItLooksWrong());
          } else {
            repair(item, "a document has only one root element. Moved into " + root);
          }
          suspects.remove(end);
          rootEnd = -1;
          reopened = true;
          top = this.root;
          if (!doubting) {
            release();
          }
        }
        put(item);
      }
    }
  }

  private void putInside(Item item) throws SAXException {
    boolean settled = false;
    if (!ignoreIndentation) {
      if (item.isNodeOnNewLine()) {
        settle(item.indent());
        if (!top.isRoot() && item.indent() <= top.start().indent()) {
          doubt(item);
          misplaced = true;
        }
        if (item.isEmptyElement()) {
          doubt(item);
          emptyElement = item;
        }
      } else if (item.isBracket() && item.startsLine()) {
        if (item.indent() == top.start().indent()) {
          emptyElement = null;
          unsettled.forEach(closing -> suspects.remove(closing.bracket()));
          unsettled.clear();
          if (doubting && !misplaced) {
            trust();
          }
          settled = doubting && top.number() < numbersBefore;
        } else {
          doubt(item);
          misplaced = true;
          if (item.indent() > top.start().indent()) {
            suspects.add(item);
            unsettled.clear();
          }
        }
      } else if (item.isBracket() && top.start().name() != null
          && top.start().name().line() < item.startLine()) {
        doubt(item);
        suspects.add(item);
        unsettled.add(new Closing(item, top.start().indent()));
      }
    }
    switch (item.kind()) {
      case START, GROUP -> top = new Frame(top, item, numbers++);
      case END -> {
        if (top.isRoot()) {
          rootEnd = held.size();
        }
        top = top.parent();
      }
      default -> { }
    }
    if (doubting || rootEnd >= 0) {
      held.add(item);
    } else {
      send(item);
    }
    if (settled) {
      trust();
    } else if (held.size() > limit && rootEnd < 0) {
      gaveUpAt = firstDoubt;
      ignoreIndentation = true;
      trust();
    }
  }

  private void noteLine(Item item) {
    if (item.isNodeOnNewLine() || item.isBracket() && item.startsLine()) {
      indented |= onlyIndent >= 0 && onlyIndent != item.indent();
      onlyIndent = item.indent();
    }
  }

  private void doubt(Item item) {
    if (!doubting) {
      doubting = true;
      topBefore = top;
      numbersBefore = numbers;
      firstDoubt = item;
    }
  }

  /** The next line has begun, and shows whether the brackets at the end of the last one fit. */
  private void settle(int indent) throws SAXException {
    misplaced |= emptyElement != null && indent > emptyElement.indent();
    emptyElement = null;
    for (Closing closing : unsettled) {
      if (indent <= closing.indent()) {
        suspects.remove(closing.bracket());
      } else {
        misplaced = true;
      }
    }
    unsettled.clear();
    if (doubting && !misplaced && rootEnd < 0) {
      trust();
    }
  }

  /** The brackets add up so far, so what is held is as it was written. */
  private void trust() throws SAXException {
    doubting = false;
    misplaced = false;
    emptyElement = null;
    unsettled.clear();
    suspects.clear();
    if (rootEnd < 0) {
      release();
    }
  }

  private void release() throws SAXException {
    for (Item item : held) {
      send(item);
    }
    held.clear();
  }

  /** Goes back to where the doubt began. */
  private List<Item> rewind() {
    List<Item> items = held;
    held = new ArrayList<>();
    top = topBefore;
    rootEnd = -1;
    doubting = false;
    misplaced = false;
    emptyElement = null;
    unsettled.clear();
    suspects.clear();
    return items;
  }

  /**
   * There is a bracket too many. Goes by the indentation to find it, or the element that it should
   * have had a partner in. False if there is nothing to go by.
   */
  private boolean dropSuspect() throws SAXException {
    if (suspects.isEmpty() || !indented || searches++ >= SEARCHES) {
      return false;
    }
    Item suspect = suspects.get(0);
    Item partner = partner(suspect);
    if (partner == null) {
      repair(suspect, "there is a ']' too many, and going"
          + " by the indentation it is this one. Dropped");
    } else {
      repair(partner, "'" + partner.name().qName()
          + "' has no '[', but going by the indentation, the ']' on line " + suspect.startLine()
          + " is its own. Added");
    }
    List<Item> items = rewind();
    for (int i = 0; i < items.size(); i++) {
      Item item = items.get(i);
      if (item == partner) {
        put(item.opened());
        i++; // What follows is the end that an empty element has right away.
      } else if (item != suspect || partner != null) {
        put(item);
      }
    }
    return true;
  }

  /**
   * The empty element that the bracket was meant to close: the one that starts its line, or for a
   * bracket that starts a line itself, the last one indented like it. There has to be something
   * between them.
   */
  private Item partner(Item bracket) {
    int depth = 0;
    boolean between = false;
    for (int i = indexOf(bracket) - 1; i >= 0; i--) {
      Item item = held.get(i);
      depth += item.kind() == Item.Kind.END ? 1 : 0;
      depth -= item.kind() == Item.Kind.START || item.kind() == Item.Kind.GROUP ? 1 : 0;
      if (depth < 0) {
        return null;
      }
      if (!item.isNodeOnNewLine() && !(item.isBracket() && item.startsLine())) {
        between |= item.kind() != Item.Kind.GAP && item.kind() != Item.Kind.END;
        continue;
      }
      boolean fits = between && depth == 0 && item.isEmptyElement();
      between = true;
      if (!bracket.startsLine()) {
        return fits && item.startLine() == bracket.startLine() ? item : null;
      }
      if (item.indent() <= bracket.indent()) {
        return fits && item.indent() == bracket.indent() ? item : null;
      }
    }
    return null;
  }

  /** Two items can be equal, so this looks for the very same one. */
  private int indexOf(Item item) {
    int i = 0;
    while (held.get(i) != item) {
      i++;
    }
    return i;
  }

  /** The document ends here. */
  void end(int line, int column) throws SAXException {
    if (!rootSeen) {
      parser.repair(line, column, "the document has no element. Added one named 'document'");
      XonParser.Name name = new XonParser.Name("document", line, column, "", false, line, column);
      put(new Item(Item.Kind.START, line, column, line, column, null, name,
          new ArrayList<>(), false, 0));
      put(Item.impliedEnd(line, column));
    }
    if (rootEnd < 0 && doubting && indented) {
      addMissing();
    }
    ignoreIndentation = true;
    while (rootEnd < 0) {
      if (!top.isRoot() || !reopened) {
        reportMissing(top, "at the end" + whereItLooksWrong());
      }
      put(Item.impliedEnd(line, column));
    }
    release();
  }

  private String whereItLooksWrong() {
    return gaveUpAt == null ? ""
        : ". The indentation stops fitting on line " + gaveUpAt.startLine();
  }

  private void reportMissing(Frame open, String where) throws SAXException {
    Item start = open.start();
    repair(start, (start.name() == null ? "this '['" : "'" + start.name().qName() + "'")
            + " has no ']'. Added " + where);
  }

  /** Closes elements where the indentation says they ended, but not more than are missing. */
  private void addMissing() throws SAXException {
    int missing = 0;
    for (Frame f = top; f != null; f = f.parent()) {
      missing++;
    }
    ignoreIndentation = true;
    for (Item item : rewind()) {
      boolean bracket = item.isBracket() && item.startsLine();
      if (rootEnd < 0 && (item.isNodeOnNewLine() || bracket && isOpenAt(item.indent()))) {
        while (missing > 0 && !top.isRoot()
            && (bracket ? top.start().indent() > item.indent()
                : top.start().indent() >= item.indent())) {
          reportMissing(top, "in front of line " + item.startLine()
              + ", going by the indentation");
          put(Item.impliedEnd(item.startLine(), item.startColumn()));
          missing--;
        }
      }
      put(item);
    }
  }

  private boolean isOpenAt(int indent) {
    for (Frame f = top; f != null; f = f.parent()) {
      if (f.start().indent() == indent) {
        return true;
      }
    }
    return false;
  }

  private void repair(Item at, String message) throws SAXException {
    parser.repair(at.startLine(), at.startColumn(), message);
  }

  private void send(Item item) throws SAXException {
    switch (item.kind()) {
      case START -> {
        sent.push(false);
        parser.send(item);
      }
      case GROUP -> sent.push(true);
      case END -> {
        if (!sent.pop()) {
          parser.send(item);
        }
      }
      default -> parser.send(item);
    }
  }
}
