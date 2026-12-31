package com.xiantrimble.xon;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.xml.sax.SAXException;

/**
 * Reads a DOCTYPE, which XON writes exactly as XML does, for a {@link XonParser}. It doesn't
 * validate, and never loads anything: an external entity is reported as skipped and an external DTD
 * by its identifiers.
 *
 * <p>The text of a parameter entity is read in place of a reference to it. A mistake in there is
 * reported where the reference is.
 */
class DoctypeReader {

  static final int END = XonParser.END;

  /** Entities can be made to grow without end, so there is one. */
  private static final int MOST_EXPANDED = 10_000_000;

  static final Map<String, String> OLD_DECLARATIONS = Map.of(
      "element", "ELEMENT", "attribute", "ATTLIST", "entity", "ENTITY", "notation", "NOTATION");

  /** What a declaration says of an entity. The text is null if it is in another file. */
  record Entity(String text, boolean unparsed) {}

  /** A reference to a character, whose name is null, or to an entity, whose character is. */
  private record Reference(String character, String name) {}

  private record Input(String entity, String text, int position) {}

  final XonParser host;
  final Map<String, Entity> entities = new HashMap<>();
  boolean inSubset;
  /** Where the document ends for this, which is only sooner while mending it. */
  long limit = Long.MAX_VALUE;

  /** The entity that is being read, or null in the document itself, and those around it. */
  private String entity;
  private String text;
  private int position;
  private final Deque<Input> inputs = new ArrayDeque<>();
  private long expanded;

  DoctypeReader(XonParser host) {
    this.host = host;
  }

  /** Reads all of {@code <!DOCTYPE … [ … ]>}. */
  void doctype() throws IOException, SAXException {
    skip(9);
    needSpace("after <!DOCTYPE");
    String name = qName("the DOCTYPE's root element name");
    String[] ids = skipSpace() ? externalId(false) : new String[2];
    skipSpace();
    host.undeclaredEntitiesAllowed = ids[1] != null && !host.standalone;
    boolean subset = take("[");
    host.locate();
    host.lexical.startDTD(name, ids[0], ids[1]);
    if (subset) {
      subset();
      skipSpace();
    }
    expect(">", "at the end of the DOCTYPE");
    host.locate();
    host.lexical.endDTD();
  }

  void subset() throws IOException, SAXException {
    inSubset = true;
    while (!subsetEnd()) {
      markup();
    }
    inSubset = false;
  }

  /** Reads what the text of the entities says that this is in, and nothing after them. */
  final void readEntity() throws IOException, SAXException {
    while (entity != null) {
      skipSpace();
      if (peek() == END) {
        leave();
      } else {
        markup();
      }
    }
  }

  private boolean subsetEnd() throws IOException, SAXException {
    betweenDeclarations();
    leaveEntities();
    return entity == null && take("]");
  }

  /** Goes on in the document, or in the entity around this one, where the text of one has ended. */
  private void leaveEntities() throws IOException, SAXException {
    while (entity != null && peek() == END) {
      leave();
      betweenDeclarations();
    }
  }

  /** Only a parameter entity has events around what its text says. */
  final void leave() throws SAXException {
    if (entity.startsWith("%")) {
      host.lexical.endEntity(entity);
    }
    Input outer = inputs.pop();
    entity = outer.entity();
    text = outer.text();
    position = outer.position();
  }

  final boolean isInEntity() {
    return entity != null;
  }

  private void enter(String name, String value) throws SAXException {
    if (name.equals(entity) || inputs.stream().anyMatch(i -> name.equals(i.entity()))) {
      throw host.error("the entity '" + name + "' contains itself");
    }
    expanded += value.length() + 1;
    if (expanded > MOST_EXPANDED) {
      throw host.error("the entities expand to more text than this reader takes");
    }
    inputs.push(new Input(entity, text, position));
    entity = name;
    text = value;
    position = 0;
  }

  /** Skips the whitespace in front of a declaration. An entity's text has no place in the layout. */
  void betweenDeclarations() throws IOException, SAXException {
    if (entity != null) {
      skipSpace();
      return;
    }
    String space = host.whitespace();
    host.locate();
    host.sendGap(space);
    if (host.evidence != null && peek() != ']') {
      host.evidence.child(host.doctypeIndent, space, false);
    }
  }

