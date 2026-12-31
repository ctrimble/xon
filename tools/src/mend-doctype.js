/**
 * Reads a broken DOCTYPE, by the rules in ../../spec/RECOVERY.md, and one that is written as before
 * version 0.5. The Java reader's DoctypeMender does the same, so a change here belongs there too.
 */
import {
  MarkupError, XonDoctypeReader, declarationMarkup, externalIdMarkup, oldDeclarationProblem,
} from '../../js/xon.js';
import { DtdSyntax, externalIdProblem, isNameStart, isNcName, isSpace } from './chars.js';
import { isComment, isInstruction, lineEnd, ncNameEnd, skipSpace } from './ahead.js';
import { Doctype } from './doctype.js';
import { Mistake } from './mistake.js';
import { OLD_DOCTYPE } from './read.js';

export class DoctypeMender extends Doctype {
  constructor(mender) {
    super(mender);
    this.mender = mender;
    /** Entities whose only declaration was dropped, so that using them is no news. */
    this.droppedEntities = new Set();
    /** Whether all of this is written as before version 0.5, which has been said. */
    this.old = false;
    /** What to change in an old one, so that it is as it should be: { start, end, text }. */
    this.edits = [];
    this.unclosed = false;
    /** Where the declaration in the old form that is being read ends. */
    this.oldEnd = 0;
  }

  doctype() {
    const { start } = this;
    this.pos += '<!DOCTYPE'.length;
    let name = null;
    let ids = [null, null];
    let mistaken = false;
    const { text } = this;
    this.text = text.slice(0, this.headerEnd(true));
    try {
      this.needSpace('after <!DOCTYPE');
      name = this.qName("the DOCTYPE's root element name");
      let next = skipSpace(text, this.pos);
      if (next > this.pos && /^(?:PUBLIC|SYSTEM)$/.test(this.text.slice(next, next + 6))) {
        this.pos = next;
        ids = this.externalId(false);
        next = skipSpace(text, this.pos);
      }
      if (text[next] !== '[' && text[next] !== '>' && !this.isDeclaration(next, text)) {
        throw this.error("expected '>' at the end of the DOCTYPE");
      }
      this.text = text;
      this.pos = next;
    } catch (e) {
      if (!(e instanceof Mistake)) throw e;
      this.text = text;
      const end = name === null ? this.mender.ahead.doctypeEnd(this.pos) : this.headerEnd();
      this.mender.report(e.message, start, Math.max(end, this.pos));
      this.pos = end < 0 ? lineEnd(this.text, this.pos) : end;
      if (name === null) return;
      mistaken = true;
    }
    this.undeclaredEntitiesAllowed = ids[1] !== null && !this.standalone;
    let subset = this.take('[');
    const next = skipSpace(text, this.pos);
    if (!subset && this.isDeclaration(next)) {
      this.pos = next;
      this.mender.report("the '[' in front of the declarations is missing", next, next + 2,
        { repairedAt: next });
      subset = true;
    }
    this.send('startDTD', name, ...ids);
    const ends = !subset || this.declarations();
    const space = subset ? skipSpace(this.text, this.pos) : this.pos;
    if (ends && this.text[space] === '>') {
      this.pos = space + 1;
    } else if (ends && (subset || !mistaken)) {
      this.mender.report("the '>' at the end of the DOCTYPE is missing", this.pos - 1, this.pos,
        { place: this.pos, repairedAt: this.pos });
    }
    this.send('endDTD');
  }

  /**
   * Where the declarations open or the DOCTYPE ends, or else the line. `wrapped` is whether that can
   * be in another line, as it can until a quote is missing.
   */
  headerEnd(wrapped = false) {
    let i = this.pos;
    let goesOn = wrapped;
    while (i < this.text.length && !'[>'.includes(this.text[i])
      && (goesOn ? this.text[i] !== '<' || i === this.pos : !'\n\r'.includes(this.text[i]))) {
      const next = this.stringEnd(i);
      goesOn &&= next > i + 1 || !'"\''.includes(this.text[i]);
      i = next;
    }
    return i;
  }

