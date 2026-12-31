package com.xiantrimble.xon;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * One pass over one document that repairs what is wrong and carries on, as RECOVERY.md describes.
 *
 * <p>This class settles what can be settled on the spot. {@link Placement} decides where the
 * brackets belong, and holds nodes back while it can't tell.
 */
final class BestEffortParser extends XonParser {

  /** Stands for bytes that aren't text. XML has no such character, so it can't be confused. */
  static final String BAD_BYTES = "\uFFFF";

  /** How far to read ahead when it isn't clear where a string ends. */
  private static final int READ_AHEAD = 65_536;
  /** How much of a string to search for structure that was meant to come after it. */
  private static final int STRING_END = 1_000;

  private static final String NAME = "[^\\s\\[\\]{}=\"#?!&,;]+";
  private static final Pattern BRACKETS = Pattern.compile("(?:\\s*[\\[\\]])+\\s*\\z");
  private static final Pattern STRUCTURE = Pattern.compile(
      "(?:\\s*\\])*\\s+" + NAME + "\\s*[=\\[]\\s*\\z");
  private static final Pattern MORE_STRUCTURE = Pattern.compile(
      "(?:\\s*\\])*\\s+" + NAME + "\\s+" + NAME + "\\s*=\\s*\\z");

  /** A mistake found by a method of the strict parser. Whoever called it does the repair. */
  static final class Mistake extends SAXParseException {
    Mistake(String message, org.xml.sax.Locator locator) {
      super(message, locator);
    }
  }

  /** What a string is, which settles what may come after it. */
  private enum Kind { TEXT, ATTRIBUTE, VALUE }

  private final Placement placement = new Placement(this);
  /** Reading ahead has found nothing wrong up to here, so the strings up to here stand. */
  private long clean;
  /** Where reading ahead found something wrong, which is still to come. */
  private long mistakeAhead = -1;
  /** Whether something has been repaired, so that the document is known to be broken. */
  private boolean broken;
  /** Where each attribute read lately has its name. */
  private final Map<String, Name> attributePlaces = new HashMap<>();
  /** Comments found inside the start of an element, which go in front of it. */
  private final List<Item> misplacedComments = new ArrayList<>();
  /** Whether there is an instruction ahead that never closes, so that no later one does either. */
  private boolean unclosedInstruction;
  /** The same for a DOCTYPE. */
  private boolean unclosedDoctype;

  BestEffortParser(Reader in, InputSource source, Output out) {
    super(in, source, null, out);
  }

  @Override
  DoctypeReader doctypeReader() {
    return new DoctypeMender(this);
  }

  private boolean inDoctype() {
    return doctype.inSubset;
  }

  @Override
  SAXParseException error(String message) {
    locate();
    return new Mistake(message, locator);
  }

  void repair(int line, int column, String message) throws SAXException {
    broken = true;
    if (out.errors() != null) {
      out.errors().error(new SAXParseException(
          message, locator.getPublicId(), locator.getSystemId(), line, column));
    }
  }

  void repair(String message) throws SAXException {
    repair(line, column, message);
  }

  /** Whether this is in the {@code <?xml ?>}, whose end can touch a closing quote. */
  private boolean inProperties;

  @Override
  void document() throws IOException, SAXException {
    locate();
    content.setDocumentLocator(locator);
    content.startDocument();
    if (peek() == 0xFEFF) {
      next();
      column = 1;
      lineBlank = true;
    }
    while (step()) {
      first = false;
    }
    placeComments();
    placement.end(line, column);
    locate();
    content.endDocument();
  }

  private Item item(Item.Kind kind, String text) {
    return new Item(
        kind, line, column, line, column, text, null, null, lineBlank, width(lineIndent));
  }

  static int width(CharSequence indent) {
    int width = 0;
    for (int i = 0; i < indent.length(); i++) {
      width = indent.charAt(i) == '\t' ? (width / 8 + 1) * 8 : width + 1;
    }
    return width;
  }

  /** The node that starts here, to be given its position once it has been read. */
  private Item startOf(Item.Kind kind) {
    return item(kind, null);
  }

  private Item ended(Item node, String text) {
    return new Item(node.kind(), node.startLine(), node.startColumn(), line, column, text, null,
        null, node.startsLine(), node.indent());
  }

  private boolean step() throws IOException, SAXException {
    placeComments();
    gap();
    int c = peek();
    if (nextElement != null || XmlChars.isNameStart(peekCodePoint())) {
      element();
      return true;
    }
    switch (c) {
      case END -> {
        return false;
      }
      case '#' -> comment();
      case '/' -> {
        if (atComment()) {
          comment();
        } else {
          dropStray();
        }
      }
      case '<' -> {
        if (atInstruction()) {
          instruction();
        } else if (starts("<!DOCTYPE")) {
          doctype();
        } else if (starts("<!--")) {
          repair(XML_COMMENT);
          xmlComment();
        } else {
          dropStray();
        }
      }
      case '?' -> oldInstructionNode();
      case '&' -> entity();
      case '!' -> prolog();
      case '"' -> {
        Item node = startOf(Item.Kind.TEXT);
        String text = string(Kind.TEXT);
        if (!text.isEmpty()) {
          placement.put(ended(node, text));
        } else if (!placement.isInside()) {
          repair(node.startLine(), node.startColumn(), "text outside the root element. Dropped");
        }
      }
      case ']', '}' -> {
        if (c == '}') {
          repair("XON has no curly braces. Read as a ']'");
        }
        Item node = startOf(Item.Kind.END);
        next();
        placement.put(ended(node, null));
      }
      case '[' -> {
        repair("a '[' goes right after an element's name or attributes. Dropped, with its ']'");
        Item node = startOf(Item.Kind.GROUP);
        next();
        placement.put(ended(node, null));
      }
      case '{' -> {
        repair("XON has no curly braces. Dropped");
        next();
      }
      default -> dropStray();
    }
    return true;
  }

  /** Whether the character so many ahead starts nothing at all. */
  private boolean isStray(int ahead) throws IOException {
    int c = at(ahead);
    return c != END && !XmlChars.isWhitespace(c) && "\"[]{}#?!&".indexOf(c) < 0
        && !isComment(ahead) && !isInstruction(ahead) && !isMarkup(ahead)
        && !(inDoctype() && isParameter(ahead));
  }

