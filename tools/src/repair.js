/**
 * Decides how a broken file is repaired: where a string without its closing quote ends (section 1 of
 * ../../spec/RECOVERY.md), and which bracket is missing or too many (sections 4 and 5). The Java
 * reader's BestEffortParser and Placement do the same, so a change here belongs there too. mend.js
 * makes the small repairs, and calls on this.
 */
import { isSpace } from './chars.js';
import { isComment, isParameter, lineEnd, nameEnd, ncNameEnd, referenceEnd, skipSpace, spansLines } from './ahead.js';

/** How far to read ahead when it isn't clear where a string ends. */
const READ_AHEAD = 65536;
/** How much of a string to search for structure that was meant to come after it. */
const STRING_END = 1000;

// Only XML's whitespace counts. JavaScript's \s has more.
const SPACE = String.raw`[ \t\n\v\f\r]`;
const NAME = String.raw`[^ \t\n\v\f\r\[\]{}="#?!&,;]+`;
const BRACKETS = new RegExp(`(?:${SPACE}*[[\\]])+${SPACE}*$`);
const STRUCTURE = new RegExp(`(?:${SPACE}*\\])*${SPACE}+${NAME}${SPACE}*[=\\[]${SPACE}*$`);
const MORE_STRUCTURE =
  new RegExp(`(?:${SPACE}*\\])*${SPACE}+${NAME}${SPACE}+${NAME}${SPACE}*=${SPACE}*$`);


// ------------------------------------------------------------------------------------- Text ahead

/** The quote that closes the string that opens here, or -1. */
function closing(text, open) {
  for (let i = open + 1; i < text.length; i++) {
    if (text[i] === '"') return i;
    if (text[i] === '\\') i++;
  }
  return -1;
}

/**
 * The end of the line, less whitespace and the brackets that were meant to come after it. If `ahead`
 * is given, also less a comment at the end of the line, or the end of an instruction that opened
 * before this.
 */
export function contentEnd(text, from, ahead = null) {
  let end = ahead ? lastComment(text, from, ahead) : lineEnd(text, from);
  let opened = text.slice(from, end).includes('[');
  while (end > from) {
    const last = text[end - 1];
    if (last === '[') opened = text.slice(from, end - 1).includes('[');
    else if (!isSpace(last.charCodeAt(0)) && (last !== ']' || opened)) break;
    end--;
  }
  const line = text.slice(from, end);
  return ahead && line.endsWith('?>') && !line.includes('<?') ? end - 2 : end;
}

/**
 * Where the line ends, or where the last thing on it starts if that is a comment, after space or a
 * bracket.
 */
function lastComment(text, from, ahead) {
  const end = lineEnd(text, from);
  let checked = from; // A comment that opens before this ends where one did that isn't the last.
  for (let i = text.indexOf('/', from); i >= 0 && i < end; i = text.indexOf('/', i + 1)) {
    if (!isComment(text, i) || !' \t\r\n[]'.includes(text[i - 1])) continue;
    if (text[i + 1] === '/') return i;
    const close = i >= checked ? ahead.commentEnd(i) : -1;
    if (close < 0) continue;
    checked = close;
    if (close <= end && /^[ \t]*$/.test(text.slice(close, end))) return i;
  }
  return end;
}

/**
 * Where a value without an opening quote ends, or -1 if there is none. That is after the closing
 * quote, if the line has one that fits, and otherwise at the end of the word.
 */
export function bareValueEnd(text, i) {
  let word = i;
  while (word < text.length && !' \t\r\n"[]{}='.includes(text[word])) word++;
  if (word === i || (word === i + 1 && '#?!&'.includes(text[i]))) return -1;
  let quote = word;
  while (quote < text.length && text[quote] !== '\n' && text[quote] !== '\r' && text[quote] !== '"'
    && quote - word < STRING_END) quote++;
  if (text[quote] === '"') {
    const after = text[quote + 1];
    const value = text.slice(i, quote);
    if ((after === undefined || ' \t\r\n[]'.includes(after))
      && !BRACKETS.test(value) && !STRUCTURE.test(value)) return quote + 1;
  }
  if (text[skipSpace(text, word)] === '=') return -1;
  return text[word] === '"' ? word + 1 : word;
}

// ----------------------------------------------------------------------------------------- Strings