  isDeclaration(i, text = this.text) {
    return /^<!(?:ELEMENT|ATTLIST|ENTITY|NOTATION)/.test(text.slice(i, i + 10));
  }

  /** Whether the '>' here ends the DOCTYPE, because no declaration comes after it. */
  endsHere() {
    const next = skipSpace(this.text, this.pos + 1);
    return !this.old && !']%'.includes(this.text[next] ?? ' ') && !this.text.startsWith('<!--', next)
      && !this.isDeclaration(next);
  }

  /**
   * The place after the string that opens here. It is one character on if there is none, or if its
   * quote rather seems to be a slip: what closes it is on another line, and right in front of more
   * text.
   */
  stringEnd(open) {
    const quote = this.text[open];
    if (quote !== '"' && quote !== "'") return open + 1;
    const close = this.text.indexOf(quote, open + 1);
    if (close < 0) return open + 1;
    const after = this.text[close + 1];
    return lineEnd(this.text, open) > close || after === undefined || ' \t\r\n>'.includes(after)
      ? close + 1 : open + 1;
  }

  /** Reads what is left of a DOCTYPE from before version 0.5, whose name comes next. */
  readOld() {
    const { mender, start } = this;
    const old = mender.report(OLD_DOCTYPE, start, this.pos);
    let subset;
    this.outside(() => {
      mender.inside();
      const name = mender.qName("the DOCTYPE's root element name");
      const { attributes, values } = mender.options('a doctype', ['public', 'system']);
      const problem = externalIdProblem(...values, false, this.xml11);
      const end = attributes.at(-1)?.end ?? name.end;
      if (problem !== null) {
        mender.report(problem, start, end, { place: mender.here() });
        values.fill(null);
      }
      this.undeclaredEntitiesAllowed = values[1] !== null && !this.standalone;
      if (!mender.nextElement && this.text[mender.pos] === '{') mender.curly();
      subset = !mender.nextElement && '[{'.includes(this.text[mender.pos] ?? ' ');
      mender.placeComments();
      this.names = [name];
      this.headerText = `<!DOCTYPE ${name.text}${externalIdMarkup(...values)}`;
      this.node = mender.add('doctype', start, {
        name, values, children: [], open: subset ? mender.pos : -1, close: -1, end,
        bindings: mender.top.bindings,
      });
      this.edits.push({ start, end, text: this.headerText });
      if (subset) mender.pos++;
      mender.parent = this.node;
    });
    if (subset) {
      this.old = true;
      const closed = this.declarations();
      this.old = false;
      this.node.end = closed ? this.pos
        : this.lastEnd();
      this.edits.push(closed ? { start: this.pos - 1, end: this.pos, text: ']>' }
        : { start: this.node.end, end: this.node.end, text: ']>' });
    } else {
      this.edits.push({ start: this.node.end, end: this.node.end, text: '>' });
    }
    mender.parent = this.node.parent;
    mender.pos = this.pos;
    old.end = this.node.end;
    old.replacement = this.edited(start, old.end);
    old.title = 'Write it as <!DOCTYPE ...>';
  }

  edited(from, to) {
    let text = '';
    let at = from;
    for (const edit of this.edits.sort((a, b) => a.start - b.start)) {
      if (edit.start < at || edit.end > to) continue;
      text += this.text.slice(at, edit.start) + edit.text;
      at = edit.end;
    }
    return text + this.text.slice(at, to);
  }

  /** Notes a repair, or in an old DOCTYPE only what to change. */
  rewrite(message, start, end, replacement, title) {
    if (this.old) this.edits.push({ start, end, text: replacement });
    else this.mender.report(message, start, end, { replacement, title });
  }