  void markup() throws IOException, SAXException {
    int c = peek();
    if (c == '/' && (at(1) == '*' || at(1) == '/')) {
      throw host.error(
          "a comment in a DOCTYPE is written <!-- text -->, as in XML, not /* text */");
    }
    if (c == '?') {
      throw host.oldInstruction();
    }
    if (c == '!') {
      throw oldDeclaration();
    }
    if (c == '&') {
      throw host.error("a reference among the declarations is to a parameter entity, like %name;");
    }
    if (starts("<!--")) {
      comment();
    } else if (starts("<?")) {
      instruction();
    } else if (take("%")) {
      parameterReference();
    } else if (take("<!ELEMENT")) {
      elementDeclaration();
    } else if (take("<!ATTLIST")) {
      attributeDeclarations();
    } else if (take("<!ENTITY")) {
      entityDeclaration();
    } else if (take("<!NOTATION")) {
      notationDeclaration();
    } else if (starts("<![")) {
      throw host.error("<![ is only allowed in an external DTD");
    } else if (c == END) {
      throw host.error("the DOCTYPE never closes");
    } else {
      throw host.error("expected a declaration or ']' in the DOCTYPE but found " + show());
    }
  }

  /** The mistake of writing a declaration as before version 0.5, with only an exclamation mark. */
  private SAXException oldDeclaration() throws IOException, SAXException {
    String keyword = slice(1, ncNameLength(1));
    return host.error(OLD_DECLARATIONS.containsKey(keyword)
        ? oldDeclaration(keyword) : "expected a declaration or ']' in the DOCTYPE but found '!'");
  }

  static String oldDeclaration(String keyword) {
    return "a declaration is written <!" + OLD_DECLARATIONS.get(keyword)
        + " ...> in XON, as in XML, not !" + keyword;
  }

  private void comment() throws IOException, SAXException {
    int line = host.line;
    skip(4);
    String comment = until("--", "comment", line, false);
    if (!(at(2) == '>')) {
      throw host.error("a comment can't contain \"--\" or end with \"-\"");
    }
    skip(3);
    host.locate();
    host.sendComment(comment);
  }

  private void instruction() throws IOException, SAXException {
    if (entity == null) {
      host.instruction();
      return;
    }
    skip(2);
    String target = ncName("a processing instruction target");
    if (target.equals("xml")) {
      throw host.error("the XML declaration goes at the very start");
    }
    if (!skipSpace() && !starts("?>")) {
      throw host.error("expected whitespace or '?>' after '" + target + "' but found " + show());
    }
    String data = until("?>", "instruction", host.line, true);
    host.reject(XmlChars.instructionProblem(target, data, host.xml11));
    host.sendInstruction(target, data);
  }

  void parameterReference() throws IOException, SAXException {
    String name = '%' + ncName("an entity name after '%'");
    expect(";", "after '" + name + "'");
    refer(name);
  }

  /** Reads the text of a parameter entity next, if it has any here. */
  final void refer(String name) throws SAXException {
    host.locate();
    Entity declared = entities.get(name);
    if (declared == null || declared.text() == null) {
      host.undeclaredEntitiesAllowed = !host.standalone;
      host.sendEntity(name);
    } else {
      enter(name, declared.text());
      host.lexical.startEntity(name);
    }
  }

  /** Reads the {@code >} that every declaration ends with. */
  void endDeclaration(String what) throws IOException, SAXException {
    skipSpace();
    expect(">", "at the end of the declaration of " + what);
    host.locate();
  }

  private void elementDeclaration() throws IOException, SAXException {
    needSpace("after <!ELEMENT");
    String name = qName("an element name");
    needSpace("after '" + name + "'");
    int end = 0;
    while (at(end) != '<' && at(end) != '>' && at(end) != END) {
      end++;
    }
    String model = slice(0, end).replaceAll("[ \\t\\r\\n]+", " ").replaceAll(" \\z", "");
    host.reject(DtdSyntax.contentModelProblem(model));
    skip(end);
    endDeclaration("'" + name + "'");
    host.declarations.elementDecl(name, DtdSyntax.compact(model));
  }

  private void attributeDeclarations() throws IOException, SAXException {
    String lineIndent = host.lineIndent.toString();
    needSpace("after <!ATTLIST");
    String element = qName("an element name");
    String firstSpace = "";
    int count = 0;
    while (true) {
      String space = slice(0, spaceLength());
      boolean separated = skipSpace();
      firstSpace = count == 0 ? space : firstSpace;
      if (!XmlChars.isNameStart(codePointAt(0))) {
        break;
      }
      if (!separated) {
        throw host.error("expected whitespace but found " + show());
      }
      String name = qName("an attribute name");
      needSpace("after '" + name + "'");
      String type = attributeType(name);
      needSpace("after the type of '" + name + "'");
      String use = take("#REQUIRED") ? "#REQUIRED" : take("#IMPLIED") ? "#IMPLIED"
          : take("#FIXED") ? "#FIXED" : null;
      if ("#FIXED".equals(use)) {
        needSpace("after #FIXED");
      }
      String value = use == null || use.equals("#FIXED")
          ? DtdSyntax.normalize(type, attributeValue(name)) : null;
      declareAttribute(element, name, type, use, value);
      count++;
    }
    if (count > 1 && entity == null && host.evidence != null) {
      host.evidence.list(lineIndent, firstSpace);
    }
    endDeclaration("the attributes of '" + element + "'");
  }

