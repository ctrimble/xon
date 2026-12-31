/**
 * Reads XON into a tree, and stops at the first mistake as the strict readers do. What parse.js
 * says of the tree holds here too. mend.js carries on where this stops.
 *
 * Offsets are into the text, in UTF-16 units, as JavaScript and the Language Server Protocol count.
 */
import {
  XML_NS, XMLNS_NS, isSpace, isHigh, isLow, hex, isChar, isNameStart, isNamePart, isNcName,
  commentProblem, instructionProblem, externalIdProblem, documentProblem, DtdSyntax,
} from './chars.js';
import {
  Ahead, commentValue, isComment, isInstruction, lineComment, lineEnd, ncNameEnd,
} from './ahead.js';

export const END = -1;
export const QUOTE = 0x22;
export const OPEN = 0x5b;
export const CLOSE = 0x5d;
const EQUALS = 0x3d;
const COLON = 0x3a;
const BACKSLASH = 0x5c;
const PERCENT = 0x25;
export const PROPERTIES = ['version', 'encoding', 'standalone'];
export const MISPLACED_XML = '<?xml goes before everything else, and only once';
export const OLD_XML = 'the XML declaration is written <?xml version="1.0"?> in XON, not ';
export const OLD_INSTRUCTION =
  'an instruction is written <?target data?> in XON, not ?target "data"';
export const OLD_PARAMETER = 'a reference to a parameter entity is written %name in XON, not &%name';
const HASH = "a comment is written /* text */ in XON, not with a '#'";

/** A mistake, and how far the reader had come when it found it. */
export class Mistake extends Error {
  constructor(message, offset) {
    super(message);
    this.offset = offset;
  }
}

/** The prefix that an xmlns attribute declares ("" for the default), or null for any other. */
export function declaredPrefix(attributeName) {
  if (attributeName === 'xmlns') return '';
  return attributeName.startsWith('xmlns:') ? attributeName.slice(6) : null;
}

/** Finds the line and column of an offset, both counting from 0. */
export class Lines {
  constructor(text) {
    this.starts = [0];
    const breaks = /\r\n|\n|\r/g;
    while (breaks.exec(text)) this.starts.push(breaks.lastIndex);
    this.length = text.length;
  }

  at(offset) {
    let low = 0;
    let high = this.starts.length - 1;
    while (low < high) {
      const middle = (low + high + 1) >> 1;
      if (this.starts[middle] <= offset) low = middle;
      else high = middle - 1;
    }
    return { line: low, column: offset - this.starts[low] };
  }

  offset({ line, character }) {
    if (line >= this.starts.length) return this.length;
    const next = line + 1 < this.starts.length ? this.starts[line + 1] : this.length + 1;
    return Math.max(this.starts[line], Math.min(this.starts[line] + character, next - 1));
  }
}

export class Reader {
  constructor(text) {
    this.text = text;
    this.lines = new Lines(text);
    this.ahead = new Ahead(text);
    this.pos = 0;
    /** A name that turned out to be no attribute's, so the next element's: { name, after }. */
    this.nextElement = null;
    this.first = true;
    this.xml11 = false;
    this.standalone = false;
    this.root = null;
    this.seenDoctype = false;
    this.undeclaredEntitiesAllowed = false;
    this.internalEntities = new Set();
    this.externalEntities = new Set();
    this.attributeTypes = new Map();
    this.top = {
      kind: 'document', start: 0, end: text.length, children: [], parent: null, root: null,
      errors: [], repairs: [], text, lines: this.lines,
      bindings: new Map([['', { prefix: '', uri: '' }], ['xml', { prefix: 'xml', uri: XML_NS }]]),
    };
    this.parent = this.top;
  }

  document() {
    if (this.peek() === 0xfeff) this.pos++;
    while (this.item()) this.first = false;
    return this.top;
  }

  error(message) {
    return new Mistake(message, this.nextElement ? this.nextElement.after : this.pos);
  }

  reject(problem) {
    if (problem !== null) throw this.error(problem);
  }

  // ----------------------------------------------------------------------------------- Characters

  peek() {
    return this.pos < this.text.length ? this.text.charCodeAt(this.pos) : END;
  }

  atName(offset = this.pos) {
    const c = this.text.codePointAt(offset);
    return c !== undefined && isNameStart(c);
  }