  /** Reads the declarations and the bracket after them. False if that is missing. */
  declarations() {
    const { mender, text } = this;
    this.inSubset = true;
    let closed = null;
    while (closed === null) {
      this.pos = skipSpace(text, this.pos);
      const c = text[this.pos];
      if (mender.nextElement || (c !== undefined && isNameStart(text.codePointAt(this.pos)))) {
        const { name } = this.node;
        mender.report('the end of the DOCTYPE is missing in front of this element', name.start,
          name.end, { place: mender.nextElement ? mender.nextElement.name.start : this.pos,
            repairedAt: this.pos });
        this.unclosed = true; // It ends with its last declaration.
        closed = false;
      } else if (c === '>' && this.endsHere()) {
        mender.report("the ']' at the end of the declarations is missing", this.pos, this.pos + 1,
          { repairedAt: this.pos });
        closed = true;
      } else if (c === undefined) {
        const { name } = this.node;
        mender.report('the document ends inside the DOCTYPE', name.start, name.end,
          { place: this.pos, repairedAt: this.pos, minor: mender.cutOff });
        this.unclosed = true; // It ends with its last declaration.
        closed = false;
      } else if (c === ']' || c === '}') {
        if (c === '}') this.outside(() => mender.curly());
        this.node.close = this.pos++;
        closed = true;
      } else {
        this.start = this.pos;
        this.mendDeclaration(c);
      }
    }
    this.inSubset = false;
    return closed;
  }

  /** Where what is there of it ends, if its own end is missing. */
  lastEnd() {
    const { name, open, children } = this.node;
    return Math.max(name.end, open + 1, children.at(-1)?.end ?? 0);
  }

  closed() {
    super.closed();
    if (this.unclosed) {
      this.node.end = this.lastEnd();
    }
  }

  mendDeclaration(c) {
    const { mender, start, text } = this;
    if (isComment(text, start) || c === '#') {
      const at = this.node.children.length;
      this.outside(() => mender.comment());
      if (c !== '#') {
        this.rewrite('a comment in a DOCTYPE is written <!-- text -->, as in XML, not /* text */',
          start, this.pos, `<!--${this.node.children[at].value}-->`, 'Write it as <!-- -->');
      }
    } else if (this.at('<!--')) {
      this.outside(() => mender.xmlComment());
    } else if (isInstruction(text, start)) {
      this.outside(() => mender.instruction());
    } else if (c === '?') {
      this.outside(() => mender.oldInstruction());
    } else if (c === '&' || (c === '%' && ncNameEnd(text, start + 1) > start + 1)) {
      this.mendReference(c);
    } else if (c === '!') {
      this.mendOldDeclaration();
    } else if (this.at('<!')) {
      this.markupDeclaration();
    } else if (c === '"') {
      this.outside(() => {
        mender.slip('text among the declarations', start);
        mender.string('value');
      });
    } else if (c === '[' || c === '{') {
      mender.slip(`a stray '${c}' among the declarations`, start);
      this.pos++;
    } else {
      this.outside(() => mender.dropStray());
    }
  }

  /** Reads a declaration on its own, so that a mistake in it goes no further. */
  markupDeclaration() {
    const { text, start } = this;
    const end = this.declarationEnd(start);
    this.text = text.slice(0, end);
    this.names = [];
    this.calls = [];
    this.declaring = null;
    try {
      super.markup();
      this.text = text;
    } catch (e) {
      this.drop(e, start, end);
      this.text = text;
      this.pos = end;
      this.add();
    }
  }

  /** Leaves out what a mistake makes unreadable. What was read before it stays. */
  drop(mistake, start, end) {
    if (!(mistake instanceof Mistake)) throw mistake;
    while (this.inputs.length > 0) this.leaveEntity();
    if (this.declaring !== null) this.droppedEntities.add(this.declaring);
    this.mender.slip(mistake.message, start, end);
  }

