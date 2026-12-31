/**
 * Reads broken XON, by the rules in ../../spec/RECOVERY.md. The Java reader's BestEffortParser does the
 * same, so a change here belongs there too. parse.js says what the tree looks like.
 *
 * This settles what can be settled on the spot. repair.js decides where strings end and where the
 * brackets belong, and hands the nodes back in the order that they go into the tree.
 */
import { quoted } from '../../js/xon.js';
import {
  hex, isChar, isSpace, needsReference, documentProblem, DtdSyntax,
} from './chars.js';
import {
  CLOSE, END, MISPLACED_XML, OLD_INSTRUCTION, OLD_XML, OPEN, PROPERTIES, QUOTE, Reader, XML_COMMENT,
  declaredPrefix,
} from './read.js';
import {
  comment, commentValue, isComment, isInstruction, isStray, lineComment, lineEnd, skipSpace,
  spansLines,
} from './ahead.js';
import { DoctypeMender } from './mend-doctype.js';
import { Mistake } from './mistake.js';
import { Placement, Quotes, bareValueEnd, contentEnd, indentation } from './repair.js';

const UNKNOWN = '\ufffd';
const CURLY = 'XON has no curly braces. An element is its name, its attributes, and then its children'
  + ' in [ ]';
const LATE = "expected a node but found '='. Attributes go right after their element's name";

export function mend(text) {
  return new Mender(text).document();
}

class Mender extends Reader {
  constructor(text) {
    super(text);
    this.quotes = new Quotes(this.ahead);
    this.placement = new Placement(this);
    /** The element that nodes go into. `parent` is only for the prolog, as they come later here. */
    this.into = this.top;
    /** Where the text starts, after any byte order mark. */
    this.begin = 0;
    /** Where the attributes read last ended. */
    this.headerEnd = 0;
    /** Where each attribute read lately has its name. */
    this.attributePlaces = new Map();
    /** Comments found inside the start of an element, which go in front of it. */
    this.misplacedComments = [];
    /** What reads the DOCTYPE, once there is one. */
    this.doctypeMender = null;
    /** What has been said once and needs no repeating. */
    this.slipLines = new Set();
    this.seenCurly = false;
    this.undeclared = new Set();
    this.cutOff = false;
  }

  document() {
    const { top } = this;
    if (this.peek() === 0xfeff) this.begin = ++this.pos;
    while (this.item()) this.first = false;
    this.placeComments();
    this.placement.end(this.pos);
    top.repairs.sort((a, b) => a.start - b.start || a.end - b.end);
    top.errors = top.repairs.filter((r) => !r.minor);
    return top;
  }

  /**
   * Notes a repair.
   *
   * @param place where Java reports it, if that is somewhere else
   * @param minor whether it only follows from another, so that a person needn't hear of it
   */
  report(message, start, end, { place = start, minor = false, ...more } = {}) {
    const repair = { message, start, end, place, minor, ...more };
    this.top.repairs.push(repair);
    return repair;
  }

  /** Notes a slip in how something is written. The first on a line is enough. */
  slip(message, start = this.here(), end = start + 1, place = start) {
    const { line } = this.lines.at(start);
    const minor = this.slipLines.has(line);
    this.slipLines.add(line);
    return this.report(message, start, Math.min(end, this.text.length), { place, minor });
  }

  curly() {
    this.report(CURLY, this.pos, this.pos + 1, { minor: this.seenCurly });
    this.seenCurly = true;
  }

  here() {
    return this.nextElement ? this.nextElement.after : this.pos;
  }

  get inDoctype() {
    return this.parent.kind === 'doctype';
  }

  /** Whether this is a DOCTYPE from before version 0.5, whose repairs are all one. */
  get inOldDoctype() {
    return this.inDoctype && this.doctypeMender.old;
  }

  // --------------------------------------------------------------------------------------- Nodes

