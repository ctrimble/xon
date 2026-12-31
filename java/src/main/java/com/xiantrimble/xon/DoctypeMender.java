package com.xiantrimble.xon;

import java.io.IOException;
import java.io.StringReader;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/**
 * Reads a broken DOCTYPE for {@link BestEffortParser}, as RECOVERY.md describes, and one that is
 * written as before version 0.5. A declaration with a mistake in it is dropped as a whole.
 */
final class DoctypeMender extends DoctypeReader {

  private final BestEffortParser reader;
  /** Entities whose only declaration was dropped, so that using them is no news. */
  final Set<String> droppedEntities = new HashSet<>();
  private String declared;
  /** Whether all of this is written as before version 0.5, which has been said. */
  private boolean old;
  private int startLine;
  private int startColumn;

  DoctypeMender(BestEffortParser reader) {
    super(reader);
    this.reader = reader;
  }

  @Override
  void doctype() throws IOException, SAXException {
    int line = reader.line;
    int column = reader.column;
    skip(9);
    String name = null;
    String[] ids = new String[2];
    boolean mistaken = false;
    limit = reader.offset + headerLength(true);
    try {
      needSpace("after <!DOCTYPE");
      name = qName("the DOCTYPE's root element name");
      int next = reader.skipSpace(0);
      if (next > 0 && (reader.starts(next, "PUBLIC") || reader.starts(next, "SYSTEM"))) {
        skip(next);
        ids = externalId(false);
        next = reader.skipSpace(0);
      }
      if (reader.at(next) != '[' && reader.at(next) != '>' && !isDeclaration(next)) {
        throw reader.error("expected '>' at the end of the DOCTYPE");
      }
      limit = Long.MAX_VALUE;
      skip(next);
    } catch (BestEffortParser.Mistake e) {
      limit = Long.MAX_VALUE;
      reader.repair(line, column, e.getMessage()
          + (name == null ? ". This DOCTYPE is dropped" : ". The rest of the line is dropped"));
      if (name == null) {
        int end = reader.doctypeEnd(0);
        skip(end < 0 ? reader.lineLength() : end);
        return;
      }
      skip(headerLength(false));
      mistaken = true;
    }
    reader.undeclaredEntitiesAllowed = ids[1] != null && !reader.standalone;
    boolean subset = take("[");
    if (!subset && isDeclaration(reader.skipSpace(0))) {
      skip(reader.skipSpace(0));
      reader.repair("the '[' in front of the declarations is missing. Added");
      subset = true;
    }
    reader.locate();
    reader.lexical.startDTD(name, ids[0], ids[1]);
    boolean ends = !subset || declarations();
    int space = reader.skipSpace(0);
    if (ends && at(subset ? space : 0) == '>') {
      skip(subset ? space + 1 : 1);
    } else if (ends && (subset || !mistaken)) {
      reader.repair("the '>' at the end of the DOCTYPE is missing. Added");
    }
    reader.locate();
    reader.lexical.endDTD();
  }

  /**
   * The length of what is in front of the declarations or the end, or is left of that on the line.
   *
   * @param wrapped whether it can go on in the next line, as it can until a quote is missing
   */
  private int headerLength(boolean wrapped) throws IOException {
    int i = 0;
    while (at(i) != '[' && at(i) != '>' && at(i) != END
        && (wrapped ? at(i) != '<' || i == 0 : at(i) != '\n' && at(i) != '\r')) {
      int next = stringEnd(i);
      wrapped &= next > i + 1 || at(i) != '"' && at(i) != '\'';
      i = next;
    }
    return i;
  }

  private boolean isDeclaration(int ahead) throws IOException {
    for (String keyword : OLD_DECLARATIONS.values()) {
      if (reader.starts(ahead, "<!" + keyword)) {
        return true;
      }
    }
    return false;
  }