  /** Where the declaration ends that opens here, or where it seems to be meant to end. */
  declarationEnd(start) {
    const { text } = this;
    if (text[start + 2] === '[') {
      const close = text.indexOf(']]>', start);
      return close < 0 ? lineEnd(text, start) : close + 3;
    }
    let i = start + 2;
    while (i < text.length && text[i] !== '>' && text[i] !== '<'
      && !(text[i] === ']' && text[skipSpace(text, i + 1)] === '>')) i = this.stringEnd(i);
    if (text[i] === '>') return i + 1;
    if (i >= text.length) i = lineEnd(text, start);
    while (isSpace(text.charCodeAt(i - 1))) i--;
    return i;
  }

  show() {
    return this.inputs.length === 0 && this.pos >= this.text.length
      && this.text.length < this.whole.length ? 'its end' : super.show();
  }

  endDeclaration(what) {
    this.skipSpace();
    if (this.inputs.length === 0 && this.pos >= this.text.length) {
      this.mender.report(`the '>' at the end of the declaration of ${what} is missing`, this.start,
        this.pos, { repairedAt: this.pos });
      return;
    }
    super.endDeclaration(what);
  }

  mendReference(c) {
    const { mender, start } = this;
    this.pos++;
    const oldParameter = c === '&' && this.take('%');
    if (ncNameEnd(this.text, this.pos) === this.pos) {
      mender.slip("'&' needs a name right after it", start);
      return;
    }
    const name = '%' + this.ncName('an entity name');
    const closed = this.take(';');
    if (c === '&' && !oldParameter) {
      mender.report('a reference among the declarations is to a parameter entity, like %name;', start,
        this.pos);
      return;
    }
    if (oldParameter || !closed) {
      this.rewrite(`a reference to a parameter entity is written ${name}; in XON, as in XML`, start,
        this.pos, `${name};`, `Write it as ${name};`);
    }
    this.names = [];
    this.calls = [];
    const mistake = this.mistakeIn(name);
    if (mistake !== null) {
      mender.slip(`${mistake}. This is in the text of '${name}'`, start, this.pos);
      return;
    }
    this.refer(name);
    this.readEntity();
    this.add();
  }

  /** The first mistake in what the reference stands for, or null. */
  mistakeIn(name) {
    const other = new XonDoctypeReader('', {});
    Object.assign(other, {
      xml11: this.xml11, standalone: this.standalone,
      undeclaredEntitiesAllowed: this.undeclaredEntitiesAllowed,
      generalEntities: new Map(this.generalEntities),
      parameterEntities: new Map(this.parameterEntities),
    });
    try {
      other.refer(name);
      other.readEntity();
      return null;
    } catch (e) {
      if (!(e instanceof MarkupError)) throw e;
      return e.message;
    }
  }

  // Declarations as before version 0.5, which look like elements

  mendOldDeclaration() {
    const { mender, start } = this;
    const keyword = this.wordAfterMark();
    const problem = oldDeclarationProblem(keyword);
    const before = this.node.children.length;
    const report = this.old ? null : mender.report(
      problem ?? `'!${keyword}' means nothing here`, start, start + 1 + keyword.length);
    this.names = [];
    this.calls = [];
    this.declaring = null;
    try {
      this.outside(() => {
        mender.pos++;
        mender.ncName('a declaration');
        mender.inside();
        this.readOldDeclaration(keyword);
      });
    } catch (e) {
      if (!(e instanceof Mistake)) throw e;
      if (this.old || problem !== null) this.drop(e, start, Math.max(mender.here(), start + 1));
      mender.skipDeclaration(start);
      this.pos = mender.pos;
      return;
    }
    const end = this.oldEnd;
    this.pos = mender.pos;
    mender.pos = end;
    mender.add('declaration', start, {
      keyword: { element: 'ELEMENT', attribute: 'ATTLIST', entity: 'ENTITY', notation: 'NOTATION' }[keyword],
      names: this.names, calls: this.calls, end,
    });
    mender.pos = this.pos;
    const comments = this.node.children.slice(before, -1).map((n) => `<!--${n.value}--> `);
    const replacement = comments.join('') + declarationMarkup(this.calls[0], this.xml11);
    if (this.old) {
      this.edits.push({ start, end, text: replacement });
    } else {
      Object.assign(report,
        { end, replacement, title: `Write it as ${replacement.slice(0, replacement.indexOf(' '))} ...>` });
    }
  }