  item() {
    this.whitespace();
    this.placeComments();
    if (isComment(this.text, this.pos)) return this.comment();
    if (this.nextElement || this.atName()) return this.element();
    const start = this.pos;
    switch (this.text[start]) {
      case undefined: return false;
      case '#': return this.comment();
      case '<':
        if (isInstruction(this.text, start)) return this.instruction();
        if (this.text.startsWith('<!DOCTYPE', start)) return this.doctype();
        if (this.text.startsWith('<!--', start)) return this.xmlComment();
        return this.dropStray();
      case '?': return this.oldInstruction();
      case '&': return this.entity();
      case '!': return this.prolog();
      case '"': {
        const value = this.string('text');
        if (value !== '') {
          this.put('text', start, { kind: 'text', value });
        } else if (!this.placement.root || this.placement.rootEnd >= 0) {
          this.slip('text is only allowed inside an element, in its [ ]', start, this.pos);
        }
        return true;
      }
      case '}':
        this.curly();
        // falls through
      case ']':
        this.pos++;
        this.put('end', start);
        return true;
      case '[':
        this.slip("a '[' goes right after an element's name or attributes");
        this.pos++;
        this.put('group', start, {
          kind: 'element', name: null, attributes: [], children: [], open: start, close: -1,
          declared: [], bindings: null, binding: null,
        });
        return true;
      case '{':
        this.curly();
        this.pos++;
        return true;
      default:
        return this.dropStray();
    }
  }

  isStray(offset) {
    return isStray(this.text, offset, this.inDoctype);
  }

  /** Drops characters that start nothing, up to the next that may start something. */
  dropStray() {
    const start = this.pos;
    do {
      this.pos++;
    } while (this.isStray(this.pos) && !this.atName());
    const dropped = this.text.slice(start, this.pos);
    this.slip(dropped === ',' ? 'children are separated by whitespace, not commas'
      : dropped.startsWith('*/') ? "this '*/' closes nothing. A comment ends at the first '*/', so it"
        + " can't hold another comment"
      : dropped === '=' ? LATE : `'${dropped}' starts nothing in XON`, start, this.pos);
    return true;
  }

  /** Hands a node that has been read, or a ']', to the search for misplaced brackets. */
  put(kind, start, details = null, { empty = false } = {}) {
    const { line } = this.lines.at(start);
    const node = details && { start, end: this.pos, parent: null, ...details };
    this.placement.put({
      kind, offset: start, end: this.pos, line, empty, node,
      ...indentation(this.text, Math.max(this.begin, this.lines.starts[line]), start),
    });
  }

  /** Puts a comment or the like in its place, which is known already in the doctype. */
  deliver(kind, start, details) {
    if (this.inDoctype) this.add(kind, start, details);
    else this.put('aside', start, { kind, ...details });
  }

  /** Takes a node back for the tree, once it is clear where it goes. */
  send({ kind, node, offset, at = 0, early = false }) {
    const { into } = this;
    if (kind === 'end') {
      if (offset === undefined) {
        into.end = Math.max(into.end, into.children.at(-1)?.end ?? 0, at);
      } else {
        into.close = offset;
        into.end = offset + 1;
      }
      this.into = into.parent;
      return;
    }
    node.parent = into;
    if (early) node.early = true;
    into.children.push(node);
    if (kind === 'group') node.bindings = into.bindings;
    if (kind === 'start') {
      if (!this.root) this.root = this.top.root = node;
      this.names(node, into);
    }
    if (kind === 'group' || kind === 'start') this.into = node;
  }

  comment() {
    const { start, value } = this.readComment();
    this.deliver('comment', start, { value });
    return true;
  }

  readComment() {
    const { text } = this;
    const start = this.pos;
    let value;
    let old = null; // The mistake of writing it as before version 0.4, with a '#'.
    if (text[start] === '#') {
      old = this.slip("a comment is written /* text */ in XON, not with a '#'", start);
      const open = skipSpace(text, start + 1);
      const quoted = text.charCodeAt(open) === QUOTE;
      this.pos = quoted ? open : start + 1;
      value = quoted ? this.string('value') : this.restOfLine();
    } else if (text[start + 1] === '/') {
      this.pos += 2;
      value = this.restOfLine();
    } else {
      const end = this.ahead.commentEnd(start);
      this.pos += 2;
      if (end >= 0) {
        value = this.between(end - 2);
        this.pos = end;
      } else {
        const more = /[[\]=]/.test(text.slice(this.pos));
        const stop = more ? contentEnd(text, this.pos) : text.length;
        const { line } = this.lines.at(start);
        this.slip(`the comment that opened on line ${line + 1} never closes`, start, stop)
          .repairedAt = stop;
        this.cutOff ||= !more;
        value = more ? this.legal(text.slice(this.pos, stop), stop) : this.between(stop);
        value = lineComment(value);
        this.pos = stop;
      }
    }
    const legal = this.legalComment(value, start);
    if (old) {
      old.end = this.pos;
      const replacement = this.inDoctype ? `<!--${legal}-->` : comment(legal);
      if (/^.{1,60}$/.test(replacement)) {
        old.message = `a comment is written ${replacement} ${this.inDoctype ? 'in a DOCTYPE'
          : 'in XON'}, not with a '#'`;
      }
      if (this.inOldDoctype) {
        this.doctypeMender.edits.push({ start, end: this.pos, text: replacement });
      } else {
        old.replacement = replacement;
        old.title = this.inDoctype ? 'Write it as <!-- -->' : 'Write it as /* */';
      }
    }
    return { kind: 'comment', start, end: this.pos, value: legal };
  }