  final void declareAttribute(String element, String name, String type, String use, String value)
      throws SAXException {
    host.attributeTypes.computeIfAbsent(element, e -> new LinkedHashMap<>()).putIfAbsent(
        name, new XonParser.Declared(DtdSyntax.reportedType(type), value));
    host.locate();
    host.declarations.attributeDecl(element, name, type, use, value);
  }

  private String attributeType(String name) throws IOException, SAXException {
    int end = 0;
    while (at(end) >= 'A' && at(end) <= 'Z') {
      end++;
    }
    String word = slice(0, end);
    int list = end;
    while (word.equals("NOTATION") && XmlChars.isWhitespace(at(list))) {
      list++;
    }
    if (at(list) == '(' && (word.isEmpty() || list > end)) {
      int close = list;
      while (at(close) != ')' && at(close) != END) {
        close++;
      }
      end = at(close) == END ? list : close + 1;
    }
    if (end == 0) {
      throw host.error("expected the type of '" + name + "' but found " + show());
    }
    String type = slice(0, end).replaceAll("[ \\t\\r\\n]+", " ");
    host.reject(DtdSyntax.attributeProblem(type, "#IMPLIED", null));
    skip(end);
    return DtdSyntax.compact(type);
  }

  private void entityDeclaration() throws IOException, SAXException {
    needSpace("after <!ENTITY");
    boolean parameter = take("%");
    if (parameter) {
      needSpace("after '%'");
    }
    String name = (parameter ? "%" : "") + ncName("an entity name");
    declaring(name);
    needSpace("after '" + name + "'");
    String what = "the entity '" + name + "'";
    if (peek() == '"' || peek() == '\'') {
      String value = entityValue(name);
      endDeclaration(what);
      entities.putIfAbsent(name, new Entity(value, false));
      host.declarations.internalEntityDecl(name, value);
      return;
    }
    String[] ids = externalId(false);
    if (ids[1] == null) {
      throw host.error("expected the text of '" + name + "' or its identifiers but found "
          + show());
    }
    boolean separated = skipSpace();
    if (!parameter && starts("NDATA")) {
      if (!separated) {
        throw host.error("expected whitespace before NDATA");
      }
      skip(5);
      needSpace("after NDATA");
      String notation = ncName("a notation name");
      endDeclaration(what);
      entities.putIfAbsent(name, new Entity(null, true));
      host.dtd.unparsedEntityDecl(name, ids[0], ids[1], notation);
      return;
    }
    endDeclaration(what);
    entities.putIfAbsent(name, new Entity(null, false));
    host.declarations.externalEntityDecl(name, ids[0], ids[1]);
  }

  /** Says which entity a declaration is about, before the rest of it has been read. */
  void declaring(String name) {}

  /** An entity's text, in which only references to characters are replaced yet. */
  private String entityValue(String name) throws IOException, SAXException {
    int quote = peek();
    skip(1);
    StringBuilder value = new StringBuilder();
    while (true) {
      int end = 0;
      while (at(end) != quote && at(end) != '%' && at(end) != '&' && at(end) != END) {
        end++;
      }
      if (at(end) == '%') {
        skip(end);
        throw host.error("'%' can't appear in an entity's text here. Write &#37;");
      }
      String found = slice(0, end);
      check(found);
      value.append(withoutReturns(found));
      skip(end);
      if (peek() == END) {
        throw host.error("the text of the entity '" + name + "' never closes");
      }
      if (peek() == quote) {
        skip(1);
        return value.toString();
      }
      skip(1);
      boolean character = peek() == '#';
      Reference reference = referenceName();
      // A reference to an entity stays as it is, but it has to look like one.
      value.append(character ? reference.character() : '&' + reference.name() + ';');
    }
  }