  show() {
    const c = this.text.codePointAt(this.pos);
    if (c === undefined) return 'the end of the document';
    return c === 0x0a || c === 0x0d ? 'the end of the line' : `'${String.fromCodePoint(c)}'`;
  }

  whitespace() {
    while (isSpace(this.peek())) this.pos++;
  }

  /** Reads the whitespace inside the start of an element or a declaration, where no comment can be. */
  inside() {
    this.whitespace();
    if (isComment(this.text, this.pos)) {
      throw this.error("a comment can't go inside an element's start or a declaration, because XML has"
        + ' no place for it there. Move it in front');
    }
  }

  ncName(what) {
    if (!this.atName()) throw this.error(`expected ${what} but found ${this.show()}`);
    const start = this.pos;
    for (let c = this.text.codePointAt(this.pos); c !== undefined && isNamePart(c);
      c = this.text.codePointAt(this.pos)) {
      this.pos += c > 0xffff ? 2 : 1;
    }
    return this.text.slice(start, this.pos);
  }

  /** Reads an unprefixed name as a name node. */
  simpleName(what) {
    const start = this.pos;
    const text = this.ncName(what);
    return { text, prefix: '', local: text, start, end: this.pos };
  }

  qName(what) {
    const start = this.pos;
    const name = this.simpleName(what);
    if (this.peek() !== COLON) return name;
    this.pos++;
    const local = this.ncName(`a name after '${name.text}:'`);
    return { text: this.text.slice(start, this.pos), prefix: name.text, local, start, end: this.pos };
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
    let value = '';
    let from = this.pos; // what comes from here on is not in the value yet
    while (this.pos < text.length) {
      const at = this.pos;
      const c = text.charCodeAt(this.pos++);
      if (c === QUOTE) return value + text.slice(from, at);
      if (c === BACKSLASH) {
        const unit = this.escape();
        if (isLow(unit)) throw this.error('half of a surrogate pair');
        value += text.slice(from, at) + String.fromCharCode(unit);
        if (isHigh(unit)) value += this.low();
        from = this.pos;
      } else if (c === 0x0d) {
        // A raw line break is one \n however the file was saved, as in XML.
        if (this.peek() === 0x0a) this.pos++;
        value += text.slice(from, at) + '\n';
        from = this.pos;
      } else if (isHigh(c)) {
        value += text.slice(from, this.pos) + this.low();
        from = this.pos;
      } else if (!isChar(c, false)) {
        this.badCharacter(c);
      }
    }
    throw this.error(`the text that opened on line ${this.lines.at(start).line + 1} never closes`);
  }

  badCharacter(c) {
    throw this.error(`the character ${hex(c)} ` + (this.xml11 && c !== 0 && c < 0x20
      ? 'has to be escaped' : "can't appear in XML"));
  }

  /** The other half of a surrogate pair, which may be raw or escaped like the first. */
  low() {
    const c = this.peek();
    if (c !== END) this.pos++;
    const low = c === BACKSLASH ? this.escape() : c;
    if (!isLow(low)) throw this.error('half of a surrogate pair');
    return String.fromCharCode(low);
  }

  /** The UTF-16 unit that an escape stands for. */
  escape() {
    const shown = this.show();
    const c = this.text[this.pos++];
    switch (c) {
      case '"': case '\\': case '/': return c.charCodeAt(0);
      case 'n': return 0x0a;
      case 'r': return 0x0d;
      case 't': return 0x09;
      case 'b': case 'f':
        if (!this.xml11) {
          throw this.error(`JSON's \\${c} stands for a character that can't appear in XML 1.0`);
        }
        return c === 'b' ? 0x08 : 0x0c;
      case 'u': {
        for (let i = 0; i < 4; i++) {
          const digit = /[0-9a-fA-F]/.test(this.text[this.pos] ?? '');
          if (this.peek() !== END && this.peek() < 0x80) this.pos++;
          if (!digit) throw this.error('\\u needs four hexadecimal digits');
        }
        const unit = parseInt(this.text.slice(this.pos - 4, this.pos), 16);
        if (!isChar(unit, this.xml11) && !isHigh(unit) && !isLow(unit)) {
          throw this.error(
            `the character ${hex(unit)} can't appear in XML ${this.xml11 ? '1.1' : '1.0'}`);
        }
        return unit;
      }
      default:
        if (c === undefined) this.pos--;
        throw this.error(`unknown escape: \\ followed by ${shown}`);
    }
  }