  /** Whether the {@code >} here ends the DOCTYPE, because no declaration comes after it. */
  private boolean endsHere() throws IOException {
    int next = reader.skipSpace(1);
    return !old && at(next) != ']' && at(next) != '%' && !reader.starts(next, "<!--")
        && !isDeclaration(next);
  }

  /**
   * The place after the string that opens so many characters ahead. It is one character on if there
   * is none, or if its quote rather seems to be a slip: what closes it is on another line, and right
   * in front of more text.
   */
  private int stringEnd(int open) throws IOException {
    if (at(open) != '"' && at(open) != '\'') {
      return open + 1;
    }
    boolean sameLine = true;
    for (int i = open + 1; at(i) != END; i++) {
      if (at(i) == at(open)) {
        int after = at(i + 1);
        return sameLine || XmlChars.isWhitespace(after) || after == '>' || after == END
            ? i + 1 : open + 1;
      }
      sameLine &= at(i) != '\n' && at(i) != '\r';
    }
    return open + 1;
  }

  /** Reads what is left of a DOCTYPE from before version 0.5, whose name comes next. */
  void oldDoctype() throws IOException, SAXException {
    reader.inside();
    String name = reader.qName("the DOCTYPE's root element name");
    Map<String, String> ids = reader.options("a doctype", Set.of("public", "system"));
    String problem =
        XmlChars.externalIdProblem(ids.get("public"), ids.get("system"), false, reader.xml11);
    if (problem != null) {
      reader.repair(problem + ". Its identifiers are dropped");
      ids.clear();
    }
    reader.undeclaredEntitiesAllowed = ids.containsKey("system") && !reader.standalone;
    if (reader.nextElement == null && peek() == '{') {
      reader.repair("XON has no curly braces. Read as a '['");
    }
    boolean subset = reader.nextElement == null && (peek() == '[' || peek() == '{');
    if (subset) {
      skip(1);
      reader.spaceSkipped = false;
      reader.locate();
    } else {
      reader.locate(reader.headerEndLine, reader.headerEndColumn);
    }
    reader.placeComments();
    reader.lexical.startDTD(name, ids.get("public"), ids.get("system"));
    if (subset) {
      old = true;
      declarations();
      old = false;
    }
    reader.lexical.endDTD();
  }

  /** Reads the declarations and the bracket after them. False if that is missing. */
  private boolean declarations() throws IOException, SAXException {
    inSubset = true;
    boolean closed = false;
    boolean ended = false;
    while (!ended) {
      String space = reader.spaceSkipped ? reader.space : reader.whitespace();
      Name next = reader.nextElement == null ? null : new Name(
          reader.nextElement.line(), reader.nextElement.column());
      if (next != null || XmlChars.isNameStart(codePointAt(0))) {
        reader.repair(next == null ? reader.line : next.line(),
            next == null ? reader.column : next.column(),
            "the end of the DOCTYPE is missing in front of this element. Added");
        reader.leave(space);
        break;
      }
      reader.spaceSkipped = false;
      reader.locate();
      reader.sendGap(space);
      int c = peek();
      if (c == '}') {
        reader.repair("XON has no curly braces. Read as a ']'");
      }
      if (c == ']' || c == '}') {
        skip(1);
        reader.locate();
        closed = true;
        ended = true;
      } else if (c == '>' && endsHere()) {
        reader.repair("the ']' at the end of the declarations is missing. Added");
        closed = true;
        ended = true;
      } else if (c == END) {
        reader.repair("the document ends inside the DOCTYPE. Its end is added");
        reader.locate();
        ended = true;
      } else {
        startLine = reader.line;
        startColumn = reader.column;
        declaration(c);
      }
    }
    inSubset = false;
    return closed;
  }

  private record Name(int line, int column) {}

  /** Whether this is a DOCTYPE from before version 0.5, whose repairs are all one. */
  boolean isOld() {
    return old;
  }

  private void repair(String message) throws SAXException {
    reader.repair(startLine, startColumn, message);
  }

