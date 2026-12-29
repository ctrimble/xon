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
  private static final Map<String, String> XML_ENTITIES =
      Map.of("amp", "&", "lt", "<", "gt", ">", "quot", "\"", "apos", "'");

  /** A mistake found by a method of the strict parser. Whoever called it does the repair. */
  private static final class Mistake extends SAXParseException {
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
  private String entityBeingDeclared;
  /** Entities whose only declaration was dropped, so that using them is no news. */
  private final Set<String> droppedEntities = new HashSet<>();

  BestEffortParser(Reader in, InputSource source, Output out) {
    super(in, source, null, out);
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

  private void repair(String message) throws SAXException {
    repair(line, column, message);
  }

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
      case '?' -> instruction();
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

  /** Whether the character starts nothing at all. */
  private static boolean isStray(int c) {
    return c != END && !XmlChars.isWhitespace(c) && "\"[]{}#?!&".indexOf(c) < 0;
  }

  /** Drops characters that start nothing, up to the next that may start something. */
  private void dropStray() throws IOException, SAXException {
    int startLine = line;
    int startColumn = column;
    StringBuilder dropped = new StringBuilder();
    do {
      dropped.append((char) next());
    } while (isStray(peek()) && !XmlChars.isNameStart(peekCodePoint()));
    repair(startLine, startColumn, "'" + dropped + "' starts nothing in XON. Dropped"
        + (dropped.toString().equals(",") ? ". Whitespace is what separates children" : ""));
  }

  @Override
  void sendGap(String space) throws SAXException {
    if (inDoctype) {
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
      boolean inside = isAttribute(1);
      next();
      spaceSkipped = false;
      headerEndLine = line;
      headerEndColumn = column;
      block = true;
      if (inside) {
        String space = whitespace();
        repair("attributes go in front of the '['. Read as attributes of '" + name.qName() + "'");
        attributes(attributes, space, headerEndLine, headerEndColumn);
      }
    }
    Item node = new Item(Item.Kind.START, name.line(), name.column(), headerEndLine,
        headerEndColumn, block ? null : "", name, attributes,
        name.startsLine(), width(name.indent()));
    placement.put(node);
    if (!block) {
      placement.put(Item.impliedEnd(headerEndLine, headerEndColumn));
    }
  }

  /** Whether an attribute is so many characters ahead, after any whitespace. */
  private boolean isAttribute(int ahead) throws IOException {
    int i = skipSpace(ahead);
    int end = nameEnd(i);
    return end > i && at(skipSpace(end)) == '=';
  }

  /** An attribute where there can't be one. It stays in its place, as an element with text. */
  private void lateAttribute(Name name) throws IOException, SAXException {
    next();
    String value = attributeValue(name);
    if (NamespaceScopes.declaredPrefix(name.qName()) != null) {
      repair(name.line(), name.column(), "'" + name.qName()
          + "' declares a namespace, but isn't right after an element's name. Dropped");
      return;
    }
    repair(name.line(), name.column(), "the attribute '" + name.qName() + "' isn't right after its"
        + " element's name. Read as an element of that name");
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
      if (XmlChars.isNameStart(peekCodePoint())) {
        Name name = name("an attribute name");
        String after = whitespace();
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
      } else if (isStray(peek()) && peek() != '=') {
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
        || (c == ']' || c == '}') && !inDoctype && placement.beforeRoot());
  }

  private String attributeValue(Name name) throws IOException, SAXException {
    String gap = whitespace();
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
    Item node = startOf(Item.Kind.COMMENT);
    int startLine = line;
    int startColumn = column;
    next();
    String gap = whitespace();
    String text;
    if (peek() == '"') {
      text = value();
    } else {
      repair(startLine, startColumn, "a comment goes in double quotes");
      boolean sameLine = gap.indexOf('\n') < 0 && gap.indexOf('\r') < 0;
      if (sameLine && peek() != END) {
        int end = lineEnd(0);
        boolean closed = end > 0 && at(end - 1) == '"';
        text = raw(closed ? end - 1 : end).stripTrailing();
        if (closed) {
          next();
        }
      } else {
        text = "";
        leave(gap);
      }
    }
    String legal = text.replace('\r', '\n').replaceAll("-(?=-)", "- ").replaceAll("-\\z", "- ");
    legal = withoutReferences(legal);
    if (!legal.equals(text)) {
      repair(startLine, startColumn, "this comment holds something that XML can't, like \"--\"");
    }
    deliver(ended(node, legal));
  }

  @Override
  void instruction() throws IOException, SAXException {
    Item node = startOf(Item.Kind.INSTRUCTION);
    int startLine = line;
    int startColumn = column;
    next();
    if (!XmlChars.isNameStart(peekCodePoint())) {
      repair(startLine, startColumn, "'?' needs a name right after it. Dropped");
      return;
    }
    String target = ncName("a target");
    Name name = new Name(target, startLine, startColumn, "", false, line, column);
    String gap = whitespace();
    String data = "";
    if (peek() == '"') {
      data = value();
    } else {
      repair(startLine, startColumn, "the processing instruction '" + target
          + "' needs its data in quotes, even when that is empty");
      leave(gap);
    }
    if (target.equalsIgnoreCase("xml")) {
      repair(startLine, startColumn, "the processing instruction target '" + target
          + "' is reserved by XML. Dropped");
      return;
    }
    String legal = withoutReferences(data.replace('\r', '\n').replace("?>", "? >")
        .replaceAll("\\A[ \\t\\n]+", ""));
    if (!legal.equals(data)) {
      repair(startLine, startColumn, "the data of '" + target + "' holds something that XML can't,"
          + " like \"?>\" or a space at its start");
    }
    deliver(new Item(node.kind(), startLine, startColumn, line, column, legal, name, null,
        node.startsLine(), node.indent()));
  }

  /** The node ended before the whitespace that has been read, so that belongs to what follows. */
  private void leave(String gap) {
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
    if (inDoctype) {
      send(item);
    } else {
      placement.put(item);
    }
  }

  @Override
  void entity() throws IOException, SAXException {
    Item node = startOf(Item.Kind.ENTITY);
    int startLine = line;
    int startColumn = column;
    next();
    boolean parameter = peek() == '%';
    if (parameter) {
      next();
    }
    if (!XmlChars.isNameStart(peekCodePoint())) {
      repair(startLine, startColumn, "'&' needs a name right after it. Dropped");
      return;
    }
    String name = ncName("an entity name");
    node = ended(node, (inDoctype ? "%" : "") + name);
    if (peek() == ';') {
      repair("a reference has no ';' in XON. Dropped");
      next();
    }
    if (inDoctype) {
      if (parameter) {
        undeclaredEntitiesAllowed = !standalone;
        send(node);
      } else {
        repair(startLine, startColumn, "a reference among the declarations is to a parameter"
            + " entity, like &%name. Dropped");
      }
      return;
    }
    if (!parameter && !internalEntities.contains(name)
        && (externalEntities.contains(name) || undeclaredEntitiesAllowed)) {
      placement.put(node);
      return;
    }
    String text = parameter || internalEntities.contains(name)
        ? null : XML_ENTITIES.get(name);
    if (text != null || parameter || internalEntities.contains(name)
        || !droppedEntities.contains(name)) {
      repair(startLine, startColumn, text != null
        ? "&" + name + " is XML's way to write a character. XON has it as it is"
        : internalEntities.contains(name)
            ? "the entity '" + name + "' has text of its own, and XON never expands entities."
                + " Read as text"
            : "the entity '" + name + "' is not declared. Read as text");
    }
    placement.put(new Item(Item.Kind.TEXT, startLine, startColumn, node.line(), node.column(),
        text != null ? text : "&" + name + ";", null, null, node.startsLine(), node.indent()));
  }

  // The prolog

  @Override
  void prolog() throws IOException, SAXException {
    int startLine = line;
    int startColumn = column;
    next();
    String keyword = XmlChars.isNameStart(peekCodePoint()) ? ncName("a declaration") : "";
    if (keyword.equals("document") && first) {
      documentProperties();
      return;
    }
    if (keyword.equals("doctype") && !seenDoctype && placement.beforeRoot()) {
      if (XmlChars.isNameStart(codePointAt(skipSpace(0)))) {
        doctype();
        return;
      }
    }
    if (keyword.equals("document")) {
      repair(startLine, startColumn,
          "!document goes before everything else, and only once. Dropped");
      attributes(whitespace(), line, column);
      return;
    }
    repair(startLine, startColumn, switch (keyword) {
      case "doctype" -> seenDoctype ? "a second doctype. Dropped"
          : placement.beforeRoot() ? "a doctype needs the root element's name. Dropped"
          : "the doctype goes before the root element. Dropped";
      default -> "'!" + keyword + "' means nothing here. Dropped";
    });
    skipDeclaration(startLine);
    int block = skipSpace(0);
    if (at(block) == '[') {
      skipBlock();
    }
  }

  /** Skips the names on this line, and any attributes and strings after them. */
  private void skipDeclaration(int startLine) throws IOException, SAXException {
    nextElement = null;
    while (true) {
      int i = skipSpace(0);
      int c = at(i);
      boolean sameLine = !spansLines(0, i) && line == startLine;
      if (c == '"' || isAttribute(0)) {
        whitespace();
        if (c != '"') {
          Name name = name("a name");
          whitespace();
          next();
          attributeValue(name);
        } else {
          string(Kind.VALUE);
        }
      } else if (sameLine && (isStray(c) || c == '&' && inDoctype)) {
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
      next();
      depth += c == '[' ? 1 : c == ']' ? -1 : 0;
      if (c == ']' && depth == 0) {
        return;
      }
    }
  }

  private void doctype() throws IOException, SAXException {
    seenDoctype = true;
    whitespace();
    String name = qName("the doctype's root element name");
    Map<String, String> ids = options("a doctype", Set.of("public", "system"));
    String problem =
        XmlChars.externalIdProblem(ids.get("public"), ids.get("system"), false, xml11);
    if (problem != null) {
      repair(problem + ". Its identifiers are dropped");
      ids.clear();
    }
    undeclaredEntitiesAllowed = ids.containsKey("system") && !standalone;
    if (nextElement == null && peek() == '{') {
      repair("XON has no curly braces. Read as a '['");
    }
    boolean block = nextElement == null && (peek() == '[' || peek() == '{');
    if (block) {
      next();
      spaceSkipped = false;
      locate();
    } else {
      locate(headerEndLine, headerEndColumn);
    }
    lexical.startDTD(name, ids.get("public"), ids.get("system"));
    if (block) {
      inDoctype = true;
      declarations();
      inDoctype = false;
    }
    lexical.endDTD();
  }

  @Override
  void documentProperties() throws IOException, SAXException {
    Map<String, String> o = options("!document", Set.of("version", "encoding", "standalone"));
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
    if (!o.isEmpty()) {
      locate(headerEndLine, headerEndColumn);
      content.declaration(o.get("version"), o.get("encoding"), o.get("standalone"));
    }
  }

  @Override
  String entityName() throws IOException, SAXException {
    entityBeingDeclared = super.entityName();
    return entityBeingDeclared;
  }

  @Override
  Map<String, String> options(String what, Set<String> allowed)
      throws IOException, SAXException {
    Map<String, String> options = new HashMap<>();
    for (Attribute a : attributes(whitespace(), line, column)) {
      if (allowed.contains(a.name())) {
        options.put(a.name(), a.value());
      } else {
        if (inDoctype) {
          throw error(what + " has no '" + a.name() + "'");
        }
        Name place = attributePlaces.get(a.name());
        repair(place.line(), place.column(), what + " has no '" + a.name() + "'. Dropped");
      }
    }
    return options;
  }

  @Override
  void declarations() throws IOException, SAXException {
    while (true) {
      String before = spaceSkipped ? space : whitespace();
      if (nextElement != null || XmlChars.isNameStart(peekCodePoint())) {
        repair(nextElement == null ? line : nextElement.line(),
            nextElement == null ? column : nextElement.column(),
            "the doctype's ']' is missing in front of this element. Added");
        leave(before);
        return;
      }
      spaceSkipped = false;
      locate();
      sendGap(before);
      int c = peek();
      switch (c) {
        case '#' -> comment();
        case '?' -> instruction();
        case '&' -> entity();
        case '!' -> {
          int startLine = line;
          int startColumn = column;
          entityBeingDeclared = null;
          try {
            declaration();
          } catch (Mistake e) {
            if (entityBeingDeclared != null) {
              droppedEntities.add(entityBeingDeclared);
            }
            repair(startLine, startColumn, e.getMessage() + ". This declaration is dropped");
            skipDeclaration(startLine);
          }
        }
        case ']', '}' -> {
          if (c == '}') {
            repair("XON has no curly braces. Read as a ']'");
          }
          next();
          locate();
          return;
        }
        case END -> {
          repair("the document ends inside the doctype. Its ']' is added");
          locate();
          return;
        }
        case '"' -> {
          repair("text among the declarations. Dropped");
          string(Kind.VALUE);
        }
        case '[', '{' -> {
          repair("a stray '" + (char) c + "' among the declarations. Dropped");
          next();
        }
        default -> dropStray();
      }
    }
  }

  // Strings

  /** The character so many ahead of the next one, or END. */
  private int at(int ahead) throws IOException {
    return position + ahead < limit || fill(ahead + 1) ? buffer[position + ahead] : END;
  }

  private int codePointAt(int ahead) throws IOException {
    int c = at(ahead);
    int low = c != END && Character.isHighSurrogate((char) c) ? at(ahead + 1) : END;
    return low != END && Character.isLowSurrogate((char) low)
        ? Character.toCodePoint((char) c, (char) low) : c;
  }

  private int skipSpace(int i) throws IOException {
    while (XmlChars.isWhitespace(at(i))) {
      i++;
    }
    return i;
  }

  /** Where the qualified name here ends, or the same place if there is none. */
  private int nameEnd(int i) throws IOException {
    int end = ncNameEnd(i);
    if (end > i && at(end) == ':') {
      int local = ncNameEnd(end + 1);
      return local > end + 1 ? local : end;
    }
    return end;
  }

  private int ncNameEnd(int i) throws IOException {
    int c = codePointAt(i);
    if (!XmlChars.isNameStart(c)) {
      return i;
    }
    while (XmlChars.isNamePart(c)) {
      i += Character.charCount(c);
      c = codePointAt(i);
    }
    return i;
  }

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

  private String string(Kind kind) throws IOException, SAXException {
    int startLine = line;
    int startColumn = column;
    int close = closingQuote(0);
    int end = close;
    if (close < 0 || offset + close >= clean && isDoubtful(0, close)) {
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
    if (close < 0 && !holdsStructure()) {
      return lengthToEnd();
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
    return best < 0 ? lengthToEnd() : best;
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

  private int lengthToEnd() throws IOException {
    int i = 1;
    while (at(i) != END) {
      i++;
    }
    return i;
  }

  private boolean holdsStructure() throws IOException {
    for (int i = 1; at(i) != END; i++) {
      if (at(i) == '[' || at(i) == ']' || at(i) == '=') {
        return true;
      }
    }
    return false;
  }

  /** Where else the string may end, best first. Zero stands for a quote that shouldn't be there. */
  private int[] candidates(int close) throws IOException {
    int line = close < 0 || spansLines(0, close) ? lineEnd(1) : -1;
    int end = close < 0 ? lengthToEnd() : close;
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

  /** The end of the line, less whitespace and the brackets that were meant to come after it. */
  private int lineEnd(int from) throws IOException {
    int end = from;
    boolean opened = false;
    while (at(end) != END && at(end) != '\n' && at(end) != '\r') {
      opened |= at(end) == '[';
      end++;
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
    return end;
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
          case '#' -> {
            i = stringEnd(skipSpace(i + 1));
            attributesMayFollow = false;
            afterValue = true;
            declaration = false;
          }
          case '?' -> {
            int name = ncNameEnd(i + 1);
            i = name > i + 1 ? stringEnd(skipSpace(name)) : -1;
            attributesMayFollow = false;
            afterValue = true;
            declaration = false;
          }
          case '&', '!' -> {
            int name = c == '&' && at(i + 1) == '%' ? i + 2 : i + 1;
            i = ncNameEnd(name) > name ? ncNameEnd(name) : -1;
            attributesMayFollow = c == '!';
            afterValue = false;
            declaration = c == '!';
          }
          case '%' -> {
            i = declaration && ncNameEnd(i + 1) > i + 1 ? ncNameEnd(i + 1) : -1;
            afterValue = false;
          }
          default -> i = -1;
        }
      }
      if (i < 0) {
        return offset + token;
      }
      if (toDoubt && at(i - 1) == '"' && isDoubtful(stringStart(token), i - 1)) {
        return offset + i;
      }
    }
    if (!toDoubt) {
      clean = Math.max(clean, offset + i);
    }
    return Long.MAX_VALUE;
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