  /** Reads a comment in XML's own form, which only a DOCTYPE has. */
  xmlComment() {
    const { text, pos: start } = this;
    const misplaced = this.inDoctype ? null : this.report(XML_COMMENT, start, start + 4);
    const end = this.ahead.xmlCommentEnd(start);
    this.pos += 4;
    let value;
    if (end >= 0) {
      value = this.rawTo(end - 3);
      this.pos = end;
    } else {
      const more = /[[\]=]/.test(text.slice(this.pos));
      const stop = more ? contentEnd(text, this.pos) : text.length;
      const { line } = this.lines.at(start);
      this.slip(`the comment that opened on line ${line + 1} never closes`, start, stop)
        .repairedAt = stop;
      this.cutOff ||= !more;
      value = lineComment(this.rawTo(stop));
    }
    const legal = this.legalComment(value, start);
    if (misplaced) {
      Object.assign(misplaced,
        { end: this.pos, replacement: comment(legal), title: 'Write it as /* */' });
    }
    this.deliver('comment', start, { value: legal });
    return true;
  }

  /** The text of a comment without what XML can't hold in one. */
  legalComment(value, start) {
    const legal = this.withoutReferences(
      value.replaceAll('\r', '\n').replace(/-(?=-)/g, '- ').replace(/-$/, '- '));
    if (legal !== value) {
      this.report('this comment holds something that XML can\'t, like "--"', start, this.pos);
    }
    return legal;
  }

  restOfLine() {
    const end = lineEnd(this.text, this.pos);
    const raw = this.text.slice(this.pos, end);
    this.pos = end;
    return lineComment(this.legal(raw, end));
  }

  /** The text of a comment up to a place. */
  between(stop) {
    const raw = this.text.slice(this.pos, stop);
    this.pos = stop;
    return this.legal(commentValue(raw), stop);
  }

  /**
   * Reads the whitespace inside an element's start or a declaration, and any comments there. XML has no
   * place for those, so they go in front. Gives the whitespace.
   */
  inside() {
    let from = this.pos;
    this.whitespace();
    let space = this.text.slice(from, this.pos);
    while (isComment(this.text, this.pos)) {
      const repair = this.report("a comment can't go inside an element's start or a declaration, because"
        + ' XML has no place for it there. Move it in front', this.pos, this.pos);
      const found = this.readComment();
      repair.end = this.pos;
      from = this.pos;
      if (this.inDoctype) this.add('comment', found.start, { value: found.value, moved: true });
      else this.misplacedComments.push(found);
      this.whitespace();
      space += this.text.slice(from, this.pos);
    }
    return space;
  }

  placeComments() {
    for (const { start, end, value } of this.misplacedComments) {
      this.placement.put({
        kind: 'aside', offset: start, end, line: this.lines.at(start).line, startsLine: false,
        indent: 0, empty: false,
        node: { kind: 'comment', start, end, parent: null, value, moved: true },
      });
    }
    this.misplacedComments = [];
  }

  instruction() {
    const start = this.pos;
    const end = this.ahead.instructionEnd(start);
    this.pos += 2;
    if (!this.atName()) {
      this.slip("'<?' needs a name right after it", start, start + 2);
      this.pos = end < 0 ? this.pos : end;
      return true;
    }
    const target = this.ncName('a processing instruction target');
    if (target === 'xml') {
      if (this.first && !this.inDoctype) this.documentProperties(start, true);
      else this.dropDeclaration(start, true);
      return true;
    }
    let data;
    if (end >= 0) {
      data = this.rawTo(end - 2);
      this.pos = end;
    } else {
      const more = /[[\]=]/.test(this.text.slice(this.pos));
      const stop = more ? contentEnd(this.text, this.pos) : this.text.length;
      const { line } = this.lines.at(start);
      this.slip(`the instruction that opened on line ${line + 1} never closes`, start, stop)
        .repairedAt = stop;
      this.cutOff ||= !more;
      data = this.rawTo(stop).replace(/[ \t\n]+$/, '');
    }
    if (/^[^ \t\r\n]/.test(data)) {
      this.report(`an instruction needs whitespace between its target '${target}' and its data`,
        start, this.pos);
    }
    this.deliverInstruction(start, target, data);
    return true;
  }