  // --------------------------------------------------------------------------------------- Nodes

  add(kind, start, details) {
    const node = { kind, start, end: this.pos, parent: this.parent, ...details };
    this.parent.children.push(node);
    return node;
  }

  /** Makes this element, or the like, the one that nodes go into, and reads its bracket. */
  open(node) {
    node.open = this.pos++;
    node.end = this.pos;
    this.parent = node;
  }

  /** Closes the innermost open one at this ']'. */
  close() {
    const node = this.parent;
    node.close = this.pos++;
    node.end = this.pos;
    this.parent = node.parent;
  }

  /** Reads one item of the current child list, or of the document. False at its end. */
  item() {
    this.whitespace();
    if (this.parent.kind === 'doctype') return this.declarationItem();
    if (this.nextElement) return this.element();
    const shown = this.text[this.pos];
    if (isComment(this.text, this.pos)) return this.comment();
    if (isInstruction(this.text, this.pos)) return this.instruction();
    switch (shown) {
      case '#': throw this.error(HASH);
      case '?': throw this.oldInstruction();
      case '!': return this.prolog();
      case '&': return this.entity();
      case '{': case '}':
        throw this.error('XON has no curly braces. An element is its name, its attributes, and then'
          + ' its children in [ ]');
      case '=':
        throw this.error("expected a node but found '='. Attributes go right after their element's"
          + ' name');
      default:
    }
    if (this.atName()) return this.element();
    const { parent } = this;
    if (parent === this.top) {
      if (shown === undefined) {
        if (!this.root) throw this.error('the document has no element');
        return false;
      }
      throw this.error(shown === '"' ? 'text is only allowed inside an element, in its [ ]'
        : `expected an element but found ${this.show()}`);
    }
    switch (shown) {
      case '"': {
        const start = this.pos;
        const value = this.string();
        this.add('text', start, { value });
        return true;
      }
      case ']':
        this.close();
        return true;
      case '[': throw this.error("a '[' goes right after an element's name or attributes");
      case ',': throw this.error('children are separated by whitespace, not commas');
      case undefined:
        throw this.error(`the document ends inside '${parent.name.text}', which opened on line `
          + (this.lines.at(parent.start).line + 1));
      default:
        throw this.error(`expected a child, text in quotes or ']' in '${parent.name.text}' but found `
          + this.show());
    }
  }

  comment() {
    const start = this.pos;
    const { line } = this.lines.at(start);
    const toLineEnd = this.text[start + 1] === '/';
    this.pos += 2;
    const from = this.pos;
    const end = toLineEnd ? lineEnd(this.text, from) : this.text.indexOf('*/', from);
    this.checkRaw(end < 0 ? this.text.length : end);
    if (end < 0) throw this.error(`the comment that opened on line ${line + 1} never closes`);
    const raw = this.text.slice(from, end);
    const value = toLineEnd ? lineComment(raw) : commentValue(raw);
    if (!toLineEnd) this.pos = end + 2;
    this.reject(commentProblem(value, this.xml11));
    this.add('comment', start, { value });
    return true;
  }

  /** Goes over the text of a comment or an instruction, up to there. */
  checkRaw(stop) {
    while (this.pos < stop) {
      const c = this.text.charCodeAt(this.pos++);
      if (isHigh(c)) {
        const low = this.peek();
        if (low !== END) this.pos++;
        if (!isLow(low)) throw this.error('half of a surrogate pair');
      } else if (!isChar(c, false)) {
        this.badCharacter(c);
      }
    }
  }

  atInstructionEnd() {
    return this.text.startsWith('?>', this.pos);
  }

  instruction() {
    const start = this.pos;
    const { line } = this.lines.at(start);
    this.pos += 2;
    const target = this.ncName('a processing instruction target');
    if (target === 'xml') {
      this.documentProperties(start);
      return true;
    }
    const after = this.pos;
    this.whitespace();
    if (this.pos === after && !this.atInstructionEnd()) {
      throw this.error(`expected whitespace or '?>' after '${target}' but found ${this.show()}`);
    }
    const from = this.pos;
    const end = this.text.indexOf('?>', from);
    this.checkRaw(end < 0 ? this.text.length : end);
    if (end < 0) throw this.error(`the instruction that opened on line ${line + 1} never closes`);
    const value = this.text.slice(from, end).replace(/\r\n?/g, '\n');
    this.pos = end + 2;
    this.reject(instructionProblem(target, value, this.xml11));
    this.add('instruction', start, { target, value });
    return true;
  }