  private void declaration(int c) throws IOException, SAXException {
    if (reader.atComment() || c == '#') {
      if (!old && c != '#') {
        repair("a comment in a DOCTYPE is written <!-- text -->, as in XML, not /* text */");
      }
      reader.comment();
    } else if (starts("<!--")) {
      reader.xmlComment();
    } else if (reader.atInstruction()) {
      reader.instruction();
    } else if (c == '?') {
      reader.oldInstructionNode();
    } else if (c == '%' && ncNameLength(1) > 1 || c == '&') {
      reference(c);
    } else if (c == '!') {
      oldDeclaration();
    } else if (starts("<!")) {
      long stop = reader.offset + declarationLength();
      limit = stop;
      declared = null;
      try {
        markup();
      } catch (BestEffortParser.Mistake e) {
        drop(e);
      }
      limit = Long.MAX_VALUE;
      skip((int) (stop - reader.offset));
    } else if (c == '"') {
      repair("text among the declarations. Dropped");
      reader.dropString();
    } else if (c == '[' || c == '{') {
      repair("a stray '" + (char) c + "' among the declarations. Dropped");
      skip(1);
    } else {
      reader.dropStray();
    }
  }

  private void drop(BestEffortParser.Mistake mistake) throws SAXException {
    leaveAll();
    if (declared != null) {
      droppedEntities.add(declared);
    }
    repair(mistake.getMessage() + ". This declaration is dropped");
  }

  private void leaveAll() throws SAXException {
    while (isInEntity()) {
      leave();
    }
  }

  /** Where the declaration ends that opens here, or where it seems to be meant to end. */
  private int declarationLength() throws IOException {
    int i = 2;
    if (at(i) == '[') {
      while (at(i) != END && !(at(i) == ']' && at(i + 1) == ']' && at(i + 2) == '>')) {
        i++;
      }
      return at(i) == END ? reader.lineLength() : i + 3;
    }
    while (at(i) != '>' && at(i) != '<' && at(i) != END
        && !(at(i) == ']' && at(reader.skipSpace(i + 1)) == '>')) {
      i = stringEnd(i);
    }
    if (at(i) == '>') {
      return i + 1;
    }
    if (at(i) == END) {
      i = reader.lineLength();
    }
    while (XmlChars.isWhitespace(at(i - 1))) {
      i--;
    }
    return i;
  }

  @Override
  void endDeclaration(String what) throws IOException, SAXException {
    skipSpace();
    if (!isInEntity() && peek() == END) {
      repair("the '>' at the end of the declaration of " + what + " is missing. Added");
      reader.locate();
      return;
    }
    super.endDeclaration(what);
  }

  @Override
  void declaring(String name) {
    declared = name;
  }

  private void reference(int c) throws IOException, SAXException {
    skip(1);
    boolean oldParameter = c == '&' && take("%");
    if (ncNameLength(0) == 0) {
      repair("'&' needs a name right after it. Dropped");
      return;
    }
    String name = '%' + ncName("an entity name");
    boolean closed = take(";");
    if (c == '&' && !oldParameter) {
      repair("a reference among the declarations is to a parameter entity, like %name;. Dropped");
      return;
    }
    if (!old && (oldParameter || !closed)) {
      repair("a reference to a parameter entity is written " + name + "; in XON, as in XML");
    }
    String mistake = mistakeIn(name);
    if (mistake != null) {
      repair(mistake + ". This is in the text of '" + name + "', so the reference is dropped");
      return;
    }
    refer(name);
    readEntity();
  }

  /** The first mistake in what the reference stands for, or null. */
  private String mistakeIn(String name) throws IOException, SAXException {
    XonParser other = new XonParser(new StringReader(""), new InputSource(), null,
        new XonParser.Output(null, null, null, null, null, true, false, false));
    other.xml11 = reader.xml11;
    other.standalone = reader.standalone;
    other.undeclaredEntitiesAllowed = reader.undeclaredEntitiesAllowed;
    other.doctype.entities.putAll(entities);
    try {
      other.doctype.refer(name);
      other.doctype.readEntity();
      return null;
    } catch (SAXParseException e) {
      return e.getMessage();
    }
  }