  /** Reads an instruction as it was before version 0.5, or one without its '<'. */
  oldInstruction() {
    const start = this.pos++;
    if (!this.atName()) {
      this.slip("'?' needs a name right after it", start);
      return true;
    }
    const target = this.ncName('a processing instruction target');
    if (target === 'xml') {
      if (this.first && !this.inDoctype) this.oldDeclaration(start, '?xml');
      else this.dropDeclaration(start, false);
      return true;
    }
    const after = this.pos;
    const old = this.inOldDoctype ? {} : this.report(OLD_INSTRUCTION, start, after);
    const end = this.instructionEndOnLine(after);
    let data = '';
    if (end >= 0) {
      data = this.rawTo(end);
      this.pos = end + 2;
    } else {
      if (this.text.charCodeAt(this.ahead.skipComments(after)) === QUOTE) this.inside();
      if (this.peek() === QUOTE) data = this.value();
      else this.pos = after;
    }
    const written = this.deliverInstruction(start, target, data);
    if (written !== null && this.inOldDoctype) {
      this.doctypeMender.edits.push({ start, end: this.pos, text: written });
    } else if (written !== null) {
      old.end = this.pos;
      old.replacement = written;
      old.title = 'Write it as <?…?>';
      if (/^.{1,60}$/.test(written)) {
        old.message = `an instruction is written ${written} in XON, not ?target "data"`;
      }
    }
    return true;
  }

  /** The text of an instruction up to there. */
  rawTo(stop) {
    const raw = this.text.slice(this.pos, stop).replace(/\r\n?/g, '\n');
    this.pos = stop;
    return this.legal(raw, stop);
  }

  /** Gives the instruction as it should be written, or null if there can't be one. */
  deliverInstruction(start, target, data) {
    if (target.toLowerCase() === 'xml') {
      this.report(`the processing instruction target '${target}' is reserved by XML`, start, this.pos);
      return null;
    }
    const written = data.replaceAll('\r', '\n').replace(/^[ \t\n]+/, '');
    const legal = this.withoutReferences(written.replaceAll('?>', '? >'));
    if (legal !== written) {
      this.report(`the data of '${target}' holds something that XML can't, like "?>"`, start, this.pos);
    }
    this.placeComments();
    this.deliver('instruction', start, { target, value: legal });
    return `<?${target}${legal === '' ? '' : ` ${legal}`}?>`;
  }

  withoutReferences(text) {
    let legal = '';
    for (const c of text) legal += needsReference(c, this.xml11) ? UNKNOWN : c;
    return legal;
  }

  entity() {
    const start = this.pos;
    const character = this.characterReference();
    if (character !== null) {
      const { value, end } = character;
      this.report(this.characterProblem(character), start, end,
        { replacement: quoted(value, true), title: `Write it as ${quoted(value, true)}` });
      this.pos = end;
      this.put('text', start, { kind: 'reference', name: character.written, value });
      return true;
    }
    this.pos++;
    if (!this.atName()) {
      this.slip("'&' needs a name right after it", start);
      if (this.text[this.pos] === '#') this.pos++;
      return true;
    }
    const name = this.ncName('an entity name');
    const closed = this.text[this.pos] === ';';
    if (closed) this.pos++;
    const problem = this.entityProblem(name);
    if (problem === null) {
      if (!closed) {
        this.report(`a reference to an entity is written &${name}; in XON, with the ';'`, start,
          this.pos, { replacement: `&${name};`, title: `Write it as &${name};` });
      }
      this.put('text', start, { kind: 'reference', name, value: null });
      return true;
    }
    // What can't be a reference is kept as text.
    if (this.entities.has(name) || !this.doctypeMender?.droppedEntities.has(name)) {
      this.report(problem, start, this.pos);
    }
    this.put('text', start, { kind: 'reference', name, value: `&${name};` });
    return true;
  }

  // -------------------------------------------------------------------------------------- Prolog