  /** Whether something in XML's own form is so many characters ahead that this can read. */
  private boolean isMarkup(int ahead) throws IOException {
    return at(ahead) == '<' && at(ahead + 1) == '!'
        && (inDoctype() || starts(ahead, "<!--") || starts(ahead, "<!DOCTYPE"));
  }

  private boolean isParameter(int ahead) throws IOException {
    return at(ahead) == '%' && ncNameEnd(ahead + 1) > ahead + 1;
  }

  /** Drops characters that start nothing, up to the next that may start something. */
  void dropStray() throws IOException, SAXException {
    int startLine = line;
    int startColumn = column;
    StringBuilder dropped = new StringBuilder();
    do {
      dropped.append((char) next());
    } while (isStray(0) && !XmlChars.isNameStart(peekCodePoint()));
    repair(startLine, startColumn, "'" + dropped + "' starts nothing in XON. Dropped"
        + (dropped.toString().equals(",") ? ". Whitespace is what separates children" : ""));
  }

  @Override
  void sendGap(String space) throws SAXException {
    if (inDoctype()) {
      super.sendGap(space);
    } else {
      placement.put(item(Item.Kind.GAP, space));
    }
  }

  /** Sends a node that needs no more thought. */
  void send(Item item) throws SAXException {
    locate(item.line(), item.column());
    switch (item.kind()) {
      case GAP -> super.sendGap(item.text());
      case TEXT -> sendText(item.text());
      case COMMENT -> sendComment(item.text());
      case INSTRUCTION -> sendInstruction(item.name().qName(), item.text());
      case ENTITY -> sendEntity(item.text());
      case START -> start(item);
      case END -> endElement();
      case GROUP -> { }
    }
  }

  // Elements

  @Override
  void element() throws IOException, SAXException {
    Name name = nextElement;
    String after = afterNextElement;
    nextElement = null;
    if (name == null) {
      name = name("an element name");
      after = whitespace();
      if (peek() == '=') {
        lateAttribute(name);
        return;
      }
    }
    List<Attribute> attributes = new ArrayList<>();
    attributes(attributes, after, name.endLine(), name.endColumn());
    boolean block = false;
    if (nextElement == null && (peek() == '[' || peek() == '{')) {
      if (peek() == '{') {
        repair("XON has no curly braces. Read as a '['");
      }
      boolean inside = isAttribute(skipComments(1));
      next();
      spaceSkipped = false;
      headerEndLine = line;
      headerEndColumn = column;
      block = true;
      if (inside) {
        String space = inside();
        repair("attributes go in front of the '['. Read as attributes of '" + name.qName() + "'");
        attributes(attributes, space, headerEndLine, headerEndColumn);
      }
    }
    Item node = new Item(Item.Kind.START, name.line(), name.column(), headerEndLine,
        headerEndColumn, block ? null : "", name, attributes,
        name.startsLine(), width(name.indent()));
    placeComments();
    placement.put(node);
    if (!block) {
      placement.put(Item.impliedEnd(headerEndLine, headerEndColumn));
    }
  }

  /** An attribute where there can't be one. It stays in its place, as an element with text. */
  private void lateAttribute(Name name) throws IOException, SAXException {
    next();
    broken = true; // This is a mistake, which is only reported once it is clear which.
    String value = attributeValue(name);
    if (NamespaceScopes.declaredPrefix(name.qName()) != null) {
      repair(name.line(), name.column(), "'" + name.qName()
          + "' declares a namespace, but isn't right after an element's name. Dropped");
      return;
    }
    repair(name.line(), name.column(), "the attribute '" + name.qName() + "' isn't right after its"
        + " element's name. Read as an element of that name");
    placeComments();
    placement.put(new Item(Item.Kind.START, name.line(), name.column(), name.endLine(),
        name.endColumn(), null, name, new ArrayList<>(), name.startsLine(),
        width(name.indent())));
    if (!value.isEmpty()) {
      placement.put(new Item(
          Item.Kind.TEXT, line, column, line, column, value, null, null, false, 0));
    }
    placement.put(Item.impliedEnd(line, column));
  }

  @Override
  List<Attribute> attributes(String before, int endLine, int endColumn)
      throws IOException, SAXException {
    List<Attribute> attributes = new ArrayList<>();
    attributes(attributes, before, endLine, endColumn);
    return attributes;
  }

  private void attributes(List<Attribute> attributes, String before, int endLine, int endColumn)
      throws IOException, SAXException {
    Set<String> names = new HashSet<>();
    attributes.forEach(a -> names.add(a.name()));
    space = before;
    headerEndLine = endLine;
    headerEndColumn = endColumn;
    while (true) {
      if (isInsideStart()) {
        space += inside();
      }
      if (XmlChars.isNameStart(peekCodePoint())) {
        Name name = name("an attribute name");
        String after = whitespace();
        if (at(skipComments(0)) == '=') {
          after += inside();
        }
        if (peek() != '=') {
          nextElement = name;
          afterNextElement = after;
          break;
        }
        next();
        String value = attributeValue(name);
        attributePlaces.put(name.qName(), name);
        if (names.add(name.qName())) {
          attributes.add(new Attribute(name.qName(), value, true));
        } else {
          repair(name.line(), name.column(),
              "the attribute '" + name.qName() + "' appears twice. The first one stays");
        }
      } else if (isStray(0) && peek() != '=') {
        dropStray();
      } else if (isStrayBeforeAttribute(peek())) {
        repair("a stray '" + (char) peek() + "' in front of an attribute. Dropped");
        next();
      } else {
        break;
      }
      headerEndLine = line;
      headerEndColumn = column;
      space = whitespace();
    }
    spaceSkipped = true;
  }

  /** Whether the character can only be a slip, since an attribute follows it. */
  private boolean isStrayBeforeAttribute(int c) throws IOException {
    return isAttribute(1) && (c == '='
        || "?!&".indexOf(c) >= 0 && XmlChars.isWhitespace(at(1))
        || (c == ']' || c == '}') && !inDoctype() && placement.beforeRoot());
  }

