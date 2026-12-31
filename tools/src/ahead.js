/** Looks ahead in a text without reading it, for read.js, mend.js and repair.js. */
import { isNamePart, isNameStart, isSpace } from './chars.js';

const isBreak = (c) => c === '\n' || c === '\r';

/** Whether a comment opens here. No name or other node has a slash. */
export const isComment = (text, i) => text[i] === '/' && (text[i + 1] === '*' || text[i + 1] === '/');

/** Whether an instruction opens here. Nothing else has this character. */
export const isInstruction = (text, i) => text[i] === '<' && text[i + 1] === '?';

/** Whether there is a reference to a parameter entity here, or the name of one being declared. */
export const isParameter = (text, i) => text[i] === '%' && ncNameEnd(text, i + 1) > i + 1;

export function skipSpace(text, i) {
  while (isSpace(text.charCodeAt(i))) i++;
  return i;
}

export function lineEnd(text, i) {
  while (i < text.length && !isBreak(text[i])) i++;
  return i;
}

export function spansLines(text, from, to) {
  return lineEnd(text, from) < to;
}

export function ncNameEnd(text, i) {
  let c = text.codePointAt(i);
  if (c === undefined || !isNameStart(c)) return i;
  while (c !== undefined && isNamePart(c)) {
    i += c > 0xffff ? 2 : 1;
    c = text.codePointAt(i);
  }
  return i;
}

/** Where the qualified name here ends, or the same place if there is none. */
export function nameEnd(text, i) {
  const end = ncNameEnd(text, i);
  if (end === i || text[end] !== ':') return end;
  const local = ncNameEnd(text, end + 1);
  return local > end + 1 ? local : end;
}

/** Whether the character here starts nothing at all. */
export function isStray(text, i, inDoctype = false) {
  return i < text.length && !' \t\r\n"[]{}#?!&'.includes(text[i]) && !isComment(text, i)
    && !isInstruction(text, i) && !(inDoctype && isParameter(text, i));
}

/** What stands after // means the same as between the marks with a space on each side. */
export function lineComment(text) {
  const trimmed = text.replace(/^[ \t\r\n]+/, '').replace(/[ \t\r\n]+$/, '');
  return trimmed === '' ? '' : ` ${trimmed} `;
}

/** The text between the marks of a comment, without its escapes: a star, backslashes and a slash. */
export const commentValue = (raw) => unescaped(raw.replace(/\r\n?/g, '\n'));

/** A comment with this text, as the writers write it. */
export const comment = (value) => `/*${value.replace(/\*(\\*)\//g, '*$1\\/')}*/`;

export const unescaped = (raw) => raw.replace(/\*\\(\\*)\//g, '*$1/');

/**
 * Looks past comments and instructions. It remembers when there is one that never closes, as no
 * later one does.
 */
export class Ahead {
  constructor(text) {
    this.text = text;
    this.unclosed = false;
    this.unclosedInstruction = false;
  }

  /** Where the instruction that opens here ends, or -1 if none does or it never closes. */
  instructionEnd(open) {
    if (!isInstruction(this.text, open) || this.unclosedInstruction) return -1;
    const end = this.text.indexOf('?>', open + 2);
    this.unclosedInstruction = end < 0;
    return end < 0 ? -1 : end + 2;
  }

  /** Where the comment that opens here ends, or -1 if it never closes. */
  commentEnd(open) {
    if (this.text[open + 1] === '/') return lineEnd(this.text, open + 2);
    if (this.unclosed) return -1;
    const end = this.text.indexOf('*/', open + 2);
    this.unclosed = end < 0;
    return end < 0 ? -1 : end + 2;
  }

  /** The first place from here on that is neither whitespace nor in a comment. */
  skipComments(from) {
    let i = skipSpace(this.text, from);
    while (isComment(this.text, i)) {
      const end = this.commentEnd(i);
      if (end < 0) return i;
      i = skipSpace(this.text, end);
    }
    return i;
  }

  /** Whether there is an attribute here, after any whitespace. */
  isAttribute(from) {
    const start = skipSpace(this.text, from);
    const end = nameEnd(this.text, start);
    return end > start && this.text[this.skipComments(end)] === '=';
  }

  /** Whether only comments keep the start of an element, or a declaration, from going on here. */
  isInsideStart(from) {
    if (!isComment(this.text, from)) return false;
    const i = this.skipComments(from);
    return this.text[i] === '[' || this.text[i] === '{' || this.isAttribute(i);
  }
}