  prolog() {
    const start = this.pos++;
    const keyword = this.atName() ? this.ncName('') : '';
    const end = this.pos;
    if (keyword === 'document') { // As it was before version 0.5.
      if (this.first) {
        this.oldDeclaration(start, '!document');
      } else {
        this.dropDeclaration(start, false);
      }
      return true;
    }
    const beforeRoot = !this.placement.root;
    if (keyword === 'doctype' && !this.seenDoctype && beforeRoot
      && this.atName(this.ahead.skipComments(end))) {
      this.pos = start;
      this.doctypeMender = new DoctypeMender(this);
      this.doctypeMender.pos = end;
      this.seenDoctype = true;
      this.doctypeMender.readOld();
      this.learn(this.doctypeMender);
      return true;
    }
    this.report(keyword !== 'doctype' ? `'!${keyword}' means nothing here`
      : this.misplacedDoctype() ?? "a DOCTYPE needs the root element's name", start, end);
    this.skipDeclaration(start);
    if (this.text.charCodeAt(skipSpace(this.text, this.pos)) === OPEN) this.skipBlock();
    return true;
  }

  doctype() {
    const start = this.pos;
    const misplaced = this.misplacedDoctype();
    if (misplaced !== null) {
      const end = this.ahead.doctypeEnd(start);
      this.pos = end < 0 ? lineEnd(this.text, start) : end;
      this.report(misplaced, start, this.pos);
      return true;
    }
    this.placeComments();
    this.doctypeMender = new DoctypeMender(this);
    this.readDoctype(this.doctypeMender);
    return true;
  }

  misplacedDoctype() {
    return this.seenDoctype ? 'a second DOCTYPE'
      : this.placement.root ? 'the DOCTYPE goes before the root element' : null;
  }

  /** Reads the XML declaration as it was before version 0.5, with no end of its own. */
  oldDeclaration(start, written) {
    const from = this.pos;
    const old = this.report(OLD_XML + written, start, from);
    this.documentProperties(start, false);
    old.end = this.top.children.at(-1).end;
    old.replacement = `<?xml${this.text.slice(from, old.end).replace(/\?>$/, '').trimEnd()}?>`;
    old.title = 'Write it as <?xml …?>';
  }

  /** Drops a <?xml that isn't the first thing, with all that belongs to it. */
  dropDeclaration(start, closes) {
    this.report(MISPLACED_XML, start, this.pos);
    this.attributes();
    this.closeDeclaration(closes);
  }

  /**
   * Reads the end of <?xml, and drops what is in front of that on the line. `closes` is whether it
   * should have one, as it does unless it is written in an old way.
   */
  closeDeclaration(closes) {
    const from = this.here();
    const end = !this.nextElement && this.atInstructionEnd() ? from
      : this.lines.at(from).line === this.lines.at(this.headerEnd).line
        ? this.instructionEndOnLine(from) : -1;
    if (end < 0) {
      if (closes) {
        this.report("the '?>' of <?xml is missing", Math.max(0, this.headerEnd - 1), this.headerEnd,
          { place: this.headerEnd });
      }
      return;
    }
    const rest = this.nextElement ? this.nextElement.name.start : from;
    if (rest < end) this.report('<?xml has only attributes', rest, end);
    this.nextElement = null;
    this.pos = end + 2;
  }

  /** Where on this line there is a ?> that no other instruction has, or -1. */
  instructionEndOnLine(from) {
    const line = this.text.slice(from, lineEnd(this.text, from));
    const end = line.indexOf('?>');
    const other = line.indexOf('<?');
    return end < 0 || (other >= 0 && other < end) ? -1 : from + end;
  }

  /** Skips the names on the line that this started on, and any attributes and strings after them. */
  skipDeclaration(start) {
    const { text } = this;
    const { line } = this.lines.at(start);
    this.pos = this.here();
    this.nextElement = null;
    while (true) {
      const next = skipSpace(text, this.pos);
      if (text.charCodeAt(next) === QUOTE) {
        this.pos = next;
        this.string('value');
      } else if (this.ahead.isAttribute(this.pos)) {
        this.pos = next;
        const name = this.qName('a name');
        this.inside();
        this.pos++;
        this.attributeValue(name);
      } else if (this.lines.at(next).line === line
        && (this.isStray(next) || (this.inDoctype && '&%'.includes(text[next])))) {
        this.pos = next + 1;
      } else {
        return;
      }
    }
  }

  skipBlock() {
    let depth = 0;
    while (true) {
      this.whitespace();
      const c = this.peek();
      if (c === END) return;
      if (c === QUOTE) {
        this.string('value');
        continue;
      }
      if (isComment(this.text, this.pos)) {
        this.readComment();
        continue;
      }
      const end = this.ahead.instructionEnd(this.pos);
      if (end > 0) {
        this.pos = end;
        continue;
      }
      this.pos++;
      if (c === OPEN) depth++;
      if (c === CLOSE && --depth === 0) return;
    }
  }

