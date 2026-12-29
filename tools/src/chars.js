/**
 * What XML allows in a name, a string, an identifier and a declaration. These are the rules of the
 * strict reader (../../js/xon.js), which keeps them to itself. test/agree.js checks that the two
 * give the same verdict, in the same words.
 */

const XML_NS = 'http://www.w3.org/XML/1998/namespace';
const XMLNS_NS = 'http://www.w3.org/2000/xmlns/';

const isSpace = (c) => c === 0x20 || c === 0x0a || c === 0x09 || c === 0x0d;
const isBlank = (s) => /^[ \t\r\n]*$/.test(s);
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

export {
  XML_NS, XMLNS_NS, isSpace, isBlank, isHigh, isLow, hex, isChar, isNameStart, isNamePart, isNcName,
  needsReference,  commentProblem, instructionProblem, externalIdProblem, documentProblem, DtdSyntax,
};