  private String attributeValue(Name name) throws IOException, SAXException {
    String gap = inside();
    int c = peek();
    if (c == '"') {
      String value = string(Kind.ATTRIBUTE);
      checkSeparated();
      return value;
    }
    boolean sameLine = gap.indexOf('\n') < 0 && gap.indexOf('\r') < 0;
    if (c == '\'') {
      int end = 1;
      while (at(end) != '\'' && at(end) != END && at(end) != '\n' && at(end) != '\r') {
        end++;
      }
      if (at(end) == '\'') {
        repair(name.line(), name.column(),
            "the value of '" + name.qName() + "' goes in double quotes, not single ones");
        next();
        String value = contents(offset + end - 1);
        next();
        return value;
      }
    }
    if (sameLine && c != '=') {
      int end = bareValueEnd(0);
      if (end > 0) {
        repair(name.line(), name.column(),
            "the value of '" + name.qName() + "' goes in double quotes");
        boolean quoted = at(end - 1) == '"';
        String value = contents(offset + end - (quoted ? 1 : 0));
        if (quoted) {
          next();
        }
        return value;
      }
    }
    repair(name.line(), name.column(),
        "the attribute '" + name.qName() + "' has no value. Read as \"\"");
    return "";
  }

  @Override
  String value() throws IOException, SAXException {
    if (peek() != '"') {
      throw error("expected text in double quotes but found " + show(peek()));
    }
    String value = string(Kind.VALUE);
    checkSeparated();
    return value;
  }

  private void checkSeparated() throws IOException, SAXException {
    if (peek() == '"' || XmlChars.isNameStart(peekCodePoint())) {
      repair((peek() == '"' ? "text" : "a name")
          + " needs whitespace between it and the value in front of it");
    }
  }

  /** Repairs what depends on the namespaces in scope, and starts the element. */
  private void start(Item item) throws SAXException {
    Name name = item.name();
    String qName = name.qName();
    if (qName.startsWith("xmlns:")) {
      repair(name.line(), name.column(), "an element can't have the prefix 'xmlns'. Dropped");
      qName = qName.substring(6);
    }
    List<Attribute> attributes = new ArrayList<>();
    Map<String, String> declared = new HashMap<>();
    for (Attribute a : withDefaults(qName, item.attributes())) {
      String prefix = NamespaceScopes.declaredPrefix(a.name());
      if (prefix != null) {
        try {
          checkDeclaration(prefix, a.value());
        } catch (Mistake e) {
          repair(name.line(), name.column(), e.getMessage() + ". Dropped");
          continue;
        }
        declared.put(prefix, a.value());
      }
      attributes.add(a);
    }
    scopes.push(declared);
    Set<String> expandedNames = new HashSet<>();
    declare(qName, name, attributes, declared);
    for (Attribute a : List.copyOf(attributes)) {
      if (NamespaceScopes.declaredPrefix(a.name()) != null || a.name().indexOf(':') < 0) {
        continue;
      }
      declare(a.name(), name, attributes, declared);
      String[] parts = a.name().split(":");
      String uri = declared.containsKey(parts[0]) ? declared.get(parts[0]) : scopes.uri(parts[0]);
      if (!expandedNames.add('{' + uri + '}' + parts[1])) {
        repair(name.line(), name.column(), "the attribute '" + parts[1] + "' in the namespace '"
            + uri + "' appears twice, under different prefixes. The first one stays");
        attributes.remove(a);
      }
    }
    scopes.pop();
    startElement(qName, attributes, name.line(), name.indent(), name.startsLine());
  }

  private void declare(String qName, Name at, List<Attribute> attributes,
      Map<String, String> declared) throws SAXException {
    int colon = qName.indexOf(':');
    String prefix = colon < 0 ? "" : qName.substring(0, colon);
    String uri = declared.containsKey(prefix) ? declared.get(prefix) : scopes.uri(prefix);
    if (!prefix.isEmpty() && (uri == null || uri.isEmpty())) {
      String made = "urn:undeclared:" + prefix;
      repair(at.line(), at.column(),
          "the prefix '" + prefix + "' is not declared. Declared here as \"" + made + "\"");
      attributes.removeIf(a -> a.name().equals("xmlns:" + prefix));
      attributes.add(new Attribute("xmlns:" + prefix, made, true));
      declared.put(prefix, made);
    }
  }

  /** The strict parser has already looked at every name start that leads here. */
  @Override
  String qName(String what) throws IOException, SAXException {
    String name = ncName(what);
    if (peek() == ':') {
      if (XmlChars.isNameStart(codePointAt(1))) {
        next();
        return name + ':' + ncName(what);
      }
      repair("there is no name after '" + name + ":'. Read as '" + name + "'");
      next();
    }
    return name;
  }

  // Other nodes

  @Override
  void comment() throws IOException, SAXException {
    deliver(readComment());
  }

  private Item readComment() throws IOException, SAXException {
    Item node = startOf(Item.Kind.COMMENT);
    int startLine = line;
    int startColumn = column;
    String text;
    if (peek() == '#') {
      repair(startLine, startColumn, "a comment is written /* text */ in XON, not with a '#'");
      next();
      if (at(skipSpace(0)) == '"') {
        whitespace();
        text = string(Kind.VALUE);
      } else {
        text = restOfLine();
      }
    } else {
      boolean marks = at(1) == '*';
      int end = marks ? commentEnd(0) : 0;
      skip(2);
      if (!marks) {
        text = restOfLine();
      } else if (end >= 0) {
        text = textTo(offset + end - 4, true);
        skip(2);
      } else {
        repair(startLine, startColumn, "this comment never closes. Read as "
            + (holdsStructure(0) ? "the rest of the line" : "the rest of the document"));
        text = holdsStructure(0) ? lineComment(raw(lineEnd(0, false)))
            : lineComment(textTo(offset + lengthToEnd(0), true));
      }
    }
    return commentItem(node, text);
  }

  /** Reads a comment in XML's own form. */
  void xmlComment() throws IOException, SAXException {
    Item node = startOf(Item.Kind.COMMENT);
    int end = xmlCommentEnd(0);
    skip(4);
    String text;
    if (end >= 0) {
      text = textTo(offset + end - 7, false);
      skip(3);
    } else {
      boolean toLineEnd = holdsStructure(0);
      repair(node.startLine(), node.startColumn(), "this comment never closes. Read as "
          + (toLineEnd ? "the rest of the line" : "the rest of the document"));
      text = lineComment(
          textTo(offset + (toLineEnd ? lineEnd(0, false) : lengthToEnd(0)), false));
    }
    deliver(commentItem(node, text));
  }

