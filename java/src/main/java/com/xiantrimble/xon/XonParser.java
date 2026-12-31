package com.xiantrimble.xon;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.CharacterCodingException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.XMLConstants;
import org.xml.sax.ContentHandler;
import org.xml.sax.DTDHandler;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.ext.Attributes2Impl;
import org.xml.sax.ext.DeclHandler;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.ext.LexicalHandler;
import org.xml.sax.ext.Locator2Impl;

/**
 * One strict pass over one document: the first mistake is the end. Nesting lives on a stack of its
 * own, so depth is no limit. {@link BestEffortParser} is the forgiving one.
 */
class XonParser {

  private static final DefaultHandler2 NOTHING = new DefaultHandler2();

  /** Where the events go, any of which can be null, and the features that shape them. */
  record Output(ContentHandler content, LexicalHandler lexical, DeclHandler declarations,
      DTDHandler dtd, ErrorHandler errors, boolean namespaces, boolean namespacePrefixes,
      boolean layout) {}

  record Open(
      String uri, String localName, String qName, List<String> prefixes, int line,
      String indent, boolean startsLine) {}

  record Attribute(String name, String value, boolean specified) {}

  /**
   * A name and where it stands: its line and column, how that line begins, and where the name ends.
   *
   * @param startsLine whether only whitespace is in front of it on its line
   */
  record Name(String qName, int line, int column, String indent, boolean startsLine,
      int endLine, int endColumn) {}

  record Declared(String type, String defaultValue) {}

  static final int END = -1;

  static final String OLD_PARAMETER =
      "a reference to a parameter entity is written %name in XON, not &%name";

  static final Set<String> PROPERTIES = Set.of("version", "encoding", "standalone");
  static final String MISPLACED_XML = "<?xml goes before everything else, and only once";
  static final String OLD_XML =
      "the XML declaration is written <?xml version=\"1.0\"?> in XON, not ";
  static final String OLD_INSTRUCTION =
      "an instruction is written <?target data?> in XON, not ?target \"data\"";

  final Reader in;
  char[] buffer = new char[8192];
  int position;
  int limit;
  /** How many characters have been read before this one. */
  long offset;
  int line = 1;
  int column = 1;
  final StringBuilder lineIndent = new StringBuilder();
  boolean lineBlank = true;

  /** The whitespace in front of the next node, once that has been read. */
  String space = "";
  boolean spaceSkipped;

  /**
   * The name of the next element, and the whitespace after it. Attributes end at a name with no
   * {@code =} behind it, so by then that much of the next element has been read.
   */
  Name nextElement;
  String afterNextElement;
  int headerEndLine;
  int headerEndColumn;
  /** Whether there is a comment ahead that never closes, so that no later one does either. */
  private boolean unclosedComment;

  final StyleGuess evidence;
  final List<String> attributeSpaces = new ArrayList<>();

  final Locator2Impl locator = new Locator2Impl();
  final Output out;
  final ContentHandler content;
  final LexicalHandler lexical;
  final DeclHandler declarations;
  final DTDHandler dtd;
  final Deque<Open> open = new ArrayDeque<>();
  final NamespaceScopes scopes = new NamespaceScopes();
  boolean first = true;
  boolean xml11;
  boolean standalone;
  boolean seenRoot;
  boolean seenDoctype;
  boolean inDoctype;
  private String doctypeIndent;
  boolean undeclaredEntitiesAllowed;
  final Set<String> internalEntities = new HashSet<>();
  final Set<String> externalEntities = new HashSet<>();
  final Map<String, Map<String, Declared>> attributeTypes = new HashMap<>();

  XonParser(Reader in, InputSource source, StyleGuess evidence, Output out) {
    this.in = in;
    this.evidence = evidence;
    this.out = out;
    content = out.content() != null ? out.content() : NOTHING;
    lexical = out.lexical() != null ? out.lexical() : NOTHING;
    declarations = out.declarations() != null ? out.declarations() : NOTHING;
    dtd = out.dtd() != null ? out.dtd() : NOTHING;
    locator.setPublicId(source.getPublicId());
    locator.setSystemId(source.getSystemId());
  }