  documentProperties(start, closes) {
    const nameEnd = this.pos;
    this.quotes.inProperties = true;
    const { attributes, values } = this.options('<?xml', PROPERTIES);
    this.quotes.inProperties = false;
    const end = this.headerEnd;
    const alone = [
      documentProblem(values[0], null, null), documentProblem('1.0', values[1], null),
      documentProblem('1.0', null, values[2]),
    ];
    ['version', 'encoding', 'standalone'].forEach((property, i) => {
      if (values[i] === null || alone[i] === null) return;
      const place = this.attributePlaces.get(property);
      this.report(alone[i], place, place + property.length);
      values[i] = null;
    });
    const problem = documentProblem(...values);
    if (problem !== null) {
      this.report(problem, start, Math.max(end, start + 1), { place: end });
      values[0] = '1.0';
    }
    this.closeDeclaration(closes);
    this.properties(start, attributes, values,
      this.nextElement || !this.text.startsWith('?>', this.pos - 2)
        ? attributes.at(-1)?.end ?? nameEnd : this.pos);
  }

  unknownOption(what, attribute) {
    if (this.inDoctype) super.unknownOption(what, attribute);
    const place = this.attributePlaces.get(attribute.name.text);
    this.report(`${what} has no '${attribute.name.text}'`, place, place + attribute.name.text.length);
  }

  // ------------------------------------------------------------------------------------ Elements

  /** `whole` is false for a prefix that has no name after it. */
  qName(what) {
    const name = this.simpleName(what);
    name.whole = true;
    if (this.text[this.pos] !== ':') return name;
    if (!this.atName(this.pos + 1)) {
      this.slip(`expected a name after '${name.text}:'`);
      this.pos++;
      name.whole = false;
      return name;
    }
    this.pos++;
    const local = this.ncName(what);
    return {
      text: `${name.text}:${local}`, prefix: name.text, local, start: name.start,
      end: this.pos, whole: true,
    };
  }

  element() {
    const start = this.pos;
    let name;
    if (this.nextElement) {
      ({ name } = this.nextElement);
      this.pos = this.nextElement.after;
      this.nextElement = null;
    } else {
      name = this.qName('an element name');
      this.whitespace();
      if (this.text[this.pos] === '=') return this.lateAttribute(name);
    }
    const attributes = this.attributes([], name.end);
    const end = attributes.at(-1)?.end ?? name.end;
    let open = -1;
    if (!this.nextElement && (this.peek() === OPEN || this.text[this.pos] === '{')) {
      if (this.text[this.pos] === '{') this.curly();
      open = this.pos++;
      if (this.ahead.isAttribute(this.ahead.skipComments(this.pos))) {
        this.inside();
        this.slip(`attributes go in front of the '[' of '${name.text}'`);
        this.attributes(attributes);
      }
    }
    this.placeComments();
    this.put('start', start, {
      kind: 'element', name, attributes, children: [], open, close: -1,
      end: Math.max(end, open + 1, attributes.at(-1)?.end ?? 0),
    }, { empty: open < 0 });
    if (open < 0) this.placement.put({ kind: 'end' });
    return true;
  }

  /** An attribute where there can't be one. It stays in its place, as an element with text. */
  lateAttribute(name) {
    const { start } = name;
    this.pos++;
    this.slip(LATE, start, this.pos);
    const attribute = this.attributeValue(name);
    if (declaredPrefix(name.text) !== null) return true;
    this.placeComments();
    this.put('start', start, {
      kind: 'element', name, attributes: [], children: [], open: -1, close: -1, end: attribute.end,
    });
    if (attribute.value !== '') {
      const { valueStart, end, value } = attribute;
      this.placement.put({
        kind: 'text', offset: valueStart, end, line: this.lines.at(end).line, startsLine: false,
        indent: 0, empty: false, node: { kind: 'text', start: valueStart, end, parent: null, value },
      });
    }
    this.placement.put({ kind: 'end' });
    return true;
  }