  /** Where the comment in XML's form that opens so many characters ahead ends, or -1. */
  private int xmlCommentEnd(int ahead) throws IOException {
    for (int i = ahead + 4; at(i) != END; i++) {
      if (starts(i, "-->")) {
        return i + 3;
      }
    }
    return -1;
  }

  /** The comment that has been read from its start to here, holding only what XML can. */
  private Item commentItem(Item node, String text) throws SAXException {
    String legal = text.replace('\r', '\n').replaceAll("-(?=-)", "- ").replaceAll("-\\z", "- ");
    legal = withoutReferences(legal);
    if (!legal.equals(text)) {
      repair(node.startLine(), node.startColumn(),
          "this comment holds something that XML can't, like \"--\"");
    }
    return ended(node, legal);
  }

  private void skip(int characters) throws IOException {
    for (int i = 0; i < characters; i++) {
      next();
    }
  }

  private String restOfLine() throws IOException, SAXException {
    int end = 0;
    while (at(end) != END && at(end) != '\n' && at(end) != '\r') {
      end++;
    }
    return lineComment(raw(end));
  }

  /** The text of a comment or an instruction up to a position, with a comment's escapes resolved. */
  private String textTo(long stop, boolean escapes) throws IOException, SAXException {
    StringBuilder text = new StringBuilder();
    while (offset < stop) {
      int c = next();
      if (c == '\r') {
        if (peek() == '\n' && offset < stop) {
          next();
        }
        c = '\n';
      }
      text.append((char) c);
      if (c == '*' && escapes) {
        text.append("\\".repeat(Math.max(0, commentEscape() - 1)));
      }
    }
    return legal(text);
  }

  /**
   * The whitespace inside an element's start or a declaration, and any comments there. XML has no
   * place for those, so they go in front.
   */
  @Override
  String inside() throws IOException, SAXException {
    StringBuilder space = new StringBuilder(whitespace());
    while (atComment()) {
      repair("a comment can't go inside an element's start or a declaration. Moved in front");
      Item comment = readComment();
      if (inDoctype()) {
        send(comment); // The declaration around it is sent once it has been read.
      } else {
        misplacedComments.add(new Item(comment.kind(), comment.startLine(), comment.startColumn(),
            comment.line(), comment.column(), comment.text(), null, null, false, 0));
      }
      space.append(whitespace());
    }
    return space.toString();
  }

  void placeComments() throws SAXException {
    for (Item comment : misplacedComments) {
      deliver(comment);
    }
    misplacedComments.clear();
  }

  @Override
  void instruction() throws IOException, SAXException {
    Item node = startOf(Item.Kind.INSTRUCTION);
    int startLine = line;
    int startColumn = column;
    int end = instructionEnd(0);
    long stop = offset + end - 2;
    if (!XmlChars.isNameStart(codePointAt(2))) {
      repair(startLine, startColumn, "'<?' needs a name right after it. Dropped");
      skip(end < 0 ? 2 : end);
      return;
    }
    skip(2);
    String target = ncName("a target");
    if (target.equals("xml")) {
      if (first && !inDoctype()) {
        documentProperties(true);
      } else {
        dropDeclaration(startLine, startColumn, true);
      }
      return;
    }
    String data;
    if (end < 0) {
      boolean toLineEnd = holdsStructure(0);
      repair(startLine, startColumn, "this instruction never closes. Read as "
          + (toLineEnd ? "the rest of the line" : "the rest of the document"));
      data = textTo(offset + (toLineEnd ? lineEnd(0, false) : lengthToEnd(0)), false)
          .replaceAll("[ \\t\\n]+\\z", "");
    } else {
      data = textTo(stop, false);
      skip(2);
    }
    if (!data.isEmpty() && !XmlChars.isWhitespace(data.charAt(0))) {
      repair(startLine, startColumn,
          "an instruction needs whitespace between its target '" + target + "' and its data");
    }
    deliverInstruction(node, target, data);
  }

  /** Reads an instruction as it was before version 0.5, or one without its {@code <}. */
  void oldInstructionNode() throws IOException, SAXException {
    Item node = startOf(Item.Kind.INSTRUCTION);
    int startLine = line;
    int startColumn = column;
    boolean xml = isXml(1);
    next();
    if (!XmlChars.isNameStart(peekCodePoint())) {
      repair(startLine, startColumn, "'?' needs a name right after it. Dropped");
      return;
    }
    String target = ncName("a target");
    if (xml && (!first || inDoctype())) {
      dropDeclaration(startLine, startColumn, false);
      return;
    }
    if (!((DoctypeMender) doctype).isOld()) {
      repair(startLine, startColumn, xml ? OLD_XML + "?xml" : OLD_INSTRUCTION);
    }
    if (xml) {
      documentProperties(false);
      return;
    }
    String data = "";
    int end = instructionEndOnLine();
    if (end >= 0) {
      data = textTo(offset + end, false);
      skip(2);
    } else {
      String gap = whitespace();
      if (at(skipComments(0)) == '"') {
        gap += inside();
      }
      if (peek() == '"') {
        data = value();
      } else {
        leave(gap);
      }
    }
    deliverInstruction(node, target, data);
  }

  /** Where the instruction that opens so many characters ahead ends, or -1 if there is none. */
  private int instructionEnd(int ahead) throws IOException {
    if (!isInstruction(ahead) || unclosedInstruction) {
      return -1;
    }
    for (int i = ahead + 2; at(i) != END; i++) {
      if (isInstructionEnd(i)) {
        return i + 2;
      }
    }
    unclosedInstruction = true;
    return -1;
  }