/** Finds where strings end. What a string is, 'text', 'attribute' or 'value', settles what may follow. */
export class Quotes {
  constructor(ahead) {
    this.text = ahead.text;
    this.ahead = ahead;
    /** Reading ahead has found nothing wrong up to here, so the strings up to here stand. */
    this.clean = 0;
    /** Where reading ahead found something wrong, which is still to come. */
    this.mistakeAhead = -1;
    /** Whether the strings asked about are in the doctype. */
    this.inDoctype = false;
    /** Whether they are in the <?xml ?>, whose end can touch a closing quote. */
    this.inProperties = false;
  }

  /**
   * Where the string that opens here ends: { end, closed }, with end before the closing quote. It is
   * -1 if the opening quote should not be there. `broken` is whether something has been repaired.
   */
  end(start, kind, broken) {
    const close = closing(this.text, start);
    if (close >= 0 && (close < this.clean || !this.isDoubtful(start, close)
      || this.inProperties && this.text.startsWith('?>', close + 1) && !spansLines(this.text, start, close))) {
      return { end: close, closed: true };
    }
    if (close >= 0 && !broken && start > this.mistakeAhead) {
      const mistake = this.readable(close + 1, kind, false);
      if (mistake === Infinity) return { end: close, closed: true };
      this.mistakeAhead = mistake;
    }
    if (close < 0 && !/[[\]=]/.test(this.text.slice(start + 1))) {
      return { end: this.text.length, closed: false };
    }
    let best = close;
    let furthest = close < 0 ? start : this.readable(close + 1, kind, true);
    for (const candidate of this.candidates(start, close)) {
      const reach = candidate === start ? this.readable(start + 1, null, true)
        : this.readable(candidate, kind, true);
      if (reach > furthest) {
        furthest = reach;
        best = candidate;
      }
    }
    if (best === start) return { end: -1, closed: false };
    if (best < 0) return { end: this.text.length, closed: false };
    return { end: best, closed: best === close };
  }

  isDoubtful(open, close) {
    const after = this.text[close + 1];
    return (after !== undefined && !' \t\r\n[]'.includes(after)) || spansLines(this.text, open, close);
  }

  /** Where else the string may end, best first. Its start stands for a quote that shouldn't be there. */
  candidates(start, close) {
    const { text } = this;
    const end = close < 0 ? text.length : close;
    const from = Math.max(start + 1, end - STRING_END);
    const tail = text.slice(from, end);
    const found = close < 0 || spansLines(text, start, close)
      ? [contentEnd(text, start + 1, this.ahead)] : [];
    for (const structure of [BRACKETS, STRUCTURE, MORE_STRUCTURE]) {
      const match = structure.exec(tail);
      if (match) found.push(from + match.index);
    }
    return [...found, start];
  }

  /**
   * How far the document can be read from here, looking only at which token may follow which.
   *
   * @param kind the string that would have ended here, or null if there was none
   * @param toDoubt whether a string that is doubtful itself is far enough
   */
  readable(i, kind, toDoubt) {
    const { text } = this;
    const start = i;
    let attributesMayFollow = kind === null || kind === 'attribute';
    let declaration = false; // Its next string is its value, and no text.
    let prolog = this.inDoctype;
    let afterValue = kind === 'attribute' || kind === 'value';
    const stringEnd = (open) => {
      const quote = text[open] === '"' ? closing(text, open) : -1;
      return quote < 0 ? -1 : quote + 1;
    };
    while (i - start < READ_AHEAD) {
      const from = i;
      i = skipSpace(text, i);
      const touching = i === from && afterValue;
      const c = text[i];
      if (c === undefined) {
        if (!toDoubt) this.clean = Infinity;
        return Infinity;
      }
      const token = i;
      const name = nameEnd(text, i);
      if (name > i) {
        if (touching) return token;
        const equals = skipSpace(text, name);
        afterValue = text[equals] === '=';
        if (afterValue) {
          const value = skipSpace(text, equals + 1);
          if (!attributesMayFollow) i = -1;
          else i = toDoubt && text[value] !== '"' ? bareValueEnd(text, value) : stringEnd(value);
        } else {
          i = name;
        }
        attributesMayFollow = true;
      } else if (c === '&') {
        i = referenceEnd(text, i, toDoubt);
        attributesMayFollow = false;
        afterValue = false;
        declaration = false;
      } else if (c === '!') { // As the prolog was before version 0.5.
        const end = ncNameEnd(text, i + 1);
        i = toDoubt && end > i + 1 ? end : -1;
        attributesMayFollow = true;
        afterValue = false;
        declaration = true;
        prolog = true;
      } else if (c === '%') {
        i = prolog && isParameter(text, i) ? referenceEnd(text, i, toDoubt) : -1;
        afterValue = false;
      } else if (attributesMayFollow && text.startsWith('?>', i)) { // The end of <?xml.
        i += 2;
        attributesMayFollow = false;
        afterValue = false;
      } else if (c === '?') {
        // What an old instruction is read as. Its string comes next.
        const end = ncNameEnd(text, i + 1);
        const xml = text.slice(i + 1, end) === 'xml';
        i = toDoubt && end > i + 1 ? end : -1;
        attributesMayFollow = xml;
        afterValue = false;
        declaration = !xml;
      } else {
        afterValue = false;
        if (c === '"') {
          i = touching ? -1 : stringEnd(i);
          afterValue = declaration;
        } else if (c === '[') {
          i = attributesMayFollow ? i + 1 : -1;
        } else if (c === ']') {
          i++;
        } else if (c === '/') {
          i = isComment(text, i) ? this.ahead.commentEnd(i) : -1;
        } else if (c === '#') {
          // What an old comment is read as.
          const value = skipSpace(text, i + 1);
          if (!toDoubt) i = -1;
          else i = text[value] === '"' ? stringEnd(value) : lineEnd(text, i);
        } else if (c === '<') {
          i = text.startsWith('<!DOCTYPE', i) ? this.ahead.doctypeEnd(i)
            : toDoubt && text.startsWith('<!--', i) ? this.ahead.xmlCommentEnd(i)
              : this.ahead.instructionEnd(i);
        } else {
          i = -1;
        }
        attributesMayFollow = false;
        declaration = false;
      }
      if (i < 0) return token;
      const holdsString = c !== '/' && (c !== '#' || text[skipSpace(text, token + 1)] === '"');
      if (toDoubt && holdsString && text[i - 1] === '"') {
        const open = text.indexOf('"', token);
        if (this.isDoubtful(open, i - 1)) return i;
      }
    }
    if (!toDoubt) this.clean = Math.max(this.clean, i);
    return Infinity;
  }
}