  /** Reads more attributes into the list. What can't be one, but comes before one, is dropped. */
  attributes(attributes = [], headerEnd = null) {
    const names = new Set(attributes.map((a) => a.name.text));
    this.nextElement = null;
    this.whitespace();
    this.headerEnd = headerEnd ?? this.pos;
    while (true) {
      if (this.ahead.isInsideStart(this.pos)) this.inside();
      const c = this.text[this.pos];
      if (this.atName()) {
        const start = this.pos;
        const name = this.qName('an attribute name');
        this.whitespace();
        if (this.text[this.ahead.skipComments(this.pos)] === '=') this.inside();
        if (this.text[this.pos] !== '=') {
          this.nextElement = { name, after: this.pos };
          this.pos = start;
          return attributes;
        }
        this.pos++;
        const attribute = this.attributeValue(name);
        this.attributePlaces.set(name.text, start);
        if (names.has(name.text)) {
          this.report(`the attribute '${name.text}' appears twice`, start, name.end);
        } else {
          attributes.push(attribute);
          names.add(name.text);
        }
      } else if (this.isStray(this.pos) && c !== '=') {
        this.dropStray();
      } else if (this.isStrayBeforeAttribute(c)) {
        this.slip(`'${c}' doesn't belong in front of an attribute`);
        this.pos++;
      } else {
        return attributes;
      }
      this.headerEnd = this.pos;
      this.whitespace();
    }
  }

  /** Whether the character can only be a slip, since an attribute follows it. */
  isStrayBeforeAttribute(c) {
    if (c === undefined || !'=?!&]}'.includes(c) || !this.ahead.isAttribute(this.pos + 1)) {
      return false;
    }
    if (c === '=') return true;
    return c === ']' || c === '}' ? !this.inDoctype && !this.placement.root
      : isSpace(this.text.charCodeAt(this.pos + 1));
  }

  /** Reads what comes after the '=', in quotes or not. */
  attributeValue(name) {
    const { text } = this;
    const { start } = name;
    const after = this.pos;
    const gap = this.inside();
    const valueStart = this.pos;
    const attribute = (value) =>
      ({ name, value, start, end: this.pos, valueStart, specified: true });
    if (this.peek() === QUOTE) {
      const read = attribute(this.string('attribute'));
      read.end = this.pos;
      this.checkSeparated();
      return read;
    }
    const sameLine = !/[\r\n]/.test(gap);
    const problem = `expected text in double quotes but found ${this.show()}`;
    if (text[valueStart] === "'") {
      const end = text.indexOf("'", valueStart + 1);
      if (end >= 0 && !spansLines(text, valueStart, end)) {
        this.slip(problem, start, end + 1);
        this.pos++;
        const value = this.contents(end);
        this.pos++;
        return attribute(value);
      }
    }
    const end = sameLine && text[valueStart] !== '=' ? bareValueEnd(text, valueStart) : -1;
    if (end < 0) {
      this.slip(problem, start, after);
      const read = attribute('');
      read.end = after;
      return read;
    }
    this.slip(problem, start, end);
    const quoted = text[end - 1] === '"';
    const value = this.contents(quoted ? end - 1 : end);
    if (quoted) this.pos++;
    return attribute(value);
  }

  /** Works out what the prefixes of an element and its attributes mean, declaring what isn't. */
  names(node, parent) {
    const { name } = node;
    const place = name.start;
    if (name.prefix === 'xmlns') {
      this.report("an element can't have the prefix 'xmlns'", place, name.end);
      Object.assign(name, { text: name.local, prefix: '', start: name.end - name.local.length });
    }
    this.withDefaults(node);
    node.declared = [];
    const kept = [];
    for (const attribute of node.attributes) {
      const prefix = declaredPrefix(attribute.name.text);
      if (prefix !== null) {
        const problem = this.declarationProblem(prefix, attribute.value);
        if (problem !== null) {
          this.report(problem, attribute.start, attribute.end, { place });
          this.undeclared.add(prefix); // One message is enough.
          continue;
        }
        attribute.declares = {
          prefix, uri: attribute.value, element: node, attribute, outer: parent.bindings.get(prefix),
        };
        node.declared.push(attribute.declares);
      }
      kept.push(attribute);
    }
    node.attributes = kept;
    node.bindings = node.declared.length === 0 ? parent.bindings
      : new Map([...parent.bindings, ...node.declared.map((b) => [b.prefix, b])]);

    node.binding = this.resolve(node, name, place);
    const expanded = new Set();
    for (const a of [...node.attributes]) {
      a.value = DtdSyntax.normalize(a.type, a.value);
      if (a.declares || a.name.prefix === '') continue;
      a.binding = this.resolve(node, a.name, place);
      const key = `{${a.binding.uri}}${a.name.local}`;
      if (expanded.has(key)) {
        this.report(`the attribute '${a.name.local}' in the namespace '${a.binding.uri}' appears twice,`
          + ' under different prefixes', a.name.start, a.name.end, { place });
        node.attributes = node.attributes.filter((b) => b !== a);
      }
      expanded.add(key);
    }
  }