  private void deliverInstruction(Item node, String target, String data) throws SAXException {
    if (target.equalsIgnoreCase("xml")) {
      repair(node.startLine(), node.startColumn(), "the processing instruction target '" + target
          + "' is reserved by XML. Dropped");
      return;
    }
    String written = data.replace('\r', '\n').replaceAll("\\A[ \\t\\n]+", "");
    String legal = withoutReferences(written.replace("?>", "? >"));
    if (!legal.equals(written)) {
      repair(node.startLine(), node.startColumn(),
          "the data of '" + target + "' holds something that XML can't, like \"?>\"");
    }
    placeComments();
    Name name = new Name(
        target, node.startLine(), node.startColumn(), "", false, line, column);
    deliver(new Item(node.kind(), node.startLine(), node.startColumn(), line, column, legal, name,
        null, node.startsLine(), node.indent()));
  }

  /** The node ended before the whitespace that has been read, so that belongs to what follows. */
  void leave(String gap) {
    space = gap;
    spaceSkipped = true;
  }

  private String withoutReferences(String text) {
    StringBuilder legal = new StringBuilder(text);
    for (int i = 0; i < legal.length(); i++) {
      if (XmlChars.needsReference(legal.charAt(i), xml11)) {
        legal.setCharAt(i, '\uFFFD');
      }
    }
    return legal.toString();
  }

  private void deliver(Item item) throws SAXException {
    if (inDoctype()) {
      send(item);
    } else {
      placement.put(item);
    }
  }

  @Override
  void entity() throws IOException, SAXException {
    Item node = startOf(Item.Kind.ENTITY);
    CharacterReference character = characterReference();
    if (character != null) {
      repair(characterProblem(character));
      skip(character.length());
      placement.put(textIn(node, character.value()));
      return;
    }
    next();
    if (!XmlChars.isNameStart(peekCodePoint())) {
      repair(node.startLine(), node.startColumn(), "'&' needs a name right after it. Dropped");
      if (peek() == '#') {
        next();
      }
      return;
    }
    String name = ncName("an entity name");
    boolean closed = peek() == ';';
    if (closed) {
      next();
    }
    String problem = entityProblem(name);
    if (problem == null) {
      if (!closed) {
        repair(node.startLine(), node.startColumn(),
            "a reference to an entity is written &" + name + "; in XON, with the ';'");
      }
      placement.put(ended(node, name));
      return;
    }
    if (doctype.entities.containsKey(name)
        || !((DoctypeMender) doctype).droppedEntities.contains(name)) {
      repair(node.startLine(), node.startColumn(), problem + ". Read as text");
    }
    placement.put(textIn(node, "&" + name + ";"));
  }

  /** Text that is written as something else, from where that starts to here. */
  private Item textIn(Item node, String text) {
    return new Item(Item.Kind.TEXT, node.startLine(), node.startColumn(), line, column, text,
        null, null, node.startsLine(), node.indent());
  }

  // The prolog

  @Override
  void doctype() throws IOException, SAXException {
    if (misplacedDoctype() != null) {
      repair(misplacedDoctype());
      int end = doctypeEnd(0);
      skip(end < 0 ? lineLength() : end);
      return;
    }
    seenDoctype = true;
    doctype.doctype();
  }

  private String misplacedDoctype() {
    return seenDoctype ? "a second DOCTYPE. Dropped"
        : placement.beforeRoot() ? null : "the DOCTYPE goes before the root element. Dropped";
  }

  /** Where the DOCTYPE that opens so many characters ahead ends, or -1 if it never closes. */
  int doctypeEnd(int ahead) throws IOException {
    boolean subset = false;
    int i = unclosedDoctype ? -1 : ahead;
    while (i >= 0 && at(i) != END) {
      int c = at(i);
      if (c == '"' || c == '\'') {
        i++;
        while (at(i) != c && at(i) != END) {
          i++;
        }
        i++;
      } else if (starts(i, "<!--")) {
        i = xmlCommentEnd(i);
      } else if (isInstruction(i)) {
        i = instructionEnd(i);
      } else if (c == '>' && !subset) {
        return i + 1;
      } else {
        subset = c == '[' || subset && c != ']';
        i++;
      }
    }
    unclosedDoctype = true;
    return -1;
  }

  /** How long what is left of this line is. */
  int lineLength() throws IOException {
    int end = 0;
    while (at(end) != END && at(end) != '\n' && at(end) != '\r') {
      end++;
    }
    return end;
  }

  /** Reads what starts with an exclamation mark, as the prolog did before version 0.5. */
  private void prolog() throws IOException, SAXException {
    int startLine = line;
    int startColumn = column;
    next();
    String keyword = XmlChars.isNameStart(peekCodePoint()) ? ncName("a declaration") : "";
    if (keyword.equals("document")) {
      if (first) {
        repair(startLine, startColumn, OLD_XML + "!document");
        documentProperties(false);
      } else {
        dropDeclaration(startLine, startColumn, false);
      }
      return;
    }
    if (keyword.equals("doctype") && !seenDoctype && placement.beforeRoot()
        && XmlChars.isNameStart(codePointAt(skipComments(0)))) {
      repair(startLine, startColumn, OLD_DOCTYPE);
      seenDoctype = true;
      ((DoctypeMender) doctype).oldDoctype();
      return;
    }
    repair(startLine, startColumn, switch (keyword) {
      case "doctype" -> misplacedDoctype() != null ? misplacedDoctype()
          : "a DOCTYPE needs the root element's name. Dropped";
      default -> "'!" + keyword + "' means nothing here. Dropped";
    });
    skipDeclaration(startLine);
    int block = skipSpace(0);
    if (at(block) == '[') {
      skipBlock();
    }
  }

  /** Drops a {@code <?xml} that isn't the first thing, with all that belongs to it. */
  private void dropDeclaration(int startLine, int startColumn, boolean closes)
      throws IOException, SAXException {
    repair(startLine, startColumn, MISPLACED_XML + ". Dropped");
    attributes(whitespace(), line, column);
    closeDeclaration(closes);
  }

  /**
   * Reads the end of {@code <?xml}, and drops what is in front of that on the line.
   *
   * @param closes whether it should have one, as it does unless it is written in an old way
   */
  private void closeDeclaration(boolean closes) throws IOException, SAXException {
    int end = nextElement == null && isInstructionEnd(0) ? 0
        : line == headerEndLine ? instructionEndOnLine() : -1;
    if (end < 0) {
      if (closes) {
        repair(headerEndLine, headerEndColumn, "the '?>' of <?xml is missing. Added");
      }
      return;
    }
    if (nextElement != null || end > 0) {
      repair(nextElement == null ? line : nextElement.line(),
          nextElement == null ? column : nextElement.column(),
          "<?xml has only attributes. The rest of it is dropped");
      nextElement = null;
    }
    skip(end + 2);
    spaceSkipped = false;
  }