  /** The mistake of writing an instruction as before version 0.5, with only a question mark. */
  oldInstruction() {
    return this.error(this.isXml(this.pos + 1) ? OLD_XML + '?xml' : OLD_INSTRUCTION);
  }

  isXml(offset) {
    return this.text.slice(offset, ncNameEnd(this.text, offset)) === 'xml';
  }

  entity() {
    const parameter = this.peek() === PERCENT;
    const start = this.pos++;
    const inDoctype = this.parent.kind === 'doctype';
    if (inDoctype && !parameter && this.peek() === PERCENT) throw this.error(OLD_PARAMETER);
    const name = (parameter ? '%' : '') + this.ncName('an entity name');
    if (inDoctype) {
      if (!parameter) {
        throw this.error(
          'a reference among the declarations is to a parameter entity, like %name');
      }
      this.undeclaredEntitiesAllowed = !this.standalone;
    } else if (this.parent === this.top) {
      throw this.error('an entity reference is only allowed inside an element');
    } else if (this.internalEntities.has(name)) {
      throw this.error(`the entity '${name}' has text of its own, and this format never expands`
        + ' entities. Write the text instead');
    } else if (!this.externalEntities.has(name) && !this.undeclaredEntitiesAllowed) {
      throw this.error(`the entity '${name}' is not declared`);
    }
    this.add('reference', start, { name, value: null });
    return true;
  }

  /** A parameter entity's name starts with %, as SAX spells it. */
  entityName() {
    if (this.text[this.pos] !== '%') return this.ncName('an entity name');
    this.pos++;
    return '%' + this.ncName('an entity name');
  }

  // -------------------------------------------------------------------------------------- Prolog

  prolog() {
    const start = this.pos++;
    const keyword = this.ncName("'doctype'");
    if (keyword !== 'doctype') {
      throw this.error(keyword === 'document' ? OLD_XML + '!document'
        : `expected '!doctype' but found '!${keyword}'`);
    }
    if (this.seenDoctype || this.root) {
      throw this.error(this.root
        ? 'the doctype goes before the root element' : 'a second doctype');
    }
    this.doctype(start);
    return true;
  }

  /** Reads what follows <?xml, which is attributes as in an element. */
  documentProperties(start) {
    if (!this.first || this.parent.kind === 'doctype') throw this.error(MISPLACED_XML);
    const { attributes, values } = this.options('<?xml', PROPERTIES);
    this.reject(documentProblem(...values));
    if (this.nextElement || !this.atInstructionEnd()) {
      throw this.error("expected '?>' after the attributes of <?xml but found "
        + (this.nextElement ? `'${this.nextElement.name.text}'` : this.show()));
    }
    this.pos += 2;
    this.properties(start, attributes, values);
  }

  properties(start, attributes, values, end = this.pos) {
    this.xml11 = values[0] === '1.1';
    this.standalone = values[2] === 'yes';
    this.add('properties', start, { attributes, values, end });
  }

  doctype(start) {
    this.seenDoctype = true;
    this.inside();
    const name = this.qName("the doctype's root element name");
    const { attributes, values } = this.options('a doctype', ['public', 'system']);
    this.reject(externalIdProblem(...values, false, this.xml11));
    this.undeclaredEntitiesAllowed = values[1] !== null && !this.standalone;
    const node = this.add('doctype', start, {
      name, attributes, values, children: [], open: -1, close: -1,
      end: attributes.at(-1)?.end ?? name.end, bindings: this.top.bindings,
    });
    this.block(node);
  }

  /** Steps into the block after a header, if there is one. */
  block(node) {
    if (this.nextElement || this.peek() !== OPEN) return false;
    this.open(node);
    return true;
  }