  void document() throws IOException, SAXException {
    try {
      locate();
      content.setDocumentLocator(locator);
      content.startDocument();
      if (peek() == 0xFEFF) {
        next();
        column = 1;
        lineBlank = true;
      }
      while (item()) {
        first = false;
        locate();
      }
      content.endDocument();
    } catch (CharacterCodingException e) {
      throw badBytes();
    }
  }

  SAXParseException badBytes() throws SAXException {
    return error("the bytes here are not valid in the document's encoding");
  }

  /** Skips and reports the whitespace between two nodes. */
  void gap() throws IOException, SAXException {
    if (!spaceSkipped) {
      space = whitespace();
    }
    spaceSkipped = false;
    locate();
    sendGap(space);
  }

  void sendGap(String space) throws SAXException {
    if (out.layout()) {
      content.ignorableWhitespace(space.toCharArray(), 0, space.length());
    }
  }

  void sendText(String text) throws SAXException {
    content.characters(text.toCharArray(), 0, text.length());
  }

  void sendComment(String text) throws SAXException {
    lexical.comment(text.toCharArray(), 0, text.length());
  }

  void sendInstruction(String target, String data) throws SAXException {
    content.processingInstruction(target, data);
  }

  void sendEntity(String name) throws SAXException {
    content.skippedEntity(name);
  }

  /** Reads one item of the current child list, or of the document. False at its end. */
  boolean item() throws IOException, SAXException {
    gap();
    int c = peek();
    if (nextElement != null || c == '!' || c == '&' || atComment() || atInstruction()
        || XmlChars.isNameStart(peekCodePoint())) {
      if (evidence != null && !open.isEmpty()) {
        evidence.child(open.element().indent(), space, open.element().startsLine());
      }
      node(c);
      return true;
    }
    if (c == '{' || c == '}') {
      throw error("XON has no curly braces. An element is its name, its"
          + " attributes, and then its children in [ ]");
    }
    if (c == '#') {
      throw error("a comment is written /* text */ in XON, not with a '#'");
    }
    if (c == '?') {
      throw oldInstruction();
    }
    if (c == '=') {
      throw error("expected a node but found '='. Attributes go right after their element's"
          + " name");
    }
    if (open.isEmpty()) {
      if (c == END) {
        if (!seenRoot) {
          throw error("the document has no element");
        }
        return false;
      }
      throw error(c == '"'
          ? "text is only allowed inside an element, in its [ ]"
          : "expected an element but found " + show(c));
    }
    switch (c) {
      case '"' -> {
        String text = string();
        if (!text.isEmpty()) {
          if (evidence != null) {
            evidence.child(open.element().indent(), space, false);
          }
          locate();
          sendText(text);
        }
      }
      case ']' -> {
        next();
        locate();
        endElement();
      }
      case '[' -> throw error("a '[' goes right after an element's name or attributes");
      case ',' -> throw error("children are separated by whitespace, not commas");
      case END -> throw error("the document ends inside '" + open.element().qName()
          + "', which opened on line " + open.element().line());
      default -> throw error("expected a child, text in quotes or ']' in '"
          + open.element().qName() + "' but found " + show(c));
    }
    return true;
  }

  void node(int c) throws IOException, SAXException {
    if (nextElement != null) {
      element();
      return;
    }
    switch (c) {
      case '/' -> comment();
      case '<' -> instruction();
      case '!' -> prolog();
      case '&' -> entity();
      default -> element();
    }
  }

  /** Whether a comment opens here. No name or other node has a slash. */
  boolean atComment() throws IOException {
    return isComment(0);
  }

  boolean isComment(int ahead) throws IOException {
    return at(ahead) == '/' && (at(ahead + 1) == '*' || at(ahead + 1) == '/');
  }

  void comment() throws IOException, SAXException {
    String text = commentText();
    reject(XmlChars.commentProblem(text, xml11));
    locate();
    sendComment(text);
  }

  private String commentText() throws IOException, SAXException {
    int startLine = line;
    next();
    boolean toLineEnd = next() == '/';
    StringBuilder text = new StringBuilder();
    while (toLineEnd ? peek() != END && peek() != '\n' && peek() != '\r'
        : peek() != '*' || at(1) != '/') {
      if (peek() == END) {
        throw error("the comment that opened on line " + startLine + " never closes");
      }
      character(text, !toLineEnd);
    }
    if (toLineEnd) {
      return lineComment(text.toString());
    }
    next();
    next();
    return text.toString();
  }

