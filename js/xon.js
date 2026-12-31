/**
 * XON: XML Object Notation. More information per byte, but not terse.
 *
 * Reads and writes XON, and XML, as events in the style of SAX.
 *
 * One module, no dependencies, the same in Node and in a browser. ../spec/GRAMMAR.md
 * defines the format, and this gives the same bytes as the Java version does.
 *
 * A handler is any object with some of these methods. Missing ones are skipped.
 *
 *   setDocumentLocator({ line, column })      where the reader is, for as long as it reads
 *   startDocument(), endDocument()
 *   declaration(version, encoding, standalone)
 *   startPrefixMapping(prefix, uri), endPrefixMapping(prefix)
 *   startElement(uri, localName, qName, attributes), endElement(uri, localName, qName)
 *       attributes: [{ uri, localName, qName, type, value, specified }], in document order, with
 *       the xmlns attributes in their place
 *   characters(text)
 *   ignorableWhitespace(text)                 the spacing between nodes in XON
 *   comment(text), processingInstruction(target, data), skippedEntity(name)
 *   startDTD(name, publicId, systemId), endDTD()
 *   startEntity(name), endEntity(name)        around what a parameter entity's text declares
 *   elementDecl(name, model), attributeDecl(element, name, type, use, value)
 *   internalEntityDecl(name, value), externalEntityDecl(name, publicId, systemId)
 *   unparsedEntityDecl(name, publicId, systemId, notation), notationDecl(name, publicId, systemId)
 *
 * What is absent is null. A parameter entity's name starts with %, as SAX spells it.
 */

const XML_NS = 'http://www.w3.org/XML/1998/namespace';
const XMLNS_NS = 'http://www.w3.org/2000/xmlns/';
const END = -1;
const QUOTE = 0x22;

/** A mistake in a document, and where it is. Lines and columns count from 1. */
export class MarkupError extends Error {
  constructor(message, line = null, column = null) {
    super(message);
    this.name = 'MarkupError';
    this.line = line;
    this.column = column;
  }
}

// ---------------------------------------------------------------------------------- Characters

const code = (c) => c.charCodeAt(0);
const isSpace = (c) => c === 0x20 || c === 0x0a || c === 0x09 || c === 0x0d;
const isBlank = (s) => /^[ \t\r\n]*$/.test(s);
/** The same with every line break a \n, as an XML parser makes them. */
const lineBreaks = (s) => (s.includes('\r') ? s.replace(/\r\n?/g, '\n') : s);
const hasBlankLine = (space) => /\n[^]*\n/.test(lineBreaks(space));
const isHigh = (c) => c >= 0xd800 && c <= 0xdbff;
const isLow = (c) => c >= 0xdc00 && c <= 0xdfff;
const hex = (c) => 'U+' + c.toString(16).toUpperCase().padStart(4, '0');

/** XML 1.1 adds the control characters, though only as references. */
const isChar = (c, xml11) => (c >= 0x20 && c <= 0xd7ff) || c === 0x09 || c === 0x0a || c === 0x0d
  || (xml11 && c > 0 && c < 0x20) || (c >= 0xe000 && c <= 0xfffd) || (c >= 0x10000 && c <= 0x10ffff);

/** NameStartChar without the colon, which only ever separates a prefix. */
const isNameStart = (c) => (c >= 0x61 && c <= 0x7a) || (c >= 0x41 && c <= 0x5a) || c === 0x5f
  || (c >= 0xc0 && ((c <= 0x2ff && c !== 0xd7 && c !== 0xf7)
    || (c >= 0x370 && c <= 0x1fff && c !== 0x37e)
    || c === 0x200c || c === 0x200d
    || (c >= 0x2070 && c <= 0x218f) || (c >= 0x2c00 && c <= 0x2fef)
    || (c >= 0x3001 && c <= 0xd7ff) || (c >= 0xf900 && c <= 0xfdcf)
    || (c >= 0xfdf0 && c <= 0xfffd) || (c >= 0x10000 && c <= 0xeffff)));

const isNamePart = (c) => isNameStart(c) || (c >= 0x30 && c <= 0x39) || c === 0x2d || c === 0x2e
  || c === 0xb7 || (c >= 0x300 && c <= 0x36f) || c === 0x203f || c === 0x2040;

function isNcName(s) {
  let i = 0;
  while (i < s.length) {
    const c = s.codePointAt(i);
    if (!(i === 0 ? isNameStart(c) : isNamePart(c))) return false;
    i += c > 0xffff ? 2 : 1;
  }
  return i > 0;
}

function isQName(s) {
  const colon = s.indexOf(':');
  return colon < 0 ? isNcName(s) : isNcName(s.slice(0, colon)) && isNcName(s.slice(colon + 1));
}

const ILLEGAL_10 = /[^\t\n\r\u0020-\ud7ff\ue000-\ufffd\u{10000}-\u{10ffff}]/u;
const ILLEGAL_11 = /[^\u0001-\ud7ff\ue000-\ufffd\u{10000}-\u{10ffff}]/u;

/** What XML 1.1 refuses when it is written as it is. */
const RESTRICTED_11 = /[\u0001-\u0008\u000b\u000c\u000e-\u001f\u007f-\u009f\u2028]/;

/** Characters that XML holds only as references, since a parser refuses them or changes them. */
const REFERRED_10 = /\r/;
const REFERRED_11 = /[\u0001-\u0008\u000b-\u001f\u007f-\u009f\u2028]/;
const needsReference = (s, xml11) => (xml11 ? REFERRED_11 : REFERRED_10).test(s);

const referenceProblem = (place, text, xml11) => needsReference(text, xml11)
  ? place + " can't contain a carriage return or a control character, because XML can't hold it"
  : null;

// Each of these says why XML can't hold something, or gives null when it can.

function commentProblem(text, xml11) {
  return text.includes('--') || text.endsWith('-')
    ? 'a comment can\'t contain "--" or end with "-", because XML can\'t hold it'
    : referenceProblem('a comment', text, xml11);
}

function instructionProblem(target, data, xml11) {
  if (!isNcName(target)) return `'${target}' is not a processing instruction target`;
  if (target.toLowerCase() === 'xml') {
    return `the processing instruction target '${target}' is reserved by XML`;
  }
  if (data.includes('?>')) {
    return 'processing instruction data can\'t contain "?>", because XML can\'t hold it';
  }
  if (data !== '' && isSpace(data.charCodeAt(0))) {
    return "processing instruction data can't start with whitespace, because XML drops it";
  }
  return referenceProblem('processing instruction data', data, xml11);
}