// ---------------------------------------------------------------------------------------- Brackets

/** How many items to hold before giving up on the indentation. */
const LIMIT = 100000;
/** How many brackets too many to look for. Each one goes through all that is held again. */
const SEARCHES = 100;

/** How wide the whitespace is that a line starts with, and whether it reaches this offset. */
export function indentation(text, lineStart, offset) {
  let width = 0;
  let i = lineStart;
  while (i < offset && isSpace(text.charCodeAt(i))) {
    width = text[i] === '\t' ? (Math.floor(width / 8) + 1) * 8 : width + 1;
    i++;
  }
  return { indent: width, startsLine: i === offset };
}

/**
 * Makes sure that every bracket has a partner, and sends what it is sure of. While the indentation
 * disagrees with the brackets, nodes are held here. If the brackets turn out to add up, everything is
 * sent as it was written. If not, the indentation says where the mistake probably is.
 *
 * The items are nodes and ']'s in order: { kind, offset, end, line, startsLine, indent, empty, node },
 * where kind is 'start' or 'end' of an element, 'group' for a '[' that follows no name, 'aside' for a
 * comment or an instruction, or 'text'. An empty element has an 'end' with no offset right after its
 * start.
 *
 * The host is what reads the document: it has send(item) and report(message, start, end, more).
 */
export class Placement {
  constructor(host) {
    this.host = host;
    /** Text in front of the root, which goes into it. */
    this.early = [];
    this.root = null;
    this.top = null;
    this.numbers = 0;
    /** What has been read but not sent: all since the first doubt, or since the root ended. */
    this.held = [];
    /** Where the root's end is in what is held, or -1 while it is open. */
    this.rootEnd = -1;
    this.doubting = false;
    /** The innermost open element, and the next number, when the doubt began. */
    this.topBefore = null;
    this.numbersBefore = 0;
    this.firstDoubt = null;
    /** An empty element that starts the line, and is one if the next is indented no further. */
    this.emptyElement = null;
    /** Brackets that will look right if the next line is indented no further. */
    this.unsettled = [];
    /** Whether there is more to the doubt than the unsettled brackets. */
    this.misplaced = false;
    /** Held brackets that look like one too many. */
    this.suspects = [];
    this.searches = 0;
    this.ignoreIndentation = false;
    this.gaveUpAt = null;
    /** The indentation of the first line, until another differs. */
    this.onlyIndent = -1;
    this.indented = false;
    /** Whether the root's own end was dropped, so that a new one is no news. */
    this.reopened = false;
  }