  declarationItem() {
    if (this.nextElement) {
      throw this.error('a doctype holds declarations, comments, processing instructions and'
        + ` parameter entity references, not '${this.nextElement.name.text}'`);
    }
    if (isComment(this.text, this.pos)) return this.comment();
    if (isInstruction(this.text, this.pos)) return this.instruction();
    switch (this.text[this.pos]) {
      case '#': throw this.error(HASH);
      case '?': throw this.oldInstruction();
      case '%': case '&': return this.entity();
      case '!':
        this.declaration();
        return true;
      case ']':
        this.close();
        return true;
      default: throw this.error(
        `expected a declaration or ']' in the doctype but found ${this.show()}`);
    }
  }

  declaration() {
    const start = this.pos++;
    const keyword = this.ncName('a declaration');
    this.inside();
    const node = { keyword, names: [], attributes: [], values: [], value: null };
    switch (keyword) {
      case 'element': {
        node.names.push(this.qName('an element name'));
        this.inside();
        const written = this.value();
        node.value = DtdSyntax.compact(written);
        this.reject(DtdSyntax.modelProblem(node.value));
        this.reject(DtdSyntax.spacingProblem(written));
        break;
      }
      case 'attribute': this.attributeDeclaration(node); break;
      case 'entity': this.entityDeclaration(node); break;
      case 'notation':
        node.names.push(this.simpleName('a notation name'));
        Object.assign(node, this.options('a notation', ['public', 'system']));
        this.reject(externalIdProblem(...node.values, true, this.xml11));
        break;
      default:
        throw this.error('a declaration is !element, !attribute, !entity or !notation, not'
          + ` '!${keyword}'`);
    }
    node.end = node.attributes.at(-1)?.end ?? this.pos;
    this.add('declaration', start, node);
  }

  attributeDeclaration(node) {
    const element = this.qName('an element name');
    this.inside();
    const name = this.qName('an attribute name');
    node.names.push(element, name);
    Object.assign(node, this.options('an attribute declaration', ['type', 'use', 'default']));
    const [written, use, given] = node.values;
    const type = DtdSyntax.compact(written ?? 'CDATA');
    this.reject(DtdSyntax.attributeProblem(type, use, given));
    this.reject(DtdSyntax.spacingProblem(written ?? 'CDATA'));
    const value = given === null ? null : DtdSyntax.normalize(type, given);
    node.values = [type, use, value];
    if (!this.attributeTypes.has(element.text)) this.attributeTypes.set(element.text, new Map());
    const declared = this.attributeTypes.get(element.text);
    if (!declared.has(name.text)) {
      declared.set(name.text, { type: DtdSyntax.reportedType(type), value, name });
    }
  }

  entityDeclaration(node) {
    const start = this.pos;
    const name = this.entityName();
    node.names.push({ text: name, prefix: '', local: name, start, end: this.pos });
    this.inside();
    if (this.peek() === QUOTE) {
      node.value = this.value();
      if (!this.externalEntities.has(name)) this.internalEntities.add(name);
      return;
    }
    Object.assign(node, this.options('an entity', ['public', 'system', 'notation']));
    const [publicId, systemId, notation] = node.values;
    if (systemId === null) {
      throw this.error(`the entity '${name}' needs its text or a system identifier`);
    }
    this.reject(externalIdProblem(publicId, systemId, false, this.xml11));
    if (notation === null) {
      if (!this.internalEntities.has(name)) this.externalEntities.add(name);
    } else if (name.startsWith('%') || !isNcName(notation)) {
      throw this.error(`'${notation}' can't be the notation of '${name}'`);
    }
  }

  /** Reads attributes that can only have these names. Gives the values in this order as well. */
  options(what, allowed) {
    const attributes = this.attributes();
    const values = allowed.map(() => null);
    for (const a of attributes) {
      const i = allowed.indexOf(a.name.text);
      if (i < 0) this.unknownOption(what, a);
      else values[i] = a.value;
    }
    return { attributes, values };
  }

  unknownOption(what, attribute) {
    throw this.error(`${what} has no '${attribute.name.text}'`);
  }

  // ------------------------------------------------------------------------------------ Elements

  element() {
    if (this.parent === this.top && this.root) {
      throw this.error('a document has only one root element');
    }
    this.nextElement = null;
    const start = this.pos;
    const name = this.qName('an element name');
    const attributes = this.attributes();
    const { parent } = this;
    const node = this.addElement(start, name, attributes);
    this.block(node);
    this.names(node, parent);
    return true;
  }