function externalIdProblem(publicId, systemId, notation, xml11) {
  if (notation && publicId === null && systemId === null) {
    return 'a notation needs a public or a system identifier';
  }
  if (!notation && publicId !== null && systemId === null) {
    return 'a public identifier needs a system identifier beside it';
  }
  if (publicId !== null && !/^[ a-zA-Z0-9\-'()+,./:=?;!*#@$_%]*$/.test(publicId)) {
    return "the public identifier holds a character XML doesn't allow there";
  }
  if (publicId !== null && /^ | $| {2}/.test(publicId)) {
    return "a public identifier can't have spaces at its ends or side by side, because XML drops"
      + ' them';
  }
  if (systemId !== null && systemId.includes('"') && systemId.includes("'")) {
    return "a system identifier can't hold both kinds of quote, because XML can't escape them";
  }
  return systemId === null ? null : referenceProblem('a system identifier', systemId, xml11);
}

function documentProblem(version, encoding, standalone) {
  if (version !== null && version !== '1.0' && version !== '1.1') {
    return `the version is "1.0" or "1.1", not "${version}"`;
  }
  if (standalone !== null && standalone !== 'yes' && standalone !== 'no') {
    return `standalone is "yes" or "no", not "${standalone}"`;
  }
  if (encoding !== null && !/^[A-Za-z][A-Za-z0-9._-]*$/.test(encoding)) {
    return `"${encoding}" is not an encoding name`;
  }
  if (version === null
      && (standalone !== null || (encoding !== null && encoding !== 'UTF-16'))) {
    return 'standalone, and any encoding but UTF-16, need a version, because XML only says them in'
      + ' a declaration that starts with one';
  }
  return null;
}

// --------------------------------------------------------------------------------- DTD syntax

const SIMPLE_TYPES = new Set(
  ['CDATA', 'ID', 'IDREF', 'IDREFS', 'ENTITY', 'ENTITIES', 'NMTOKEN', 'NMTOKENS']);

/** Checks the pieces of DTD syntax that the format carries as they are. */
class DtdSyntax {
  constructor(text, position = 0) {
    this.text = text;
    this.position = position;
  }

  static modelProblem(model) {
    if (model === 'EMPTY' || model === 'ANY') return null;
    const s = new DtdSyntax(model);
    return s.group() && s.position === model.length
      ? null : `'${model}' is not an element content model`;
  }

  static attributeProblem(type, use, value) {
    if (!SIMPLE_TYPES.has(type)) {
      const notation = type.startsWith('NOTATION ');
      const s = new DtdSyntax(type, notation ? 9 : 0);
      if (!s.choices(notation) || s.position !== type.length) {
        return `'${type}' is not an attribute type`;
      }
    }
    if (use !== null && use !== '#REQUIRED' && use !== '#IMPLIED' && use !== '#FIXED') {
      return `'${use}' is not one of #REQUIRED, #IMPLIED and #FIXED`;
    }
    if ((use === null || use === '#FIXED') !== (value !== null)) {
      return value === null
        ? 'an attribute declaration needs a default, #REQUIRED or #IMPLIED'
        : `an attribute that is ${use} can't have a default`;
    }
    return null;
  }

  /** Taking out the whitespace would join two names into one, and that is another meaning. */
  static spacingProblem(syntax) {
    return /[^\s()|,?*+][ \t\r\n]+[^\s()|,?*+]/.test(syntax)
      ? `'${syntax}' needs a separator between its names` : null;
  }

  /** Takes out the whitespace, which means nothing here and which XML parsers don't report. */
  static compact(syntax) {
    const compact = syntax.replace(/[ \t\r\n]+/g, '');
    return compact.startsWith('NOTATION(') ? 'NOTATION ' + compact.slice(8) : compact;
  }

  /** The type SAX reports on an attribute, which spells out neither kind of enumeration. */
  static reportedType(type) {
    return type.startsWith('NOTATION') ? 'NOTATION' : type.startsWith('(') ? 'NMTOKEN' : type;
  }

  /** Collapses the spaces in a value whose type is not CDATA, as an XML parser does. */
  static normalize(type, value) {
    return type === 'CDATA' ? value : value.replace(/ +/g, ' ').replace(/^ | $/g, '');
  }

  /** '(' item (separator item)* ')' with an occurrence mark, for element and mixed content. */
  group() {
    if (!this.take('(')) return false;
    this.space();
    if (this.text.startsWith('#PCDATA', this.position)) {
      this.position += 7;
      return this.mixed();
    }
    let separator = null;
    while (true) {
      this.space();
      if (this.peek() === '(' ? !this.group() : !this.name(false) || !this.occurrence()) {
        return false;
      }
      this.space();
      if (this.take(')')) return this.occurrence();
      const c = this.peek();
      if ((c !== ',' && c !== '|') || (separator !== null && separator !== c)) return false;
      separator = c;
      this.position++;
    }
  }

  mixed() {
    let names = false;
    while (true) {
      this.space();
      if (this.take(')')) return this.take('*') || !names;
      if (!this.take('|')) return false;
      this.space();
      if (!this.name(false)) return false;
      names = true;
    }
  }

  choices(names) {
    if (!this.take('(')) return false;
    while (true) {
      this.space();
      if (!this.name(!names)) return false;
      this.space();
      if (this.take(')')) return true;
      if (!this.take('|')) return false;
    }
  }

  occurrence() {
    if ('?*+'.includes(this.peek() || ' ')) this.position++;
    return true;
  }

  name(token) {
    const start = this.position;
    while (this.position < this.text.length) {
      const c = this.text.codePointAt(this.position);
      if (c !== 0x3a && !isNamePart(c)) break;
      this.position += c > 0xffff ? 2 : 1;
    }
    const name = this.text.slice(start, this.position);
    return token ? name !== '' : isQName(name);
  }

  space() {
    while (isSpace(this.text.charCodeAt(this.position))) this.position++;
  }

  peek() {
    return this.text[this.position];
  }

  take(c) {
    if (this.peek() !== c) return false;
    this.position++;
    return true;
  }
}

// --------------------------------------------------------------------------------- Namespaces

/** The prefixes in scope at each open element. */
class NamespaceScopes {
  constructor() {
    this.scopes = [new Map([['', ''], ['xml', XML_NS]])];
  }

  push(declared) {
    const now = this.scopes[this.scopes.length - 1];
    this.scopes.push(declared.size === 0 ? now : new Map([...now, ...declared]));
  }

  pop() {
    this.scopes.pop();
  }

  uri(prefix) {
    return this.scopes[this.scopes.length - 1].get(prefix);
  }

  /** A non-empty prefix bound to the namespace, or undefined when there is none. */
  prefix(uri) {
    for (const [prefix, bound] of this.scopes[this.scopes.length - 1]) {
      if (prefix !== '' && bound === uri) return prefix;
    }
    return undefined;
  }
}

/** The prefix that an xmlns attribute declares ("" for the default), or null for any other. */
function declaredPrefix(attributeName) {
  if (attributeName === 'xmlns') return '';
  return attributeName.startsWith('xmlns:') ? attributeName.slice(6) : null;
}

const declarationOf = (prefix) => (prefix === '' ? 'xmlns' : 'xmlns:' + prefix);

// -------------------------------------------------------------------------------------- Style

export const ONE_LINE = Infinity;
export const OWN_LINES = 0;

/**
 * How a writer lays out what the source doesn't say.
 *
 * indent: what each level of children adds.
 * attributeWidth: a tag's attributes get a line each when there are two or more and the tag is
 *     longer than this, not counting the indentation in front of it.
 * hanging: whether the first of those attributes stays beside the name, with the others under it.
 * attributeIndent: what the lines of attributes add to the tag's own indentation otherwise.
 * listIndent: what the lines of an <!ATTLIST> add to its own indentation. Without it, that is indent.
 */
export const DEFAULT_STYLE = Object.freeze(
  { indent: '  ', attributeWidth: 100, hanging: false, attributeIndent: '    ', listIndent: '  ' });

/** One measure for both formats, so that a document gets the same breaks in each. */
function tagWidth(name, attributes) {
  let width = name.length;
  for (const a of attributes) width += 2 + a.name.length + quoted(a.value, true).length;
  return width;
}

const wraps = (style, name, attributes) => attributes.length > 1
  && style.attributeWidth < ONE_LINE && tagWidth(name, attributes) > style.attributeWidth;

/** Widths worth preferring when the evidence allows several. */
const USUAL = [80, 120, 72, 90, 110, 60, 132, 140, 160, 200];

/**
 * Picks the style that reproduces the most line breaks among a document's attributes. Only a tag
 * with two or more attributes says anything, and only when they are all on one line, all on lines
 * of their own, or all but the first.
 */
class StyleEvidence {
  constructor() {
    this.tags = [];
    this.indents = new Map();
    this.otherIndents = new Map(); // what less likely places say, for when no others do
    this.attributeIndents = new Map();
    this.listIndents = new Map();
  }

  /** Notes where the attributes stand in an <!ATTLIST> that has a line for each. */
  list(lineIndent, space) {
    if (breaksLine(space)) vote(this.listIndents, lineIndent, space);
  }

  /** spaces: the whitespace before each attribute. lineIndent: what starts the tag's line. */
  tag(name, attributes, spaces, lineIndent) {
    if (attributes.length < 2) return;
    const broken = spaces.filter(breaksLine).length;
    const firstBroken = breaksLine(spaces[0]);
    const breaks = broken === 0 ? 'one-line'
      : broken === spaces.length ? 'own-lines'
      : broken === spaces.length - 1 && !firstBroken ? 'hanging' : 'other';
    this.tags.push({ width: tagWidth(name, attributes), breaks });
    if (breaks === 'own-lines') vote(this.attributeIndents, lineIndent, spaces[0]);
  }

  /**
   * Notes how far a child that starts a line sits from the start of its parent's line. Usually the
   * parent starts that line, and the child is a node other than text. The writer indents children in
   * other places too. They count when nothing else does, or a document could lose its indentation the
   * next time it is laid out.
   */
  child(parentIndent, space, usual) {
    if (breaksLine(space)) vote(usual ? this.indents : this.otherIndents, parentIndent, space);
  }

  best() {
    const count = (breaks) => this.tags.filter((t) => t.breaks === breaks).length;
    const hanging = count('hanging') > count('own-lines');
    const indent = winner(
      this.indents.size > 0 ? this.indents : this.otherIndents, DEFAULT_STYLE.indent);
    return {
      indent,
      attributeWidth: this.width(hanging ? 'hanging' : 'own-lines'),
      hanging,
      attributeIndent: winner(this.attributeIndents, indent + indent),
      listIndent: winner(this.listIndents, indent),
    };
  }

  width(broken) {
    const evidence = this.tags.filter((t) => t.breaks === 'one-line' || t.breaks === broken)
      .sort((a, b) => a.width - b.width);
    // Moving the limit up past a tag gains it if it is on one line, and loses it if it is broken.
    let score = evidence.filter((t) => t.breaks === broken).length;
    let best = score;
    const scores = [[0, score]]; // from a limit on, this many tags come out right
    evidence.forEach((t, i) => {
      score += t.breaks === broken ? -1 : 1;
      if (i + 1 === evidence.length || evidence[i + 1].width > t.width) {
        scores.push([t.width, score]);
        best = Math.max(best, score);
      }
    });
    const scoreAt = (limit) => {
      let low = 0;
      let high = scores.length - 1;
      while (low < high) {
        const middle = (low + high + 1) >> 1;
        if (scores[middle][0] <= limit) low = middle;
        else high = middle - 1;
      }
      return scores[low][1];
    };
    return [DEFAULT_STYLE.attributeWidth, ONE_LINE, OWN_LINES, ...USUAL, ...scores.map((s) => s[0])]
      .find((limit) => scoreAt(limit) === best);
  }
}

const breaksLine = (space) => /[\r\n]/.test(space);

function vote(votes, outer, space) {
  const inner = space.slice(Math.max(space.lastIndexOf('\n'), space.lastIndexOf('\r')) + 1);
  if (inner.startsWith(outer) && inner.length > outer.length) {
    const added = inner.slice(outer.length);
    votes.set(added, (votes.get(added) ?? 0) + 1);
  }
}

function winner(votes, otherwise) {
  let best = null;
  for (const [indent, n] of votes) {
    if (best === null || n > best[1] || (n === best[1] && indent > best[0])) best = [indent, n];
  }
  return best === null ? otherwise : best[0];
}

/** The style that an XON document is laid out in. Mistakes in it don't matter. */
export function guessXonStyle(text) {
  const evidence = new StyleEvidence();
  try {
    new XonReader(text, {}, false, evidence).document();
  } catch (e) {
    if (!(e instanceof MarkupError)) throw e; // What came before the mistake still counts.
  }
  return evidence.best();
}

/** The style that an XML document is laid out in. It reads tags leniently, mistakes and all. */
export function guessXmlStyle(xml) {
  xml = lineBreaks(xml);
  const evidence = new StyleEvidence();
  const open = [];
  const text = (element, s) => {
    element.hasText ||= s !== '' && (!s.includes('\n') || !isBlank(s));
  };
  const after = (end, from) => {
    const i = xml.indexOf(end, from);
    return i < 0 ? xml.length : i + end.length;
  };
  const bom = xml.charCodeAt(0) === 0xfeff ? 1 : 0;
  let lineStart = bom;
  let newline = xml.indexOf('\n');
  let i = 0;
  let start;
  while ((start = xml.indexOf('<', i)) >= 0) {
    if (open.length > 0) text(open[open.length - 1], xml.slice(i, start));
    i = start;
    if (xml.startsWith('<!--', i)) {
      i = after('-->', i + 4);
    } else if (xml.startsWith('<![CDATA[', i)) {
      i = after(']]>', i);
      if (open.length > 0) open[open.length - 1].hasText = true;
    } else if (xml.startsWith('<!', i)) {
      i = afterDoctype(xml, i, after);
    } else if (xml.startsWith('<?', i)) {
      i = after('?>', i);
    } else if (xml.startsWith('</', i)) {
      const closed = open.pop();
      if (closed && !closed.hasText) {
        // What is inside tells of indentation only where there is no other text around it.
        if (open.length > 0) {
          const outer = open[open.length - 1].children;
          for (const child of closed.children) outer.push(child);
        } else {
          for (const [indent, space] of closed.children) {
            if (indent !== null) evidence.child(indent, space, true);
          }
        }
      }
      i = after('>', i);
    } else {
      while (newline >= 0 && newline < start) {
        lineStart = newline + 1;
        newline = xml.indexOf('\n', lineStart);
      }
      i = guessXmlTag(xml, start, lineStart, bom, open, evidence);
    }
  }
  return evidence.best();
}

function guessXmlTag(xml, start, lineStart, bom, open, evidence) {
  const spaceEnd = (i) => {
    while (isSpace(xml.charCodeAt(i))) i++;
    return i;
  };
  const nameEnd = (i) => {
    while (i < xml.length && !/[=/><"' \t\r\n]/.test(xml[i])) i++;
    return i;
  };
  const blank = spaceEnd(lineStart);
  const lineIndent = xml.slice(lineStart, Math.min(blank, start));
  if (open.length > 0 && blank === start && lineStart > bom) {
    const parent = open[open.length - 1];
    parent.children.push([parent.lineIndent, '\n' + lineIndent]);
  }
  let i = nameEnd(start + 1);
  const name = xml.slice(start + 1, i);
  const attributes = [];
  const spaces = [];
  while (true) {
    const at = spaceEnd(i);
    const end = nameEnd(at);
    const equals = spaceEnd(end);
    const quote = xml[equals] === '=' ? spaceEnd(equals + 1) : xml.length;
    if (end === at || quote >= xml.length) {
      i = at;
      break;
    }
    const close = xml.indexOf(xml[quote], quote + 1);
    if (close < 0) {
      i = xml.length;
      break;
    }
    spaces.push(xml.slice(i, at));
    attributes.push({ name: xml.slice(at, end), value: unescaped(xml.slice(quote + 1, close)) });
    i = close + 1;
  }
  evidence.tag(name, attributes, spaces, lineIndent);
  if (xml[i] !== '/') {
    open.push({ lineIndent: blank === start ? lineIndent : null, children: [], hasText: false });
  }
  const end = xml.indexOf('>', i);
  return end < 0 ? xml.length : end + 1;
}

function afterDoctype(xml, i, after) {
  let subset = false;
  while (i < xml.length) {
    const c = xml[i];
    if (c === '"' || c === "'") {
      i = after(c, i + 1);
    } else if (xml.startsWith('<!--', i)) {
      i = after('-->', i + 4);
    } else if (xml.startsWith('<?', i)) {
      i = after('?>', i);
    } else {
      if (c === '>' && !subset) return i + 1;
      subset = c === '[' || (subset && c !== ']');
      i++;
    }
  }
  return i;
}

const PREDEFINED = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" };

/**
 * The reference to a character that is here, { written, value, end }, or null. &lt; and four more are
 * such references too, whatever a DOCTYPE says of them.
 */
export function characterReference(text, offset, xml11 = false) {
  const reference = /&(?:#(x[0-9a-fA-F]+|[0-9]+);|([a-z]+)(;?))/y;
  reference.lastIndex = offset;
  const found = reference.exec(text);
  if (!found) return null;
  const [all, number, name, closed] = found;
  const end = reference.lastIndex;
  if (name) {
    const next = text.codePointAt(end);
    return Object.hasOwn(PREDEFINED, name) && (closed || next === undefined || !isNamePart(next))
      ? { written: `&${name};`, value: PREDEFINED[name], end } : null;
  }
  const c = number[0] === 'x' ? parseInt(number.slice(1), 16) : parseInt(number, 10);
  return isChar(c, xml11) ? { written: all, value: String.fromCodePoint(c), end } : null;
}

/** Line breaks and tabs in an attribute are spaces to a parser. Other entities stay as text. */
function unescaped(value) {
  return value.replace(/[\t\n]|&([^;]*);/g, (match, name) => {
    if (name === undefined) return ' ';
    if (Object.hasOwn(PREDEFINED, name)) return PREDEFINED[name];
    const c = /^#x[0-9a-f]+$/i.test(name) ? parseInt(name.slice(2), 16)
      : /^#[0-9]+$/.test(name) ? parseInt(name.slice(1), 10) : Infinity;
    return c <= 0x10ffff ? String.fromCodePoint(c) : match;
  });
}

// --------------------------------------------------------------------- What both readers share

class Reader {
  constructor(text, handler) {
    this.text = text;
    this.pos = 0;
    this.handler = handler;
    this.open = [];
    this.scopes = new NamespaceScopes();
    this.xml11 = false;
    this.standalone = false;
    this.attributeTypes = new Map();
    this.undeclaredEntitiesAllowed = false;
    this.marker = { offset: 0, line: 1, start: 0 };
    const reader = this;
    this.locator = {
      get line() { return reader.whereAt(reader.located()).line; },
      get column() { return reader.whereAt(reader.located()).column; },
    };
  }

  send(event, ...details) {
    this.handler[event]?.(...details);
  }

  /** Where the reader is in the document itself. */
  offset() {
    return this.pos;
  }

  /** Where the event that is being reported ended. */
  located() {
    return this.offset();
  }

  source() {
    return this.text;
  }

  /** Counting carries on from where it last stopped, which is never far behind or ahead. */
  whereAt(offset) {
    const text = this.source();
    let { offset: at, line, start } = this.marker;
    while (offset < start && start > 1) { // Go back to the start of the line before.
      let i = start - 1;
      while (i > 0 && !this.endsLine(i - 1)) i--;
      start = i === 0 && text.charCodeAt(0) === 0xfeff ? 1 : i;
      line--;
    }
    at = Math.min(at, offset);
    for (; at < offset; at++) {
      if (this.endsLine(at)) {
        line++;
        start = at + 1;
      } else if (at === 0 && text.charCodeAt(0) === 0xfeff) {
        start = 1;
      }
    }
    this.marker = { offset: at, line, start };
    return { line, column: offset - start + 1 };
  }

  endsLine(offset) {
    const text = this.source();
    const c = text.charCodeAt(offset);
    return c === 0x0a || (c === 0x0d && text.charCodeAt(offset + 1) !== 0x0a);
  }

  error(message, offset = this.offset()) {
    const { line, column } = this.whereAt(offset);
    return new MarkupError(message, line, column);
  }

  reject(problem) {
    if (problem !== null) throw this.error(problem);
  }

  peek() {
    return this.pos < this.text.length ? this.text.charCodeAt(this.pos) : END;
  }

  show() {
    const c = this.text.codePointAt(this.pos);
    return c === undefined ? 'the end of the document' : `'${String.fromCodePoint(c)}'`;
  }

  /** Reads name characters. The caller has checked the first. */
  nameHere() {
    const start = this.pos;
    let c;
    while ((c = this.text.codePointAt(this.pos)) !== undefined && isNamePart(c)) {
      this.pos += c > 0xffff ? 2 : 1;
    }
    return this.text.slice(start, this.pos);
  }

  ncName(what) {
    const c = this.text.codePointAt(this.pos);
    if (c === undefined || !isNameStart(c)) {
      throw this.error(`expected ${what} but found ${this.show()}`);
    }
    return this.nameHere();
  }

  qName(what) {
    const name = this.ncName(what);
    if (this.peek() !== 0x3a) return name;
    this.pos++;
    return `${name}:${this.ncName(`a name after '${name}:'`)}`;
  }

  declareAttribute(element, name, type, value) {
    let declared = this.attributeTypes.get(element);
    if (!declared) this.attributeTypes.set(element, declared = new Map());
    if (declared.has(name)) return false;
    declared.set(name, { type: DtdSyntax.reportedType(type), value });
    return true;
  }

  /**
   * Reports an element. The attributes are [{ name, value }], and get the ones that the doctype
   * declares a default for and the element leaves out.
   */
  startElement(qName, attributes, startOffset, indent, startsLine) {
    const types = this.attributeTypes.get(qName);
    if (types) {
      const present = new Set(attributes.map((a) => a.name));
      for (const [name, { value }] of types) {
        if (value !== null && !present.has(name)) attributes.push({ name, value, isDefault: true });
      }
    }
    const declared = new Map();
    for (const a of attributes) {
      const prefix = declaredPrefix(a.name);
      if (prefix !== null) {
        this.checkDeclaration(prefix, a.value);
        declared.set(prefix, a.value);
      }
    }
    this.scopes.push(declared);

    const expandedNames = new Set();
    const reported = attributes.map((a) => {
      const type = types?.get(a.name)?.type ?? 'CDATA';
      const value = DtdSyntax.normalize(type, a.value);
      const specified = !a.isDefault;
      if (declaredPrefix(a.name) !== null) {
        return { uri: '', localName: '', qName: a.name, type, value, specified };
      }
      const colon = a.name.indexOf(':');
      const uri = colon < 0 ? '' : this.resolve(a.name.slice(0, colon));
      const localName = a.name.slice(colon + 1);
      if (colon >= 0) {
        const expanded = `{${uri}}${localName}`;
        if (expandedNames.has(expanded)) {
          throw this.error(`the attribute '${localName}' in the namespace '${uri}'`
            + ' appears twice, under different prefixes');
        }
        expandedNames.add(expanded);
      }
      return { uri, localName, qName: a.name, type, value, specified };
    });

    const colon = qName.indexOf(':');
    const uri = this.resolve(colon < 0 ? '' : qName.slice(0, colon));
    const localName = qName.slice(colon + 1);
    const prefixes = [...declared.keys()];
    this.open.push({ uri, localName, qName, prefixes, startOffset, indent, startsLine });
    for (const [prefix, bound] of declared) this.send('startPrefixMapping', prefix, bound);
    this.send('startElement', uri, localName, qName, reported);
  }

  endElement() {
    const { uri, localName, qName, prefixes } = this.open.pop();
    this.scopes.pop();
    this.send('endElement', uri, localName, qName);
    for (const prefix of prefixes) this.send('endPrefixMapping', prefix);
  }

  checkDeclaration(prefix, uri) {
    if (prefix === 'xmlns' || uri === XMLNS_NS) {
      throw this.error("the prefix 'xmlns' and its namespace can't be declared");
    }
    if ((prefix === 'xml') !== (uri === XML_NS)) {
      throw this.error("the prefix 'xml' and its namespace belong only to each other");
    }
    if (prefix !== '' && uri === '' && !this.xml11) {
      throw this.error(`the prefix '${prefix}' can only be undeclared in version 1.1`);
    }
  }

  resolve(prefix) {
    const uri = this.scopes.uri(prefix);
    if (uri === undefined || (uri === '' && prefix !== '')) {
      throw this.error(`the prefix '${prefix}' is not declared`);
    }
    return uri;
  }

  unclosed() {
    const { qName, startOffset } = this.open[this.open.length - 1];
    return this.error(`the document ends inside '${qName}', which opened on line `
      + this.whereAt(startOffset).line);
  }
}

// ------------------------------------------------------------------------------- The DOCTYPE

/** Entities can be made to grow without end, so there is one. */
const MOST_EXPANDED = 10_000_000;

/**
 * What a DOCTYPE takes. It is the same in both formats, so both readers read it here. This doesn't
 * validate, and never loads anything: an external entity is reported as skipped and an external DTD by
 * its identifiers.
 */
export class DoctypeReader extends Reader {
  constructor(text, handler) {
    super(text, handler);
    this.whole = text;
    this.inputs = []; // the texts around the entity being read, innermost last
    this.entity = null;
    this.depth = 0; // how many elements were open where this entity began
    this.generalEntities = new Map();
    this.parameterEntities = new Map();
    this.skippedParameterEntity = false;
    this.declaring = null; // the entity whose declaration was read last, or is being read
    this.expanded = 0;
    this.report = {
      cdataSections: 0, characterReferences: 0, expandedEntities: new Set(),
      lostReferences: [],
    };
  }

  /** Inside an entity, that is the reference in the document that led there. */
  offset() {
    return this.inputs.length > 0 ? this.inputs[0].from : this.pos;
  }

  source() {
    return this.whole;
  }

  show() {
    return this.inputs.length > 0 && this.peek() === END
      ? `the end of the entity '${this.entity}'` : super.show();
  }

  at(s) {
    return this.text.startsWith(s, this.pos);
  }

  take(s) {
    if (!this.at(s)) return false;
    this.pos += s.length;
    return true;
  }

  expect(s, where) {
    if (!this.take(s)) throw this.error(`expected '${s}' ${where} but found ${this.show()}`);
  }

  skipSpace() {
    const start = this.pos;
    while (isSpace(this.peek())) this.pos++;
    return this.pos > start;
  }

  needSpace(where) {
    if (!this.skipSpace()) throw this.error(`expected whitespace ${where} but found ${this.show()}`);
  }

  /** Reads up to a delimiter, checking the characters. What this belongs to has begun at `opened`. */
  until(end, what, opened = this.pos) {
    const start = this.pos;
    const i = this.text.indexOf(end, start);
    const content = this.text.slice(start, i < 0 ? this.text.length : i);
    this.check(content, start);
    if (i < 0) {
      const inside = this.inputs.length > 0;
      const { line } = this.whereAt(inside ? this.offset() : opened);
      if (!inside) this.pos = this.text.length;
      throw this.error(`the ${what} that opened on line ${line} never closes`);
    }
    this.pos = i + end.length;
    return this.withoutReturns(content);
  }

  /** A line break is one \n however the file was saved. In an entity's text it was a reference. */
  withoutReturns(text) {
    return this.inputs.length === 0 ? lineBreaks(text) : text;
  }

  /** Refuses a character that XML can't have as it is. */
  check(text, offset) {
    const places = [(this.xml11 ? ILLEGAL_11 : ILLEGAL_10).exec(text),
      this.xml11 && this.inputs.length === 0 ? RESTRICTED_11.exec(text) : null]
      .filter((found) => found !== null).map((found) => found.index);
    if (places.length === 0) return;
    const i = Math.min(...places);
    const c = text.codePointAt(i);
    if (this.inputs.length === 0) this.pos = offset + i;
    throw this.error(`the character ${hex(c)} ` + (isChar(c, this.xml11)
      ? 'has to be a reference' : `can't appear in XML ${this.xml11 ? '1.1' : '1.0'}`));
  }

  /** Text in either kind of quotes, as it is. */
  literal(what) {
    const quote = this.text[this.pos];
    if (quote !== '"' && quote !== "'") {
      throw this.error(`expected ${what} in quotes but found ${this.show()}`);
    }
    this.pos++;
    return this.until(quote, `text of ${what}`, this.pos - 1);
  }

  xmlComment() {
    const start = this.pos;
    this.pos += 4;
    const text = this.until('--', 'comment', start);
    if (!this.take('>')) {
      if (this.inputs.length === 0) this.pos -= 2;
      throw this.error('a comment can\'t contain "--" or end with "-"');
    }
    this.send('comment', text);
  }

  xmlInstruction() {
    const start = this.pos;
    this.pos += 2;
    const target = this.ncName('a processing instruction target');
    if (target === 'xml') throw this.error('the XML declaration goes at the very start');
    if (!this.skipSpace() && !this.at('?>')) {
      throw this.error(`expected whitespace or '?>' after '${target}' but found ${this.show()}`);
    }
    const data = this.until('?>', 'instruction', start);
    this.reject(instructionProblem(target, data, this.xml11));
    this.send('processingInstruction', target, data);
  }

  enter(name, text) {
    if (this.entity === name || this.inputs.some((i) => i.entity === name)) {
      throw this.error(`the entity '${name}' contains itself`);
    }
    this.grow(text);
    this.inputs.push({
      text: this.text, pos: this.pos, entity: this.entity, depth: this.depth, from: this.pos,
    });
    this.text = text;
    this.pos = 0;
    this.entity = name;
    this.depth = this.open.length;
  }

  leave() {
    const { text, pos, entity, depth } = this.inputs.pop();
    Object.assign(this, { text, pos, entity, depth });
  }

  grow(text) {
    this.expanded += text.length + 1;
    if (this.expanded > MOST_EXPANDED) {
      throw this.error('the entities expand to more text than this reader takes');
    }
  }

  /** Reads what follows an ampersand up to the semicolon, and gives the character or the name. */
  referenceName() {
    if (this.take('#')) {
      const start = this.pos - 2;
      const digits = this.take('x') ? /[0-9a-fA-F]+/y : /[0-9]+/y;
      digits.lastIndex = this.pos;
      const found = digits.exec(this.text);
      if (!found) throw this.error(`expected a character's number but found ${this.show()}`);
      this.pos += found[0].length;
      this.expect(';', 'after a character reference');
      const c = Math.min(parseInt(found[0], this.text[start + 2] === 'x' ? 16 : 10), 0x110000);
      if (!isChar(c, this.xml11)) {
        throw this.error(`the character ${hex(c)} can't appear in XML ${this.xml11 ? '1.1' : '1.0'}`);
      }
      this.report.characterReferences++;
      return { character: String.fromCodePoint(c) };
    }
    const name = this.ncName("an entity name after '&'");
    this.expect(';', `after '&${name}'`);
    return Object.hasOwn(PREDEFINED, name) ? { character: PREDEFINED[name] } : { name };
  }

  attributeValue(name) {
    const quote = this.text[this.pos];
    if (quote !== '"' && quote !== "'") {
      throw this.error(`expected the value of '${name}' in quotes but found ${this.show()}`);
    }
    this.pos++;
    const value = this.normalizedValue(quote);
    this.pos++;
    return value;
  }

  /** Reads up to a quote, or to the end of an entity's text, and expands what it refers to. */
  normalizedValue(quote) {
    let value = '';
    let from = this.pos;
    const flush = () => {
      const found = this.text.slice(from, this.pos);
      this.check(found, from);
      value += this.withoutReturns(found).replace(/[\t\n\r]/g, ' ');
    };
    while (true) {
      const c = this.text[this.pos];
      if (c === quote || c === undefined) {
        flush();
        if (c === undefined && quote !== undefined) {
          throw this.error("the attribute's value never closes");
        }
        return value;
      }
      if (c === '<') {
        flush();
        throw this.error("'<' can't appear in an attribute. Write &lt;");
      }
      if (c !== '&') {
        this.pos++;
        continue;
      }
      flush();
      this.pos++;
      const { character, name } = this.referenceName();
      value += character ?? this.entityInValue(name);
      from = this.pos;
    }
  }

  /** Leaves out what only an unread file can declare, and says so afterwards. */
  lostReference(name) {
    // XML wants it declared before the default that uses it. An external DTD comes after all of
    // this, so only an unread parameter entity can have declared it by now.
    if (this.inDefault && !this.skippedParameterEntity) {
      throw this.error(`the entity '${name}' has to be declared before a default that uses it`);
    }
    this.report.lostReferences.push({ name, line: this.locator.line });
    return '';
  }

  /** The text of an entity that an attribute refers to. */
  entityInValue(name) {
    const entity = this.generalEntities.get(name);
    if (entity && entity.value === undefined) {
      throw this.error(`the entity '${name}' is in another file, so an attribute can't use it`);
    }
    if (!entity) {
      if (!this.undeclaredEntitiesAllowed) {
        throw this.error(`the entity '${name}' is not declared`);
      }
      return this.lostReference(name);
    }
    this.report.expandedEntities.add(name);
    this.enter(name, entity.value);
    const value = this.normalizedValue(undefined);
    this.leave();
    return value;
  }

  /** Reads all of <!DOCTYPE … [ … ]>. */
  doctype() {
    this.take('<!DOCTYPE');
    this.needSpace('after <!DOCTYPE');
    const name = this.qName("the DOCTYPE's root element name");
    const separated = this.skipSpace();
    const [publicId, systemId] = separated ? this.externalId(false) : [null, null];
    this.skipSpace();
    this.undeclaredEntitiesAllowed = systemId !== null && !this.standalone;
    const subset = this.take('[');
    this.send('startDTD', name, publicId, systemId);
    if (subset) {
      this.subset();
      this.skipSpace();
    }
    this.expect('>', 'at the end of the DOCTYPE');
    this.send('endDTD');
  }

  subset() {
    while (!this.subsetEnd()) this.markup();
  }

  /** Reads what the text of the entities says that this is in, and nothing after them. */
  readEntity() {
    while (this.inputs.length > 0) {
      this.skipSpace();
      if (this.peek() === END) this.leaveEntity();
      else this.markup();
    }
  }

  /** Only a parameter entity has events around what its text says. */
  leaveEntity() {
    const { entity } = this;
    this.leave();
    if (entity.startsWith('%')) this.send('endEntity', entity);
  }

  subsetEnd() {
    this.betweenDeclarations();
    while (this.inputs.length > 0 && this.peek() === END) {
      this.leaveEntity();
      this.betweenDeclarations();
    }
    return this.inputs.length === 0 && this.take(']');
  }

  /** Skips the whitespace in front of a declaration. */
  betweenDeclarations() {
    this.skipSpace();
  }

  markup() {
    if (this.at('<!--')) this.xmlComment();
    else if (this.at('<?')) this.xmlInstruction();
    else if (this.take('%')) this.parameterReference();
    else if (this.take('<!ELEMENT')) this.elementDeclaration();
    else if (this.take('<!ATTLIST')) this.attributeDeclarations();
    else if (this.take('<!ENTITY')) this.entityDeclaration();
    else if (this.take('<!NOTATION')) this.notationDeclaration();
    else if (this.at('<![')) throw this.error('<![ is only allowed in an external DTD');
    else if (this.peek() === END) throw this.error('the DOCTYPE never closes');
    else throw this.error(`expected a declaration or ']' in the DOCTYPE but found ${this.show()}`);
  }

  parameterReference() {
    const name = '%' + this.ncName("an entity name after '%'");
    this.expect(';', `after '${name}'`);
    this.refer(name);
  }

  /** Reads the text of a parameter entity next, if it has any here. */
  refer(name) {
    const entity = this.parameterEntities.get(name);
    if (entity?.value === undefined) {
      this.undeclaredEntitiesAllowed = !this.standalone;
      this.skippedParameterEntity = true;
      this.send('skippedEntity', name);
    } else {
      this.enter(name, entity.value);
      this.send('startEntity', name);
    }
  }

  /** Reads the '>' that every declaration ends with. */
  endDeclaration(what) {
    this.skipSpace();
    this.expect('>', `at the end of the declaration of ${what}`);
  }

  elementDeclaration() {
    this.needSpace('after <!ELEMENT');
    const name = this.qName('an element name');
    this.needSpace(`after '${name}'`);
    const from = this.pos;
    let end = from;
    while (end < this.text.length && !'<>'.includes(this.text[end])) end++;
    const model = this.text.slice(from, end).replace(/[ \t\r\n]+/g, ' ').replace(/ $/, '');
    this.reject(DtdSyntax.modelProblem(model));
    this.pos = end;
    this.endDeclaration(`'${name}'`);
    this.send('elementDecl', name, DtdSyntax.compact(model));
  }

  attributeDeclarations() {
    const start = this.pos;
    this.needSpace('after <!ATTLIST');
    const element = this.qName('an element name');
    const from = this.pos;
    let space = '';
    let count = 0;
    while (true) {
      const separated = this.skipSpace();
      if (count === 0) space = this.text.slice(from, this.pos);
      const c = this.text.codePointAt(this.pos);
      if (c === undefined || !isNameStart(c)) break;
      if (!separated) throw this.error(`expected whitespace but found ${this.show()}`);
      const name = this.qName('an attribute name');
      this.needSpace(`after '${name}'`);
      const type = this.attributeType(name);
      this.needSpace(`after the type of '${name}'`);
      const use = ['#REQUIRED', '#IMPLIED', '#FIXED'].find((u) => this.take(u)) ?? null;
      if (use === '#FIXED') this.needSpace('after #FIXED');
      this.inDefault = true;
      const value = use === '#REQUIRED' || use === '#IMPLIED'
        ? null : DtdSyntax.normalize(type, this.attributeValue(name));
      this.inDefault = false;
      this.attributeDeclaration(element, name, type, use, value);
      count++;
    }
    if (count > 1) this.attributeList(start, space);
    this.endDeclaration(`the attributes of '${element}'`);
  }

  /** Notes a list of attributes: where it starts, and the whitespace in front of the first. */
  attributeList() {}

  attributeType(name) {
    const { text } = this;
    const from = this.pos;
    let end = from;
    while (text[end] >= 'A' && text[end] <= 'Z') end++;
    const word = text.slice(from, end);
    let list = end;
    while (word === 'NOTATION' && isSpace(text.charCodeAt(list))) list++;
    if (text[list] === '(' && (word === '' || list > end)) {
      const close = text.indexOf(')', list);
      end = close < 0 ? list : close + 1;
    }
    if (end === from) {
      throw this.error(`expected the type of '${name}' but found ${this.show()}`);
    }
    const type = text.slice(from, end).replace(/[ \t\r\n]+/g, ' ');
    this.reject(DtdSyntax.attributeProblem(type, '#IMPLIED', null));
    this.pos = end;
    return DtdSyntax.compact(type);
  }

  /** Only the first declaration counts, and an XML parser reports no other. */
  attributeDeclaration(element, name, type, use, value) {
    if (this.declareAttribute(element, name, type, value)) {
      this.send('attributeDecl', element, name, type, use, value);
    }
  }

  entityDeclaration() {
    this.needSpace('after <!ENTITY');
    const parameter = this.take('%');
    if (parameter) this.needSpace("after '%'");
    const name = (parameter ? '%' : '') + this.ncName('an entity name');
    this.declaring = name;
    this.needSpace(`after '${name}'`);
    const what = `the entity '${name}'`;
    if (this.peek() === QUOTE || this.peek() === 0x27) {
      const value = this.entityValue(name);
      this.endDeclaration(what);
      if (this.declareEntity(name, { value })) this.send('internalEntityDecl', name, value);
      return;
    }
    const [publicId, systemId] = this.externalId(false);
    if (systemId === null) {
      throw this.error(`expected the text of '${name}' or its identifiers but found ${this.show()}`);
    }
    const separated = this.skipSpace();
    if (!parameter && this.at('NDATA')) {
      if (!separated) throw this.error('expected whitespace before NDATA');
      this.pos += 5;
      this.needSpace('after NDATA');
      const notation = this.ncName('a notation name');
      this.endDeclaration(what);
      if (this.declareEntity(name, { unparsed: true })) {
        this.send('unparsedEntityDecl', name, publicId, systemId, notation);
      }
      return;
    }
    this.endDeclaration(what);
    if (this.declareEntity(name, {})) this.send('externalEntityDecl', name, publicId, systemId);
  }

  /**
   * Notes an entity: { value } if it has text of its own. Says whether to report it. Only the first
   * declaration counts. Apache Xerces leaves out some of the others, and the Java version with it, so
   * this does too.
   */
  declareEntity(name, entity) {
    const entities = name.startsWith('%') ? this.parameterEntities : this.generalEntities;
    const isNew = !entities.has(name);
    if (isNew) entities.set(name, entity);
    return isNew || name.startsWith('%') || entity.unparsed === true;
  }

  /** An entity's text, in which only references to characters are replaced yet. */
  entityValue(name) {
    const quote = this.text[this.pos++];
    let value = '';
    let from = this.pos;
    const flush = () => {
      const found = this.text.slice(from, this.pos);
      this.check(found, from);
      value += this.withoutReturns(found);
    };
    while (true) {
      const c = this.text[this.pos];
      if (c === undefined || c === quote) {
        flush();
        if (c === undefined) throw this.error(`the text of the entity '${name}' never closes`);
        this.pos++;
        return value;
      }
      if (c === '%') {
        throw this.error("'%' can't appear in an entity's text here. Write &#37;");
      }
      if (c === '&') {
        flush();
        from = this.pos++;
        const { character } = this.referenceName();
        if (this.text[from + 1] === '#') {
          value += character;
          from = this.pos;
        } // Any other stays as it is, but it has to look like one.
      } else {
        this.pos++;
      }
    }
  }

  notationDeclaration() {
    this.needSpace('after <!NOTATION');
    const name = this.ncName('a notation name');
    this.needSpace(`after '${name}'`);
    const [publicId, systemId] = this.externalId(true);
    this.reject(externalIdProblem(publicId, systemId, true, this.xml11));
    this.endDeclaration(`the notation '${name}'`);
    this.send('notationDecl', name, publicId, systemId);
  }

  /** Reads PUBLIC "…" "…" or SYSTEM "…", if one is here. A notation can have PUBLIC "…" alone. */
  externalId(notation) {
    let publicId = null;
    if (this.take('PUBLIC')) {
      this.needSpace('after PUBLIC');
      publicId = this.literal('the public identifier').replace(/[ \n\r]+/g, ' ').replace(/^ | $/g, '');
      const separated = this.skipSpace();
      if (notation && this.peek() !== QUOTE && this.peek() !== 0x27) return [publicId, null];
      if (!separated && (this.peek() === QUOTE || this.peek() === 0x27)) {
        throw this.error('expected whitespace after the public identifier');
      }
    } else if (this.take('SYSTEM')) {
      this.needSpace('after SYSTEM');
    } else {
      return [null, null];
    }
    const systemId = this.literal('the system identifier');
    this.reject(externalIdProblem(publicId, systemId, notation, this.xml11));
    return [publicId, systemId];
  }
}

// ------------------------------------------------------------------------------- Reading XON

const OLD_XML = 'the XML declaration is written <?xml version="1.0"?> in XON, not ';
const MISPLACED_XML = '<?xml goes before everything else, and only once';
const XML_COMMENT =
  'a comment is written /* text */ in XON, not <!-- text -->. Only a DOCTYPE has those';
const OLD_DECLARATIONS = {
  element: 'ELEMENT', attribute: 'ATTLIST', entity: 'ENTITY', notation: 'NOTATION',
};

/** The same with what only XON says about a DOCTYPE, which is mostly how to write it. */
export class XonDoctypeReader extends DoctypeReader {
  subset() {
    this.inSubset = true;
    super.subset();
    this.inSubset = false;
  }

  /** Says how something from outside a DOCTYPE, or from before version 0.5, is written in it. */
  markup() {
    const c = this.text[this.pos];
    if (c === '/' && (this.at('/*') || this.at('//'))) {
      throw this.error('a comment in a DOCTYPE is written <!-- text -->, as in XML, not /* text */');
    }
    if (c === '?') throw this.oldInstruction();
    if (c === '!') throw this.oldDeclaration();
    if (c === '&') {
      throw this.error("a reference among the declarations is to a parameter entity, like %name;");
    }
    super.markup();
  }

  xmlInstruction() {
    if (this.inputs.length > 0) super.xmlInstruction();
    else this.instruction();
  }

  /** Unlike an XML parser, this reports every declaration, as each may be there to be kept. */
  attributeDeclaration(element, name, type, use, value) {
    this.declareAttribute(element, name, type, value);
    this.send('attributeDecl', element, name, type, use, value);
  }

  declareEntity(name, entity) {
    super.declareEntity(name, entity);
    return true;
  }

  lostReference(name) {
    throw this.error(`the entity '${name}' is not declared here, so an attribute can't use it`);
  }

  /** The mistake of writing a declaration as before version 0.5, with only an exclamation mark. */
  oldDeclaration() {
    const keyword = this.wordAfterMark();
    return this.error(oldDeclarationProblem(keyword)
      ?? "expected a declaration or ']' in the DOCTYPE but found '!'");
  }

  /** The mistake of writing an instruction as before version 0.5, with only a question mark. */
  oldInstruction() {
    return this.error(this.wordAfterMark() === 'xml' ? OLD_XML + '?xml'
      : 'an instruction is written <?target data?> in XON, not ?target "data"');
  }

  /** The name after a character that is out of place, if there is one. */
  wordAfterMark() {
    const start = this.pos;
    this.pos++;
    const c = this.text.codePointAt(this.pos);
    const word = c !== undefined && isNameStart(c) ? this.nameHere() : '';
    this.pos = start;
    return word;
  }
}

/** Says how a declaration from before version 0.5 is written now, or gives null if it is none. */
export const oldDeclarationProblem = (keyword) => (Object.hasOwn(OLD_DECLARATIONS, keyword)
  ? `a declaration is written <!${OLD_DECLARATIONS[keyword]} ...> in XON, as in XML, not !${keyword}`
  : null);

const [OPEN, CLOSE, BACKSLASH] = ['[', ']', '\\'].map(code);

class XonReader extends XonDoctypeReader {
  constructor(text, handler, layout, evidence = null) {
    super(text, handler);
    this.layout = layout;
    this.evidence = evidence;
    this.lineStart = 0;
    this.space = ''; // the whitespace in front of the next node, once that has been read
    this.spaceSkipped = false;
    this.attributeSpaces = [];
    // The name of the next element. Attributes end at a name with no = behind it, so by then that
    // much of the next element has been read.
    this.nextElement = null;
    this.headerEnd = 0;
    this.bareEnd = null; // where the element ended that is being reported, if it has no brackets
    this.first = true;
    this.seenRoot = false;
    this.seenDoctype = false;
  }

  /** An element with no brackets ended before the reader could tell. */
  located() {
    return this.bareEnd ?? this.offset();
  }

  document() {
    this.send('setDocumentLocator', this.locator);
    this.send('startDocument');
    if (this.peek() === 0xfeff) this.lineStart = ++this.pos;
    while (this.item()) this.first = false;
    this.send('endDocument');
  }

  next() {
    const c = this.peek();
    if (c === END) return END;
    this.pos++;
    if (c === 0x0a || (c === 0x0d && this.peek() !== 0x0a)) this.lineStart = this.pos;
    return c;
  }

  whitespace() {
    const start = this.pos;
    while (isSpace(this.peek())) this.next();
    return this.text.slice(start, this.pos);
  }

  atName() {
    const c = this.text.codePointAt(this.pos);
    return c !== undefined && isNameStart(c);
  }

  /** Skips and reports the whitespace between two nodes. */
  gap() {
    if (!this.spaceSkipped) this.space = this.whitespace();
    this.spaceSkipped = false;
    this.bareEnd = null;
    if (this.layout) this.send('ignorableWhitespace', this.space);
  }

  /** Reads one item of the current child list, or of the document. False at its end. */
  item() {
    this.gap();
    const c = this.peek();
    const shown = this.text[this.pos];
    const parent = this.open[this.open.length - 1];
    if (this.nextElement || shown === '&' || this.atComment() || this.at('<?')
      || this.at('<!DOCTYPE') || this.atName()) {
      if (parent) this.evidence?.child(parent.indent, this.space, parent.startsLine);
      this.node(shown);
      return true;
    }
    if (shown === '{' || shown === '}') {
      throw this.error('XON has no curly braces. An element is its name, its attributes, and then'
        + ' its children in [ ]');
    }
    if (shown === '#') throw this.error("a comment is written /* text */ in XON, not with a '#'");
    if (shown === '?') throw this.oldInstruction();
    if (shown === '!') throw this.oldMarkup();
    if (this.at('<!--')) throw this.error(XML_COMMENT);
    if (shown === '=') {
      throw this.error("expected a node but found '='. Attributes go right after their element's"
        + ' name');
    }
    if (!parent) {
      if (c === END) {
        if (!this.seenRoot) throw this.error('the document has no element');
        return false;
      }
      throw this.error(c === QUOTE ? 'text is only allowed inside an element, in its [ ]'
        : `expected an element but found ${this.show()}`);
    }
    if (c === QUOTE) {
      const text = this.string();
      if (text !== '') {
        this.evidence?.child(parent.indent, this.space, false);
        this.send('characters', text);
      }
    } else if (c === CLOSE) {
      this.pos++;
      this.endElement();
    } else if (c === OPEN) {
      throw this.error("a '[' goes right after an element's name or attributes");
    } else if (c === END) {
      throw this.unclosed();
    } else if (shown === ',') {
      throw this.error('children are separated by whitespace, not commas');
    } else {
      throw this.error(`expected a child, text in quotes or ']' in '${parent.qName}' but found `
        + this.show());
    }
    return true;
  }

  node(shown) {
    if (this.nextElement) return this.element();
    switch (shown) {
      case '/': return this.comment();
      case '<': return this.at('<?') ? this.instruction() : this.doctype();
      case '&': return this.entityReference();
      default: return this.element();
    }
  }

  /** Whether a comment opens here. No name or other node has a slash. */
  atComment(offset = this.pos) {
    const { text } = this;
    return text[offset] === '/' && (text[offset + 1] === '*' || text[offset + 1] === '/');
  }

  comment() {
    const text = this.commentText();
    this.reject(commentProblem(text, this.xml11));
    this.send('comment', text);
  }

  commentText() {
    const start = this.pos;
    const toLineEnd = this.text[start + 1] === '/';
    const end = this.commentEnd(start);
    const stop = end < 0 ? this.text.length : toLineEnd ? end : end - 2;
    this.pos += 2;
    const result = this.raw(stop, !toLineEnd);
    if (end < 0) {
      throw this.error(`the comment that opened on line ${this.whereAt(start).line} never closes`);
    }
    if (!toLineEnd) {
      this.pos = end;
      return result;
    }
    // What stands after // means the same as between the marks with a space on each side.
    const trimmed = result.replace(/^[ \t]+|[ \t]+$/g, '');
    return trimmed === '' ? '' : ` ${trimmed} `;
  }

  /** The text of a comment or an instruction up to there, with a comment's escapes resolved. */
  raw(stop, escapes) {
    let result = '';
    while (this.pos < stop) {
      const c = this.next();
      if (c === 0x0d) {
        if (this.peek() === 0x0a) this.next();
        result += '\n';
        continue;
      }
      this.checkRaw(c);
      result += String.fromCharCode(c);
      if (isHigh(c)) {
        const low = this.next();
        if (!isLow(low)) throw this.error('half of a surrogate pair');
        result += String.fromCharCode(low);
      }
      if (c === 0x2a && escapes) { // In a star, backslashes and a slash, one backslash is an escape.
        let i = this.pos;
        while (this.text[i] === '\\') i++;
        if (i > this.pos && this.text[i] === '/') {
          result += this.text.slice(this.pos + 1, i);
          this.pos = i;
        }
      }
    }
    return result;
  }

  /** Where the comment that opens there ends, or -1 if it never closes. */
  commentEnd(offset) {
    if (this.text[offset + 1] === '*') {
      const close = this.text.indexOf('*/', offset + 2);
      return close < 0 ? -1 : close + 2;
    }
    const lineBreak = /[\r\n]/g;
    lineBreak.lastIndex = offset;
    return lineBreak.exec(this.text)?.index ?? this.text.length;
  }

  /** The first place from there on that is neither whitespace nor in a comment. */
  skipComments(offset) {
    while (true) {
      while (isSpace(this.text.charCodeAt(offset))) offset++;
      const end = this.atComment(offset) ? this.commentEnd(offset) : -1;
      if (end < 0) return offset;
      offset = end;
    }
  }

  /** Whether only comments keep the start of an element, or a declaration, from going on here. */
  isInsideStart() {
    if (!this.atComment()) return false;
    const offset = this.skipComments(this.pos);
    const c = this.text[offset];
    if (c === '[' || c === '{') return true;
    const end = this.nameEnd(offset);
    return end > offset && this.text[this.skipComments(end)] === '=';
  }

  /** Where the qualified name there ends, or the same place if there is none. */
  nameEnd(offset) {
    const ncNameEnd = (i) => {
      let c = this.text.codePointAt(i);
      if (c === undefined || !isNameStart(c)) return i;
      while (c !== undefined && isNamePart(c)) {
        i += c > 0xffff ? 2 : 1;
        c = this.text.codePointAt(i);
      }
      return i;
    };
    const end = ncNameEnd(offset);
    if (end === offset || this.text[end] !== ':') return end;
    const local = ncNameEnd(end + 1);
    return local > end + 1 ? local : end;
  }

  /** The whitespace inside the start of an element or in a declaration, where no comment can be. */
  inside() {
    const space = this.whitespace();
    if (this.atComment()) {
      throw this.error("a comment can't go inside an element's start or a declaration, because XML"
        + ' has no place for it there. Move it in front');
    }
    return space;
  }

  instruction() {
    const start = this.pos;
    this.pos += 2;
    const target = this.ncName('a processing instruction target');
    if (target === 'xml') {
      this.documentProperties();
      return;
    }
    if (this.whitespace() === '' && !this.at('?>')) {
      throw this.error(`expected whitespace or '?>' after '${target}' but found ${this.show()}`);
    }
    const end = this.text.indexOf('?>', this.pos);
    const data = this.raw(end < 0 ? this.text.length : end, false);
    if (end < 0) {
      throw this.error(
        `the instruction that opened on line ${this.whereAt(start).line} never closes`);
    }
    this.pos = end + 2;
    this.reject(instructionProblem(target, data, this.xml11));
    this.send('processingInstruction', target, data);
  }

  /** The mistake of writing the prolog as before version 0.5, with only an exclamation mark. */
  oldMarkup() {
    const keyword = this.wordAfterMark();
    return this.error(keyword === 'document' ? OLD_XML + '!document'
      : keyword === 'doctype' ? 'a DOCTYPE is written <!DOCTYPE ...> in XON, as in XML, not !doctype'
        : "expected an element but found '!'");
  }

  /** Reads a reference to an entity in another file. */
  entityReference() {
    const character = characterReference(this.text, this.pos, this.xml11);
    if (character !== null) {
      throw this.error(`${character.written} stands for a character, which goes in a string in XON:`
        + ` ${quoted(character.value, true)}`);
    }
    this.pos++;
    const name = this.ncName('an entity name');
    if (this.open.length === 0) {
      throw this.error('an entity reference is only allowed inside an element');
    }
    if (!this.take(';')) {
      throw this.error(`a reference to an entity is written &${name}; in XON, with the ';'`);
    }
    const entity = this.generalEntities.get(name);
    if (entity?.value !== undefined) {
      throw this.error(`the entity '${name}' has text of its own, and this format never expands`
        + ' entities. Write the text instead');
    }
    if (entity ? entity.unparsed : !this.undeclaredEntitiesAllowed) {
      throw this.error(entity ? `the entity '${name}' isn't text, so nothing can refer to it here`
        : `the entity '${name}' is not declared`);
    }
    this.send('skippedEntity', name);
  }

  doctype() {
    if (this.seenDoctype || this.seenRoot) {
      throw this.error(this.seenRoot
        ? 'the DOCTYPE goes before the root element' : 'a second DOCTYPE');
    }
    this.seenDoctype = true;
    const indent = this.indentAt(this.pos);
    this.doctypeIndent = this.lineStart + indent.length === this.pos ? indent : '';
    super.doctype();
    this.lineStart = Math.max(this.lineStart, ...['\n', '\r'].map(
      (c) => this.text.lastIndexOf(c, this.pos - 1) + 1));
  }

  attributeList(start, space) {
    if (!this.evidence || this.inputs.length > 0) return;
    const lineStart = Math.max(...['\n', '\r'].map((c) => this.text.lastIndexOf(c, start - 1) + 1));
    this.evidence.list(this.indentAt(start, lineStart), space);
  }

  betweenDeclarations() {
    const start = this.pos;
    super.betweenDeclarations();
    if (this.inputs.length > 0) return; // An entity's text has no place in the layout.
    const space = this.text.slice(start, this.pos);
    if (this.layout) this.send('ignorableWhitespace', space);
    if (this.peek() !== CLOSE) this.evidence?.child(this.doctypeIndent, space, false);
  }

  /** Reads what follows <?xml, which is attributes as in an element. */
  documentProperties() {
    if (!this.first || this.inSubset) throw this.error(MISPLACED_XML);
    const properties = this.options('<?xml', 'version', 'encoding', 'standalone');
    this.reject(documentProblem(...properties));
    this.xml11 = properties[0] === '1.1';
    this.standalone = properties[2] === 'yes';
    if (this.nextElement || !this.at('?>')) {
      throw this.error("expected '?>' after the attributes of <?xml but found "
        + (this.nextElement ? `'${this.nextElement.qName}'` : this.show()));
    }
    this.pos += 2;
    this.spaceSkipped = false;
    if (properties.some((p) => p !== null)) this.send('declaration', ...properties);
  }

  /** Reads attributes that can only have these names, and gives their values in this order. */
  options(what, ...allowed) {
    const values = allowed.map(() => null);
    const end = this.pos;
    for (const { name, value } of this.attributes(this.whitespace(), end)) {
      const i = allowed.indexOf(name);
      if (i < 0) throw this.error(`${what} has no '${name}'`);
      values[i] = value;
    }
    return values;
  }

  element() {
    if (this.open.length === 0 && this.seenRoot) {
      throw this.error('a document has only one root element');
    }
    this.seenRoot = true;
    const name = this.nextElement ?? this.name('an element name');
    this.nextElement = null;
    const { qName, start, lineStart, end } = name;
    const attributes = this.attributes(name.after, end);
    let indent = null;
    if (this.evidence) {
      indent = this.indentAt(start, lineStart);
      this.evidence.tag(qName, attributes, this.attributeSpaces, indent);
    }
    const block = this.opensBlock();
    this.startElement(qName, attributes, start, indent, indent?.length === start - lineStart);
    if (!block) this.endElement();
  }

  /** The whitespace that starts the line up to here. */
  indentAt(offset, lineStart = this.lineStart) {
    let i = lineStart;
    while (i < offset && isSpace(this.text.charCodeAt(i))) i++;
    return this.text.slice(lineStart, i);
  }

  /** A name, where it stands, and the whitespace after it. */
  name(what) {
    const start = this.pos;
    const { lineStart } = this;
    const qName = this.qName(what);
    const end = this.pos;
    return { qName, start, lineStart, end, after: this.whitespace() };
  }

  /**
   * Steps into the block after a header, if there is one, and otherwise leaves the whitespace that
   * has been read for the node that follows.
   */
  opensBlock() {
    if (this.nextElement || this.peek() !== OPEN) {
      this.bareEnd = this.headerEnd;
      return false;
    }
    this.pos++;
    this.spaceSkipped = false;
    return true;
  }

  /**
   * Reads name="value" pairs, and on until something can't be another. That may be the name of the
   * next element. It takes the whitespace after the name in front, and where that name ended.
   */
  attributes(before, end) {
    const attributes = [];
    const names = new Set();
    this.attributeSpaces = [];
    this.space = before;
    this.headerEnd = end;
    while (true) {
      if (this.isInsideStart()) this.inside();
      if (!this.atName()) break;
      const name = this.name('an attribute name');
      if (this.atComment() && this.text[this.skipComments(this.pos)] === '=') this.inside();
      if (this.peek() !== 0x3d) {
        this.nextElement = name;
        break;
      }
      this.pos++;
      this.inside();
      if (names.has(name.qName)) throw this.error(`the attribute '${name.qName}' appears twice`);
      names.add(name.qName);
      if (this.evidence) this.attributeSpaces.push(this.space);
      attributes.push({ name: name.qName, value: this.value() });
      this.headerEnd = this.pos;
      this.space = this.whitespace();
    }
    this.spaceSkipped = true;
    return attributes;
  }

  /** Reads a string that belongs to what is in front of it. Only text is a node by itself. */
  value() {
    const value = this.string();
    if (this.peek() === QUOTE || this.atName()) {
      throw this.error((this.peek() === QUOTE ? 'text' : 'a name')
        + ' needs whitespace between it and the value in front of it');
    }
    return value;
  }

  string() {
    if (this.peek() !== QUOTE) {
      throw this.error(`expected text in double quotes but found ${this.show()}`);
    }
    const { text } = this;
    const start = this.pos++;
    let result = '';
    let from = this.pos; // what comes from here on is not in the result yet
    while (this.pos < text.length) {
      const at = this.pos;
      const c = text.charCodeAt(this.pos++);
      if (c === QUOTE) return result + text.slice(from, at);
      if (c === BACKSLASH) {
        const escaped = this.escape();
        if (isLow(escaped)) throw this.error('half of a surrogate pair');
        result += text.slice(from, at) + String.fromCharCode(escaped);
        if (isHigh(escaped)) result += this.low();
        from = this.pos;
      } else if (c === 0x0a) {
        this.lineStart = this.pos;
      } else if (c === 0x0d) {
        // A raw line break is one \n however the file was saved, as in XML.
        if (this.peek() === 0x0a) this.pos++;
        this.lineStart = this.pos;
        result += text.slice(from, at) + '\n';
        from = this.pos;
      } else if (isHigh(c)) {
        result += text.slice(from, this.pos) + this.low();
        from = this.pos;
      } else {
        this.checkRaw(c);
      }
    }
    throw this.error(`the text that opened on line ${this.whereAt(start).line} never closes`);
  }

  /** The first half of a surrogate pair is left to whoever reads the other one. */
  checkRaw(c) {
    if (!isChar(c, false) && !isHigh(c)) {
      throw this.error(`the character ${hex(c)} ` + (this.xml11 && c !== 0 && c < 0x20
        ? 'has to be escaped' : "can't appear in XML"));
    }
  }

  /** The other half of a surrogate pair, which may be raw or escaped like the first. */
  low() {
    const c = this.next();
    const low = c === BACKSLASH ? this.escape() : c;
    if (!isLow(low)) throw this.error('half of a surrogate pair');
    return String.fromCharCode(low);
  }

  escape() {
    const shown = this.show();
    const c = this.next();
    switch (c === END ? '' : String.fromCharCode(c)) {
      case '"': case '\\': case '/': return c;
      case 'n': return 0x0a;
      case 'r': return 0x0d;
      case 't': return 0x09;
      case 'b': case 'f':
        if (!this.xml11) {
          throw this.error(`JSON's \\${String.fromCharCode(c)}`
            + " stands for a character that can't appear in XML 1.0");
        }
        return c === code('b') ? 0x08 : 0x0c;
      case 'u': {
        let value = 0;
        for (let i = 0; i < 4; i++) {
          const digit = this.peek() < 0x80 ? this.next() : END;
          if (digit === END || !/[0-9a-fA-F]/.test(String.fromCharCode(digit))) {
            throw this.error('\\u needs four hexadecimal digits');
          }
          value = value * 16 + parseInt(String.fromCharCode(digit), 16);
        }
        if (!isChar(value, this.xml11) && !isHigh(value) && !isLow(value)) {
          throw this.error(
            `the character ${hex(value)} can't appear in XML ${this.xml11 ? '1.1' : '1.0'}`);
        }
        return value;
      }
      default: throw this.error(`unknown escape: \\ followed by ${shown}`);
    }
  }
}

/**
 * Reads a document in XON and reports it to the handler. With layout off, the spacing between nodes
 * isn't reported.
 */
export function readXon(text, handler, { layout = true } = {}) {
  new XonReader(text, handler, layout).document();
}

// ------------------------------------------------------------------------------- Reading XML

/**
 * A parser for XML 1.0 and 1.1 with namespaces. It doesn't validate, and never loads anything: an
 * external entity is reported as skipped and an external DTD by its identifiers.
 *
 * It exists because Node has no XML parser, and the browser's gives a DOM, which has already lost
 * the declarations, the XML declaration and unexpanded entities.
 */
class XmlReader extends DoctypeReader {
  constructor(text, handler, encoding) {
    super(text, handler);
    this.encoding = encoding;
  }

  document() {
    this.send('setDocumentLocator', this.locator);
    this.send('startDocument');
    if (this.peek() === 0xfeff) this.pos++;
    this.xmlDeclaration();
    // Every kind of line break counts as one \n, before anything else looks at the text.
    const breaks = this.xml11 ? /\r[\n\u0085]?|[\u0085\u2028]/g : /\r\n?/g;
    const read = this.pos;
    this.text = this.whole = this.text.slice(0, read) + this.text.slice(read).replace(breaks, '\n');

    let seenDoctype = false;
    while (true) {
      this.skipSpace();
      if (this.at('<!--')) this.xmlComment();
      else if (this.at('<?')) this.xmlInstruction();
      else if (this.at('<!DOCTYPE')) {
        if (seenDoctype) throw this.error('a second DOCTYPE');
        seenDoctype = true;
        this.doctype();
      } else break;
    }
    if (this.peek() === END) throw this.error('the document has no element');
    if (this.peek() !== 0x3c) {
      throw this.error(`expected '<' but found ${this.show()}`);
    }
    this.pos++;
    this.tag();
    while (this.open.length > 0) this.content();
    while (true) {
      this.skipSpace();
      if (this.peek() === END) break;
      if (this.at('<!--')) this.xmlComment();
      else if (this.at('<?')) this.xmlInstruction();
      else if (this.at('<!DOCTYPE')) throw this.error('the DOCTYPE goes before the root element');
      else if (this.at('<')) throw this.error('a document has only one root element');
      else throw this.error('text is only allowed inside an element');
    }
    this.send('endDocument');
    return this.report;
  }

  xmlDeclaration() {
    let properties = [null, this.encoding, null];
    if (/^<\?xml[ \t\r\n]/.test(this.text.slice(this.pos, this.pos + 6))) {
      this.pos += 5;
      const read = {};
      for (const name of ['version', 'encoding', 'standalone']) {
        const start = this.pos;
        const separated = this.skipSpace();
        if (!this.at(name)) {
          this.pos = start;
          continue;
        }
        if (!separated) throw this.error('expected whitespace in the XML declaration');
        this.pos += name.length;
        this.skipSpace();
        this.expect('=', `after ${name}`);
        this.skipSpace();
        read[name] = this.literal(`the ${name}`);
      }
      this.skipSpace();
      if (!('version' in read)) throw this.error('the XML declaration starts with a version');
      this.expect('?>', 'at the end of the XML declaration');
      properties = [read.version, read.encoding ?? this.encoding, read.standalone ?? null];
      this.reject(documentProblem(...properties));
    }
    this.xml11 = properties[0] === '1.1';
    this.standalone = properties[2] === 'yes';
    if (properties.some((p) => p !== null)) this.send('declaration', ...properties);
  }

  // Inside the root element

  content() {
    const { text } = this;
    const start = this.pos;
    let i = start;
    let c = 0;
    for (; i < text.length; i++) {
      c = text.charCodeAt(i);
      if (c === 0x3c || c === 0x26) break;
      if (c === 0x5d && text.startsWith(']]>', i)) {
        this.pos = i;
        throw this.error("']]>' can't appear in text. Write ]]&gt;");
      }
    }
    if (i > start) {
      const found = text.slice(start, i);
      this.check(found, start);
      this.pos = i;
      this.send('characters', found);
    }
    if (i === text.length) {
      this.endOfInput();
      return;
    }
    if (this.take('&')) this.reference();
    else if (this.take('</')) this.endTag();
    else if (this.at('<!--')) this.xmlComment();
    else if (this.at('<?')) this.xmlInstruction();
    else if (this.take('<![CDATA[')) {
      this.report.cdataSections++;
      const text = this.until(']]>', 'CDATA section');
      if (text !== '') this.send('characters', text);
    } else {
      this.pos++;
      this.tag();
    }
  }

  endOfInput() {
    if (this.inputs.length === 0) throw this.unclosed();
    if (this.open.length !== this.depth) {
      throw this.error(`the entity '${this.entity}' ends inside an element that it opens`);
    }
    this.leave();
  }

  tag() {
    const start = this.offset() - 1;
    const qName = this.qName('an element name');
    const attributes = [];
    const names = new Set();
    while (true) {
      const separated = this.skipSpace();
      const c = this.text.codePointAt(this.pos);
      if (c === undefined || !isNameStart(c)) break;
      if (!separated) throw this.error('attributes need whitespace between them');
      const name = this.qName('an attribute name');
      this.skipSpace();
      this.expect('=', `after the attribute '${name}'`);
      this.skipSpace();
      if (names.has(name)) throw this.error(`the attribute '${name}' appears twice`);
      names.add(name);
      attributes.push({ name, value: this.attributeValue(name) });
    }
    const empty = this.take('/');
    if (!this.take('>')) {
      throw this.error(`expected ${empty ? '' : "an attribute, '/>' or "}'>' in '${qName}'`
        + ` but found ${this.show()}`);
    }
    this.startElement(qName, attributes, start, null);
    if (empty) this.endElement();
  }

  endTag() {
    const name = this.qName('an element name');
    const { qName, startOffset } = this.open[this.open.length - 1];
    if (this.open.length === this.depth) {
      throw this.error(`the entity '${this.entity}' closes an element that it doesn't open`);
    }
    if (name !== qName) {
      throw this.error(`</${name}> closes <${qName}>, which opened on line `
        + this.whereAt(startOffset).line);
    }
    this.skipSpace();
    this.expect('>', `in </${name}`);
    this.endElement();
  }

  reference() {
    const { character, name } = this.referenceName();
    if (character !== undefined) {
      this.send('characters', character);
      return;
    }
    const entity = this.generalEntities.get(name);
    if (entity === undefined ? !this.undeclaredEntitiesAllowed : entity.unparsed) {
      throw this.error(entity ? `the entity '${name}' isn't text, so nothing can refer to it here`
        : `the entity '${name}' is not declared`);
    }
    if (entity?.value === undefined) {
      this.send('skippedEntity', name);
    } else {
      this.report.expandedEntities.add(name);
      this.enter(name, entity.value);
    }
  }
}

/**
 * Reads XML, from a string or from the bytes of a file, and reports it to the handler.
 *
 * Returns what the events can't say: { cdataSections, characterReferences, expandedEntities,
 * lostReferences }. Only the last is a loss of information. It lists each entity that an attribute
 * uses and that only an unread external DTD can declare, as { name, line }.
 */
export function readXml(xml, handler) {
  const { text, encoding } = typeof xml === 'string' ? { text: xml, encoding: null } : decodeXml(xml);
  return new XmlReader(text, handler, encoding).document();
}

// ------------------------------------------------------------------------------------ Encodings

/**
 * The code points of an encoding's 256 bytes, -1 where it has none, or null if it isn't that kind
 * of encoding. Browsers take ISO-8859-1 to mean windows-1252, and some others likewise, so the
 * bytes from 80 to 9F are put right.
 */
function byteTable(encoding) {
  const name = encoding.toLowerCase();
  if (/^(us-ascii|ascii|iso646-us|ansi_x3\.4-1968)$/.test(name)) {
    return Array.from({ length: 256 }, (_, i) => (i < 0x80 ? i : -1));
  }
  let decoder;
  try {
    decoder = new TextDecoder(name);
  } catch {
    return null;
  }
  if (!/^(windows|iso-8859|koi8|ibm|x-mac|macintosh)/.test(decoder.encoding)) return null;
  const codes = Array.from(decoder.decode(Uint8Array.from({ length: 256 }, (_, i) => i)))
    .map((c) => (c === '\ufffd' ? -1 : c.codePointAt(0)));
  for (let i = 0x80; i < 0xa0; i++) {
    if (/^(iso|latin|l\d)/.test(name)) codes[i] = i;
    else if (codes[i] === i) codes[i] = -1;
  }
  return codes;
}

/**
 * A test for the characters that an encoding has, null if it has them all, or undefined if nobody
 * here knows it. The platform can only list them for encodings of one byte. For the others only
 * ASCII counts, and the rest become references, which is never wrong.
 */
function repertoire(encoding) {
  if (encoding === null || /^utf(-?8|-?16|-16le|-16be)$/i.test(encoding)) return null;
  const table = byteTable(encoding);
  if (!table) {
    try {
      new TextDecoder(encoding);
    } catch {
      return undefined;
    }
  }
  const known = new Set(table ?? Array.from({ length: 128 }, (_, i) => i));
  return (s) => Array.from(s).every((c) => known.has(c.codePointAt(0)));
}

const unwritable = (encoding) => new MarkupError(`the encoding ${encoding} can't be written here`);

/** Works out a file's encoding as XML says to. The encoding is only given if XML has to say it. */
export function decodeXml(bytes) {
  const [a, b] = bytes;
  const utf16 = (label, bom) => ({
    text: new TextDecoder(label, { fatal: true }).decode(bytes), encoding: bom ? 'UTF-16' : null,
  });
  try {
    if (a === 0xfe && b === 0xff) return utf16('utf-16be', true);
    if (a === 0xff && b === 0xfe) return utf16('utf-16le', true);
    if (a === 0 && b === 0x3c) return utf16('utf-16be', false);
    if (a === 0x3c && b === 0) return utf16('utf-16le', false);
    const start = String.fromCharCode(...bytes.subarray(0, 1024));
    const named = /^<\?xml[^>]*?[ \t\r\n]encoding[ \t\r\n]*=[ \t\r\n]*["']([^"']*)/.exec(start)?.[1];
    const table = named && byteTable(named);
    if (table) {
      if (bytes.some((byte) => table[byte] < 0)) throw new TypeError();
      const units = [];
      for (let i = 0; i < bytes.length; i += 8192) {
        units.push(String.fromCharCode(...Array.from(bytes.subarray(i, i + 8192), (n) => table[n])));
      }
      return { text: units.join(''), encoding: null };
    }
    let decoder;
    try {
      decoder = new TextDecoder(named ?? 'utf-8', { fatal: true, ignoreBOM: true });
    } catch {
      throw new MarkupError(`the encoding "${named}" isn't one that can be read here`, 1, 1);
    }
    return { text: decoder.decode(bytes), encoding: null };
  } catch (e) {
    if (e instanceof MarkupError) throw e;
    throw new MarkupError("the bytes here are not valid in the document's encoding", 1, 1);
  }
}

/** The text of an XON file. That is always UTF-8. An encoding it names is for its form as XML. */
export function decodeXon(bytes) {
  try {
    return new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes);
  } catch {
    throw new MarkupError("the bytes here are not valid in the document's encoding", 1, 1);
  }
}

/** The bytes of an XML file, in the encoding that the document names unless told otherwise. */
export function encodeXml(xml, encoding = null) {
  encoding ??= /^<\?xml[^>]*? encoding="([^"]*)"/.exec(xml)?.[1] ?? 'UTF-8';
  const name = encoding.toUpperCase();
  if (/^UTF-?8$/.test(name)) return new TextEncoder().encode(xml);
  if (/^UTF(-?16|-16BE|-16LE)$/.test(name)) {
    const text = name.endsWith('16') ? '\ufeff' + xml : xml;
    const view = new DataView(new ArrayBuffer(text.length * 2));
    for (let i = 0; i < text.length; i++) {
      view.setUint16(i * 2, text.charCodeAt(i), name === 'UTF-16LE');
    }
    return new Uint8Array(view.buffer);
  }
  if (repertoire(encoding) === undefined) throw unwritable(encoding);
  const table = byteTable(encoding) ?? Array.from({ length: 128 }, (_, i) => i);
  const bytes = new Map(table.map((c, i) => [c, i]));
  return Uint8Array.from(xml, (c) => bytes.get(c.codePointAt(0)));
}

// ------------------------------------------------------------------- What both writers share

/** Text that knows how the line it ends in begins. */
class LineOutput {
  constructor() {
    this.parts = [];
    this.indent = '';
    this.blank = true;
    this.column = 0;
  }

  write(s) {
    this.parts.push(s);
    const newline = Math.max(s.lastIndexOf('\n'), s.lastIndexOf('\r'));
    if (newline >= 0) {
      this.indent = '';
      this.blank = true;
      this.column = 0;
    }
    this.column += s.length - newline - 1;
    for (let i = newline + 1; this.blank && i < s.length; i++) {
      if (isSpace(s.charCodeAt(i))) this.indent += s[i];
      else this.blank = false;
    }
  }

  toString() {
    if (this.parts.length > 1) this.parts = [this.parts.join('')];
    return this.parts[0] ?? '';
  }
}

/**
 * Turns events into the calls a text writer needs: names settled, namespace declarations back among
 * the attributes, adjacent text joined, and anything XML can't hold refused. Attributes are written
 * in the order they come and never sorted.
 */
class Serializer {
  constructor({ style = DEFAULT_STYLE } = {}) {
    this.style = style;
    this.out = new LineOutput();
    this.open = [];
    this.scopes = new NamespaceScopes();
    this.mappings = new Map();
    this.text = '';
    this.externalEntities = new Set();
    this.internalEntities = new Set();
    this.insideEntities = 0; // how many parameter entities the declarations now come from
    this.defaults = new Set();
    this.undeclaredEntitiesAllowed = false;
    this.standalone = false;
    this.xml11 = false;
    this.locator = null;
    /** Whether XML can only hold the character as a reference. */
    this.refers = (c) => needsReference(c, this.xml11);
  }

  toString() {
    return this.out.toString();
  }

  error(message) {
    return new MarkupError(message, this.locator?.line, this.locator?.column);
  }

  reject(problem) {
    if (problem !== null) throw this.error(problem);
  }

  checked(name) {
    if (!isQName(name)) throw this.error(`'${name}' is not a namespaced XML name`);
    return name;
  }

  legal(value) {
    const illegal = (this.xml11 ? ILLEGAL_11 : ILLEGAL_10).exec(value);
    if (illegal) {
      throw this.error(`the character ${hex(illegal[0].codePointAt(0))} can't appear in XML `
        + (this.xml11 ? '1.1' : '1.0'));
    }
    return value;
  }

  setDocumentLocator(locator) {
    this.locator = locator;
  }

  startDocument() {}

  declaration(version, encoding, standalone) {
    this.reject(documentProblem(version, encoding, standalone));
    this.xml11 = version === '1.1';
    this.standalone = standalone === 'yes';
    this.writeDeclaration(version, encoding, standalone);
  }

  endDocument() {
    this.writeDocumentEnd();
  }

  startPrefixMapping(prefix, uri) {
    if (prefix !== 'xml') this.mappings.set(prefix, uri);
  }

  startElement(uri, localName, qName, attributes = []) {
    this.flushText(false);

    // A source reports declarations as mappings, as xmlns attributes, or as both.
    const declared = this.mappings;
    this.mappings = new Map();
    for (const a of attributes) {
      const prefix = declaredPrefix(a.qName);
      if (prefix !== null) declared.set(prefix, a.value);
    }
    for (const [prefix, bound] of declared) {
      if (!this.xml11 && prefix !== '' && bound === '') {
        throw this.error(`only XML 1.1 can undeclare the prefix '${prefix}'`);
      }
    }
    this.scopes.push(declared);

    const added = new Map();
    const name = this.nameFor(uri, localName, qName, false, declared, added);
    const written = new Set();
    const result = [];
    for (const a of attributes) {
      let attributeName = a.qName;
      if (a.specified === false && this.defaults.has(`${qName} ${attributeName}`)) {
        written.add(attributeName); // Its declaration is in the output and supplies it again.
        continue;
      }
      if (declaredPrefix(attributeName) === null) {
        attributeName = this.nameFor(a.uri, a.localName, attributeName, true, declared, added);
      }
      written.add(attributeName);
      result.push({ name: attributeName, value: this.legal(a.value) });
    }
    for (const [prefix, bound] of added) declared.set(prefix, bound);
    for (const [prefix, bound] of declared) {
      const attributeName = declarationOf(prefix);
      if (!written.has(attributeName)) {
        written.add(attributeName);
        result.push({ name: attributeName, value: bound });
      }
    }
    if (added.size > 0) {
      this.scopes.pop();
      this.scopes.push(declared);
    }
    this.open.push(name);
    this.writeStart(name, result);
  }

  /**
   * The name to write. Usually that is the qName as given, but a pipeline can build events with no
   * qName, or with a prefix nobody declared, and those get a declaration of their own.
   */
  nameFor(uri, localName, qName, isAttribute, declared, added) {
    if (!localName) return this.checked(qName); // The source doesn't process namespaces.
    uri ??= '';
    qName ??= '';
    const colon = qName.indexOf(':');
    const prefix = colon < 0 ? '' : qName.slice(0, colon);
    const bound = added.get(prefix) ?? this.scopes.uri(prefix);
    if (uri === '') {
      if (!isAttribute && bound !== '') added.set('', '');
      return this.checked(localName);
    }
    if (qName !== '' && uri === bound && !(isAttribute && prefix === '')) {
      return this.checked(qName);
    }
    let usable = this.scopes.prefix(uri);
    if (usable === undefined) {
      for (const [p, u] of added) if (p !== '' && u === uri) usable = p;
    }
    if (usable === undefined) {
      const free = !declared.has(prefix) && !added.has(prefix);
      usable = free && prefix !== '' ? prefix : this.unusedPrefix(added);
      added.set(usable, uri);
    }
    return this.checked(`${usable}:${localName}`);
  }

  unusedPrefix(added) {
    let i = 1;
    while (this.scopes.uri('ns' + i) !== undefined || added.has('ns' + i)) i++;
    return 'ns' + i;
  }

  endElement() {
    this.flushText(true);
    this.scopes.pop();
    this.writeEnd(this.open.pop());
  }

  characters(text) {
    this.text += text;
  }

  /** Whitespace that only separates nodes. It is no part of the document, so it is dropped. */
  ignorableWhitespace() {}

  comment(text) {
    this.flushText(false);
    this.reject(commentProblem(this.legal(text), this.xml11));
    this.write('writeComment', text);
  }

  processingInstruction(target, data) {
    this.flushText(false);
    const present = this.legal(data ?? '');
    this.reject(instructionProblem(target, present, this.xml11));
    this.write('writeInstruction', target, present);
  }

  skippedEntity(name) {
    if (name.startsWith('%')) {
      this.undeclaredEntitiesAllowed = !this.standalone;
    } else if (!this.externalEntities.has(name) && !this.undeclaredEntitiesAllowed) {
      throw this.error(`the reference &${name}; has no declaration in the output`);
    }
    this.flushText(false);
    this.write('writeEntity', name);
  }

  startDTD(name, publicId, systemId) {
    this.reject(externalIdProblem(publicId, systemId, false, this.xml11));
    this.undeclaredEntitiesAllowed = systemId !== null && !this.standalone;
    this.writeDoctypeStart(name, publicId, systemId);
  }

  endDTD() {
    this.writeDoctypeEnd();
  }

  /** A parameter entity is written as the reference that it was, and not what it stands for. */
  startEntity(name) {
    if (!name.startsWith('%') || !this.internalEntities.has(name)) return;
    this.write('writeEntity', name);
    this.insideEntities++;
  }

  endEntity(name) {
    if (name.startsWith('%') && this.insideEntities > 0) this.insideEntities--;
  }

  /** Writes something that a parameter entity may have brought. */
  write(method, ...details) {
    if (this.insideEntities === 0) this[method](...details);
  }

  elementDecl(name, model) {
    const compact = DtdSyntax.compact(model);
    this.reject(DtdSyntax.modelProblem(compact));
    this.write('writeElementDeclaration', this.checked(name), compact);
  }

  attributeDecl(element, name, type, use, value) {
    const compact = DtdSyntax.compact(type);
    this.reject(DtdSyntax.attributeProblem(compact, use, value));
    if (value !== null) {
      this.legal(value);
      this.defaults.add(`${element} ${name}`);
    }
    this.write('writeAttributeDeclaration', this.checked(element), this.checked(name), compact, use,
      value);
  }

  internalEntityDecl(name, value) {
    this.internalEntities.add(name);
    this.write('writeEntityDeclaration', name, this.legal(value), null, null, null);
  }

  externalEntityDecl(name, publicId, systemId) {
    this.reject(externalIdProblem(publicId, systemId, false, this.xml11));
    this.externalEntities.add(name);
    this.write('writeEntityDeclaration', name, null, publicId, systemId, null);
  }

  notationDecl(name, publicId, systemId) {
    this.reject(externalIdProblem(publicId, systemId, true, this.xml11));
    this.write('writeNotation', name, publicId, systemId);
  }

  unparsedEntityDecl(name, publicId, systemId, notation) {
    this.reject(externalIdProblem(publicId, systemId, false, this.xml11));
    this.write('writeEntityDeclaration', name, null, publicId, systemId, notation);
  }

  flushText(lastChild) {
    if (this.text !== '') {
      const joined = this.legal(this.text);
      this.text = '';
      this.writeText(joined, lastChild);
    }
  }

  /** What goes between attributes that get a line each. */
  attributeBreak(indent) {
    const { hanging, attributeIndent } = this.style;
    return '\n' + indent
      + (hanging ? ' '.repeat(this.out.column + 1 - indent.length) : attributeIndent);
  }
}

// ------------------------------------------------------------------------- Writing a DOCTYPE

// Both formats write declarations alike. In these, refers(c) says whether a character has to be
// written as a reference.

const elementMarkup = (name, model) => `<!ELEMENT ${name} ${model}>`;

const attributeMarkup = (name, type, use, value, refers) => `${name} ${type}`
  + (use === null ? '' : ` ${use}`) + (value === null ? '' : ` ${defaultMarkup(value, refers)}`);

const entityMarkup = (name, value, publicId, systemId, notation, refers) => '<!ENTITY '
  + (name.startsWith('%') ? `% ${name.slice(1)}` : name)
  + (value === null ? externalIdMarkup(publicId, systemId) : ` ${entityTextMarkup(value, refers)}`)
  + (notation === null ? '>' : ` NDATA ${notation}>`);

const notationMarkup = (name, publicId, systemId) =>
  `<!NOTATION ${name}${externalIdMarkup(publicId, systemId)}>`;

export function externalIdMarkup(publicId, systemId) {
  const start = publicId !== null ? ` PUBLIC "${publicId}"` : systemId !== null ? ' SYSTEM' : '';
  if (systemId === null) return start;
  const quote = systemId.includes('"') ? "'" : '"';
  return `${start} ${quote}${systemId}${quote}`;
}

/** The declaration that an event tells of, which is its name and its details. */
export function declarationMarkup([event, name, ...details], xml11 = false) {
  const refers = (c) => needsReference(c, xml11);
  switch (event) {
    case 'elementDecl': return elementMarkup(name, ...details);
    case 'attributeDecl': return `<!ATTLIST ${name} ${attributeMarkup(...details, refers)}>`;
    case 'internalEntityDecl': return entityMarkup(name, details[0], null, null, null, refers);
    case 'externalEntityDecl': return entityMarkup(name, null, ...details, null, refers);
    case 'unparsedEntityDecl': return entityMarkup(name, null, ...details, refers);
    default: return notationMarkup(name, ...details);
  }
}

const DEFAULT_ESCAPES = { '&': '&amp;', '<': '&lt;', '"': '&quot;', '\n': '&#10;', '\t': '&#9;' };

const defaultMarkup = (value, refers) => inQuotes(value, (c) => DEFAULT_ESCAPES[c], refers);

/**
 * An entity's text is parsed where the entity is used, so what looks like a reference to another stays
 * one. Any other & would be a mistake there, unless it is a reference itself.
 */
const entityTextMarkup = (value, refers) => inQuotes(value, (c, i) => {
  if (c === '&') {
    const end = value.indexOf(';', i);
    return end > 0 && isNcName(value.slice(i + 1, end)) ? c : '&#38;';
  }
  return c === '%' ? '&#37;' : c === '"' ? '&#34;' : undefined;
}, refers);

/** Puts a value in the quotes that need fewer escapes. */
function inQuotes(value, escape, refers) {
  const quote = value.includes('"') && !value.includes("'") ? "'" : '"';
  let written = '';
  let i = 0;
  for (const c of value) {
    const escaped = quote === c || c !== '"' ? escape(c, i) : c;
    written += escaped ?? (refers(c) ? `&#${c.codePointAt(0)};` : c);
    i += c.length;
  }
  return quote + written + quote;
}

// ------------------------------------------------------------------------------- Writing XON

/** Line breaks and tabs are legal as they are, so they are escaped only to be seen. */
export function quoted(value, showLines) {
  return '"' + value.replace(/["\\\u0000-\u001f]/g, (c) => {
    switch (c) {
      case '"': return '\\"';
      case '\\': return '\\\\';
      case '\r': return '\\r';
      case '\n': return showLines ? '\\n' : c;
      case '\t': return showLines ? '\\t' : c;
      default: return '\\u' + c.charCodeAt(0).toString(16).padStart(4, '0');
    }
  }) + '"';
}

const present = (options) => Object.entries(options).filter(([, value]) => value !== null)
  .map(([name, value]) => ({ name, value }));

/** What can't stand right against what: a name or a value against a name, a value against text. */
const [NAME, VALUE, TEXT, OTHER] = ['name', 'value', 'text', 'other'];

/**
 * A handler that writes XON. toString() gives the result.
 *
 * Whitespace between nodes comes from ignorableWhitespace events when the source sends them, even
 * empty ones, and is written exactly as it came. Where no event came, because the source was XML or
 * a filter added a node, the writer copies the spacing in front of the node before, or starts a
 * layout of its own: a line for each child, except in an element that starts with text. Text that
 * is only whitespace, as indentation from XML is, goes at the end of the line before. The spacing
 * between a name, its attributes and the bracket has no event, so that always follows the style.
 *
 * With fresh set, it lays the document out afresh, and of the spacing in those events it keeps only
 * that there was a blank line between two nodes.
 *
 * An empty element has no brackets, so text after one looks at a glance as if it belonged to it. The
 * writer's own layout therefore starts a line for text that follows an empty element or a comment,
 * unless that text is a line break that indents the XML.
 */
export class XonWriter extends Serializer {
  constructor(options = {}) {
    super(options);
    this.minified = options.minified ?? false;
    this.fresh = options.fresh ?? false;
    this.nodes = [];
    this.first = true;
    this.last = OTHER;
    this.reportedGap = null;
    this.blankBefore = false; // whether a blank line goes in front of the next node
    this.blankBeforeText = false; // and in front of the text that isn't written yet
    this.inDoctype = false;
    this.attributesOf = null; // the element whose <!ATTLIST> is still open
    this.attributesIndent = '';
    this.firstAttribute = null;
  }

  /** When a filter has removed the node between two of these, the later one stands. */
  ignorableWhitespace(space) {
    if (this.fresh) {
      if (hasBlankLine(space)) this.blankLine();
    } else if (!this.minified && isBlank(space)) {
      this.flushText(false);
      this.endAttributes();
      this.reportedGap = space;
    }
  }

  /** Asks for a blank line in front of the next node, if that has another node in front of it. */
  blankLine() {
    if (this.minified) return;
    this.endAttributes();
    this.blankBefore = true;
  }

  characters(text) {
    if (text === '') return;
    if (this.text === '') this.blankBeforeText = this.blankBefore;
    this.blankBefore = false; // Strings side by side are one text.
    super.characters(text);
  }

  writeDocumentEnd() {
    this.out.write(this.gap(this.minified ? '' : '\n'));
  }

  writeDeclaration(version, encoding, standalone) {
    this.beginChild('node', OTHER);
    this.start('<?xml', present({ version, encoding, standalone }), false);
    this.out.write('?>');
    this.last = OTHER;
  }

  writeStart(name, attributes) {
    this.beginChild('node', NAME);
    // XML lets a name start with U+FEFF, which at the start of a file is a byte order mark.
    if (name[0] === '\ufeff' && this.out.toString() === '') this.out.write('\n');
    this.nodes.push(
      this.start(name, attributes, !this.minified && wraps(this.style, name, attributes)));
  }

  writeEnd() {
    this.close(this.nodes.pop());
  }

  writeText(text) {
    const blank = isBlank(text);
    const inPlace = blank
      && (text.includes('\n') || !this.nodes[this.nodes.length - 1].afterBareNode);
    this.beginChild(inPlace ? 'blank' : 'text', TEXT, this.blankBeforeText);
    this.out.write(quoted(text, blank && !this.minified));
    this.last = TEXT;
  }

  writeComment(text) {
    this.beginChild('node', OTHER);
    // A star, any number of backslashes and a slash would end it, or be taken for an escape.
    this.out.write(this.inDoctype ? `<!--${text}-->`
      : `/*${text.replace(/\*(\\*)\//g, '*$1\\/')}*/`);
    this.last = OTHER;
    this.ended(true);
  }

  writeInstruction(target, data) {
    this.beginChild('node', OTHER);
    this.out.write(`<?${target}${data === '' ? '' : ' ' + data}?>`);
    this.last = OTHER;
  }

  writeEntity(name) {
    this.beginChild(name.startsWith('%') ? 'node' : 'reference', OTHER);
    this.out.write(name.startsWith('%') ? `${name};` : `&${name};`);
    this.last = OTHER;
  }

  writeDoctypeStart(name, publicId, systemId) {
    this.beginChild('node', OTHER);
    const node = this.start(`<!DOCTYPE ${name}${externalIdMarkup(publicId, systemId)}`, [], false);
    this.nodes.push({ ...node, end: ']>', emptyEnd: '>' });
    this.inDoctype = true;
  }

  writeDoctypeEnd() {
    this.endAttributes();
    this.close(this.nodes.pop());
    this.last = OTHER;
    this.inDoctype = false;
  }

  writeElementDeclaration(name, model) {
    this.writeDeclarationMarkup(elementMarkup(name, model));
  }

  /**
   * The attributes of one element that come one after the other share a declaration, with a line for
   * each if there are more than one. The first waits until it is clear which it is.
   */
  writeAttributeDeclaration(element, name, type, use, value) {
    const attribute = attributeMarkup(name, type, use, value, this.refers);
    if (this.attributesOf !== element) {
      this.writeDeclarationMarkup(`<!ATTLIST ${element}`);
      this.attributesOf = element;
      this.attributesIndent = this.out.indent;
      this.firstAttribute = attribute;
      return;
    }
    const between = this.minified ? ' ' : `\n${this.attributesIndent}${this.style.listIndent ?? this.style.indent}`;
    if (this.firstAttribute !== null) this.out.write(between + this.firstAttribute);
    this.firstAttribute = null;
    this.out.write(between + attribute);
  }

  endAttributes() {
    if (this.attributesOf === null) return;
    this.out.write(`${this.firstAttribute === null ? '' : ' ' + this.firstAttribute}>`);
    this.attributesOf = null;
  }

  writeEntityDeclaration(name, value, publicId, systemId, notation) {
    this.writeDeclarationMarkup(
      entityMarkup(name, value, publicId, systemId, notation, this.refers));
  }

  writeNotation(name, publicId, systemId) {
    this.writeDeclarationMarkup(notationMarkup(name, publicId, systemId));
  }

  writeDeclarationMarkup(markup) {
    this.beginChild('node', OTHER);
    this.out.write(markup);
    this.last = OTHER;
    this.ended(true);
  }

  /** Notes how the node ended that its parent has to put something after. */
  ended(bare) {
    const parent = this.nodes[this.nodes.length - 1];
    if (parent) parent.afterBareNode = bare;
  }

  start(name, attributes, wrap) {
    const { out } = this;
    const startsLine = out.blank;
    const { indent } = out;
    out.write(name);
    const between = wrap ? this.attributeBreak(indent) : ' ';
    attributes.forEach((a, i) => {
      out.write((i === 0 && this.style.hanging ? ' ' : between)
        + a.name + '=' + quoted(a.value, !this.minified));
    });
    this.last = attributes.length === 0 ? NAME : VALUE;
    return {
      indent,
      startsLine,
      wrapped: wrap && !this.style.hanging, // The children need lines of their own too.
      hasChildren: false,
      afterBareNode: false, // whether the last child ended without a bracket
      lastGap: null, // the space before the last child other than whitespace
    };
  }

  close(node) {
    if (node.hasChildren) {
      const own = node.wrapped || (node.startsLine && node.lastGap?.includes('\n'))
        ? '\n' + node.indent : ' ';
      this.out.write(this.gap(this.minified ? '' : own) + (node.end ?? ']'));
      this.last = OTHER;
    } else {
      if (node.emptyEnd) this.out.write(node.emptyEnd);
      this.reportedGap = null; // It was inside an empty pair of brackets, which isn't written.
    }
    this.ended(!node.hasChildren);
    this.blankBefore = false;
  }

  /** Writes the space in front of a child, and the bracket before the first. */
  beginChild(kind, token, blankLine = this.blankBefore) {
    this.endAttributes();
    if (kind !== 'text' && kind !== 'blank') this.blankBefore = false;
    const parent = this.nodes[this.nodes.length - 1];
    if (!parent) {
      const gap = this.apart(this.gap(this.first || this.minified ? '' : '\n'), token);
      this.out.write(blankLine && !this.first ? '\n' + gap : gap);
      this.first = false;
      return;
    }
    if (!parent.hasChildren) {
      this.out.write(this.minified ? '[' : ' [');
      this.last = OTHER;
    }
    let gap = this.apart(this.gap(this.minified ? '' : this.ownGap(parent, kind)), token);
    const apart = blankLine && parent.hasChildren;
    if (apart && !gap.includes('\n')) gap = '\n' + parent.indent + this.style.indent;
    parent.hasChildren = true;
    parent.afterBareNode = false;
    if (kind !== 'blank') parent.lastGap = gap;
    this.out.write(apart ? '\n' + gap : gap);
  }

  /** The space itself, or one character where nothing at all would run two tokens together. */
  apart(gap, token) {
    const needed = token === NAME ? this.last === NAME || this.last === VALUE
      : token === TEXT && this.last === VALUE;
    return gap === '' && needed ? ' ' : gap;
  }

  ownGap(parent, kind) {
    if (kind === 'blank') return ' ';
    const line = '\n' + parent.indent + this.style.indent;
    if (parent.lastGap !== null) { // Copy the indentation, but no blank lines.
      const last = parent.lastGap;
      const start = last.lastIndexOf('\n');
      if (start < 0 && kind === 'text' && parent.afterBareNode) return line;
      return start <= 0 ? last : (last[start - 1] === '\r' ? '\r' : '') + last.slice(start);
    }
    return parent.wrapped || (parent.startsLine && kind === 'node') ? line : ' ';
  }

  gap(own) {
    const gap = this.reportedGap ?? own;
    this.reportedGap = null;
    return gap;
  }
}

// ------------------------------------------------------------------------------- Writing XML

/**
 * A handler that writes XML. toString() gives the text, and encodeXml() turns that into the bytes
 * of a file. A character that the document's encoding lacks becomes a reference.
 */
export class XmlWriter extends Serializer {
  constructor(options = {}) {
    super(options);
    this.tagOpen = false;
    this.doctype = null;
    this.has = null;
    this.encoding = null;
    this.refers = (c) => needsReference(c, this.xml11) || Boolean(this.has && !this.has(c));
  }

  writeDocumentEnd() {}

  writeDeclaration(version, encoding, standalone) {
    this.encoding = encoding;
    this.has = repertoire(encoding);
    if (this.has === undefined) throw this.error(unwritable(encoding).message);
    if (version !== null) {
      this.out.write(`<?xml version="${version}"`
        + (encoding === null ? '' : ` encoding="${encoding}"`)
        + (standalone === null ? '' : ` standalone="${standalone}"`) + '?>\n');
    }
  }

  writeStart(name, attributes) {
    this.closeTag();
    const { indent } = this.out;
    this.raw('<' + name);
    const between = wraps(this.style, name, attributes) ? this.attributeBreak(indent) : ' ';
    attributes.forEach((a, i) => {
      this.raw((i === 0 && this.style.hanging ? ' ' : between) + a.name);
      this.out.write(`="${this.escaped(a.value, true)}"`);
    });
    this.tagOpen = true;
  }

  writeEnd(name) {
    this.out.write(this.tagOpen ? '/>' : `</${name}>`);
    this.tagOpen = false;
    this.endOfNode();
  }

  writeText(text) {
    this.closeTag();
    this.out.write(this.escaped(text, false));
  }

  writeComment(text) {
    this.beginNode();
    this.raw(`<!--${text}-->`);
    this.endOfNode();
  }

  writeInstruction(target, data) {
    this.beginNode();
    this.raw(`<?${target}${data === '' ? '' : ' ' + data}?>`);
    this.endOfNode();
  }

  writeDoctypeStart(name, publicId, systemId) {
    this.raw(`<!DOCTYPE ${name}${externalIdMarkup(publicId, systemId)}`);
    this.doctype = 'started';
  }

  writeDoctypeEnd() {
    this.out.write(this.doctype === 'subset' ? ']>\n' : '>\n');
    this.doctype = null;
  }

  writeElementDeclaration(name, model) {
    this.beginNode();
    this.raw(elementMarkup(name, model) + '\n');
  }

  writeAttributeDeclaration(element, name, type, use, value) {
    this.beginNode();
    this.raw(`<!ATTLIST ${element} ${attributeMarkup(name, type, use, value, this.refers)}>\n`);
  }

  writeEntityDeclaration(name, value, publicId, systemId, notation) {
    this.beginNode();
    this.raw(entityMarkup(name, value, publicId, systemId, notation, this.refers) + '\n');
  }

  writeNotation(name, publicId, systemId) {
    this.beginNode();
    this.raw(notationMarkup(name, publicId, systemId) + '\n');
  }

  writeEntity(name) {
    this.beginNode();
    this.raw(name.startsWith('%') ? name + ';\n' : `&${name};`);
  }

  /** Closes a start tag, or opens the list of declarations, if this is the first thing inside. */
  beginNode() {
    this.closeTag();
    if (this.doctype === 'started') {
      this.out.write(' [\n');
      this.doctype = 'subset';
    }
  }

  closeTag() {
    if (this.tagOpen) this.out.write('>');
    this.tagOpen = false;
  }

  /** Outside the root element a line break is not data, so it is free to use. */
  endOfNode() {
    if (this.open.length === 0) this.out.write('\n');
  }

  /** Writes markup, where XML has no way to refer to a character that the encoding lacks. */
  raw(markup) {
    if (this.has && !this.has(markup)) {
      throw this.error(`the encoding ${this.encoding} can't hold all of ${markup.trim()}`);
    }
    this.out.write(markup);
  }

  escaped(value, attribute) {
    return value.replace(this.special(), (c, offset) => {
      switch (c) {
        case '&': return '&amp;';
        case '<': return '&lt;';
        case '>': return !attribute && value[offset - 1] === ']' ? '&gt;' : c;
        case '"': return attribute ? '&quot;' : c;
        case '\n': return attribute ? '&#10;' : c;
        case '\t': return attribute ? '&#9;' : c;
        default: return this.character(c);
      }
    });
  }

  /** The characters worth a look. All of them, when the encoding may lack some. */
  special() {
    return this.has ? /[^]/gu
      : this.xml11 ? /[\u0001-\u001f\u007f-\u009f\u2028&<>"%]/g : /[\t\n\r&<>"%]/g;
  }

  /** One character, or a reference to it. */
  character(c) {
    return this.refers(c) ? `&#${c.codePointAt(0)};` : c;
  }
}

// ------------------------------------------------------------------------------- Indentation

/**
 * A handler in front of a writer that drops the whitespace that only indents an XML document, or
 * adds it.
 *
 * XML can't say which whitespace is indentation, so dropping it is a guess: a run of whitespace goes
 * when it holds a line break and its element has child nodes but no other text. Anything under
 * xml:space="preserve" stays. The guess needs the whole element, so this holds the document in
 * memory until it ends. Afterwards, dropped says how many runs went.
 *
 * Blank lines between nodes stay, as people use them to group things: from the whitespace it drops,
 * and from the spacing that XON reports, to the whitespace it adds or the writer's own layout.
 */
export class Indentation {
  constructor(target, mode) {
    this.target = target;
    this.mode = mode;
    this.dropped = 0;
    this.events = [];
    this.open = [];
    this.mappings = [];
    this.text = '';
    this.blankLine = false;
    this.inDtd = false;
    // Whatever belongs to the prolog goes straight through.
    for (const event of ['setDocumentLocator', 'startDocument', 'declaration', 'elementDecl',
      'attributeDecl', 'internalEntityDecl', 'externalEntityDecl', 'notationDecl',
      'unparsedEntityDecl', 'startEntity', 'endEntity']) {
      this[event] = (...details) => target[event]?.(...details);
    }
  }

  record(kind, parent, self, ...calls) {
    this.events.push({ kind, parent, self, calls, blankLine: this.blankLine });
    this.blankLine = false;
  }

  replay() {
    for (const { calls } of this.events) this.play(calls);
    this.events = [];
  }

  play(calls) {
    for (const [event, ...details] of calls) this.target[event]?.(...details);
  }

  startPrefixMapping(prefix, uri) {
    this.mappings.push(['startPrefixMapping', prefix, uri]);
  }

  startElement(uri, localName, qName, attributes = []) {
    this.flushText();
    const parent = this.parentOfNode();
    const space = attributes.find((a) =>
      a.qName === 'xml:space' || (a.uri === XML_NS && a.localName === 'space'))?.value;
    const self = {
      preserve: space === undefined ? parent?.preserve ?? false : space === 'preserve',
      hasText: false,
      hasNodes: false,
    };
    this.record('start', parent, self,
      ...this.mappings, ['startElement', uri, localName, qName, attributes]);
    this.mappings = [];
    this.open.push(self);
  }

  endElement(uri, localName, qName) {
    this.flushText();
    const self = this.open.pop();
    this.record('end', this.open[this.open.length - 1], self, ['endElement', uri, localName, qName]);
  }

  characters(text) {
    this.text += text;
  }

  /** This is indentation already. The document's own is being replaced, all but its blank lines. */
  ignorableWhitespace(space) {
    this.blankLine ||= hasBlankLine(space);
  }

  flushText() {
    if (this.text === '') return;
    const { text } = this;
    this.text = '';
    const blank = text.includes('\n') && isBlank(text);
    const parent = this.open[this.open.length - 1];
    if (!blank) parent.hasText = true;
    if (blank) this.blankLine ||= hasBlankLine(text);
    this.record(blank ? 'blank' : 'other', parent, null, ['characters', text]);
  }

  node(...call) {
    if (this.inDtd) {
      this.play([call]);
      return;
    }
    this.flushText();
    this.record('node', this.parentOfNode(), null, call);
  }

  comment(text) {
    this.node('comment', text);
  }

  processingInstruction(target, data) {
    this.node('processingInstruction', target, data);
  }

  skippedEntity(name) {
    if (this.inDtd) {
      this.target.skippedEntity?.(name);
      return;
    }
    this.flushText();
    const parent = this.open[this.open.length - 1];
    parent.hasText = true;
    this.record('other', parent, null, ['skippedEntity', name]);
  }

  parentOfNode() {
    const parent = this.open[this.open.length - 1];
    if (parent) parent.hasNodes = true;
    return parent;
  }

  /** The prolog can hold comments before the DOCTYPE, so what was recorded so far goes first. */
  startDTD(name, publicId, systemId) {
    this.replay();
    this.inDtd = true;
    this.target.startDTD?.(name, publicId, systemId);
  }

  endDTD() {
    this.inDtd = false;
    this.target.endDTD?.();
  }

  endDocument() {
    const indentable = (e) => e !== undefined && e.hasNodes && !e.hasText && !e.preserve;
    const add = this.mode === 'add';
    let depth = 0;
    const indent = (apart) => this.target.characters?.(
      (apart ? '\n\n' : '\n') + this.target.style.indent.repeat(depth));
    let apart = false; // whether there was a blank line since the last node, in what is dropped
    let first = false; // whether the next node is the first in its element
    for (const { kind, parent, self, calls, blankLine } of this.events) {
      const inIndentable = indentable(parent);
      if (inIndentable) apart ||= blankLine;
      if (kind === 'blank' && inIndentable) {
        this.dropped++;
        continue;
      }
      if (kind === 'end') {
        depth--;
        if (add && indentable(self)) indent(false);
      } else if (add) {
        if (inIndentable) indent(apart && !first);
      } else if (apart) {
        this.target.blankLine?.();
      }
      apart = false;
      first = kind === 'start';
      if (kind === 'start') depth++;
      this.play(calls);
    }
    this.events = [];
    this.target.endDocument?.();
  }
}

// ------------------------------------------------------------------------- The browser's DOM

/**
 * A handler that builds a DOM. A DOM has no place for some of what a document says, and lost lists
 * that, as { what, names } with what one of "declaration", "declarations", "entities", "defaults"
 * and "layout".
 *
 * It needs a DOMImplementation, which in a browser is document.implementation.
 */
export class DomBuilder {
  constructor(implementation = globalThis.document?.implementation) {
    if (!implementation) throw new Error('a DOM needs a DOMImplementation, and there is none here');
    this.implementation = implementation;
    this.document = null;
    this.node = null;
    this.doctypeSent = false;
    this.losses = new Map();
  }

  get lost() {
    return Array.from(this.losses, ([what, names]) => ({ what, names }));
  }

  lose(what, name) {
    if (!this.losses.has(what)) this.losses.set(what, []);
    this.losses.get(what).push(name);
  }

  startDocument() {
    this.document = this.node = this.implementation.createDocument(null, null, null);
  }

  declaration(version, encoding, standalone) {
    for (const [name, value] of Object.entries({ version, encoding, standalone })) {
      if (value !== null) this.lose('declaration', name);
    }
  }

  startDTD(name, publicId, systemId) {
    this.inDtd = true;
    this.document.appendChild(
      this.implementation.createDocumentType(name, publicId ?? '', systemId ?? ''));
  }

  endDTD() {
    this.inDtd = false;
  }

  elementDecl(name) {
    this.lose('declarations', `element ${name}`);
  }

  attributeDecl(element, name) {
    this.lose('declarations', `attribute ${element} ${name}`);
  }

  internalEntityDecl(name) {
    this.lose('declarations', `entity ${name}`);
  }

  externalEntityDecl(name) {
    this.lose('declarations', `entity ${name}`);
  }

  unparsedEntityDecl(name) {
    this.lose('declarations', `entity ${name}`);
  }

  notationDecl(name) {
    this.lose('declarations', `notation ${name}`);
  }

  startElement(uri, localName, qName, attributes = []) {
    const element = this.document.createElementNS(uri || null, qName || localName);
    for (const a of attributes) {
      const namespace = declaredPrefix(a.qName) === null ? a.uri || null : XMLNS_NS;
      element.setAttributeNS(namespace, a.qName, a.value);
      if (a.specified === false) this.lose('defaults', `${qName} ${a.qName}`);
    }
    this.node.appendChild(element);
    this.node = element;
  }

  endElement() {
    this.node = this.node.parentNode;
  }

  characters(text) {
    const last = this.node.lastChild;
    if (last?.nodeType === 3) last.appendData(text);
    else this.node.appendChild(this.document.createTextNode(text));
  }

  ignorableWhitespace(space) {
    if (space !== '' && !this.losses.has('layout')) this.lose('layout', 'spacing between nodes');
  }

  comment(text) {
    if (this.inDtd) this.lose('declarations', 'a comment');
    else this.node.appendChild(this.document.createComment(text));
  }

  processingInstruction(target, data) {
    if (this.inDtd) this.lose('declarations', `instruction ${target}`);
    else this.node.appendChild(this.document.createProcessingInstruction(target, data));
  }

  skippedEntity(name) {
    this.lose(this.inDtd ? 'declarations' : 'entities', name);
  }
}

/** Reports a DOM node and everything in it to a handler, as a document. */
export function readDom(root, handler) {
  const send = (event, ...details) => handler[event]?.(...details);
  const scopes = new NamespaceScopes();

  const start = (element) => {
    // A script can make nodes in a namespace that no attribute declares, so that is made up for.
    const declared = new Map();
    const attributes = Array.from(element.attributes, (a) => {
      const isDeclaration = a.namespaceURI === XMLNS_NS;
      if (isDeclaration) declared.set(a.prefix ? a.localName : '', a.value);
      return {
        uri: isDeclaration ? '' : a.namespaceURI ?? '',
        localName: isDeclaration ? '' : a.localName,
        qName: a.name,
        type: 'CDATA',
        value: a.value,
        specified: true,
      };
    });
    scopes.push(declared);
    const missing = new Map();
    const need = (prefix, uri) => {
      if (scopes.uri(prefix) !== uri && !declared.has(prefix) && !missing.has(prefix)) {
        missing.set(prefix, uri);
      }
    };
    need(element.prefix ?? '', element.namespaceURI ?? '');
    for (const a of element.attributes) {
      if (a.prefix && a.namespaceURI !== XMLNS_NS) need(a.prefix, a.namespaceURI);
    }
    if (missing.size > 0) {
      scopes.pop();
      scopes.push(new Map([...declared, ...missing]));
    }
    for (const [prefix, uri] of [...declared, ...missing]) send('startPrefixMapping', prefix, uri);
    send('startElement', element.namespaceURI ?? '', element.localName, nameOf(element), attributes);
  };
  const nameOf = (element) => (element.prefix ? element.prefix + ':' : '') + element.localName;

  send('startDocument');
  let node = root;
  while (node) {
    switch (node.nodeType) {
      case 1: start(node); break;
      case 3: case 4: if (node.data !== '') send('characters', node.data); break;
      case 7: send('processingInstruction', node.target, node.data); break;
      case 8: send('comment', node.data); break;
      case 10:
        send('startDTD', node.name, node.publicId || null, node.systemId || null);
        send('endDTD');
        break;
      default: // A document or a fragment is only what is in it.
    }
    if (node.firstChild) {
      node = node.firstChild;
      continue;
    }
    while (true) {
      if (node.nodeType === 1) {
        send('endElement', node.namespaceURI ?? '', node.localName, nameOf(node));
        scopes.pop();
      }
      if (node === root) {
        node = null;
        break;
      }
      if (node.nextSibling) {
        node = node.nextSibling;
        break;
      }
      node = node.parentNode;
    }
  }
  send('endDocument');
}

// ------------------------------------------------------------------------- Whole conversions

/** The attributes option: "guess", "one-line", "own-lines", or a number of characters. */
function styleFor(attributes, guess) {
  if (attributes === 'guess') return guess;
  const width = { 'one-line': ONE_LINE, 'own-lines': OWN_LINES }[attributes] ?? Number(attributes);
  if (Number.isNaN(width)) throw new TypeError(`attributes can't be "${attributes}"`);
  return { ...guess, attributeWidth: width };
}

/**
 * XML to XON. The XML can be a string or the bytes of a file.
 *
 * tidy: drop the line breaks and spaces that only indent the XML.
 * minified: write no whitespace that the format doesn't need.
 * attributes: where a tag puts two or more of them: "guess" (as the input mostly does), "one-line",
 *     "own-lines", or a number, for a line each if the tag is longer than that.
 */
export function toXon(xml, { tidy = false, minified = false, attributes = 'guess' } = {}) {
  const { text, encoding } = typeof xml === 'string' ? { text: xml, encoding: null } : decodeXml(xml);
  const writer = new XonWriter({ minified, style: styleFor(attributes, guessXmlStyle(text)) });
  new XmlReader(text, tidy ? new Indentation(writer, 'drop') : writer, encoding).document();
  return writer.toString();
}

function writeXml(xon, { tidy = false, attributes = 'guess' } = {}) {
  const writer = new XmlWriter({ style: styleFor(attributes, guessXonStyle(xon)) });
  readXon(xon, tidy ? new Indentation(writer, 'add') : writer);
  return writer;
}

/** XON to XML. With tidy, the XML is indented. */
export function toXml(xon, options) {
  return writeXml(xon, options).toString();
}

/** The same as the bytes of a file, in the encoding that the document names. */
export function toXmlFile(xon, options) {
  const writer = writeXml(xon, options);
  return encodeXml(writer.toString(), writer.encoding);
}

/** Parses and writes again, keeping the spacing between nodes. */
export function copy(xon, { minified = false, attributes = 'guess' } = {}) {
  const writer = new XonWriter({ minified, style: styleFor(attributes, guessXonStyle(xon)) });
  readXon(xon, writer);
  return writer.toString();
}

/** Parses and writes again, in the standard layout. Blank lines between nodes stay, as one each. */
export function format(xon, { minified = false, attributes = 'guess' } = {}) {
  const style = styleFor(attributes, guessXonStyle(xon));
  const writer = new XonWriter({ minified, fresh: true, style });
  readXon(xon, writer);
  return writer.toString();
}

/** XON to a DOM: { document, lost }, where lost is what a DOM has no place for. */
export function toDom(xon, implementation) {
  const builder = new DomBuilder(implementation);
  readXon(xon, builder);
  return { document: builder.document, lost: builder.lost };
}

/** A DOM document or element to XON. */
export function fromDom(node, { minified = false, style = DEFAULT_STYLE } = {}) {
  const writer = new XonWriter({ minified, style });
  readDom(node, writer);
  return writer.toString();
}