  /** What stands after {@code //} means the same as between the marks with a space on each side. */
  static String lineComment(String text) {
    int start = 0;
    int end = text.length();
    while (start < end && XmlChars.isWhitespace(text.charAt(start))) {
      start++;
    }
    while (end > start && XmlChars.isWhitespace(text.charAt(end - 1))) {
      end--;
    }
    return start == end ? "" : ' ' + text.substring(start, end) + ' ';
  }

  /**
   * Reads one character of a comment or an instruction, or a whole escape of a comment: a star,
   * backslashes and a slash.
   */
  private void character(StringBuilder text, boolean escapes) throws IOException, SAXException {
    int c = next();
    if (c == '\r') {
      if (peek() == '\n') {
        next();
      }
      text.append('\n');
      return;
    }
    append(text, (char) c);
    if (Character.isHighSurrogate((char) c)) {
      int low = next();
      if (low == END || !Character.isLowSurrogate((char) low)) {
        throw error("half of a surrogate pair");
      }
      text.append((char) low);
    }
    if (c == '*' && escapes) {
      text.append("\\".repeat(Math.max(0, commentEscape() - 1)));
    }
  }

  /**
   * After a star, skips the backslashes that belong to an escape, and says how many. Zero
   * if they are only text.
   */
  int commentEscape() throws IOException {
    int backslashes = 0;
    while (at(backslashes) == '\\') {
      backslashes++;
    }
    if (at(backslashes) != '/') {
      return 0;
    }
    for (int i = 0; i < backslashes; i++) {
      next();
    }
    return backslashes;
  }

  /** Where the comment that opens here ends, or -1 if it never closes. */
  int commentEnd(int open) throws IOException {
    int i = open + 2;
    if (at(open + 1) == '/') {
      while (at(i) != END && at(i) != '\n' && at(i) != '\r') {
        i++;
      }
      return i;
    }
    if (unclosedComment) {
      return -1;
    }
    while (at(i) != '*' || at(i + 1) != '/') {
      if (at(i) == END) {
        unclosedComment = true;
        return -1;
      }
      i++;
    }
    return i + 2;
  }

  /** The first place ahead that is neither whitespace nor in a comment. */
  int skipComments(int ahead) throws IOException {
    int i = skipSpace(ahead);
    while (isComment(i)) {
      int end = commentEnd(i);
      if (end < 0) {
        return i;
      }
      i = skipSpace(end);
    }
    return i;
  }

  /** Whether only comments keep the start of an element, or a declaration, from going on here. */
  boolean isInsideStart() throws IOException {
    if (!atComment()) {
      return false;
    }
    int i = skipComments(0);
    return at(i) == '[' || at(i) == '{' || isAttribute(i);
  }

  /** Whether an attribute is so many characters ahead, after any whitespace. */
  boolean isAttribute(int ahead) throws IOException {
    int i = skipSpace(ahead);
    int end = nameEnd(i);
    return end > i && at(skipComments(end)) == '=';
  }

  /** The whitespace inside the start of an element or in a declaration, where no comment can be. */
  String inside() throws IOException, SAXException {
    String space = whitespace();
    if (atComment()) {
      throw error("a comment can't go inside an element's start or a declaration, because XML has no"
          + " place for it there. Move it in front");
    }
    return space;
  }

  /** Whether an instruction opens here. Nothing else has this character. */
  boolean atInstruction() throws IOException {
    return isInstruction(0);
  }

  boolean isInstruction(int ahead) throws IOException {
    return at(ahead) == '<' && at(ahead + 1) == '?';
  }

  boolean isInstructionEnd(int ahead) throws IOException {
    return at(ahead) == '?' && at(ahead + 1) == '>';
  }

  void instruction() throws IOException, SAXException {
    int startLine = line;
    next();
    next();
    String target = ncName("a processing instruction target");
    if (target.equals("xml")) {
      documentProperties();
      return;
    }
    if (whitespace().isEmpty() && !isInstructionEnd(0)) {
      throw error("expected whitespace or '?>' after '" + target + "' but found " + show(peek()));
    }
    StringBuilder data = new StringBuilder();
    while (!isInstructionEnd(0)) {
      if (peek() == END) {
        throw error("the instruction that opened on line " + startLine + " never closes");
      }
      character(data, false);
    }
    next();
    next();
    reject(XmlChars.instructionProblem(target, data.toString(), xml11));
    locate();
    sendInstruction(target, data.toString());
  }