  put(item) {
    if (item.startsLine && (item.kind !== 'end' || item.offset !== undefined)) {
      this.indented ||= this.onlyIndent >= 0 && this.onlyIndent !== item.indent;
      this.onlyIndent = item.indent;
    }
    if (!this.root) this.putBeforeRoot(item);
    else if (this.rootEnd >= 0) this.putAfterRoot(item);
    else this.putInside(item);
  }

  putBeforeRoot(item) {
    if (item.kind === 'aside') {
      this.host.send(item);
    } else if (item.kind === 'text') {
      this.report('text is only allowed inside an element, in its [ ]', item);
      this.early.push(item);
    } else if (item.kind === 'end') {
      this.report("this ']' closes nothing", item);
    } else if (item.kind === 'start') {
      this.root = { parent: null, start: item, number: this.numbers++ };
      this.top = this.root;
      for (const early of this.early) this.host.send({ ...early, early: true });
      this.host.send(item);
    }
  }

  putAfterRoot(item) {
    if (item.kind === 'aside') {
      this.held.push(item);
    } else if (item.kind === 'end') {
      if (this.dropSuspect()) this.put(item);
      else this.report("this ']' closes nothing", item);
    } else {
      if (item.startsLine) this.settle(item.indent);
      if (!this.dropSuspect()) this.reopenRoot(item);
      this.put(item);
    }
  }

  reopenRoot(item) {
    const [end] = this.held.splice(this.rootEnd, 1);
    if (end.offset === undefined) {
      this.report('a document has only one root element', item);
    } else {
      this.report(`this ']' ends the root element '${this.root.start.node.name.text}', but more`
        + ` follows on line ${item.line + 1}${this.whereItLooksWrong()}`, end);
    }
    this.suspects = this.suspects.filter((s) => s !== end);
    this.rootEnd = -1;
    this.reopened = true;
    this.top = this.root;
    if (!this.doubting) this.release();
  }

  putInside(item) {
    let settled = false;
    const bracket = item.kind === 'end' && item.offset !== undefined;
    if (!this.ignoreIndentation) {
      const { start } = this.top;
      if (item.startsLine && item.kind !== 'end') {
        this.settle(item.indent);
        if (this.top.parent && item.indent <= start.indent) {
          this.doubt(item);
          this.misplaced = true;
        }
        if (item.empty) {
          this.doubt(item);
          this.emptyElement = item;
        }
      } else if (bracket && item.startsLine) {
        if (item.indent === start.indent) {
          this.emptyElement = null;
          this.suspects = this.suspects.filter((s) => !this.unsettled.some((u) => u.bracket === s));
          this.unsettled = [];
          if (this.doubting && !this.misplaced) this.trust();
          settled = this.doubting && this.top.number < this.numbersBefore;
        } else {
          this.doubt(item);
          this.misplaced = true;
          if (item.indent > start.indent) {
            this.suspects.push(item);
            this.unsettled = [];
          }
        }
      } else if (bracket && start.kind === 'start' && start.line < item.line) {
        this.doubt(item);
        this.suspects.push(item);
        this.unsettled.push({ bracket: item, indent: start.indent });
      }
    }
    if (item.kind === 'start' || item.kind === 'group') {
      this.top = { parent: this.top, start: item, number: this.numbers++ };
    } else if (item.kind === 'end') {
      if (!this.top.parent) this.rootEnd = this.held.length;
      this.top = this.top.parent;
    }
    if (this.doubting || this.rootEnd >= 0) this.held.push(item);
    else this.host.send(item);
    if (settled) {
      this.trust();
    } else if (this.held.length > LIMIT && this.rootEnd < 0) {
      this.gaveUpAt = this.firstDoubt;
      this.ignoreIndentation = true;
      this.trust();
    }
  }

  doubt(item) {
    if (this.doubting) return;
    this.doubting = true;
    this.topBefore = this.top;
    this.numbersBefore = this.numbers;
    this.firstDoubt = item;
  }

  /** The next line has begun, and shows whether the brackets at the end of the last one fit. */
  settle(indent) {
    this.misplaced ||= this.emptyElement !== null && indent > this.emptyElement.indent;
    this.emptyElement = null;
    for (const closing of this.unsettled) {
      if (indent <= closing.indent) this.suspects = this.suspects.filter((s) => s !== closing.bracket);
      else this.misplaced = true;
    }
    this.unsettled = [];
    if (this.doubting && !this.misplaced && this.rootEnd < 0) this.trust();
  }

  /** The brackets add up so far, so what is held is as it was written. */
  trust() {
    this.forget();
    if (this.rootEnd < 0) this.release();
  }