  // Declarations as before version 0.5, which look like elements

  private void oldDeclaration() throws IOException, SAXException {
    String keyword = nameAhead();
    if (!old) {
      repair(OLD_DECLARATIONS.containsKey(keyword) ? oldDeclaration(keyword)
          : "'!" + keyword + "' means nothing here. Dropped");
    }
    declared = null;
    try {
      skip(1);
      reader.ncName("a declaration");
      reader.inside();
      readOld(keyword);
    } catch (BestEffortParser.Mistake e) {
      if (old || OLD_DECLARATIONS.containsKey(keyword)) {
        drop(e);
      }
      reader.skipDeclaration(startLine);
    }
  }

  private String nameAhead() throws IOException {
    StringBuilder name = new StringBuilder();
    for (int i = 1; i < ncNameLength(1); i++) {
      name.append((char) at(i));
    }
    return name.toString();
  }

  private void readOld(String keyword) throws IOException, SAXException {
    switch (keyword) {
      case "element" -> {
        String name = reader.qName("an element name");
        reader.inside();
        String written = reader.value();
        String model = DtdSyntax.compact(written);
        reader.reject(DtdSyntax.contentModelProblem(model));
        reader.reject(DtdSyntax.spacingProblem(written));
        reader.declarations.elementDecl(name, model);
      }
      case "attribute" -> {
        String element = reader.qName("an element name");
        reader.inside();
        String name = reader.qName("an attribute name");
        Map<String, String> o =
            reader.options("an attribute declaration", Set.of("type", "use", "default"));
        String written = o.getOrDefault("type", "CDATA");
        String type = DtdSyntax.compact(written);
        reader.reject(DtdSyntax.attributeProblem(type, o.get("use"), o.get("default")));
        reader.reject(DtdSyntax.spacingProblem(written));
        String value = o.get("default") == null
            ? null : DtdSyntax.normalize(type, o.get("default"));
        declareAttribute(element, name, type, o.get("use"), value);
      }
      case "entity" -> readOldEntity();
      case "notation" -> {
        String name = reader.ncName("a notation name");
        Map<String, String> ids = reader.options("a notation", Set.of("public", "system"));
        reader.reject(
            XmlChars.externalIdProblem(ids.get("public"), ids.get("system"), true, reader.xml11));
        reader.dtd.notationDecl(name, ids.get("public"), ids.get("system"));
      }
      default -> throw reader.error("a declaration is <!ELEMENT, <!ATTLIST, <!ENTITY or <!NOTATION,"
          + " not '!" + keyword + "'");
    }
  }

  private void readOldEntity() throws IOException, SAXException {
    String name = (take("%") ? "%" : "") + reader.ncName("an entity name");
    declared = name;
    reader.inside();
    if (peek() == '"') {
      String value = reader.value();
      entities.putIfAbsent(name, new Entity(value, false));
      reader.declarations.internalEntityDecl(name, value);
      return;
    }
    Map<String, String> o =
        reader.options("an entity", Set.of("public", "system", "notation"));
    if (!o.containsKey("system")) {
      throw reader.error("the entity '" + name + "' needs its text or a system identifier");
    }
    reader.reject(
        XmlChars.externalIdProblem(o.get("public"), o.get("system"), false, reader.xml11));
    String notation = o.get("notation");
    if (notation != null && (name.startsWith("%") || !XmlChars.isNcName(notation))) {
      throw reader.error("'" + notation + "' can't be the notation of '" + name + "'");
    }
    entities.putIfAbsent(name, new Entity(null, notation != null));
    if (notation == null) {
      reader.declarations.externalEntityDecl(name, o.get("public"), o.get("system"));
    } else {
      reader.dtd.unparsedEntityDecl(name, o.get("public"), o.get("system"), notation);
    }
  }
}