  /** The mistake of writing an instruction as before version 0.5, with only a question mark. */
  private SAXParseException oldInstruction() throws IOException, SAXException {
    return error(isXml(1) ? OLD_XML + "?xml" : OLD_INSTRUCTION);
  }

  /** Whether the name so many characters ahead is {@code xml}. */
  boolean isXml(int ahead) throws IOException {
    return ncNameEnd(ahead) == ahead + 3
        && at(ahead) == 'x' && at(ahead + 1) == 'm' && at(ahead + 2) == 'l';
  }

  void entity() throws IOException, SAXException {
    boolean parameter = peek() == '%';
    next();
    if (inDoctype && !parameter && peek() == '%') {
      throw error(OLD_PARAMETER);
    }
    String name = (parameter ? "%" : "") + ncName("an entity name");
    locate();
    if (inDoctype) {
      if (!parameter) {
        throw error("a reference among the declarations is to a parameter entity, like %name");
      }
      undeclaredEntitiesAllowed = !standalone;
    } else if (open.isEmpty()) {
      throw error("an entity reference is only allowed inside an element");
    } else if (internalEntities.contains(name)) {
      throw error("the entity '" + name + "' has text of its own, and this format never expands"
          + " entities. Write the text instead");
    } else if (!externalEntities.contains(name) && !undeclaredEntitiesAllowed) {
      throw error("the entity '" + name + "' is not declared");
    }
    sendEntity(name);
  }

  void prolog() throws IOException, SAXException {
    doctypeIndent = lineIndent.toString();
    next();
    String keyword = ncName("'doctype'");
    if (!keyword.equals("doctype")) {
      throw error(keyword.equals("document")
          ? OLD_XML + "!document" : "expected '!doctype' but found '!" + keyword + "'");
    }
    if (seenDoctype || seenRoot) {
      throw error(seenRoot ? "the doctype goes before the root element" : "a second doctype");
    }
    seenDoctype = true;
    inside();
    String name = qName("the doctype's root element name");
    Map<String, String> ids = options("a doctype", Set.of("public", "system"));
    reject(XmlChars.externalIdProblem(ids.get("public"), ids.get("system"), false, xml11));
    undeclaredEntitiesAllowed = ids.containsKey("system") && !standalone;
    boolean block = opensBlock();
    lexical.startDTD(name, ids.get("public"), ids.get("system"));
    if (block) {
      inDoctype = true;
      declarations();
      inDoctype = false;
    }
    lexical.endDTD();
  }

  /** Reads what follows {@code <?xml}, which is attributes as in an element. */
  private void documentProperties() throws IOException, SAXException {
    if (!first || inDoctype) {
      throw error(MISPLACED_XML);
    }
    Map<String, String> o = options("<?xml", PROPERTIES);
    reject(XmlChars.documentProblem(o.get("version"), o.get("encoding"), o.get("standalone")));
    xml11 = "1.1".equals(o.get("version"));
    standalone = "yes".equals(o.get("standalone"));
    locator.setXMLVersion(xml11 ? "1.1" : "1.0");
    if (nextElement != null || !isInstructionEnd(0)) {
      throw error("expected '?>' after the attributes of <?xml but found "
          + (nextElement == null ? show(peek()) : "'" + nextElement.qName() + "'"));
    }
    next();
    next();
    spaceSkipped = false;
    locate();
    if (!o.isEmpty()) {
      content.declaration(o.get("version"), o.get("encoding"), o.get("standalone"));
    }
  }

  void declarations() throws IOException, SAXException {
    while (true) {
      gap();
      if (evidence != null && peek() != ']') {
        evidence.child(doctypeIndent, space, false);
      }
      if (nextElement != null) {
        throw error("a doctype holds declarations, comments, processing instructions and"
            + " parameter entity references, not '" + nextElement.qName() + "'");
      }
      switch (peek()) {
        case '/' -> {
          if (!atComment()) {
            throw error("expected a declaration or ']' in the doctype but found '/'");
          }
          comment();
        }
        case '#' -> throw error("a comment is written /* text */ in XON, not with a '#'");
        case '?' -> throw oldInstruction();
        case '<' -> {
          if (!atInstruction()) {
            throw error("expected a declaration or ']' in the doctype but found '<'");
          }
          instruction();
        }
        case '%', '&' -> entity();
        case '!' -> declaration();
        case ']' -> {
          next();
          locate();
          return;
        }
        default -> throw error("expected a declaration or ']' in the doctype but found "
            + show(peek()));
      }
    }
  }