  /** Where on this line there is a {@code ?>} that no other instruction has, or -1. */
  private int instructionEndOnLine() throws IOException {
    for (int i = 0; at(i) != END && at(i) != '\n' && at(i) != '\r' && !isInstruction(i); i++) {
      if (isInstructionEnd(i)) {
        return i;
      }
    }
    return -1;
  }

  /** Skips the names on this line, and any attributes and strings after them. */
  void skipDeclaration(int startLine) throws IOException, SAXException {
    nextElement = null;
    while (true) {
      int i = skipSpace(0);
      int c = at(i);
      boolean sameLine = !spansLines(0, i) && line == startLine;
      if (c == '"' || isAttribute(0)) {
        whitespace();
        if (c != '"') {
          Name name = name("a name");
          inside();
          next();
          attributeValue(name);
        } else {
          string(Kind.VALUE);
        }
      } else if (sameLine && (isStray(i) || inDoctype() && (c == '&' || c == '%'))) {
        whitespace();
        next();
      } else {
        spaceSkipped = false;
        return;
      }
    }
  }

  private boolean spansLines(int from, int to) throws IOException {
    for (int i = from; i < to; i++) {
      if (at(i) == '\n' || at(i) == '\r') {
        return true;
      }
    }
    return false;
  }

  private void skipBlock() throws IOException, SAXException {
    int depth = 0;
    while (true) {
      whitespace();
      int c = peek();
      if (c == END) {
        return;
      }
      if (c == '"') {
        string(Kind.VALUE);
        continue;
      }
      if (atComment()) {
        readComment();
        continue;
      }
      if (instructionEnd(0) > 0) {
        skip(instructionEnd(0));
        continue;
      }
      next();
      depth += c == '[' ? 1 : c == ']' ? -1 : 0;
      if (c == ']' && depth == 0) {
        return;
      }
    }
  }

  private void documentProperties(boolean closes) throws IOException, SAXException {
    inProperties = true;
    Map<String, String> o = options("<?xml", PROPERTIES);
    inProperties = false;
    for (String property : List.of("version", "encoding", "standalone")) {
      String value = o.get(property);
      String problem = XmlChars.documentProblem(
          property.equals("version") ? value : "1.0",
          property.equals("encoding") ? value : null,
          property.equals("standalone") ? value : null);
      if (value != null && problem != null) {
        Name place = attributePlaces.get(property);
        repair(place.line(), place.column(), problem + ". Dropped");
        o.remove(property);
      }
    }
    String problem =
        XmlChars.documentProblem(o.get("version"), o.get("encoding"), o.get("standalone"));
    if (problem != null) {
      repair(headerEndLine, headerEndColumn, problem + ". Added version=\"1.0\"");
      o.put("version", "1.0");
    }
    xml11 = "1.1".equals(o.get("version"));
    standalone = "yes".equals(o.get("standalone"));
    locator.setXMLVersion(xml11 ? "1.1" : "1.0");
    closeDeclaration(closes);
    if (!o.isEmpty()) {
      locate();
      content.declaration(o.get("version"), o.get("encoding"), o.get("standalone"));
    }
  }

  @Override
  Map<String, String> options(String what, Set<String> allowed)
      throws IOException, SAXException {
    Map<String, String> options = new HashMap<>();
    for (Attribute a : attributes(whitespace(), line, column)) {
      if (allowed.contains(a.name())) {
        options.put(a.name(), a.value());
      } else {
        if (inDoctype()) {
          throw error(what + " has no '" + a.name() + "'");
        }
        Name place = attributePlaces.get(a.name());
        repair(place.line(), place.column(), what + " has no '" + a.name() + "'. Dropped");
      }
    }
    return options;
  }

  // Strings

  /** Where the string that opens here has its closing quote, or -1. */
  private int closingQuote(int open) throws IOException {
    for (int i = open + 1; ; i++) {
      switch (at(i)) {
        case END -> {
          return -1;
        }
        case '"' -> {
          return i;
        }
        case '\\' -> {
          if (at(i + 1) != END) {
            i++;
          }
        }
        default -> { }
      }
    }
  }

  /** Drops a string where there can't be one. */
  void dropString() throws IOException, SAXException {
    string(Kind.VALUE);
  }

  private String string(Kind kind) throws IOException, SAXException {
    int startLine = line;
    int startColumn = column;
    int close = closingQuote(0);
    int end = close;
    if (close < 0 || offset + close >= clean && isDoubtful(0, close)
        && !(inProperties && isInstructionEnd(close + 1) && !spansLines(0, close))) {
      end = closerQuote(close, kind);
    }
    next();
    if (end == 0) {
      repair(startLine, startColumn, "this quote opens nothing. Dropped");
      return "";
    }
    String text = contents(offset + end - 1);
    if (end == close) {
      next();
    } else {
      repair(startLine, startColumn, "the closing quote of this string is missing. Added after "
          + (text.isEmpty() ? "the opening one"
              : "\"" + text.substring(Math.max(0, text.length() - 20)) + "\""));
    }
    return text;
  }

  /** Where the string should end, or 0 if its opening quote should not be there. */
  private int closerQuote(int close, Kind kind) throws IOException {
    if (close >= 0 && !broken && offset > mistakeAhead) {
      long mistake = readable(close + 1, kind, false);
      if (mistake == Long.MAX_VALUE) {
        return close;
      }
      mistakeAhead = mistake;
    }
    if (close < 0 && !holdsStructure(1)) {
      return lengthToEnd(1);
    }
    int best = close;
    long furthest = close < 0 ? offset : readable(close + 1, kind, true);
    for (int candidate : candidates(close)) {
      if (candidate >= 0) {
        long reach =
            candidate == 0 ? readable(1, null, true) : readable(candidate, kind, true);
        if (reach > furthest) {
          furthest = reach;
          best = candidate;
        }
      }
    }
    return best < 0 ? lengthToEnd(1) : best;
  }