  addElement(start, name, attributes) {
    const node = this.add('element', start, {
      name, attributes, children: [], open: -1, close: -1, end: attributes.at(-1)?.end ?? name.end,
    });
    if (!this.root) this.root = this.top.root = node;
    return node;
  }

  /**
   * Reads name="value" pairs. They end at the first thing that is not one, and if that is a name then
   * it is the next element's, which is read again from its start.
   */
  attributes() {
    const attributes = [];
    const names = new Set();
    this.nextElement = null;
    this.whitespace();
    while (true) {
      if (this.ahead.isInsideStart(this.pos)) this.inside();
      if (!this.atName()) return attributes;
      const start = this.pos;
      const name = this.qName('an attribute name');
      this.whitespace();
      if (this.text[this.ahead.skipComments(this.pos)] === '=') this.inside();
      if (this.peek() !== EQUALS) {
        this.nextElement = { name, after: this.pos };
        this.pos = start;
        return attributes;
      }
      this.pos++;
      this.inside();
      if (names.has(name.text)) throw this.error(`the attribute '${name.text}' appears twice`);
      names.add(name.text);
      const valueStart = this.pos;
      const value = this.value();
      attributes.push({ name, value, start, end: this.pos, valueStart, specified: true });
      this.whitespace();
    }
  }

  /** Adds the attributes that the doctype declares a default for and the element leaves out. */
  withDefaults(node) {
    const types = this.attributeTypes.get(node.name.text);
    for (const [name, { value, name: written }] of types ?? []) {
      if (value !== null && !node.attributes.some((a) => a.name.text === name)) {
        node.attributes.push({
          name: { ...written }, value, start: node.end, end: node.end, valueStart: -1, specified: false,
        });
      }
    }
    for (const a of node.attributes) {
      a.type = types?.get(a.name.text)?.type ?? 'CDATA';
    }
  }

  /** Works out what the prefixes of an element and its attributes mean. */
  names(node, parent) {
    this.withDefaults(node);
    node.declared = [];
    for (const attribute of node.attributes) {
      const prefix = declaredPrefix(attribute.name.text);
      if (prefix === null) continue;
      this.reject(this.declarationProblem(prefix, attribute.value));
      attribute.declares = {
        prefix, uri: attribute.value, element: node, attribute, outer: parent.bindings.get(prefix),
      };
      node.declared.push(attribute.declares);
    }
    node.bindings = node.declared.length === 0 ? parent.bindings
      : new Map([...parent.bindings, ...node.declared.map((b) => [b.prefix, b])]);

    const expanded = new Set();
    for (const a of node.attributes) {
      a.value = DtdSyntax.normalize(a.type, a.value);
      if (a.declares || a.name.prefix === '') continue;
      a.binding = this.resolve(node, a.name);
      const key = `{${a.binding.uri}}${a.name.local}`;
      if (expanded.has(key)) {
        throw this.error(`the attribute '${a.name.local}' in the namespace '${a.binding.uri}'`
          + ' appears twice, under different prefixes');
      }
      expanded.add(key);
    }
    node.binding = this.resolve(node, node.name);
  }

  declarationProblem(prefix, uri) {
    if (prefix === 'xmlns' || uri === XMLNS_NS) {
      return "the prefix 'xmlns' and its namespace can't be declared";
    }
    if ((prefix === 'xml') !== (uri === XML_NS)) {
      return "the prefix 'xml' and its namespace belong only to each other";
    }
    if (prefix !== '' && uri === '' && !this.xml11) {
      return `the prefix '${prefix}' can only be undeclared in version 1.1`;
    }
    return null;
  }

  resolve(node, { prefix }) {
    const binding = node.bindings.get(prefix);
    if (binding && (binding.uri !== '' || prefix === '')) return binding;
    throw this.error(`the prefix '${prefix}' is not declared`);
  }
}

/** Every node under this one, parents first, without going deep into the stack. */
export function* walk(node) {
  const waiting = [node];
  while (waiting.length > 0) {
    const next = waiting.pop();
    yield next;
    if (!next.children) continue;
    for (let i = next.children.length - 1; i >= 0; i--) waiting.push(next.children[i]);
  }
}