  void declaration() throws IOException, SAXException {
    next();
    String keyword = ncName("a declaration");
    inside();
    switch (keyword) {
      case "element" -> {
        String name = qName("an element name");
        inside();
        String written = value();
        String model = DtdSyntax.compact(written);
        reject(DtdSyntax.contentModelProblem(model));
        reject(DtdSyntax.spacingProblem(written));
        declarations.elementDecl(name, model);
      }
      case "attribute" -> {
        String element = qName("an element name");
        inside();
        String name = qName("an attribute name");
        Map<String, String> o =
            options("an attribute declaration", Set.of("type", "use", "default"));
        String written = o.getOrDefault("type", "CDATA");
        String type = DtdSyntax.compact(written);
        reject(DtdSyntax.attributeProblem(type, o.get("use"), o.get("default")));
        reject(DtdSyntax.spacingProblem(written));
        String value = o.get("default") == null
            ? null : DtdSyntax.normalize(type, o.get("default"));
        attributeTypes.computeIfAbsent(element, e -> new LinkedHashMap<>()).putIfAbsent(
            name, new Declared(DtdSyntax.reportedType(type), value));
        declarations.attributeDecl(element, name, type, o.get("use"), value);
      }
      case "entity" -> entityDeclaration();
      case "notation" -> {
        String name = ncName("a notation name");
        Map<String, String> ids = options("a notation", Set.of("public", "system"));
        reject(XmlChars.externalIdProblem(ids.get("public"), ids.get("system"), true, xml11));
        dtd.notationDecl(name, ids.get("public"), ids.get("system"));
      }
      default -> throw error("a declaration is !element, !attribute, !entity or !notation,"
          + " not '!" + keyword + "'");
    }
  }

  void entityDeclaration() throws IOException, SAXException {
    String name = entityName();
    inside();
    if (peek() == '"') {
      String value = value();
      if (!externalEntities.contains(name)) {
        internalEntities.add(name);
      }
      declarations.internalEntityDecl(name, value);
      return;
    }
    Map<String, String> o = options("an entity", Set.of("public", "system", "notation"));
    if (!o.containsKey("system")) {
      throw error("the entity '" + name + "' needs its text or a system identifier");
    }
    reject(XmlChars.externalIdProblem(o.get("public"), o.get("system"), false, xml11));
    String notation = o.get("notation");
    if (notation == null) {
      if (!internalEntities.contains(name)) {
        externalEntities.add(name);
      }
      declarations.externalEntityDecl(name, o.get("public"), o.get("system"));
    } else if (name.startsWith("%") || !XmlChars.isNcName(notation)) {
      throw error("'" + notation + "' can't be the notation of '" + name + "'");
    } else {
      dtd.unparsedEntityDecl(name, o.get("public"), o.get("system"), notation);
    }
  }

  /** A parameter entity's name starts with %, as SAX spells it. */
  String entityName() throws IOException, SAXException {
    if (peek() != '%') {
      return ncName("an entity name");
    }
    next();
    return '%' + ncName("an entity name");
  }

  Map<String, String> options(String what, Set<String> allowed)
      throws IOException, SAXException {
    Map<String, String> options = new HashMap<>();
    for (Attribute a : attributes(whitespace(), line, column)) {
      if (!allowed.contains(a.name())) {
        throw error(what + " has no '" + a.name() + "'");
      }
      options.put(a.name(), a.value());
    }
    return options;
  }

  void element() throws IOException, SAXException {
    if (open.isEmpty() && seenRoot) {
      throw error("a document has only one root element");
    }
    seenRoot = true;
    Name name = nextElement;
    nextElement = null;
    List<Attribute> attributes;
    if (name == null) {
      name = name("an element name");
      attributes = attributes(whitespace(), name.endLine(), name.endColumn());
    } else {
      attributes = attributes(afterNextElement, name.endLine(), name.endColumn());
    }
    String qName = name.qName();
    if (evidence != null) {
      evidence.tag(qName, attributes.stream()
          .map(a -> new SaxSerializer.Attribute(a.name(), a.value())).toList(),
          attributeSpaces, name.indent());
    }
    boolean block = opensBlock();
    startElement(qName, withDefaults(qName, attributes), name.line(), name.indent(),
        name.startsLine());
    if (!block) {
      endElement();
    }
  }