  private void notationDeclaration() throws IOException, SAXException {
    needSpace("after <!NOTATION");
    String name = ncName("a notation name");
    needSpace("after '" + name + "'");
    String[] ids = externalId(true);
    host.reject(XmlChars.externalIdProblem(ids[0], ids[1], true, host.xml11));
    endDeclaration("the notation '" + name + "'");
    host.dtd.notationDecl(name, ids[0], ids[1]);
  }

  /**
   * Reads {@code PUBLIC "…" "…"} or {@code SYSTEM "…"}, if one is here, and gives both identifiers.
   * A notation can have {@code PUBLIC "…"} alone.
   */
  final String[] externalId(boolean notation) throws IOException, SAXException {
    String publicId = null;
    if (take("PUBLIC")) {
      needSpace("after PUBLIC");
      publicId = literal("the public identifier")
          .replaceAll("[ \\n\\r]+", " ").replaceAll("\\A | \\z", "");
      boolean separated = skipSpace();
      if (notation && peek() != '"' && peek() != '\'') {
        return new String[] {publicId, null};
      }
      if (!separated && (peek() == '"' || peek() == '\'')) {
        throw host.error("expected whitespace after the public identifier");
      }
    } else if (take("SYSTEM")) {
      needSpace("after SYSTEM");
    } else {
      return new String[2];
    }
    String systemId = literal("the system identifier");
    host.reject(XmlChars.externalIdProblem(publicId, systemId, notation, host.xml11));
    return new String[] {publicId, systemId};
  }

  // Values

  /** Text in either kind of quotes, as it is. */
  private String literal(String what) throws IOException, SAXException {
    int quote = peek();
    if (quote != '"' && quote != '\'') {
      throw host.error("expected " + what + " in quotes but found " + show());
    }
    int line = host.line;
    skip(1);
    return until(Character.toString(quote), "text of " + what, line, true);
  }

  private String attributeValue(String name) throws IOException, SAXException {
    int quote = peek();
    if (quote != '"' && quote != '\'') {
      throw host.error("expected the value of '" + name + "' in quotes but found " + show());
    }
    skip(1);
    String value = normalizedValue(quote);
    skip(1);
    return value;
  }

  /** Reads up to a quote, or to the end of an entity's text, and expands what it refers to. */
  private String normalizedValue(int quote) throws IOException, SAXException {
    StringBuilder value = new StringBuilder();
    while (true) {
      int end = 0;
      while (at(end) != quote && at(end) != '<' && at(end) != '&' && at(end) != END) {
        end++;
      }
      String found = slice(0, end);
      check(found);
      value.append(withoutReturns(found).replaceAll("[\\t\\n\\r]", " "));
      skip(end);
      int c = peek();
      if (c == quote) {
        return value.toString();
      }
      if (c == END) {
        throw host.error("the attribute's value never closes");
      }
      if (c == '<') {
        throw host.error("'<' can't appear in an attribute. Write &lt;");
      }
      skip(1);
      Reference reference = referenceName();
      value.append(reference.character() != null
          ? reference.character() : entityInValue(reference.name()));
    }
  }

  private String entityInValue(String name) throws IOException, SAXException {
    Entity declared = entities.get(name);
    if (declared == null) {
      throw host.error(host.undeclaredEntitiesAllowed
          ? "the entity '" + name + "' is not declared here, so an attribute can't use it"
          : "the entity '" + name + "' is not declared");
    }
    if (declared.text() == null) {
      throw host.error(
          "the entity '" + name + "' is in another file, so an attribute can't use it");
    }
    enter(name, declared.text());
    String value = normalizedValue(END);
    leave();
    return value;
  }

  /** Reads what follows an ampersand up to the semicolon. */
  private Reference referenceName() throws IOException, SAXException {
    if (take("#")) {
      int radix = take("x") ? 16 : 10;
      int end = 0;
      int c = 0;
      for (; at(end) < 0x80 && Character.digit(at(end), radix) >= 0; end++) {
        c = Math.min(c * radix + Character.digit(at(end), radix), 0x110000);
      }
      if (end == 0) {
        throw host.error("expected a character's number but found " + show());
      }
      skip(end);
      expect(";", "after a character reference");
      if (!XmlChars.isChar(c, host.xml11)) {
        throw host.error(String.format("the character U+%04X can't appear in XML %s",
            c, host.xml11 ? "1.1" : "1.0"));
      }
      return new Reference(Character.toString(c), null);
    }
    String name = ncName("an entity name after '&'");
    expect(";", "after '&" + name + "'");
    return new Reference(XmlChars.PREDEFINED.get(name), name);
  }