  /** What the prefix means. One missing declaration can touch every line, so it is said once. */
  resolve(node, { prefix, start }, place) {
    const binding = node.bindings.get(prefix);
    if (binding && (binding.uri !== '' || prefix === '')) return binding;
    this.report(`the prefix '${prefix}' is not declared`, start, start + prefix.length,
      { place, minor: this.undeclared.has(prefix) });
    this.undeclared.add(prefix);
    const made = {
      prefix, uri: `urn:undeclared:${prefix}`, element: node, attribute: null, outer: undefined,
    };
    node.attributes = node.attributes.filter((a) => a.declares?.prefix !== prefix);
    node.declared = [...node.declared.filter((b) => b.prefix !== prefix), made];
    node.bindings = new Map([...node.bindings, [prefix, made]]);
    return made;
  }

  // ------------------------------------------------------------------------------------- Strings

  value() {
    if (this.peek() !== QUOTE) {
      throw this.error(`expected text in double quotes but found ${this.show()}`);
    }
    const value = this.string('value');
    this.checkSeparated();
    return value;
  }

  checkSeparated() {
    if (this.peek() !== QUOTE && !this.atName()) return;
    this.slip((this.peek() === QUOTE ? 'text' : 'a name')
      + ' needs whitespace between it and the value in front of it');
  }

  string(kind) {
    const start = this.pos;
    this.quotes.inDoctype = this.inDoctype;
    const { end, closed } = this.quotes.end(start, kind, this.top.repairs.length > 0);
    this.pos++;
    if (end < 0) {
      this.slip('this quote opens nothing', start);
      return '';
    }
    if (!closed) {
      const { line } = this.lines.at(start);
      this.slip(`the text that opened on line ${line + 1} never closes`, start, end);
      this.top.repairs.at(-1).repairedAt = end;
      this.cutOff ||= end === this.text.length;
    }
    const value = this.contents(end);
    if (closed) this.pos++;
    return value;
  }

  /** Reads the text up to a place, with its escapes resolved and only what XML can hold. */
  contents(stop) {
    const { text } = this;
    const special = this.xml11 ? /[\\\r\x01-\x08\x0b\x0c\x0e-\x1f]/g : /[\\\r]/g;
    const from = this.pos;
    const raw = text.slice(from, stop);
    let value = '';
    while (true) {
      special.lastIndex = this.pos - from;
      const found = special.exec(raw);
      if (found === null) break;
      const at = from + found.index;
      value += text.slice(this.pos, at);
      this.pos = at + 1;
      if (text[at] === '\r') {
        if (text[this.pos] === '\n' && this.pos < stop) this.pos++;
        value += '\n';
      } else if (text[at] === '\\') {
        const { unit, length } = this.escaped(stop);
        if (length === 0) {
          this.slip(`unknown escape: \\ followed by ${this.pos < stop ? this.show() : 'the end of the'
            + ' text'}`, at, this.pos + 1);
        }
        value += unit;
        this.pos += length;
      } else {
        this.slip(`the character ${hex(text.charCodeAt(at))} has to be escaped`, at);
        value += text[at];
      }
    }
    value += text.slice(this.pos, stop);
    this.pos = stop;
    return this.legal(value, stop);
  }

  /** What the escape here stands for, and its length after the backslash, which is 0 if it is none. */
  escaped(stop) {
    const c = this.pos < stop ? this.text[this.pos] : '';
    const simple = { '"': '"', '\\': '\\', '/': '/', n: '\n', r: '\r', t: '\t' }[c]
      ?? (this.xml11 ? { b: '\b', f: '\f' }[c] : undefined);
    if (simple !== undefined) return { unit: simple, length: 1 };
    const digits = this.text.slice(this.pos + 1, this.pos + 5);
    if (c === 'u' && this.pos + 5 <= stop && /^[0-9a-fA-F]{4}$/.test(digits)) {
      return { unit: String.fromCharCode(parseInt(digits, 16)), length: 5 };
    }
    return { unit: '\\', length: 0 };
  }

  /** The text without what XML can't hold. Java says so where the text ends. */
  legal(text, place) {
    let legal = '';
    let first = null;
    for (const c of text) {
      const allowed = isChar(c.codePointAt(0), this.xml11);
      legal += allowed ? c : UNKNOWN;
      if (!allowed) first ??= c.codePointAt(0);
    }
    if (first !== null) {
      this.slip(`the character ${hex(first)} can't appear in XML`, Math.max(0, place - 1), place, place);
    }
    return legal;
  }
}