  /**
   * Steps into the block after a header, if there is one, and otherwise leaves the whitespace that
   * has been read for the node that follows.
   */
  boolean opensBlock() throws IOException {
    if (nextElement != null || peek() != '[') {
      locate(headerEndLine, headerEndColumn);
      return false;
    }
    next();
    spaceSkipped = false;
    locate();
    return true;
  }

  /** Adds the attributes that the doctype declares a default for and the element leaves out. */
  List<Attribute> withDefaults(String element, List<Attribute> attributes) {
    Map<String, Declared> declared = attributeTypes.get(element);
    if (declared != null) {
      declared.forEach((name, d) -> {
        if (d.defaultValue() != null
            && attributes.stream().noneMatch(a -> a.name().equals(name))) {
          attributes.add(new Attribute(name, d.defaultValue(), false));
        }
      });
    }
    return attributes;
  }

  /**
   * Reads name="value" pairs, and on until something can't be another. That may be the name of the
   * next element.
   *
   * @param before the whitespace after the name in front, which ended at this line and column
   */
  List<Attribute> attributes(String before, int endLine, int endColumn)
      throws IOException, SAXException {
    List<Attribute> attributes = new ArrayList<>();
    Set<String> names = new HashSet<>();
    attributeSpaces.clear();
    space = before;
    headerEndLine = endLine;
    headerEndColumn = endColumn;
    while (true) {
      if (isInsideStart()) {
        space += inside();
      }
      if (!XmlChars.isNameStart(peekCodePoint())) {
        break;
      }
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
      inside();
      if (!names.add(name.qName())) {
        throw error("the attribute '" + name.qName() + "' appears twice");
      }
      attributeSpaces.add(space);
      attributes.add(new Attribute(name.qName(), value(), true));
      headerEndLine = line;
      headerEndColumn = column;
      space = whitespace();
    }
    spaceSkipped = true;
    return attributes;
  }

  void startElement(String qName, List<Attribute> attributes, int startLine,
      String indent, boolean startsLine) throws SAXException {
    Map<String, String> declared = new LinkedHashMap<>();
    for (Attribute a : attributes) {
      String prefix = NamespaceScopes.declaredPrefix(a.name());
      if (prefix != null) {
        checkDeclaration(prefix, a.value());
        declared.put(prefix, a.value());
      }
    }
    scopes.push(declared);

    Attributes2Impl reported = new Attributes2Impl();
    Map<String, Declared> types = attributeTypes.getOrDefault(qName, Map.of());
    Set<String> expandedNames = new HashSet<>();
    for (Attribute a : attributes) {
      Declared declaration = types.get(a.name());
      String type = declaration == null ? "CDATA" : declaration.type();
      String value = DtdSyntax.normalize(type, a.value());
      if (NamespaceScopes.declaredPrefix(a.name()) != null) {
        if (out.namespacePrefixes() || !out.namespaces()) {
          reported.addAttribute("", "", a.name(), type, value);
          reported.setSpecified(reported.getLength() - 1, a.specified());
        }
        continue;
      }
      int colon = a.name().indexOf(':');
      String uri = colon < 0 ? "" : resolve(a.name().substring(0, colon));
      String localName = a.name().substring(colon + 1);
      if (colon >= 0 && !expandedNames.add('{' + uri + '}' + localName)) {
        throw error("the attribute '" + localName + "' in the namespace '" + uri
            + "' appears twice, under different prefixes");
      }
      reported.addAttribute(
          out.namespaces() ? uri : "", out.namespaces() ? localName : "", a.name(), type,
          value);
      reported.setSpecified(reported.getLength() - 1, a.specified());
    }

    int colon = qName.indexOf(':');
    String uri = resolve(colon < 0 ? "" : qName.substring(0, colon));
    Open element = new Open(
        out.namespaces() ? uri : "",
        out.namespaces() ? qName.substring(colon + 1) : "",
        qName,
        out.namespaces() ? List.copyOf(declared.keySet()) : List.of(),
        startLine,
        indent,
        startsLine);
    open.push(element);
    for (String prefix : element.prefixes()) {
      content.startPrefixMapping(prefix, declared.get(prefix));
    }
    content.startElement(element.uri(), element.localName(), qName, reported);
  }