  private boolean isDoubtful(int open, int close) throws IOException {
    int after = at(close + 1);
    return after != END && !XmlChars.isWhitespace(after) && after != '[' && after != ']'
        || spansLines(open, close);
  }

  private int stringStart(int i) throws IOException {
    while (at(i) != '"') {
      i++;
    }
    return i;
  }

  private int lengthToEnd(int from) throws IOException {
    int i = from;
    while (at(i) != END) {
      i++;
    }
    return i;
  }

  private boolean holdsStructure(int from) throws IOException {
    for (int i = from; at(i) != END; i++) {
      if (at(i) == '[' || at(i) == ']' || at(i) == '=') {
        return true;
      }
    }
    return false;
  }

  /** Where else the string may end, best first. Zero stands for a quote that shouldn't be there. */
  private int[] candidates(int close) throws IOException {
    int line = close < 0 || spansLines(0, close) ? lineEnd(1, true) : -1;
    int end = close < 0 ? lengthToEnd(1) : close;
    int from = Math.max(1, end - STRING_END);
    at(end);
    String tail = new String(buffer, position + from, end - from);
    return new int[] {line, before(BRACKETS, tail, from), before(STRUCTURE, tail, from),
        before(MORE_STRUCTURE, tail, from), 0};
  }

  private static int before(Pattern structure, String tail, int from) {
    Matcher m = structure.matcher(tail);
    return m.find() ? from + m.start() : -1;
  }

  /**
   * The end of the line, less whitespace and the brackets that were meant to come after it.
   *
   * @param lessComment whether to leave out a comment at the end of the line too, or the end of an
   *     instruction that opened before this
   */
  private int lineEnd(int from, boolean lessComment) throws IOException {
    int end = from;
    if (lessComment) {
      end = lastComment(from);
    } else {
      while (at(end) != END && at(end) != '\n' && at(end) != '\r') {
        end++;
      }
    }
    boolean opened = false;
    for (int i = from; i < end; i++) {
      opened |= at(i) == '[';
    }
    while (end > from) {
      int last = at(end - 1);
      if (last == '[') {
        opened = false;
        for (int i = from; i < end - 1; i++) {
          opened |= at(i) == '[';
        }
      } else if (!XmlChars.isWhitespace(last) && (last != ']' || opened)) {
        break;
      }
      end--;
    }
    if (lessComment && end - 2 >= from && isInstructionEnd(end - 2)) {
      for (int i = from; !isInstruction(i); i++) {
        if (i == end - 2) {
          return i;
        }
      }
    }
    return end;
  }

  /**
   * Where the line ends, or where the last thing on it starts if that is a comment, after space
   * or a bracket.
   */
  private int lastComment(int from) throws IOException {
    int checked = from; // A comment that opens before this ends where one did that isn't the last.
    for (int i = from; ; i++) {
      if (at(i) == END || at(i) == '\n' || at(i) == '\r') {
        return i;
      }
      if (!isComment(i) || !XmlChars.isWhitespace(at(i - 1)) && "[]".indexOf(at(i - 1)) < 0) {
        continue;
      }
      if (at(i + 1) == '/') {
        return i;
      }
      if (i >= checked && commentEnd(i) >= 0) {
        checked = commentEnd(i);
        int after = checked;
        while (at(after) == ' ' || at(after) == '\t') {
          after++;
        }
        if (!spansLines(i, checked)
            && (at(after) == END || at(after) == '\n' || at(after) == '\r')) {
          return i;
        }
      }
    }
  }

  /**
   * How far the document can be read from so many characters ahead, looking only at which token may
   * follow which.
   *
   * @param kind the string that would have ended there, or null if there was none
   * @param toDoubt whether a string that is doubtful itself is far enough
   */
  private long readable(int i, Kind kind, boolean toDoubt) throws IOException {
    int start = i;
    boolean attributesMayFollow = kind == null || kind == Kind.ATTRIBUTE;
    boolean declaration = false; // Its next string is its value, and no text.
    boolean prolog = inDoctype();
    boolean afterValue = kind == Kind.ATTRIBUTE || kind == Kind.VALUE;
    while (i - start < READ_AHEAD) {
      int from = i;
      i = skipSpace(i);
      boolean touching = i == from && afterValue;
      int c = at(i);
      if (c == END) {
        clean = toDoubt ? clean : Long.MAX_VALUE;
        return Long.MAX_VALUE;
      }
      int token = i;
      int nameEnd = nameEnd(i);
      if (nameEnd > i) {
        if (touching) {
          return offset + token;
        }
        i = nameEnd;
        int equals = skipSpace(i);
        if (at(equals) == '=') {
          int value = skipSpace(equals + 1);
          i = !attributesMayFollow ? -1
              : toDoubt && at(value) != '"' ? bareValueEnd(value) : stringEnd(value);
          afterValue = true;
        } else {
          afterValue = false;
        }
        attributesMayFollow = true;
      } else {
        switch (c) {
          case '"' -> {
            i = touching ? -1 : stringEnd(i);
            afterValue = declaration;
            attributesMayFollow = false;
            declaration = false;
          }
          case '[' -> {
            i = attributesMayFollow ? i + 1 : -1;
            attributesMayFollow = false;
            afterValue = false;
            declaration = false;
          }
          case ']' -> {
            i++;
            attributesMayFollow = false;
            afterValue = false;
            declaration = false;
          }
          case '/' -> {
            i = isComment(i) ? commentEnd(i) : -1;
            attributesMayFollow = false;
            afterValue = false;
            declaration = false;
          }
          case '#' -> {
            i = toDoubt ? hashCommentEnd(i) : -1;
            attributesMayFollow = false;
            afterValue = false;
            declaration = false;
          }
          case '<' -> {
            i = starts(i, "<!DOCTYPE") ? doctypeEnd(i)
                : toDoubt && starts(i, "<!--") ? xmlCommentEnd(i) : instructionEnd(i);
            attributesMayFollow = false;
            afterValue = false;
            declaration = false;
          }
          case '?' -> {
            if (attributesMayFollow && isInstructionEnd(i)) { // The end of <?xml.
              i += 2;
              attributesMayFollow = false;
              afterValue = false;
              break;
            }
            boolean xml = isXml(i + 1);
            i = toDoubt && ncNameEnd(i + 1) > i + 1 ? ncNameEnd(i + 1) : -1;
            attributesMayFollow = xml;
            afterValue = false;
            declaration = !xml; // As it was, its string comes next.
          }
          case '&' -> {
            i = referenceEnd(i, toDoubt);
            attributesMayFollow = false;
            afterValue = false;
            declaration = false;
          }
          case '!' -> { // As the prolog was before version 0.5.
            i = toDoubt && ncNameEnd(i + 1) > i + 1 ? ncNameEnd(i + 1) : -1;
            attributesMayFollow = true;
            afterValue = false;
            declaration = true;
            prolog = true;
          }
          case '%' -> {
            i = prolog && isParameter(i) ? referenceEnd(i, toDoubt) : -1;
            afterValue = false;
          }
          default -> i = -1;
        }
      }
      if (i < 0) {
        return offset + token;
      }
      boolean string = c != '/' && (c != '#' || at(skipSpace(token + 1)) == '"');
      if (toDoubt && string && at(i - 1) == '"' && isDoubtful(stringStart(token), i - 1)) {
        return offset + i;
      }
    }
    if (!toDoubt) {
      clean = Math.max(clean, offset + i);
    }
    return Long.MAX_VALUE;
  }