  readOldDeclaration(keyword) {
    const { mender } = this;
    const reject = (reason) => mender.reject(reason);
    switch (keyword) {
      case 'element': {
        this.names = [mender.qName('an element name')];
        mender.inside();
        const written = mender.value();
        const model = DtdSyntax.compact(written);
        reject(DtdSyntax.modelProblem(model));
        reject(DtdSyntax.spacingProblem(written));
        this.calls = [['elementDecl', this.names[0].text, model]];
        this.oldEnd = mender.pos;
        break;
      }
      case 'attribute': this.readOldAttribute(); break;
      case 'entity': this.readOldEntity(); break;
      case 'notation': {
        const name = mender.simpleName('a notation name');
        const { attributes, values } = mender.options('a notation', ['public', 'system']);
        reject(externalIdProblem(...values, true, this.xml11));
        this.names = [name];
        this.calls = [['notationDecl', name.text, ...values]];
        this.oldEnd = attributes.at(-1)?.end ?? name.end;
        break;
      }
      default:
        throw mender.error('a declaration is <!ELEMENT, <!ATTLIST, <!ENTITY or <!NOTATION, not'
          + ` '!${keyword}'`);
    }
  }

  readOldAttribute() {
    const { mender } = this;
    const element = mender.qName('an element name');
    mender.inside();
    const name = mender.qName('an attribute name');
    const { attributes, values: [written, use, given] } =
      mender.options('an attribute declaration', ['type', 'use', 'default']);
    const type = DtdSyntax.compact(written ?? 'CDATA');
    mender.reject(DtdSyntax.attributeProblem(type, use, given));
    mender.reject(DtdSyntax.spacingProblem(written ?? 'CDATA'));
    const value = given === null ? null : DtdSyntax.normalize(type, given);
    this.names = [element, name];
    this.attributeDeclaration(element.text, name.text, type, use, value);
    this.oldEnd = attributes.at(-1)?.end ?? name.end;
  }

  readOldEntity() {
    const { mender } = this;
    const start = mender.pos;
    if (this.text[start] === '%') mender.pos++;
    const name = this.text[start] === '%' ? '%' + mender.ncName('an entity name')
      : mender.ncName('an entity name');
    this.declaring = name;
    this.names = [{ text: name, prefix: '', local: name, start, end: mender.pos }];
    mender.inside();
    if (this.text[mender.pos] === '"') {
      const value = mender.value();
      this.oldEnd = mender.pos;
      this.declareEntity(name, { value });
      this.calls = [['internalEntityDecl', name, value]];
      return;
    }
    const { attributes, values } = mender.options('an entity', ['public', 'system', 'notation']);
    const [publicId, systemId, notation] = values;
    if (systemId === null) {
      throw mender.error(`the entity '${name}' needs its text or a system identifier`);
    }
    mender.reject(externalIdProblem(publicId, systemId, false, this.xml11));
    if (notation !== null && (name.startsWith('%') || !isNcName(notation))) {
      throw mender.error(`'${notation}' can't be the notation of '${name}'`);
    }
    this.oldEnd = attributes.at(-1).end;
    this.declareEntity(name, notation === null ? {} : { unparsed: true });
    this.calls = [notation === null ? ['externalEntityDecl', name, publicId, systemId]
      : ['unparsedEntityDecl', name, ...values]];
  }
}