  forget() {
    this.doubting = false;
    this.misplaced = false;
    this.emptyElement = null;
    this.unsettled = [];
    this.suspects = [];
  }

  release() {
    for (const item of this.held) this.host.send(item);
    this.held = [];
  }

  /** Goes back to where the doubt began. */
  rewind() {
    const items = this.held;
    this.held = [];
    this.top = this.topBefore;
    this.rootEnd = -1;
    this.forget();
    return items;
  }

  /**
   * There is a bracket too many. Goes by the indentation to find it, or the element that it should
   * have had a partner in. False if there is nothing to go by.
   */
  dropSuspect() {
    if (this.suspects.length === 0 || !this.indented || this.searches++ >= SEARCHES) return false;
    const [suspect] = this.suspects;
    const partner = this.partner(suspect);
    if (partner) {
      const { name, end } = partner.node;
      this.host.report(`'${name.text}' has a ']' but no '['`, name.start, name.end,
        { repairedAt: end, opens: true });
    } else {
      this.report("this ']' closes nothing", suspect);
    }
    const items = this.rewind();
    for (let i = 0; i < items.length; i++) {
      if (items[i] === partner) {
        partner.node.open = partner.node.end;
        this.put({ ...partner, empty: false });
        i++; // What follows is the end that an empty element has right away.
      } else if (items[i] !== suspect || partner) {
        this.put(items[i]);
      }
    }
    return true;
  }

  /**
   * The empty element that the bracket was meant to close: the one that starts its line, or for a
   * bracket that starts a line itself, the last one indented like it. There has to be something
   * between them.
   */
  partner(bracket) {
    let depth = 0;
    let between = false;
    for (let i = this.held.indexOf(bracket) - 1; i >= 0; i--) {
      const item = this.held[i];
      if (item.kind === 'end') depth++;
      if (item.kind === 'start' || item.kind === 'group') depth--;
      if (depth < 0) return null;
      if (!item.startsLine || (item.kind === 'end' && item.offset === undefined)) {
        between ||= item.kind !== 'end';
        continue;
      }
      const fits = between && depth === 0 && item.empty;
      between = true;
      if (!bracket.startsLine) return fits && item.line === bracket.line ? item : null;
      if (item.indent <= bracket.indent) return fits && item.indent === bracket.indent ? item : null;
    }
    return null;
  }

  /** The document ends here. */
  end(offset) {
    if (!this.root) {
      this.host.report('the document has no element', offset, offset);
      return;
    }
    if (this.rootEnd < 0 && this.doubting && this.indented) this.addMissing();
    this.ignoreIndentation = true;
    let more = false;
    while (this.rootEnd < 0) {
      if (this.top.parent || !this.reopened) {
        const { node, line } = this.top.start;
        this.reportMissing(`the document ends inside '${node.name?.text ?? '['}', which opened on`
          + ` line ${line + 1}${this.whereItLooksWrong()}`, offset, more);
        more = true;
      }
      this.put({ kind: 'end', at: offset });
    }
    this.release();
  }

  whereItLooksWrong() {
    return this.gaveUpAt
      ? `. The indentation stops fitting on line ${this.gaveUpAt.line + 1}` : '';
  }

  reportMissing(message, repairedAt, minor = false) {
    const { node, offset } = this.top.start;
    this.host.report(message, offset, node.name?.end ?? offset + 1, { repairedAt, minor });
  }

  /** Closes elements where the indentation says they ended, but not more than are missing. */
  addMissing() {
    let missing = 0;
    for (let f = this.top; f; f = f.parent) missing++;
    this.ignoreIndentation = true;
    for (const item of this.rewind()) {
      const bracket = item.kind === 'end' && item.offset !== undefined;
      if (this.rootEnd < 0 && item.startsLine
        && (item.kind !== 'end' || (bracket && this.isOpenAt(item.indent)))) {
        while (missing > 0 && this.top.parent && (bracket ? this.top.start.indent > item.indent
          : this.top.start.indent >= item.indent)) {
          this.reportMissing(`'${this.top.start.node.name?.text ?? '['}' has no ']'`, item.offset);
          this.put({ kind: 'end', at: item.offset });
          missing--;
        }
      }
      this.put(item);
    }
  }

  isOpenAt(indent) {
    for (let f = this.top; f; f = f.parent) if (f.start.indent === indent) return true;
    return false;
  }

  report(message, item) {
    this.host.report(message, item.offset, item.end);
  }
}