  /**
   * Where the reference to an entity ends that opens here, or -1 if there is none.
   *
   * @param lenient whether it may be one to a character, or have no semicolon
   */
  private int referenceEnd(int open, boolean lenient) throws IOException {
    int name = open + (lenient && at(open + 1) == '#' ? 2 : 1);
    int end = name;
    if (name == open + 1) {
      end = ncNameEnd(name);
    } else {
      while (at(end) < 0x80 && Character.isLetterOrDigit(at(end))) {
        end++;
      }
    }
    return end == name ? -1 : at(end) == ';' ? end + 1 : lenient ? end : -1;
  }

  /** The end of what a {@code #} that shouldn't be there is read as. */
  private int hashCommentEnd(int i) throws IOException {
    int open = skipSpace(i + 1);
    if (at(open) == '"') {
      return stringEnd(open);
    }
    while (at(i) != END && at(i) != '\n' && at(i) != '\r') {
      i++;
    }
    return i;
  }

  /** The place after the string that opens here, or -1 if there is none or it never closes. */
  private int stringEnd(int open) throws IOException {
    return at(open) == '"' ? closingQuote(open) + 1 > 0 ? closingQuote(open) + 1 : -1 : -1;
  }

  /**
   * Where a value without an opening quote ends, or -1 if there is none. That is after the closing
   * quote, if the line has one that fits, and otherwise at the end of the word.
   */
  private int bareValueEnd(int i) throws IOException {
    int word = i;
    while (at(word) != END && !XmlChars.isWhitespace(at(word))
        && "\"[]{}=".indexOf(at(word)) < 0) {
      word++;
    }
    if (word == i || "#?!&".indexOf(at(i)) >= 0 && word == i + 1) {
      return -1;
    }
    int quote = word;
    while (at(quote) != END && at(quote) != '\n' && at(quote) != '\r' && at(quote) != '"'
        && quote - word < STRING_END) {
      quote++;
    }
    if (at(quote) == '"') {
      int after = at(quote + 1);
      String value = new String(buffer, position + i, quote - i);
      if ((after == END || XmlChars.isWhitespace(after) || after == '[' || after == ']')
          && !BRACKETS.matcher(value).find() && !STRUCTURE.matcher(value).find()) {
        return quote + 1;
      }
    }
    return at(skipSpace(word)) == '=' ? -1 : at(word) == '"' ? word + 1 : word;
  }

  /** The text up to a position, exactly as it is written but for line breaks. */
  private String raw(int length) throws IOException, SAXException {
    StringBuilder text = new StringBuilder();
    for (long stop = offset + length; offset < stop; ) {
      text.append((char) next());
    }
    return legal(text);
  }

  /** The text up to a position, with its escapes resolved and only what XML can hold. */
  private String contents(long stop) throws IOException, SAXException {
    StringBuilder text = new StringBuilder();
    while (offset < stop) {
      int startLine = line;
      int startColumn = column;
      int c = next();
      if (c == '\r') {
        if (peek() == '\n' && offset < stop) {
          next();
        }
        text.append('\n');
      } else if (c != '\\') {
        if (xml11 && c < 0x20 && c != '\t' && c != '\n' && c != 0) {
          repair(startLine, startColumn,
              String.format("the character U+%04X has to be escaped", c));
        }
        text.append((char) c);
      } else {
        int length = escape(text, stop);
        if (length == 0) {
          repair(startLine, startColumn, "unknown escape: \\ followed by "
              + (offset < stop ? show(peek()) : "the end of the string")
              + ". Read as it is written");
          text.append('\\');
        }
        for (; length > 0; length--) {
          next();
        }
      }
    }
    return legal(text);
  }

  /** Adds the character that the escape stands for. Says how long it is, or 0 if it is none. */
  private int escape(StringBuilder text, long stop) throws IOException {
    int escaped = offset < stop ? "\"\\/nrtbf".indexOf(peek()) : -1;
    if (escaped >= 0 && (escaped < 6 || xml11)) {
      text.append("\"\\/\n\r\t\b\f".charAt(escaped));
      return 1;
    }
    if (offset + 5 > stop || peek() != 'u') {
      return 0;
    }
    int value = 0;
    for (int i = 1; i <= 4; i++) {
      int digit = at(i) < 0x80 ? Character.digit(at(i), 16) : -1;
      if (digit < 0) {
        return 0;
      }
      value = value * 16 + digit;
    }
    text.append((char) value);
    return 5;
  }

  private String legal(StringBuilder text) throws SAXException {
    boolean reported = false;
    for (int i = 0; i < text.length(); ) {
      int c = text.codePointAt(i);
      if (!XmlChars.isChar(c, xml11)) {
        if (!reported) {
          repair(c == BAD_BYTES.charAt(0)
              ? "some bytes here are not valid in the document's encoding"
              : String.format("the character U+%04X can't appear in XML", c));
          reported = true;
        }
        text.setCharAt(i, '\uFFFD');
      }
      i += Character.charCount(c);
    }
    return text.toString();
  }
}