  void endElement() throws SAXException {
    Open element = open.pop();
    scopes.pop();
    content.endElement(element.uri(), element.localName(), element.qName());
    for (String prefix : element.prefixes()) {
      content.endPrefixMapping(prefix);
    }
  }

  void checkDeclaration(String prefix, String uri) throws SAXException {
    if (prefix.equals("xmlns") || uri.equals(XMLConstants.XMLNS_ATTRIBUTE_NS_URI)) {
      throw error("the prefix 'xmlns' and its namespace can't be declared");
    }
    if (prefix.equals("xml") != uri.equals(XMLConstants.XML_NS_URI)) {
      throw error("the prefix 'xml' and its namespace belong only to each other");
    }
    if (!prefix.isEmpty() && uri.isEmpty() && !xml11) {
      throw error("the prefix '" + prefix + "' can only be undeclared in version 1.1");
    }
  }

  String resolve(String prefix) throws SAXException {
    String uri = scopes.uri(prefix);
    if (uri == null || uri.isEmpty() && !prefix.isEmpty()) {
      throw error("the prefix '" + prefix + "' is not declared");
    }
    return uri;
  }

  /** Reads a string that belongs to what is in front of it. Only text is a node by itself. */
  String value() throws IOException, SAXException {
    String value = string();
    if (peek() == '"' || XmlChars.isNameStart(peekCodePoint())) {
      throw error((peek() == '"' ? "text" : "a name")
          + " needs whitespace between it and the value in front of it");
    }
    return value;
  }

  String string() throws IOException, SAXException {
    if (peek() != '"') {
      throw error("expected text in double quotes but found " + show(peek()));
    }
    int startLine = line;
    next();
    StringBuilder text = new StringBuilder();
    while (true) {
      int c = next();
      switch (c) {
        case '"' -> {
          return text.toString();
        }
        case END -> throw error("the text that opened on line " + startLine + " never closes");
        case '\\' -> text.append(escape());
        case '\r' -> {
          // A raw line break is one \n however the file was saved, as in XML.
          if (peek() == '\n') {
            next();
          }
          text.append('\n');
        }
        default -> append(text, (char) c);
      }
      char last = text.charAt(text.length() - 1);
      if (Character.isHighSurrogate(last)) {
        low(text);
      } else if (Character.isLowSurrogate(last)) {
        throw error("half of a surrogate pair");
      }
    }
  }

  /** Completes a surrogate pair, whose second half may be raw or escaped like the first. */
  void low(StringBuilder text) throws IOException, SAXException {
    int c = next();
    char low = c == '\\' ? escape() : (char) c;
    if (c == END || !Character.isLowSurrogate(low)) {
      throw error("half of a surrogate pair");
    }
    text.append(low);
  }

  void append(StringBuilder text, char c) throws SAXException {
    if (!XmlChars.isChar(c, false) && !Character.isHighSurrogate(c)) {
      throw error(String.format(xml11 && c != 0 && c < 0x20
          ? "the character U+%04X has to be escaped"
          : "the character U+%04X can't appear in XML", (int) c));
    }
    text.append(c);
  }

  char escape() throws IOException, SAXException {
    int c = next();
    switch (c) {
      case '"', '\\', '/':
        return (char) c;
      case 'n':
        return '\n';
      case 'r':
        return '\r';
      case 't':
        return '\t';
      case 'b', 'f':
        if (!xml11) {
          throw error("JSON's \\" + (char) c
              + " stands for a character that can't appear in XML 1.0");
        }
        return c == 'b' ? '\b' : '\f';
      case 'u':
        int value = 0;
        for (int i = 0; i < 4; i++) {
          int digit = Character.digit(peek() < 0x80 ? next() : END, 16);
          if (digit < 0) {
            throw error("\\u needs four hexadecimal digits");
          }
          value = value * 16 + digit;
        }
        if (!XmlChars.isChar(value, xml11) && !Character.isSurrogate((char) value)) {
          throw error(String.format("the character U+%04X can't appear in XML %s",
              value, xml11 ? "1.1" : "1.0"));
        }
        return (char) value;
      default:
        throw error("unknown escape: \\ followed by " + show(c));
    }
  }