  /**
   * Reads up to a delimiter, checking the characters.
   *
   * @param openedLine where what this belongs to has begun
   * @param past whether to skip the delimiter too
   */
  private String until(String end, String what, int openedLine, boolean past)
      throws IOException, SAXException {
    int length = 0;
    while (at(length) != END && !starts(length, end)) {
      length++;
    }
    String content = slice(0, length);
    check(content);
    if (at(length) == END) {
      if (entity == null) {
        skip(length);
      }
      throw host.error("the " + what + " that opened on line " + openedLine + " never closes");
    }
    skip(length + (past ? end.length() : 0));
    return withoutReturns(content);
  }

  /** A line break is one \n however the file was saved. In an entity's text it was a reference. */
  private String withoutReturns(String raw) {
    return entity == null ? raw.replace("\r\n", "\n").replace('\r', '\n') : raw;
  }

  /** Refuses a character ahead that XML can't have as it is. */
  private void check(String ahead) throws IOException, SAXException {
    for (int i = 0; i < ahead.length(); ) {
      int c = ahead.codePointAt(i);
      boolean legal = XmlChars.isChar(c, host.xml11);
      if (!legal || host.xml11 && entity == null && c != '\r'
          && XmlChars.needsReference(c, true)) {
        if (entity == null) {
          skip(i);
        }
        throw host.error(String.format("the character U+%04X ", c) + (legal
            ? "has to be a reference" : "can't appear in XML " + (host.xml11 ? "1.1" : "1.0")));
      }
      i += Character.charCount(c);
    }
  }

  // Characters

  final int at(int ahead) throws IOException {
    return entity == null ? host.offset + ahead < limit ? host.at(ahead) : END
        : position + ahead < text.length() ? text.charAt(position + ahead) : END;
  }

  final int peek() throws IOException {
    return at(0);
  }

  final int codePointAt(int ahead) throws IOException {
    int c = at(ahead);
    int low = c != END && Character.isHighSurrogate((char) c) ? at(ahead + 1) : END;
    return low != END && Character.isLowSurrogate((char) low)
        ? Character.toCodePoint((char) c, (char) low) : c;
  }

  final void skip(int length) throws IOException {
    if (entity != null) {
      position += length;
      return;
    }
    for (int i = 0; i < length; i++) {
      host.next();
    }
  }

  private String slice(int from, int to) throws IOException {
    StringBuilder slice = new StringBuilder(to - from);
    for (int i = from; i < to; i++) {
      slice.append((char) at(i));
    }
    return slice.toString();
  }

  final boolean starts(String s) throws IOException {
    return starts(0, s);
  }

  private boolean starts(int ahead, String s) throws IOException {
    for (int i = 0; i < s.length(); i++) {
      if (at(ahead + i) != s.charAt(i)) {
        return false;
      }
    }
    return true;
  }

  final boolean take(String s) throws IOException {
    if (!starts(s)) {
      return false;
    }
    skip(s.length());
    return true;
  }

  final void expect(String s, String where) throws IOException, SAXException {
    if (!take(s)) {
      throw host.error("expected '" + s + "' " + where + " but found " + show());
    }
  }

  private int spaceLength() throws IOException {
    int length = 0;
    while (XmlChars.isWhitespace(at(length))) {
      length++;
    }
    return length;
  }

  final boolean skipSpace() throws IOException {
    int length = spaceLength();
    skip(length);
    return length > 0;
  }

  final void needSpace(String where) throws IOException, SAXException {
    if (!skipSpace()) {
      throw host.error("expected whitespace " + where + " but found " + show());
    }
  }

  final String qName(String what) throws IOException, SAXException {
    String name = ncName(what);
    return take(":") ? name + ':' + ncName("a name after '" + name + ":'") : name;
  }

  final String ncName(String what) throws IOException, SAXException {
    int end = ncNameLength(0);
    if (end == 0) {
      throw host.error("expected " + what + " but found " + show());
    }
    String name = slice(0, end);
    skip(end);
    return name;
  }

  /** Where the name so many characters ahead ends, or the same place if there is none. */
  final int ncNameLength(int from) throws IOException {
    int end = from;
    int c = codePointAt(end);
    if (!XmlChars.isNameStart(c)) {
      return from;
    }
    while (XmlChars.isNamePart(c)) {
      end += Character.charCount(c);
      c = codePointAt(end);
    }
    return end;
  }

  final String show() throws IOException {
    int c = codePointAt(0);
    return c != END ? "'" + Character.toString(c) + "'"
        : entity == null ? host.at(0) == END ? "the end of the document" : "its end" : "the end of the entity '" + entity + "'";
  }
}
