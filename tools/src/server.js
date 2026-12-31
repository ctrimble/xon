/**
 * A language server for XON: mistakes and warnings as you type, formatting, an outline, folding,
 * renaming a namespace prefix, and element names that the file already uses.
 *
 * It speaks the Language Server Protocol, and needs nothing but a way to send a message.
 */
import { dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { copy, format, MarkupError } from '../../js/xon.js';
import { elementNames, folds, outline, toggleComment } from './features.js';
import { configurationFor, lint } from './lint.js';
import { parse } from './parse.js';
import { fixed, prefixAt, renamePrefix } from './rename.js';

const DIAGNOSTIC_SEVERITY = { error: 1, warning: 2, info: 3 };
const ERROR_MESSAGE = 1;
const WARNING_MESSAGE = 2;
const CLASS = 7; // a kind of completion
const FIELD = 8; // a kind of symbol
const UNNECESSARY = 1;

/** Checking waits until typing stops for this many milliseconds. */
const PAUSE = 150;

/** An answer that tells the person why something can't be done. */
export class Refusal extends Error {
  constructor(message, code = -32803) { // RequestFailed
    super(message);
    this.code = code;
  }
}

export class Server {
  /** `send` takes a notification: (method, params). */
  constructor(send, version = '') {
    this.send = send;
    this.version = version;
    this.documents = new Map();
    this.annotations = false;
    this.spacing = 'standard';
    this.complained = null;
    this.stopping = false;
    this.requests = {
      'initialize': (p) => this.initialize(p),
      'shutdown': () => {
        this.stopping = true;
        return null;
      },
      'textDocument/formatting': (p) => this.formatting(p),
      'textDocument/documentSymbol': (p) => this.symbols(p),
      'textDocument/foldingRange': (p) => folds(this.tree(p)).map((f) => ({
        startLine: f.startLine, endLine: f.endLine, ...(f.comment && { kind: 'comment' }),
      })),
      'textDocument/codeAction': (p) => this.fixes(p),
      'xon/toggleComment': (p) => this.toggle(p),
      'textDocument/completion': (p) => this.completion(p),
      'textDocument/prepareRename': (p) => this.prepareRename(p),
      'textDocument/rename': (p) => this.rename(p),
    };
    this.notifications = {
      'textDocument/didOpen': ({ textDocument: { uri, text, version } }) =>
        this.changed(uri, text, version, 0),
      'textDocument/didChange': ({ textDocument: { uri, version }, contentChanges }) =>
        this.changed(uri, contentChanges.at(-1).text, version, PAUSE),
      'textDocument/didClose': ({ textDocument: { uri } }) => {
        clearTimeout(this.documents.get(uri)?.timer);
        this.documents.delete(uri);
        this.send('textDocument/publishDiagnostics', { uri, diagnostics: [] });
      },
      'workspace/didChangeConfiguration': ({ settings }) => this.configure(settings?.xon),
      'workspace/didChangeWatchedFiles': () => {
        this.complained = null;
        for (const uri of this.documents.keys()) this.check(uri);
      },
    };
  }

  initialize({ capabilities, initializationOptions }) {
    this.annotations = Boolean(capabilities?.workspace?.workspaceEdit?.documentChanges
      && capabilities.workspace.workspaceEdit.changeAnnotationSupport);
    this.configure(initializationOptions);
    return {
      serverInfo: { name: 'xon', version: this.version },
      capabilities: {
        textDocumentSync: { openClose: true, change: 1 },
        documentFormattingProvider: true,
        documentSymbolProvider: true,
        foldingRangeProvider: true,
        codeActionProvider: { codeActionKinds: ['quickfix'] },
        completionProvider: { triggerCharacters: [':'] },
        renameProvider: { prepareProvider: true },
      },
    };
  }

  configure(settings) {
    const spacing = settings?.format?.spacing;
    if (spacing === 'standard' || spacing === 'keep') this.spacing = spacing;
  }

  changed(uri, text, version, pause) {
    clearTimeout(this.documents.get(uri)?.timer);
    const document = { text, version, tree: null, timer: null };
    this.documents.set(uri, document);
    if (pause === 0) this.check(uri);
    else document.timer = setTimeout(() => this.check(uri), pause);
  }

  document({ textDocument: { uri } }) {
    const document = this.documents.get(uri);
    if (!document) throw new Refusal(`${uri} is not open`, -32602);
    return document;
  }

  tree(params) {
    const document = this.document(params);
    document.tree ??= parse(document.text);
    return document.tree;
  }

  /** Lines and columns for a place in the tree's text. */
  range(tree, start, end) {
    const at = (offset) => {
      const { line, column } = tree.lines.at(offset);
      return { line, character: column };
    };
    return { start: at(start), end: at(end) };
  }

  // ------------------------------------------------------------------------------ While typing

  check(uri) {
    const tree = this.tree({ textDocument: { uri } });
    const diagnostics = lint(tree, this.rules(uri)).map((found) => ({
      range: this.range(tree, found.start, found.end),
      severity: DIAGNOSTIC_SEVERITY[found.severity],
      source: 'xon',
      ...(found.rule && { code: found.rule }),
      message: found.message,
      ...(found.rule === 'unused-prefix' && { tags: [UNNECESSARY] }),
      ...(found.related && {
        relatedInformation: [{
          location: { uri, range: this.range(tree, found.related.offset, found.related.offset) },
          message: found.related.message,
        }],
      }),
    }));
    const { version } = this.documents.get(uri);
    this.send('textDocument/publishDiagnostics', { uri, version, diagnostics });
  }

  /** The same settings that the command line would find for this file. */
  rules(uri) {
    if (!uri.startsWith('file:')) return {};
    try {
      return configurationFor(dirname(fileURLToPath(uri))).rules;
    } catch (e) {
      if (this.complained !== e.message) {
        this.complained = e.message;
        this.send('window/showMessage', { type: ERROR_MESSAGE, message: e.message });
      }
      return {};
    }
  }

  /**
   * Offers to turn what earlier versions wrote, # "text" for a comment and !document for ?xml, into
   * what it is now.
   */
  fixes({ textDocument, range: asked, context }) {
    if (context?.only && !context.only.some((k) => k === '' || k === 'quickfix')) return [];
    const { uri } = textDocument;
    const tree = this.tree({ textDocument });
    const old = tree.repairs.filter((r) => r.replacement !== undefined);
    const from = tree.lines.offset(asked.start);
    const to = tree.lines.offset(asked.end);
    const here = old.filter((r) => r.start <= to && from <= r.end);
    if (here.length === 0) return [];
    const action = (title, repairs, more) => ({
      title, kind: 'quickfix', ...more,
      edit: { changes: { [uri]: repairs.map((r) => ({
        range: this.range(tree, r.start, r.end), newText: r.replacement,
      })) } },
    });
    const actions = [...new Set(here.map((r) => r.title))].map((title) =>
      action(title, here.filter((r) => r.title === title), { isPreferred: true }));
    if (old.length > here.length) {
      actions.push(action('Write everything in this file as version 0.5 does', old));
    }
    return actions;
  }

  /** For an editor's comment key. This one is not in the protocol. Gives an edit. */
  toggle(params) {
    const tree = this.tree(params);
    const { start, end } = params.range;
    const edit = toggleComment(tree, tree.lines.offset(start), tree.lines.offset(end));
    return { range: this.range(tree, edit.start, edit.end), newText: edit.text };
  }

  completion(params) {
    const tree = this.tree(params);
    const found = elementNames(tree, tree.lines.offset(params.position));
    if (!found) return [];
    const range = this.range(tree, found.start, found.end);
    return found.names.map((name, i) => ({
      label: name, kind: CLASS, sortText: String(i).padStart(6, '0'), filterText: name,
      textEdit: { range, newText: name },
    }));
  }

  // ----------------------------------------------------------------------------- The whole file

  /** Gives the bytes that the Java version's format command gives. A broken file stays as it is. */
  formatting(params) {
    const { text } = this.document(params);
    const tree = this.tree(params);
    if (tree.errors.length > 0) return [];
    let formatted;
    try {
      formatted = (this.spacing === 'keep' ? copy : format)(text);
    } catch (e) {
      if (e instanceof MarkupError) return [];
      throw e;
    }
    if (/\r\n/.test(text) && !/(?<!\r)\n/.test(text)) formatted = formatted.replace(/\r?\n/g, '\r\n');
    if (formatted === text) return [];
    // Only what differs, so that the cursor and the folds stay where they are.
    let start = 0;
    while (start < text.length && text[start] === formatted[start]) start++;
    let end = text.length;
    let to = formatted.length;
    while (end > start && to > start && text[end - 1] === formatted[to - 1]) {
      end--;
      to--;
    }
    // Not between the two halves of a line break.
    if (text[start - 1] === '\r') start--;
    if (text[end - 1] === '\r' && text[end] === '\n') {
      end++;
      to++;
    }
    return [{ range: this.range(tree, start, end), newText: formatted.slice(start, to) }];
  }

  symbols(params) {
    const tree = this.tree(params);
    const convert = (node) => ({
      name: node.name, detail: node.detail, kind: FIELD,
      range: this.range(tree, node.start, node.end),
      selectionRange: this.range(tree, node.nameStart, node.nameEnd),
      children: node.children.map(convert),
    });
    return outline(tree).map(convert);
  }

  prepareRename(params) {
    const tree = this.tree(params);
    const at = prefixAt(tree, tree.lines.offset(params.position));
    const problem = fixed(at);
    if (problem) throw new Refusal(problem);
    return { range: this.range(tree, at.start, at.end), placeholder: at.prefix };
  }

  rename(params) {
    const { uri } = params.textDocument;
    const tree = this.tree(params);
    if (tree.errors.length > 0) throw new Refusal('Fix the mistakes in the file first');
    const at = prefixAt(tree, tree.lines.offset(params.position));
    let renamed;
    try {
      renamed = renamePrefix(tree, at, params.newName);
    } catch (e) {
      throw new Refusal(e.message);
    }
    const edit = ({ start, end, text }) => ({ range: this.range(tree, start, end), newText: text });
    const { edits, uncertain } = renamed;
    if (uncertain.length === 0) return { changes: { [uri]: edits.map(edit) } };
    if (!this.annotations) {
      this.send('window/showMessage', {
        type: WARNING_MESSAGE,
        message: `'${at.prefix}:' may also be used in values or in the DOCTYPE, in`
          + ` ${uncertain.length} place${uncertain.length === 1 ? '' : 's'}. Those are not renamed.`,
      });
      return { changes: { [uri]: edits.map(edit) } };
    }
    return {
      documentChanges: [{
        textDocument: { uri, version: this.document(params).version },
        edits: [...edits.map(edit), ...uncertain.map((u) => ({ ...edit(u), annotationId: 'value' }))],
      }],
      changeAnnotations: {
        value: {
          label: 'In values and the DOCTYPE', needsConfirmation: true,
          description: 'Only the program that reads these knows if they are prefixes',
        },
      },
    };
  }
}