  Name name(String what) throws IOException, SAXException {
    int startLine = line;
    int startColumn = column;
    String indent = lineIndent.toString();
    boolean startsLine = lineBlank;
    String qName = qName(what);
    return new Name(qName, startLine, startColumn, indent, startsLine, line, column);
  }

  String qName(String what) throws IOException, SAXException {
    String name = ncName(what);
    if (peek() == ':') {
      next();
      name = name + ':' + ncName("a name after '" + name + ":'");
    }
    return name;
  }

  String ncName(String what) throws IOException, SAXException {
    if (!XmlChars.isNameStart(peekCodePoint())) {
      throw error("expected " + what + " but found " + show(peek()));
    }
    StringBuilder name = new StringBuilder();
    for (int c = peekCodePoint(); XmlChars.isNamePart(c); c = peekCodePoint()) {
      for (int i = Character.charCount(c); i > 0; i--) {
        name.append((char) next());
      }
    }
    return name.toString();
  }

  /** The character so many ahead of the next one, or END. */
  int at(int ahead) throws IOException {
    return position + ahead < limit || fill(ahead + 1) ? buffer[position + ahead] : END;
  }

  int codePointAt(int ahead) throws IOException {
    int c = at(ahead);
    int low = c != END && Character.isHighSurrogate((char) c) ? at(ahead + 1) : END;
    return low != END && Character.isLowSurrogate((char) low)
        ? Character.toCodePoint((char) c, (char) low) : c;
  }

  int skipSpace(int i) throws IOException {
    while (XmlChars.isWhitespace(at(i))) {
      i++;
    }
    return i;
  }

  /** Where the qualified name here ends, or the same place if there is none. */
  int nameEnd(int i) throws IOException {
    int end = ncNameEnd(i);
    if (end > i && at(end) == ':') {
      int local = ncNameEnd(end + 1);
      return local > end + 1 ? local : end;
    }
    return end;
  }

  int ncNameEnd(int i) throws IOException {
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

  String whitespace() throws IOException {
    if (!XmlChars.isWhitespace(peek())) {
      return "";
    }
    StringBuilder read = new StringBuilder();
    while (XmlChars.isWhitespace(peek())) {
      read.append((char) next());
    }
    return read.toString();
  }

  boolean fill(int wanted) throws IOException {
    while (limit - position < wanted) {
      if (wanted > buffer.length) {
        buffer = Arrays.copyOf(buffer, Math.max(wanted, buffer.length * 2));
      }
      System.arraycopy(buffer, position, buffer, 0, limit - position);
      limit -= position;
      position = 0;
      int read = in.read(buffer, limit, buffer.length - limit);
      if (read < 0) {
        return false;
      }
      limit += read;
    }
    return true;
  }

  int peek() throws IOException {
    return position < limit || fill(1) ? buffer[position] : END;
  }

  int peekCodePoint() throws IOException {
    int c = peek();
    return c != END && Character.isHighSurrogate((char) c) && fill(2)
        ? Character.codePointAt(buffer, position, limit) : c;
  }

  int next() throws IOException {
    int c = peek();
    if (c == END) {
      return END;
    }
    position++;
    offset++;
    if (c == '\n' || c == '\r' && peek() != '\n') {
      line++;
      column = 1;
      lineIndent.setLength(0);
      lineBlank = true;
    } else {
      column++;
      lineBlank = lineBlank && XmlChars.isWhitespace(c);
      if (lineBlank) {
        lineIndent.append((char) c);
      }
    }
    return c;
  }

  void locate() {
    locate(line, column);
  }

  void locate(int line, int column) {
    locator.setLineNumber(line);
    locator.setColumnNumber(column);
  }

  void reject(String problem) throws SAXException {
    if (problem != null) {
      throw error(problem);
    }
  }

  SAXParseException error(String message) throws SAXException {
    locate();
    SAXParseException e = new SAXParseException(message, locator);
    if (out.errors() != null) {
      out.errors().fatalError(e);
    }
    return e;
  }

  static String show(int c) {
    return c == END ? "the end of the document" : "'" + (char) c + "'";
  }
}
